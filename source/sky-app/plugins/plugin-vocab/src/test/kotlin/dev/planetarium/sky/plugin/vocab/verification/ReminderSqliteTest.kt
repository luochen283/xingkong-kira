package dev.planetarium.sky.plugin.vocab.verification

import dev.planetarium.sky.plugin.vocab.core.DailyReminder
import dev.planetarium.sky.plugin.vocab.core.VocabService
import dev.planetarium.sky.plugin.vocab.core.finishLearn
import dev.planetarium.sky.plugin.vocab.core.learnFinishCards
import dev.planetarium.sky.plugin.vocab.core.learnFinishList
import dev.planetarium.sky.plugin.vocab.core.learnMarkAllKnown
import dev.planetarium.sky.plugin.vocab.core.reminderStatus
import dev.planetarium.sky.plugin.vocab.core.runDailyReminder
import dev.planetarium.sky.plugin.vocab.core.sendTestReminder
import dev.planetarium.sky.plugin.vocab.core.setReminder
import dev.planetarium.sky.plugin.vocab.core.startLearn
import dev.planetarium.sky.plugin.vocab.core.todayOverview
import dev.planetarium.sky.plugin.vocab.data.NoteDraft
import dev.planetarium.sky.plugin.vocab.data.VocabKeys
import dev.planetarium.sky.plugin.vocab.session.DayIndex
import dev.planetarium.sky.plugin.vocab.session.LearnOrder
import dev.planetarium.sky.plugin.vocab.session.ListColumn
import dev.planetarium.sky.plugin.vocab.session.MaskMode
import dev.planetarium.sky.pluginapi.NotificationSendResult
import dev.planetarium.sky.pluginapi.Permission
import dev.planetarium.sky.pluginapi.PermissionGrantState
import dev.planetarium.sky.pluginapi.TaskResult
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 【真实 SQLite 测试】每日提醒（计划第 9 节）：到期计数来自真实的卡片表；同一天只发一次；推迟太久不补发；关闭即取消。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ReminderSqliteTest {

    private val day = 86_400_000L
    private val base = 1_764_300_000_000L // 2025-11-28 03:20 UTC；东八区 11:20，日界 04:00
    private var now = base
    private val zone = 8 * 3_600_000L

    private suspend fun setup(dispatcher: kotlinx.coroutines.CoroutineDispatcher): Pair<SqlitePluginContext, VocabService> {
        now = base
        val context = SqlitePluginContext.create(dispatcher)
        context.fake.permissions.setGrantState(Permission.POST_NOTIFICATIONS, PermissionGrantState.GRANTED)
        val service = VocabService(context, clock = { now }, zoneOffset = { zone })
        service.ensureSchema()
        service.saveSettings(service.settings().copy(fuzz = false, batchSize = 4))
        return context to service
    }

    @Test
    fun `reminder notifies once per day only when cards are due and always re-arms itself`() = runTest {
        val (context, service) = setup(UnconfinedTestDispatcher(testScheduler))
        val deckId = service.createDeck("提醒").id
        repeat(4) { i -> service.createNote(deckId, NoteDraft(word = "w$i", meaning = "m$i")) }
        var lh = service.startLearn(deckId, 4, LearnOrder.DECK_ORDER, 5, MaskMode.NONE, setOf(ListColumn.MEANING))
        lh = service.learnFinishCards(lh)
        lh = service.learnMarkAllKnown(lh)
        lh = service.learnFinishList(lh)
        service.finishLearn(lh)

        // 开启：20 点；排到今天 20:00（现在是 11:20）
        val status = service.setReminder(true, 20)
        assertEquals(PermissionGrantState.GRANTED, status.permission)
        assertTrue(status.canNotify)
        val first = context.fake.scheduler.scheduledTasks.single()
        val target = first.params.getValue(DailyReminder.PARAM_TARGET_MS).toLong()
        assertEquals(DayIndex.nextLocalHourEpochMs(now, 20, zone), target)
        assertEquals(target - now, first.delayOrIntervalOrTrigger)
        assertEquals(target, status.nextAtMs)
        assertEquals(0, service.todayOverview().dueNow)

        // 当天 20:00：刚学会的卡还没到期 → 不发；排到明天 20:00
        now = target
        assertEquals(TaskResult.SUCCESS, service.runDailyReminder(target))
        assertTrue(context.fake.notifications.postedNotifications.isEmpty())
        assertEquals(target + day, context.fake.scheduler.scheduledTasks.single().params.getValue(DailyReminder.PARAM_TARGET_MS).toLong())
        assertNull(context.kv.getLong(VocabKeys.REMINDER_LAST_DAY))

        // 一周后的 20:00：4 张都到期 → 发一条，直达复习页；记下日界日
        val target2 = target + 7 * day
        now = target2
        assertEquals(4, service.todayOverview().dueNow)
        assertEquals(TaskResult.SUCCESS, service.runDailyReminder(target2))
        val posted = context.fake.notifications.postedNotifications.single()
        assertEquals("有 4 张卡片待复习", posted.body)
        assertEquals(DailyReminder.ROUTE_REVIEW, posted.targetRoutePath)
        assertEquals(DailyReminder.TITLE, posted.title)
        assertEquals(service.today(service.settings()).dayIndex, context.kv.getLong(VocabKeys.REMINDER_LAST_DAY))
        assertEquals(target2 + day, service.reminderStatus().nextAtMs)

        // 同一天系统再触发一次（重试 / 重复入队）：不重复发
        context.fake.notifications.cancelAll()
        now = target2 + 30 * 60_000L
        assertEquals(TaskResult.SUCCESS, service.runDailyReminder(target2))
        assertTrue(context.fake.notifications.postedNotifications.isEmpty())

        // 次日被系统推迟 5 小时（凌晨 1 点）才触发：不补发，但照排下一次（当天 20:00）
        val target3 = target2 + day
        now = target3 + 5 * DayIndex.HOUR_MS
        assertEquals(TaskResult.SUCCESS, service.runDailyReminder(target3))
        assertTrue(context.fake.notifications.postedNotifications.isEmpty())
        assertEquals(target3 + day, context.fake.scheduler.scheduledTasks.single().params.getValue(DailyReminder.PARAM_TARGET_MS).toLong())

        // 测试提醒：有待复习时正文与真实提醒一致
        assertEquals(NotificationSendResult.SENT, service.sendTestReminder())
        assertTrue(context.fake.notifications.postedNotifications.single().body.startsWith("有 4 张卡片待复习"))

        // 关闭 → 取消任务、清掉"下次提醒"
        assertTrue(!service.setReminder(false, 20).enabled)
        assertTrue(context.fake.scheduler.scheduledTasks.isEmpty())
        assertNull(context.kv.getLong(VocabKeys.REMINDER_NEXT_AT))
        assertNull(service.reminderStatus().nextAtMs)
    }
}
