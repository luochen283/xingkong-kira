package dev.planetarium.sky.buildlogic

import com.android.build.api.artifact.ScopedArtifact
import com.android.build.api.dsl.LibraryExtension
import com.android.build.api.variant.LibraryAndroidComponentsExtension
import com.android.build.api.variant.ScopedArtifacts
import dev.planetarium.sky.buildlogic.tasks.CheckAssetYamlCoverageTask
import dev.planetarium.sky.buildlogic.tasks.CheckPluginForbiddenApisTask
import dev.planetarium.sky.buildlogic.tasks.CheckPluginManifestPermissionsTask
import dev.planetarium.sky.buildlogic.tasks.GeneratePluginManifestTask
import dev.planetarium.sky.buildlogic.tasks.ProcessPluginAssetsTask
import org.gradle.api.GradleException
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.artifacts.ExternalModuleDependency
import org.gradle.api.artifacts.ProjectDependency
import org.gradle.api.attributes.Usage
import org.gradle.kotlin.dsl.configure
import org.gradle.kotlin.dsl.create
import org.gradle.kotlin.dsl.dependencies
import org.gradle.kotlin.dsl.register
import java.util.Locale

class KernelPluginConventionPlugin : Plugin<Project> {

    companion object {
        const val BASE_PACKAGE = "dev.planetarium.sky"
        const val PLUGIN_DESCRIPTOR_USAGE = "dev.planetarium.sky.plugin-descriptor"
        val PLUGIN_ID_REGEX = Regex("^[a-z][a-z0-9_]{2,31}$")
        private val ALLOWED_COMPOSE_GROUPS = setOf(
            "androidx.compose",
            "androidx.compose.runtime",
            "androidx.compose.ui",
            "androidx.compose.foundation",
            "androidx.compose.material3",
        )
        private val USER_DEPENDENCY_CONFIG_NAMES = setOf(
            "implementation",
            "api",
            "compileOnly",
            "compileOnlyApi",
            "runtimeOnly",
            "debugImplementation",
            "debugApi",
            "debugCompileOnly",
            "debugRuntimeOnly",
            "releaseImplementation",
            "releaseApi",
            "releaseCompileOnly",
            "releaseRuntimeOnly",
        )
    }

