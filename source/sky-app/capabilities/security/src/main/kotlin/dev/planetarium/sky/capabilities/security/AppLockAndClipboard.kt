package dev.planetarium.sky.capabilities.security

import android.app.KeyguardManager
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.PersistableBundle
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import com.google.crypto.tink.Aead
import dev.planetarium.sky.pluginapi.PluginClipboard
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.charset.StandardCharsets

@Serializable
data class AppLockConfigState(
    val globalLockEnabled: Boolean = false,
    val relockTimeoutMs: Long = DEFAULT_RELOCK_TIMEOUT_MS,
    val disabledSensitivePluginLocks: Set<String> = emptySet(),
) {
    companion object {
        // PLAN.md Section 5.5 & 13: Re-lock after 2 minutes in background by default
        const val DEFAULT_RELOCK_TIMEOUT_MS: Long = 2 * 60 * 1000L
    }
}

/**
 * PLAN.md Section 5.5 & 13 — UI App Lock Manager (`BIOMETRIC_WEAK | DEVICE_CREDENTIAL`).
 *
 * Strictly decoupled from data encryption keys:
 * - Global lock defaults to `false`; `sensitive = true` plugins default to locked (`true`), user-toggleable.
 * - Uses `BIOMETRIC_WEAK | DEVICE_CREDENTIAL` (works on API 28..37 and HarmonyOS Class-2 face/fingerprint/PIN without GMS).
 * - If device has NO secure lockscreen configured, App Lock cannot be turned on; sensitive plugins display a
 *   non-blocking security recommendation without blocking entry (`PLAN.md` 5.5).
 */
