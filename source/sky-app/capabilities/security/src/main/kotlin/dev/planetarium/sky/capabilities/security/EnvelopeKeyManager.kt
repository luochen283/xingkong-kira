package dev.planetarium.sky.capabilities.security

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import com.google.crypto.tink.Aead
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.StreamingAead
import com.google.crypto.tink.TinkProtoKeysetFormat
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.aead.PredefinedAeadParameters
import com.google.crypto.tink.streamingaead.PredefinedStreamingAeadParameters
import com.google.crypto.tink.streamingaead.StreamingAeadConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.nio.charset.StandardCharsets
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec

enum class MasterKeyBackend(val label: String) {
    STRONGBOX("StrongBox"),
    TEE("TEE"),
    SOFTWARE_FALLBACK("SoftwareKeystore"),
    JVM_TEST("JvmTestKey"),
}

sealed interface KeystoreHealthState {
    data class Healthy(
        val backend: MasterKeyBackend,
    ) : KeystoreHealthState

    /**
     * PLAN.md Section 5.2 — Recovery Mode:
     * Entered when the Keystore master key is missing or fails canary decryption.
     * Strictly preserves ALL existing files/DBs without generating a new key or deleting data.
     */
    data class RecoveryMode(
        val reason: String,
        val isDrillSimulation: Boolean,
        val preservedFileCount: Int,
        val deviceSummary: String,
    ) : KeystoreHealthState
}

interface MasterKeyHandle {
    val backend: MasterKeyBackend
    val aead: Aead
}

/**
 * Per-plugin envelope keys re-encrypted under a password-derived `.mkbak` Backup AEAD
 * for cross-device Cold Backup & Restore (`PLAN.md` Section 6.5).
 */
data class ColdBackupWrappedPluginKeys(
    val pluginId: String,
    val wrappedAeadKeyset: ByteArray?,
    val wrappedStreamKeyset: ByteArray?,
    val wrappedDbPassphrase: ByteArray?,
)

interface MasterKeyProvider {
    fun hasExistingMasterKey(): Boolean
    fun loadExistingMasterKey(): MasterKeyHandle
    fun createNewMasterKey(): MasterKeyHandle
}

/**
 * Android Keystore AES-256-GCM Master Key provider (`PLAN.md` Section 5.2):
 * 1. NEVER sets `setUserAuthenticationRequired(true)` so fingerprint/lockscreen changes never brick data.
 * 2. Attempts `StrongBox` first when supported; cleanly falls back to hardware `TEE` on failure.
 */
