package dev.planetarium.sky.pluginapi

/**
 * PLAN.md Section 9.1 — Capability-based device descriptor exposed via [PluginContext.device].
 *
 * Plugins are forbidden from reading `Build.MANUFACTURER` or `Build.BRAND`; all hardware/OS
 * capability checks are normalized centrally by `:kernel:compat` and `:capabilities:security`.
 */
data class PluginDeviceCapabilities(
    val sdkInt: Int = 28,
    val keystoreBackend: String = "TEE",
    val supportsAppLockAuth: Boolean = false,
    val hasSecureLockScreen: Boolean = false,
    val supportsPartialPhotoAccess: Boolean = false,
    val supportsSensitiveClipboardFlag: Boolean = false,
    val supportsWebViewSnapshot: Boolean = true,
    val supportsWebViewLive: Boolean = true,
    val supportsPhotoPickerNative: Boolean = false,
    val supportsExactAlarm: Boolean = true,
    val areNotificationsEnabled: Boolean = true,
    val ignoringBatteryOptimizations: Boolean = false,
    val lastMemoryTrimLevel: Int = 0,
)
