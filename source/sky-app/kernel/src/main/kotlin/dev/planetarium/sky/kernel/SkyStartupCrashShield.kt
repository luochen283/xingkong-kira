package dev.planetarium.sky.kernel

import android.content.Context
import android.os.Build
import dev.planetarium.sky.capabilities.security.AtomicFileIo
import dev.planetarium.sky.capabilities.security.LogRedactor
import dev.planetarium.sky.kernel.compat.ExitClassification
import dev.planetarium.sky.kernel.compat.HistoricalExitSummary
import dev.planetarium.sky.kernel.compat.ProcessExitReasonReader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

@Serializable
data class StartupCrashReport(
    val timestampUtc: String,
    val lastStage: String,
    val attributedPluginId: String? = null,
    val exceptionType: String,
    val redactedMessage: String,
    val redactedStackPreview: String,
    val deviceSummary: String,
    val consecutiveFailures: Int,
) {
    fun toPlainReportText(): String = buildString {
        appendLine("=== kira (dev.planetarium.sky) 启动与崩溃脱敏诊断报告 ===")
        appendLine("时间(UTC): $timestampUtc")
        appendLine("设备环境: $deviceSummary")
        appendLine("中断阶段: $lastStage (连续异常未稳态启动次数: $consecutiveFailures)")
        if (!attributedPluginId.isNullOrBlank()) {
            appendLine("归因插件: $attributedPluginId")
        }
        appendLine("异常类型: $exceptionType")
        appendLine("异常摘要: $redactedMessage")
        appendLine("--- 关键调用栈 (Top Frames) ---")
        append(redactedStackPreview)
    }
}

@Serializable
internal data class StartupProgressMarker(
    val bootSessionId: Long = 0L,
    val inProgress: Boolean = false,
    val crashedDuringBoot: Boolean = false,
    val lastStage: String = "NONE",
    val consecutiveUnfinishedBoots: Int = 0,
)

/**
 * PLAN.md Section 6.3 — Cold-Start Crash Shield, 10-Second Stability Marker, & Safe Mode Trigger:
 *
 * 1. Tracks boot stages (`APP_ON_CREATE` -> `SECURITY_VERIFY` -> `KERNEL_BOOTSTRAP` ->
 *    `ACTIVITY_ON_CREATE` -> `WEBSHELL_MOUNTED` -> 10s stability timer -> `BOOT_HEALTHY`).
 * 2. Distinguishes benign exits (`USER_REQUESTED` swipe-away, `LOW_MEMORY`) from real crashes on API 30+
 *    via [ProcessExitReasonReader] so swiping the app away within 10s does NOT falsely trigger Safe Mode.
 * 3. Enters Kernel Safe Mode automatically when `>= 3` consecutive launches fail to reach healthy boot (`PLAN.md` 6.3).
 * 4. Synchronously attributes uncaught exceptions via [CrashAttributionEngine] (`fsync` before process exit).
 */
object SkyStartupCrashShield {
    const val SAFE_MODE_CONSECUTIVE_BOOT_THRESHOLD = 3
    const val HEALTHY_STABILITY_WINDOW_MS = 10_000L

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val timerScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Volatile
    private var stabilityTimerJob: Job? = null

    @Volatile
    private var installed = false

    @Volatile
    private var currentStage: String = "INIT"

    @Volatile
    private var currentBootSessionId: Long = 0L

    @Volatile
    private var isBootHealthyNow: Boolean = false

    @Volatile
    var onHealthyBootCommittedHook: (() -> Unit)? = null

    @Volatile
    var crashLogSinkHook: ((level: String, tag: String, rawMessage: String) -> Unit)? = null

    @Volatile
    private var logDirRef: File? = null

    @Volatile
    private var crashEngineRef: CrashAttributionEngine? = null

    @Volatile
    private var recentProcessExits: List<HistoricalExitSummary> = emptyList()

    private val _pendingCrashReport = MutableStateFlow<StartupCrashReport?>(null)
    val pendingCrashReport: StateFlow<StartupCrashReport?> = _pendingCrashReport.asStateFlow()

