package dev.planetarium.sky.buildlogic.tasks

import org.gradle.api.DefaultTask
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import java.util.Properties

/**
 * PLAN.md Section 8, 9.2, 9.4, & 10:
 * Generates a variant overlay `AndroidManifest.xml` conditioned on registered plugin background policies:
 * 1. `USE_EXACT_ALARM` (API 33+) and `SCHEDULE_EXACT_ALARM` (`maxSdkVersion="32"`, API 31-32) are added
 *    ONLY when at least one plugin declares `BackgroundPolicy.Exact`.
 * 2. `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` is added ONLY when at least one plugin declares a
 *    background policy (`Deferrable` or `Exact`).
 */
abstract class GenerateBackgroundPermissionsManifestTask : DefaultTask() {

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val pluginDescriptorFiles: ConfigurableFileCollection

    @get:OutputFile
    abstract val outputManifestFile: RegularFileProperty

    @TaskAction
    fun generate() {
        val policies = pluginDescriptorFiles.files
            .filter { it.isFile }
            .map { file ->
                val props = Properties()
                file.inputStream().use { props.load(it) }
                props.getProperty("background")?.trim().orEmpty()
            }

        val anyExact = policies.any { it == "Exact" }
        val anyBackground = policies.any { it == "Deferrable" || it == "Exact" }

        val xml = buildString {
            appendLine("""<?xml version="1.0" encoding="utf-8"?>""")
            appendLine("""<manifest xmlns:android="http://schemas.android.com/apk/res/android">""")
            if (anyBackground) {
                appendLine("""    <uses-permission android:name="android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS" />""")
            }
            if (anyExact) {
                appendLine("""    <uses-permission android:name="android.permission.USE_EXACT_ALARM" />""")
                appendLine(
                    """    <uses-permission android:name="android.permission.SCHEDULE_EXACT_ALARM" android:maxSdkVersion="32" />"""
                )
            }
            appendLine("""</manifest>""")
        }

        val out = outputManifestFile.get().asFile
        out.parentFile.mkdirs()
        out.writeText(xml)
    }
}
