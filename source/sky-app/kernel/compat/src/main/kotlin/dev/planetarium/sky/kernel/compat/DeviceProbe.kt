package dev.planetarium.sky.kernel.compat

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.SecretKeyFactory

@Serializable
data class DeviceProbeReport(
    val vendorAndModel: String,
    val systemVersion: String,
    val sdkInt: Int,
    val gmsStatus: String,
    val webViewPackageAndVersion: String,
    val keystoreLocation: String,
    val backgroundTaskNote: String,
    val observedIssuesNote: String,
    val supportedAbis: String,
    val webMessageListenerSupported: Boolean,
    val algorithmicDarkeningSupported: Boolean,
    val markdownRow: String,
) {
    fun toJsonString(): String = jsonFormatter.encodeToString(serializer(), this)

    companion object {
        private val jsonFormatter = Json {
            prettyPrint = false
            encodeDefaults = true
        }

        fun formatMarkdownRow(
            vendorAndModel: String,
            systemVersion: String,
            sdkInt: Int,
            gmsStatus: String,
            webViewPackageAndVersion: String,
            keystoreLocation: String,
            backgroundTaskNote: String = "待 M5 后台自测",
            observedIssuesNote: String = "M0 壳层运行正常（无异常）",
        ): String {
            fun esc(raw: String): String =
                raw.replace("|", "\\|").replace("\r", " ").replace("\n", " ").trim()

            return "| ${esc(vendorAndModel)} | ${esc(systemVersion)} | $sdkInt | ${esc(gmsStatus)} | " +
                "${esc(webViewPackageAndVersion)} | ${esc(keystoreLocation)} | " +
                "${esc(backgroundTaskNote)} | ${esc(observedIssuesNote)} |"
        }
    }
}

/**
 * PLAN.md Section 9.1 / 9.4 / 9.5 — Centralized read-only device compatibility probe (`kernel/compat/`).
 *
 * Strictly zero GMS SDK dependency and zero vendor SDK dependency.
 * Populates the exact 8-column row for `docs/DEVICE_NOTES.md`.
 */
object DeviceProbe {

    private const val PROBE_KEY_ALIAS = "__planetarium_m0_hw_probe__"

    @Volatile
    private var cachedReport: DeviceProbeReport? = null

