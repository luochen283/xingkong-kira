package dev.planetarium.sky.capabilities.notify

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationChannelGroup
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import dev.planetarium.sky.defaultassets.R as DefaultAssetsR
import dev.planetarium.sky.pluginapi.NotificationSendResult
import dev.planetarium.sky.pluginapi.Notifier
import dev.planetarium.sky.pluginapi.Permission
import dev.planetarium.sky.pluginapi.PermissionGate
import dev.planetarium.sky.pluginapi.PermissionGrantState
import dev.planetarium.sky.pluginapi.PluginManifestMeta
import dev.planetarium.sky.pluginapi.PluginNotificationImportance
import dev.planetarium.sky.pluginapi.PluginNotificationSpec
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Platform adapter allowing deterministic JVM unit testing of per-plugin channel isolation,
 * API 33 `POST_NOTIFICATIONS` enforcement, and sideloaded ROM disabled-notification handling.
 */
interface NotificationPlatformAdapter {
    val sdkInt: Int
    fun hasPostNotificationRuntimePermission(): Boolean
    fun areAppNotificationsEnabled(): Boolean
    fun ensurePluginChannelAndCheckEnabled(
        groupId: String,
        groupName: String,
        channelId: String,
        channelName: String,
        importance: PluginNotificationImportance,
    ): Boolean
    fun postNotification(
        tag: String,
        notificationId: Int,
        channelId: String,
        title: String,
        body: String,
        importance: PluginNotificationImportance,
        pluginId: String,
        targetRoutePath: String?,
    )
    fun cancelNotification(tag: String, notificationId: Int)
    fun openAppNotificationSettings(): Boolean
}

class AndroidNotificationPlatformAdapter(
    private val appContext: Context,
    private val launcherActivityProvider: () -> Class<*>?,
) : NotificationPlatformAdapter {

    override val sdkInt: Int
        get() = Build.VERSION.SDK_INT

    override fun hasPostNotificationRuntimePermission(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED
    }

    override fun areAppNotificationsEnabled(): Boolean =
        runCatching { NotificationManagerCompat.from(appContext).areNotificationsEnabled() }
            .getOrDefault(false)

    override fun ensurePluginChannelAndCheckEnabled(
        groupId: String,
        groupName: String,
        channelId: String,
        channelName: String,
        importance: PluginNotificationImportance,
    ): Boolean {
        val nm = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            ?: return false
        nm.createNotificationChannelGroup(NotificationChannelGroup(groupId, groupName))
        val osImportance = when (importance) {
            PluginNotificationImportance.LOW -> NotificationManager.IMPORTANCE_LOW
            PluginNotificationImportance.DEFAULT -> NotificationManager.IMPORTANCE_DEFAULT
            PluginNotificationImportance.HIGH -> NotificationManager.IMPORTANCE_HIGH
        }
        val channel = NotificationChannel(channelId, channelName, osImportance).apply {
            group = groupId
        }
        nm.createNotificationChannel(channel)
        val registered = nm.getNotificationChannel(channelId)
        return registered == null || registered.importance != NotificationManager.IMPORTANCE_NONE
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
        val priority = when (importance) {
            PluginNotificationImportance.LOW -> NotificationCompat.PRIORITY_LOW
            PluginNotificationImportance.DEFAULT -> NotificationCompat.PRIORITY_DEFAULT
            PluginNotificationImportance.HIGH -> NotificationCompat.PRIORITY_HIGH
        }

        val builder = NotificationCompat.Builder(appContext, channelId)
            .setSmallIcon(DefaultAssetsR.drawable.sys_ic_stat_notify)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(priority)
            .setAutoCancel(true)

        val activityClass = launcherActivityProvider()
        if (activityClass != null) {
            val tapIntent = Intent(appContext, activityClass).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(EXTRA_NOTIFY_PLUGIN_ID, pluginId)
                if (!targetRoutePath.isNullOrBlank()) {
                    putExtra(EXTRA_NOTIFY_ROUTE_PATH, targetRoutePath)
                }
            }
            val requestCode = (tag.hashCode() * 31) xor notificationId
            val pi = PendingIntent.getActivity(
                appContext,
                requestCode,
                tapIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            builder.setContentIntent(pi)
        }

        NotificationManagerCompat.from(appContext).notify(tag, notificationId, builder.build())
    }

    override fun cancelNotification(tag: String, notificationId: Int) {
        runCatching {
            NotificationManagerCompat.from(appContext).cancel(tag, notificationId)
        }
    }

    override fun openAppNotificationSettings(): Boolean {
        val primary = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, appContext.packageName)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (runCatching { appContext.startActivity(primary) }.isSuccess) {
            return true
        }
        val fallback = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", appContext.packageName, null),
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching { appContext.startActivity(fallback) }.isSuccess
    }

    companion object {
        const val EXTRA_NOTIFY_PLUGIN_ID = "sky_notify_plugin_id"
        const val EXTRA_NOTIFY_ROUTE_PATH = "sky_notify_route_path"
    }
}

/**
 * PLAN.md Section 8 & 9.4 — Per-Plugin Notification Channel & Sideloaded ROM Guidance Manager.
 */
