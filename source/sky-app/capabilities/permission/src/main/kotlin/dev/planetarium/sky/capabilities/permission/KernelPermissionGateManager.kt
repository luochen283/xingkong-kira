package dev.planetarium.sky.capabilities.permission

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.google.crypto.tink.Aead
import dev.planetarium.sky.capabilities.security.AtomicFileIo
import dev.planetarium.sky.pluginapi.Permission
import dev.planetarium.sky.pluginapi.PermissionGate
import dev.planetarium.sky.pluginapi.PermissionGrantState
import dev.planetarium.sky.pluginapi.PluginManifestMeta
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.charset.StandardCharsets

@Serializable
data class PluginPermissionRecord(
    val pluginApproved: Boolean = false,
    val revokedInSettings: Boolean = false,
    val promptedOnce: Boolean = false,
)

/**
 * OS permission bridge abstraction so unit tests can verify all 4 states
 * (`GRANTED`, `PARTIAL`, `DENIED`, `PERMANENTLY_DENIED`) deterministically on JVM,
 * while Android runtime binds to `ComponentActivity`'s `RequestMultiplePermissions` launcher.
 */
interface SystemPermissionBridge {
    fun sdkInt(): Int
    fun isOsPermissionGranted(androidPerm: String): Boolean
    fun shouldShowRationale(androidPerm: String): Boolean
    suspend fun launchOsPermissionPrompt(androidPerms: Array<String>): Map<String, Boolean>
}

class AndroidSystemPermissionBridge(
    private val appContext: Context,
) : SystemPermissionBridge {

    @Volatile
    var rationaleChecker: ((String) -> Boolean)? = null

    @Volatile
    var promptLauncher: (suspend (Array<String>) -> Map<String, Boolean>)? = null

    override fun sdkInt(): Int = Build.VERSION.SDK_INT

    override fun isOsPermissionGranted(androidPerm: String): Boolean {
        return ContextCompat.checkSelfPermission(appContext, androidPerm) == PackageManager.PERMISSION_GRANTED
    }

    override fun shouldShowRationale(androidPerm: String): Boolean {
        return rationaleChecker?.invoke(androidPerm) ?: false
    }

    override suspend fun launchOsPermissionPrompt(androidPerms: Array<String>): Map<String, Boolean> {
        val launcher = promptLauncher
        if (launcher != null) {
            return launcher(androidPerms)
        }
        return androidPerms.associateWith { isOsPermissionGranted(it) }
    }
}

/**
 * PLAN.md Section 5.3 — Per-plugin Runtime Permission Gateway & Encrypted Grant Ledger.
 */