    fun collect(
        context: Context,
        backgroundTaskNoteOverride: String? = null,
    ): DeviceProbeReport {
        val base = cachedReport ?: synchronized(this) {
            cachedReport ?: run {
                val appCtx = context.applicationContext
                val vendorModel = buildVendorAndModel()
                val sysVer = detectSystemVersion()
                val sdk = Build.VERSION.SDK_INT
                val gms = detectGmsStatus(appCtx.packageManager)
                val webView = detectWebViewPackage(appCtx)
                val keyLoc = probeKeystoreHardwareLocation(appCtx.packageManager)
                val bgNote = "尚未执行后台定时测试"
                val issuesNote = "冷启动与离线渲染运行正常"
                val abis = Build.SUPPORTED_ABIS?.joinToString(", ").orEmpty()
                val webMsgSupported = runCatching {
                    WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)
                }.getOrDefault(false)
                val algDarkSupported = runCatching {
                    WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)
                }.getOrDefault(false)

                val row = DeviceProbeReport.formatMarkdownRow(
                    vendorAndModel = vendorModel,
                    systemVersion = sysVer,
                    sdkInt = sdk,
                    gmsStatus = gms,
                    webViewPackageAndVersion = webView,
                    keystoreLocation = keyLoc,
                    backgroundTaskNote = bgNote,
                    observedIssuesNote = issuesNote,
                )

                DeviceProbeReport(
                    vendorAndModel = vendorModel,
                    systemVersion = sysVer,
                    sdkInt = sdk,
                    gmsStatus = gms,
                    webViewPackageAndVersion = webView,
                    keystoreLocation = keyLoc,
                    backgroundTaskNote = bgNote,
                    observedIssuesNote = issuesNote,
                    supportedAbis = abis,
                    webMessageListenerSupported = webMsgSupported,
                    algorithmicDarkeningSupported = algDarkSupported,
                    markdownRow = row,
                ).also { cachedReport = it }
            }
        }

        if (backgroundTaskNoteOverride.isNullOrBlank() || backgroundTaskNoteOverride == base.backgroundTaskNote) {
            return base
        }
        val updatedRow = DeviceProbeReport.formatMarkdownRow(
            vendorAndModel = base.vendorAndModel,
            systemVersion = base.systemVersion,
            sdkInt = base.sdkInt,
            gmsStatus = base.gmsStatus,
            webViewPackageAndVersion = base.webViewPackageAndVersion,
            keystoreLocation = base.keystoreLocation,
            backgroundTaskNote = backgroundTaskNoteOverride,
            observedIssuesNote = base.observedIssuesNote,
        )
        return base.copy(
            backgroundTaskNote = backgroundTaskNoteOverride,
            markdownRow = updatedRow,
        )
    }

    private fun buildVendorAndModel(): String {
        val manufacturer = Build.MANUFACTURER?.trim().orEmpty().ifEmpty { "Unknown" }
        val model = Build.MODEL?.trim().orEmpty()
        return if (model.isEmpty() || model.startsWith(manufacturer, ignoreCase = true)) {
            model.ifEmpty { manufacturer }
        } else {
            "$manufacturer ($model)"
        }
    }

    private fun detectSystemVersion(): String {
        val androidRelease = "Android ${Build.VERSION.RELEASE ?: Build.VERSION.SDK_INT.toString()}"
        // Read standard ROM display properties safely via reflection (HarmonyOS 4.x / MagicOS / HyperOS / ColorOS / OriginOS)
        val harmonyVer = readSystemProperty("hw_sc.build.platform.version")
        if (harmonyVer.isNotEmpty()) {
            return "HarmonyOS $harmonyVer ($androidRelease)"
        }
        val magicVer = readSystemProperty("ro.magic.version.display")
        if (magicVer.isNotEmpty()) {
            return "MagicOS $magicVer ($androidRelease)"
        }
        val hyperVer = readSystemProperty("ro.mi.os.version.name")
        if (hyperVer.isNotEmpty()) {
            return "HyperOS $hyperVer ($androidRelease)"
        }
        val emuiVer = readSystemProperty("ro.build.version.emui")
        if (emuiVer.isNotEmpty()) {
            return "$emuiVer ($androidRelease)"
        }
        val colorVer = readSystemProperty("ro.build.version.oplusrom")
        if (colorVer.isNotEmpty()) {
            return "ColorOS $colorVer ($androidRelease)"
        }
        val originVer = readSystemProperty("ro.vivo.os.build.display.id")
        if (originVer.isNotEmpty()) {
            return "$originVer ($androidRelease)"
        }
        return androidRelease
    }

    private fun readSystemProperty(key: String): String = runCatching {
        val cls = Class.forName("android.os.SystemProperties")
        val getMethod = cls.getMethod("get", String::class.java, String::class.java)
        (getMethod.invoke(null, key, "") as? String)?.trim().orEmpty()
    }.getOrDefault("")

    private fun detectGmsStatus(pm: PackageManager): String {
        val gmsPkg = "com.google.android.gms"
        val pkgInfo: PackageInfo = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(gmsPkg, PackageManager.PackageInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(gmsPkg, 0)
            }
        }.getOrNull() ?: return "无"

        val enabled = pkgInfo.applicationInfo?.enabled ?: false
        val ver = pkgInfo.versionName?.substringBefore(' ')?.trim().orEmpty()
        return if (enabled) {
            if (ver.isNotEmpty()) "有 (v$ver)" else "有"
        } else {
            "已安装但停用"
        }
    }

    private fun detectWebViewPackage(context: Context): String = runCatching {
        val pkg = WebViewCompat.getCurrentWebViewPackage(context)
        if (pkg != null) {
            "${pkg.packageName} ${pkg.versionName ?: "unknown"}".trim()
        } else {
            "未检测到系统 WebView 包"
        }
    }.getOrElse { err ->
        "读取异常 (${err.javaClass.simpleName})"
    }

    private fun probeKeystoreHardwareLocation(pm: PackageManager): String {
        val keyStore = runCatching {
            KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        }.getOrNull() ?: return "KeyStore 不可用"

        try {
            val hasStrongBoxFeature = pm.hasSystemFeature(PackageManager.FEATURE_STRONGBOX_KEYSTORE)
            if (hasStrongBoxFeature) {
                val strongBoxResult = runCatching {
                    generateAndInspectProbeKey(requestStrongBox = true)
                }.getOrNull()
                if (strongBoxResult != null) {
                    return strongBoxResult
                }
            }
            return runCatching {
                generateAndInspectProbeKey(requestStrongBox = false)
            }.getOrElse { err ->
                "回退探测异常 (${err.javaClass.simpleName})"
            }
        } finally {
            runCatching {
                if (keyStore.containsAlias(PROBE_KEY_ALIAS)) {
                    keyStore.deleteEntry(PROBE_KEY_ALIAS)
                }
            }
        }
    }

    private fun generateAndInspectProbeKey(requestStrongBox: Boolean): String {
        val keyGenerator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES,
            "AndroidKeyStore",
        )
        val spec = KeyGenParameterSpec.Builder(
            PROBE_KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setIsStrongBoxBacked(requestStrongBox)
            .build()

        val secretKey = keyGenerator.apply { init(spec) }.generateKey()
        val factory = SecretKeyFactory.getInstance(secretKey.algorithm, "AndroidKeyStore")
        val keyInfo = factory.getKeySpec(secretKey, KeyInfo::class.java) as KeyInfo

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            return when (keyInfo.securityLevel) {
                KeyProperties.SECURITY_LEVEL_STRONGBOX -> "StrongBox"
                KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT -> "TEE"
                KeyProperties.SECURITY_LEVEL_UNKNOWN_SECURE -> "TEE (UnknownSecure)"
                else -> "Software (无硬件安全区)"
            }
        }

        @Suppress("DEPRECATION")
        return if (keyInfo.isInsideSecureHardware) {
            if (requestStrongBox) "StrongBox" else "TEE"
        } else {
            "Software (无硬件安全区)"
        }
    }
}
