package dev.planetarium.sky.capabilities.scheduler

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.core.app.AlarmManagerCompat
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dev.planetarium.sky.pluginapi.BackgroundPolicy
import dev.planetarium.sky.pluginapi.ExactScheduleOutcome
import dev.planetarium.sky.pluginapi.PluginManifestMeta
import dev.planetarium.sky.pluginapi.PluginTaskQuotaSnapshot
import dev.planetarium.sky.pluginapi.TaskExecutionContext
import dev.planetarium.sky.pluginapi.TaskResult
import dev.planetarium.sky.pluginapi.TaskScheduler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

@Serializable
data class PersistedExactAlarm(
    val pluginId: String,
    val alarmId: String,
    val taskType: String,
    val triggerAtEpochMillis: Long,
    val params: Map<String, String> = emptyMap(),
    val cancelOnDeactivate: Boolean = false,
)

@Serializable
data class PersistedDeferrableRecord(
    val pluginId: String,
    val taskId: String,
    val taskType: String,
    val periodic: Boolean,
    val intervalMinutes: Long = 0L,
    val cancelOnDeactivate: Boolean = false,
)

@Serializable
data class PersistedPluginQuota(
    val pluginId: String,
    val deferrableRunCount: Long = 0L,
    val exactRunCount: Long = 0L,
    val failureCount: Long = 0L,
    val totalDurationMs: Long = 0L,
    val lastRunEpochMs: Long = 0L,
    val lastSummary: String = "",
)

@Serializable
data class BackgroundSelfTestState(
    val status: String = "IDLE", // IDLE, RUNNING, COMPLETED
    val startedAtEpochMs: Long = 0L,
    val delayMinutes: Long = 15L,
    val deferrableTargetEpochMs: Long = 0L,
    val deferrableActualEpochMs: Long = 0L,
    val exactScheduledExact: Boolean = true,
    val exactTargetEpochMs: Long = 0L,
    val exactActualEpochMs: Long = 0L,
) {
    fun formatReportNote(): String {
        if (status == "IDLE" || startedAtEpochMs <= 0L) {
            return "尚未执行后台定时测试"
        }
        val defPart = if (deferrableActualEpochMs > 0L) {
            val driftSec = (deferrableActualEpochMs - deferrableTargetEpochMs) / 1000L
            "可延迟任务已触发（偏差 ${formatDriftSeconds(driftSec)}）"
        } else {
            "可延迟任务等待触发"
        }
        val exactPart = if (exactActualEpochMs > 0L) {
            val driftSec = (exactActualEpochMs - exactTargetEpochMs) / 1000L
            val modeLabel = if (exactScheduledExact) "精确定时" else "定时回退"
            "${modeLabel}已触发（偏差 ${formatDriftSeconds(driftSec)}）"
        } else {
            "精确定时等待触发"
        }
        return "$defPart；$exactPart"
    }

    companion object {
        private fun formatDriftSeconds(sec: Long): String = when {
            sec in -2L..2L -> "${sec}s/准时"
            sec > 0L -> "+${sec}s"
            else -> "${sec}s"
        }
    }
}

@Serializable
private data class SchedulerPersistedState(
    val exactAlarms: Map<String, PersistedExactAlarm> = emptyMap(),
    val deferrableTasks: Map<String, PersistedDeferrableRecord> = emptyMap(),
    val checkpoints: Map<String, String> = emptyMap(),
    val quotas: Map<String, PersistedPluginQuota> = emptyMap(),
    val selfTest: BackgroundSelfTestState = BackgroundSelfTestState(),
)

/**
 * Platform driver abstracting WorkManager & AlarmManager calls for deterministic unit testing
 * while executing 100% real OS scheduling in production.
 */
interface SchedulerPlatformDriver {
    fun canScheduleExactAlarms(): Boolean

    fun enqueueOneOffWork(
        pluginId: String,
        taskId: String,
        taskType: String,
        initialDelayMs: Long,
        params: Map<String, String>,
        replaceExisting: Boolean,
    )

    fun enqueuePeriodicWork(
        pluginId: String,
        taskId: String,
        taskType: String,
        intervalMinutes: Long,
        params: Map<String, String>,
        replaceExisting: Boolean,
    )

    fun cancelWorkForTask(pluginId: String, taskId: String)

    fun cancelAllWorkForPlugin(pluginId: String)

    fun setAlarm(
        pluginId: String,
        alarmId: String,
        taskType: String,
        triggerAtEpochMillis: Long,
        params: Map<String, String>,
        exact: Boolean,
    )

    fun cancelAlarm(pluginId: String, alarmId: String)
}

