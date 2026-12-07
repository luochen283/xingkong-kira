package dev.planetarium.sky.buildlogic.tasks

import dev.planetarium.sky.buildlogic.assets.AssetPipelineEngine
import dev.planetarium.sky.buildlogic.assets.AssetSpecLimits
import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import java.nio.charset.StandardCharsets

/**
 * PLAN.md Section 7.5 — Unified M4 Asset Pipeline Gradle Task.
 * Used identically by `:default-assets` (`isSystemDefault = true`) and every `mk.plugin` module!
 */
@CacheableTask
abstract class ProcessPluginAssetsTask : DefaultTask() {

    @get:Input
    abstract val moduleId: Property<String>

    // 是否为框架级 `:default-assets` 默认资源目录（Gradle 9 任务属性不能以 `is` 开头，故命名为 systemDefaultCatalog）
    @get:Input
    abstract val systemDefaultCatalog: Property<Boolean>

    @get:Input
    abstract val moduleNamespacePackage: Property<String>

    @get:InputDirectory
    @get:Optional
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val pluginAssetsInputDir: DirectoryProperty

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val assetSpecToml: RegularFileProperty

    @get:Input
    abstract val assetRelaxations: ListProperty<String>

    @get:OutputDirectory
    abstract val outputAssetsDir: DirectoryProperty

    @get:OutputDirectory
    abstract val outputResDir: DirectoryProperty

    @get:OutputDirectory
    abstract val outputKotlinDir: DirectoryProperty

    @get:OutputFile
    abstract val outputSummaryReport: RegularFileProperty

    @TaskAction
    fun process() {
        val tomlFile = assetSpecToml.get().asFile
        val spec = AssetSpecLimits.parseToml(tomlFile)
        val inDir = pluginAssetsInputDir.orNull?.asFile

        val isSysDefault = systemDefaultCatalog.get()
        val result = AssetPipelineEngine.execute(
            moduleId = moduleId.get(),
            isSystemDefault = isSysDefault,
            moduleNamespacePackage = moduleNamespacePackage.get(),
            inputDir = inDir,
            specLimits = spec,
            relaxationEntries = assetRelaxations.get(),
            outputAssetsRoot = outputAssetsDir.get().asFile,
            outputResRoot = outputResDir.get().asFile,
            outputKotlinRoot = outputKotlinDir.get().asFile,
            rawSpecTomlToBundle = if (isSysDefault) tomlFile else null,
        )

        result.warnings.forEach { warn ->
            logger.warn(warn)
        }

        val reportFile = outputSummaryReport.get().asFile
        reportFile.parentFile.mkdirs()
        val reportText = buildString {
            appendLine("module=${result.moduleId}")
            appendLine("isSystemDefault=$isSysDefault")
            appendLine("assetCount=${result.records.size}")
            appendLine("totalBytes=${result.totalBytes}")
            result.records.groupBy { it.category }.forEach { (cat, items) ->
                appendLine("category.$cat=${items.size}:${items.sumOf { it.totalBytes }}")
            }
            result.appliedRelaxations.forEach { rel ->
                appendLine("relaxation=$rel")
            }
        }
        reportFile.writeText(reportText, StandardCharsets.UTF_8)
    }
}