    override fun apply(target: Project) = with(target) {
        pluginManager.apply("mk.android.library")
        pluginManager.apply("mk.compose")

        val kernelExt = extensions.create<KernelPluginExtension>("kernelPlugin")

        // Automatically wire the sole allowed project dependency `:plugin-api` (PLAN.md Sec 3)
        // plus JUnit4 & kotlinx-coroutines-test for plugin unit tests (PLAN.md Sec 11 M6).
        val libs = extensions.getByType(org.gradle.api.artifacts.VersionCatalogsExtension::class.java).named("libs")
        dependencies {
            add("implementation", project(":plugin-api"))
            add("testImplementation", libs.findLibrary("junit4").get())
            add("testImplementation", libs.findLibrary("kotlinx-coroutines-test").get())
        }

        // Consumable configuration exposing this plugin's descriptor to `:app` (PluginIndex + Exact Alarm check)
        val descriptorOutgoing = configurations.create("kernelPluginDescriptorElements") {
            isCanBeConsumed = true
            isCanBeResolved = false
            attributes {
                attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage::class.java, PLUGIN_DESCRIPTOR_USAGE))
            }
        }

        val resolvedEntryClass = provider {
            val id = kernelExt.id.get()
            kernelExt.entryClass.orNull ?: KernelPluginExtension.defaultEntryClassFqcn(id)
        }

        val writeDescriptorTask = tasks.register<GeneratePluginManifestTask>("generatePluginDescriptor") {
            group = "codegen"
            description = "Writes compile-time plugin descriptor for PluginIndex generation."
            pluginId.set(kernelExt.id)
            displayName.set(kernelExt.displayName)
            dataVersion.set(kernelExt.dataVersion)
            sensitive.set(kernelExt.sensitive)
            defaultEnabled.set(kernelExt.defaultEnabled)
            backgroundPolicy.set(kernelExt.background.map { it.name })
            permissions.set(kernelExt.declaredPermissions.map { set -> set.map { it.name }.sorted() })
            entryClassFqcn.set(resolvedEntryClass)
            assetRelaxations.set(kernelExt.assetRelaxationEntries)
            outputKotlinDir.set(layout.buildDirectory.dir("generated/plugin-descriptor-preview"))
            descriptorFile.set(layout.buildDirectory.file("generated/plugin-descriptor/descriptor.properties"))
        }

        artifacts {
            add(descriptorOutgoing.name, writeDescriptorTask.flatMap { it.descriptorFile })
        }

        val checkManifestPerms = tasks.register<CheckPluginManifestPermissionsTask>("checkPluginManifestPermissions") {
            group = "verification"
            description = "Verifies AndroidManifest.xml permissions match kernelPlugin.permissions 1-to-1 (PLAN.md 4.1 & 10)."
            pluginPath.set(project.path)
            backgroundPolicy.set(kernelExt.background.map { it.name })
            declaredAndroidPermissions.set(
                kernelExt.declaredPermissions.map { set -> set.map { it.androidPermission }.sorted() }
            )
            val mf = layout.projectDirectory.file("src/main/AndroidManifest.xml")
            if (mf.asFile.isFile) {
                manifestFile.set(mf)
            }
            stampFile.set(layout.buildDirectory.file("reports/guards/plugin-manifest-perms.txt"))
        }

        val checkAssetYaml = tasks.register<CheckAssetYamlCoverageTask>("checkPluginRawAssetsYaml") {
            group = "verification"
            description = "Verifies src/main/assets/assets.yaml covers all plugin assets (PLAN.md D-02 & Sec 10)."
            val assetsFolder = layout.projectDirectory.dir("src/main/assets")
            if (assetsFolder.asFile.isDirectory) {
                pluginAssetsDir.set(assetsFolder)
            }
            stampFile.set(layout.buildDirectory.file("reports/guards/plugin-asset-yaml.txt"))
        }

        // AGP finalizeDsl + per-variant codegen & static/bytecode checks
        extensions.configure<LibraryAndroidComponentsExtension> {
            finalizeDsl { libExt: LibraryExtension ->
                val declaredId = kernelExt.id.orNull
                    ?: throw GradleException(
                        "[Sec 4.1 Violation] Plugin module '${project.path}' must declare kernelPlugin { id.set(\"...\") }."
                    )

                if (!PLUGIN_ID_REGEX.matches(declaredId)) {
                    throw GradleException(
                        "[Sec 3 / Sec 10 Violation] Invalid plugin ID '$declaredId' in '${project.path}'. " +
                            "Must match regex ${PLUGIN_ID_REGEX.pattern}."
                    )
                }

                val expectedDirName = "plugin-$declaredId"
                if (project.name != expectedDirName) {
                    throw GradleException(
                        "[Sec 3 Violation] Plugin directory '${project.name}' must match declared id '$declaredId' " +
                            "(expected module name '$expectedDirName')."
                    )
                }

                val disp = kernelExt.displayName.orNull?.trim().orEmpty()
                if (disp.isEmpty()) {
                    throw GradleException(
                        "[Sec 4.1 Violation] Plugin '${project.path}' must set a non-blank displayName in kernelPlugin {}."
                    )
                }

                val ver = kernelExt.dataVersion.getOrElse(1)
                if (ver < 1) {
                    throw GradleException(
                        "[Sec 4.1 Violation] Plugin '${project.path}' dataVersion must be >= 1, found $ver."
                    )
                }

                libExt.namespace = "$BASE_PACKAGE.plugin.$declaredId"
                // PLAN.md Section 3 & 10: Enforce resourcePrefix `p_${declaredId}_` as Lint ERROR
                libExt.resourcePrefix = "p_${declaredId}_"
                libExt.lint.apply {
                    error += "ResourceName"
                    fatal += "ResourceName"
                }
            }

            onVariants { variant ->
                val capVariant = variant.name.replaceFirstChar {
                    if (it.isLowerCase()) it.titlecase(Locale.ROOT) else it.toString()
                }

                val generateManifestTask = tasks.register<GeneratePluginManifestTask>(
                    "generate${capVariant}PluginManifest"
                ) {
                    group = "codegen"
                    description = "Generates GeneratedManifest.kt for $capVariant in ${project.path}."
                    pluginId.set(kernelExt.id)
                    displayName.set(kernelExt.displayName)
                    dataVersion.set(kernelExt.dataVersion)
                    sensitive.set(kernelExt.sensitive)
                    defaultEnabled.set(kernelExt.defaultEnabled)
                    backgroundPolicy.set(kernelExt.background.map { it.name })
                    permissions.set(kernelExt.declaredPermissions.map { set -> set.map { it.name }.sorted() })
                    entryClassFqcn.set(resolvedEntryClass)
                    assetRelaxations.set(kernelExt.assetRelaxationEntries)
                    descriptorFile.set(
                        layout.buildDirectory.file("generated/plugin-descriptor/${variant.name}-descriptor.properties")
                    )
                }

                variant.sources.kotlin?.addGeneratedSourceDirectory(
                    generateManifestTask,
                    GeneratePluginManifestTask::outputKotlinDir,
                )

                val assetSpecFile = rootProject.layout.projectDirectory.file("build-logic/asset-spec.toml")
                val pluginAssetsSourceDir = layout.projectDirectory.dir("src/main/plugin-assets")

                val processPluginAssetsTask = tasks.register<ProcessPluginAssetsTask>(
                    "process${capVariant}PluginAssets"
                ) {
                    group = "codegen"
                    description = "Runs M4 asset pipeline and generates PluginAssets for $capVariant in ${project.path}."
                    moduleId.set(kernelExt.id)
                    systemDefaultCatalog.set(false)
                    moduleNamespacePackage.set(kernelExt.id.map { "$BASE_PACKAGE.plugin.$it" })
                    if (pluginAssetsSourceDir.asFile.isDirectory) {
                        pluginAssetsInputDir.set(pluginAssetsSourceDir)
                    }
                    assetSpecToml.set(assetSpecFile)
                    assetRelaxations.set(kernelExt.assetRelaxationEntries)
                    outputSummaryReport.set(
                        layout.buildDirectory.file("reports/assets/${variant.name}-asset-summary.properties")
                    )
                }

                variant.sources.assets?.addGeneratedSourceDirectory(
                    processPluginAssetsTask,
                    ProcessPluginAssetsTask::outputAssetsDir,
                )
                variant.sources.res?.addGeneratedSourceDirectory(
                    processPluginAssetsTask,
                    ProcessPluginAssetsTask::outputResDir,
                )
                variant.sources.kotlin?.addGeneratedSourceDirectory(
                    processPluginAssetsTask,
                    ProcessPluginAssetsTask::outputKotlinDir,
                )

                val checkForbiddenApis = tasks.register<CheckPluginForbiddenApisTask>(
                    "check${capVariant}PluginForbiddenApis"
                ) {
                    group = "verification"
                    description = "Checks package prefix, forbidden imports, and forbidden bytecode APIs for $capVariant (PLAN.md Sec 10)."
                    pluginId.set(kernelExt.id)
                    expectedPackagePrefix.set(kernelExt.id.map { "$BASE_PACKAGE.plugin.$it" })
                    val ktDir = layout.projectDirectory.dir("src/main/kotlin")
                    if (ktDir.asFile.isDirectory) {
                        sourceDir.set(ktDir)
                    }
                    stampFile.set(layout.buildDirectory.file("reports/guards/forbidden-apis-${variant.name}.txt"))
                }

                variant.artifacts.forScope(ScopedArtifacts.Scope.PROJECT)
                    .use(checkForbiddenApis)
                    .toGet(
                        ScopedArtifact.CLASSES,
                        CheckPluginForbiddenApisTask::compiledClassJars,
                        CheckPluginForbiddenApisTask::compiledClassDirs,
                    )

                tasks.matching {
                    it.name == "check" || it.name == "assemble$capVariant"
                }.configureEach {
                    dependsOn(checkForbiddenApis, checkManifestPerms, checkAssetYaml, processPluginAssetsTask)
                }
            }
        }

        afterEvaluate {
            // PLAN.md Section 3 & 10: Strict dependency isolation for plugins/*
            configurations
                .filter { it.name in USER_DEPENDENCY_CONFIG_NAMES }
                .forEach { cfg ->
                    cfg.dependencies.withType(ProjectDependency::class.java).forEach { dep ->
                        if (dep.path != ":plugin-api") {
                            throw GradleException(
                                "[Sec 3 / Sec 10 Violation] Plugin '${project.path}' may ONLY depend on ':plugin-api', " +
                                    "but found forbidden project dependency '${dep.path}' in configuration '${cfg.name}'."
                            )
                        }
                    }

                    cfg.dependencies.withType(ExternalModuleDependency::class.java).forEach { extDep ->
                        val grp = extDep.group.orEmpty()
                        val isKotlinStdlib = grp == "org.jetbrains.kotlin" && extDep.name.startsWith("kotlin-stdlib")
                        if (grp !in ALLOWED_COMPOSE_GROUPS && !isKotlinStdlib) {
                            throw GradleException(
                                "[Sec 3 / Sec 10 Violation] Plugin '${project.path}' declared forbidden external library " +
                                    "'$grp:${extDep.name}' in '${cfg.name}'. Plugins cannot add third-party dependencies directly."
                            )
                        }
                    }
                }
        }
    }
}
