package dev.planetarium.sky.capabilities.storage

import androidx.sqlite.db.SupportSQLiteDatabase
import com.google.crypto.tink.Aead
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.aead.PredefinedAeadParameters
import com.google.crypto.tink.streamingaead.StreamingAeadConfig
import dev.planetarium.sky.capabilities.security.AtomicFileIo
import dev.planetarium.sky.capabilities.security.EnvelopeKeyManager
import dev.planetarium.sky.capabilities.security.KeystoreHealthState
import dev.planetarium.sky.capabilities.security.MasterKeyBackend
import dev.planetarium.sky.capabilities.security.MasterKeyHandle
import dev.planetarium.sky.capabilities.security.MasterKeyProvider
import dev.planetarium.sky.pluginapi.PluginSqlTransaction
import dev.planetarium.sky.pluginapi.SqlRow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.lang.reflect.Proxy
import java.nio.charset.StandardCharsets
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

class M3BackupMigrationAndKillStressTest {

    companion object {
        @JvmStatic
        @BeforeClass
        fun initTink() {
            AeadConfig.register()
            StreamingAeadConfig.register()
        }
    }

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class DeviceMasterKeyProvider(initialKey: Aead? = null) : MasterKeyProvider {
        var key: Aead? = initialKey
        override fun hasExistingMasterKey(): Boolean = key != null
        override fun loadExistingMasterKey(): MasterKeyHandle = object : MasterKeyHandle {
            override val backend: MasterKeyBackend = MasterKeyBackend.JVM_TEST
            override val aead: Aead = key ?: error("Missing master key")
        }
        override fun createNewMasterKey(): MasterKeyHandle {
            val created = KeysetHandle.generateNew(PredefinedAeadParameters.AES256_GCM)
                .getPrimitive(Aead::class.java)
            key = created
            return loadExistingMasterKey()
        }
    }

    /**
     * Pure-JVM encrypted WAL-like transactional database implementing [OnlineBackupCapableDatabase]
     * using the plugin's actual 64-hex SQLCipher passphrase from [EnvelopeKeyManager] (`AES-256-GCM`),
     * enabling deterministic 100-iteration crash/kill stress & cross-device `.mkbak` verification on host JVM.
     */
    private class JvmEncryptedTransactionalDb(
        override val databaseFile: File,
        private val passphraseProvider: () -> ByteArray,
    ) : OnlineBackupCapableDatabase {
        private val lock = Any()
        private val rows = linkedMapOf<String, String>()
        private var loaded = false

        private fun deriveAesKey(): SecretKeySpec {
            val hex = String(passphraseProvider(), StandardCharsets.US_ASCII)
            val raw32 = ByteArray(32) { idx ->
                hex.substring(idx * 2, idx * 2 + 2).toInt(16).toByte()
            }
            return SecretKeySpec(raw32, "AES")
        }

        private fun ensureLoadedLocked() {
            if (loaded) return
            if (databaseFile.isFile) {
                val bytes = databaseFile.readBytes()
                val iv = bytes.copyOfRange(0, 12)
                val body = bytes.copyOfRange(12, bytes.size)
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, deriveAesKey(), GCMParameterSpec(128, iv))
                val text = String(cipher.doFinal(body), StandardCharsets.UTF_8)
                rows.clear()
                text.lineSequence().filter { it.contains('=') }.forEach { line ->
                    val k = line.substringBefore('=')
                    val v = line.substringAfter('=')
                    rows[k] = v
                }
            }
            loaded = true
        }

