package dev.planetarium.sky.capabilities.security

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * PLAN.md Section 5.6 — Central Log Redactor & Size-Rotating Local Log Ring.
 *
 * Guarantees:
 * 1. Release builds (`isDebugBuild == false`) drop `DEBUG` logs completely.
 * 2. Every log line is scrubbed BEFORE writing to memory, disk, or logcat:
 *    - Bearer / JWT / API tokens (`Bearer ...`, `eyJ...`, `sk-...`, `token=...`)
 *    - Mainland (`1[3-9]\d{9}`) & Taiwan (`09\d{8}`) mobile numbers
 *    - 18-digit Mainland ID cards & Taiwan National IDs (`[A-Z][1289]\d{8}`)
 *    - Email addresses
 *    - Long hexadecimal (`>= 32` chars) & Base64 (`>= 32` chars) secret blobs
 * 3. Local size-bounded rotation (`maxBytesPerFile` x `maxFiles`), never uploaded over network.
 */
object LogRedactor {

    private val JWT_REGEX = Regex("""\beyJ[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}\b""")
    private val BEARER_OR_KEY_REGEX = Regex(
        """(?i)\b(bearer\s+[A-Za-z0-9._~+/=-]{8,}|sk-[A-Za-z0-9_-]{12,}|(?:api[_-]?key|access[_-]?token|secret|password|passphrase)\s*[:=]\s*[^\s,;]+)""",
    )
    private val EMAIL_REGEX = Regex("""\b[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}\b""")
    // Order ID-card regexes BEFORE phone regexes so 18-digit IDs containing `13..19` substrings aren't partially matched as phones
    private val CN_ID_CARD_REGEX = Regex("""(?<!\d)[1-9]\d{5}(?:19|20)\d{2}(?:0[1-9]|1[0-2])(?:0[1-9]|[12]\d|3[01])\d{3}[0-9Xx](?!\d)""")
    private val TW_ID_CARD_REGEX = Regex("""\b[A-Z][1289]\d{8}\b""")
    private val CN_PHONE_REGEX = Regex("""(?<!\d)(?:\+?86[- ]?)?1[3-9]\d{9}(?!\d)""")
    private val TW_PHONE_REGEX = Regex("""(?<!\d)(?:\+?886[- ]?0?|0)9\d{2}[- ]?\d{3}[- ]?\d{3}(?!\d)""")
    private val LONG_HEX_REGEX = Regex("""\b[0-9a-fA-F]{32,}\b""")
    private val LONG_BASE64_REGEX = Regex("""(?<![A-Za-z0-9+/=])[A-Za-z0-9+/]{32,}={0,2}(?![A-Za-z0-9+/=])""")

    fun redact(raw: String): String {
        if (raw.isEmpty()) return raw
        var s = raw
        s = JWT_REGEX.replace(s, "[REDACTED:JWT]")
        s = BEARER_OR_KEY_REGEX.replace(s, "[REDACTED:TOKEN]")
        s = EMAIL_REGEX.replace(s, "[REDACTED:EMAIL]")
        s = CN_ID_CARD_REGEX.replace(s, "[REDACTED:ID_CARD]")
        s = TW_ID_CARD_REGEX.replace(s, "[REDACTED:ID_CARD]")
        s = CN_PHONE_REGEX.replace(s, "[REDACTED:PHONE]")
        s = TW_PHONE_REGEX.replace(s, "[REDACTED:PHONE]")
        s = LONG_HEX_REGEX.replace(s, "[REDACTED:HEX]")
        s = LONG_BASE64_REGEX.replace(s) { match ->
            val v = match.value
            // Avoid redacting pure English/package identifiers that lack digits/+ or /
            val looksLikeBlob = v.any { it.isDigit() || it == '+' || it == '/' || it == '=' }
            if (looksLikeBlob) "[REDACTED:B64]" else v
        }
        return s
    }
}

data class SanitizedLogEntry(
    val timestampIso: String,
    val level: String,
    val tag: String,
    val message: String,
) {
    fun formatLine(): String = "$timestampIso [$level] $tag: $message"
}

