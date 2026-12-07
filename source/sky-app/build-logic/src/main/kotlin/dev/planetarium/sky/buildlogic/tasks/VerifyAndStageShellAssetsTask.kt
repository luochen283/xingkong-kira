package dev.planetarium.sky.buildlogic.tasks

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import java.io.File
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

@CacheableTask
abstract class VerifyAndStageShellAssetsTask : DefaultTask() {

    private companion object {
        val ALLOWED_XML_NAMESPACES = setOf(
            "http://www.w3.org/2000/svg",
            "http://www.w3.org/1999/xlink",
            "http://www.w3.org/1999/xhtml",
        )
        val HTTP_URL_REGEX = Regex("""https?://[^\s"'<>\\)]+""", RegexOption.IGNORE_CASE)
        val PROTOCOL_REL_ATTR_REGEX = Regex("""(?:src|href|url)\s*(?:=|\()\s*["']?//[A-Za-z0-9]""", RegexOption.IGNORE_CASE)
    }

    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val shellAssetsInputDir: DirectoryProperty

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val assetSpecToml: RegularFileProperty

    @get:OutputDirectory
    abstract val outputAssetsDir: DirectoryProperty

    @TaskAction
    fun verifyAndStage() {
        val inputRoot = shellAssetsInputDir.get().asFile
        val yamlFile = File(inputRoot, "assets.yaml")
        val manifestEntries = AssetYamlParser.parse(yamlFile)

        // Read raw_single_file_max_bytes from build-logic/asset-spec.toml (D-05: never hardcode limits!)
        val maxSingleBytes = parseTomlLong(assetSpecToml.get().asFile, "raw_single_file_max_bytes")

        val actualFiles = inputRoot.walkTopDown()
            .filter { it.isFile && it.name != "assets.yaml" }
            .sortedBy { it.relativeTo(inputRoot).invariantSeparatorsPath }
            .toList()

        val unregistered = mutableListOf<String>()
        for (file in actualFiles) {
            val relPath = file.relativeTo(inputRoot).invariantSeparatorsPath
            if (relPath !in manifestEntries) {
                unregistered += relPath
            }
            if (file.length() > maxSingleBytes) {
                throw GradleException(
                    "[D-05 Limit Exceeded] Shell asset '$relPath' is ${file.length()} bytes, " +
                        "exceeding limit $maxSingleBytes bytes configured in build-logic/asset-spec.toml."
                )
            }
            if (file.extension.lowercase() in setOf("html", "css", "js")) {
                scanStaticWebFileForExternalUrls(file, relPath)
            }
        }

        if (unregistered.isNotEmpty()) {
            throw GradleException(
                "[D-02 Violation] Unregistered shell assets missing from ${yamlFile.absolutePath}: " +
                    unregistered.joinToString(", ")
            )
        }

        val staleEntries = manifestEntries.keys - actualFiles.map { it.relativeTo(inputRoot).invariantSeparatorsPath }.toSet()
        if (staleEntries.isNotEmpty()) {
            throw GradleException(
                "[D-02 Violation] Stale entries in ${yamlFile.absolutePath} do not match any file on disk: " +
                    staleEntries.joinToString(", ")
            )
        }

        val outRoot = outputAssetsDir.get().asFile
        outRoot.deleteRecursively()
        val stagedShellDir = File(outRoot, "shell")
        stagedShellDir.mkdirs()

        val etagDigest = MessageDigest.getInstance("SHA-256")
        for (file in actualFiles) {
            val relPath = file.relativeTo(inputRoot).invariantSeparatorsPath
            val target = File(stagedShellDir, relPath)
            target.parentFile.mkdirs()
            file.copyTo(target, overwrite = true)

            etagDigest.update(relPath.toByteArray(StandardCharsets.UTF_8))
            etagDigest.update(0.toByte())
            file.inputStream().use { ins ->
                val buf = ByteArray(8192)
                while (true) {
                    val n = ins.read(buf)
                    if (n <= 0) break
                    etagDigest.update(buf, 0, n)
                }
            }
        }
        val etagHex = etagDigest.digest().joinToString("") { "%02x".format(it) }
        File(stagedShellDir, "etag.txt").writeText(etagHex, StandardCharsets.UTF_8)
    }

    private fun scanStaticWebFileForExternalUrls(file: File, relPath: String) {
        val content = file.readText()
        HTTP_URL_REGEX.findAll(content).forEach { match ->
            val rawUrl = match.value.trimEnd('\'', '"', ',', ';')
            val isAllowedNamespace = ALLOWED_XML_NAMESPACES.any { rawUrl.startsWith(it) }
            if (!isAllowedNamespace) {
                throw GradleException(
                    "[D-01 / Sec 7.5 Violation] Forbidden external URL '$rawUrl' found in '$relPath'. " +
                        "All web assets must be 100% offline local resources."
                )
            }
        }
        PROTOCOL_REL_ATTR_REGEX.find(content)?.let { match ->
            throw GradleException(
                "[D-01 / Sec 7.5 Violation] Forbidden protocol-relative external reference '${match.value}' in '$relPath'."
            )
        }
    }

    private fun parseTomlLong(tomlFile: File, key: String): Long {
        val regex = Regex("""^\s*$key\s*=\s*(\d+)""")
        for (line in tomlFile.readLines()) {
            val clean = line.substringBefore('#')
            val match = regex.find(clean)
            if (match != null) {
                return match.groupValues[1].toLong()
            }
        }
        throw GradleException("[D-05] Missing key '$key' in ${tomlFile.absolutePath}")
    }
}
