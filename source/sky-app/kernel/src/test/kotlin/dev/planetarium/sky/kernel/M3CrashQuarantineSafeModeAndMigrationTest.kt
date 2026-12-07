package dev.planetarium.sky.kernel

import com.google.crypto.tink.Aead
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.aead.PredefinedAeadParameters
import com.google.crypto.tink.streamingaead.StreamingAeadConfig
import dev.planetarium.sky.capabilities.security.EnvelopeKeyManager
import dev.planetarium.sky.capabilities.security.MasterKeyBackend
import dev.planetarium.sky.capabilities.security.MasterKeyHandle
import dev.planetarium.sky.capabilities.security.MasterKeyProvider
import dev.planetarium.sky.capabilities.storage.BackupAndMigrationManager
import dev.planetarium.sky.capabilities.storage.EncryptedPluginStorage
import dev.planetarium.sky.capabilities.storage.PluginDataVersionStore
import dev.planetarium.sky.capabilities.storage.executePluginMigrationWithRollback
import dev.planetarium.sky.kernel.compat.ExitClassification
import dev.planetarium.sky.kernel.compat.HistoricalExitSummary
import dev.planetarium.sky.pluginapi.BackgroundPolicy
import dev.planetarium.sky.pluginapi.PermissionGate
import dev.planetarium.sky.pluginapi.Plugin
import dev.planetarium.sky.pluginapi.PluginClipboard
import dev.planetarium.sky.pluginapi.PluginContext
import dev.planetarium.sky.pluginapi.PluginDatabase
import dev.planetarium.sky.pluginapi.PluginDeviceCapabilities
import dev.planetarium.sky.pluginapi.PluginFileShare
import dev.planetarium.sky.pluginapi.PluginIndexEntry
import dev.planetarium.sky.pluginapi.PluginKeyValueStore
import dev.planetarium.sky.pluginapi.PluginManifestMeta
import dev.planetarium.sky.pluginapi.PluginRegistry
import dev.planetarium.sky.pluginapi.PluginState
import dev.planetarium.sky.pluginapi.PluginStorage
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class M3CrashQuarantineSafeModeAndMigrationTest {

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

    private fun testMeta(id: String, dataVersion: Int = 1) = PluginManifestMeta(
        id = id,
        displayName = "Plugin $id",
        packageName = "dev.planetarium.sky.plugin.$id",
        dataVersion = dataVersion,
        sensitive = false,
        background = BackgroundPolicy.None,
        permissions = emptySet(),
    )

    private class JvmKeyProvider : MasterKeyProvider {
        private var key: Aead? = null
        override fun hasExistingMasterKey(): Boolean = key != null
        override fun loadExistingMasterKey(): MasterKeyHandle = object : MasterKeyHandle {
            override val backend: MasterKeyBackend = MasterKeyBackend.JVM_TEST
            override val aead: Aead = key ?: error("Missing key")
        }
        override fun createNewMasterKey(): MasterKeyHandle {
            key = KeysetHandle.generateNew(PredefinedAeadParameters.AES256_GCM)
                .getPrimitive(Aead::class.java)
            return loadExistingMasterKey()
        }
    }

    @Test
    fun `CrashAttributionEngine attributes stack frame to plugin package, redacts secrets, and quarantines on 2nd crash in 10 minutes`() {
        var nowMs = 1_700_000_000_000L
        val filesDir = tempFolder.newFolder("crash_attr")
        val controlStore = PluginControlStore(File(filesDir, "kernel/plugin_control_state.json"))
        val engine = CrashAttributionEngine(
            filesDir = filesDir,
            controlStore = controlStore,
            clock = { nowMs },
        )

        fun buildRogueThrowable(): Throwable {
            val ex = IllegalStateException("Rogue failure with token Bearer topSecretToken9988776655")
            ex.stackTrace = arrayOf(
                StackTraceElement("java.util.ArrayList", "get", "ArrayList.java", 42),
                StackTraceElement("dev.planetarium.sky.plugin.rogue.RogueWorker", "boom", "RogueWorker.kt", 19),
                StackTraceElement("dev.planetarium.sky.kernel.PluginManager", "activate", "PluginManager.kt", 180),
            )
            return ex
        }

        val first = engine.recordCrashAndEvaluateQuarantine(
            throwable = buildRogueThrowable(),
            origin = "UNCAUGHT_THREAD",
            bootSessionId = 101L,
            knownPluginIds = setOf("rogue", "sample"),
        )
        assertEquals("rogue", first.record.attributedPluginId)
        assertFalse(first.record.redactedMessage.contains("topSecretToken9988776655"))
        assertNull("Single crash must not quarantine yet", first.newlyQuarantinedPluginId)

        // Second crash 3 minutes later (< 10 min window) -> MUST auto-quarantine!
        nowMs += 3 * 60 * 1000L
        val second = engine.recordCrashAndEvaluateQuarantine(
            throwable = buildRogueThrowable(),
            origin = "UNCAUGHT_THREAD",
            bootSessionId = 102L,
            knownPluginIds = setOf("rogue", "sample"),
        )
        assertEquals("rogue", second.newlyQuarantinedPluginId)
        assertTrue("rogue" in controlStore.load().quarantinedIds)
        assertEquals(2, engine.readRecentCrashLedger().size)
    }

    @Test
    fun `PluginScope CoroutineExceptionHandler catches uncaught coroutine faults and auto-quarantines faulty plugin`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val filesDir = tempFolder.newFolder("coro_crash")
        val controlStore = PluginControlStore(File(filesDir, "kernel/plugin_control_state.json"))
        val crashEngine = CrashAttributionEngine(filesDir, controlStore)

        var triggerCoroutineCrash: (() -> Unit)? = null
        val buggyEntry = PluginIndexEntry(
            meta = testMeta("buggy"),
            factory = {
                object : Plugin {
                    override val manifest = testMeta("buggy")
                    override fun register(registry: PluginRegistry) {
                        registry.registerScreen("main") {}
                    }
                    override suspend fun activate(context: PluginContext) {
                        triggerCoroutineCrash = {
                            context.pluginScope.launch {
                                throw RuntimeException("Unhandled background coroutine crash")
                            }
                        }
                    }
                    override suspend fun deactivate() = Unit
                }
            },
        )

        val manager = PluginManager(
            entries = listOf(buggyEntry),
            pluginDispatcher = dispatcher,
            onPluginCoroutineException = { pid, err ->
                crashEngine.recordCrashAndEvaluateQuarantine(
                    throwable = err,
                    origin = "PLUGIN_COROUTINE",
                    bootSessionId = 1L,
                    explicitPluginId = pid,
                )
            },
        )
        manager.bootstrap()
        assertTrue(manager.activatePlugin("buggy"))
        assertEquals(PluginState.ACTIVE, manager.getState("buggy"))

        // 1st uncaught coroutine exception -> recorded, plugin still active
        triggerCoroutineCrash!!.invoke()
        assertEquals(PluginState.ACTIVE, manager.getState("buggy"))

        // 2nd uncaught coroutine exception within 10 minutes -> automatically QUARANTINED!
        triggerCoroutineCrash!!.invoke()
        assertEquals(PluginState.QUARANTINED, manager.getState("buggy"))
    }

    @Test
    fun `Three consecutive abnormal boot failures enter Safe Mode with zero instantiated plugins and allow Cold Backup export`() = runTest {
        // 1. Benign swipe-away (`USER_REQUESTED`) without crash does NOT increment consecutive boot failures
        val prevInProgress = StartupProgressMarker(
            bootSessionId = 1L,
            inProgress = true,
            crashedDuringBoot = false,
            lastStage = "FIRST_FRAME_RENDERED",
            consecutiveUnfinishedBoots = 1,
        )
        val swipeExit = HistoricalExitSummary(
            timestampEpochMs = 100L,
            pid = 999,
            reasonCode = 10,
            reasonLabel = "USER_REQUESTED",
            status = 0,
            classification = ExitClassification.BENIGN_USER_OR_SYSTEM,
            description = "user swipe",
        )
        assertEquals(1, SkyStartupCrashShield.computeNextConsecutiveFailures(prevInProgress, swipeExit))

        // 2. Three consecutive crashed boots reach SAFE_MODE_CONSECUTIVE_BOOT_THRESHOLD (3)
        var marker = StartupProgressMarker()
        repeat(3) { idx ->
            val crashedPrev = marker.copy(
                bootSessionId = (idx + 1).toLong(),
                inProgress = true,
                crashedDuringBoot = true,
            )
            val nextCount = SkyStartupCrashShield.computeNextConsecutiveFailures(crashedPrev, null)
            marker = crashedPrev.copy(consecutiveUnfinishedBoots = nextCount)
        }
        assertEquals(3, marker.consecutiveUnfinishedBoots)
        assertTrue(marker.consecutiveUnfinishedBoots >= SkyStartupCrashShield.SAFE_MODE_CONSECUTIVE_BOOT_THRESHOLD)

        // 3. In Safe Mode, zero plugins are instantiated AND `.mkbak` Cold Backup export succeeds!
        val filesDir = tempFolder.newFolder("safemode_export")
        val cacheDir = tempFolder.newFolder("safemode_cache")
        val keyMgr = EnvelopeKeyManager(filesDir, JvmKeyProvider()).also { it.initializeAndVerify() }
        val verStore = PluginDataVersionStore(filesDir).also { it.recordVersion("sample", 1) }

        val sampleStorage = EncryptedPluginStorage(
            pluginId = "sample",
            filesRootDir = File(filesDir, "plugins/sample/files"),
            cacheRootDir = File(cacheDir, "plugins/sample"),
            streamingAeadProvider = { keyMgr.pluginStreamingAead("sample") },
        )
        sampleStorage.writeAtomic("safe_note.txt", "SAFE_MODE_PRESERVED_DATA".encodeToByteArray())

        val safeManager = PluginManager(
            entries = listOf(
                PluginIndexEntry(
                    meta = testMeta("sample"),
                    factory = { error("Safe Mode MUST NEVER invoke plugin factory!") },
                )
            ),
            safeMode = true,
        )
        safeManager.bootstrap()
        assertEquals(0, safeManager.instantiatedPluginCount)

        val backupMgr = BackupAndMigrationManager(
            filesDir = filesDir,
            cacheDir = cacheDir,
            envelopeKeyManager = keyMgr,
            dataVersionStore = verStore,
            openDatabaseProvider = { null },
            defaultKdfIterations = 12_000,
        )
        val out = ByteArrayOutputStream()
        val header = backupMgr.exportColdBackupToStream(
            output = out,
            passwordChars = "SafeMode#Export2026".toCharArray(),
            appVersionName = "0.4.0-m3",
            appVersionCode = 5,
        )
        assertTrue(out.toByteArray().isNotEmpty())
        assertTrue(header.entries.any { it.logicalPath == "plugins/sample/files/safe_note.txt" })
    }

    @Test
    fun `Downgrade locks plugin in DATA_LOCKED and failed dataVersion upgrade automatically rolls back from Pre-Migration Hot Snapshot`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val filesDir = tempFolder.newFolder("mig_rollback")
        val cacheDir = tempFolder.newFolder("mig_cache")
        val keyMgr = EnvelopeKeyManager(filesDir, JvmKeyProvider()).also { it.initializeAndVerify() }
        val verStore = PluginDataVersionStore(filesDir)

        // Case A: Downgrade (`storedVer = 3 > codeVer = 2`) -> DATA_LOCKED without instantiating plugin!
        verStore.recordVersion("downgraded", 3)
        val downgradeMgr = PluginManager(
            entries = listOf(
                PluginIndexEntry(
                    meta = testMeta("downgraded", dataVersion = 2),
                    factory = { error("DATA_LOCKED plugin must never be instantiated!") },
                )
            ),
            storedDataVersions = verStore.readVersionMap(),
            pluginDispatcher = dispatcher,
        )
        downgradeMgr.bootstrap()
        assertEquals(PluginState.DATA_LOCKED, downgradeMgr.getState("downgraded"))
        assertEquals(0, downgradeMgr.instantiatedPluginCount)

        // Case B: Upgrade (`storedVer = 1 -> codeVer = 2`) fails mid-migration -> auto-rollback to v1 snapshot + QUARANTINED!
        verStore.recordVersion("upgrading", 1)
        val realStorage = EncryptedPluginStorage(
            pluginId = "upgrading",
            filesRootDir = File(filesDir, "plugins/upgrading/files"),
            cacheRootDir = File(cacheDir, "plugins/upgrading"),
            streamingAeadProvider = { keyMgr.pluginStreamingAead("upgrading") },
        )
        realStorage.writeAtomic("state.txt", "CLEAN_V1_COMMITTED_STATE".encodeToByteArray())

        val backupMgr = BackupAndMigrationManager(
            filesDir = filesDir,
            cacheDir = cacheDir,
            envelopeKeyManager = keyMgr,
            dataVersionStore = verStore,
            openDatabaseProvider = { null },
        )

        val testCapProvider = object : PluginCapabilityProvider by InMemoryTestCapabilityProvider() {
            override fun storageFor(meta: PluginManifestMeta): PluginStorage = realStorage
        }

        val upgradeEntry = PluginIndexEntry(
            meta = testMeta("upgrading", dataVersion = 2),
            factory = {
                object : Plugin {
                    override val manifest = testMeta("upgrading", dataVersion = 2)
                    override fun register(registry: PluginRegistry) {
                        registry.registerScreen("main") {}
                    }
                    override suspend fun activate(context: PluginContext) = Unit
                    override suspend fun deactivate() = Unit
                }
            },
        )

        val upgradeMgr = PluginManager(
            entries = listOf(upgradeEntry),
            storedDataVersions = verStore.readVersionMap(),
            capabilityProvider = testCapProvider,
            pluginDispatcher = dispatcher,
            migrationCoordinator = { pid, fromVer, toVer, ctx ->
                executePluginMigrationWithRollback(
                    pluginId = pid,
                    fromVer = fromVer,
                    toVer = toVer,
                    context = ctx,
                    backupManager = backupMgr,
                    dataVersionStore = verStore,
                    migrationStep = { _, _, _, mCtx ->
                        // Partially corrupt/overwrite v1 file mid-migration, then crash!
                        mCtx.storage.writeAtomic("state.txt", "HALF_MIGRATED_BROKEN_V2".encodeToByteArray())
                        mCtx.storage.writeAtomic("v2_partial.txt", "ORPHAN_V2_FILE".encodeToByteArray())
                        throw IllegalStateException("Simulated SQL/data migration failure at v2")
                    },
                    closePluginHandles = {},
                )
            },
        )
        upgradeMgr.bootstrap()
        assertEquals(PluginState.REGISTERED, upgradeMgr.getState("upgrading"))

        // Trigger activation -> migration runs -> fails -> rolls back from PRE_MIGRATION hot snapshot -> QUARANTINED!
        val activated = upgradeMgr.activatePlugin("upgrading")
        assertFalse(activated)
        assertEquals(PluginState.QUARANTINED, upgradeMgr.getState("upgrading"))
        assertNotNull(upgradeMgr.snapshots.value.first().lastError)

        // Verify v1 file content and v1 version number were 100% restored from Pre-Migration Hot Snapshot!
        assertEquals("CLEAN_V1_COMMITTED_STATE", realStorage.readBytes("state.txt")?.decodeToString())
        assertNull(realStorage.readBytes("v2_partial.txt"))
        assertEquals(1, verStore.getRecordedVersion("upgrading"))
    }
}
