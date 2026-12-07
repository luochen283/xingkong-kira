package dev.planetarium.sky.capabilities.security

import com.google.crypto.tink.Aead
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.aead.PredefinedAeadParameters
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
import java.io.File

class EnvelopeAndLogSecurityTest {

    companion object {
        @JvmStatic
        @BeforeClass
        fun initTink() {
            AeadConfig.register()
        }
    }

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class FakeMasterKeyProvider(
        private var storedAead: Aead? = null,
    ) : MasterKeyProvider {
        override fun hasExistingMasterKey(): Boolean = storedAead != null

        override fun loadExistingMasterKey(): MasterKeyHandle {
            val a = storedAead ?: error("No master key")
            return object : MasterKeyHandle {
                override val backend: MasterKeyBackend = MasterKeyBackend.JVM_TEST
                override val aead: Aead = a
            }
        }

        override fun createNewMasterKey(): MasterKeyHandle {
            val generated = KeysetHandle.generateNew(PredefinedAeadParameters.AES256_GCM)
                .getPrimitive(Aead::class.java)
            storedAead = generated
            return object : MasterKeyHandle {
                override val backend: MasterKeyBackend = MasterKeyBackend.JVM_TEST
                override val aead: Aead = generated
            }
        }
    }

    @Test
    fun `EnvelopeKeyManager initializes canary, derives isolated plugin keys, and preserves 100 percent files on RecoveryMode`() {
        val rootDir = tempFolder.newFolder("sky_files")
        val logs = RotatingSanitizedLogStore(File(rootDir, "logs"), isDebugBuild = true)
        val masterKey1 = FakeMasterKeyProvider()

        val mgr1 = EnvelopeKeyManager(
            filesDir = rootDir,
            masterKeyProvider = masterKey1,
            deviceSummaryProvider = { "HUAWEI OCE-AN10 | HarmonyOS 4.2.0 | API 31 | TEE" },
            onRecoveryLogged = { logs.append("ERROR", "Kernel.Recovery", it) },
        )

        val state1 = mgr1.initializeAndVerify()
        assertTrue(state1 is KeystoreHealthState.Healthy)

        val alphaAead = mgr1.pluginAead("alpha")
        val betaAead = mgr1.pluginAead("beta")
        val alphaSqlPass1 = mgr1.pluginSqlCipherPassphrase("alpha")
        val betaSqlPass1 = mgr1.pluginSqlCipherPassphrase("beta")
        assertEquals(64, alphaSqlPass1.size) // 32 bytes hex-encoded ASCII
        assertFalse("Per-plugin SQLCipher passphrases must be distinct", alphaSqlPass1.contentEquals(betaSqlPass1))

        val ctAlpha = alphaAead.encrypt("top-secret".encodeToByteArray(), "ctx".encodeToByteArray())
        val canaryBytesBefore = File(rootDir, "security/master_canary.bin").readBytes()

        val pluginFile = File(rootDir, "plugins/alpha/files/note.enc").apply {
            parentFile?.mkdirs()
            writeBytes(ctAlpha)
        }

        // Restart with SAME master key -> deterministic SQLCipher passphrase & Tink Aead decryption
        val mgrReload = EnvelopeKeyManager(
            filesDir = rootDir,
            masterKeyProvider = masterKey1,
            deviceSummaryProvider = { "HUAWEI OCE-AN10" },
        )
        assertTrue(mgrReload.initializeAndVerify() is KeystoreHealthState.Healthy)
        assertArrayEquals(alphaSqlPass1, mgrReload.pluginSqlCipherPassphrase("alpha"))
        assertEquals(
            "top-secret",
            mgrReload.pluginAead("alpha").decrypt(ctAlpha, "ctx".encodeToByteArray()).decodeToString(),
        )

        // Cross-plugin Aead must reject alpha's ciphertext
        val crossDecryptFailed = runCatching {
            betaAead.decrypt(ctAlpha, "ctx".encodeToByteArray())
        }.isFailure
        assertTrue("Plugin beta Aead must reject plugin alpha ciphertext", crossDecryptFailed)

        // Simulate Keystore master key invalidation (wrong master key cannot decrypt canary!)
        val wrongKeyAead = KeysetHandle.generateNew(PredefinedAeadParameters.AES256_GCM)
            .getPrimitive(Aead::class.java)
        val wrongMasterKey = FakeMasterKeyProvider(storedAead = wrongKeyAead)
        val mgrBroken = EnvelopeKeyManager(
            filesDir = rootDir,
            masterKeyProvider = wrongMasterKey,
            deviceSummaryProvider = { "HUAWEI OCE-AN10 | HarmonyOS 4.2.0 | API 31 | TEE" },
            onRecoveryLogged = { logs.append("ERROR", "Kernel.Recovery", it) },
        )
        val recoveryState = mgrBroken.initializeAndVerify()
        assertTrue("Must enter RecoveryMode on master key failure", recoveryState is KeystoreHealthState.RecoveryMode)
        val rec = recoveryState as KeystoreHealthState.RecoveryMode
        assertFalse(rec.isDrillSimulation)
        assertTrue("Preserved file count must include keysets and plugin files", rec.preservedFileCount >= 3)

        // Verify PLAN.md 5.2: NEVER overwrote canary and NEVER deleted plugin data!
        assertArrayEquals(
            "Recovery Mode must never overwrite master_canary.bin",
            canaryBytesBefore,
            File(rootDir, "security/master_canary.bin").readBytes(),
        )
        assertTrue("Plugin data file must still exist intact", pluginFile.isFile)
        assertArrayEquals(ctAlpha, pluginFile.readBytes())

        // Verify non-destructive Recovery Drill on healthy manager
        mgrReload.triggerNonDestructiveRecoveryDrill()
        val drillState = mgrReload.healthState.value
        assertTrue(drillState is KeystoreHealthState.RecoveryMode && drillState.isDrillSimulation)
        val restored = mgrReload.exitNonDestructiveRecoveryDrill()
        assertTrue("Exiting drill must restore Healthy state", restored is KeystoreHealthState.Healthy)
    }

