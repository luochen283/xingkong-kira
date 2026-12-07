package dev.planetarium.sky.kernel.compat

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class VendorIntentSpec(
    val packageName: String? = null,
    val className: String? = null,
    val action: String? = null,
    val usePackageUri: Boolean = false,
)

@Serializable
data class VendorSettingEntry(
    val vendorId: String,
    val displayName: String,
    val manufacturers: List<String>,
    val guidePath: String,
    val guideSummary: String,
    val intents: List<VendorIntentSpec>,
)

@Serializable
data class VendorSettingsCatalog(
    val schemaVersion: Int = 1,
    val vendors: List<VendorSettingEntry> = emptyList(),
)

enum class VendorJumpOutcome {
    OPENED_PRIMARY,
    OPENED_VENDOR_FALLBACK,
    FALLBACK_APP_DETAILS,
    FAILED_NO_CRASH,
}

data class ResolvedIntentCandidate(
    val description: String,
    val packageName: String? = null,
    val className: String? = null,
    val action: String? = null,
    val packageDataSchemeTarget: String? = null,
)

fun interface VendorIntentLauncher {
    fun tryLaunch(candidate: ResolvedIntentCandidate): Boolean
}

/**
 * PLAN.md Section 8, 9.1, & 9.4 — Data-driven OEM background keep-alive settings navigator (`kernel/compat/`).
 *
 * Centralizes all manufacturer-specific setting jumps inside `:kernel:compat` so plugins never
 * read `Build.MANUFACTURER` or `Build.BRAND`. Every jump attempt is wrapped in `try-catch`, and
 * if all vendor components fail, execution deterministically falls back to the OS App Details page.
 */
object VendorSettingsNavigator {

    const val ASSET_PATH = "compat/vendor_settings.json"
    const val ACTION_APP_DETAILS = "android.settings.APPLICATION_DETAILS_SETTINGS"
    const val ACTION_REQUEST_IGNORE_BATTERY = "android.settings.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS"
    const val ACTION_BATTERY_OPT_LIST = "android.settings.IGNORE_BATTERY_OPTIMIZATION_SETTINGS"

    private val parser = Json { ignoreUnknownKeys = true }

    fun parseCatalog(jsonText: String): VendorSettingsCatalog =
        parser.decodeFromString(VendorSettingsCatalog.serializer(), jsonText)

    fun loadCatalog(context: Context): VendorSettingsCatalog = runCatching {
        context.assets.open(ASSET_PATH).bufferedReader().use { parseCatalog(it.readText()) }
    }.getOrElse {
        VendorSettingsCatalog(
            schemaVersion = 1,
            vendors = listOf(
                VendorSettingEntry(
                    vendorId = "default",
                    displayName = "通用 Android 系统",
                    manufacturers = listOf("*"),
                    guidePath = "系统设置 -> 应用 -> 本应用 -> 电池",
                    guideSummary = "将后台电池使用权限设为「无限制」。",
                    intents = listOf(VendorIntentSpec(action = ACTION_APP_DETAILS, usePackageUri = true)),
                )
            ),
        )
    }

    fun matchVendorEntry(
        catalog: VendorSettingsCatalog,
        manufacturerRaw: String = Build.MANUFACTURER.orEmpty(),
        brandRaw: String = Build.BRAND.orEmpty(),
    ): VendorSettingEntry {
        val m = manufacturerRaw.trim().lowercase()
        val b = brandRaw.trim().lowercase()
        val matched = catalog.vendors.firstOrNull { entry ->
            entry.manufacturers.any { token ->
                val t = token.trim().lowercase()
                t != "*" && (m.contains(t) || b.contains(t))
            }
        }
        return matched
            ?: catalog.vendors.firstOrNull { "*" in it.manufacturers || it.vendorId == "default" }
            ?: VendorSettingEntry(
                vendorId = "default",
                displayName = "通用 Android 系统",
                manufacturers = listOf("*"),
                guidePath = "系统设置 -> 应用 -> 本应用 -> 电池",
                guideSummary = "将后台电池使用权限设为「无限制」。",
                intents = emptyList(),
            )
    }