class AndroidSchedulerPlatformDriver(
    private val appContext: Context,
) : SchedulerPlatformDriver {

    override fun canScheduleExactAlarms(): Boolean {
        val am = appContext.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            am.canScheduleExactAlarms()
        } else {
            true
        }
    }

    override fun enqueueOneOffWork(
        pluginId: String,
        taskId: String,
        taskType: String,
        initialDelayMs: Long,
        params: Map<String, String>,
        replaceExisting: Boolean,
    ) {
        val input = buildWorkerData(pluginId, taskId, taskType, params)
        val req = OneTimeWorkRequestBuilder<SkyDeferrablePluginWorker>()
            .setInputData(input)
            .apply {
                if (initialDelayMs > 0L) {
                    setInitialDelay(initialDelayMs, TimeUnit.MILLISECONDS)
                }
            }
            .addTag(pluginWorkTag(pluginId))
            .addTag(taskWorkTag(pluginId, taskId))
            .build()

        val policy = if (replaceExisting) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP
        WorkManager.getInstance(appContext).enqueueUniqueWork(
            uniqueOneOffName(pluginId, taskId),
            policy,
            req,
        )
    }

    override fun enqueuePeriodicWork(
        pluginId: String,
        taskId: String,
        taskType: String,
        intervalMinutes: Long,
        params: Map<String, String>,
        replaceExisting: Boolean,
    ) {
        val input = buildWorkerData(pluginId, taskId, taskType, params)
        val req = PeriodicWorkRequestBuilder<SkyDeferrablePluginWorker>(
            intervalMinutes,
            TimeUnit.MINUTES,
        )
            .setInputData(input)
            .addTag(pluginWorkTag(pluginId))
            .addTag(taskWorkTag(pluginId, taskId))
            .build()

        val policy = if (replaceExisting) {
            ExistingPeriodicWorkPolicy.UPDATE
        } else {
            ExistingPeriodicWorkPolicy.KEEP
        }
        WorkManager.getInstance(appContext).enqueueUniquePeriodicWork(
            uniquePeriodicName(pluginId, taskId),
            policy,
            req,
        )
    }

    override fun cancelWorkForTask(pluginId: String, taskId: String) {
        val wm = WorkManager.getInstance(appContext)
        wm.cancelUniqueWork(uniqueOneOffName(pluginId, taskId))
        wm.cancelUniqueWork(uniquePeriodicName(pluginId, taskId))
        wm.cancelAllWorkByTag(taskWorkTag(pluginId, taskId))
    }

    override fun cancelAllWorkForPlugin(pluginId: String) {
        WorkManager.getInstance(appContext).cancelAllWorkByTag(pluginWorkTag(pluginId))
    }

    override fun setAlarm(
        pluginId: String,
        alarmId: String,
        taskType: String,
        triggerAtEpochMillis: Long,
        params: Map<String, String>,
        exact: Boolean,
    ) {
        val am = appContext.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val pi = buildAlarmPendingIntent(
            context = appContext,
            pluginId = pluginId,
            alarmId = alarmId,
            taskType = taskType,
            params = params,
            noCreate = false,
        ) ?: return

        if (exact) {
            AlarmManagerCompat.setExactAndAllowWhileIdle(
                am,
                AlarmManager.RTC_WAKEUP,
                triggerAtEpochMillis,
                pi,
            )
        } else {
            AlarmManagerCompat.setAndAllowWhileIdle(
                am,
                AlarmManager.RTC_WAKEUP,
                triggerAtEpochMillis,
                pi,
            )
        }
    }

    override fun cancelAlarm(pluginId: String, alarmId: String) {
        val am = appContext.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val pi = buildAlarmPendingIntent(
            context = appContext,
            pluginId = pluginId,
            alarmId = alarmId,
            taskType = "",
            params = emptyMap(),
            noCreate = true,
        )
        if (pi != null) {
            am.cancel(pi)
            pi.cancel()
        }
    }

    companion object {
        private val paramsJson = Json { ignoreUnknownKeys = true }

        fun pluginWorkTag(pluginId: String): String = "sky_plugin:$pluginId"
        fun taskWorkTag(pluginId: String, taskId: String): String = "sky_task:$pluginId:$taskId"
        fun uniqueOneOffName(pluginId: String, taskId: String): String = "sky_oneoff_${pluginId}_$taskId"
        fun uniquePeriodicName(pluginId: String, taskId: String): String = "sky_periodic_${pluginId}_$taskId"

        const val KEY_PLUGIN_ID = "sky_plugin_id"
        const val KEY_TASK_ID = "sky_task_id"
        const val KEY_TASK_TYPE = "sky_task_type"
        const val KEY_PARAMS_JSON = "sky_params_json"
        const val ACTION_EXACT_ALARM_FIRE = "dev.planetarium.sky.action.EXACT_ALARM_FIRE"

        fun buildWorkerData(
            pluginId: String,
            taskId: String,
            taskType: String,
            params: Map<String, String>,
        ): Data = Data.Builder()
            .putString(KEY_PLUGIN_ID, pluginId)
            .putString(KEY_TASK_ID, taskId)
            .putString(KEY_TASK_TYPE, taskType)
            .putString(KEY_PARAMS_JSON, paramsJson.encodeToString(params))
            .build()

        fun decodeParams(rawJson: String?): Map<String, String> {
            if (rawJson.isNullOrBlank()) return emptyMap()
            return runCatching {
                paramsJson.decodeFromString<Map<String, String>>(rawJson)
            }.getOrDefault(emptyMap())
        }

        private fun buildAlarmPendingIntent(
            context: Context,
            pluginId: String,
            alarmId: String,
            taskType: String,
            params: Map<String, String>,
            noCreate: Boolean,
        ): PendingIntent? {
            val intent = Intent(context, SkyExactAlarmReceiver::class.java).apply {
                action = ACTION_EXACT_ALARM_FIRE
                // Distinct data URI guarantees unique PendingIntent identity without hash collisions
                data = Uri.parse("skyalarm://exact/$pluginId/$alarmId")
                putExtra(KEY_PLUGIN_ID, pluginId)
                putExtra(KEY_TASK_ID, alarmId)
                putExtra(KEY_TASK_TYPE, taskType)
                putExtra(KEY_PARAMS_JSON, paramsJson.encodeToString(params))
            }
            val flags = PendingIntent.FLAG_IMMUTABLE or
                if (noCreate) PendingIntent.FLAG_NO_CREATE else PendingIntent.FLAG_UPDATE_CURRENT
            return PendingIntent.getBroadcast(context, 0, intent, flags)
        }
    }
}

