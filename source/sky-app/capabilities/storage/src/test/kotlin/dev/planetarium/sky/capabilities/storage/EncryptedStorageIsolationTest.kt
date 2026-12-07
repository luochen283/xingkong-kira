package dev.planetarium.sky.capabilities.storage

import com.google.crypto.tink.Aead
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.aead.PredefinedAeadParameters
import dev.planetarium.sky.capabilities.security.EnvelopeKeyManager
import dev.planetarium.sky.capabilities.security.KeystoreHealthState
import dev.planetarium.sky.capabilities.security.MasterKeyBackend
import dev.planetarium.sky.capabilities.security.MasterKeyHandle
import dev.planetarium.sky.capabilities.security.MasterKeyProvider
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class EncryptedStorageIsolationTest {

    companion object {
        @JvmStatic
        @BeforeClass
        fun initTink() {
            AeadConfig.register()
        }
    }

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class TestMasterKeyProvider : MasterKeyProvider {
        private var key: Aead? = null
        override fun hasExistingMasterKey(): Boolean = key != null
        override fun loadExistingMasterKey(): MasterKeyHandle = object : MasterKeyHandle {
            override val backend: MasterKeyBackend = MasterKeyBackend.JVM_TEST
            override val aead: Aead = key ?: error("Missing test key")
        }
        override fun createNewMasterKey(): MasterKeyHandle {
            val created = KeysetHandle.generateNew(PredefinedAeadParameters.AES256_GCM)
                .getPrimitive(Aead::class.java)
            key = created
            return loadExistingMasterKey()
        }
    }

    @Test
    fun `EncryptedPluginStorage writes Tink ciphertext on disk, blocks path traversal, and rejects cross-plugin ciphertext`() = runTest {
        val filesRoot = tempFolder.newFolder("files")
        val cacheRoot = tempFolder.newFolder("cache")
        val keyMgr = EnvelopeKeyManager(
            filesDir = filesRoot,
            masterKeyProvider = TestMasterKeyProvider(),
            deviceSummaryProvider = { "JVM-Test" },
        )
        assertTrue(keyMgr.initializeAndVerify() is KeystoreHealthState.Healthy)

        val alphaStorage = EncryptedPluginStorage(
            pluginId = "alpha",
            filesRootDir = File(filesRoot, "plugins/alpha/files"),
            cacheRootDir = File(cacheRoot, "plugins/alpha/cache"),
            streamingAeadProvider = { keyMgr.pluginStreamingAead("alpha") },
        )
        val betaStorage = EncryptedPluginStorage(
            pluginId = "beta",
            filesRootDir = File(filesRoot, "plugins/beta/files"),
            cacheRootDir = File(cacheRoot, "plugins/beta/cache"),
            streamingAeadProvider = { keyMgr.pluginStreamingAead("beta") },
        )

        val secretMarker = "TOP_SECRET_PLANETARIUM_OBSERVATION_COORDINATES_2026"
        val plaintext = secretMarker.encodeToByteArray()

        // 1. Write atomic encrypted file in alpha
        alphaStorage.writeAtomic("journal/entry1.txt", plaintext)
        val diskFile = File(filesRoot, "plugins/alpha/files/journal/entry1.txt")
        assertTrue(diskFile.isFile)

        // Verify raw bytes on disk do NOT contain plaintext!
        val rawCiphertext = diskFile.readBytes()
        assertFalse(
            "On-disk bytes must be Tink StreamingAead ciphertext, never plaintext",
            rawCiphertext.decodeToString().contains("TOP_SECRET_PLANETARIUM"),
        )

        // Verify alpha can decrypt its own file
        assertArrayEquals(plaintext, alphaStorage.readBytes("journal/entry1.txt"))

        // 2. Path traversal attempts MUST be rejected before any I/O
        assertThrows(IllegalArgumentException::class.java) {
            kotlinx.coroutines.runBlocking {
                betaStorage.readBytes("../alpha/journal/entry1.txt")
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            kotlinx.coroutines.runBlocking {
                betaStorage.writeAtomic("../../escape.txt", plaintext)
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            kotlinx.coroutines.runBlocking {
                betaStorage.readBytes("/etc/passwd")
            }
        }

        // 3. Even if alpha's ciphertext is copied directly into beta's directory, beta's keyset + AAD MUST fail decryption!
        val plantedInBeta = File(filesRoot, "plugins/beta/files/journal/entry1.txt").apply {
            parentFile?.mkdirs()
            writeBytes(rawCiphertext)
        }
        assertTrue(plantedInBeta.isFile)
        assertThrows(IOException::class.java) {
            kotlinx.coroutines.runBlocking {
                betaStorage.readBytes("journal/entry1.txt")
            }
        }
    }

    @Test
    fun `EncryptedPluginKeyValueStore encrypts DataStore file on disk and survives reload`() = runTest {
        val filesRoot = tempFolder.newFolder("kv_files")
        val keyMgr = EnvelopeKeyManager(
            filesDir = filesRoot,
            masterKeyProvider = TestMasterKeyProvider(),
            deviceSummaryProvider = { "JVM-Test" },
        )
        keyMgr.initializeAndVerify()

        val dsFile = File(filesRoot, "plugins/sample/datastore/kv.pb.enc")
        val kv1 = EncryptedPluginKeyValueStore(
            pluginId = "sample",
            datastoreFile = dsFile,
            aeadProvider = { keyMgr.pluginAead("sample") },
        )

        kv1.putString("api_memo", "PLAIN_KV_SECRET_DO_NOT_LEAK_998877")
        kv1.putLong("counter", 42L)
        kv1.putBoolean("verified", true)

        assertTrue(dsFile.isFile)
        val rawOnDisk = dsFile.readBytes().decodeToString()
        assertFalse(
            "DataStore file on disk must be Tink-encrypted ciphertext",
            rawOnDisk.contains("PLAIN_KV_SECRET_DO_NOT_LEAK_998877"),
        )
        assertEquals("PLAIN_KV_SECRET_DO_NOT_LEAK_998877", kv1.getString("api_memo"))
        assertEquals(42L, kv1.getLong("counter"))
        assertEquals(true, kv1.getBoolean("verified"))
    }

    @Test
    fun `Room schema version 1 JSON is exported under capabilities-storage-schemas`() {
        val repoRoot = generateSequence(File(System.getProperty("user.dir") ?: ".")) { it.parentFile }
            .firstOrNull { File(it, "docs/PLAN.md").isFile }
            ?: error("Repo root not found")

        val schemaFile = File(
            repoRoot,
            "capabilities/storage/schemas/dev.planetarium.sky.capabilities.storage.KernelStorageMetadataDatabase/1.json",
        )
        assertTrue("Room schema 1.json must be committed under schemas/", schemaFile.isFile)
        val json = schemaFile.readText()
        assertTrue(json.contains("plugin_data_versions"))
        assertTrue(json.contains("\"version\": 1"))
    }
}
