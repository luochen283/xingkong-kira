package dev.planetarium.sky.kernel

import dev.planetarium.sky.capabilities.security.AtomicFileIo
import dev.planetarium.sky.capabilities.security.LogRedactor
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.io.PrintWriter
import java.io.StringWriter
import java.nio.charset.StandardCharsets

@Serializable
data class CrashRecordEntry(
    val timestampEpochMs: Long,
    val bootSessionId: Long,
    val attributedPluginId: String? = null,
    val origin: String, // "UNCAUGHT_THREAD" | "PLUGIN_COROUTINE" | "ACTIVATION" | "MIGRATION"
    val exceptionType: String,
    val redactedMessage: String,
    val redactedTopStack: String,
)

@Serializable
internal data class PluginCrashCountersDto(
    val recentCrashTimestampsByPlugin: Map<String, List<Long>> = emptyMap(),
    val consecutiveStartupCrashesByPlugin: Map<String, Int> = emptyMap(),
    val lastCrashedBootSessionByPlugin: Map<String, Long> = emptyMap(),
)

data class CrashAttributionOutcome(
    val record: CrashRecordEntry,
    val newlyQuarantinedPluginId: String?,
    val quarantineReason: String?,
)

/**
 * PLAN.md Section 6.3 — Plugin Crash Attribution, `fsync` Crash Ledger, & Automatic Quarantine Engine:
 *
 * 1. Scans the full exception + cause stack chain for the first frame matching
 *    `dev.planetarium.sky.plugin.<id>.` (or accepts an explicit `pluginId` from a plugin's
 *    `CoroutineExceptionHandler`).
 * 2. Appends a redacted JSONL crash record to `filesDir/logs/crash_ledger.jsonl` and calls `fd.sync()`
 *    immediately so records survive imminent process termination.
 * 3. Enforces exact `PLAN.md` 6.3 auto-quarantine rules:
 *    - Same plugin crashes `>= 2` times within 10 minutes (`600_000 ms`), OR
 *    - Same plugin crashes on `>= 3` consecutive app boot sessions
 *    -> transitions plugin to `QUARANTINED` in [PluginControlStore] with a clear diagnostic reason.
 */
