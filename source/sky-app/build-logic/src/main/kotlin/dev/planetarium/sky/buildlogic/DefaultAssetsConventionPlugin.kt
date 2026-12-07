package dev.planetarium.sky.buildlogic

import com.android.build.api.variant.LibraryAndroidComponentsExtension
import dev.planetarium.sky.buildlogic.tasks.ProcessPluginAssetsTask
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.configure
import org.gradle.kotlin.dsl.register
import java.util.Locale

/**
 * PLAN.md Section 7.2, 7.3, & 7.5 — Convention plugin for `:default-assets` so framework default
 * icons, state illustrations, placeholders, and Lottie animations pass through the EXACT same
 * `build-logic` M4 asset pipeline as plugin assets!
 */
class DefaultAssetsConventionPlugin : Plugin<Project> {

    override fun apply(target: Project) = with(target) {
        pluginManager.apply("mk.android.library")

        val assetSpecFile = rootProject.layout.projectDirectory.file("build-logic/asset-spec.toml")
        val inputAssetsDir = layout.projectDirectory.dir("src/main/plugin-assets")

        extensions.configure<LibraryAndroidComponentsExtension> {
            onVariants { variant ->
                val capVariant = variant.name.replaceFirstChar {
                    if (it.isLowerCase()) chTitle(it) else it.toString()
                }
                val processTask = tasks.register<ProcessPluginAssetsTask>(
                    "process${capVariant}DefaultAssets"
                ) {
                    group = "codegen"
                    description = "Runs the M4 asset pipeline on :default-assets ($capVariant)."
                    moduleId.set("sys")
                    systemDefaultCatalog.set(true)
                    moduleNamespacePackage.set("dev.planetarium.sky.defaultassets")
                    if (inputAssetsDir.asFile.isDirectory) {
                        pluginAssetsInputDir.set(inputAssetsDir)
                    }
                    assetSpecToml.set(assetSpecFile)
                    assetRelaxations.set(emptyList())
                    outputSummaryReport.set(
                        layout.buildDirectory.file("reports/assets/${variant.name}-asset-summary.properties")
                    )
                }

                variant.sources.assets?.addGeneratedSourceDirectory(
                    processTask,
                    ProcessPluginAssetsTask::outputAssetsDir,
                )
                variant.sources.res?.addGeneratedSourceDirectory(
                    processTask,
                    ProcessPluginAssetsTask::outputResDir,
                )
                variant.sources.kotlin?.addGeneratedSourceDirectory(
                    processTask,
                    ProcessPluginAssetsTask::outputKotlinDir,
                )
            }
        }
    }

    private fun chTitle(ch: Char): String = ch.titlecase(Locale.ROOT)
}