    @Volatile
    var shouldAutoEnterSafeMode: Boolean = false
        private set

    fun getRecentProcessExits(): List<HistoricalExitSummary> = recentProcessExits

    fun attachCrashAttributionEngine(engine: CrashAttributionEngine) {
        crashEngineRef = engine
    }

    fun install(context: Context) {
        if (installed) return
        synchronized(this) {
            if (installed) return
            val appCtx = context.applicationContext
            val logDir = File(appCtx.filesDir, "logs").apply { mkdirs() }
            logDirRef = logDir

            recentProcessExits = ProcessExitReasonReader.readRecentExits(appCtx, maxNum = 5)
            val latestOsExit = recentProcessExits.firstOrNull()

            val markerFile = File(logDir, "startup_marker.json")
            val prevMarker = readMarker(markerFile)
            val nextConsecutive = computeNextConsecutiveFailures(prevMarker, latestOsExit)

            val crashFile = File(logDir, "last_startup_crash.json")
            if (crashFile.isFile) {
                val loaded = runCatching {
                    json.decodeFromString(
                        StartupCrashReport.serializer(),
                        crashFile.readText(StandardCharsets.UTF_8),
                    )
                }.getOrNull()
                _pendingCrashReport.value = loaded
            }

            shouldAutoEnterSafeMode = nextConsecutive >= SAFE_MODE_CONSECUTIVE_BOOT_THRESHOLD
            currentBootSessionId = System.currentTimeMillis()
            isBootHealthyNow = false
            currentStage = "APP_ON_CREATE"

            writeMarker(
                markerFile,
                StartupProgressMarker(
                    bootSessionId = currentBootSessionId,
                    inProgress = true,
                    crashedDuringBoot = false,
                    lastStage = currentStage,
                    consecutiveUnfinishedBoots = nextConsecutive,
                ),
            )

            val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
                runCatching {
                    recordUncaughtCrash(logDir, nextConsecutive + 1, throwable)
                }
                previousHandler?.uncaughtException(thread, throwable)
            }

            installed = true
        }
    }

    internal fun computeNextConsecutiveFailures(
        prevMarker: StartupProgressMarker,
        latestOsExit: HistoricalExitSummary?,
    ): Int {
        if (!prevMarker.inProgress) return 0
        if (!prevMarker.crashedDuringBoot &&
            latestOsExit?.classification == ExitClassification.BENIGN_USER_OR_SYSTEM
        ) {
            // User swiped the app away or LMK reclaimed background memory before 10s timer elapsed
            return prevMarker.consecutiveUnfinishedBoots
        }
        return prevMarker.consecutiveUnfinishedBoots + 1
    }

    fun markStage(stage: String) {
        currentStage = stage
        val dir = logDirRef ?: return
        runCatching {
            val markerFile = File(dir, "startup_marker.json")
            val prev = readMarker(markerFile)
            if (prev.inProgress) {
                writeMarker(markerFile, prev.copy(lastStage = stage))
            }
        }
    }

    /**
     * PLAN.md Section 6.3 — Starts the 10-second post-first-frame stability countdown.
     * Only when the process stays alive for 10 seconds after first frame is `BOOT_HEALTHY` committed
     * (and any `pre-restore/` cold backup rollback folder cleaned up per `PLAN.md` 6.5 Step 6).
     */
    fun scheduleHealthyBootAfterFirstFrame(
        stabilityDelayMs: Long = HEALTHY_STABILITY_WINDOW_MS,
        onHealthyCommitted: () -> Unit = {},
    ) {
        if (isBootHealthyNow) return
        markStage("FIRST_FRAME_RENDERED")
        stabilityTimerJob?.cancel()
        stabilityTimerJob = timerScope.launch {
            delay(stabilityDelayMs)
            markBootHealthy()
            runCatching { onHealthyCommitted() }
        }
    }

    fun markBootHealthy() {
        stabilityTimerJob?.cancel()
        isBootHealthyNow = true
        currentStage = "BOOT_HEALTHY"
        shouldAutoEnterSafeMode = false
        crashEngineRef?.onHealthyBootReached()
        runCatching { onHealthyBootCommittedHook?.invoke() }

        val dir = logDirRef ?: return
        runCatching {
            val markerFile = File(dir, "startup_marker.json")
            writeMarker(
                markerFile,
                StartupProgressMarker(
                    bootSessionId = currentBootSessionId,
                    inProgress = false,
                    crashedDuringBoot = false,
                    lastStage = "BOOT_HEALTHY",
                    consecutiveUnfinishedBoots = 0,
                ),
            )
        }
    }

    fun dismissCrashReport() {
        _pendingCrashReport.value = null
        shouldAutoEnterSafeMode = false
        val dir = logDirRef ?: return
        runCatching {
            File(dir, "last_startup_crash.json").delete()
        }
    }

    fun recordUncaughtCrashForTest(
        logDir: File,
        consecutiveFailures: Int,
        stage: String,
        throwable: Throwable,
    ): StartupCrashReport {
        currentStage = stage
        return recordUncaughtCrash(logDir, consecutiveFailures, throwable)
    }

    private fun recordUncaughtCrash(
        logDir: File,
        consecutiveFailures: Int,
        throwable: Throwable,
    ): StartupCrashReport {
        val outcome = crashEngineRef?.recordCrashAndEvaluateQuarantine(
            throwable = throwable,
            origin = "UNCAUGHT_THREAD",
            bootSessionId = currentBootSessionId,
            isStartupWindow = !isBootHealthyNow,
        )

        val markerFile = File(logDir, "startup_marker.json")
        val prevMarker = readMarker(markerFile)
        if (prevMarker.inProgress) {
            writeMarker(markerFile, prevMarker.copy(crashedDuringBoot = true))
        }

        val sw = StringWriter()
        throwable.printStackTrace(PrintWriter(sw))
        val topStack = sw.toString()
            .lineSequence()
            .take(18)
            .joinToString("\n") { LogRedactor.redact(it) }

        val report = StartupCrashReport(
            timestampUtc = DateTimeFormatter.ISO_INSTANT.format(Instant.now().atOffset(ZoneOffset.UTC)),
            lastStage = currentStage,
            attributedPluginId = outcome?.record?.attributedPluginId,
            exceptionType = throwable.javaClass.name,
            redactedMessage = LogRedactor.redact(throwable.message ?: "(no message)"),
            redactedStackPreview = topStack,
            deviceSummary = "${Build.MODEL} / API ${Build.VERSION.SDK_INT} / ${Build.SUPPORTED_ABIS?.firstOrNull().orEmpty()}",
            consecutiveFailures = consecutiveFailures,
        )

        val crashFile = File(logDir, "last_startup_crash.json")
        AtomicFileIo.writeBytesAtomic(
            crashFile,
            json.encodeToString(StartupCrashReport.serializer(), report).toByteArray(StandardCharsets.UTF_8),
        )

        runCatching {
            crashLogSinkHook?.invoke(
                "ERROR",
                "Kernel.CrashShield",
                "Uncaught crash at stage=${report.lastStage} plugin=${report.attributedPluginId ?: "host"}: ${report.exceptionType}: ${report.redactedMessage}",
            )
        }
        return report
    }

    private fun readMarker(file: File): StartupProgressMarker {
        if (!file.isFile) return StartupProgressMarker()
        return runCatching {
            json.decodeFromString(StartupProgressMarker.serializer(), file.readText(StandardCharsets.UTF_8))
        }.getOrDefault(StartupProgressMarker())
    }

    private fun writeMarker(file: File, marker: StartupProgressMarker) {
        runCatching {
            AtomicFileIo.writeBytesAtomic(
                file,
                json.encodeToString(StartupProgressMarker.serializer(), marker).toByteArray(StandardCharsets.UTF_8),
            )
        }
    }
}
