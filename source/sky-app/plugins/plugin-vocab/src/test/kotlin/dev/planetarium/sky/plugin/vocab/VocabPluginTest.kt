package dev.planetarium.sky.plugin.vocab

import dev.planetarium.sky.plugin.vocab.core.ApkgJobState
import dev.planetarium.sky.plugin.vocab.core.DailyReminder
import dev.planetarium.sky.plugin.vocab.core.TextFileResult
import dev.planetarium.sky.plugin.vocab.core.VocabException
import dev.planetarium.sky.plugin.vocab.core.VocabService
import dev.planetarium.sky.plugin.vocab.core.openNotificationSettings
import dev.planetarium.sky.plugin.vocab.core.pickAndInspectApkg
import dev.planetarium.sky.plugin.vocab.core.pickTextFile
import dev.planetarium.sky.plugin.vocab.core.reminderStatus
import dev.planetarium.sky.plugin.vocab.core.requestReminderPermission
import dev.planetarium.sky.plugin.vocab.core.sendTestReminder
import dev.planetarium.sky.plugin.vocab.core.setReminder
import dev.planetarium.sky.plugin.vocab.data.AudioRefs
import dev.planetarium.sky.plugin.vocab.data.Note
import dev.planetarium.sky.plugin.vocab.data.VocabSchema
import dev.planetarium.sky.plugin.vocab.data.VocabSettings
import dev.planetarium.sky.plugin.vocab.ext.VocabExtension
import dev.planetarium.sky.plugin.vocab.ext.VocabPorts
import dev.planetarium.sky.pluginapi.BackgroundPolicy
import dev.planetarium.sky.pluginapi.NotificationSendResult
import dev.planetarium.sky.pluginapi.Permission
import dev.planetarium.sky.pluginapi.PermissionGrantState
import dev.planetarium.sky.pluginapi.PipeValue
import dev.planetarium.sky.pluginapi.PluginSurfaceTarget
import dev.planetarium.sky.pluginapi.TaskResult
import dev.planetarium.sky.pluginapi.testing.FakePluginContext
import dev.planetarium.sky.pluginapi.testing.FakePluginRegistry
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

/**
 * 适配层集成测试（PLUGIN_DEV_GUIDE.md 第 7 节）：注册 / 路由 / 端口、激活建表、端口回执与失败隔离、停用释放。
 * 真实 SQL 行为见 research/jvm-verification（需要 sqlite-jdbc，待批准后可移入本目录）。
 * 在仓库内运行：./gradlew :plugins:plugin-vocab:testDebugUnitTest
 */
@OptIn(ExperimentalCoroutinesApi::class)
class VocabPluginTest {

    @Test
    fun `registers entries routes and ports`() {
        val plugin = VocabPlugin()
        val registry = FakePluginRegistry(plugin.manifest.id)
        plugin.register(registry)

        assertEquals(6, registry.homeEntries.size)
        assertEquals(1, registry.homeEntries.count { it.target == PluginSurfaceTarget.MAIN_TICKET })
        assertEquals("today", registry.homeEntries.single { it.target == PluginSurfaceTarget.MAIN_TICKET }.routePath)
        assertTrue(registry.homeEntries.all { it.routePath in registry.screenRoutes })
        assertEquals(VocabPlugin.ALL_ROUTES.toSet(), registry.screenRoutes)
        assertEquals(12, registry.screenRoutes.size)
        assertEquals(VocabPorts.OUTPUTS.map { it.portId }.toSet(), registry.outputPorts.keys)
        assertEquals(VocabPorts.INPUTS.map { it.portId }.toSet(), registry.inputPorts.keys)
        assertTrue(registry.homeEntries.all { it.title.isNotBlank() && it.subtitle.isNotBlank() })
        // 每日提醒：后台任务处理器 + 清单（可延迟后台 + 通知权限，与 AndroidManifest 1:1）
        assertEquals(setOf(DailyReminder.TASK_TYPE), registry.taskHandlers.keys)
        assertEquals(BackgroundPolicy.Deferrable, plugin.manifest.background)
        assertEquals(setOf(Permission.POST_NOTIFICATIONS), plugin.manifest.permissions)
        assertEquals(VocabPlugin.ROUTE_REVIEW, DailyReminder.ROUTE_REVIEW)
        assertEquals(VocabPlugin.ROUTE_TODAY, DailyReminder.ROUTE_TODAY)
        assertTrue(VocabPlugin.VERSION.matches(Regex("""\d+\.\d+\.\d+""")))
    }

