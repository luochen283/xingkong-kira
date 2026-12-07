package dev.planetarium.sky.buildlogic.tasks

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import java.io.File

abstract class CheckAssetYamlCoverageTask : DefaultTask() {

    @get:InputDirectory
    @get:Optional
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val pluginAssetsDir: DirectoryProperty

    @get:OutputFile
    abstract val stampFile: RegularFileProperty

    @TaskAction
    fun verify() {
        val dir = pluginAssetsDir.orNull?.asFile
        val out = stampFile.get().asFile
        out.parentFile.mkdirs()

        if (dir == null || !dir.isDirectory) {
            out.writeText("OK (no plugin-assets directory)\n")
            return
        }

        val actualFiles = dir.walkTopDown()
            .filter { it.isFile && it.name != "assets.yaml" && it.name != ".gitkeep" }
            .map { it.relativeTo(dir).invariantSeparatorsPath }
            .sorted()
            .toList()

        val yamlFile = File(dir, "assets.yaml")
        if (actualFiles.isEmpty() && !yamlFile.isFile) {
            out.writeText("OK (empty plugin-assets)\n")
            return
        }

        val entries = AssetYamlParser.parse(yamlFile)
        val missing = actualFiles.filter { it !in entries }
        if (missing.isNotEmpty()) {
            throw GradleException(
                "[D-02 Violation] Bundled files in ${dir.absolutePath} missing from assets.yaml: " +
                    missing.joinToString(", ")
            )
        }

        out.writeText("OK registered=${entries.size}\n")
    }
}
