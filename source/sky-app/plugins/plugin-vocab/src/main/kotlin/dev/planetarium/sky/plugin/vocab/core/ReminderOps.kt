package dev.planetarium.sky.plugin.vocab.core

import dev.planetarium.sky.plugin.vocab.data.VocabKeys
import dev.planetarium.sky.plugin.vocab.session.DayIndex
import dev.planetarium.sky.pluginapi.BackgroundPolicy
import dev.planetarium.sky.pluginapi.NotificationSendResult
import dev.planetarium.sky.pluginapi.Permission
import dev.planetarium.sky.pluginapi.PermissionGrantState
import dev.planetarium.sky.pluginapi.PluginNotificationSpec
import dev.planetarium.sky.pluginapi.TaskResult

/*
 * 每日提醒（计划第 9 节，v0.9）：
 * - 设置页开启 + 选小时 → 申请 POST_NOTIFICATIONS（四态都处理）→ `scheduler.scheduleOneOff` 到下一次本地 hour:00；
 * - 到点宿主先 activate 再调任务处理器 → 今日仍有待复习卡才 `notifications.notify`（点通知直达复习页）→ 再排明天；
 * - 幂等：同一日界日只发一次；被系统推迟超过 [DailyReminder.MAX_LATE_MS] 的那次不补发，只排下一次；
 * - 不用 Exact、不用周期任务（WorkManager 周期任务最短 15 分钟且时刻不可控）；只依赖 PluginContext，属于本体。
 */
object DailyReminder {
    const val TASK_TYPE = "daily_reminder"
    const val TASK_ID = "daily_reminder"
    const val PARAM_TARGET_MS = "target_ms"
    const val PARAM_HOUR = "hour"
    const val NOTIFICATION_ID = 1001
    const val SUB_CHANNEL_ID = "daily_reminder"
    const val SUB_CHANNEL_NAME = "每日复习提醒"
    const val TITLE = "今日词卡"

    /** 任务被系统推迟超过这个时长就不再补发（避免半夜响），直接排下一次。 */
    const val MAX_LATE_MS: Long = 4 * DayIndex.HOUR_MS

    /** 通知点开后的路由（与 `VocabPlugin.ROUTE_*` 一致，有测试断言；本体不反向依赖入口类）。 */
    const val ROUTE_REVIEW = "review"
    const val ROUTE_TODAY = "today"

    /** 提醒正文；没有待复习的卡片时为 null（不打扰）。新词只作附带说明，不单独提醒。 */
    fun body(overview: TodayOverview): String? = when {
        overview.dueNow > 0 && overview.toLearn > 0 -> "有 ${overview.dueNow} 张卡片待复习，还可以学 ${overview.toLearn} 个新词"
        overview.dueNow > 0 -> "有 ${overview.dueNow} 张卡片待复习"
        else -> null
    }

    fun spec(body: String, routePath: String): PluginNotificationSpec = PluginNotificationSpec(
        notificationId = NOTIFICATION_ID,
        subChannelId = SUB_CHANNEL_ID,
        subChannelName = SUB_CHANNEL_NAME,
        title = TITLE,
        body = body,
        targetRoutePath = routePath,
    )
}

/** 设置页展示用的提醒状态。 */
data class ReminderStatus(
    val enabled: Boolean,
    val hour: Int,
    /** 宿主是否允许本插件排后台任务（清单 background ≠ None）。 */
    val backgroundAllowed: Boolean,
    /** 通知权限四态；null = 清单未声明（不该发生）。 */
    val permission: PermissionGrantState?,
    /** 系统 / 渠道层面是否开着本应用的通知。 */
    val systemEnabled: Boolean,
    /** 已排的下一次提醒时刻（按设置算，系统可能推迟）。 */
    val nextAtMs: Long?,
    val lastNotifiedDay: Long?,
) {
    val canNotify: Boolean get() = permission == PermissionGrantState.GRANTED && systemEnabled
}

private fun VocabService.notificationsDeclared(): Boolean = Permission.POST_NOTIFICATIONS in context.manifest.permissions

suspend fun VocabService.reminderStatus(): ReminderStatus {
    val s = settings()
    return ReminderStatus(
        enabled = s.reminderEnabled,
        hour = s.reminderHour,
        backgroundAllowed = context.manifest.background != BackgroundPolicy.None,
        permission = if (notificationsDeclared()) context.permissions.status(Permission.POST_NOTIFICATIONS) else null,
        systemEnabled = context.notifications.areNotificationsEnabled(),
        nextAtMs = if (s.reminderEnabled) context.kv.getLong(VocabKeys.REMINDER_NEXT_AT) else null,
        lastNotifiedDay = context.kv.getLong(VocabKeys.REMINDER_LAST_DAY),
    )
}

/**
 * 按当前设置排下一次提醒（关闭则取消）。WorkManager 条目按 taskId 覆盖，重复调用不会排出多份。
 * 返回下一次时刻；关闭 / 宿主不允许后台任务时返回 null。
 */
