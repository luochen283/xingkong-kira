package dev.planetarium.sky.pluginapi

import androidx.compose.runtime.Stable
import kotlinx.coroutines.CoroutineScope

/**
 * Structured logger provided to each plugin via [PluginContext.logger].
 * All payloads pass through central regex scrubbing (`PLAN.md` 5.6); sensitive plugins receive extra masking.
 */
interface PluginLogger {
    fun d(message: String)
    fun i(message: String)
    fun w(message: String)
    fun e(message: String, throwable: Throwable? = null)
}

/**
 * Sole capability gateway injected into [Plugin.activate] (PLAN.md Section 3, 4.1, & 5).
 *
 * Strictly hides Android `Context`, `Activity`, `File`, `SharedPreferences`, and `WebView`
 * so plugins cannot bypass kernel lifecycle, encryption, permission, or sandbox boundaries.
 *
 * 稳定性契约（`@Stable`）：本接口全部成员均为 `val`，且在一次插件会话（`activate` 到
 * `deactivate`）内指向同一组长生命周期对象，不会被原地替换。会话结束时内核重建整个
 * `PluginContext`，不复用旧实例。注意这里保证的是**引用稳定**，
 * 其中 `storage` / `kv` / `database` 等持有的**数据**当然会变——插件读取数据仍需自行
 * 用 `StateFlow` / `LaunchedEffect` 等方式订阅，`@Stable` 不代表数据不变。
 */
@Stable
interface PluginContext {
    val pluginId: String
    val manifest: PluginManifestMeta

    /**
     * Supervised coroutine scope bound to this plugin's active session.
     * Automatically cancelled by the kernel when [Plugin.deactivate] runs or the plugin is quarantined.
     */
    val pluginScope: CoroutineScope

    val navigator: PluginNavigator
    val eventBus: EventBus
    val services: ServiceLocator
    val pipes: PluginPipeEndpoint get() = PluginPipeEndpoint.NoOp
    val blobs: PluginBlobBroker get() = PluginBlobBroker.NoOp
    val logger: PluginLogger

    // M2 Security, Encrypted Storage, Permission Gate, & Device Capabilities
    val storage: PluginStorage
    val kv: PluginKeyValueStore
    val database: PluginDatabase
    val permissions: PermissionGate
    val clipboard: PluginClipboard
    val fileShare: PluginFileShare
    val documents: DocumentPicker get() = DocumentPicker.None
    val device: PluginDeviceCapabilities

    // M4 Asset Pipeline & Encrypted Runtime Media (PLAN.md Section 7.4)
    val assets: AssetService
    val mediaStore: MediaStore

    // M5 Background Task Scheduler & Per-Plugin Notification Channels (PLAN.md Section 4.2 & 8)
    val scheduler: TaskScheduler
    val notifications: Notifier

    // PLAN.md Section 4.2 ergonomic aliases
    val scope: CoroutineScope get() = pluginScope
    val events: EventBus get() = eventBus
    val log: PluginLogger get() = logger
    val media: MediaStore get() = mediaStore

    @Deferred("D-01")
    val http: PluginHttp

    @Deferred("D-04")
    val audio: AudioPlayer

    @Deferred("D-05")
    val rawAssets: RawAssetReader
}