class AndroidKeystoreMasterKeyProvider(
    private val appContext: Context,
    private val keyAlias: String = DEFAULT_MASTER_KEY_ALIAS,
) : MasterKeyProvider {

    companion object {
        const val DEFAULT_MASTER_KEY_ALIAS = "sky_master_kek_v1"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val AES_GCM_TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_IV_BYTES = 12
        private const val GCM_TAG_BITS = 128
    }

    override fun hasExistingMasterKey(): Boolean {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        return ks.containsAlias(keyAlias)
    }

    override fun loadExistingMasterKey(): MasterKeyHandle {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val entry = ks.getEntry(keyAlias, null) as? KeyStore.SecretKeyEntry
            ?: throw GeneralSecurityException("Master key alias '$keyAlias' missing from AndroidKeyStore.")
        val secretKey = entry.secretKey
        val backend = detectKeyBackend(secretKey)
        return MasterKeyHandleImpl(backend = backend, aead = KeystoreAesGcmAead(secretKey))
    }

    override fun createNewMasterKey(): MasterKeyHandle {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val hasStrongBoxFeature = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
            appContext.packageManager.hasSystemFeature(PackageManager.FEATURE_STRONGBOX_KEYSTORE)

        if (hasStrongBoxFeature) {
            val strongBoxKey = runCatching {
                generateKey(strongBox = true)
            }.onFailure {
                runCatching { ks.deleteEntry(keyAlias) }
            }.getOrNull()

            if (strongBoxKey != null) {
                return MasterKeyHandleImpl(
                    backend = MasterKeyBackend.STRONGBOX,
                    aead = KeystoreAesGcmAead(strongBoxKey),
                )
            }
        }

        val teeKey = generateKey(strongBox = false)
        val detectedBackend = detectKeyBackend(teeKey)
        return MasterKeyHandleImpl(
            backend = detectedBackend,
            aead = KeystoreAesGcmAead(teeKey),
        )
    }

    private fun generateKey(strongBox: Boolean): SecretKey {
        val keyGenerator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES,
            ANDROID_KEYSTORE,
        )
        val specBuilder = KeyGenParameterSpec.Builder(
            keyAlias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            // PLAN.md 5.2 MANDATORY: NEVER bind to user authentication
            .setUserAuthenticationRequired(false)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && strongBox) {
            specBuilder.setIsStrongBoxBacked(true)
        }

        keyGenerator.init(specBuilder.build())
        return keyGenerator.generateKey()
    }

    private fun detectKeyBackend(secretKey: SecretKey): MasterKeyBackend {
        return runCatching {
            val factory = SecretKeyFactory.getInstance(secretKey.algorithm, ANDROID_KEYSTORE)
            val keyInfo = factory.getKeySpec(secretKey, KeyInfo::class.java) as KeyInfo
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                when (keyInfo.securityLevel) {
                    KeyProperties.SECURITY_LEVEL_STRONGBOX -> MasterKeyBackend.STRONGBOX
                    KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT,
                    KeyProperties.SECURITY_LEVEL_UNKNOWN_SECURE -> MasterKeyBackend.TEE
                    else -> MasterKeyBackend.SOFTWARE_FALLBACK
                }
            } else {
                val insideHw = runCatching {
                    KeyInfo::class.java.getMethod("isInsideSecurityHardware").invoke(keyInfo) as? Boolean
                }.getOrNull() == true
                if (insideHw) MasterKeyBackend.TEE else MasterKeyBackend.SOFTWARE_FALLBACK
            }
        }.getOrDefault(MasterKeyBackend.TEE)
    }

    private data class MasterKeyHandleImpl(
        override val backend: MasterKeyBackend,
        override val aead: Aead,
    ) : MasterKeyHandle

    private class KeystoreAesGcmAead(
        private val secretKey: SecretKey,
    ) : Aead {
        override fun encrypt(plaintext: ByteArray, associatedData: ByteArray?): ByteArray {
            val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, secretKey)
            if (associatedData != null && associatedData.isNotEmpty()) {
                cipher.updateAAD(associatedData)
            }
            val iv = cipher.iv
            if (iv == null || iv.size != GCM_IV_BYTES) {
                throw GeneralSecurityException("Unexpected AndroidKeyStore AES-GCM IV length: ${iv?.size}")
            }
            val ciphertext = cipher.doFinal(plaintext)
            return ByteArray(iv.size + ciphertext.size).also { out ->
                System.arraycopy(iv, 0, out, 0, iv.size)
                System.arraycopy(ciphertext, 0, out, iv.size, ciphertext.size)
            }
        }

        override fun decrypt(ciphertext: ByteArray, associatedData: ByteArray?): ByteArray {
            if (ciphertext.size < GCM_IV_BYTES + (GCM_TAG_BITS / 8)) {
                throw GeneralSecurityException("Ciphertext too short for AES-GCM.")
            }
            val iv = ciphertext.copyOfRange(0, GCM_IV_BYTES)
            val body = ciphertext.copyOfRange(GCM_IV_BYTES, ciphertext.size)
            val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, iv))
            if (associatedData != null && associatedData.isNotEmpty()) {
                cipher.updateAAD(associatedData)
            }
            return cipher.doFinal(body)
        }
    }
}

/**
 * PLAN.md Section 5.2 — Envelope Encryption & Recovery Mode Coordinator.
 *
 * Hierarchy:
 *   Master Key (Android Keystore StrongBox -> TEE fallback)
 *     ├── `security/master_canary.bin` (Boot decryption health probe)
 *     ├── `security/keysets/<pluginId>.aead.enc` (Per-plugin Tink AES-256-GCM keyset for KV & small records)
 *     ├── `security/keysets/<pluginId>.stream.enc` (Per-plugin Tink AES-256-GCM-HKDF-4KB StreamingAead for files/cache)
 *     └── `security/keysets/<pluginId>.dbpass.enc` (Per-plugin 256-bit SQLCipher database passphrase)
 */
