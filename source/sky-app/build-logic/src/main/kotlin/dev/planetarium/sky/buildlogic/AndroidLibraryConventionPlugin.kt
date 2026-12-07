package dev.planetarium.sky.buildlogic

import com.android.build.api.artifact.ScopedArtifact
import com.android.build.api.dsl.LibraryExtension
import com.android.build.api.variant.LibraryAndroidComponentsExtension
import com.android.build.api.variant.ScopedArtifacts
import dev.planetarium.sky.buildlogic.tasks.CheckAssetYamlCoverageTask
import dev.planetarium.sky.buildlogic.tasks.CheckKotlinxSerializersTask
import org.gradle.api.GradleException
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.artifacts.ProjectDependency
import org.gradle.kotlin.dsl.configure
import org.gradle.kotlin.dsl.register
import java.util.Locale

class AndroidLibraryConventionPlugin : Plugin<Project> {

    override fun apply(target: Project) = with(target) {
        pluginManager.apply("com.android.library")

        extensions.configure<LibraryExtension> {
            configureCommonAndroid(this)
        }

        // PLAN.md D-02: Verify assets.yaml coverage if src/main/plugin-assets exists
        val checkAssetsYaml = tasks.register<CheckAssetYamlCoverageTask>("checkPluginAssetsYaml") {
            group = "verification"
            description = "Verifies assets.yaml coverage for bundled module assets (PLAN.md D-02)."
            val dirFile = layout.projectDirectory.dir("src/main/plugin-assets")
            if (dirFile.asFile.exists()) {
                pluginAssetsDir.set(dirFile)
            }
            stampFile.set(layout.buildDirectory.file("reports/guards/assets-yaml-check.txt"))
        }

        val checkDeps = tasks.register("checkModuleArchitectureDeps") {
            group = "verification"
            description = "Enforces PLAN.md Section 3 module dependency boundaries."
            doLast {
                if (project.path.startsWith(":capabilities:")) {
                    configurations
                        .filter { !it.name.startsWith("test", ignoreCase = true) && !it.name.contains("Test") }
                        .forEach { cfg ->
                            cfg.dependencies.withType(ProjectDependency::class.java).forEach { dep ->
                                val depPath = dep.path
                                if (depPath.startsWith(":plugins:")) {
                                    throw GradleException(
                                        "[Sec 3 Violation] Capability module '${project.path}' is forbidden from depending on plugin module '$depPath'."
                                    )
                                }
                            }
                        }
                }
            }
        }

        extensions.configure<LibraryAndroidComponentsExtension> {
            onVariants { variant ->
                val capVariant = variant.name.replaceFirstChar {
                    if (it.isLowerCase()) it.titlecase(Locale.ROOT) else it.toString()
                }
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

                tasks.matching { it.name == "check" || it.name == "assemble$capVariant" }.configureEach {
                    dependsOn(checkSerializers)
                }
            }
        }

        tasks.matching { it.name == "check" }.configureEach {
            dependsOn(checkAssetsYaml, checkDeps)
        }
    }
}
