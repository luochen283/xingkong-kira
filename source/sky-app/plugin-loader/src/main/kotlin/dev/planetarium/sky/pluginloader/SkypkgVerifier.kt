package dev.planetarium.sky.pluginloader

import dev.planetarium.sky.pluginapi.PluginApi
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.zip.ZipFile

/**
 * Static verification for a `.skypkg` package file. Pure file IO + JVM crypto; no android imports,
 * so the whole verifier is JVM-unit-testable.
 */
object SkypkgVerifier {

    const val MAX_PACKAGE_BYTES: Long = 32L * 1024 * 1024
    const val MAX_TOTAL_UNCOMPRESSED: Long = 128L * 1024 * 1024
    const val MAX_ENTRIES: Int = 4096
    const val MAX_COMPRESSION_RATIO: Double = 100.0

    private val DEX_NAME = Regex("classes([0-9]+)?\\.dex")

    data class Inspection(
        val manifest: SkypkgManifest,
        val sizeBytes: Long,
        val sha256: String,
        val dexNames: List<String>,
        val definedClassCount: Int,
    )

    sealed interface Result {
        data class Ok(val inspection: Inspection) : Result
        data class Rejected(val stage: String, val reason: String) : Result
    }

    /**
     * Runs every static check. `availableIds` (passed to manifest validation for dependsOn) should be
     * built by the caller as `reservedIds ∪ candidateIds`.
     */
    fun verifyFile(
        file: File,
        hostSdkInt: Int,
        hostPermissions: Set<String>,
        reservedIds: Set<String>,
        availableIds: Set<String>,
    ): Result {
        if (!file.isFile) return Result.Rejected("file", "文件不存在：${file.absolutePath}")
        val len = file.length()
        if (len <= 0L) return Result.Rejected("file", "包为空")
        if (len > MAX_PACKAGE_BYTES) {
            return Result.Rejected("file", "包体积 ${len / (1024 * 1024)} MB 超过 ${MAX_PACKAGE_BYTES / (1024 * 1024)} MB 上限")
        }

        // ── ZIP structure ────────────────────────────────────────────────
        val entries = try {
            ZipFile(file).use { zip ->
                zip.entries().toList()
            }
        } catch (ioe: IOException) {
            return Result.Rejected("zip", "不是有效的 ZIP/.skypkg 包：${ioe.message.orEmpty().take(120)}")
        } catch (se: SecurityException) {
            return Result.Rejected("zip", "包无法读取：${se.message.orEmpty().take(120)}")
        }

        if (entries.size > MAX_ENTRIES) {
            return Result.Rejected("zip", "包内条目过多（${entries.size} > $MAX_ENTRIES）")
        }
        val seen = HashSet<String>()
        var totalUncompressed = 0L
        for (entry in entries) {
            val name = entry.name
            val stage = "zip"
            if (!isSafeEntryName(name)) {
                return Result.Rejected(stage, "包内含非法路径「${name.take(120)}」")
            }
            if (!seen.add(name)) {
                return Result.Rejected(stage, "包内存在重复条目「${name.take(120)}」")
            }
            // Note: JDK ZipEntry does not expose unix host-OS file modes, so symlink entries
            // cannot be detected here; packages are expected to come from `mk.externalPlugin`'s
            // zip task (no symlinks). Any unexpected entry type fails one of the other checks.
            val size = entry.size
            if (size < 0) return Result.Rejected(stage, "条目「${name.take(120)}」缺少大小信息")
            totalUncompressed += size
            if (totalUncompressed > MAX_TOTAL_UNCOMPRESSED) {
                return Result.Rejected(stage, "解压总大小超过 ${MAX_TOTAL_UNCOMPRESSED / (1024 * 1024)} MB 上限（疑似 zip-bomb）")
            }
            val csize = entry.compressedSize
            if (size > 0) {
                if (csize <= 0L) {
                    if (size > 8L * 1024 * 1024) {
                        return Result.Rejected(stage, "条目「${name.take(64)}」压缩比异常（0 压缩字节）")
                    }
                } else {
                    val ratio = size.toDouble() / csize.toDouble()
                    if (ratio > MAX_COMPRESSION_RATIO) {
                        return Result.Rejected(stage, "条目「${name.take(64)}」压缩比 ${"%.0f".format(ratio)}× 超过 ${MAX_COMPRESSION_RATIO.toInt()}× 上限（疑似 zip-bomb）")
                    }
                }
            }
            val firstSegment = name.trimEnd('/').substringBefore('/')
            if (firstSegment.equals("res", ignoreCase = true)) {
                return Result.Rejected(stage, "包内含 res/ 目录「${name.take(120)}」（外部包不携带 Android 资源）")
            }
            if (name.substringAfterLast('/').equals("AndroidManifest.xml", ignoreCase = true)) {
                return Result.Rejected(stage, "包内含 AndroidManifest.xml（外部包不参与宿主清单合并）")
            }
            if (name.endsWith(".so", ignoreCase = true)) {
                return Result.Rejected(stage, "包内含 native 库「${name.take(120)}」")
            }
        }

        // ── Required entries ─────────────────────────────────────────────
        val manifestEntry = entries.singleOrNull { it.name == "manifest.json" }
            ?: return Result.Rejected("manifest", "缺少 manifest.json（或存在多个）")
        if (manifestEntry.size > SkypkgManifestParser.MAX_MANIFEST_BYTES) {
            return Result.Rejected("manifest", "manifest.json 超过 ${SkypkgManifestParser.MAX_MANIFEST_BYTES / 1024} KB 上限")
        }
        val dexNames = entries.map { it.name }
            .filter { DEX_NAME.matches(it) }
            .sortedBy { name ->
                // classes.dex < classes2.dex < … < classes10.dex
                val m = DEX_NAME.matchEntire(name)!!
                m.groupValues[1].ifEmpty { "1" }.toIntOrNull() ?: Int.MAX_VALUE
            }
        if (dexNames.isEmpty()) {
            return Result.Rejected("dex", "缺少 classes.dex")
        }

        // ── Manifest parse + validate ────────────────────────────────────
        val manifestBytes = try {
            ZipFile(file).use { zip ->
                zip.getInputStream(zip.getEntry("manifest.json")).readBytes()
            }
        } catch (e: Exception) {
            return Result.Rejected("manifest", "manifest.json 读取失败：${e.message.orEmpty().take(120)}")
        }
        val manifest = when (val r = SkypkgManifestParser.parse(manifestBytes, hostSdkInt, hostPermissions, reservedIds, availableIds)) {
            is ManifestResult.Rejected -> return Result.Rejected("manifest", r.reason)
            is ManifestResult.Ok -> r.manifest
        }

        // ── SHA-256 sums (when present) ──────────────────────────────────
        if (manifest.sha256sums.isNotEmpty()) {
            val digests = try {
                ZipFile(file).use { zip ->
                    manifest.sha256sums.mapNotNull { (path, expected) ->
                        val entry = zip.getEntry(path) ?: return@mapNotNull "条目缺失：$path"
                        zip.getInputStream(entry).use { input ->
                            val actual = sha256Streaming(input)
                            if (!actual.equals(expected, ignoreCase = true)) "校验失败：$path" else null
                        }
                    }
                }
            } catch (e: Exception) {
                return Result.Rejected("verify", "sha256sums 校验过程出错：${e.message.orEmpty().take(120)}")
            }
            if (digests.isNotEmpty()) {
                return Result.Rejected("verify", digests.take(4).joinToString("；"))
            }
        }

        // ── DEX class definitions + required API feature references ──────
        var definedCount = 0
        try {
            ZipFile(file).use { zip ->
                for (dexName in dexNames) {
                    val bytes = zip.getInputStream(zip.getEntry(dexName)).readBytes()
                    val forbidden = DexClassScanner.forbiddenDefinitions(bytes)
                    if (forbidden.isNotEmpty()) {
                        return Result.Rejected(
                            "dex",
                            "dex 中定义了宿主保留命名空间的类：${forbidden.take(4).joinToString(", ")}",
                        )
                    }
                    if (
                        DexClassScanner.usesStructuredDiagnosticsApi(bytes) &&
                        SkypkgRequiredFeature.STRUCTURED_DIAGNOSTICS_V1 !in manifest.requiredFeatures
                    ) {
                        return Result.Rejected(
                            "manifest",
                            "DEX 引用了 structured-diagnostics-v1，但 manifest 未声明 schema 2 requiredFeatures",
                        )
                    }
                    definedCount += DexClassScanner.definedClasses(bytes).size
                }
            }
        } catch (e: DexFormatException) {
            return Result.Rejected("dex", e.message.orEmpty())
        } catch (e: Exception) {
            return Result.Rejected("dex", "dex 读取失败：${e.message.orEmpty().take(120)}")
        }

        return Result.Ok(
            Inspection(
                manifest = manifest,
                sizeBytes = len,
                sha256 = sha256File(file),
                dexNames = dexNames,
                definedClassCount = definedCount,
            ),
        )
    }

    internal fun isSafeEntryName(name: String): Boolean {
        if (name.isBlank()) return false
        if (name.startsWith("/") || name.startsWith("\\")) return false
        if (name.contains("\\")) return false
        if (name.any { it.code < 0x20 }) return false
        val clean = name.trimEnd('/')
        if (clean.isEmpty()) return false
        return clean.split('/').all { seg ->
            seg.isNotEmpty() && seg != "." && seg != ".."
        }
    }

    private fun sha256File(file: File): String =
        file.inputStream().use { sha256Streaming(it) }

    private fun sha256Streaming(input: java.io.InputStream): String {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            md.update(buf, 0, n)
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}