class KernelPermissionGateManager(
    private val ledgerFile: File,
    private val aeadProvider: () -> Aead?,
    private val osBridge: SystemPermissionBridge,
    private val onSecurityWarning: (String) -> Unit = {},
) {
    companion object {
        private const val READ_MEDIA_VISUAL_USER_SELECTED = "android.permission.READ_MEDIA_VISUAL_USER_SELECTED"
        private val LEDGER_AAD = "sky:permission:ledger:v1".toByteArray(StandardCharsets.UTF_8)
        private val ledgerSerializer = MapSerializer(
            String.serializer(),
            MapSerializer(String.serializer(), PluginPermissionRecord.serializer()),
        )
        private val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
    }

    private val requestMutex = Mutex()
    private val _ledger = MutableStateFlow<Map<String, Map<String, PluginPermissionRecord>>>(loadLedger())
    val ledger: StateFlow<Map<String, Map<String, PluginPermissionRecord>>> = _ledger.asStateFlow()

    fun gateForPlugin(meta: PluginManifestMeta): PermissionGate {
        return object : PermissionGate {
            override suspend fun status(permission: Permission): PermissionGrantState {
                return computeEffectiveState(meta, permission)
            }

            override suspend fun request(permission: Permission): PermissionGrantState {
                return requestForPlugin(meta, permission)
            }

            override fun observeStatuses(): Flow<Map<Permission, PermissionGrantState>> {
                return _ledger.map {
                    meta.permissions.associateWith { perm -> computeEffectiveState(meta, perm) }
                }
            }
        }
    }

    /**
     * Settings UI helper (`PLAN.md` 5.3): Revoke a specific permission for a single plugin
     * without affecting other plugins.
     */
    fun revokePluginPermission(pluginId: String, permission: Permission) {
        updateRecord(pluginId, permission) { current ->
            current.copy(pluginApproved = false, revokedInSettings = true)
        }
    }

    fun refreshLedgerSnapshot() {
        _ledger.value = _ledger.value.toMap()
    }

    fun computeEffectiveState(meta: PluginManifestMeta, permission: Permission): PermissionGrantState {
        // Gate 1: Must be statically declared in kernelPlugin { permissions(...) }
        if (permission !in meta.permissions) {
            return PermissionGrantState.PERMANENTLY_DENIED
        }

        val rec = _ledger.value[meta.id]?.get(permission.name) ?: PluginPermissionRecord()
        if (rec.revokedInSettings || !rec.pluginApproved) {
            return PermissionGrantState.DENIED
        }

        return evaluateOsGrantState(permission, rec.promptedOnce)
    }

    private suspend fun requestForPlugin(
        meta: PluginManifestMeta,
        permission: Permission,
    ): PermissionGrantState = requestMutex.withLock {
        // Gate 1: Undeclared permission is strictly blocked before any OS prompt
        if (permission !in meta.permissions) {
            onSecurityWarning(
                "Blocked undeclared permission request '${permission.name}' from plugin '${meta.id}'."
            )
            return@withLock PermissionGrantState.PERMANENTLY_DENIED
        }

        val osPerms = osPermissionsToRequest(permission)
        if (osPerms.isEmpty()) {
            // e.g. POST_NOTIFICATIONS on API 28..32 requires no runtime OS prompt
            updateRecord(meta.id, permission) {
                it.copy(pluginApproved = true, revokedInSettings = false, promptedOnce = true)
            }
            return@withLock PermissionGrantState.GRANTED
        }

        // Check if OS already granted full or partial access
        val preState = evaluateOsGrantState(permission, promptedOnce = false)
        if (preState == PermissionGrantState.GRANTED || preState == PermissionGrantState.PARTIAL) {
            updateRecord(meta.id, permission) {
                it.copy(pluginApproved = true, revokedInSettings = false, promptedOnce = true)
            }
            return@withLock preState
        }

        // Gate 3: Trigger OS runtime permission dialog
        osBridge.launchOsPermissionPrompt(osPerms.toTypedArray())

        val postState = evaluateOsGrantState(permission, promptedOnce = true)
        val approved = postState == PermissionGrantState.GRANTED || postState == PermissionGrantState.PARTIAL
        updateRecord(meta.id, permission) {
            it.copy(
                pluginApproved = approved,
                revokedInSettings = false,
                promptedOnce = true,
            )
        }
        return@withLock postState
    }

    private fun osPermissionsToRequest(permission: Permission): List<String> {
        val sdk = osBridge.sdkInt()
        return when (permission) {
            Permission.POST_NOTIFICATIONS -> {
                if (sdk >= Build.VERSION_CODES.TIRAMISU) {
                    listOf(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    emptyList()
                }
            }
            Permission.READ_MEDIA_IMAGES -> {
                when {
                    sdk >= 34 -> listOf(Manifest.permission.READ_MEDIA_IMAGES, READ_MEDIA_VISUAL_USER_SELECTED)
                    sdk >= Build.VERSION_CODES.TIRAMISU -> listOf(Manifest.permission.READ_MEDIA_IMAGES)
                    else -> listOf(Manifest.permission.READ_EXTERNAL_STORAGE)
                }
            }
            Permission.READ_MEDIA_VIDEO -> {
                when {
                    sdk >= 34 -> listOf(Manifest.permission.READ_MEDIA_VIDEO, READ_MEDIA_VISUAL_USER_SELECTED)
                    sdk >= Build.VERSION_CODES.TIRAMISU -> listOf(Manifest.permission.READ_MEDIA_VIDEO)
                    else -> listOf(Manifest.permission.READ_EXTERNAL_STORAGE)
                }
            }
            else -> listOf(permission.androidPermission)
        }
    }

    private fun evaluateOsGrantState(permission: Permission, promptedOnce: Boolean): PermissionGrantState {
        val sdk = osBridge.sdkInt()
        if (permission == Permission.POST_NOTIFICATIONS && sdk < Build.VERSION_CODES.TIRAMISU) {
            return PermissionGrantState.GRANTED
        }

        val primaryPerm = when (permission) {
            Permission.READ_MEDIA_IMAGES, Permission.READ_MEDIA_VIDEO -> {
                if (sdk >= Build.VERSION_CODES.TIRAMISU) {
                    permission.androidPermission
                } else {
                    Manifest.permission.READ_EXTERNAL_STORAGE
                }
            }
            else -> permission.androidPermission
        }

        if (osBridge.isOsPermissionGranted(primaryPerm)) {
            return PermissionGrantState.GRANTED
        }

        if (sdk >= 34 && (permission == Permission.READ_MEDIA_IMAGES || permission == Permission.READ_MEDIA_VIDEO)) {
            if (osBridge.isOsPermissionGranted(READ_MEDIA_VISUAL_USER_SELECTED)) {
                return PermissionGrantState.PARTIAL
            }
        }

        if (promptedOnce && !osBridge.shouldShowRationale(primaryPerm)) {
            return PermissionGrantState.PERMANENTLY_DENIED
        }
        return PermissionGrantState.DENIED
    }

    private fun updateRecord(
        pluginId: String,
        permission: Permission,
        transform: (PluginPermissionRecord) -> PluginPermissionRecord,
    ) {
        val nextOuter = _ledger.value.toMutableMap()
        val nextInner = (nextOuter[pluginId] ?: emptyMap()).toMutableMap()
        val prev = nextInner[permission.name] ?: PluginPermissionRecord()
        nextInner[permission.name] = transform(prev)
        nextOuter[pluginId] = nextInner
        _ledger.value = nextOuter
        persistLedger(nextOuter)
    }

    private fun loadLedger(): Map<String, Map<String, PluginPermissionRecord>> {
        if (!ledgerFile.isFile) return emptyMap()
        return runCatching {
            val aead = aeadProvider() ?: return emptyMap()
            val plain = aead.decrypt(ledgerFile.readBytes(), LEDGER_AAD)
            json.decodeFromString(
                ledgerSerializer,
                String(plain, StandardCharsets.UTF_8),
            )
        }.getOrDefault(emptyMap())
    }

    private fun persistLedger(state: Map<String, Map<String, PluginPermissionRecord>>) {
        runCatching {
            val aead = aeadProvider() ?: return
            val encoded = json.encodeToString(ledgerSerializer, state).toByteArray(StandardCharsets.UTF_8)
            AtomicFileIo.writeBytesAtomic(ledgerFile, aead.encrypt(encoded, LEDGER_AAD))
        }
    }
}

/**
 * Foreground Activity permission request coordinator wired into `MainActivity`.
 */
class ForegroundPermissionRequestBus {
    private var pendingDeferred: CompletableDeferred<Map<String, Boolean>>? = null
    var launcherInvoker: ((Array<String>) -> Unit)? = null

    suspend fun request(perms: Array<String>): Map<String, Boolean> {
        val invoker = launcherInvoker ?: return perms.associateWith { false }
        val deferred = CompletableDeferred<Map<String, Boolean>>()
        pendingDeferred = deferred
        invoker(perms)
        return deferred.await()
    }

    fun onActivityResult(result: Map<String, Boolean>) {
        pendingDeferred?.complete(result)
        pendingDeferred = null
    }
}