    fun androidContextLauncher(context: Context): VendorIntentLauncher = VendorIntentLauncher { candidate ->
        try {
            val intent = Intent().apply {
                if (!candidate.packageName.isNullOrBlank() && !candidate.className.isNullOrBlank()) {
                    component = ComponentName(candidate.packageName, candidate.className)
                }
                if (!candidate.action.isNullOrBlank()) {
                    action = candidate.action
                }
                if (!candidate.packageDataSchemeTarget.isNullOrBlank()) {
                    data = Uri.fromParts("package", candidate.packageDataSchemeTarget, null)
                }
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Executes the ordered Intent chain for [entry] and guarantees fallback to
     * `ACTION_APPLICATION_DETAILS_SETTINGS` without ever throwing an uncaught exception.
     */
    fun launchEntryWithFallback(
        entry: VendorSettingEntry,
        appPackageName: String,
        launcher: VendorIntentLauncher,
    ): VendorJumpOutcome {
        entry.intents.forEachIndexed { index, spec ->
            val candidate = ResolvedIntentCandidate(
                description = "${entry.vendorId}#$index",
                packageName = spec.packageName,
                className = spec.className,
                action = spec.action,
                packageDataSchemeTarget = if (spec.usePackageUri) appPackageName else null,
            )
            val ok = try {
                launcher.tryLaunch(candidate)
            } catch (_: Throwable) {
                false
            }
            if (ok) {
                return if (index == 0 && !(spec.action == ACTION_APP_DETAILS && spec.packageName == null)) {
                    VendorJumpOutcome.OPENED_PRIMARY
                } else if (spec.action == ACTION_APP_DETAILS && spec.packageName == null) {
                    VendorJumpOutcome.FALLBACK_APP_DETAILS
                } else {
                    VendorJumpOutcome.OPENED_VENDOR_FALLBACK
                }
            }
        }

        // Guaranteed final fallback: System App Details page (`PLAN.md` 9.4)
        val appDetailsCandidate = ResolvedIntentCandidate(
            description = "fallback:app_details",
            action = ACTION_APP_DETAILS,
            packageDataSchemeTarget = appPackageName,
        )
        val detailsOk = try {
            launcher.tryLaunch(appDetailsCandidate)
        } catch (_: Throwable) {
            false
        }
        return if (detailsOk) {
            VendorJumpOutcome.FALLBACK_APP_DETAILS
        } else {
            VendorJumpOutcome.FAILED_NO_CRASH
        }
    }

    fun isIgnoringBatteryOptimizations(context: Context): Boolean = runCatching {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return@runCatching false
        pm.isIgnoringBatteryOptimizations(context.packageName)
    }.getOrDefault(false)

    @SuppressLint("BatteryLife")
    fun requestIgnoreBatteryOptimizations(
        appPackageName: String,
        anyPluginDeclaresBackground: Boolean,
        alreadyIgnoring: Boolean,
        launcher: VendorIntentLauncher,
    ): VendorJumpOutcome {
        if (!anyPluginDeclaresBackground || alreadyIgnoring) {
            return VendorJumpOutcome.OPENED_PRIMARY
        }
        val directReq = ResolvedIntentCandidate(
            description = "battery:request_ignore",
            action = ACTION_REQUEST_IGNORE_BATTERY,
            packageDataSchemeTarget = appPackageName,
        )
        if (runCatching { launcher.tryLaunch(directReq) }.getOrDefault(false)) {
            return VendorJumpOutcome.OPENED_PRIMARY
        }
        val listFallback = ResolvedIntentCandidate(
            description = "battery:list_settings",
            action = ACTION_BATTERY_OPT_LIST,
        )
        if (runCatching { launcher.tryLaunch(listFallback) }.getOrDefault(false)) {
            return VendorJumpOutcome.OPENED_VENDOR_FALLBACK
        }
        val appDetails = ResolvedIntentCandidate(
            description = "battery:app_details",
            action = ACTION_APP_DETAILS,
            packageDataSchemeTarget = appPackageName,
        )
        return if (runCatching { launcher.tryLaunch(appDetails) }.getOrDefault(false)) {
            VendorJumpOutcome.FALLBACK_APP_DETAILS
        } else {
            VendorJumpOutcome.FAILED_NO_CRASH
        }
    }
}