/**
 * PLAN.md Section 6.1, 6.6, 8, & 9.5 — Centralized Background Task Scheduler, Boot Restorer,
 * Checkpoint Store, Per-Plugin Quota Ledger, and M5 Background Self-Test Engine.
 */
class KernelTaskSchedulerManager(
    private val stateFile: File,
    private val driver: SchedulerPlatformDriver,
    private val encryptBytes: ((ByteArray) -> ByteArray)? = null,
    private val decryptBytes: ((ByteArray) -> ByteArray)? = null,
    private val clockEpochMs: () -> Long = System::currentTimeMillis,
    private val isPluginEligibleToRun: (pluginId: String) -> Boolean = { true },
    private val taskExecutor: suspend (
        pluginId: String,
        taskId: String,
        taskType: String,
        runAttemptCount: Int,
        isExactAlarm: Boolean,
        params: Map<String, String>,
        contextAdapter: TaskExecutionContext,
    ) -> TaskResult = { _, _, _, _, _, _, _ -> TaskResult.SUCCESS },
    private val onSelfTestMilestone: (state: BackgroundSelfTestState, finishedBoth: Boolean) -> Unit = { _, _ -> },
    private val logSink: (level: String, tag: String, message: String) -> Unit = { _, _, _ -> },
) {
    companion object {
        const val MIN_PERIODIC_INTERVAL_MINUTES = 15L
        const val SELF_TEST_PLUGIN_ID = "__kernel_self_test__"
        const val SELF_TEST_TASK_ID = "m5_bg_check"
        const val SELF_TEST_TASK_TYPE = "m5_bg_verify"

        @Volatile
        var processInstance: KernelTaskSchedulerManager? = null

        @Volatile
        var bootEnsureInitializedHook: ((Context) -> KernelTaskSchedulerManager?)? = null
    }

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val mutex = Mutex()
    private var cachedState: SchedulerPersistedState? = null

    private val _selfTestFlow = MutableStateFlow(BackgroundSelfTestState())
    val selfTestFlow: StateFlow<BackgroundSelfTestState> = _selfTestFlow.asStateFlow()

    private val _quotasFlow = MutableStateFlow<Map<String, PluginTaskQuotaSnapshot>>(emptyMap())
    val quotasFlow: StateFlow<Map<String, PluginTaskQuotaSnapshot>> = _quotasFlow.asStateFlow()

    suspend fun initializeState() {
        mutex.withLock {
            val st = loadStateLocked()
            refreshFlowsLocked(st)
        }
    }

    fun canScheduleExactAlarms(): Boolean = driver.canScheduleExactAlarms()

    fun schedulerForPlugin(meta: PluginManifestMeta): TaskScheduler = object : TaskScheduler {

        override suspend fun scheduleOneOff(
            taskId: String,
            taskType: String,
            initialDelayMs: Long,
            params: Map<String, String>,
            replaceExisting: Boolean,
            cancelOnDeactivate: Boolean,
        ) {
            ensureDeferrableAllowed(meta)
            require(taskId.isNotBlank() && taskType.isNotBlank()) { "taskId and taskType must be non-blank" }
            val safeDelay = initialDelayMs.coerceAtLeast(0L)

            mutex.withLock {
                val cur = loadStateLocked()
                val key = compositeKey(meta.id, taskId)
                val updated = cur.copy(
                    deferrableTasks = cur.deferrableTasks + (
                        key to PersistedDeferrableRecord(
                            pluginId = meta.id,
                            taskId = taskId,
                            taskType = taskType,
                            periodic = false,
                            cancelOnDeactivate = cancelOnDeactivate,
                        )
                    ),
                )
                saveStateLocked(updated)
            }

            driver.enqueueOneOffWork(
                pluginId = meta.id,
                taskId = taskId,
                taskType = taskType,
                initialDelayMs = safeDelay,
                params = params,
                replaceExisting = replaceExisting,
            )
        }

        override suspend fun schedulePeriodic(
            taskId: String,
            taskType: String,
            intervalMinutes: Long,
            params: Map<String, String>,
            replaceExisting: Boolean,
        ) {
            ensureDeferrableAllowed(meta)
            require(taskId.isNotBlank() && taskType.isNotBlank()) { "taskId and taskType must be non-blank" }
            require(intervalMinutes >= MIN_PERIODIC_INTERVAL_MINUTES) {
                "Periodic task '$taskId' in '${meta.id}' requested ${intervalMinutes}m, " +
                    "minimum allowed interval is ${MIN_PERIODIC_INTERVAL_MINUTES}m (PLAN.md Sec 8)."
            }

            mutex.withLock {
                val cur = loadStateLocked()
                val key = compositeKey(meta.id, taskId)
                val updated = cur.copy(
                    deferrableTasks = cur.deferrableTasks + (
                        key to PersistedDeferrableRecord(
                            pluginId = meta.id,
                            taskId = taskId,
                            taskType = taskType,
                            periodic = true,
                            intervalMinutes = intervalMinutes,
                            cancelOnDeactivate = false,
                        )
                    ),
                )
                saveStateLocked(updated)
            }

            driver.enqueuePeriodicWork(
                pluginId = meta.id,
                taskId = taskId,
                taskType = taskType,
                intervalMinutes = intervalMinutes,
                params = params,
                replaceExisting = replaceExisting,
            )
        }

        override suspend fun scheduleExact(
            alarmId: String,
            taskType: String,
            triggerAtEpochMillis: Long,
            params: Map<String, String>,
            cancelOnDeactivate: Boolean,
        ): ExactScheduleOutcome {
            if (meta.background != BackgroundPolicy.Exact) {
                throw IllegalStateException(
                    "Plugin '${meta.id}' declared BackgroundPolicy.${meta.background} and cannot schedule Exact alarms (PLAN.md Sec 8)."
                )
            }
            require(alarmId.isNotBlank() && taskType.isNotBlank()) { "alarmId and taskType must be non-blank" }

            val canExact = driver.canScheduleExactAlarms()
            val record = PersistedExactAlarm(
                pluginId = meta.id,
                alarmId = alarmId,
                taskType = taskType,
                triggerAtEpochMillis = triggerAtEpochMillis,
                params = params,
                cancelOnDeactivate = cancelOnDeactivate,
            )

            mutex.withLock {
                val cur = loadStateLocked()
                val key = compositeKey(meta.id, alarmId)
                saveStateLocked(cur.copy(exactAlarms = cur.exactAlarms + (key to record)))
            }

            driver.setAlarm(
                pluginId = meta.id,
                alarmId = alarmId,
                taskType = taskType,
                triggerAtEpochMillis = triggerAtEpochMillis,
                params = params,
                exact = canExact,
            )

            return if (canExact) {
                ExactScheduleOutcome.SCHEDULED_EXACT
            } else {
                ExactScheduleOutcome.FALLBACK_INEXACT_NO_PERMISSION
            }
        }

        override suspend fun cancel(taskOrAlarmId: String) {
            val key = compositeKey(meta.id, taskOrAlarmId)
            mutex.withLock {
                val cur = loadStateLocked()
                saveStateLocked(
                    cur.copy(
                        exactAlarms = cur.exactAlarms - key,
                        deferrableTasks = cur.deferrableTasks - key,
                        checkpoints = cur.checkpoints - key,
                    ),
                )
            }
            driver.cancelWorkForTask(meta.id, taskOrAlarmId)
            driver.cancelAlarm(meta.id, taskOrAlarmId)
        }

        override suspend fun cancelAll() {
            cancelAllForPlugin(meta.id)
        }

        override suspend fun quotaSnapshot(): PluginTaskQuotaSnapshot =
            quotaForPlugin(meta.id)
    }

    suspend fun quotaForPlugin(pluginId: String): PluginTaskQuotaSnapshot = mutex.withLock {
        val st = loadStateLocked()
        buildQuotaSnapshotLocked(st, pluginId)
    }

    suspend fun allQuotas(): Map<String, PluginTaskQuotaSnapshot> = mutex.withLock {
        val st = loadStateLocked()
        val ids = (st.quotas.keys + st.exactAlarms.values.map { it.pluginId } + st.deferrableTasks.values.map { it.pluginId })
            .filter { it != SELF_TEST_PLUGIN_ID }
            .toSet()
        ids.associateWith { buildQuotaSnapshotLocked(st, it) }
    }

    /**
     * Releases session-scoped (`cancelOnDeactivate == true`) tasks when a plugin leaves active state,
     * while preserving persistent scheduled wakeups. Holds zero references to plugin instances.
     */
    suspend fun onPluginDeactivated(pluginId: String) {
        val toCancelWork = mutableListOf<String>()
        val toCancelAlarms = mutableListOf<String>()
        mutex.withLock {
            val st = loadStateLocked()
            val remainingDef = st.deferrableTasks.filterValues { rec ->
                if (rec.pluginId == pluginId && rec.cancelOnDeactivate) {
                    toCancelWork += rec.taskId
                    false
                } else {
                    true
                }
            }
            val remainingExact = st.exactAlarms.filterValues { rec ->
                if (rec.pluginId == pluginId && rec.cancelOnDeactivate) {
                    toCancelAlarms += rec.alarmId
                    false
                } else {
                    true
                }
            }
            if (toCancelWork.isNotEmpty() || toCancelAlarms.isNotEmpty()) {
                saveStateLocked(
                    st.copy(
                        deferrableTasks = remainingDef,
                        exactAlarms = remainingExact,
                    ),
                )
            }
        }
        for (tid in toCancelWork) {
            driver.cancelWorkForTask(pluginId, tid)
        }
        for (aid in toCancelAlarms) {
            driver.cancelAlarm(pluginId, aid)
        }
    }

    /**
     * Cancels all pending WorkManager jobs, exact alarms, and checkpoints for [pluginId]
     * (invoked when a plugin is disabled, quarantined, or explicitly calls `cancelAll()`).
     */
    suspend fun cancelAllForPlugin(pluginId: String) {
        val alarmIds = mutableListOf<String>()
        mutex.withLock {
            val st = loadStateLocked()
            val remainingExact = st.exactAlarms.filterValues { rec ->
                if (rec.pluginId == pluginId) {
                    alarmIds += rec.alarmId
                    false
                } else {
                    true
                }
            }
            val remainingDef = st.deferrableTasks.filterValues { it.pluginId != pluginId }
            val remainingCp = st.checkpoints.filterKeys { !it.startsWith("$pluginId:") }
            saveStateLocked(
                st.copy(
                    exactAlarms = remainingExact,
                    deferrableTasks = remainingDef,
                    checkpoints = remainingCp,
                ),
            )
        }
        driver.cancelAllWorkForPlugin(pluginId)
        for (aid in alarmIds) {
            driver.cancelAlarm(pluginId, aid)
        }
    }

    /**
     * PLAN.md Section 6.6 & 8 — Re-registers persisted exact alarms after `BOOT_COMPLETED` or package update.
     * Overdue alarms missed while powered off are dispatched immediately.
     */
    suspend fun restoreExactAlarmsOnBoot(): Int {
        val now = clockEpochMs()
        val overdue = mutableListOf<PersistedExactAlarm>()
        var reRegistered = 0

        mutex.withLock {
            val st = loadStateLocked()
            val kept = linkedMapOf<String, PersistedExactAlarm>()
            for ((key, alarm) in st.exactAlarms) {
                if (alarm.pluginId != SELF_TEST_PLUGIN_ID && !isPluginEligibleToRun(alarm.pluginId)) {
                    continue
                }
                if (alarm.triggerAtEpochMillis <= now) {
                    overdue += alarm
                } else {
                    kept[key] = alarm
                    val canExact = driver.canScheduleExactAlarms()
                    driver.setAlarm(
                        pluginId = alarm.pluginId,
                        alarmId = alarm.alarmId,
                        taskType = alarm.taskType,
                        triggerAtEpochMillis = alarm.triggerAtEpochMillis,
                        params = alarm.params,
                        exact = canExact,
                    )
                    reRegistered += 1
                }
            }
            saveStateLocked(st.copy(exactAlarms = kept))
        }

        for (alarm in overdue) {
            handleTriggeredTask(
                pluginId = alarm.pluginId,
                taskId = alarm.alarmId,
                taskType = alarm.taskType,
                runAttemptCount = 0,
                isExactAlarm = true,
                params = alarm.params,
            )
        }

        if (reRegistered > 0 || overdue.isNotEmpty()) {
            logSink(
                "INFO",
                "Kernel.Scheduler",
                "Restored $reRegistered future exact alarm(s) and fired ${overdue.size} overdue alarm(s) on boot.",
            )
        }
        return reRegistered
    }

    /**
     * PLAN.md Section 9.5 — Starts the 15-minute WorkManager + Exact Alarm background verification test.
     */
    suspend fun startBackgroundSelfTest(delayMinutes: Long = 15L): BackgroundSelfTestState {
        val safeMinutes = delayMinutes.coerceAtLeast(1L)
        val now = clockEpochMs()
        val delayMs = safeMinutes * 60_000L
        val targetAt = now + delayMs
        val canExact = driver.canScheduleExactAlarms()

        val initialState = BackgroundSelfTestState(
            status = "RUNNING",
            startedAtEpochMs = now,
            delayMinutes = safeMinutes,
            deferrableTargetEpochMs = targetAt,
            deferrableActualEpochMs = 0L,
            exactScheduledExact = canExact,
            exactTargetEpochMs = targetAt,
            exactActualEpochMs = 0L,
        )

        val selfAlarm = PersistedExactAlarm(
            pluginId = SELF_TEST_PLUGIN_ID,
            alarmId = SELF_TEST_TASK_ID,
            taskType = SELF_TEST_TASK_TYPE,
            triggerAtEpochMillis = targetAt,
        )

        mutex.withLock {
            val st = loadStateLocked()
            val key = compositeKey(SELF_TEST_PLUGIN_ID, SELF_TEST_TASK_ID)
            saveStateLocked(
                st.copy(
                    exactAlarms = st.exactAlarms + (key to selfAlarm),
                    selfTest = initialState,
                ),
            )
        }

        driver.enqueueOneOffWork(
            pluginId = SELF_TEST_PLUGIN_ID,
            taskId = SELF_TEST_TASK_ID,
            taskType = SELF_TEST_TASK_TYPE,
            initialDelayMs = delayMs,
            params = emptyMap(),
            replaceExisting = true,
        )
        driver.setAlarm(
            pluginId = SELF_TEST_PLUGIN_ID,
            alarmId = SELF_TEST_TASK_ID,
            taskType = SELF_TEST_TASK_TYPE,
            triggerAtEpochMillis = targetAt,
            params = emptyMap(),
            exact = canExact,
        )

        logSink(
            "INFO",
            "Kernel.SelfTest",
            "Scheduled ${safeMinutes}m background self-test (WorkManager + ExactAlarm, canExact=$canExact).",
        )
        return initialState
    }

    suspend fun cancelBackgroundSelfTest(): BackgroundSelfTestState {
        val key = compositeKey(SELF_TEST_PLUGIN_ID, SELF_TEST_TASK_ID)
        val idle = BackgroundSelfTestState(status = "IDLE")
        mutex.withLock {
            val st = loadStateLocked()
            saveStateLocked(
                st.copy(
                    exactAlarms = st.exactAlarms - key,
                    selfTest = idle,
                ),
            )
        }
        driver.cancelWorkForTask(SELF_TEST_PLUGIN_ID, SELF_TEST_TASK_ID)
        driver.cancelAlarm(SELF_TEST_PLUGIN_ID, SELF_TEST_TASK_ID)
        return idle
    }

    suspend fun currentSelfTestState(): BackgroundSelfTestState = mutex.withLock {
        loadStateLocked().selfTest
    }

    /**
     * Unified execution entry point invoked by both [SkyDeferrablePluginWorker] and [SkyExactAlarmReceiver].
     */
    suspend fun handleTriggeredTask(
        pluginId: String,
        taskId: String,
        taskType: String,
        runAttemptCount: Int,
        isExactAlarm: Boolean,
        params: Map<String, String>,
    ): TaskResult {
        val now = clockEpochMs()

        // Built-in M5 Background Self-Test completion recording
        if (pluginId == SELF_TEST_PLUGIN_ID) {
            var updatedSelf = BackgroundSelfTestState()
            var finishedBoth = false
            mutex.withLock {
                val st = loadStateLocked()
                val cur = st.selfTest
                updatedSelf = if (isExactAlarm) {
                    cur.copy(exactActualEpochMs = now)
                } else {
                    cur.copy(deferrableActualEpochMs = now)
                }
                finishedBoth = updatedSelf.deferrableActualEpochMs > 0L && updatedSelf.exactActualEpochMs > 0L
                if (finishedBoth) {
                    updatedSelf = updatedSelf.copy(status = "COMPLETED")
                }
                val remainingExact = if (isExactAlarm) {
                    st.exactAlarms - compositeKey(pluginId, taskId)
                } else {
                    st.exactAlarms
                }
                saveStateLocked(st.copy(exactAlarms = remainingExact, selfTest = updatedSelf))
            }
            logSink("INFO", "Kernel.SelfTest", "Self-test callback (exact=$isExactAlarm): ${updatedSelf.formatReportNote()}")
            runCatching { onSelfTestMilestone(updatedSelf, finishedBoth) }
            return TaskResult.SUCCESS
        }

        if (!isPluginEligibleToRun(pluginId)) {
            logSink("WARN", "Kernel.Scheduler", "Skipped task '$taskId' for ineligible plugin '$pluginId'.")
            return TaskResult.FAILURE
        }

        val cpKey = compositeKey(pluginId, taskId)
        val execCtx = object : TaskExecutionContext {
            override val pluginId: String = pluginId
            override val taskId: String = taskId
            override val taskType: String = taskType
            override val runAttemptCount: Int = runAttemptCount
            override val isExactAlarm: Boolean = isExactAlarm

            override suspend fun readCheckpoint(): String? = mutex.withLock {
                loadStateLocked().checkpoints[cpKey]
            }

            override suspend fun saveCheckpoint(checkpoint: String) {
                mutex.withLock {
                    val st = loadStateLocked()
                    saveStateLocked(st.copy(checkpoints = st.checkpoints + (cpKey to checkpoint)))
                }
            }
        }

        val startMs = clockEpochMs()
        val outcome = try {
            taskExecutor(pluginId, taskId, taskType, runAttemptCount, isExactAlarm, params, execCtx)
        } catch (t: Throwable) {
            logSink("ERROR", "Kernel.Scheduler", "Task '$taskId' in '$pluginId' failed: ${t.javaClass.simpleName}")
            TaskResult.FAILURE
        }
        val durationMs = (clockEpochMs() - startMs).coerceAtLeast(0L)
        val endMs = clockEpochMs()

        mutex.withLock {
            val st = loadStateLocked()
            val prev = st.quotas[pluginId] ?: PersistedPluginQuota(pluginId = pluginId)
            val updatedQuota = prev.copy(
                deferrableRunCount = prev.deferrableRunCount + if (!isExactAlarm) 1L else 0L,
                exactRunCount = prev.exactRunCount + if (isExactAlarm) 1L else 0L,
                failureCount = prev.failureCount + if (outcome == TaskResult.FAILURE) 1L else 0L,
                totalDurationMs = prev.totalDurationMs + durationMs,
                lastRunEpochMs = endMs,
                lastSummary = "${if (isExactAlarm) "精确定时" else "可延迟任务"}($taskType) -> $outcome (${durationMs}ms)",
            )

            val updatedExact = if (isExactAlarm) {
                st.exactAlarms - cpKey
            } else {
                st.exactAlarms
            }
            val updatedDef = if (!isExactAlarm && outcome == TaskResult.SUCCESS) {
                val rec = st.deferrableTasks[cpKey]
                if (rec != null && !rec.periodic) st.deferrableTasks - cpKey else st.deferrableTasks
            } else {
                st.deferrableTasks
            }
            val updatedCp = if (outcome == TaskResult.SUCCESS) {
                st.checkpoints - cpKey
            } else {
                st.checkpoints
            }

            saveStateLocked(
                st.copy(
                    exactAlarms = updatedExact,
                    deferrableTasks = updatedDef,
                    checkpoints = updatedCp,
                    quotas = st.quotas + (pluginId to updatedQuota),
                ),
            )
        }

        return outcome
    }

    private fun ensureDeferrableAllowed(meta: PluginManifestMeta) {
        if (meta.background != BackgroundPolicy.Deferrable && meta.background != BackgroundPolicy.Exact) {
            throw IllegalStateException(
                "Plugin '${meta.id}' declared BackgroundPolicy.${meta.background} and cannot schedule background tasks (PLAN.md Sec 8)."
            )
        }
    }

    private fun compositeKey(pluginId: String, id: String): String = "$pluginId:$id"

    private fun buildQuotaSnapshotLocked(
        st: SchedulerPersistedState,
        pluginId: String,
    ): PluginTaskQuotaSnapshot {
        val q = st.quotas[pluginId]
        val activeCount = st.exactAlarms.values.count { it.pluginId == pluginId } +
            st.deferrableTasks.values.count { it.pluginId == pluginId }
        return PluginTaskQuotaSnapshot(
            pluginId = pluginId,
            deferrableRunCount = q?.deferrableRunCount ?: 0L,
            exactRunCount = q?.exactRunCount ?: 0L,
            failureCount = q?.failureCount ?: 0L,
            totalDurationMs = q?.totalDurationMs ?: 0L,
            lastRunEpochMs = q?.lastRunEpochMs ?: 0L,
            lastSummary = q?.lastSummary.orEmpty(),
            activeScheduledCount = activeCount,
        )
    }

    private fun loadStateLocked(): SchedulerPersistedState {
        cachedState?.let { return it }
        if (!stateFile.isFile) {
            return SchedulerPersistedState().also { cachedState = it }
        }
        val loaded = runCatching {
            val raw = stateFile.readBytes()
            val plain = if (decryptBytes != null) decryptBytes.invoke(raw) else raw
            json.decodeFromString(SchedulerPersistedState.serializer(), plain.decodeToString())
        }.getOrElse {
            SchedulerPersistedState()
        }
        cachedState = loaded
        refreshFlowsLocked(loaded)
        return loaded
    }

    private fun saveStateLocked(newState: SchedulerPersistedState) {
        cachedState = newState
        refreshFlowsLocked(newState)
        runCatching {
            stateFile.parentFile?.mkdirs()
            val plain = json.encodeToString(SchedulerPersistedState.serializer(), newState).encodeToByteArray()
            val outBytes = if (encryptBytes != null) encryptBytes.invoke(plain) else plain
            val tmp = File(stateFile.parentFile, "${stateFile.name}.tmp")
            FileOutputStream(tmp).use { fos ->
                fos.write(outBytes)
                fos.fd.sync()
            }
            if (!tmp.renameTo(stateFile)) {
                tmp.copyTo(stateFile, overwrite = true)
                tmp.delete()
            }
        }
    }

    private fun refreshFlowsLocked(st: SchedulerPersistedState) {
        _selfTestFlow.value = st.selfTest
        val ids = (st.quotas.keys + st.exactAlarms.values.map { it.pluginId } + st.deferrableTasks.values.map { it.pluginId })
            .filter { it != SELF_TEST_PLUGIN_ID }
            .toSet()
        _quotasFlow.value = ids.associateWith { buildQuotaSnapshotLocked(st, it) }
    }
}

