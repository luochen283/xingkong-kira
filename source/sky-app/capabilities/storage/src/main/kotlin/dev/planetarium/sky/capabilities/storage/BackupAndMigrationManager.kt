package dev.planetarium.sky.capabilities.storage

import com.google.crypto.tink.Aead
import dev.planetarium.sky.capabilities.security.AtomicFileIo
import dev.planetarium.sky.capabilities.security.BoundedIo
import dev.planetarium.sky.capabilities.security.ColdBackupWrappedPluginKeys
import dev.planetarium.sky.capabilities.security.EnvelopeKeyManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

@Serializable
enum class HotSnapshotKind {
    AUTO,
    PRE_MIGRATION,
    MANUAL,
}

@Serializable
data class HotSnapshotManifest(
    val snapshotId: String,
    val kind: HotSnapshotKind,
    val createdAtEpochMs: Long,
    val targetPluginId: String = "",
    val pluginDataVersions: Map<String, Int> = emptyMap(),
    val totalBytes: Long = 0L,
)

@Serializable
data class MkbakEntryMeta(
    val logicalPath: String,
    val sizeBytes: Long,
    val sha256Hex: String,
)

@Serializable
data class MkbakHeader(
    val formatVersion: Int = 1,
    val appVersionName: String,
    val appVersionCode: Int,
    val createdAtEpochMs: Long,
    val kdfAlgorithm: String = "PBKDF2WithHmacSHA256",
    val kdfIterations: Int = DEFAULT_PBKDF2_ITERATIONS,
    val kdfSaltBase64: String,
    val pluginDataVersions: Map<String, Int>,
    val entries: List<MkbakEntryMeta>,
) {
    companion object {
        const val CURRENT_FORMAT_VERSION = 1
        const val DEFAULT_PBKDF2_ITERATIONS = 600_000
    }
}

@Serializable
internal data class CachedColdBackupSecretDto(
    val kdfIterations: Int,
    val saltBase64: String,
    val derivedKeyBase64: String,
    val persistedSafDirUri: String = "",
)

data class OrphanPluginDataEntry(
    val pluginId: String,
    val fileCount: Int,
    val totalBytes: Long,
    val recordedDataVersion: Int?,
)

data class ColdRestoreSummary(
    val restoredPluginIds: Set<String>,
    val restoredEntryCount: Int,
    val dataLockedPluginIds: Set<String>,
    val preRestorePath: String,
)

/**
 * PLAN.md Sections 6.2, 6.4, 6.5, & 6.7 — Unified Hot Snapshot, Cross-Device Cold Backup (`.mkbak`),
 * Pre-Restore Atomic Staging, Idle Orphan File Janitor, and Removed-Plugin Orphan Data Manager.
 */