class KernelNotificationManager(
    private val platform: NotificationPlatformAdapter,
    private val onSystemNotificationBlockedFirstTime: (pluginId: String) -> Unit = {},
) {
    private val activeIdsByPlugin = ConcurrentHashMap<String, MutableSet<Int>>()
    private val promptedBlockedGuidanceOnce = AtomicBoolean(false)

    companion object {
        private val SAFE_KEY_REGEX = Regex("[^a-z0-9_]")

        fun buildPluginChannelId(pluginId: String, subChannelId: String): String {
            val cleanSub = subChannelId.trim().lowercase().replace(SAFE_KEY_REGEX, "_").ifEmpty { "general" }
            return "plugin_${pluginId}_$cleanSub"
        }

        fun buildPluginGroupId(pluginId: String): String = "plugin_group_$pluginId"

        fun buildNotificationTag(pluginId: String): String = "sky_plugin_notify_$pluginId"
    }

    fun areSystemNotificationsEnabled(): Boolean =
        platform.hasPostNotificationRuntimePermission() && platform.areAppNotificationsEnabled()

    fun openSystemNotificationSettings(): Boolean = platform.openAppNotificationSettings()

    fun notifierForPlugin(
        meta: PluginManifestMeta,
        permissionGate: PermissionGate,
    ): Notifier = object : Notifier {

        override fun areNotificationsEnabled(): Boolean = areSystemNotificationsEnabled()

        override suspend fun notify(
            spec: PluginNotificationSpec,
            requestPermissionIfNeeded: Boolean,
        ): NotificationSendResult {
            // 1. API 33+ POST_NOTIFICATIONS runtime permission gate
            if (platform.sdkInt >= 33 && !platform.hasPostNotificationRuntimePermission()) {
                if (requestPermissionIfNeeded && Permission.POST_NOTIFICATIONS in meta.permissions) {
                    val result = permissionGate.request(Permission.POST_NOTIFICATIONS)
                    if (result != PermissionGrantState.GRANTED && !platform.hasPostNotificationRuntimePermission()) {
                        return NotificationSendResult.PERMISSION_DENIED
                    }
                } else {
                    return NotificationSendResult.PERMISSION_DENIED
                }
            }

            // 2. Sideloaded app / OS-level notification block check (`PLAN.md` 9.4)
            if (!platform.areAppNotificationsEnabled()) {
                if (promptedBlockedGuidanceOnce.compareAndSet(false, true)) {
                    onSystemNotificationBlockedFirstTime(meta.id)
                }
                return NotificationSendResult.SYSTEM_OR_CHANNEL_DISABLED
            }

            // 3. Per-plugin channel creation & channel-level block check (`PLAN.md` 8)
            val groupId = buildPluginGroupId(meta.id)
            val channelId = buildPluginChannelId(meta.id, spec.subChannelId)
            val channelEnabled = platform.ensurePluginChannelAndCheckEnabled(
                groupId = groupId,
                groupName = meta.displayName,
                channelId = channelId,
                channelName = "${meta.displayName} · ${spec.subChannelName.ifBlank { "常规提醒" }}",
                importance = spec.importance,
            )
            if (!channelEnabled) {
                if (promptedBlockedGuidanceOnce.compareAndSet(false, true)) {
                    onSystemNotificationBlockedFirstTime(meta.id)
                }
                return NotificationSendResult.SYSTEM_OR_CHANNEL_DISABLED
            }

            val tag = buildNotificationTag(meta.id)
            platform.postNotification(
                tag = tag,
                notificationId = spec.notificationId,
                channelId = channelId,
                title = spec.title,
                body = spec.body,
                importance = spec.importance,
                pluginId = meta.id,
                targetRoutePath = spec.targetRoutePath,
            )
            activeIdsByPlugin.computeIfAbsent(meta.id) { ConcurrentHashMap.newKeySet() } += spec.notificationId
            return NotificationSendResult.SENT
        }

        override fun cancel(notificationId: Int) {
            val tag = buildNotificationTag(meta.id)
            activeIdsByPlugin[meta.id]?.remove(notificationId)
            platform.cancelNotification(tag, notificationId)
        }

        override fun cancelAll() {
            cancelAllForPlugin(meta.id)
        }

        override fun openSystemNotificationSettings(): Boolean =
            platform.openAppNotificationSettings()
    }

    fun cancelAllForPlugin(pluginId: String) {
        val ids = activeIdsByPlugin.remove(pluginId)?.toList().orEmpty()
        val tag = buildNotificationTag(pluginId)
        for (id in ids) {
            platform.cancelNotification(tag, id)
        }
    }

    /**
     * Posts a kernel-owned notification for M5 background self-test completion when permitted.
     */
    fun postSystemDiagnosticNotice(notificationId: Int, title: String, body: String): Boolean {
        if (platform.sdkInt >= 33 && !platform.hasPostNotificationRuntimePermission()) return false
        if (!platform.areAppNotificationsEnabled()) return false
        val channelOk = platform.ensurePluginChannelAndCheckEnabled(
            groupId = "sky_system_group",
            groupName = "系统诊断与维护",
            channelId = "sky_system_diagnostics",
            channelName = "后台定时测试结果",
            importance = PluginNotificationImportance.DEFAULT,
        )
        if (!channelOk) return false
        platform.postNotification(
            tag = "sky_system_diag",
            notificationId = notificationId,
            channelId = "sky_system_diagnostics",
            title = title,
            body = body,
            importance = PluginNotificationImportance.DEFAULT,
            pluginId = "__kernel__",
            targetRoutePath = null,
        )
        return true
    }
}