    @Test
    fun `daily reminder schedules on enable requests permission and handles all four permission states`() = runTest {
        val plugin = VocabPlugin()
        val registry = FakePluginRegistry(plugin.manifest.id)
        plugin.register(registry)
        val context = FakePluginContext(manifest = plugin.manifest, dispatcher = UnconfinedTestDispatcher(testScheduler))
        plugin.activate(context)
        val service = plugin.serviceFor(context)
        // 默认关闭：激活不排任务
        assertTrue(context.scheduler.scheduledTasks.isEmpty())
        assertFalse(service.reminderStatus().enabled)

        // 开启：申请权限（替身默认给 GRANTED）→ 排到下一次 21 点
        val status = service.setReminder(true, 21)
        assertEquals(listOf(Permission.POST_NOTIFICATIONS), context.permissions.requestedPermissionsLog.toList())
        assertEquals(PermissionGrantState.GRANTED, status.permission)
        assertTrue(status.enabled && status.hour == 21 && status.backgroundAllowed && status.canNotify)
        val task = context.scheduler.scheduledTasks.single()
        assertEquals(DailyReminder.TASK_ID, task.id)
        assertEquals(DailyReminder.TASK_TYPE, task.taskType)
        assertEquals("ONE_OFF", task.kind)
        assertFalse(task.cancelOnDeactivate)
        assertTrue(task.delayOrIntervalOrTrigger in 0L..86_400_000L)
        assertEquals(status.nextAtMs, task.params[DailyReminder.PARAM_TARGET_MS]?.toLong())
        assertEquals("21", task.params[DailyReminder.PARAM_HOUR])
        assertEquals(true, context.kv.getBoolean(VocabSettings.KEY_REMINDER_ENABLED))
        assertEquals(21L, context.kv.getLong(VocabSettings.KEY_REMINDER_HOUR))

        // 再激活一次（例如进程重启）：按 taskId 覆盖，仍然只有一份
        plugin.activate(context)
        assertEquals(1, context.scheduler.scheduledTasks.size)

        // 到点执行：替身数据库没有真实 SQL → 没有待复习 → 不发通知，但会排下一次
        val (result, checkpoint) = registry.executeTask(DailyReminder.TASK_TYPE, task.params)
        assertEquals(TaskResult.SUCCESS, result)
        assertEquals(null, checkpoint)
        assertTrue(context.notifications.postedNotifications.isEmpty())
        assertEquals(1, context.scheduler.scheduledTasks.size)

        // 测试提醒：没有待复习时也发一条说明，点开落到「今日」
        assertEquals(NotificationSendResult.SENT, service.sendTestReminder())
        val posted = context.notifications.postedNotifications.single()
        assertEquals(DailyReminder.NOTIFICATION_ID, posted.notificationId)
        assertEquals(VocabPlugin.ROUTE_TODAY, posted.targetRoutePath)
        assertTrue(posted.body.contains("没有待复习"))
        assertEquals(DailyReminder.SUB_CHANNEL_ID, posted.subChannelId)

        // 永久拒绝：状态如实反映、任务照排（授权后就能收到）、测试提醒被拒、可打开系统设置
        context.permissions.setGrantState(Permission.POST_NOTIFICATIONS, PermissionGrantState.PERMANENTLY_DENIED)
        val denied = service.setReminder(true, 8)
        assertEquals(PermissionGrantState.PERMANENTLY_DENIED, denied.permission)
        assertFalse(denied.canNotify)
        assertEquals("8", context.scheduler.scheduledTasks.single().params[DailyReminder.PARAM_HOUR])
        assertEquals(NotificationSendResult.PERMISSION_DENIED, service.sendTestReminder())
        assertTrue(service.openNotificationSettings())
        assertEquals(1, context.notifications.openedSettingsCount)

        // 拒绝后再次申请：替身按脚本给 DENIED → 页面可再申请
        context.permissions.setGrantState(Permission.POST_NOTIFICATIONS, PermissionGrantState.DENIED)
        context.permissions.setNextRequestOutcome(Permission.POST_NOTIFICATIONS, PermissionGrantState.DENIED)
        assertEquals(PermissionGrantState.DENIED, service.requestReminderPermission())
        context.permissions.setNextRequestOutcome(Permission.POST_NOTIFICATIONS, PermissionGrantState.GRANTED)
        assertEquals(PermissionGrantState.GRANTED, service.requestReminderPermission())

        // 系统关闭了本应用通知
        context.notifications.systemNotificationsEnabled = false
        assertFalse(service.reminderStatus().systemEnabled)
        assertEquals(NotificationSendResult.SYSTEM_OR_CHANNEL_DISABLED, service.sendTestReminder())
        context.notifications.systemNotificationsEnabled = true

        // 非法小时
        try {
            service.setReminder(true, 24)
            org.junit.Assert.fail()
        } catch (e: VocabException) {
            assertTrue(e.message!!.contains("0–23"))
        }

        // 关闭：取消任务；之后任务若仍被系统触发也只是取消自己
        assertFalse(service.setReminder(false, 8).enabled)
        assertTrue(context.scheduler.scheduledTasks.isEmpty())
        assertEquals(null, context.kv.getLong(dev.planetarium.sky.plugin.vocab.data.VocabKeys.REMINDER_NEXT_AT))
        assertEquals(TaskResult.SUCCESS, registry.executeTask(DailyReminder.TASK_TYPE).first)
        assertTrue(context.scheduler.scheduledTasks.isEmpty())
    }

