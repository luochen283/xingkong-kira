package dev.planetarium.sky.buildlogic.assets

import org.gradle.api.GradleException
import java.io.File

/**
 * Parsed limits from `build-logic/asset-spec.toml` (`PLAN.md` D-05 & Section 7.5).
 */
data class AssetSpecLimits(
    val schemaVersion: Int,
    val staticBitmapMaxBytes: Long,
    val staticBitmapMaxEdgePx: Int,
    val animatedImageMaxBytes: Long,
    val lottieMaxBytes: Long,
    val rawSingleFileMaxBytes: Long,
    val pluginTotalMaxBytes: Long,
    val importSingleMaxBytes: Long,
    val importDocumentMaxBytes: Long = 268_435_456L,
) {
    companion object {
        fun parseToml(tomlFile: File): AssetSpecLimits {
            if (!tomlFile.isFile) {
                throw GradleException(
                    "[D-05 Violation] Missing required asset limit specification: ${tomlFile.absolutePath}"
                )
            }
            return parseTomlText(tomlFile.readText(), tomlFile.absolutePath)
        }

        fun parseTomlText(rawText: String, sourceLabel: String = "asset-spec.toml"): AssetSpecLimits {
            val kv = linkedMapOf<String, String>()
            rawText.lineSequence().forEach { line ->
                val cleaned = line.substringBefore('#').trim()
                if (cleaned.isEmpty() || cleaned.startsWith('[')) return@forEach
                val eq = cleaned.indexOf('=')
                if (eq > 0) {
                    val key = cleaned.substring(0, eq).trim()
                    val value = cleaned.substring(eq + 1).trim().removeSurrounding("\"")
                    kv[key] = value
                }
            }

            fun reqLong(key: String): Long =
                kv[key]?.toLongOrNull()
                    ?: throw GradleException("[D-05 Violation] Missing or invalid '$key' in $sourceLabel")

            fun reqInt(key: String): Int =
                kv[key]?.toIntOrNull()
                    ?: throw GradleException("[D-05 Violation] Missing or invalid '$key' in $sourceLabel")

            return AssetSpecLimits(
                schemaVersion = reqInt("schema_version"),
                staticBitmapMaxBytes = reqLong("static_bitmap_max_bytes"),
                staticBitmapMaxEdgePx = reqInt("static_bitmap_max_edge_px"),
                animatedImageMaxBytes = reqLong("animated_image_max_bytes"),
                lottieMaxBytes = reqLong("lottie_max_bytes"),
                rawSingleFileMaxBytes = reqLong("raw_single_file_max_bytes"),
                pluginTotalMaxBytes = reqLong("plugin_total_max_bytes"),
                importSingleMaxBytes = reqLong("import_single_max_bytes"),
                importDocumentMaxBytes = kv["import_document_max_bytes"]?.toLongOrNull() ?: 268_435_456L,
            )
        }
    }
}

/**
 * Effective limits for one module after merging `asset-spec.toml` defaults with
 * `kernelPlugin { assetLimits { ... } }` relaxations (`PLAN.md` 7.5).
 */
data class EffectiveAssetLimits(
    val staticBitmapMaxBytes: Long,
    val staticBitmapMaxEdgePx: Int,
    val animatedImageMaxBytes: Long,
    val lottieMaxBytes: Long,
    val rawSingleFileMaxBytes: Long,
    val pluginTotalMaxBytes: Long,
    val appliedRelaxations: List<String>,
) {
    companion object {
        private val IMAGE_RE =
            Regex("""^image\(maxBytes=([^,]+),\s*maxDimensionPx=([^)]+)\)\s*\|\s*reason=(.+)$""")
        private val ANIMATED_RE =
            Regex("""^animated\(maxBytes=(\d+)\)\s*\|\s*reason=(.+)$""")
        private val LOTTIE_RE =
            Regex("""^lottie\(maxBytes=(\d+)\)\s*\|\s*reason=(.+)$""")
        private val RAW_RE =
            Regex("""^rawSingleFile\(maxBytes=(\d+)\)\s*\|\s*reason=(.+)$""")
        private val TOTAL_RE =
            Regex("""^pluginTotal\(maxBytes=(\d+)\)\s*\|\s*reason=(.+)$""")

        fun resolve(base: AssetSpecLimits, rawRelaxationEntries: List<String>): EffectiveAssetLimits {
            var imgBytes = base.staticBitmapMaxBytes
            var imgEdge = base.staticBitmapMaxEdgePx
            var animBytes = base.animatedImageMaxBytes
            var lottieBytes = base.lottieMaxBytes
            var rawBytes = base.rawSingleFileMaxBytes
            var totalBytes = base.pluginTotalMaxBytes

            for (entry in rawRelaxationEntries) {
                val trimmed = entry.trim()
                IMAGE_RE.matchEntire(trimmed)?.let { m ->
                    m.groupValues[1].toLongOrNull()?.let { imgBytes = it }
                    m.groupValues[2].toIntOrNull()?.let { imgEdge = it }
                    return@let
                }
                ANIMATED_RE.matchEntire(trimmed)?.let { m ->
                    animBytes = m.groupValues[1].toLong()
                    return@let
                }
                LOTTIE_RE.matchEntire(trimmed)?.let { m ->
                    lottieBytes = m.groupValues[1].toLong()
                    return@let
                }
                RAW_RE.matchEntire(trimmed)?.let { m ->
                    rawBytes = m.groupValues[1].toLong()
                    return@let
                }
                TOTAL_RE.matchEntire(trimmed)?.let { m ->
                    totalBytes = m.groupValues[1].toLong()
                    return@let
                }
            }

            return EffectiveAssetLimits(
                staticBitmapMaxBytes = imgBytes,
                staticBitmapMaxEdgePx = imgEdge,
                animatedImageMaxBytes = animBytes,
                lottieMaxBytes = lottieBytes,
                rawSingleFileMaxBytes = rawBytes,
                pluginTotalMaxBytes = totalBytes,
                appliedRelaxations = rawRelaxationEntries,
            )
        }
    }
}
