package dev.planetarium.sky.capabilities.notify

import dev.planetarium.sky.pluginapi.BackgroundPolicy
import dev.planetarium.sky.pluginapi.NotificationSendResult
import dev.planetarium.sky.pluginapi.Permission
import dev.planetarium.sky.pluginapi.PermissionGate
import dev.planetarium.sky.pluginapi.PermissionGrantState
import dev.planetarium.sky.pluginapi.PluginManifestMeta
import dev.planetarium.sky.pluginapi.PluginNotificationImportance
import dev.planetarium.sky.pluginapi.PluginNotificationSpec
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class M5PluginNotificationChannelTest {

    private class FakeNotificationPlatform(
        override var sdkInt: Int = 34,
        var postPermissionGranted: Boolean = true,
        var appNotificationsEnabled: Boolean = true,
        var channelEnabled: Boolean = true,
    ) : NotificationPlatformAdapter {
        val createdChannels = mutableListOf<Triple<String, String, String>>() // groupId, channelId, channelName
        val activePosted = linkedSetOf<String>() // "$tag#$id"
        var openedSettingsCount = 0

        override fun hasPostNotificationRuntimePermission(): Boolean = postPermissionGranted
        override fun areAppNotificationsEnabled(): Boolean = appNotificationsEnabled

        override fun ensurePluginChannelAndCheckEnabled(
            groupId: String,
            groupName: String,
            channelId: String,
            channelName: String,
            importance: PluginNotificationImportance,
        ): Boolean {
            createdChannels += Triple(groupId, channelId, channelName)
            return channelEnabled
        }

        override fun postNotification(
            tag: String,
            notificationId: Int,
            channelId: String,
            title: String,
            body: String,
            importance: PluginNotificationImportance,
            pluginId: String,
            targetRoutePath: String?,
        ) {
            activePosted += "$tag#$notificationId"
        }

        override fun cancelNotification(tag: String, notificationId: Int) {
            activePosted -= "$tag#$notificationId"
        }

        override fun openAppNotificationSettings(): Boolean {
            openedSettingsCount += 1
            return true
        }
    }

    private fun fakeGate(onRequest: () -> PermissionGrantState): PermissionGate = object : PermissionGate {
        private val flow = MutableStateFlow<Map<Permission, PermissionGrantState>>(emptyMap())
        override suspend fun status(permission: Permission): PermissionGrantState = PermissionGrantState.DENIED
        override suspend fun request(permission: Permission): PermissionGrantState = onRequest()
        override fun observeStatuses(): Flow<Map<Permission, PermissionGrantState>> = flow
    }

    @Test
    fun `channels use plugin prefix, enforce API 33 POST_NOTIFICATIONS, guide blocked ROMs, and isolate cancelAll`() = runTest {
        val platform = FakeNotificationPlatform(sdkInt = 34, postPermissionGranted = false, appNotificationsEnabled = true)
        val blockedPrompts = mutableListOf<String>()
        val mgr = KernelNotificationManager(
            platform = platform,
            onSystemNotificationBlockedFirstTime = { blockedPrompts += it },
        )

        val metaA = PluginManifestMeta(
            id = "alpha",
            displayName = "模块甲",
            packageName = "dev.planetarium.sky.plugin.alpha",
            dataVersion = 1,
            sensitive = false,
            background = BackgroundPolicy.None,
            permissions = setOf(Permission.POST_NOTIFICATIONS),
        )
        val metaB = PluginManifestMeta(
            id = "beta",
            displayName = "模块乙",
            packageName = "dev.planetarium.sky.plugin.beta",
            dataVersion = 1,
            sensitive = false,
            background = BackgroundPolicy.None,
            permissions = setOf(Permission.POST_NOTIFICATIONS),
        )

        val notifierA = mgr.notifierForPlugin(metaA, fakeGate {
            platform.postPermissionGranted = true
            PermissionGrantState.GRANTED
        })
        val notifierB = mgr.notifierForPlugin(metaB, fakeGate { PermissionGrantState.GRANTED })

        // Without requesting permission when ungranted -> PERMISSION_DENIED
        val denied = notifierA.notify(
            PluginNotificationSpec(notificationId = 1, subChannelId = "Alerts", title = "提醒", body = "内容"),
            requestPermissionIfNeeded = false,
        )
        assertEquals(NotificationSendResult.PERMISSION_DENIED, denied)

        // Requesting via PermissionGate grants permission and registers prefixed channel `plugin_alpha_alerts`
        val sentA = notifierA.notify(
            PluginNotificationSpec(notificationId = 1, subChannelId = "Alerts", title = "提醒", body = "内容"),
            requestPermissionIfNeeded = true,
        )
        assertEquals(NotificationSendResult.SENT, sentA)
        assertEquals("plugin_group_alpha", platform.createdChannels.single().first)
        assertEquals("plugin_alpha_alerts", platform.createdChannels.single().second)

        // Plugin B sends notification ID 1 -> isolated by tag, A's cancelAll must NOT cancel B's notification
        assertEquals(
            NotificationSendResult.SENT,
            notifierB.notify(PluginNotificationSpec(notificationId = 1, title = "乙提醒", body = "内容")),
        )
        assertEquals(2, platform.activePosted.size)

        notifierA.cancelAll()
        assertFalse(platform.activePosted.contains("sky_plugin_notify_alpha#1"))
        assertTrue("Plugin B notification must survive Plugin A cancelAll()", platform.activePosted.contains("sky_plugin_notify_beta#1"))

        // Sideloaded ROM disabled notifications triggers first-time guidance callback exactly once
        platform.appNotificationsEnabled = false
        assertEquals(
            NotificationSendResult.SYSTEM_OR_CHANNEL_DISABLED,
            notifierB.notify(PluginNotificationSpec(notificationId = 2, title = "测试", body = "关闭状态")),
        )
        assertEquals(
            NotificationSendResult.SYSTEM_OR_CHANNEL_DISABLED,
            notifierB.notify(PluginNotificationSpec(notificationId = 3, title = "测试2", body = "关闭状态")),
        )
        assertEquals(listOf("beta"), blockedPrompts)
        assertTrue(notifierB.openSystemNotificationSettings())
        assertEquals(1, platform.openedSettingsCount)
    }
}