/**
 * WorkManager CoroutineWorker executing deferrable plugin tasks (`PLAN.md` Section 8).
 */
class SkyDeferrablePluginWorker(
    appContext: Context,
    workerParams: WorkerParameters,
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val manager = KernelTaskSchedulerManager.processInstance
            ?: KernelTaskSchedulerManager.bootEnsureInitializedHook?.invoke(applicationContext)
            ?: return Result.retry()

        val pluginId = inputData.getString(AndroidSchedulerPlatformDriver.KEY_PLUGIN_ID).orEmpty()
        val taskId = inputData.getString(AndroidSchedulerPlatformDriver.KEY_TASK_ID).orEmpty()
        val taskType = inputData.getString(AndroidSchedulerPlatformDriver.KEY_TASK_TYPE).orEmpty()
        val params = AndroidSchedulerPlatformDriver.decodeParams(
            inputData.getString(AndroidSchedulerPlatformDriver.KEY_PARAMS_JSON)
        )
        if (pluginId.isBlank() || taskId.isBlank()) {
            return Result.failure()
        }

        return when (
            manager.handleTriggeredTask(
                pluginId = pluginId,
                taskId = taskId,
                taskType = taskType,
                runAttemptCount = runAttemptCount,
                isExactAlarm = false,
                params = params,
            )
        ) {
            TaskResult.SUCCESS -> Result.success()
            TaskResult.RETRY -> Result.retry()
            TaskResult.FAILURE -> Result.failure()
        }
    }
}