class EnvelopeKeyManager(
    private val filesDir: File,
    private val masterKeyProvider: MasterKeyProvider,
    private val deviceSummaryProvider: () -> String = { "Android SDK ${Build.VERSION.SDK_INT}" },
    private val onRecoveryLogged: (String) -> Unit = {},
) {
    companion object {
        private const val CANARY_PLAIN = "SKY_MASTER_CANARY_V1_VERIFIED"
        private val CANARY_AAD = "sky:master:canary:v1".toByteArray(StandardCharsets.UTF_8)
        private val PLUGIN_ID_REGEX = Regex("^[a-z][a-z0-9_]{1,31}$")

        @Volatile
        private var tinkRegistered = false

        private fun ensureTinkRegistered() {
            if (tinkRegistered) return
            synchronized(this) {
                if (!tinkRegistered) {
                    AeadConfig.register()
                    StreamingAeadConfig.register()
                    tinkRegistered = true
                }
            }
        }
    }

    private val securityDir = File(filesDir, "security")
    private val keysetsDir = File(securityDir, "keysets")
    private val canaryFile = File(securityDir, "master_canary.bin")
    private val pluginsRootDir = File(filesDir, "plugins")
    private val secureRandom = SecureRandom()

    @Volatile
    private var masterHandle: MasterKeyHandle? = null

    @Volatile
    private var verifiedOnce: Boolean = false

    private val aeadCache = ConcurrentHashMap<String, Aead>()
    private val streamingAeadCache = ConcurrentHashMap<String, StreamingAead>()
    private val internalAeadCache = ConcurrentHashMap<String, Aead>()

    private val _healthState = MutableStateFlow<KeystoreHealthState>(
        KeystoreHealthState.Healthy(MasterKeyBackend.TEE)
    )
    val healthState: StateFlow<KeystoreHealthState> = _healthState.asStateFlow()

    val isInRecoveryMode: Boolean
        get() = _healthState.value is KeystoreHealthState.RecoveryMode

    val currentBackendLabel: String
        get() = when (val s = _healthState.value) {
            is KeystoreHealthState.Healthy -> s.backend.label
            is KeystoreHealthState.RecoveryMode -> "RECOVERY_LOCKED"
        }

    /**
     * Initializes or verifies the Keystore Master Key against `master_canary.bin`.
     * Fast-path idempotent once verified healthy (`forceRecheck = false`) so cold start performs
     * at most ONE Keystore Binder IPC and ZERO unnecessary recursive directory scans.
     */
    @Synchronized
    fun initializeAndVerify(forceRecheck: Boolean = false): KeystoreHealthState {
        if (!forceRecheck && verifiedOnce && masterHandle != null) {
            val current = _healthState.value
            if (current is KeystoreHealthState.Healthy) {
                return current
            }
        }

        val hasMaster = runCatching { masterKeyProvider.hasExistingMasterKey() }.getOrDefault(false)
        if (!hasMaster) {
            val existingFilesCount = countExistingProtectedFiles()
            val hasPriorData = canaryFile.isFile || existingFilesCount > 0
            if (hasPriorData) {
                return enterRealRecoveryLocked(
                    reason = "检测到本地已有加密数据（$existingFilesCount 个文件），但系统 Keystore 主密钥缺失（常见于部分系统跨大版本升级或硬件密钥重置）。已拒绝生成新密钥并完整保留全部密文数据。",
                    preservedCount = existingFilesCount,
                )
            }
            // Fresh first-time boot: create master key + write atomic canary
            return try {
                val created = masterKeyProvider.createNewMasterKey()
                val canaryCiphertext = created.aead.encrypt(
                    CANARY_PLAIN.toByteArray(StandardCharsets.UTF_8),
                    CANARY_AAD,
                )
                AtomicFileIo.writeBytesAtomic(canaryFile, canaryCiphertext)
                masterHandle = created
                verifiedOnce = true
                val healthy = KeystoreHealthState.Healthy(created.backend)
                _healthState.value = healthy
                healthy
            } catch (t: Throwable) {
                enterRealRecoveryLocked(
                    reason = "首次初始化主密钥失败 (${t.javaClass.simpleName})，已中止数据写入。",
                    preservedCount = countExistingProtectedFiles(),
                )
            }
        }

        // Master key exists in Keystore -> verify canary decryption without walking plugins/ unless needed
        return try {
            val loaded = masterKeyProvider.loadExistingMasterKey()
            if (!canaryFile.isFile) {
                val existingFilesCount = countExistingProtectedFiles()
                if (existingFilesCount > 0) {
                    return enterRealRecoveryLocked(
                        reason = "主密钥校验哨兵文件缺失但检测到 $existingFilesCount 个已加密数据文件，为防止静默损坏进入恢复模式。",
                        preservedCount = existingFilesCount,
                    )
                }
                val canaryCiphertext = loaded.aead.encrypt(
                    CANARY_PLAIN.toByteArray(StandardCharsets.UTF_8),
                    CANARY_AAD,
                )
                AtomicFileIo.writeBytesAtomic(canaryFile, canaryCiphertext)
            } else {
                val decrypted = loaded.aead.decrypt(canaryFile.readBytes(), CANARY_AAD)
                val text = String(decrypted, StandardCharsets.UTF_8)
                if (text != CANARY_PLAIN) {
                    return enterRealRecoveryLocked(
                        reason = "主密钥哨兵解密内容不匹配，进入恢复模式保护现有数据。",
                        preservedCount = countExistingProtectedFiles(),
                    )
                }
            }
            masterHandle = loaded
            verifiedOnce = true
            val healthy = KeystoreHealthState.Healthy(loaded.backend)
            _healthState.value = healthy
            healthy
        } catch (t: Throwable) {
            enterRealRecoveryLocked(
                reason = "Keystore 主密钥解密哨兵失败 (${t.javaClass.simpleName})。未生成新密钥、未删除任何本地文件，请从冷备恢复。",
                preservedCount = countExistingProtectedFiles(),
            )
        }
    }

    /**
     * Non-destructive Recovery Mode drill for real-device verification (`HUAWEI OCE-AN10`).
     * Simulates canary decryption failure in memory WITHOUT modifying `master_canary.bin` or Keystore.
     */
    @Synchronized
    fun triggerNonDestructiveRecoveryDrill() {
        val preserved = countExistingProtectedFiles()
        val summary = deviceSummaryProvider()
        val state = KeystoreHealthState.RecoveryMode(
            reason = "[真机无损演练] 已模拟 Keystore 主密钥解密失败：未触碰真实 Keystore 主密钥，未删除任何本地文件（当前完整保留密文文件 $preserved 个）。",
            isDrillSimulation = true,
            preservedFileCount = preserved,
            deviceSummary = summary,
        )
        _healthState.value = state
        onRecoveryLogged("Entered non-destructive RecoveryMode drill; preservedFiles=$preserved device=$summary")
    }

    @Synchronized
    fun exitNonDestructiveRecoveryDrill(): KeystoreHealthState {
        val current = _healthState.value
        if (current is KeystoreHealthState.RecoveryMode && !current.isDrillSimulation) {
            // Real keystore failure cannot be bypassed without actual restore
            return current
        }
        return initializeAndVerify(forceRecheck = true)
    }

    fun pluginAead(pluginId: String): Aead {
        requireValidPluginId(pluginId)
        ensureTinkRegistered()
        val master = requireHealthyMaster()
        return aeadCache.computeIfAbsent(pluginId) {
            val keysetFile = File(keysetsDir, "$pluginId.aead.enc")
            val aad = "sky:keyset:aead:$pluginId".toByteArray(StandardCharsets.UTF_8)
            val handle = loadOrCreateKeyset(
                file = keysetFile,
                masterAead = master.aead,
                aad = aad,
                generator = { KeysetHandle.generateNew(PredefinedAeadParameters.AES256_GCM) },
            )
            handle.getPrimitive(Aead::class.java)
        }
    }

    fun pluginStreamingAead(pluginId: String): StreamingAead {
        requireValidPluginId(pluginId)
        ensureTinkRegistered()
        val master = requireHealthyMaster()
        return streamingAeadCache.computeIfAbsent(pluginId) {
            val keysetFile = File(keysetsDir, "$pluginId.stream.enc")
            val aad = "sky:keyset:stream:$pluginId".toByteArray(StandardCharsets.UTF_8)
            val handle = loadOrCreateKeyset(
                file = keysetFile,
                masterAead = master.aead,
                aad = aad,
                generator = { KeysetHandle.generateNew(PredefinedStreamingAeadParameters.AES256_GCM_HKDF_4KB) },
            )
            handle.getPrimitive(StreamingAead::class.java)
        }
    }

    /**
     * Returns a defensive copy of the 256-bit SQLCipher passphrase for [pluginId],
     * envelope-encrypted on disk under the Keystore Master Key with plugin-bound AAD.
     */
    @Synchronized
    fun pluginSqlCipherPassphrase(pluginId: String): ByteArray {
        requireValidPluginId(pluginId)
        val master = requireHealthyMaster()
        val passFile = File(keysetsDir, "$pluginId.dbpass.enc")
        val aad = "sky:keyset:sqlcipher:$pluginId".toByteArray(StandardCharsets.UTF_8)
        if (passFile.isFile) {
            return master.aead.decrypt(passFile.readBytes(), aad)
        }
        val rawPass = ByteArray(32).also { secureRandom.nextBytes(it) }
        // Encode as hex ASCII bytes so SQLCipher passphrase handling is unambiguous across platforms
        val hexBytes = rawPass.joinToString("") { "%02x".format(it) }.toByteArray(StandardCharsets.US_ASCII)
        rawPass.fill(0)
        val encrypted = master.aead.encrypt(hexBytes, aad)
        AtomicFileIo.writeBytesAtomic(passFile, encrypted)
        return hexBytes
    }

    fun kernelInternalAead(domain: String): Aead {
        ensureTinkRegistered()
        val master = requireHealthyMaster()
        return internalAeadCache.computeIfAbsent(domain) {
            val keysetFile = File(keysetsDir, "_kernel_${domain}.aead.enc")
            val aad = "sky:kernel:aead:$domain".toByteArray(StandardCharsets.UTF_8)
            val handle = loadOrCreateKeyset(
                file = keysetFile,
                masterAead = master.aead,
                aad = aad,
                generator = { KeysetHandle.generateNew(PredefinedAeadParameters.AES256_GCM) },
            )
            handle.getPrimitive(Aead::class.java)
        }
    }

    fun countExistingProtectedFiles(): Int {
        var count = 0
        if (keysetsDir.isDirectory) {
            count += keysetsDir.walkTopDown().count { it.isFile && !it.name.endsWith(".tmp") }
        }
        if (pluginsRootDir.isDirectory) {
            count += pluginsRootDir.walkTopDown().count { it.isFile && !it.name.endsWith(".tmp") }
        }
        return count
    }

    /**
     * Evicts cached in-memory Tink primitives (called after Hot/Cold Backup restore swaps keyset files).
     */
    @Synchronized
    fun clearKeyCaches() {
        aeadCache.clear()
        streamingAeadCache.clear()
        internalAeadCache.clear()
    }

    /**
     * Lists all plugin IDs that currently have wrapped keysets in `security/keysets/`.
     */
    fun listKeysetPluginIds(): Set<String> {
        if (!keysetsDir.isDirectory) return emptySet()
        val ids = linkedSetOf<String>()
        keysetsDir.listFiles()?.forEach { f ->
            val name = f.name
            if (name.startsWith("_kernel_") || name.endsWith(".tmp")) return@forEach
            val id = name.substringBefore('.')
            if (PLUGIN_ID_REGEX.matches(id)) {
                ids += id
            }
        }
        return ids
    }

    /**
     * Deletes wrapped keysets for a removed/orphan plugin ONLY after explicit user confirmation (`PLAN.md` 6.7).
     */
    @Synchronized
    fun deletePluginKeysets(pluginId: String) {
        requireValidPluginId(pluginId)
        aeadCache.remove(pluginId)
        streamingAeadCache.remove(pluginId)
        listOf(
            File(keysetsDir, "$pluginId.aead.enc"),
            File(keysetsDir, "$pluginId.stream.enc"),
            File(keysetsDir, "$pluginId.dbpass.enc"),
        ).forEach { if (it.exists()) it.delete() }
    }

    /**
     * Exports a plugin's envelope keys re-encrypted under [backupAead] (derived from the user's
     * `.mkbak` password via PBKDF2-HMAC-SHA256) so Cold Backups can be restored across different devices
     * whose hardware Keystore Master Keys differ (`PLAN.md` Section 6.5).
     */
    @Synchronized
    fun exportPluginKeysForColdBackup(
        pluginId: String,
        backupAead: Aead,
    ): ColdBackupWrappedPluginKeys? {
        requireValidPluginId(pluginId)
        ensureTinkRegistered()
        val master = requireHealthyMaster()

        val aeadFile = File(keysetsDir, "$pluginId.aead.enc")
        val streamFile = File(keysetsDir, "$pluginId.stream.enc")
        val passFile = File(keysetsDir, "$pluginId.dbpass.enc")
        if (!aeadFile.isFile && !streamFile.isFile && !passFile.isFile) {
            return null
        }

        val rewrappedAead = if (aeadFile.isFile) {
            val handle = TinkProtoKeysetFormat.parseEncryptedKeyset(
                aeadFile.readBytes(),
                master.aead,
                "sky:keyset:aead:$pluginId".toByteArray(StandardCharsets.UTF_8),
            )
            TinkProtoKeysetFormat.serializeEncryptedKeyset(
                handle,
                backupAead,
                "sky:mkbak:keyset:aead:$pluginId".toByteArray(StandardCharsets.UTF_8),
            )
        } else {
            null
        }

        val rewrappedStream = if (streamFile.isFile) {
            val handle = TinkProtoKeysetFormat.parseEncryptedKeyset(
                streamFile.readBytes(),
                master.aead,
                "sky:keyset:stream:$pluginId".toByteArray(StandardCharsets.UTF_8),
            )
            TinkProtoKeysetFormat.serializeEncryptedKeyset(
                handle,
                backupAead,
                "sky:mkbak:keyset:stream:$pluginId".toByteArray(StandardCharsets.UTF_8),
            )
        } else {
            null
        }

        val rewrappedDbPass = if (passFile.isFile) {
            val plainPass = master.aead.decrypt(
                passFile.readBytes(),
                "sky:keyset:sqlcipher:$pluginId".toByteArray(StandardCharsets.UTF_8),
            )
            try {
                backupAead.encrypt(
                    plainPass,
                    "sky:mkbak:keyset:sqlcipher:$pluginId".toByteArray(StandardCharsets.UTF_8),
                )
            } finally {
                plainPass.fill(0)
            }
        } else {
            null
        }

        return ColdBackupWrappedPluginKeys(
            pluginId = pluginId,
            wrappedAeadKeyset = rewrappedAead,
            wrappedStreamKeyset = rewrappedStream,
            wrappedDbPassphrase = rewrappedDbPass,
        )
    }

    /**
     * Ensures a healthy local Keystore Master Key is ready ONLY during an authenticated `.mkbak`
     * Cold Backup restore (`PLAN.md` 5.2 & 6.5). If the device was in Recovery Mode due to an OS
     * upgrade losing its previous Master Key, this provisions a fresh Master Key AFTER `.mkbak`
     * integrity & password verification have already succeeded (and old files are moved to `pre-restore/`).
     */
    @Synchronized
    fun prepareMasterKeyForVerifiedColdRestore(): MasterKeyHandle {
        val current = _healthState.value
        if (current is KeystoreHealthState.Healthy && masterHandle != null) {
            return masterHandle!!
        }
        if (current is KeystoreHealthState.RecoveryMode && current.isDrillSimulation) {
            exitNonDestructiveRecoveryDrill()
            masterHandle?.let { return it }
        }
        val handle = if (runCatching { masterKeyProvider.hasExistingMasterKey() }.getOrDefault(false)) {
            runCatching { masterKeyProvider.loadExistingMasterKey() }
                .getOrElse { masterKeyProvider.createNewMasterKey() }
        } else {
            masterKeyProvider.createNewMasterKey()
        }
        val canaryCiphertext = handle.aead.encrypt(
            CANARY_PLAIN.toByteArray(StandardCharsets.UTF_8),
            CANARY_AAD,
        )
        AtomicFileIo.writeBytesAtomic(canaryFile, canaryCiphertext)
        masterHandle = handle
        verifiedOnce = true
        clearKeyCaches()
        _healthState.value = KeystoreHealthState.Healthy(handle.backend)
        return handle
    }

    /**
     * Unwraps plugin keys from [backupAead] and re-encrypts them under the destination device's
     * Keystore Master Key into [stagingKeysetsDir] (`restore_staging/keysets/`).
     */
    @Synchronized
    fun importPluginKeysFromColdBackup(
        keys: ColdBackupWrappedPluginKeys,
        backupAead: Aead,
        stagingKeysetsDir: File,
    ) {
        val pluginId = keys.pluginId
        requireValidPluginId(pluginId)
        ensureTinkRegistered()
        val master = prepareMasterKeyForVerifiedColdRestore()
        stagingKeysetsDir.mkdirs()

        keys.wrappedAeadKeyset?.let { wrapped ->
            val handle = TinkProtoKeysetFormat.parseEncryptedKeyset(
                wrapped,
                backupAead,
                "sky:mkbak:keyset:aead:$pluginId".toByteArray(StandardCharsets.UTF_8),
            )
            val rewrapped = TinkProtoKeysetFormat.serializeEncryptedKeyset(
                handle,
                master.aead,
                "sky:keyset:aead:$pluginId".toByteArray(StandardCharsets.UTF_8),
            )
            AtomicFileIo.writeBytesAtomic(File(stagingKeysetsDir, "$pluginId.aead.enc"), rewrapped)
        }

        keys.wrappedStreamKeyset?.let { wrapped ->
            val handle = TinkProtoKeysetFormat.parseEncryptedKeyset(
                wrapped,
                backupAead,
                "sky:mkbak:keyset:stream:$pluginId".toByteArray(StandardCharsets.UTF_8),
            )
            val rewrapped = TinkProtoKeysetFormat.serializeEncryptedKeyset(
                handle,
                master.aead,
                "sky:keyset:stream:$pluginId".toByteArray(StandardCharsets.UTF_8),
            )
            AtomicFileIo.writeBytesAtomic(File(stagingKeysetsDir, "$pluginId.stream.enc"), rewrapped)
        }

        keys.wrappedDbPassphrase?.let { wrapped ->
            val plainPass = backupAead.decrypt(
                wrapped,
                "sky:mkbak:keyset:sqlcipher:$pluginId".toByteArray(StandardCharsets.UTF_8),
            )
            try {
                val rewrapped = master.aead.encrypt(
                    plainPass,
                    "sky:keyset:sqlcipher:$pluginId".toByteArray(StandardCharsets.UTF_8),
                )
                AtomicFileIo.writeBytesAtomic(File(stagingKeysetsDir, "$pluginId.dbpass.enc"), rewrapped)
            } finally {
                plainPass.fill(0)
            }
        }
    }

    private fun requireHealthyMaster(): MasterKeyHandle {
        val current = _healthState.value
        if (current is KeystoreHealthState.RecoveryMode) {
            throw IllegalStateException("Keystore is in Recovery Mode: ${current.reason}")
        }
        return masterHandle ?: throw IllegalStateException("EnvelopeKeyManager has not been initialized.")
    }

    private fun requireValidPluginId(pluginId: String) {
        require(PLUGIN_ID_REGEX.matches(pluginId)) {
            "Invalid pluginId '$pluginId' for envelope key derivation."
        }
    }

    @Synchronized
    private fun loadOrCreateKeyset(
        file: File,
        masterAead: Aead,
        aad: ByteArray,
        generator: () -> KeysetHandle,
    ): KeysetHandle {
        if (file.isFile) {
            return TinkProtoKeysetFormat.parseEncryptedKeyset(file.readBytes(), masterAead, aad)
        }
        val created = generator()
        val serialized = TinkProtoKeysetFormat.serializeEncryptedKeyset(created, masterAead, aad)
        AtomicFileIo.writeBytesAtomic(file, serialized)
        return created
    }

    private fun enterRealRecoveryLocked(reason: String, preservedCount: Int): KeystoreHealthState.RecoveryMode {
        masterHandle = null
        verifiedOnce = false
        aeadCache.clear()
        streamingAeadCache.clear()
        internalAeadCache.clear()
        val summary = deviceSummaryProvider()
        val recovery = KeystoreHealthState.RecoveryMode(
            reason = reason,
            isDrillSimulation = false,
            preservedFileCount = preservedCount,
            deviceSummary = summary,
        )
        _healthState.value = recovery
        onRecoveryLogged("CRITICAL RecoveryMode entered: $reason | preserved=$preservedCount | device=$summary")
        return recovery
    }
}
