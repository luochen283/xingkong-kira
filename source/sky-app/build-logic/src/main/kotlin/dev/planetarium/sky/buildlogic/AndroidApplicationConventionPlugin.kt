package dev.planetarium.sky.buildlogic

import com.android.build.api.artifact.ScopedArtifact
import com.android.build.api.artifact.SingleArtifact
import com.android.build.api.dsl.ApplicationExtension
import com.android.build.api.variant.ApplicationAndroidComponentsExtension
import com.android.build.api.variant.ScopedArtifacts
import dev.planetarium.sky.buildlogic.tasks.CheckForceDarkDisabledTask
import dev.planetarium.sky.buildlogic.tasks.CheckKotlinxSerializersTask
import dev.planetarium.sky.buildlogic.tasks.CheckMergedManifestSecurityTask
import dev.planetarium.sky.buildlogic.tasks.CheckNativeLib16KbAlignmentTask
import dev.planetarium.sky.buildlogic.tasks.GenerateBackgroundPermissionsManifestTask
import dev.planetarium.sky.buildlogic.tasks.GeneratePluginIndexTask
import dev.planetarium.sky.buildlogic.tasks.VerifyAndStageShellAssetsTask
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.attributes.Usage
import org.gradle.kotlin.dsl.configure
import org.gradle.kotlin.dsl.dependencies
import org.gradle.kotlin.dsl.named
import org.gradle.kotlin.dsl.register
import java.util.Locale

class AndroidApplicationConventionPlugin : Plugin<Project> {