class BackupAndMigrationManager(
    private val filesDir: File,
    private val cacheDir: File,
    private val envelopeKeyManager: EnvelopeKeyManager,
    private val dataVersionStore: PluginDataVersionStore,
    private val openDatabaseProvider: (String) -> OnlineBackupCapableDatabase?,
    private val maxAutoSnapshots: Int = 3,
    private val maxTotalHotBackupBytes: Long = 64L * 1024L * 1024L,
    private val defaultKdfIterations: Int = MkbakHeader.DEFAULT_PBKDF2_ITERATIONS,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val quiesceRegistry: SnapshotQuiesceRegistry? = null,
) {
    companion object {
        private val MKBAK_MAGIC = "MKBAK01\n".toByteArray(StandardCharsets.US_ASCII)
        private const val MAX_HEADER_BYTES = 4 * 1024 * 1024
        private const val MAX_COLD_ARCHIVE_BYTES = 256L * 1024L * 1024L
        private const val GCM_IV_BYTES = 12
        private const val GCM_TAG_BITS = 128
        private const val AUTO_HOT_BACKUP_INTERVAL_MS = 24L * 60L * 60L * 1000L
        private val INTERNAL_PROBE_IDS = setOf("isolation_probe")
        private val PLUGIN_ID_REGEX = Regex("^[a-z][a-z0-9_]{1,31}$")
    }

    private suspend fun <T> withQuiescedPlugins(pluginIds: Collection<String>, block: suspend () -> T): T {
        val registry = quiesceRegistry ?: return block()
        return registry.withExclusiveQuiesce(pluginIds, block)
    }

    private val json = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
    }
    private val secureRandom = SecureRandom()
    private val backupMutex = Mutex()
    private val activeBackupOps = AtomicInteger(0)

    private val hotBackupsRoot = File(filesDir, "backups/hot")
    private val cachedColdKeyFile = File(filesDir, "security/cold_backup_cached.enc")
    private val preRestoreDir = File(filesDir, "pre-restore")
    private val restoreStagingDir = File(filesDir, "restore_staging")

    val isBackupInProgress: Boolean
        get() = activeBackupOps.get() > 0

    // =========================================================================
    // 1. Hot Snapshot Backup & Restore (`filesDir/backups/hot/`, PLAN.md 6.5)
    // =========================================================================

    suspend fun maybeCreateAutoHotBackupOnBackground(
        minIntervalMs: Long = AUTO_HOT_BACKUP_INTERVAL_MS,
    ): HotSnapshotManifest? = withContext(Dispatchers.IO) {
        if (envelopeKeyManager.isInRecoveryMode) return@withContext null
        val existingAuto = listHotSnapshots().filter { it.kind == HotSnapshotKind.AUTO }
        val latestTs = existingAuto.maxOfOrNull { it.createdAtEpochMs } ?: 0L
        if (latestTs > 0L && (clock() - latestTs) < minIntervalMs) {
            return@withContext null
        }
        createHotSnapshot(kind = HotSnapshotKind.AUTO)
    }

    suspend fun createHotSnapshot(
        kind: HotSnapshotKind,
        targetPluginId: String? = null,
    ): HotSnapshotManifest = withBackupGuard {
        hotBackupsRoot.mkdirs()
        // Clean any interrupted `.tmp` staging directories first
        hotBackupsRoot.listFiles()?.filter { it.name.endsWith(".tmp") }?.forEach { it.deleteRecursively() }

        val now = clock()
        val suffix = targetPluginId?.let { "_$it" }.orEmpty()
        val snapshotId = "${kind.name.lowercase()}_${now}_${(System.nanoTime() and 0xFFFF)}$suffix"
        val stagingDir = File(hotBackupsRoot, "$snapshotId.tmp")
        val finalDir = File(hotBackupsRoot, snapshotId)
        if (stagingDir.exists()) stagingDir.deleteRecursively()
        stagingDir.mkdirs()

        val pluginsRoot = File(filesDir, "plugins")
        val pluginDirs = if (targetPluginId != null) {
            listOf(File(pluginsRoot, targetPluginId)).filter { it.isDirectory }
        } else {
            pluginsRoot.listFiles()
                ?.filter {
                    it.isDirectory &&
                        it.name !in INTERNAL_PROBE_IDS &&
                        !AtomicFileIo.isTransientStagingFile(it.name)
                }
                .orEmpty()
        }

        val recordedVersions = dataVersionStore.readVersionMap()
        val capturedVersions = linkedMapOf<String, Int>()
        var totalCopiedBytes = 0L

        try {
            val validDirs = pluginDirs.filter { PLUGIN_ID_REGEX.matches(it.name) }
            withQuiescedPlugins(validDirs.map { it.name }) {
                for (pluginDir in validDirs) {
                    val pid = pluginDir.name
                    capturedVersions[pid] = recordedVersions[pid] ?: 1

                    val dstPluginDir = File(stagingDir, "plugins/$pid")

                    // PLAN.md 6.5 RULE: Copy databases FIRST via online consistent snapshot, THEN files!
                    val srcDbFile = File(pluginDir, "db/$pid.db")
                    if (srcDbFile.isFile) {
                        val dstDbFile = File(dstPluginDir, "db/$pid.db")
                        dstDbFile.parentFile?.mkdirs()
                        val openDb = openDatabaseProvider(pid)
                        if (openDb != null) {
                            openDb.exportConsistentEncryptedSnapshot(dstDbFile)
                        } else {
                            AtomicFileIo.copyFileAtomic(srcDbFile, dstDbFile)
                        }
                        totalCopiedBytes += dstDbFile.length()
                    }

                    // Copy encrypted DataStore KV via streaming copy
                    val srcKv = File(pluginDir, "datastore/kv.pb.enc")
                    if (srcKv.isFile) {
                        val dstKv = File(dstPluginDir, "datastore/kv.pb.enc")
                        AtomicFileIo.copyFileAtomic(srcKv, dstKv)
                        totalCopiedBytes += dstKv.length()
                    }

                    // Copy immutable / atomic encrypted plugin files (skipping any `.tmp` / `.rollback`)
                    val srcFilesDir = File(pluginDir, "files")
                    if (srcFilesDir.isDirectory) {
                        srcFilesDir.walkTopDown()
                            .filter { it.isFile && !AtomicFileIo.isTransientStagingFile(it.name) }
                            .sortedBy { it.relativeTo(srcFilesDir).invariantSeparatorsPath }
                            .forEach { srcFile ->
                                val rel = srcFile.relativeTo(srcFilesDir).invariantSeparatorsPath
                                val dstFile = File(dstPluginDir, "files/$rel")
                                AtomicFileIo.copyFileAtomic(srcFile, dstFile)
                                totalCopiedBytes += dstFile.length()
                            }
                    }
                }
            }

            val manifest = HotSnapshotManifest(
                snapshotId = snapshotId,
                kind = kind,
                createdAtEpochMs = now,
                targetPluginId = targetPluginId.orEmpty(),
                pluginDataVersions = capturedVersions,
                totalBytes = totalCopiedBytes,
            )
            val manifestJson = json.encodeToString(HotSnapshotManifest.serializer(), manifest)
            AtomicFileIo.writeBytesAtomic(
                File(stagingDir, "manifest.json"),
                manifestJson.toByteArray(StandardCharsets.UTF_8),
            )

            if (!stagingDir.renameTo(finalDir)) {
                throw IOException("Failed to commit hot snapshot directory: ${finalDir.absolutePath}")
            }

            enforceHotSnapshotRetentionLocked()
            manifest
        } catch (t: Throwable) {
            stagingDir.deleteRecursively()
            throw t
        }
    }

    fun listHotSnapshots(): List<HotSnapshotManifest> {
        if (!hotBackupsRoot.isDirectory) return emptyList()
        return hotBackupsRoot.listFiles()
            ?.filter { it.isDirectory && !AtomicFileIo.isTransientStagingFile(it.name) }
            ?.mapNotNull { dir ->
                val mf = File(dir, "manifest.json")
                if (!mf.isFile) return@mapNotNull null
                runCatching {
                    json.decodeFromString(HotSnapshotManifest.serializer(), mf.readText(Charsets.UTF_8))
                }.getOrNull()
            }
            ?.sortedByDescending { it.createdAtEpochMs }
            .orEmpty()
    }

    /**
     * Restores a single plugin's data (`db/`, `datastore/`, `files/`) from a Hot Snapshot (`PLAN.md` 6.4 & 6.5).
     * Used both for automatic rollback after a failed `dataVersion` migration and manual per-plugin recovery.
     */
    suspend fun restorePluginFromHotSnapshot(
        snapshotId: String,
        pluginId: String,
        closePluginHandles: suspend (String) -> Unit,
    ): Boolean = withBackupGuard {
        require(PLUGIN_ID_REGEX.matches(pluginId)) { "Invalid pluginId '$pluginId'" }
        val snapDir = File(hotBackupsRoot, snapshotId)
        val manifestFile = File(snapDir, "manifest.json")
        if (!manifestFile.isFile) return@withBackupGuard false
        val manifest = json.decodeFromString(
            HotSnapshotManifest.serializer(),
            manifestFile.readText(Charsets.UTF_8),
        )
        val snapPluginDir = File(snapDir, "plugins/$pluginId")

        withQuiescedPlugins(listOf(pluginId)) {
            closePluginHandles(pluginId)

            val livePluginDir = File(filesDir, "plugins/$pluginId")
            val rollbackBackupDir = File(filesDir, "plugins/${pluginId}.rollback.tmp")
            if (rollbackBackupDir.exists()) rollbackBackupDir.deleteRecursively()

            if (!snapPluginDir.isDirectory) {
                // Snapshot captured an empty prior state for this plugin
                if (livePluginDir.exists()) livePluginDir.deleteRecursively()
            } else {
                val stagePluginDir = File(filesDir, "plugins/${pluginId}.stage.tmp")
                if (stagePluginDir.exists()) stagePluginDir.deleteRecursively()
                copyDirectoryTreeAtomic(snapPluginDir, stagePluginDir)

                if (livePluginDir.exists() && !livePluginDir.renameTo(rollbackBackupDir)) {
                    livePluginDir.deleteRecursively()
                }
                if (!stagePluginDir.renameTo(livePluginDir)) {
                    if (rollbackBackupDir.exists()) rollbackBackupDir.renameTo(livePluginDir)
                    throw IOException("Failed to swap restored plugin directory for '$pluginId'")
                }
                if (rollbackBackupDir.exists()) rollbackBackupDir.deleteRecursively()
            }
        }

        manifest.pluginDataVersions[pluginId]?.let { prevVer ->
            dataVersionStore.recordVersion(
                pluginId = pluginId,
                newVersion = prevVer,
                snapshotId = snapshotId,
            )
        }
        true
    }

    private fun enforceHotSnapshotRetentionLocked() {
        val all = listHotSnapshots()

        // 1. Keep at most 1 PRE_MIGRATION snapshot per targetPluginId
        all.filter { it.kind == HotSnapshotKind.PRE_MIGRATION }
            .groupBy { it.targetPluginId }
            .values
            .forEach { group ->
                group.sortedByDescending { it.createdAtEpochMs }
                    .drop(1)
                    .forEach { old -> File(hotBackupsRoot, old.snapshotId).deleteRecursively() }
            }

        // 2. Keep at most `maxAutoSnapshots` (default 3) AUTO snapshots
        all.filter { it.kind == HotSnapshotKind.AUTO }
            .sortedByDescending { it.createdAtEpochMs }
            .drop(maxAutoSnapshots)
            .forEach { old -> File(hotBackupsRoot, old.snapshotId).deleteRecursively() }

        // 3. Enforce total size cap across remaining snapshots (evict oldest AUTO/MANUAL first, preserving latest PRE_MIGRATION)
        val remaining = listHotSnapshots().sortedBy { it.createdAtEpochMs }.toMutableList()
        var sumBytes = remaining.sumOf { it.totalBytes }
        val iter = remaining.iterator()
        while (sumBytes > maxTotalHotBackupBytes && iter.hasNext() && remaining.size > 1) {
            val candidate = iter.next()
            if (candidate.kind != HotSnapshotKind.PRE_MIGRATION) {
                File(hotBackupsRoot, candidate.snapshotId).deleteRecursively()
                sumBytes -= candidate.totalBytes
                iter.remove()
            }
        }
    }

    // =========================================================================
    // 2. Cold Backup (`.mkbak`) Export & 6-Step Atomic Restore (PLAN.md 6.5)
    // =========================================================================

    fun hasCachedColdBackupKey(): Boolean = cachedColdKeyFile.isFile

    fun getPersistedSafDirectoryUri(): String? {
        if (!cachedColdKeyFile.isFile || envelopeKeyManager.isInRecoveryMode) return null
        return runCatching {
            val aead = envelopeKeyManager.kernelInternalAead("cold_backup_cached_secret")
            val plain = aead.decrypt(
                cachedColdKeyFile.readBytes(),
                "sky:cold_backup:cached:v1".toByteArray(StandardCharsets.UTF_8),
            )
            val dto = json.decodeFromString(
                CachedColdBackupSecretDto.serializer(),
                String(plain, StandardCharsets.UTF_8),
            )
            dto.persistedSafDirUri.takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    /**
     * Derives the PBKDF2-HMAC-SHA256 backup key from [passwordChars] once and caches ONLY the
     * Keystore-encrypted `(salt, derivedKey)` on this device so periodic SAF directory exports
     * do not re-prompt for the password (`PLAN.md` 6.5). Never stores plaintext passwords!
     */
    fun cacheColdBackupKeyOnDevice(
        passwordChars: CharArray,
        safDirectoryUri: String = "",
        kdfIterations: Int = defaultKdfIterations,
    ) {
        require(passwordChars.size >= 6) { "冷备口令长度至少需 6 位字符" }
        val salt = ByteArray(32).also { secureRandom.nextBytes(it) }
        val derivedKey = derivePbkdf2Key(passwordChars, salt, kdfIterations)
        try {
            val dto = CachedColdBackupSecretDto(
                kdfIterations = kdfIterations,
                saltBase64 = Base64.getEncoder().encodeToString(salt),
                derivedKeyBase64 = Base64.getEncoder().encodeToString(derivedKey),
                persistedSafDirUri = safDirectoryUri,
            )
            val aead = envelopeKeyManager.kernelInternalAead("cold_backup_cached_secret")
            val encrypted = aead.encrypt(
                json.encodeToString(CachedColdBackupSecretDto.serializer(), dto).toByteArray(StandardCharsets.UTF_8),
                "sky:cold_backup:cached:v1".toByteArray(StandardCharsets.UTF_8),
            )
            AtomicFileIo.writeBytesAtomic(cachedColdKeyFile, encrypted)
        } finally {
            derivedKey.fill(0)
        }
    }

    fun updatePersistedSafDirectoryUri(safDirectoryUri: String) {
        if (!cachedColdKeyFile.isFile) return
        val aead = envelopeKeyManager.kernelInternalAead("cold_backup_cached_secret")
        val plain = aead.decrypt(
            cachedColdKeyFile.readBytes(),
            "sky:cold_backup:cached:v1".toByteArray(StandardCharsets.UTF_8),
        )
        val existing = json.decodeFromString(
            CachedColdBackupSecretDto.serializer(),
            String(plain, StandardCharsets.UTF_8),
        )
        val updated = existing.copy(persistedSafDirUri = safDirectoryUri)
        val reEncrypted = aead.encrypt(
            json.encodeToString(CachedColdBackupSecretDto.serializer(), updated).toByteArray(StandardCharsets.UTF_8),
            "sky:cold_backup:cached:v1".toByteArray(StandardCharsets.UTF_8),
        )
        AtomicFileIo.writeBytesAtomic(cachedColdKeyFile, reEncrypted)
    }

    suspend fun exportColdBackupUsingCachedKey(
        output: OutputStream,
        appVersionName: String,
        appVersionCode: Int,
        targetPluginIds: Set<String>? = null,
    ): MkbakHeader = withContext(Dispatchers.IO) {
        check(cachedColdKeyFile.isFile) { "尚未配置设备端缓存冷备密钥，请先设置冷备口令" }
        val aead = envelopeKeyManager.kernelInternalAead("cold_backup_cached_secret")
        val plain = aead.decrypt(
            cachedColdKeyFile.readBytes(),
            "sky:cold_backup:cached:v1".toByteArray(StandardCharsets.UTF_8),
        )
        val dto = json.decodeFromString(
            CachedColdBackupSecretDto.serializer(),
            String(plain, StandardCharsets.UTF_8),
        )
        val salt = Base64.getDecoder().decode(dto.saltBase64)
        val derivedKey = Base64.getDecoder().decode(dto.derivedKeyBase64)
        try {
            exportColdBackupInternal(
                output = output,
                salt = salt,
                derivedKey = derivedKey,
                kdfIterations = dto.kdfIterations,
                appVersionName = appVersionName,
                appVersionCode = appVersionCode,
                targetPluginIds = targetPluginIds,
            )
        } finally {
            derivedKey.fill(0)
        }
    }

    suspend fun exportColdBackupToStream(
        output: OutputStream,
        passwordChars: CharArray,
        appVersionName: String,
        appVersionCode: Int,
        targetPluginIds: Set<String>? = null,
        kdfIterations: Int = defaultKdfIterations,
    ): MkbakHeader = withContext(Dispatchers.IO) {
        require(passwordChars.size >= 6) { "冷备口令长度至少需 6 位字符" }
        val salt = ByteArray(32).also { secureRandom.nextBytes(it) }
        val derivedKey = derivePbkdf2Key(passwordChars, salt, kdfIterations)
        try {
            exportColdBackupInternal(
                output = output,
                salt = salt,
                derivedKey = derivedKey,
                kdfIterations = kdfIterations,
                appVersionName = appVersionName,
                appVersionCode = appVersionCode,
                targetPluginIds = targetPluginIds,
            )
        } finally {
            derivedKey.fill(0)
        }
    }

    private suspend fun exportColdBackupInternal(
        output: OutputStream,
        salt: ByteArray,
        derivedKey: ByteArray,
        kdfIterations: Int,
        appVersionName: String,
        appVersionCode: Int,
        targetPluginIds: Set<String>?,
    ): MkbakHeader = withBackupGuard {
        val backupKeyAead = RawAes256GcmAead(derivedKey, secureRandom)
        val rawEntries = LinkedHashMap<String, ByteArray>()

        val pluginsRoot = File(filesDir, "plugins")
        val candidateIds = linkedSetOf<String>().apply {
            pluginsRoot.listFiles()
                ?.filter {
                    it.isDirectory &&
                        !AtomicFileIo.isTransientStagingFile(it.name) &&
                        it.name !in INTERNAL_PROBE_IDS
                }
                ?.forEach { add(it.name) }
            addAll(envelopeKeyManager.listKeysetPluginIds().filter { it !in INTERNAL_PROBE_IDS })
        }.filter { id ->
            PLUGIN_ID_REGEX.matches(id) && (targetPluginIds == null || id in targetPluginIds)
        }

        val recordedVersions = dataVersionStore.readVersionMap()
        val headerPluginVersions = linkedMapOf<String, Int>()
        val tempDbScratchDir = File(cacheDir, "mkbak_db_scratch_${System.nanoTime()}").apply { mkdirs() }

        try {
            withQuiescedPlugins(candidateIds) {
                for (pid in candidateIds) {
                    headerPluginVersions[pid] = recordedVersions[pid] ?: 1

                    // 1. Re-wrap plugin DEKs (`aead`, `stream`, `dbpass`) under password-derived `backupKeyAead`
                    val wrappedKeys = envelopeKeyManager.exportPluginKeysForColdBackup(pid, backupKeyAead)
                    if (wrappedKeys != null) {
                        wrappedKeys.wrappedAeadKeyset?.let { rawEntries["keysets/$pid.aead.wrap"] = it }
                        wrappedKeys.wrappedStreamKeyset?.let { rawEntries["keysets/$pid.stream.wrap"] = it }
                        wrappedKeys.wrappedDbPassphrase?.let { rawEntries["keysets/$pid.dbpass.wrap"] = it }
                    }

                    val pDir = File(pluginsRoot, pid)
                    if (!pDir.isDirectory) continue

                    // 2. Online consistent SQLCipher database snapshot FIRST
                    val srcDb = File(pDir, "db/$pid.db")
                    if (srcDb.isFile) {
                        val scratchDb = File(tempDbScratchDir, "$pid.db")
                        val openDb = openDatabaseProvider(pid)
                        if (openDb != null) {
                            openDb.exportConsistentEncryptedSnapshot(scratchDb)
                            rawEntries["plugins/$pid/db/$pid.db"] = scratchDb.readBytes()
                            scratchDb.delete()
                        } else {
                            rawEntries["plugins/$pid/db/$pid.db"] = srcDb.readBytes()
                        }
                    }

                    // 3. Encrypted DataStore KV
                    val srcKv = File(pDir, "datastore/kv.pb.enc")
                    if (srcKv.isFile) {
                        rawEntries["plugins/$pid/datastore/kv.pb.enc"] = srcKv.readBytes()
                    }

                    // 4. Encrypted plugin files (skipping `.tmp` / `.rollback`)
                    val srcFiles = File(pDir, "files")
                    if (srcFiles.isDirectory) {
                        srcFiles.walkTopDown()
                            .filter { it.isFile && !AtomicFileIo.isTransientStagingFile(it.name) }
                            .sortedBy { it.relativeTo(srcFiles).invariantSeparatorsPath }
                            .forEach { f ->
                                val rel = f.relativeTo(srcFiles).invariantSeparatorsPath
                                rawEntries["plugins/$pid/files/$rel"] = f.readBytes()
                            }
                    }
                }
            }

            if (targetPluginIds == null) {
                val verFile = File(filesDir, "kernel/plugin_data_versions.json")
                if (verFile.isFile) {
                    rawEntries["kernel/plugin_data_versions.json"] = verFile.readBytes()
                }
                val ctrlFile = File(filesDir, "kernel/plugin_control_state.json")
                if (ctrlFile.isFile) {
                    rawEntries["kernel/plugin_control_state.json"] = ctrlFile.readBytes()
                }
            }
        } finally {
            tempDbScratchDir.deleteRecursively()
        }

        val entryMetas = rawEntries.map { (path, bytes) ->
            MkbakEntryMeta(
                logicalPath = path,
                sizeBytes = bytes.size.toLong(),
                sha256Hex = sha256Hex(bytes),
            )
        }

        val header = MkbakHeader(
            formatVersion = MkbakHeader.CURRENT_FORMAT_VERSION,
            appVersionName = appVersionName,
            appVersionCode = appVersionCode,
            createdAtEpochMs = clock(),
            kdfAlgorithm = "PBKDF2WithHmacSHA256",
            kdfIterations = kdfIterations,
            kdfSaltBase64 = Base64.getEncoder().encodeToString(salt),
            pluginDataVersions = headerPluginVersions,
            entries = entryMetas,
        )
        val headerBytes = json.encodeToString(MkbakHeader.serializer(), header)
            .toByteArray(StandardCharsets.UTF_8)

        val framedPayload = packFramedEntries(rawEntries)
        val encryptedPayload = backupKeyAead.encrypt(framedPayload, headerBytes)

        output.write(MKBAK_MAGIC)
        output.write(ByteBuffer.allocate(4).putInt(headerBytes.size).array())
        output.write(headerBytes)
        output.write(encryptedPayload)
        output.flush()

        header
    }

    /**
     * PLAN.md Section 6.5 — 6-Step Atomic Staged Restore from `.mkbak`:
     * 1. Verify header formatVersion + AES-256-GCM tag (header AAD) + per-entry SHA-256 hashes.
     * 2. Unpack & re-wrap plugin keysets under destination device Keystore Master Key into `restore_staging/`.
     * 3. Invoke [closeAllActiveHandles] to close all active plugin DB/KV handles.
     * 4. Atomically move existing `plugins/` & plugin keysets into `pre-restore/`, then swap `restore_staging/` live.
     * 5. Return [ColdRestoreSummary] so caller immediately restarts process (or re-bootstraps in tests).
     * 6. [cleanupPreRestoreAfterHealthyBoot] removes `pre-restore/` once the next boot survives 10 seconds!
     */
    suspend fun restoreColdBackupFromStream(
        input: InputStream,
        passwordChars: CharArray,
        appPluginCodeVersions: Map<String, Int>,
        closeAllActiveHandles: suspend () -> Unit,
    ): ColdRestoreSummary = withBackupGuard {
        require(passwordChars.isNotEmpty()) { "请输入冷备解密口令" }

        // Step 1: Parse & authenticate `.mkbak` header + payload + SHA-256 hashes BEFORE touching local state
        val allBytes = ByteArrayOutputStream().use { bos ->
            BoundedIo.copyBounded(input, bos, maxBytes = MAX_COLD_ARCHIVE_BYTES)
            bos.toByteArray()
        }
        if (allBytes.size < MKBAK_MAGIC.size + 4 + GCM_IV_BYTES + 16) {
            throw IOException("无效或截断的 .mkbak 冷备文件")
        }
        val magicSlice = allBytes.copyOfRange(0, MKBAK_MAGIC.size)
        if (!magicSlice.contentEquals(MKBAK_MAGIC)) {
            throw IOException("冷备文件头魔数不匹配（非有效 .mkbak 归档）")
        }

        val headerLen = ByteBuffer.wrap(allBytes, MKBAK_MAGIC.size, 4).int
        if (headerLen <= 0 || headerLen > MAX_HEADER_BYTES || MKBAK_MAGIC.size + 4 + headerLen >= allBytes.size) {
            throw IOException("冷备文件头部长度损坏 ($headerLen)")
        }

        val headerStart = MKBAK_MAGIC.size + 4
        val headerBytes = allBytes.copyOfRange(headerStart, headerStart + headerLen)
        val ciphertextBytes = allBytes.copyOfRange(headerStart + headerLen, allBytes.size)

        val header = runCatching {
            json.decodeFromString(MkbakHeader.serializer(), String(headerBytes, StandardCharsets.UTF_8))
        }.getOrElse { err ->
            throw IOException("冷备头部元数据解析失败: ${err.message}", err)
        }

        if (header.formatVersion != MkbakHeader.CURRENT_FORMAT_VERSION) {
            throw IOException("冷备归档版本不兼容 (formatVersion=${header.formatVersion})")
        }
        if (header.kdfIterations < 1_000 || header.kdfIterations > 5_000_000) {
            throw IOException("冷备 KDF 参数越界 (${header.kdfIterations})")
        }

        val salt = Base64.getDecoder().decode(header.kdfSaltBase64)
        val derivedKey = derivePbkdf2Key(passwordChars, salt, header.kdfIterations)
        val unpackedEntries: Map<String, ByteArray>
        val backupKeyAead = RawAes256GcmAead(derivedKey, secureRandom)

        try {
            val decryptedFrame = try {
                backupKeyAead.decrypt(ciphertextBytes, headerBytes)
            } catch (secErr: GeneralSecurityException) {
                throw GeneralSecurityException("冷备口令错误或备份包已被篡改（AES-GCM 认证未通过）", secErr)
            }
            unpackedEntries = unpackFramedEntries(decryptedFrame)

            // Verify 1-to-1 SHA-256 integrity of every declared entry
            if (unpackedEntries.size != header.entries.size) {
                throw IOException("冷备条目数量不匹配 (期望 ${header.entries.size}, 实际 ${unpackedEntries.size})")
            }
            for (meta in header.entries) {
                validateArchiveLogicalPath(meta.logicalPath)
                val data = unpackedEntries[meta.logicalPath]
                    ?: throw IOException("冷备缺少条目: ${meta.logicalPath}")
                if (data.size.toLong() != meta.sizeBytes) {
                    throw IOException("冷备条目大小校验失败: ${meta.logicalPath}")
                }
                val actualSha = sha256Hex(data)
                if (!actualSha.equals(meta.sha256Hex, ignoreCase = true)) {
                    throw IOException("冷备条目 SHA-256 哈希校验失败: ${meta.logicalPath}")
                }
            }

            // Step 2: Unpack into `restore_staging/` & re-wrap plugin DEKs under destination Keystore Master Key
            if (restoreStagingDir.exists()) restoreStagingDir.deleteRecursively()
            val stagePluginsDir = File(restoreStagingDir, "plugins").apply { mkdirs() }
            val stageKeysetsDir = File(restoreStagingDir, "keysets").apply { mkdirs() }
            val stageKernelDir = File(restoreStagingDir, "kernel").apply { mkdirs() }

            val keyPluginIds = header.pluginDataVersions.keys +
                unpackedEntries.keys.filter { it.startsWith("keysets/") }
                    .map { it.removePrefix("keysets/").substringBefore('.') }

            for (pid in keyPluginIds.distinct()) {
                if (!PLUGIN_ID_REGEX.matches(pid)) continue
                val aeadWrap = unpackedEntries["keysets/$pid.aead.wrap"]
                val streamWrap = unpackedEntries["keysets/$pid.stream.wrap"]
                val dbPassWrap = unpackedEntries["keysets/$pid.dbpass.wrap"]
                if (aeadWrap != null || streamWrap != null || dbPassWrap != null) {
                    envelopeKeyManager.importPluginKeysFromColdBackup(
                        keys = ColdBackupWrappedPluginKeys(
                            pluginId = pid,
                            wrappedAeadKeyset = aeadWrap,
                            wrappedStreamKeyset = streamWrap,
                            wrappedDbPassphrase = dbPassWrap,
                        ),
                        backupAead = backupKeyAead,
                        stagingKeysetsDir = stageKeysetsDir,
                    )
                }
            }

            for ((logicalPath, bytes) in unpackedEntries) {
                when {
                    logicalPath.startsWith("plugins/") -> {
                        val rel = logicalPath.removePrefix("plugins/")
                        AtomicFileIo.writeBytesAtomic(File(stagePluginsDir, rel), bytes)
                    }
                    logicalPath.startsWith("kernel/") -> {
                        val rel = logicalPath.removePrefix("kernel/")
                        AtomicFileIo.writeBytesAtomic(File(stageKernelDir, rel), bytes)
                    }
                }
            }
        } finally {
            derivedKey.fill(0)
        }

        // Step 3: Close all active plugin databases / handles
        closeAllActiveHandles()

        // Step 4: Atomic swap into `pre-restore/` and promote `restore_staging/`
        if (preRestoreDir.exists()) preRestoreDir.deleteRecursively()
        preRestoreDir.mkdirs()

        val livePluginsDir = File(filesDir, "plugins")
        val liveKeysetsDir = File(filesDir, "security/keysets").apply { mkdirs() }
        val liveKernelDir = File(filesDir, "kernel").apply { mkdirs() }

        val preRestorePlugins = File(preRestoreDir, "plugins")
        val preRestoreKeysets = File(preRestoreDir, "keysets").apply { mkdirs() }
        val preRestoreKernel = File(preRestoreDir, "kernel").apply { mkdirs() }

        try {
            if (livePluginsDir.exists() && !livePluginsDir.renameTo(preRestorePlugins)) {
                copyDirectoryTreeAtomic(livePluginsDir, preRestorePlugins)
                livePluginsDir.deleteRecursively()
            }

            // Preserve `_kernel_*.aead.enc` internal keys while moving plugin keysets to `pre-restore/keysets`
            liveKeysetsDir.listFiles()?.forEach { kf ->
                if (!kf.name.startsWith("_kernel_")) {
                    val target = File(preRestoreKeysets, kf.name)
                    if (!kf.renameTo(target)) {
                        kf.copyTo(target, overwrite = true)
                        kf.delete()
                    }
                }
            }

            File(liveKernelDir, "plugin_data_versions.json").takeIf { it.isFile }?.let { vf ->
                vf.copyTo(File(preRestoreKernel, "plugin_data_versions.json"), overwrite = true)
            }

            // Promote staged directories
            val stagePluginsDir = File(restoreStagingDir, "plugins")
            if (!stagePluginsDir.renameTo(livePluginsDir)) {
                copyDirectoryTreeAtomic(stagePluginsDir, livePluginsDir)
            }
            File(restoreStagingDir, "keysets").listFiles()?.forEach { skf ->
                val target = File(liveKeysetsDir, skf.name)
                if (!skf.renameTo(target)) {
                    AtomicFileIo.writeBytesAtomic(target, skf.readBytes())
                    skf.delete()
                }
            }
            File(restoreStagingDir, "kernel").listFiles()?.forEach { kfile ->
                val target = File(liveKernelDir, kfile.name)
                AtomicFileIo.writeBytesAtomic(target, kfile.readBytes())
            }

            // Ensure header pluginDataVersions are recorded accurately (so higher version -> DATA_LOCKED)
            header.pluginDataVersions.forEach { (pid, ver) ->
                if (PLUGIN_ID_REGEX.matches(pid)) {
                    dataVersionStore.recordVersion(pluginId = pid, newVersion = ver, snapshotId = "mkbak_restore")
                }
            }

            envelopeKeyManager.clearKeyCaches()
            restoreStagingDir.deleteRecursively()
        } catch (swapErr: Throwable) {
            // Rollback from `pre-restore/` if swap failed mid-flight
            if (preRestorePlugins.isDirectory) {
                livePluginsDir.deleteRecursively()
                preRestorePlugins.renameTo(livePluginsDir)
            }
            preRestoreKeysets.listFiles()?.forEach { pkf ->
                pkf.renameTo(File(liveKeysetsDir, pkf.name))
            }
            envelopeKeyManager.clearKeyCaches()
            throw swapErr
        }

        val lockedIds = header.pluginDataVersions.filter { (pid, backupVer) ->
            val codeVer = appPluginCodeVersions[pid]
            codeVer != null && backupVer > codeVer
        }.keys

        ColdRestoreSummary(
            restoredPluginIds = header.pluginDataVersions.keys,
            restoredEntryCount = header.entries.size,
            dataLockedPluginIds = lockedIds,
            preRestorePath = preRestoreDir.absolutePath,
        )
    }

    /**
     * Step 6 of Cold Restore (`PLAN.md` 6.5): Invoked after the next boot stays healthy for 10 seconds.
     */
    fun cleanupPreRestoreAfterHealthyBoot(): Boolean {
        if (!preRestoreDir.exists()) return false
        return preRestoreDir.deleteRecursively()
    }

    fun hasPendingPreRestoreBackup(): Boolean = preRestoreDir.isDirectory

    // =========================================================================
    // 3. Idle Orphan Blob Janitor & Removed-Plugin Orphan Data (PLAN.md 6.2 & 6.7)
    // =========================================================================

    /**
     * PLAN.md Section 6.2 & 6.5 — Cleans unreferenced encrypted files when idle,
     * STRICTLY paused whenever a Hot or Cold Backup/Restore is in progress.
     */
    fun runIdleOrphanBlobCleanup(
        pluginId: String,
        referencedRelativePaths: Set<String>,
        minFileAgeMs: Long = 60_000L,
    ): Int {
        if (isBackupInProgress || envelopeKeyManager.isInRecoveryMode) return 0
        if (!backupMutex.tryLock()) return 0
        try {
            if (isBackupInProgress) return 0
            val root = File(filesDir, "plugins/$pluginId/files")
            if (!root.isDirectory) return 0
            val now = clock()
            var removed = 0
            root.walkBottomUp().forEach { f ->
                if (f.isFile && !f.name.endsWith(".tmp")) {
                    val rel = f.relativeTo(root).invariantSeparatorsPath
                    val age = now - f.lastModified()
                    if (rel !in referencedRelativePaths && age >= minFileAgeMs) {
                        if (f.delete()) removed++
                    }
                } else if (f.isDirectory && f != root && f.listFiles().isNullOrEmpty()) {
                    f.delete()
                }
            }
            return removed
        } finally {
            backupMutex.unlock()
        }
    }

    /**
     * PLAN.md Section 6.7 — Detects residual plugin directories whose plugin was removed from `PluginIndex`.
     * NEVER auto-deletes! Surfaces in Settings / Reliability Center for user export or manual deletion.
     */
    fun listOrphanPluginData(registeredPluginIds: Set<String>): List<OrphanPluginDataEntry> {
        val pluginsRoot = File(filesDir, "plugins")
        val diskIds = pluginsRoot.listFiles()
            ?.filter { it.isDirectory && !it.name.endsWith(".tmp") }
            ?.map { it.name }
            .orEmpty()
        val keyIds = envelopeKeyManager.listKeysetPluginIds()
        val recordedVersions = dataVersionStore.readVersionMap()

        val orphanIds = (diskIds + keyIds).toSet()
            .filter { it !in registeredPluginIds && it !in INTERNAL_PROBE_IDS && PLUGIN_ID_REGEX.matches(it) }
            .sorted()

        return orphanIds.map { oid ->
            val dir = File(pluginsRoot, oid)
            var files = 0
            var bytes = 0L
            if (dir.isDirectory) {
                dir.walkTopDown().filter { it.isFile && !it.name.endsWith(".tmp") }.forEach {
                    files++
                    bytes += it.length()
                }
            }
            OrphanPluginDataEntry(
                pluginId = oid,
                fileCount = files,
                totalBytes = bytes,
                recordedDataVersion = recordedVersions[oid],
            )
        }
    }

    suspend fun deleteOrphanPluginDataConfirmed(
        pluginId: String,
        registeredPluginIds: Set<String>,
    ): Boolean = withBackupGuard {
        require(PLUGIN_ID_REGEX.matches(pluginId)) { "Invalid pluginId '$pluginId'" }
        require(pluginId !in registeredPluginIds) {
            "Refusing to delete active registered plugin '$pluginId' via orphan cleaner."
        }
        File(filesDir, "plugins/$pluginId").deleteRecursively()
        File(cacheDir, "plugins/$pluginId").deleteRecursively()
        envelopeKeyManager.deletePluginKeysets(pluginId)
        dataVersionStore.removePluginRecord(pluginId)
        true
    }

    // =========================================================================
    // Internal Cryptographic & Framing Helpers
    // =========================================================================

    private suspend fun <T> withBackupGuard(block: suspend () -> T): T {
        activeBackupOps.incrementAndGet()
        try {
            return backupMutex.withLock {
                withContext(Dispatchers.IO) {
                    block()
                }
            }
        } finally {
            activeBackupOps.decrementAndGet()
        }
    }

    private fun derivePbkdf2Key(password: CharArray, salt: ByteArray, iterations: Int): ByteArray {
        val spec = PBEKeySpec(password, salt, iterations, 256)
        return try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    private fun packFramedEntries(entries: Map<String, ByteArray>): ByteArray {
        val bos = ByteArrayOutputStream()
        DataOutputStream(bos).use { dos ->
            dos.writeInt(entries.size)
            for ((path, bytes) in entries) {
                val pathUtf8 = path.toByteArray(StandardCharsets.UTF_8)
                dos.writeInt(pathUtf8.size)
                dos.write(pathUtf8)
                dos.writeInt(bytes.size)
                dos.write(bytes)
            }
        }
        return bos.toByteArray()
    }

    private fun unpackFramedEntries(frameBytes: ByteArray): Map<String, ByteArray> {
        val map = LinkedHashMap<String, ByteArray>()
        DataInputStream(ByteArrayInputStream(frameBytes)).use { dis ->
            val count = dis.readInt()
            if (count < 0 || count > 100_000) throw IOException("Corrupt frame entry count: $count")
            repeat(count) {
                val pathLen = dis.readInt()
                if (pathLen <= 0 || pathLen > 2048) throw IOException("Invalid path length: $pathLen")
                val pathBuf = ByteArray(pathLen)
                dis.readFully(pathBuf)
                val path = String(pathBuf, StandardCharsets.UTF_8)
                validateArchiveLogicalPath(path)

                val dataLen = dis.readInt()
                if (dataLen < 0 || dataLen > frameBytes.size) throw IOException("Invalid entry size: $dataLen")
                val dataBuf = ByteArray(dataLen)
                if (dataLen > 0) dis.readFully(dataBuf)
                map[path] = dataBuf
            }
            if (dis.read() != -1) {
                throw EOFException("Unexpected trailing bytes inside cold backup frame")
            }
        }
        return map
    }

    private fun validateArchiveLogicalPath(path: String) {
        if (path.startsWith("/") || path.contains("..") || path.contains('\\') || path.contains('\u0000')) {
            throw SecurityException("Illegal path inside backup archive: '$path'")
        }
        val allowedPrefix = path.startsWith("plugins/") ||
            path.startsWith("keysets/") ||
            path.startsWith("kernel/")
        if (!allowedPrefix) {
            throw SecurityException("Disallowed logical namespace in backup archive: '$path'")
        }
    }

    private fun copyDirectoryTreeAtomic(srcRoot: File, dstRoot: File) {
        if (!srcRoot.isDirectory) return
        srcRoot.walkTopDown()
            .filter { it.isFile && !AtomicFileIo.isTransientStagingFile(it.name) }
            .sortedBy { it.relativeTo(srcRoot).invariantSeparatorsPath }
            .forEach { f ->
                val rel = f.relativeTo(srcRoot).invariantSeparatorsPath
                AtomicFileIo.copyFileAtomic(f, File(dstRoot, rel))
            }
    }

    private fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { "%02x".format(it) }
    }

    private class RawAes256GcmAead(
        keyBytes: ByteArray,
        private val random: SecureRandom,
    ) : Aead {
        private val secretKey = SecretKeySpec(keyBytes.copyOf(), "AES")

        override fun encrypt(plaintext: ByteArray, associatedData: ByteArray?): ByteArray {
            val iv = ByteArray(GCM_IV_BYTES).also { random.nextBytes(it) }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, iv))
            if (associatedData != null && associatedData.isNotEmpty()) {
                cipher.updateAAD(associatedData)
            }
            val ct = cipher.doFinal(plaintext)
            return ByteArray(iv.size + ct.size).also { out ->
                System.arraycopy(iv, 0, out, 0, iv.size)
                System.arraycopy(ct, 0, out, iv.size, ct.size)
            }
        }

        override fun decrypt(ciphertext: ByteArray, associatedData: ByteArray?): ByteArray {
            if (ciphertext.size < GCM_IV_BYTES + 16) {
                throw GeneralSecurityException("Ciphertext too short for AES-256-GCM")
            }
            val iv = ciphertext.copyOfRange(0, GCM_IV_BYTES)
            val body = ciphertext.copyOfRange(GCM_IV_BYTES, ciphertext.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, iv))
            if (associatedData != null && associatedData.isNotEmpty()) {
                cipher.updateAAD(associatedData)
            }
            return cipher.doFinal(body)
        }
    }
}