    @Test
    fun `activate creates schema in one transaction and ports reply without throwing`() = runTest {
        val plugin = VocabPlugin()
        val registry = FakePluginRegistry(plugin.manifest.id)
        plugin.register(registry)
        val context = FakePluginContext(manifest = plugin.manifest, dispatcher = UnconfinedTestDispatcher(testScheduler))

        plugin.activate(context)
        assertEquals(VocabSchema.CREATE_STATEMENTS.map { it.trim() }, context.database.executedStatements.map { it.sql })
        assertEquals(1, context.database.transactionCount)
        assertTrue(context.logger.records.any { it.message.contains("已激活") })

        // 永久调整额度：写 kv
        val permanent = registry.invokeInputPort("adjust_daily_quota", context, mapOf("delta" to PipeValue.IntVal(5), "scope" to PipeValue.Text("permanent")))
        assertEquals(PipeValue.IntVal(25), permanent["new_quota"])
        assertEquals(25L, context.kv.getLong(VocabSettings.KEY_NEW_PER_DAY))

        // 今日临时额度：不改全局
        val today = registry.invokeInputPort("adjust_daily_quota", context, mapOf("delta" to PipeValue.IntVal(10)))
        assertEquals(PipeValue.IntVal(35), today["new_quota"])
        assertEquals(25L, context.kv.getLong(VocabSettings.KEY_NEW_PER_DAY))

        // 缺少单词 → 拒绝
        val rejected = registry.invokeInputPort("add_card", context, mapOf("word" to PipeValue.Text("  ")))
        assertEquals(PipeValue.BoolVal(false), rejected["accepted"])
        assertTrue((rejected["error"] as PipeValue.Text).value.isNotBlank())

        // FakePluginDatabase 没有真实 SQL（查不到新行 id）：处理器必须返回失败回执而不是抛异常，且事务回滚
        val failed = registry.invokeInputPort("add_card", context, mapOf("word" to PipeValue.Text("serendipity")))
        assertEquals(PipeValue.BoolVal(false), failed["accepted"])
        assertEquals(1, context.database.rollbackCount)

        val empty = registry.invokeInputPort("add_cards_text", context, mapOf("text" to PipeValue.Text("   ")))
        assertEquals(PipeValue.BoolVal(false), empty["accepted"])

        context.shutdown(plugin)
        assertFalse(context.isScopeActive)
    }

