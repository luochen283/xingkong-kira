package dev.planetarium.sky.pluginapi

/**
 * Runtime permissions declarable by a plugin in `kernelPlugin { permissions(...) }` (PLAN.md 4.1).
 * Must match `<uses-permission>` in the plugin's `AndroidManifest.xml` 1-to-1.
 */
enum class Permission(val androidPermission: String) {
    CAMERA("android.permission.CAMERA"),
    RECORD_AUDIO("android.permission.RECORD_AUDIO"),
    POST_NOTIFICATIONS("android.permission.POST_NOTIFICATIONS"),
    READ_MEDIA_IMAGES("android.permission.READ_MEDIA_IMAGES"),
    READ_MEDIA_VIDEO("android.permission.READ_MEDIA_VIDEO"),
    ACCESS_COARSE_LOCATION("android.permission.ACCESS_COARSE_LOCATION"),
    ACCESS_FINE_LOCATION("android.permission.ACCESS_FINE_LOCATION"),
}

/**
 * Plugin background execution policy (PLAN.md 4.1 & Section 8).
 */
enum class BackgroundPolicy {
    None,
    Deferrable,
    Exact,
    ShortForeground,
}

/**
 * Seven-state lifecycle machine for every compiled plugin (`PLAN.md` 4.1 & DeepSeek Harness model):
 * - [REGISTERED]: Cold-start metadata & ports registered (`< 5ms`, zero heavy work).
 * - [ACTIVE]: `activate(context)` completed; UI / coroutines / ports active.
 * - [INACTIVE]: `deactivate()` completed and `pluginScope` cancelled; eligible for lazy re-activation.
 * - [DISABLED]: Turned off (or non-default plugin not yet enabled by user); blocks navigation & tasks.
 * - [UNINSTALLED]: Explicitly uninstalled by user (even for built-in default plugins); hidden from shell &
 *   detached from all pipelines until the user explicitly reinstalls it.
 * - [QUARANTINED]: Automatically isolated by kernel after crash threshold (>= 2 crashes in 60s).
 * - [DATA_LOCKED]: Plugin `dataVersion` mismatch / migration failure; blocks read/write to prevent corruption.
 */
enum class PluginState {
    REGISTERED,
    ACTIVE,
    INACTIVE,
    DISABLED,
    UNINSTALLED,
    QUARANTINED,
    DATA_LOCKED,
}

/**
 * Static manifest metadata generated into `GeneratedManifest.META` (PLAN.md 4.1).
 * Safe Mode reads this pure value object without instantiating the [Plugin] class.
 *
 * @property defaultEnabled Whether this module is a built-in default plugin enabled out-of-the-box (`true`)
 * or an optional plugin off by default (`false`). Both kinds can be disabled or uninstalled by the user.
 */
data class PluginManifestMeta(
    val id: String,
    val displayName: String,
    val packageName: String,
    val dataVersion: Int,
    val sensitive: Boolean,
    val background: BackgroundPolicy,
    val permissions: Set<Permission>,
    val defaultEnabled: Boolean = true,
)

/**
 * Entry in `:app`'s generated `PluginIndex`.
 * Separates static [meta] from lazy [factory] so Safe Mode never constructs plugin classes.
 */
data class PluginIndexEntry(
    val meta: PluginManifestMeta,
    val factory: () -> Plugin,
)