class AppLockManager(
    private val appContext: Context,
    private val configFile: File,
    private val aeadProvider: () -> Aead?,
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    companion object {
        private val CONFIG_AAD = "sky:applock:config:v1".toByteArray(StandardCharsets.UTF_8)
        private const val AUTHENTICATORS =
            BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL

        private val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
    }

    private val _config = MutableStateFlow(loadConfig())
    val config: StateFlow<AppLockConfigState> = _config.asStateFlow()

    private val _sessionUnlocked = MutableStateFlow(!_config.value.globalLockEnabled)
    val sessionUnlocked: StateFlow<Boolean> = _sessionUnlocked.asStateFlow()

    private val unlockedSensitivePlugins = MutableStateFlow<Set<String>>(emptySet())
    private var lastBackgroundedAtMs: Long? = null

    fun hasDeviceSecureLockScreen(): Boolean {
        return runCatching {
            val kg = appContext.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
            if (kg?.isDeviceSecure == true) return@runCatching true
            val bm = BiometricManager.from(appContext)
            bm.canAuthenticate(AUTHENTICATORS) == BiometricManager.BIOMETRIC_SUCCESS
        }.getOrDefault(false)
    }

    fun isGlobalGateLocked(): Boolean {
        if (!hasDeviceSecureLockScreen()) return false
        return _config.value.globalLockEnabled && !_sessionUnlocked.value
    }

    fun isSensitivePluginLockEnabled(pluginId: String): Boolean {
        return pluginId !in _config.value.disabledSensitivePluginLocks
    }

    fun requiresPluginUnlock(pluginId: String, isPluginSensitive: Boolean): Boolean {
        if (!isPluginSensitive) return false
        if (!isSensitivePluginLockEnabled(pluginId)) return false
        if (!hasDeviceSecureLockScreen()) return false
        return pluginId !in unlockedSensitivePlugins.value
    }

    fun setGlobalLockEnabled(enabled: Boolean): Boolean {
        if (enabled && !hasDeviceSecureLockScreen()) {
            return false
        }
        val updated = _config.value.copy(globalLockEnabled = enabled)
        persistConfig(updated)
        if (!enabled) {
            _sessionUnlocked.value = true
        }
        return true
    }

    fun setRelockTimeoutMs(timeoutMs: Long) {
        val coerced = timeoutMs.coerceIn(0L, 60 * 60 * 1000L)
        persistConfig(_config.value.copy(relockTimeoutMs = coerced))
    }

    fun setSensitivePluginLockEnabled(pluginId: String, enabled: Boolean) {
        val nextSet = _config.value.disabledSensitivePluginLocks.toMutableSet()
        if (enabled) nextSet -= pluginId else nextSet += pluginId
        persistConfig(_config.value.copy(disabledSensitivePluginLocks = nextSet))
        if (!enabled) {
            unlockedSensitivePlugins.value = unlockedSensitivePlugins.value + pluginId
        }
    }

    fun lockNowForTesting() {
        if (hasDeviceSecureLockScreen()) {
            if (_config.value.globalLockEnabled) {
                _sessionUnlocked.value = false
            }
            unlockedSensitivePlugins.value = emptySet()
        }
    }

    fun onAppBackgrounded() {
        lastBackgroundedAtMs = clockMs()
    }

    fun onAppForegrounded() {
        val bgAt = lastBackgroundedAtMs ?: return
        lastBackgroundedAtMs = null
        val elapsed = (clockMs() - bgAt).coerceAtLeast(0L)
        if (elapsed >= _config.value.relockTimeoutMs) {
            if (_config.value.globalLockEnabled && hasDeviceSecureLockScreen()) {
                _sessionUnlocked.value = false
            }
            unlockedSensitivePlugins.value = emptySet()
        }
    }

    fun markGlobalUnlocked() {
        _sessionUnlocked.value = true
    }

    fun markPluginUnlocked(pluginId: String) {
        unlockedSensitivePlugins.value = unlockedSensitivePlugins.value + pluginId
    }

    fun promptUnlock(
        activity: FragmentActivity,
        title: String,
        subtitle: String,
        onResult: (success: Boolean, message: String?) -> Unit,
    ) {
        if (!hasDeviceSecureLockScreen()) {
            onResult(true, "当前设备未设置安全锁屏，已按规范放行并提示设置锁屏。")
            return
        }

        val executor = ContextCompat.getMainExecutor(activity)
        val prompt = BiometricPrompt(
            activity,
            executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    onResult(true, null)
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    onResult(false, errString.toString())
                }

                override fun onAuthenticationFailed() {
                    // BiometricPrompt stays open for retry; final cancellation comes via onAuthenticationError
                }
            },
        )

        val promptInfo = BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setSubtitle(subtitle)
            .setAllowedAuthenticators(AUTHENTICATORS)
            .build()

        runCatching {
            prompt.authenticate(promptInfo)
        }.onFailure { err ->
            onResult(false, err.message ?: "无法拉起系统身份验证")
        }
    }

    private fun loadConfig(): AppLockConfigState {
        if (!configFile.isFile) return AppLockConfigState()
        return runCatching {
            val aead = aeadProvider() ?: return AppLockConfigState()
            val plain = aead.decrypt(configFile.readBytes(), CONFIG_AAD)
            json.decodeFromString(AppLockConfigState.serializer(), String(plain, StandardCharsets.UTF_8))
        }.getOrDefault(AppLockConfigState())
    }

    private fun persistConfig(next: AppLockConfigState) {
        _config.value = next
        runCatching {
            val aead = aeadProvider() ?: return
            val encoded = json.encodeToString(AppLockConfigState.serializer(), next).toByteArray(StandardCharsets.UTF_8)
            AtomicFileIo.writeBytesAtomic(configFile, aead.encrypt(encoded, CONFIG_AAD))
        }
    }
}

/**
 * PLAN.md Section 5.5 — Sensitive Clipboard Gateway:
 * Marks `ClipDescription.EXTRA_IS_SENSITIVE = true` (API 33+ standard + compat extra)
 * and automatically clears the primary clipboard after [autoClearDelayMs] (default 60 seconds).
 */
class SensitiveClipboardManager(
    private val appContext: Context,
    private val scope: CoroutineScope,
    private val autoClearDelayMs: Long = 60_000L,
) : PluginClipboard {

    private var pendingClearJob: Job? = null

    override fun copyText(label: String, text: String, sensitive: Boolean) {
        val clipboard = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        runCatching {
            val clip = ClipData.newPlainText(label, text)
            if (sensitive) {
                val extras = PersistableBundle().apply {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                    } else {
                        putBoolean("android.content.extra.IS_SENSITIVE", true)
                    }
                }
                clip.description.extras = extras
            }
            clipboard.setPrimaryClip(clip)
        }

        pendingClearJob?.cancel()
        if (sensitive) {
            pendingClearJob = scope.launch {
                delay(autoClearDelayMs)
                runCatching {
                    val current = clipboard.primaryClip
                    val firstText = current?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()
                    if (firstText == text) {
                        runCatching {
                            clipboard.clearPrimaryClip()
                        }.onFailure {
                            clipboard.setPrimaryClip(ClipData.newPlainText("", ""))
                        }
                    }
                }
            }
        }
    }
}
