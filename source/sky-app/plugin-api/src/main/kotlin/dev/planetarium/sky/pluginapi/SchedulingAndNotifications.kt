package dev.planetarium.sky.pluginapi

/**
 * Outcome returned by a plugin background task handler (`PLAN.md` Section 6.1 & Section 8).
 */
enum class TaskResult {
    SUCCESS,
    RETRY,
    FAILURE,
}

/**
 * Idempotent & checkpointable execution context passed to [PluginBackgroundTaskHandler] (`PLAN.md` 6.1).
 *
 * Background tasks may be interrupted at any moment by OS process termination; plugins save progress
 * via [saveCheckpoint] and resume from [readCheckpoint] on re-execution. Checkpoints are automatically
 * cleared by the kernel once [TaskResult.SUCCESS] is returned.
 */
interface TaskExecutionContext {
    val pluginId: String
    val taskId: String
    val taskType: String
    val runAttemptCount: Int
    val isExactAlarm: Boolean

    suspend fun readCheckpoint(): String?
    suspend fun saveCheckpoint(checkpoint: String)
}

fun interface PluginBackgroundTaskHandler {
    suspend fun execute(
        context: TaskExecutionContext,
        params: Map<String, String>,
    ): TaskResult
}

enum class ExactScheduleOutcome {
    SCHEDULED_EXACT,
    FALLBACK_INEXACT_NO_PERMISSION,
    REJECTED_POLICY,
}

data class PluginTaskQuotaSnapshot(
    val pluginId: String,
    val deferrableRunCount: Long = 0L,
    val exactRunCount: Long = 0L,
    val failureCount: Long = 0L,
    val totalDurationMs: Long = 0L,
    val lastRunEpochMs: Long = 0L,
    val lastSummary: String = "",
    val activeScheduledCount: Int = 0,
)

/**
 * Sole background task scheduling gateway exposed to plugins (`PLAN.md` Section 4.2, 8, & D-06).
 *
 * Plugins are forbidden from importing `Service`, `AlarmManager`, `Thread`, or `Timer`.
 * Submitting a task without declaring the corresponding [BackgroundPolicy] in `kernelPlugin {}`
 * throws [IllegalStateException].
 */
interface TaskScheduler {

    /**
     * Schedules a one-off deferrable task via WorkManager (`BackgroundPolicy.Deferrable` or `Exact`).
     */
    suspend fun scheduleOneOff(
        taskId: String,
        taskType: String,
        initialDelayMs: Long = 0L,
        params: Map<String, String> = emptyMap(),
        replaceExisting: Boolean = true,
        cancelOnDeactivate: Boolean = false,
    )

    /**
     * Schedules a periodic deferrable task via WorkManager (`minimum 15 minutes`, `PLAN.md` Section 8).
     */
    suspend fun schedulePeriodic(
        taskId: String,
        taskType: String,
        intervalMinutes: Long,
        params: Map<String, String> = emptyMap(),
        replaceExisting: Boolean = true,
    )

    /**
     * Schedules an exact wakeup via `AlarmManager.setExactAndAllowWhileIdle` (`BackgroundPolicy.Exact`).
     * Persisted in the kernel ledger and automatically re-registered after `BOOT_COMPLETED`.
     */
    suspend fun scheduleExact(
        alarmId: String,
        taskType: String,
        triggerAtEpochMillis: Long,
        params: Map<String, String> = emptyMap(),
        cancelOnDeactivate: Boolean = false,
    ): ExactScheduleOutcome

    suspend fun cancel(taskOrAlarmId: String)

    suspend fun cancelAll()

    suspend fun quotaSnapshot(): PluginTaskQuotaSnapshot

    @Deferred("D-06")
    fun submitForeground(task: ForegroundTask): Nothing =
        throw DeferredFeatureException("D-06")
}

enum class PluginNotificationImportance {
    LOW,
    DEFAULT,
    HIGH,
}

enum class NotificationSendResult {
    SENT,
    PERMISSION_DENIED,
    SYSTEM_OR_CHANNEL_DISABLED,
}

data class PluginNotificationSpec(
    val notificationId: Int,
    val subChannelId: String = "general",
    val subChannelName: String = "常规提醒",
    val title: String,
    val body: String,
    val importance: PluginNotificationImportance = PluginNotificationImportance.DEFAULT,
    val targetRoutePath: String? = null,
)

/**
 * Per-plugin notification capability (`PLAN.md` Section 4.2, 8, & 9.4).
 *
 * Automatically namespaces notification channels as `plugin_<pluginId>_<subChannelId>`,
 * checks `POST_NOTIFICATIONS` on API 33+, and detects OS/ROM disabled notifications.
 */
interface Notifier {
    fun areNotificationsEnabled(): Boolean

    suspend fun notify(
        spec: PluginNotificationSpec,
        requestPermissionIfNeeded: Boolean = false,
    ): NotificationSendResult

    fun cancel(notificationId: Int)

    fun cancelAll()

    fun openSystemNotificationSettings(): Boolean
}