/**
 * Non-exported BroadcastReceiver handling both `AlarmManager` exact wakeups and `BOOT_COMPLETED`
 * alarm re-registration (`PLAN.md` Section 6.6 & Section 8).
 */
class SkyExactAlarmReceiver : BroadcastReceiver() {

    private companion object {
        val receiverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val pendingResult = goAsync()
        val appCtx = context.applicationContext

        receiverScope.launch {
            try {
                val manager = KernelTaskSchedulerManager.processInstance
                    ?: KernelTaskSchedulerManager.bootEnsureInitializedHook?.invoke(appCtx)
                if (manager == null) return@launch

                when (action) {
                    Intent.ACTION_BOOT_COMPLETED,
                    Intent.ACTION_MY_PACKAGE_REPLACED -> {
                        manager.restoreExactAlarmsOnBoot()
                    }
                    AndroidSchedulerPlatformDriver.ACTION_EXACT_ALARM_FIRE -> {
                        val pluginId = intent.getStringExtra(AndroidSchedulerPlatformDriver.KEY_PLUGIN_ID).orEmpty()
                        val alarmId = intent.getStringExtra(AndroidSchedulerPlatformDriver.KEY_TASK_ID).orEmpty()
                        val taskType = intent.getStringExtra(AndroidSchedulerPlatformDriver.KEY_TASK_TYPE).orEmpty()
                        val params = AndroidSchedulerPlatformDriver.decodeParams(
                            intent.getStringExtra(AndroidSchedulerPlatformDriver.KEY_PARAMS_JSON)
                        )
                        if (pluginId.isNotBlank() && alarmId.isNotBlank()) {
                            manager.handleTriggeredTask(
                                pluginId = pluginId,
                                taskId = alarmId,
                                taskType = taskType,
                                runAttemptCount = 0,
                                isExactAlarm = true,
                                params = params,
                            )
                        }
                    }
                }
            } finally {
                pendingResult.finish()
            }
        }
    }
}