suspend fun VocabService.scheduleReminder(): Long? {
    val s = settings()
    if (!s.reminderEnabled || context.manifest.background == BackgroundPolicy.None) {
        cancelReminderTask()
        return null
    }
    val now = nowMs()
    val next = DayIndex.nextLocalHourEpochMs(now, s.reminderHour, today(s, now).zoneOffsetMs)
    try {
        context.scheduler.scheduleOneOff(
            taskId = DailyReminder.TASK_ID,
            taskType = DailyReminder.TASK_TYPE,
            initialDelayMs = (next - now).coerceAtLeast(0L),
            params = mapOf(DailyReminder.PARAM_TARGET_MS to next.toString(), DailyReminder.PARAM_HOUR to s.reminderHour.toString()),
            replaceExisting = true,
            cancelOnDeactivate = false,
        )
    } catch (e: IllegalStateException) {
        context.logger.w("每日提醒：宿主拒绝排程（${e.message}）")
        return null
    }
    context.kv.putLong(VocabKeys.REMINDER_NEXT_AT, next)
    return next
}

private suspend fun VocabService.cancelReminderTask() {
    try {
        context.scheduler.cancel(DailyReminder.TASK_ID)
    } catch (e: IllegalStateException) {
        // 未声明后台策略的宿主：本来就没排过
    }
    context.kv.remove(VocabKeys.REMINDER_NEXT_AT)
}

/** 页面：开 / 关提醒或改时间。开启时申请通知权限（四态由页面展示），然后（重新）排程。 */
suspend fun VocabService.setReminder(enabled: Boolean, hour: Int): ReminderStatus {
    if (hour !in 0..23) throw VocabException("提醒时间需在 0–23 点之间")
    saveSettings(settings().copy(reminderEnabled = enabled, reminderHour = hour))
    if (enabled && notificationsDeclared()) context.permissions.request(Permission.POST_NOTIFICATIONS)
    scheduleReminder()
    return reminderStatus()
}

/** 页面「申请通知权限」（DENIED 时可再次请求）。 */
suspend fun VocabService.requestReminderPermission(): PermissionGrantState? =
    if (notificationsDeclared()) context.permissions.request(Permission.POST_NOTIFICATIONS) else null

/** 页面「打开系统通知设置」（PERMANENTLY_DENIED / 系统关闭通知时）。 */
fun VocabService.openNotificationSettings(): Boolean = context.notifications.openSystemNotificationSettings()

/** 页面「发一条测试提醒」：内容与真实提醒一致；现在没有待复习时发一条说明，点开落到「今日」。 */
suspend fun VocabService.sendTestReminder(): NotificationSendResult {
    if (!notificationsDeclared()) return NotificationSendResult.PERMISSION_DENIED
    val body = DailyReminder.body(todayOverview())
    val spec = DailyReminder.spec(
        body ?: "现在没有待复习的卡片；到点时如果有，会像这样提醒你。",
        if (body != null) DailyReminder.ROUTE_REVIEW else DailyReminder.ROUTE_TODAY,
    )
    return context.notifications.notify(spec, requestPermissionIfNeeded = true)
}

/**
 * 后台任务入口（宿主到点后先 activate 再调用）。[targetMs] 是排程时的目标时刻（来自任务参数）。
 * 同一日界日只发一次；迟到超过 [DailyReminder.MAX_LATE_MS] 不补发；无论发没发都排下一次。
 * 总是返回 SUCCESS：没有值得系统重试的失败（权限 / 渠道问题重试也没用，页面上有说明）。
 */
suspend fun VocabService.runDailyReminder(targetMs: Long?): TaskResult {
    ensureSchema()
    val s = settings()
    if (!s.reminderEnabled) {
        cancelReminderTask()
        return TaskResult.SUCCESS
    }
    val now = nowMs()
    val t = today(s, now)
    val lastDay = context.kv.getLong(VocabKeys.REMINDER_LAST_DAY)
    val lateMs = if (targetMs == null) 0L else now - targetMs
    when {
        lastDay == t.dayIndex -> context.logger.d("每日提醒：今天已提醒过，跳过")
        lateMs > DailyReminder.MAX_LATE_MS -> context.logger.w("每日提醒：系统推迟了 ${lateMs / 60_000L} 分钟才触发，本次不补发")
        else -> {
            val body = DailyReminder.body(todayOverview())
            if (body == null) {
                context.logger.d("每日提醒：没有待复习的卡片，不打扰")
            } else {
                when (context.notifications.notify(DailyReminder.spec(body, DailyReminder.ROUTE_REVIEW))) {
                    NotificationSendResult.SENT -> context.kv.putLong(VocabKeys.REMINDER_LAST_DAY, t.dayIndex)
                    NotificationSendResult.PERMISSION_DENIED -> context.logger.w("每日提醒：没有通知权限，未发送")
                    NotificationSendResult.SYSTEM_OR_CHANNEL_DISABLED -> context.logger.w("每日提醒：系统或渠道已关闭本应用通知，未发送")
                }
            }
        }
    }
    scheduleReminder()
    return TaskResult.SUCCESS
}