class CrashAttributionEngine(
    private val filesDir: File,
    private val controlStore: PluginControlStore,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    companion object {
        const val TEN_MINUTES_MS = 10L * 60L * 1000L
        const val WINDOW_CRASH_THRESHOLD = 2
        const val CONSECUTIVE_BOOT_CRASH_THRESHOLD = 3
        private const val MAX_LEDGER_LINES = 120
        private val PLUGIN_PACKAGE_REGEX = Regex("""^dev\.planetarium\.sky\.plugin\.([a-z][a-z0-9_]{1,31})\.""")

        private val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

        /**
         * Inspects the throwable and its cause chain to attribute a crash to a plugin ID
         * if any stack frame originates in `dev.planetarium.sky.plugin.<id>.*`.
         */
        fun attributePluginFromThrowable(
            throwable: Throwable,
            knownPluginIds: Set<String>? = null,
        ): String? {
            val visited = HashSet<Throwable>()
            var cur: Throwable? = throwable
            while (cur != null && visited.add(cur)) {
                for (frame in cur.stackTrace) {
                    val m = PLUGIN_PACKAGE_REGEX.find(frame.className) ?: continue
                    val candidate = m.groupValues[1]
                    if (knownPluginIds == null || candidate in knownPluginIds) {
                        return candidate
                    }
                }
                cur = cur.cause
            }
            return null
        }
    }

    private val logsDir = File(filesDir, "logs")
    private val ledgerFile = File(logsDir, "crash_ledger.jsonl")
    private val countersFile = File(filesDir, "kernel/plugin_crash_counters.json")

    @Synchronized
    fun recordCrashAndEvaluateQuarantine(
        throwable: Throwable,
        origin: String,
        bootSessionId: Long,
        explicitPluginId: String? = null,
        knownPluginIds: Set<String>? = null,
        isStartupWindow: Boolean = false,
    ): CrashAttributionOutcome {
        val now = clock()
        val attributedId = explicitPluginId
            ?: attributePluginFromThrowable(throwable, knownPluginIds)

        val sw = StringWriter()
        throwable.printStackTrace(PrintWriter(sw))
        val redactedStack = sw.toString()
            .lineSequence()
            .take(16)
            .joinToString("\n") { LogRedactor.redact(it) }

        val entry = CrashRecordEntry(
            timestampEpochMs = now,
            bootSessionId = bootSessionId,
            attributedPluginId = attributedId,
            origin = origin,
            exceptionType = throwable.javaClass.name,
            redactedMessage = LogRedactor.redact(throwable.message ?: "(no message)"),
            redactedTopStack = redactedStack,
        )

        appendLedgerWithFsync(entry)

        if (attributedId == null) {
            return CrashAttributionOutcome(
                record = entry,
                newlyQuarantinedPluginId = null,
                quarantineReason = null,
            )
        }

        val counters = readCounters()
        val windowCutoff = now - TEN_MINUTES_MS
        val updatedRecent = counters.recentCrashTimestampsByPlugin.toMutableMap()
        val pluginTimes = (updatedRecent[attributedId].orEmpty().filter { it >= windowCutoff } + now)
            .takeLast(16)
        updatedRecent[attributedId] = pluginTimes

        val updatedConsecutive = counters.consecutiveStartupCrashesByPlugin.toMutableMap()
        val updatedLastSession = counters.lastCrashedBootSessionByPlugin.toMutableMap()
        if (isStartupWindow) {
            val prevSession = updatedLastSession[attributedId]
            if (prevSession != bootSessionId) {
                val nextCount = (updatedConsecutive[attributedId] ?: 0) + 1
                updatedConsecutive[attributedId] = nextCount
                updatedLastSession[attributedId] = bootSessionId
            }
        }

        writeCounters(
            PluginCrashCountersDto(
                recentCrashTimestampsByPlugin = updatedRecent,
                consecutiveStartupCrashesByPlugin = updatedConsecutive,
                lastCrashedBootSessionByPlugin = updatedLastSession,
            )
        )

        val consecutiveCount = updatedConsecutive[attributedId] ?: 0
        val quarantineReason = when {
            pluginTimes.size >= WINDOW_CRASH_THRESHOLD ->
                "10 分钟内连续异常 ${pluginTimes.size} 次 (${entry.exceptionType})，内核已自动隔离"
            consecutiveCount >= CONSECUTIVE_BOOT_CRASH_THRESHOLD ->
                "连续 $consecutiveCount 次启动期崩溃 (${entry.exceptionType})，内核已自动隔离"
            else -> null
        }

        if (quarantineReason != null) {
            val state = controlStore.load()
            val nextQuarantined = state.quarantinedIds + attributedId
            val nextReasons = state.quarantineReasons + (attributedId to quarantineReason)
            controlStore.saveState(
                state.copy(
                    quarantinedIds = nextQuarantined,
                    quarantineReasons = nextReasons,
                )
            )
        }

        return CrashAttributionOutcome(
            record = entry,
            newlyQuarantinedPluginId = if (quarantineReason != null) attributedId else null,
            quarantineReason = quarantineReason,
        )
    }

    /**
     * Resets startup consecutive crash counters once the app completes its 10-second healthy boot window.
     */
    @Synchronized
    fun onHealthyBootReached() {
        val counters = readCounters()
        if (counters.consecutiveStartupCrashesByPlugin.isNotEmpty()) {
            writeCounters(counters.copy(consecutiveStartupCrashesByPlugin = emptyMap()))
        }
    }

    /**
     * Clears crash counters for [pluginId] when the user manually unquarantines it in Settings.
     */
    @Synchronized
    fun clearCountersForPlugin(pluginId: String) {
        val counters = readCounters()
        writeCounters(
            PluginCrashCountersDto(
                recentCrashTimestampsByPlugin = counters.recentCrashTimestampsByPlugin - pluginId,
                consecutiveStartupCrashesByPlugin = counters.consecutiveStartupCrashesByPlugin - pluginId,
                lastCrashedBootSessionByPlugin = counters.lastCrashedBootSessionByPlugin - pluginId,
            )
        )
    }

    @Synchronized
    fun readRecentCrashLedger(limit: Int = 30): List<CrashRecordEntry> {
        if (!ledgerFile.isFile) return emptyList()
        return runCatching {
            ledgerFile.readLines(StandardCharsets.UTF_8)
                .filter { it.isNotBlank() }
                .takeLast(limit)
                .mapNotNull { line ->
                    runCatching {
                        json.decodeFromString(CrashRecordEntry.serializer(), line)
                    }.getOrNull()
                }
        }.getOrDefault(emptyList())
    }

    private fun appendLedgerWithFsync(entry: CrashRecordEntry) {
        logsDir.mkdirs()
        val line = json.encodeToString(CrashRecordEntry.serializer(), entry) + "\n"
        val bytes = line.toByteArray(StandardCharsets.UTF_8)
        FileOutputStream(ledgerFile, true).use { fos ->
            fos.write(bytes)
            fos.flush()
            runCatching { fos.fd.sync() }
        }
        // Compact ledger if it exceeds MAX_LEDGER_LINES
        runCatching {
            val lines = ledgerFile.readLines(StandardCharsets.UTF_8).filter { it.isNotBlank() }
            if (lines.size > MAX_LEDGER_LINES) {
                val trimmed = lines.takeLast(MAX_LEDGER_LINES).joinToString("\n", postfix = "\n")
                AtomicFileIo.writeBytesAtomic(ledgerFile, trimmed.toByteArray(StandardCharsets.UTF_8))
            }
        }
    }

    private fun readCounters(): PluginCrashCountersDto {
        if (!countersFile.isFile) return PluginCrashCountersDto()
        return runCatching {
            json.decodeFromString(
                PluginCrashCountersDto.serializer(),
                countersFile.readText(StandardCharsets.UTF_8),
            )
        }.getOrDefault(PluginCrashCountersDto())
    }

    private fun writeCounters(dto: PluginCrashCountersDto) {
        runCatching {
            val bytes = json.encodeToString(PluginCrashCountersDto.serializer(), dto)
                .toByteArray(StandardCharsets.UTF_8)
            AtomicFileIo.writeBytesAtomic(countersFile, bytes)
        }
    }
}