class RotatingSanitizedLogStore(
    private val logDir: File,
    private val isDebugBuild: Boolean,
    private val maxBytesPerFile: Long = 128L * 1024L,
    private val maxFiles: Int = 3,
    private val maxRecentInMemory: Int = 200,
    private val platformSink: (level: String, tag: String, scrubbedLine: String) -> Unit = { _, _, _ -> },
) {
    private val lock = Any()
    private val recentBuffer = ArrayDeque<SanitizedLogEntry>()
    private val _recentEntries = MutableStateFlow<List<SanitizedLogEntry>>(emptyList())
    val recentEntries: StateFlow<List<SanitizedLogEntry>> = _recentEntries.asStateFlow()

    init {
        synchronized(lock) {
            logDir.mkdirs()
            loadTailFromDiskLocked()
        }
    }

    fun append(level: String, tag: String, rawMessage: String, isSensitivePlugin: Boolean = false) {
        val normLevel = level.uppercase()
        // PLAN.md 5.6: Release builds never output DEBUG level logs
        if (!isDebugBuild && normLevel == "DEBUG") {
            return
        }

        val scrubbedMsg = if (isSensitivePlugin) {
            "[SENSITIVE_PLUGIN] ${LogRedactor.redact(rawMessage)}"
        } else {
            LogRedactor.redact(rawMessage)
        }
        val cleanTag = LogRedactor.redact(tag)
        val ts = DateTimeFormatter.ISO_INSTANT.format(Instant.now().atOffset(ZoneOffset.UTC))
        val entry = SanitizedLogEntry(
            timestampIso = ts,
            level = normLevel,
            tag = cleanTag,
            message = scrubbedMsg,
        )

        synchronized(lock) {
            if (recentBuffer.size >= maxRecentInMemory) {
                recentBuffer.removeFirst()
            }
            recentBuffer.addLast(entry)
            _recentEntries.value = recentBuffer.toList()
            appendLineToRotatingFilesLocked(entry.formatLine() + "\n")
        }

        platformSink(normLevel, cleanTag, scrubbedMsg)
    }

    fun exportAllScrubbedText(): String = synchronized(lock) {
        buildString {
            for (idx in (maxFiles - 1) downTo 0) {
                val f = logFile(idx)
                if (f.isFile) {
                    append(f.readText(StandardCharsets.UTF_8))
                }
            }
        }
    }

    fun clearLogs() = synchronized(lock) {
        recentBuffer.clear()
        _recentEntries.value = emptyList()
        for (idx in 0 until maxFiles) {
            runCatching { logFile(idx).delete() }
        }
    }

    fun totalDiskBytes(): Long = synchronized(lock) {
        (0 until maxFiles).sumOf { idx ->
            val f = logFile(idx)
            if (f.isFile) f.length() else 0L
        }
    }

    private fun logFile(index: Int): File = File(logDir, "sky-log-$index.log")

    private fun appendLineToRotatingFilesLocked(line: String) {
        logDir.mkdirs()
        val bytes = line.toByteArray(StandardCharsets.UTF_8)
        val active = logFile(0)
        if (active.isFile && active.length() + bytes.size > maxBytesPerFile) {
            rotateLocked()
        }
        active.appendBytes(bytes)
    }

    private fun rotateLocked() {
        val oldest = logFile(maxFiles - 1)
        if (oldest.exists()) {
            oldest.delete()
        }
        for (idx in (maxFiles - 2) downTo 0) {
            val src = logFile(idx)
            if (src.exists()) {
                src.renameTo(logFile(idx + 1))
            }
        }
    }

    private fun loadTailFromDiskLocked() {
        val active = logFile(0)
        if (!active.isFile) return
        val lines = active.readLines(StandardCharsets.UTF_8).takeLast(maxRecentInMemory)
        for (line in lines) {
            if (line.isBlank()) continue
            recentBuffer.addLast(
                SanitizedLogEntry(
                    timestampIso = line.substringBefore(" [", missingDelimiterValue = ""),
                    level = line.substringAfter("[", missingDelimiterValue = "INFO").substringBefore("]"),
                    tag = line.substringAfter("] ", missingDelimiterValue = "Kernel").substringBefore(":"),
                    message = line.substringAfter(": ", missingDelimiterValue = line),
                )
            )
        }
        _recentEntries.value = recentBuffer.toList()
    }
}
