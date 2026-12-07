package dev.planetarium.sky.pluginapi

import androidx.compose.runtime.Stable
import kotlinx.coroutines.CoroutineScope

/**
 * Legacy text logger provided to each plugin via [PluginContext.logger].
 * Text payloads pass through central regex scrubbing; structured events use the closed schema in [DiagnosticEvent].
 */
interface PluginLogger {
    fun d(message: String)
    fun i(message: String)
    fun w(message: String)
    fun e(message: String, throwable: Throwable? = null)
}

/** Optional additive event sink, implemented by hosts that advertise structured-diagnostics-v1. */
interface StructuredDiagnosticLogger : PluginLogger {
    fun record(event: DiagnosticEvent)
}

/**
 * Sole capability gateway injected into [Plugin.activate] (PLAN.md Section 3, 4.1, & 5).
 *
 * Strictly hides Android `Context`, `Activity`, `File`, `SharedPreferences`, and `WebView`
 * so plugins cannot bypass kernel lifecycle, encryption, permission, or sandbox boundaries.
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