    @Test
    fun `AtomicFileIo writes atomically and cleans up residual tmp files without touching committed files`() = runTest {
        val dir = tempFolder.newFolder("atomic_test")
        val target = File(dir, "config/state.bin")
        AtomicFileIo.writeBytesAtomic(target, byteArrayOf(1, 2, 3, 4, 5))
        assertArrayEquals(byteArrayOf(1, 2, 3, 4, 5), target.readBytes())

        val orphan1 = File(dir, "config/state.bin.tmp").apply { writeBytes(byteArrayOf(9, 9)) }
        val orphan2 = File(dir, "orphan.tmp").apply { writeBytes(byteArrayOf(8, 8)) }

        val deletedCount = AtomicFileIo.cleanResidualTmpFiles(dir)
        assertEquals(2, deletedCount)
        assertFalse(orphan1.exists())
        assertFalse(orphan2.exists())
        assertTrue("Committed file must remain intact", target.isFile)
        assertArrayEquals(byteArrayOf(1, 2, 3, 4, 5), target.readBytes())
    }

    @Test
    fun `LogRedactor scrubs PII and tokens and RotatingSanitizedLogStore suppresses DEBUG in release`() {
        val fakeJwt = listOf("eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9", "eyJzdWIiOiIxMjM0NTY3ODkwIn0", "c2lnbmF0dXJlX3Rlc3RfMTIzNDU2").joinToString(".")
        val fakeHex = "0123456789abcdef".repeat(2)
        val raw = "Auth Bearer $fakeJwt user=alice@example.com phone=13812345678 id=11010519900307123X blob=$fakeHex"
        val scrubbed = LogRedactor.redact(raw)

        assertFalse(scrubbed.contains("eyJhbGciOi"))
        assertFalse(scrubbed.contains("alice@example.com"))
        assertFalse(scrubbed.contains("13812345678"))
        assertFalse(scrubbed.contains("11010519900307123X"))
        assertFalse(scrubbed.contains(fakeHex))
        assertTrue(scrubbed.contains("[REDACTED:"))
        assertTrue(scrubbed.contains("[REDACTED:EMAIL]"))
        assertTrue(scrubbed.contains("[REDACTED:PHONE]"))
        assertTrue(scrubbed.contains("[REDACTED:ID_CARD]"))

        val releaseLogDir = tempFolder.newFolder("release_logs")
        val releaseStore = RotatingSanitizedLogStore(
            logDir = releaseLogDir,
            isDebugBuild = false,
            maxBytesPerFile = 512L,
            maxFiles = 3,
        )
        releaseStore.append("DEBUG", "Kernel", "Should be dropped in release")
        assertEquals(0, releaseStore.recentEntries.value.size)

        val fakeSecretVal = "superSecret" + "TokenValue12345"
        repeat(30) { idx ->
            releaseStore.append("INFO", "Kernel", "Line $idx with Bearer $fakeSecretVal")
        }
        val exported = releaseStore.exportAllScrubbedText()
        assertNotNull(exported)
        assertFalse(exported.contains(fakeSecretVal))
        assertTrue("Rotating store must bound total disk usage", releaseStore.totalDiskBytes() <= 512L * 4)
    }
}