    override fun apply(target: Project) = with(target) {
        pluginManager.apply("com.android.application")

        val targetSdkVer = libs.findVersion("targetSdk").get().requiredVersion.toInt()

        fun createPluginDescriptorConfiguration(name: String) = configurations.create(name) {
            isCanBeConsumed = false
            isCanBeResolved = true
            attributes {
                attribute(
                    Usage.USAGE_ATTRIBUTE,
                    objects.named(Usage::class.java, KernelPluginConventionPlugin.PLUGIN_DESCRIPTOR_USAGE),
                )
            }
        }
        val pluginDescriptorsCfg = createPluginDescriptorConfiguration("kernelPluginDescriptors")
        val releasePluginDescriptorsCfg = createPluginDescriptorConfiguration("kernelReleasePluginDescriptors")

        extensions.configure<ApplicationExtension> {
            configureCommonAndroid(this)

            defaultConfig {
                targetSdk = targetSdkVer
            }

            // PLAN.md Section 9.5 ABI Matrix (arm64-v8a default; opt-in flags for legacy 32-bit or x86_64 emulator):
            //   -PlegacyAbi=true    -> adds armeabi-v7a
            //   -PemulatorAbi=true  -> adds x86_64 (debug only)
            val wantEmulatorAbi = providers.gradleProperty("emulatorAbi").orNull == "true"
            val wantLegacyAbi = providers.gradleProperty("legacyAbi").orNull == "true"
            val targetAbis = buildList {
                add("arm64-v8a")
                if (wantLegacyAbi) add("armeabi-v7a")
                if (wantEmulatorAbi) add("x86_64")
            }

            buildTypes {
                debug {
                    ndk {
                        abiFilters.clear()
                        abiFilters += targetAbis
                    }
                }
                release {
                    isMinifyEnabled = true
                    isShrinkResources = true
                    ndk {
                        abiFilters.clear()
                        abiFilters += targetAbis.filterNot { it == "x86_64" }
                    }
                    proguardFiles(
                        getDefaultProguardFile("proguard-android-optimize.txt"),
                        "proguard-rules.pro",
                    )
                }
            }

            packaging {
                // PLAN.md Section 9.2 & 10: Store native `.so` uncompressed and 16 KB page-aligned inside APK
                jniLibs {
                    useLegacyPackaging = false
                }
                resources {
                    excludes += "/META-INF/{AL2.0,LGPL2.1}"
                }
            }

            SigningConfiguration.configureExternalReleaseSigning(target, this)
        }

        // PLAN.md Section 3 & 4.1: `app` automatically discovers and links all `plugins/plugin-*` modules
        // so adding or removing a plugin requires zero code edits in `:kernel` or `:app`.
        rootProject.subprojects
            .filter { it.path.startsWith(":plugins:plugin-") }
            .sortedBy { it.path }
            .forEach { pluginProj ->
                dependencies {
                    // The framework example exists for development/testing, not for release.
                    val isExample = pluginProj.path == ":plugins:plugin-sample"
                    add(if (isExample) "debugImplementation" else "implementation", project(pluginProj.path))
                    add(pluginDescriptorsCfg.name, project(pluginProj.path))
                    if (!isExample) add(releasePluginDescriptorsCfg.name, project(pluginProj.path))
                }
            }

        val checkForceDark = tasks.register<CheckForceDarkDisabledTask>("checkForceDarkDisabled") {
            group = "verification"
            description = "Verifies android:forceDarkAllowed=false in app theme XML (PLAN.md 9.3)."
            resDir.set(layout.projectDirectory.dir("src/main/res"))
            stampFile.set(layout.buildDirectory.file("reports/guards/force-dark-check.txt"))
        }

        val allowlistFile = rootProject.layout.projectDirectory.file("build-logic/exported-allowlist.txt")
        val assetSpecFile = rootProject.layout.projectDirectory.file("build-logic/asset-spec.toml")
        val shellAssetsInput = layout.projectDirectory.dir("src/main/shell-assets")

        extensions.configure<ApplicationAndroidComponentsExtension> {
            onVariants { variant ->
                val variantPluginDescriptors = if (variant.buildType == "release") releasePluginDescriptorsCfg else pluginDescriptorsCfg
                val capVariant = variant.name.replaceFirstChar {
                    if (it.isLowerCase()) it.titlecase(Locale.ROOT) else it.toString()
                }

                // Generate compile-time PluginIndex.kt for this variant (PLAN.md 4.1)
                val generatePluginIndex = tasks.register<GeneratePluginIndexTask>(
                    "generate${capVariant}PluginIndex"
                ) {
                    group = "codegen"
                    description = "Generates dev.planetarium.sky.generated.PluginIndex for $capVariant."
                    descriptorFiles.from(variantPluginDescriptors)
                }

                variant.sources.kotlin?.addGeneratedSourceDirectory(
                    generatePluginIndex,
                    GeneratePluginIndexTask::outputKotlinDir,
                )

                // Conditionally inject Exact Alarm & Battery Optimization permissions ONLY when declared (PLAN.md 8 & 9.4)
                val generateBgManifest = tasks.register<GenerateBackgroundPermissionsManifestTask>(
                    "generate${capVariant}BackgroundPermissionsManifest"
                ) {
                    group = "codegen"
                    description = "Generates conditional background/exact-alarm manifest overlay for $capVariant."
                    pluginDescriptorFiles.from(variantPluginDescriptors)
                    outputManifestFile.set(
                        layout.buildDirectory.file("generated/background-manifest/${variant.name}/AndroidManifest.xml")
                    )
                }

                variant.sources.manifests.addGeneratedManifestFile(
                    generateBgManifest,
                    GenerateBackgroundPermissionsManifestTask::outputManifestFile,
                )

                // Stage & validate canonical Planetarium shell frontend + assets.yaml (D-02 / D-05)
                val stageShellAssets = tasks.register<VerifyAndStageShellAssetsTask>(
                    "verifyAndStage${capVariant}ShellAssets"
                ) {
                    group = "verification"
                    description = "Verifies shell assets.yaml & offline URL hygiene, then stages shell assets for $capVariant."
                    shellAssetsInputDir.set(shellAssetsInput)
                    assetSpecToml.set(assetSpecFile)
                    outputAssetsDir.set(layout.buildDirectory.dir("generated/shell-assets/${variant.name}"))
                }

                variant.sources.assets?.addGeneratedSourceDirectory(
                    stageShellAssets,
                    VerifyAndStageShellAssetsTask::outputAssetsDir,
                )

                // Merged AndroidManifest security verification (D-01, 5.4, 5.7, 8 Exact Alarm)
                val checkManifest = tasks.register<CheckMergedManifestSecurityTask>(
                    "check${capVariant}MergedManifestSecurity"
                ) {
                    group = "verification"
                    description = "Verifies no INTERNET permission, Exact Alarm gating, allowBackup=false, and exported allowlist for $capVariant."
                    mergedManifest.set(variant.artifacts.get(SingleArtifact.MERGED_MANIFEST))
                    exportedAllowlistFile.set(allowlistFile)
                    pluginDescriptorFiles.from(variantPluginDescriptors)
                    variantName.set(variant.name)
                    stampFile.set(layout.buildDirectory.file("reports/guards/manifest-security-${variant.name}.txt"))
                }

                // PLAN.md Section 9.2, 10, & 11 (M2): 16 KB `.so` ZIP + ELF64 PT_LOAD alignment check
                val check16Kb = tasks.register<CheckNativeLib16KbAlignmentTask>(
                    "check${capVariant}NativeLib16KbAlignment"
                ) {
                    group = "verification"
                    description = "Verifies zipalign -P 16 and ELF64 PT_LOAD 16 KB alignment for $capVariant APK."
                    apkFolder.set(variant.artifacts.get(SingleArtifact.APK))
                    variantName.set(variant.name)
                    stampFile.set(layout.buildDirectory.file("reports/guards/native-16kb-${variant.name}.txt"))
                }

                // Compile-time @Serializable bytecode guard (prevents missing kotlin.serialization plugin)
                val checkSerializers = tasks.register<CheckKotlinxSerializersTask>(
                    "check${capVariant}KotlinxSerializers"
                ) {
                    group = "verification"
                    description = "Verifies all @Serializable classes in ${project.path} ($capVariant) emitted serializers."
                    modulePath.set(project.path)
                    stampFile.set(layout.buildDirectory.file("reports/guards/kotlinx-serializers-${variant.name}.txt"))
                }

                variant.artifacts.forScope(ScopedArtifacts.Scope.PROJECT)
                    .use(checkSerializers)
                    .toGet(
                        ScopedArtifact.CLASSES,
                        CheckKotlinxSerializersTask::compiledClassJars,
                        CheckKotlinxSerializersTask::compiledClassDirs,
                    )

                val pluginGuardTaskPaths = rootProject.subprojects
                    .filter { it.path.startsWith(":plugins:plugin-") }
                    .flatMap { p ->
                        listOf(
                            "${p.path}:check${capVariant}PluginForbiddenApis",
                            "${p.path}:checkPluginManifestPermissions",
                            "${p.path}:checkPluginRawAssetsYaml",
                        )
                    }

                tasks.matching { it.name == "assemble$capVariant" }.configureEach {
                    dependsOn(checkManifest, checkForceDark, check16Kb, checkSerializers, pluginGuardTaskPaths)
                }

                tasks.matching { it.name == "check" }.configureEach {
                    dependsOn(checkManifest, checkForceDark, checkSerializers, pluginGuardTaskPaths)
                    if (variant.name == "debug") {
                        dependsOn(check16Kb)
                    }
                }
            }
        }
    }
}