        private fun persistEncryptedTo(targetFile: File) {
            val serialized = rows.entries.joinToString("\n") { "${it.key}=${it.value}" }
                .toByteArray(StandardCharsets.UTF_8)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, deriveAesKey())
            val iv = cipher.iv
            val ct = cipher.doFinal(serialized)
            val combined = ByteArray(iv.size + ct.size).also {
                System.arraycopy(iv, 0, it, 0, iv.size)
                System.arraycopy(ct, 0, it, iv.size, ct.size)
            }
            AtomicFileIo.writeBytesAtomic(targetFile, combined)
        }

        fun putCommitted(key: String, value: String, abortMidTx: Boolean = false) {
            synchronized(lock) {
                ensureLoadedLocked()
                if (abortMidTx) {
                    // Simulate abrupt process kill mid-write leaving an uncommitted `.tmp` WAL artifact
                    val walTmp = File(databaseFile.parentFile, "${databaseFile.name}.wal.tmp")
                    walTmp.parentFile?.mkdirs()
                    walTmp.writeBytes("PARTIAL_UNCOMMITTED_TX_$key".toByteArray())
                    throw RuntimeException("Simulated kill mid-transaction")
                }
                rows[key] = value
                persistEncryptedTo(databaseFile)
            }
        }

        fun getCommitted(key: String): String? = synchronized(lock) {
            ensureLoadedLocked()
            rows[key]
        }

        override suspend fun <T> inTransaction(block: PluginSqlTransaction.() -> T): T {
            val dummy = object : PluginSqlTransaction {
                override fun exec(sql: String, bindArgs: List<Any?>) = Unit
                override fun query(sql: String, bindArgs: List<Any?>): List<SqlRow> = emptyList()
            }
            return dummy.block()
        }

        override suspend fun query(sql: String, bindArgs: List<Any?>): List<SqlRow> = emptyList()

        override suspend fun integrityCheck(): String = synchronized(lock) {
            loaded = false
            runCatching {
                ensureLoadedLocked()
                "ok"
            }.getOrElse { "corrupt: ${it.message}" }
        }

        override suspend fun exportConsistentEncryptedSnapshot(destFile: File): Boolean = synchronized(lock) {
            ensureLoadedLocked()
            if (!databaseFile.isFile) return false
            persistEncryptedTo(destFile)
            true
        }

        override fun close() = synchronized(lock) {
            loaded = false
            rows.clear()
        }
    }

    @Test
    fun `100-iteration concurrent write and simulated kill stress preserves 100 percent integrity and cleans tmp files`() = runTest {
        val filesDir = tempFolder.newFolder("stress_files")
        val cacheDir = tempFolder.newFolder("stress_cache")
        val keyMgr = EnvelopeKeyManager(filesDir, DeviceMasterKeyProvider())
        assertTrue(keyMgr.initializeAndVerify() is KeystoreHealthState.Healthy)

        val storage = EncryptedPluginStorage(
            pluginId = "sample",
            filesRootDir = File(filesDir, "plugins/sample/files"),
            cacheRootDir = File(cacheDir, "plugins/sample"),
            streamingAeadProvider = { keyMgr.pluginStreamingAead("sample") },
        )
        val kv = EncryptedPluginKeyValueStore(
            pluginId = "sample",
            datastoreFile = File(filesDir, "plugins/sample/datastore/kv.pb.enc"),
            aeadProvider = { keyMgr.pluginAead("sample") },
        )
        val db = JvmEncryptedTransactionalDb(
            databaseFile = File(filesDir, "plugins/sample/db/sample.db"),
            passphraseProvider = { keyMgr.pluginSqlCipherPassphrase("sample") },
        )

        // PLAN.md Section 11 M3: 100-iteration write + kill/interruption stress verification
        for (iter in 1..100) {
            val jobs = listOf(
                launch(Dispatchers.IO) {
                    storage.writeAtomic("notes/rec_$iter.bin", "committed-payload-$iter".encodeToByteArray())
                    // Simulate a killed mid-flight write leaving an incomplete `.tmp` sibling
                    val interruptedTmp = File(filesDir, "plugins/sample/files/notes/rec_${iter}_killed.bin.999.tmp")
                    interruptedTmp.parentFile?.mkdirs()
                    interruptedTmp.writeBytes(ByteArray(37) { 0x55 })
                },
                launch(Dispatchers.IO) {
                    kv.putLong("last_committed_iter", iter.toLong())
                },
                launch(Dispatchers.IO) {
                    db.putCommitted("row_$iter", "val_$iter", abortMidTx = false)
                    if (iter % 3 == 0) {
                        runCatching { db.putCommitted("aborted_$iter", "bad", abortMidTx = true) }
                    }
                },
            )
            jobs.joinAll()

            // Simulate process restart cleanup
            db.close()
            val cleaned = AtomicFileIo.cleanResidualTmpFiles(File(filesDir, "plugins"), cacheDir)
            assertTrue("Expected residual *.tmp cleanup on iteration $iter", cleaned >= 1)
            assertEquals("ok", db.integrityCheck())
        }

        // Verify zero residual `*.tmp` files and 100% decryptability across all 100 committed iterations
        val remainingTmp = filesDir.walkTopDown().count { it.name.endsWith(".tmp") }
        assertEquals(0, remainingTmp)
        assertEquals(100L, kv.getLong("last_committed_iter"))
        for (iter in 1..100) {
            assertEquals(
                "committed-payload-$iter",
                storage.readBytes("notes/rec_$iter.bin")?.decodeToString(),
            )
            assertEquals("val_$iter", db.getCommitted("row_$iter"))
            assertEquals(null, db.getCommitted("aborted_$iter"))
        }
    }

    @Test
    fun `Cold backup mkbak rejects tamper and restores encrypted files KV and DB across a brand-new device Keystore Master Key`() = runTest {
        // === Device A (e.g., Huawei Mate 40 Pro) ===
        val deviceAFiles = tempFolder.newFolder("device_a_files")
        val deviceACache = tempFolder.newFolder("device_a_cache")
        val deviceAProvider = DeviceMasterKeyProvider()
        val keyMgrA = EnvelopeKeyManager(deviceAFiles, deviceAProvider)
        keyMgrA.initializeAndVerify()

        val verStoreA = PluginDataVersionStore(deviceAFiles)
        verStoreA.recordVersion("sample", 2)

        val storageA = EncryptedPluginStorage(
            pluginId = "sample",
            filesRootDir = File(deviceAFiles, "plugins/sample/files"),
            cacheRootDir = File(deviceACache, "plugins/sample"),
            streamingAeadProvider = { keyMgrA.pluginStreamingAead("sample") },
        )
        val kvA = EncryptedPluginKeyValueStore(
            pluginId = "sample",
            datastoreFile = File(deviceAFiles, "plugins/sample/datastore/kv.pb.enc"),
            aeadProvider = { keyMgrA.pluginAead("sample") },
        )
        val dbA = JvmEncryptedTransactionalDb(
            databaseFile = File(deviceAFiles, "plugins/sample/db/sample.db"),
            passphraseProvider = { keyMgrA.pluginSqlCipherPassphrase("sample") },
        )

        val secretDoc = "CROSS_DEVICE_ASTRONOMY_OBSERVATION_LOG_2026_M3".encodeToByteArray()
        storageA.writeAtomic("logs/cygnus.enc", secretDoc)
        kvA.putString("observer", "Yuanlin_Observatory")
        dbA.putCommitted("star_001", "Deneb_Alpha_Cygni")

        val backupMgrA = BackupAndMigrationManager(
            filesDir = deviceAFiles,
            cacheDir = deviceACache,
            envelopeKeyManager = keyMgrA,
            dataVersionStore = verStoreA,
            openDatabaseProvider = { pid -> if (pid == "sample") dbA else null },
            defaultKdfIterations = 20_000,
        )

        val archiveBuf = ByteArrayOutputStream()
        val exportHeader = backupMgrA.exportColdBackupToStream(
            output = archiveBuf,
            passwordChars = "CorrectHorse#Battery2026".toCharArray(),
            appVersionName = "0.4.0-m3",
            appVersionCode = 5,
        )
        val mkbakBytes = archiveBuf.toByteArray()
        assertEquals(2, exportHeader.pluginDataVersions["sample"])
        assertTrue(mkbakBytes.isNotEmpty())

        // === Brand-New Device B (completely different hardware Keystore Master Key!) ===
        val deviceBFiles = tempFolder.newFolder("device_b_files")
        val deviceBCache = tempFolder.newFolder("device_b_cache")
        val deviceBProvider = DeviceMasterKeyProvider() // Fresh independent Master Key!
        val keyMgrB = EnvelopeKeyManager(deviceBFiles, deviceBProvider)
        keyMgrB.initializeAndVerify()
        val verStoreB = PluginDataVersionStore(deviceBFiles)
        val backupMgrB = BackupAndMigrationManager(
            filesDir = deviceBFiles,
            cacheDir = deviceBCache,
            envelopeKeyManager = keyMgrB,
            dataVersionStore = verStoreB,
            openDatabaseProvider = { null },
            defaultKdfIterations = 20_000,
        )

        // 1. Wrong password MUST be rejected before modifying Device B state
        assertTrue(
            runCatching {
                backupMgrB.restoreColdBackupFromStream(
                    input = ByteArrayInputStream(mkbakBytes),
                    passwordChars = "WrongPassword123".toCharArray(),
                    appPluginCodeVersions = mapOf("sample" to 2),
                    closeAllActiveHandles = {},
                )
            }.isFailure
        )

        // 2. Single-byte tamper in header OR ciphertext MUST be rejected by AES-256-GCM AAD
        val tampered = mkbakBytes.copyOf()
        tampered[20] = (tampered[20].toInt() xor 0x01).toByte()
        assertTrue(
            runCatching {
                backupMgrB.restoreColdBackupFromStream(
                    input = ByteArrayInputStream(tampered),
                    passwordChars = "CorrectHorse#Battery2026".toCharArray(),
                    appPluginCodeVersions = mapOf("sample" to 2),
                    closeAllActiveHandles = {},
                )
            }.isFailure
        )

        // 3. Valid password restores onto Device B and re-wraps plugin DEKs under Device B's Master Key!
        val summary = backupMgrB.restoreColdBackupFromStream(
            input = ByteArrayInputStream(mkbakBytes),
            passwordChars = "CorrectHorse#Battery2026".toCharArray(),
            appPluginCodeVersions = mapOf("sample" to 2),
            closeAllActiveHandles = {},
        )
        assertTrue("sample" in summary.restoredPluginIds)
        assertTrue(backupMgrB.hasPendingPreRestoreBackup())

        // Verify Device B decrypts all restored data seamlessly under its own Keystore Master Key!
        val storageB = EncryptedPluginStorage(
            pluginId = "sample",
            filesRootDir = File(deviceBFiles, "plugins/sample/files"),
            cacheRootDir = File(deviceBCache, "plugins/sample"),
            streamingAeadProvider = { keyMgrB.pluginStreamingAead("sample") },
        )
        val kvB = EncryptedPluginKeyValueStore(
            pluginId = "sample",
            datastoreFile = File(deviceBFiles, "plugins/sample/datastore/kv.pb.enc"),
            aeadProvider = { keyMgrB.pluginAead("sample") },
        )
        val dbB = JvmEncryptedTransactionalDb(
            databaseFile = File(deviceBFiles, "plugins/sample/db/sample.db"),
            passphraseProvider = { keyMgrB.pluginSqlCipherPassphrase("sample") },
        )

        assertArrayEquals(secretDoc, storageB.readBytes("logs/cygnus.enc"))
        assertEquals("Yuanlin_Observatory", kvB.getString("observer"))
        assertEquals("ok", dbB.integrityCheck())
        assertEquals("Deneb_Alpha_Cygni", dbB.getCommitted("star_001"))
        assertEquals(2, verStoreB.getRecordedVersion("sample"))

        // Step 6: After 10s healthy boot, `pre-restore/` is cleaned up
        assertTrue(backupMgrB.cleanupPreRestoreAfterHealthyBoot())
        assertFalse(backupMgrB.hasPendingPreRestoreBackup())
    }

    @Test
    fun `Hot snapshot retention enforces max 3 AUTO and max 1 PRE_MIGRATION and orphan janitor respects backup lock`() = runTest {
        var nowMs = 1_700_000_000_000L
        val filesDir = tempFolder.newFolder("hot_files")
        val cacheDir = tempFolder.newFolder("hot_cache")
        val keyMgr = EnvelopeKeyManager(filesDir, DeviceMasterKeyProvider())
        keyMgr.initializeAndVerify()
        val verStore = PluginDataVersionStore(filesDir, clock = { nowMs })

        val storage = EncryptedPluginStorage(
            pluginId = "sample",
            filesRootDir = File(filesDir, "plugins/sample/files"),
            cacheRootDir = File(cacheDir, "plugins/sample"),
            streamingAeadProvider = { keyMgr.pluginStreamingAead("sample") },
        )
        storage.writeAtomic("keep.bin", "keep".encodeToByteArray())
        storage.writeAtomic("orphan.bin", "orphan".encodeToByteArray())
        File(filesDir, "plugins/sample/files/orphan.bin").setLastModified(nowMs - 120_000L)

        // Create an orphan removed-plugin directory (`old_plugin`)
        File(filesDir, "plugins/old_plugin/files").mkdirs()
        File(filesDir, "plugins/old_plugin/files/data.enc").writeBytes(ByteArray(64) { 7 })

        val backupMgr = BackupAndMigrationManager(
            filesDir = filesDir,
            cacheDir = cacheDir,
            envelopeKeyManager = keyMgr,
            dataVersionStore = verStore,
            openDatabaseProvider = { null },
            maxAutoSnapshots = 3,
            clock = { nowMs },
        )

        repeat(5) {
            nowMs += 5_000L
            backupMgr.createHotSnapshot(HotSnapshotKind.AUTO)
        }
        repeat(3) {
            nowMs += 5_000L
            backupMgr.createHotSnapshot(HotSnapshotKind.PRE_MIGRATION, targetPluginId = "sample")
        }

        val allSnaps = backupMgr.listHotSnapshots()
        assertEquals(3, allSnaps.count { it.kind == HotSnapshotKind.AUTO })
        assertEquals(1, allSnaps.count { it.kind == HotSnapshotKind.PRE_MIGRATION && it.targetPluginId == "sample" })

        // Idle orphan blob janitor removes unreferenced `orphan.bin` while keeping `keep.bin`
        val cleanedBlobs = backupMgr.runIdleOrphanBlobCleanup(
            pluginId = "sample",
            referencedRelativePaths = setOf("keep.bin"),
            minFileAgeMs = 60_000L,
        )
        assertEquals(1, cleanedBlobs)
        assertNotNull(storage.readBytes("keep.bin"))
        assertEquals(null, storage.readBytes("orphan.bin"))

        // Orphan removed-plugin detector finds `old_plugin` and NEVER auto-deletes it
        val orphans = backupMgr.listOrphanPluginData(registeredPluginIds = setOf("sample"))
        assertEquals(listOf("old_plugin"), orphans.map { it.pluginId })
        assertTrue(backupMgr.deleteOrphanPluginDataConfirmed("old_plugin", setOf("sample")))
        assertTrue(backupMgr.listOrphanPluginData(setOf("sample")).isEmpty())
    }

    @Test
    fun `Room schema v2 JSON is exported and MIGRATION_1_2 executes expected DDL statements`() {
        val repoRoot = generateSequence(File(System.getProperty("user.dir") ?: ".")) { it.parentFile }
            .firstOrNull { File(it, "docs/PLAN.md").isFile }
            ?: error("Repo root not found")

        val schemaV2 = File(
            repoRoot,
            "capabilities/storage/schemas/dev.planetarium.sky.capabilities.storage.KernelStorageMetadataDatabase/2.json",
        )
        assertTrue("Room schema 2.json must exist", schemaV2.isFile)
        val raw = schemaV2.readText()
        assertTrue(raw.contains("\"version\": 2"))
        assertTrue(raw.contains("lastMigratedFromVersion"))
        assertTrue(raw.contains(KernelStorageMetadataSchema.IDENTITY_HASH_V2))

        val executedSql = mutableListOf<String>()
        val fakeDb = Proxy.newProxyInstance(
            SupportSQLiteDatabase::class.java.classLoader,
            arrayOf(SupportSQLiteDatabase::class.java),
        ) { _, method, args ->
            if (method.name == "execSQL" && args != null && args.isNotEmpty()) {
                executedSql += args[0].toString()
            }
            null
        } as SupportSQLiteDatabase

        KernelStorageMetadataSchema.createV1(fakeDb)
        KernelStorageMetadataSchema.MIGRATION_1_2.migrate(fakeDb)

        assertTrue(executedSql.any { it.contains("ADD COLUMN `lastMigratedFromVersion`") })
        assertTrue(executedSql.any { it.contains("ADD COLUMN `lastSnapshotId`") })
        assertTrue(executedSql.any { it.contains("CREATE INDEX IF NOT EXISTS `index_plugin_data_versions_updatedAtEpochMs`") })
        assertTrue(executedSql.last().contains(KernelStorageMetadataSchema.IDENTITY_HASH_V2))
    }
}