    @Test
    fun `pronounce_out carries zero-heap-copy BlobRef token only when wired`() = runTest {
        val plugin = VocabPlugin()
        val registry = FakePluginRegistry(plugin.manifest.id)
        plugin.register(registry)
        val port = registry.outputPorts.getValue(VocabPorts.PRONOUNCE_OUT.portId)
        assertEquals(listOf("clip"), port.fields.filter { it.required }.map { it.key })
        assertTrue(port.fields.map { it.key }.containsAll(listOf("clip", "label", "priority", "tag")))

        val context = FakePluginContext(manifest = plugin.manifest, dispatcher = UnconfinedTestDispatcher(testScheduler))
        val service = VocabService(context, pronunciation = VocabExtension.pronunciation(context))
        val mp3 = ByteArray(2048) { (it % 13).toByte() }
        val ref = AudioRefs.refFor(mp3, "mp3")
        context.storage.writeAtomic(AudioRefs.storagePath(ref)!!, mp3)
        val withAudio = Note(id = 7L, deckId = 1L, guid = "g", word = "serendipity", audioRef = ref, createdAtMs = 0L, updatedAtMs = 0L)
        val placeholder = Note(id = 8L, deckId = 1L, guid = "h", word = "quiet", audioRef = "quiet.mp3", createdAtMs = 0L, updatedAtMs = 0L)

        assertTrue(service.hasAudio(withAudio))
        assertFalse(service.hasAudio(placeholder))
        assertFalse(service.pronunciationAvailable())
        assertFalse(service.requestAudio(withAudio, "review:7"))
        assertTrue(context.pipes.emittedPackets.isEmpty())

        context.pipes.activeWiredPorts += VocabPorts.PRONOUNCE_OUT.portId
        assertTrue(service.pronunciationAvailable())
        assertTrue(service.requestAudio(withAudio, "review:7"))
        assertFalse(service.requestAudio(placeholder, "review:8"))
        val packet = context.pipes.emittedPackets.single()
        assertEquals(VocabPorts.PRONOUNCE_OUT.portId, packet.portId)
        val blobRef = packet.payload["clip"] as PipeValue.BlobRef
        assertEquals("audio/mpeg", blobRef.mimeType)
        assertArrayEquals(mp3, context.blobs.openBlobStream(blobRef.token)!!.use { it.readBytes() })
        assertEquals(PipeValue.Text("serendipity"), packet.payload["label"])
        assertEquals(PipeValue.Text("review:7"), packet.payload["tag"])
        assertEquals(PipeValue.Text("interrupt"), packet.payload["priority"])
    }

    @Test
    fun `body without the extension never touches pipes even when ports are wired`() = runTest {
        val plugin = VocabPlugin()
        val context = FakePluginContext(manifest = plugin.manifest, dispatcher = UnconfinedTestDispatcher(testScheduler))
        val bare = VocabService(context) // 默认出口：VocabEvents.None / PronunciationPlayer.None
        context.pipes.activeWiredPorts += VocabPorts.OUTPUTS.map { it.portId }
        val mp3 = ByteArray(512) { 1 }
        val ref = AudioRefs.refFor(mp3, "mp3")
        context.storage.writeAtomic(AudioRefs.storagePath(ref)!!, mp3)
        val note = Note(id = 1L, deckId = 1L, guid = "g", word = "quiet", audioRef = ref, createdAtMs = 0L, updatedAtMs = 0L)

        assertFalse(bare.pronunciationAvailable())
        assertTrue(bare.pronunciation.statusHint().contains("未接入"))
        assertFalse(bare.requestAudio(note, "review:1"))
        assertTrue(context.pipes.emittedPackets.isEmpty())

        // 本体不设默认词书名（「收件箱」是拓展区的约定）
        try {
            bare.ensureDeck("   ")
            org.junit.Assert.fail()
        } catch (e: VocabException) {
            assertTrue(e.message!!.contains("词书"))
        }
    }

    @Test
    fun `apkg import degrades cleanly when the host has no document picker`() = runTest {
        val plugin = VocabPlugin()
        val context = FakePluginContext(manifest = plugin.manifest, dispatcher = UnconfinedTestDispatcher(testScheduler))
        context.documents.available = false
        val service = VocabService(context)
        assertFalse(context.documents.available)
        assertEquals(ApkgJobState.Idle, service.apkgState.value)
        val message = service.pickAndInspectApkg()
        assertTrue(message!!.contains("未开放"))
        assertEquals(ApkgJobState.Idle, service.apkgState.value)
        assertTrue(context.storage.listFiles("imports", inCache = true).isEmpty())
        val text = service.pickTextFile()
        assertTrue(text is TextFileResult.Failed && text.message.contains("未开放"))
    }

    @Test
    fun `migration rejects unknown versions`() = runTest {
        val plugin = VocabPlugin()
        val context = FakePluginContext(manifest = plugin.manifest, dispatcher = UnconfinedTestDispatcher(testScheduler))
        plugin.migrateData(1, VocabSchema.DATA_VERSION, context)
        try {
            plugin.migrateData(0, VocabSchema.DATA_VERSION, context)
            org.junit.Assert.fail()
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("不支持"))
        }
    }
}
