package dev.planetarium.sky.buildlogic.assets

import org.gradle.api.GradleException
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

data class ImageHeaderMeta(
    val format: String,
    val widthPx: Int,
    val heightPx: Int,
    val animated: Boolean = false,
)

/**
 * PLAN.md Section 7.5 Step 1 — True magic-byte & pixel-dimension header inspector.
 * Never trusts file extensions alone.
 */
object MagicAndHeaderInspector {

    private val PNG_SIG = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
    )

    fun inspectStaticImage(file: File, relPath: String): ImageHeaderMeta {
        val bytes = file.readBytes()
        val ext = file.extension.lowercase()
        return when (ext) {
            "png" -> parsePng(bytes, relPath)
            "jpg", "jpeg" -> parseJpeg(bytes, relPath)
            "webp" -> {
                val meta = parseWebp(bytes, relPath)
                if (meta.animated) {
                    throw GradleException(
                        "[M4 Asset Magic Error] '$relPath' is an animated WebP; move it from image/ to anim/."
                    )
                }
                meta
            }
            else -> throw GradleException(
                "[M4 Asset Format Error] Unsupported extension '.$ext' in image/ for '$relPath'. Allowed: png, jpg, jpeg, webp."
            )
        }
    }

    fun inspectAnimatedOrLottie(file: File, relPath: String): ImageHeaderMeta {
        val bytes = file.readBytes()
        return when (val ext = file.extension.lowercase()) {
            "gif" -> parseGif(bytes, relPath)
            "webp" -> parseWebp(bytes, relPath).copy(animated = true)
            "json" -> parseLottieJson(bytes, relPath)
            else -> throw GradleException(
                "[M4 Asset Format Error] Unsupported extension '.$ext' in anim/ for '$relPath'. Allowed: gif, webp, json (Lottie)."
            )
        }
    }

    fun inspectSvg(file: File, relPath: String): Pair<String, Boolean> {
        val bytes = file.readBytes()
        if (bytes.size >= 2 &&
            ((bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) ||
                (bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()))
        ) {
            throw GradleException("[M4 Asset Magic Error] '$relPath' must be UTF-8 encoded SVG.")
        }
        if (bytes.size >= 4 && PNG_SIG.take(4).toByteArray().contentEquals(bytes.copyOfRange(0, 4))) {
            throw GradleException("[M4 Asset Magic Error] '$relPath' has PNG magic bytes disguised as .svg!")
        }
        val text = String(bytes, StandardCharsets.UTF_8).trimStart('\uFEFF').trim()
        if (!text.contains("<svg", ignoreCase = true) ||
            (!text.contains("</svg>", ignoreCase = true) && !text.endsWith("/>"))
        ) {
            throw GradleException(
                "[M4 Asset Magic Error] '$relPath' is not a valid SVG document (missing <svg> root element)."
            )
        }
        val hasComplexSvgFeatures = COMPLEX_SVG_REGEX.containsMatchIn(text)
        return text to hasComplexSvgFeatures
    }

    fun inspectAudio(file: File, relPath: String): String {
        val bytes = file.readBytes()
        if (bytes.size < 12) {
            throw GradleException("[M4 Asset Magic Error] Audio file '$relPath' is truncated (< 12 bytes).")
        }
        return when (val ext = file.extension.lowercase()) {
            "ogg" -> {
                val sig = String(bytes, 0, 4, StandardCharsets.US_ASCII)
                if (sig != "OggS") {
                    throw GradleException("[M4 Asset Magic Error] '$relPath' does not start with OggS magic header.")
                }
                "ogg"
            }
            "mp3" -> {
                val hasId3 = bytes[0] == 'I'.code.toByte() &&
                    bytes[1] == 'D'.code.toByte() &&
                    bytes[2] == '3'.code.toByte()
                val hasMpegSync = (bytes[0].toInt() and 0xFF) == 0xFF &&
                    ((bytes[1].toInt() and 0xE0) == 0xE0)
                if (!hasId3 && !hasMpegSync) {
                    throw GradleException("[M4 Asset Magic Error] '$relPath' lacks ID3 / MPEG frame sync magic header.")
                }
                "mp3"
            }
            "m4a" -> {
                val ftyp = String(bytes, 4, 4, StandardCharsets.US_ASCII)
                if (ftyp != "ftyp") {
                    throw GradleException("[M4 Asset Magic Error] '$relPath' lacks ISO BMFF 'ftyp' box header.")
                }
                "m4a"
            }
            else -> throw GradleException(
                "[M4 Asset Format Error] Unsupported audio extension '.$ext' for '$relPath'. Allowed: ogg, mp3, m4a."
            )
        }
    }

    private fun parsePng(bytes: ByteArray, relPath: String): ImageHeaderMeta {
        if (bytes.size < 24 || !bytes.copyOfRange(0, 8).contentEquals(PNG_SIG)) {
            throw GradleException(
                "[M4 Asset Magic Error] '$relPath' failed PNG magic-byte verification (expected 89 50 4E 47 0D 0A 1A 0A)."
            )
        }
        val chunkType = String(bytes, 12, 4, StandardCharsets.US_ASCII)
        if (chunkType != "IHDR") {
            throw GradleException("[M4 Asset Magic Error] '$relPath' missing PNG IHDR header chunk.")
        }
        val buf = ByteBuffer.wrap(bytes, 16, 8).order(ByteOrder.BIG_ENDIAN)
        val w = buf.int
        val h = buf.int
        if (w <= 0 || h <= 0) {
            throw GradleException("[M4 Asset Magic Error] '$relPath' has invalid PNG dimensions ${w}x$h.")
        }
        return ImageHeaderMeta(format = "png", widthPx = w, heightPx = h)
    }

    private fun parseJpeg(bytes: ByteArray, relPath: String): ImageHeaderMeta {
        if (bytes.size < 4 ||
            (bytes[0].toInt() and 0xFF) != 0xFF ||
            (bytes[1].toInt() and 0xFF) != 0xD8 ||
            (bytes[2].toInt() and 0xFF) != 0xFF
        ) {
            throw GradleException(
                "[M4 Asset Magic Error] '$relPath' failed JPEG magic-byte verification (expected FF D8 FF)."
            )
        }
        var offset = 2
        while (offset + 8 < bytes.size) {
            if ((bytes[offset].toInt() and 0xFF) != 0xFF) {
                offset++
                continue
            }
            var marker = bytes[offset + 1].toInt() and 0xFF
            while (marker == 0xFF && offset + 2 < bytes.size) {
                offset++
                marker = bytes[offset + 1].toInt() and 0xFF
            }
            if (marker == 0xD9 || marker == 0xDA) break
            if (marker == 0x00 || marker in 0xD0..0xD8) {
                offset += 2
                continue
            }
            if (offset + 3 >= bytes.size) break
            val segLen = ((bytes[offset + 2].toInt() and 0xFF) shl 8) or (bytes[offset + 3].toInt() and 0xFF)
            if (segLen < 2 || offset + 2 + segLen > bytes.size) break
            val isSof = marker in 0xC0..0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC
            if (isSof && offset + 8 < bytes.size) {
                val h = ((bytes[offset + 5].toInt() and 0xFF) shl 8) or (bytes[offset + 6].toInt() and 0xFF)
                val w = ((bytes[offset + 7].toInt() and 0xFF) shl 8) or (bytes[offset + 8].toInt() and 0xFF)
                if (w > 0 && h > 0) {
                    return ImageHeaderMeta(format = "jpeg", widthPx = w, heightPx = h)
                }
            }
            offset += 2 + segLen
        }
        throw GradleException("[M4 Asset Magic Error] '$relPath' has invalid JPEG stream (no SOF dimension marker).")
    }

    private fun parseWebp(bytes: ByteArray, relPath: String): ImageHeaderMeta {
        if (bytes.size < 30 ||
            String(bytes, 0, 4, StandardCharsets.US_ASCII) != "RIFF" ||
            String(bytes, 8, 4, StandardCharsets.US_ASCII) != "WEBP"
        ) {
            throw GradleException(
                "[M4 Asset Magic Error] '$relPath' failed WebP magic-byte verification (expected RIFF....WEBP)."
            )
        }
        return when (val chunk = String(bytes, 12, 4, StandardCharsets.US_ASCII)) {
            "VP8X" -> {
                val flags = bytes[20].toInt() and 0xFF
                val animated = (flags and 0x02) != 0
                val w = 1 + ((bytes[24].toInt() and 0xFF) or
                    ((bytes[25].toInt() and 0xFF) shl 8) or
                    ((bytes[26].toInt() and 0xFF) shl 16))
                val h = 1 + ((bytes[27].toInt() and 0xFF) or
                    ((bytes[28].toInt() and 0xFF) shl 8) or
                    ((bytes[29].toInt() and 0xFF) shl 16))
                ImageHeaderMeta(format = "webp", widthPx = w, heightPx = h, animated = animated)
            }
            "VP8L" -> {
                if ((bytes[20].toInt() and 0xFF) != 0x2F) {
                    throw GradleException("[M4 Asset Magic Error] '$relPath' invalid WebP VP8L signature.")
                }
                val bits = (bytes[21].toInt() and 0xFF) or
                    ((bytes[22].toInt() and 0xFF) shl 8) or
                    ((bytes[23].toInt() and 0xFF) shl 16) or
                    ((bytes[24].toInt() and 0xFF) shl 24)
                val w = (bits and 0x3FFF) + 1
                val h = ((bits ushr 14) and 0x3FFF) + 1
                ImageHeaderMeta(format = "webp", widthPx = w, heightPx = h)
            }
            "VP8 " -> {
                val w = ((bytes[26].toInt() and 0xFF) or ((bytes[27].toInt() and 0xFF) shl 8)) and 0x3FFF
                val h = ((bytes[28].toInt() and 0xFF) or ((bytes[29].toInt() and 0xFF) shl 8)) and 0x3FFF
                if (w <= 0 || h <= 0) {
                    throw GradleException("[M4 Asset Magic Error] '$relPath' invalid WebP VP8 dimensions.")
                }
                ImageHeaderMeta(format = "webp", widthPx = w, heightPx = h)
            }
            else -> throw GradleException("[M4 Asset Magic Error] '$relPath' unknown WebP chunk '$chunk'.")
        }
    }

    private fun parseGif(bytes: ByteArray, relPath: String): ImageHeaderMeta {
        if (bytes.size < 10) {
            throw GradleException("[M4 Asset Magic Error] '$relPath' truncated GIF (< 10 bytes).")
        }
        val sig = String(bytes, 0, 6, StandardCharsets.US_ASCII)
        if (sig != "GIF87a" && sig != "GIF89a") {
            throw GradleException(
                "[M4 Asset Magic Error] '$relPath' failed GIF magic-byte verification (expected GIF87a or GIF89a)."
            )
        }
        val w = (bytes[6].toInt() and 0xFF) or ((bytes[7].toInt() and 0xFF) shl 8)
        val h = (bytes[8].toInt() and 0xFF) or ((bytes[9].toInt() and 0xFF) shl 8)
        return ImageHeaderMeta(format = "gif", widthPx = w, heightPx = h, animated = true)
    }

    private fun parseLottieJson(bytes: ByteArray, relPath: String): ImageHeaderMeta {
        val text = String(bytes, StandardCharsets.UTF_8).trim()
        if (!text.startsWith("{") || !text.endsWith("}") ||
            !LOTTIE_KEY_V.containsMatchIn(text) ||
            !LOTTIE_KEY_FR.containsMatchIn(text) ||
            !LOTTIE_KEY_LAYERS.containsMatchIn(text)
        ) {
            throw GradleException(
                "[M4 Asset Magic Error] '$relPath' is not a valid Lottie animation JSON (missing required 'v', 'fr', or 'layers' fields)."
            )
        }
        val w = LOTTIE_W.find(text)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        val h = LOTTIE_H.find(text)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        return ImageHeaderMeta(format = "lottie", widthPx = w, heightPx = h, animated = true)
    }

    private val COMPLEX_SVG_REGEX = Regex(
        """<\s*(filter|feGaussianBlur|feColorMatrix|feDropShadow|feBlend|pattern|mask|foreignObject|image|text)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val LOTTIE_KEY_V = Regex(""""v"\s*:\s*"[^"]+"""")
    private val LOTTIE_KEY_FR = Regex(""""fr"\s*:\s*\d+""")
    private val LOTTIE_KEY_LAYERS = Regex(""""layers"\s*:\s*\[""")
    private val LOTTIE_W = Regex(""""w"\s*:\s*(\d+)""")
    private val LOTTIE_H = Regex(""""h"\s*:\s*(\d+)""")
}

/**
 * PLAN.md Section 7.5 Step 3 — Static security & offline completeness scanner for `html/` and `script/`.
 * - Rejects `http://`, `https://`, and protocol-relative `//` URLs.
 * - Rejects `fetch`, `XMLHttpRequest`, `WebSocket`, and `import()`.
 * - Rejects JavaScript inside `html/` templates (`allowJavaScript = false`).
 * - Verifies every referenced local relative file physically exists inside the template directory.
 */
object HtmlAndScriptStaticScanner {

    private val ALLOWED_XML_NAMESPACES = listOf(
        "http://www.w3.org/2000/svg",
        "http://www.w3.org/1999/xhtml",
        "http://www.w3.org/1999/xlink",
    )

    private val HTTP_URL_REGEX = Regex("""(?i)\bhttps?://[^\s"'<>)]+""")
    private val PROTO_REL_ATTR_REGEX = Regex("""(?i)\b(?:src|href|action|poster|data)\s*=\s*["']\s*//[^\s"']+""")
    private val PROTO_REL_CSS_REGEX = Regex("""(?i)url\(\s*["']?\s*//[^)"']+""")
    private val PROTO_REL_JS_STR_REGEX = Regex("""["']\s*//[A-Za-z0-9._-]+/[^"']*["']""")

    private val FORBIDDEN_JS_APIS = listOf(
        Regex("""\bfetch\s*\(""") to "fetch()",
        Regex("""\bXMLHttpRequest\b""") to "XMLHttpRequest",
        Regex("""\bWebSocket\b""") to "WebSocket",
        Regex("""(?<![A-Za-z0-9_.$])import\s*\(""") to "dynamic import()",
    )

    private val SCRIPT_TAG_REGEX = Regex("""(?i)<\s*script\b""")
    private val INLINE_EVENT_REGEX = Regex("""(?i)\bon[a-z]+\s*=""")
    private val JAVASCRIPT_URI_REGEX = Regex("""(?i)\b(?:href|src)\s*=\s*["']\s*javascript:""")

    private val HTML_REF_REGEX = Regex("""(?i)\b(?:src|href|poster)\s*=\s*["']([^"']+)["']""")
    private val CSS_URL_REGEX = Regex("""(?i)url\(\s*["']?([^)"']+)["']?\s*\)""")

    fun scanTemplateDirectory(
        templateDir: File,
        logicalPrefix: String,
        allowJavaScript: Boolean,
    ) {
        val indexFile = File(templateDir, "index.html")
        if (!indexFile.isFile) {
            throw GradleException(
                "[M4 HTML/Script Error] '$logicalPrefix' must contain an 'index.html' entry file."
            )
        }

        val canonicalRoot = templateDir.canonicalFile
        val allFiles = templateDir.walkTopDown().filter { it.isFile }.toList()

        for (file in allFiles) {
            val rel = "$logicalPrefix/${file.relativeTo(templateDir).invariantSeparatorsPath}"
            val ext = file.extension.lowercase()

            if (!allowJavaScript && ext in setOf("js", "mjs")) {
                throw GradleException(
                    "[M4 HTML Sandbox Violation] JavaScript file '$rel' is forbidden inside html/ templates " +
                        "(move interactive JS animations to script/ per PLAN.md 7.1 & 7.6)."
                )
            }

            if (ext in setOf("html", "htm", "css", "js", "mjs", "svg")) {
                val raw = file.readText(StandardCharsets.UTF_8)
                var sanitizedForUrl = raw
                for (ns in ALLOWED_XML_NAMESPACES) {
                    sanitizedForUrl = sanitizedForUrl.replace(ns, "urn:w3c-allowed-ns")
                }

                HTTP_URL_REGEX.find(sanitizedForUrl)?.let { hit ->
                    throw GradleException(
                        "[M4 Offline HTML Violation] External URL '${hit.value}' is forbidden in '$rel' (PLAN.md 7.5)."
                    )
                }
                if (PROTO_REL_ATTR_REGEX.containsMatchIn(sanitizedForUrl) ||
                    PROTO_REL_CSS_REGEX.containsMatchIn(sanitizedForUrl) ||
                    PROTO_REL_JS_STR_REGEX.containsMatchIn(sanitizedForUrl)
                ) {
                    throw GradleException(
                        "[M4 Offline HTML Violation] Protocol-relative external URL '//...' is forbidden in '$rel' (PLAN.md 7.5)."
                    )
                }

                for ((apiRegex, apiName) in FORBIDDEN_JS_APIS) {
                    if (apiRegex.containsMatchIn(raw)) {
                        throw GradleException(
                            "[M4 Offline Script Violation] Forbidden network/dynamic API '$apiName' in '$rel' (PLAN.md 7.5)."
                        )
                    }
                }

                if (!allowJavaScript && ext in setOf("html", "htm")) {
                    if (SCRIPT_TAG_REGEX.containsMatchIn(raw) ||
                        INLINE_EVENT_REGEX.containsMatchIn(raw) ||
                        JAVASCRIPT_URI_REGEX.containsMatchIn(raw)
                    ) {
                        throw GradleException(
                            "[M4 HTML Sandbox Violation] JavaScript (<script> / inline handlers) is forbidden in '$rel'. " +
                                "Only script/ assets may enable JavaScript (PLAN.md 7.6)."
                        )
                    }
                }

                // Verify local file references exist within templateDir
                val refs = buildList {
                    if (ext in setOf("html", "htm")) {
                        HTML_REF_REGEX.findAll(raw).forEach { add(it.groupValues[1].trim()) }
                    }
                    if (ext in setOf("html", "htm", "css")) {
                        CSS_URL_REGEX.findAll(raw).forEach { add(it.groupValues[1].trim()) }
                    }
                }

                for (rawRef in refs) {
                    val cleanRef = rawRef
                        .substringBefore('#')
                        .substringBefore('?')
                        .trim()
                    if (cleanRef.isEmpty() ||
                        cleanRef.startsWith("data:", ignoreCase = true) ||
                        cleanRef.startsWith("urn:", ignoreCase = true)
                    ) {
                        continue
                    }
                    if (cleanRef.startsWith("/")) {
                        throw GradleException(
                            "[M4 HTML Reference Error] Absolute path '$rawRef' in '$rel' is forbidden; use relative paths within '$logicalPrefix/'."
                        )
                    }
                    val resolved = File(file.parentFile, cleanRef).canonicalFile
                    if (!resolved.path.startsWith(canonicalRoot.path + File.separator) && resolved != canonicalRoot) {
                        throw GradleException(
                            "[M4 HTML Traversal Error] Reference '$rawRef' in '$rel' escapes template directory '$logicalPrefix/'."
                        )
                    }
                    if (!resolved.isFile) {
                        throw GradleException(
                            "[M4 Missing Local Asset] Referenced file '$rawRef' in '$rel' does not exist inside '$logicalPrefix/' (PLAN.md 7.5)."
                        )
                    }
                }
            }
        }
    }
}
