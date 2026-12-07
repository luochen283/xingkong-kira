package dev.planetarium.sky.buildlogic.tasks

import org.gradle.api.GradleException
import java.io.File

internal data class AssetLicenseEntry(
    val path: String,
    val source: String,
    val license: String,
)

/**
 * Lightweight strict parser for `assets.yaml` (PLAN.md D-02 & 7.5):
 *
 * Expected format:
 * ```yaml
 * schema_version: 1
 * files:
 *   - path: "planetarium/index.html"
 *     source: "Planetarium Sky first-party shell frontend"
 *     license: "Proprietary-Internal"
 * ```
 */
internal object AssetYamlParser {

    fun parse(yamlFile: File): Map<String, AssetLicenseEntry> {
        if (!yamlFile.isFile) {
            throw GradleException(
                "[D-02 Violation] Missing required asset license manifest: ${yamlFile.absolutePath}. " +
                    "Every bundled asset must be registered in assets.yaml with 'source' and 'license'."
            )
        }

        val entries = linkedMapOf<String, AssetLicenseEntry>()
        var currentPath: String? = null
        var currentSource: String? = null
        var currentLicense: String? = null

        fun flushCurrent() {
            val p = currentPath ?: return
            val src = currentSource?.takeIf { it.isNotBlank() }
                ?: throw GradleException("[D-02 Violation] Missing 'source' for '$p' in ${yamlFile.absolutePath}")
            val lic = currentLicense?.takeIf { it.isNotBlank() }
                ?: throw GradleException("[D-02 Violation] Missing 'license' for '$p' in ${yamlFile.absolutePath}")
            if (entries.containsKey(p)) {
                throw GradleException("[D-02 Violation] Duplicate entry '$p' in ${yamlFile.absolutePath}")
            }
            entries[p] = AssetLicenseEntry(path = p, source = src, license = lic)
            currentPath = null
            currentSource = null
            currentLicense = null
        }

        yamlFile.readLines().forEach { rawLine ->
            val line = rawLine.substringBefore(" #").trim()
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("schema_version:") || line == "files:") {
                return@forEach
            }
            if (line.startsWith("- path:")) {
                flushCurrent()
                currentPath = unquote(line.removePrefix("- path:").trim())
            } else if (line.startsWith("path:")) {
                currentPath = unquote(line.removePrefix("path:").trim())
            } else if (line.startsWith("source:")) {
                currentSource = unquote(line.removePrefix("source:").trim())
            } else if (line.startsWith("license:")) {
                currentLicense = unquote(line.removePrefix("license:").trim())
            }
        }
        flushCurrent()

        return entries
    }

    private fun unquote(raw: String): String =
        raw.removeSurrounding("\"").removeSurrounding("'").trim()
}
