package dev.planetarium.sky.buildlogic

import org.gradle.api.Action
import org.gradle.api.GradleException
import org.gradle.api.model.ObjectFactory
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.provider.SetProperty
import java.util.Locale
import javax.inject.Inject

/**
 * Compile-time permission enum usable directly inside `kernelPlugin {}` (PLAN.md 4.1).
 * Maps 1-to-1 to `dev.planetarium.sky.pluginapi.Permission` and Android `<uses-permission>`.
 */
enum class PluginPermissionSpec(val androidPermission: String) {
    CAMERA("android.permission.CAMERA"),
    RECORD_AUDIO("android.permission.RECORD_AUDIO"),
    POST_NOTIFICATIONS("android.permission.POST_NOTIFICATIONS"),
    READ_MEDIA_IMAGES("android.permission.READ_MEDIA_IMAGES"),
    READ_MEDIA_VIDEO("android.permission.READ_MEDIA_VIDEO"),
    ACCESS_COARSE_LOCATION("android.permission.ACCESS_COARSE_LOCATION"),
    ACCESS_FINE_LOCATION("android.permission.ACCESS_FINE_LOCATION"),
}

/**
 * Compile-time background execution policy usable directly inside `kernelPlugin {}` (PLAN.md 4.1 & 8).
 * Maps 1-to-1 to `dev.planetarium.sky.pluginapi.BackgroundPolicy`.
 */
enum class PluginBackgroundPolicySpec {
    None,
    Deferrable,
    Exact,
    ShortForeground,
}

/**
 * D-05 [暂定·可扩展]: Per-plugin asset limit relaxation DSL.
 * Requires an explicit `reason` and is reported by `./gradlew deferredReport`.
 */
class AssetLimitsDsl {
    internal val entries = mutableListOf<String>()

    fun image(maxBytes: Long? = null, maxDimensionPx: Int? = null, reason: String) {
        requireReason("image", reason)
        entries += "image(maxBytes=${maxBytes ?: "default"}, maxDimensionPx=${maxDimensionPx ?: "default"}) | reason=$reason"
    }

    fun animated(maxBytes: Long, reason: String) {
        requireReason("animated", reason)
        entries += "animated(maxBytes=$maxBytes) | reason=$reason"
    }

    fun lottie(maxBytes: Long, reason: String) {
        requireReason("lottie", reason)
        entries += "lottie(maxBytes=$maxBytes) | reason=$reason"
    }

    fun rawSingleFile(maxBytes: Long, reason: String) {
        requireReason("rawSingleFile", reason)
        entries += "rawSingleFile(maxBytes=$maxBytes) | reason=$reason"
    }

    fun pluginTotal(maxBytes: Long, reason: String) {
        requireReason("pluginTotal", reason)
        entries += "pluginTotal(maxBytes=$maxBytes) | reason=$reason"
    }

    private fun requireReason(kind: String, reason: String) {
        if (reason.isBlank()) {
            throw GradleException("[D-05 Violation] assetLimits.$kind(...) requires a non-blank reason.")
        }
    }
}

/**
 * PLAN.md Section 4.1 & Section 2 (D-01 / D-05):
 * Declarative DSL for compile-time plugins under `plugins/plugin-<id>/`.
 *
 * Exposes [Permission] and [BackgroundPolicy] scopes directly on the receiver so plugin
 * `build.gradle.kts` scripts can write `permissions(Permission.CAMERA)` and
 * `background.set(BackgroundPolicy.None)` (or `background = BackgroundPolicy.None`) cleanly.
 */
abstract class KernelPluginExtension @Inject constructor(objects: ObjectFactory) {
    val id: Property<String> = objects.property(String::class.java)
    val displayName: Property<String> = objects.property(String::class.java)
    val dataVersion: Property<Int> = objects.property(Int::class.java).convention(1)
    val sensitive: Property<Boolean> = objects.property(Boolean::class.java).convention(false)
    /**
     * Built-in default plugins set `defaultEnabled.set(true)` (enabled out-of-the-box yet uninstallable).
     * Ordinary optional plugins default to `false` (off until explicitly enabled by the user).
     */
    val defaultEnabled: Property<Boolean> = objects.property(Boolean::class.java).convention(false)
    val background: Property<PluginBackgroundPolicySpec> =
        objects.property(PluginBackgroundPolicySpec::class.java).convention(PluginBackgroundPolicySpec.None)
    val declaredPermissions: SetProperty<PluginPermissionSpec> =
        objects.setProperty(PluginPermissionSpec::class.java).convention(emptySet())
    val entryClass: Property<String> = objects.property(String::class.java)
    internal val assetRelaxationEntries: ListProperty<String> =
        objects.listProperty(String::class.java).convention(emptyList())

    /**
     * Receiver-scoped aliases so `Permission.CAMERA` & `BackgroundPolicy.None` work inside `kernelPlugin {}`.
     */
    @Suppress("PropertyName")
    val Permission = PermissionScope

    @Suppress("PropertyName")
    val BackgroundPolicy = BackgroundPolicyScope

    object PermissionScope {
        val CAMERA = PluginPermissionSpec.CAMERA
        val RECORD_AUDIO = PluginPermissionSpec.RECORD_AUDIO
        val POST_NOTIFICATIONS = PluginPermissionSpec.POST_NOTIFICATIONS
        val READ_MEDIA_IMAGES = PluginPermissionSpec.READ_MEDIA_IMAGES
        val READ_MEDIA_VIDEO = PluginPermissionSpec.READ_MEDIA_VIDEO
        val ACCESS_COARSE_LOCATION = PluginPermissionSpec.ACCESS_COARSE_LOCATION
        val ACCESS_FINE_LOCATION = PluginPermissionSpec.ACCESS_FINE_LOCATION
    }

    object BackgroundPolicyScope {
        val None = PluginBackgroundPolicySpec.None
        val Deferrable = PluginBackgroundPolicySpec.Deferrable
        val Exact = PluginBackgroundPolicySpec.Exact
        val ShortForeground = PluginBackgroundPolicySpec.ShortForeground
    }

    fun permissions(vararg perms: PluginPermissionSpec) {
        declaredPermissions.addAll(perms.toList())
    }

    fun assetLimits(action: Action<AssetLimitsDsl>) {
        val dsl = AssetLimitsDsl()
        action.execute(dsl)
        assetRelaxationEntries.addAll(dsl.entries)
    }

    /**
     * D-01 [延后·不可压缩]: Reserved declaration slot for domain allowlisting.
     * Calling this while D-01 is deferred MUST fail the build immediately.
     */
    fun allowedHosts(vararg hosts: String) {
        throw GradleException(
            "[D-01 未完成] `allowedHosts(${hosts.joinToString()})` is reserved by D-01 (网络能力). " +
                "Network capability is currently offline-locked; complete D-01 checklist in docs/PLAN.md before enabling."
        )
    }

    companion object {
        fun defaultEntryClassFqcn(pluginId: String): String {
            val pascal = pluginId.split('_')
                .filter { it.isNotEmpty() }
                .joinToString("") { part ->
                    part.replaceFirstChar { ch ->
                        if (ch.isLowerCase()) ch.titlecase(Locale.ROOT) else ch.toString()
                    }
                }
            return "dev.planetarium.sky.plugin.$pluginId.${pascal}Plugin"
        }
    }
}
