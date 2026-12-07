package dev.planetarium.sky

import com.google.crypto.tink.Aead
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.aead.PredefinedAeadParameters
import dev.planetarium.sky.capabilities.security.EnvelopeKeyManager
import dev.planetarium.sky.capabilities.security.KeystoreHealthState
import dev.planetarium.sky.capabilities.security.MasterKeyBackend
import dev.planetarium.sky.capabilities.security.MasterKeyHandle
import dev.planetarium.sky.capabilities.security.MasterKeyProvider
import dev.planetarium.sky.generated.PluginIndex
import dev.planetarium.sky.kernel.PluginControlStore
import dev.planetarium.sky.kernel.PluginManager
import dev.planetarium.sky.kernel.SkyStartupCrashShield
import dev.planetarium.sky.kernel.StartupCrashReport
import dev.planetarium.sky.pluginapi.PluginState
import dev.planetarium.sky.shell.BridgeKernelSnapshotDto
import dev.planetarium.sky.shell.encodeKernelSnapshotJson
import dev.planetarium.sky.shell.shellJson
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicInteger

class ColdStartBridgeAndCrashShieldTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    /**
     * Direct regression test for `[BUG-P0-01]`:
     * Exercises the exact cold-start `PluginIndex` -> `PluginManager.bootstrap()` ->
     * `encodeKernelSnapshotJson(snapshots)` path that previously threw `SerializationException`
     * on Frame 1 of `PlanetariumWebShell` when `:app` lacked `kotlin.serialization`.
     */
    @Test
    fun `coldStartKernelSnapshotsEncodeToBridgeJsonWithGeneratedSerializers`() {
        val manager = PluginManager(
            entries = PluginIndex.entries,
            safeMode = false,
        )
        manager.bootstrap()

        val rawJson = encodeKernelSnapshotJson(manager.snapshots.value, renderQualityMode = "ultra")
        val decoded = shellJson.decodeFromString(BridgeKernelSnapshotDto.serializer(), rawJson)

        // 校验当前内核里程碑已升级至 M6，仅保留最小示例模板 sample 且零首页侵占
        assertEquals("M6", decoded.milestone)
        assertEquals("ultra", decoded.renderQualityMode)
        assertTrue("Expected sample plugin in bridge payload", decoded.plugins.any { it.id == "sample" })
        assertFalse("Pomodoro plugin must not be bundled", decoded.plugins.any { it.id == "pomodoro" })
        assertFalse("M4 lab test plugin must not be bundled", decoded.plugins.any { it.id == "asset_lab" })
        val sampleDto = decoded.plugins.first { it.id == "sample" }
        assertEquals("REGISTERED", sampleDto.state)
        assertTrue(
            "SamplePlugin must omit homeEntries so the main Planetarium ticket stays pure",
            sampleDto.homeEntries.isEmpty(),
        )

        // 校验新增的极致清晰档（extreme）通过桥接快照序列化不丢失
        val decodedExtreme = shellJson.decodeFromString(
            BridgeKernelSnapshotDto.serializer(),
            encodeKernelSnapshotJson(manager.snapshots.value, renderQualityMode = "extreme"),
        )
        assertEquals("extreme", decodedExtreme.renderQualityMode)

        // Also verify BridgeHomeEntryDto serializer works when a real user plugin declares homeEntries
        val withHomeSnap = manager.snapshots.value.map { snap ->
            snap.copy(
                homeEntries = listOf(
                    dev.planetarium.sky.pluginapi.HomeEntrySpec(
                        title = "Demo",
                        subtitle = "SUB",
                        routePath = "main",
                        badgeCode = "M3",
                    )
                )
            )
        }
        val decodedWithHome = shellJson.decodeFromString(
            BridgeKernelSnapshotDto.serializer(),
            encodeKernelSnapshotJson(withHomeSnap, renderQualityMode = "fluent"),
        )
        assertEquals("fluent", decodedWithHome.renderQualityMode)
        assertEquals("M3", decodedWithHome.plugins.first().homeEntries.first().badgeCode)
    }

    @Test
    fun `bridge reports a pending stop as unavailable with a clear reason`() {
        val manager = PluginManager(entries = PluginIndex.entries)
        manager.bootstrap()
        val pending = manager.snapshots.value.map {
            if (it.meta.id == "sample") it.copy(state = PluginState.ACTIVE, isStopping = true) else it
        }
        val decoded = shellJson.decodeFromString(
            BridgeKernelSnapshotDto.serializer(), encodeKernelSnapshotJson(pending),
        )
        val sample = decoded.plugins.first { it.id == "sample" }
        assertEquals("DATA_LOCKED", sample.state)
        assertEquals("正在停止，等待当前任务结束", sample.diagnosticReason)
    }

    /**
     * Regression test for `[BUG-P1-03]`:
     * Disabling a plugin inside Safe Mode (`instantiatedPluginCount == 0`) must persist via
     * `PluginControlStore` so exiting Safe Mode or restarting keeps the plugin `DISABLED`.
     */
    @Test
    fun `safeModePluginDisablePersistsAcrossSafeModeExitAndRestart`() = runTest {
        val controlFile = File(tempFolder.newFolder("kernel"), "plugin_control_state.json")
        val store = PluginControlStore(controlFile)

        // 1. Boot in Safe Mode (`safeMode = true`) -> zero plugin instantiation
        val safeManager = PluginManager(
            entries = PluginIndex.entries,
            safeMode = true,
            onControlStateChanged = { disabled, quarantined ->
                store.save(disabled, quarantined)
            },
        )
        safeManager.bootstrap()
        assertEquals(0, safeManager.instantiatedPluginCount)

        // 2. Disable `sample` while in Safe Mode
        safeManager.setPluginEnabled("sample", false)
        assertEquals(PluginState.DISABLED, safeManager.getState("sample"))
        assertEquals(0, safeManager.instantiatedPluginCount)

        // 3. Exit Safe Mode -> reload persisted control state into normal PluginManager
        val persisted = store.load()
        assertTrue("sample" in persisted.disabledIds)

        val normalManager = PluginManager(
            entries = PluginIndex.entries,
            safeMode = false,
            initialDisabledIds = persisted.disabledIds,
            initialQuarantinedIds = persisted.quarantinedIds,
            onControlStateChanged = { disabled, quarantined ->
                store.save(disabled, quarantined)
            },
        )
        normalManager.bootstrap()
        assertEquals(PluginState.DISABLED, normalManager.getState("sample"))

        // 4. Re-enable in normal mode -> persists cleared disabledIds
        normalManager.setPluginEnabled("sample", true)
        assertTrue(store.load().disabledIds.isEmpty())
    }

    /**
     * Regression test for `[ARCH-P1-08]`:
     * `SkyStartupCrashShield` records stage attribution and scrubs sensitive tokens/phones.
     */
    @Test
    fun `startupCrashShieldPersistsStageAndRedactsSensitiveTokens`() {
        val logDir = tempFolder.newFolder("logs")
        val syntheticBearer = "Bearer " + "tokA9".repeat(5)
        val syntheticPhone = "138" + "12345678"
        val crash = IllegalStateException("Crash at $syntheticBearer user=$syntheticPhone")

        val report = SkyStartupCrashShield.recordUncaughtCrashForTest(
            logDir = logDir,
            consecutiveFailures = 2,
            stage = "COMPOSE_SET_CONTENT",
            throwable = crash,
        )

        val crashFile = File(logDir, "last_startup_crash.json")
        assertTrue(crashFile.isFile)
        val onDisk = crashFile.readText(StandardCharsets.UTF_8)
        assertFalse("Raw bearer token must never hit disk", onDisk.contains("tokA9"))
        assertFalse("Raw phone number must never hit disk", onDisk.contains(syntheticPhone))

        val parsed = shellJson.decodeFromString(StartupCrashReport.serializer(), onDisk)
        assertEquals("COMPOSE_SET_CONTENT", parsed.lastStage)
        assertEquals(2, parsed.consecutiveFailures)
        assertTrue(report.toPlainReportText().contains("[REDACTED:"))
    }

    /**
     * Regression test for `[OPT-P1-02]`:
     * Repeated `initializeAndVerify(forceRecheck = false)` calls on cold start must perform
     * strictly ONE Keystore check once verified healthy.
     */
    @Test
    fun `envelopeKeyManagerFastPathSkipsRedundantKeystoreVerification`() {
        AeadConfig.register()
        val rawAead = KeysetHandle.generateNew(PredefinedAeadParameters.AES256_GCM)
            .getPrimitive(Aead::class.java)
        val keystoreCalls = AtomicInteger(0)
        var created = false

        val fakeProvider = object : MasterKeyProvider {
            override fun hasExistingMasterKey(): Boolean {
                keystoreCalls.incrementAndGet()
                return created
            }

            override fun loadExistingMasterKey(): MasterKeyHandle {
                keystoreCalls.incrementAndGet()
                return object : MasterKeyHandle {
                    override val backend = MasterKeyBackend.JVM_TEST
                    override val aead = rawAead
                }
            }

            override fun createNewMasterKey(): MasterKeyHandle {
                keystoreCalls.incrementAndGet()
                created = true
                return object : MasterKeyHandle {
                    override val backend = MasterKeyBackend.JVM_TEST
                    override val aead = rawAead
                }
            }
        }

        val filesDir = tempFolder.newFolder("files")
        val manager = EnvelopeKeyManager(
            filesDir = filesDir,
            masterKeyProvider = fakeProvider,
        )

        val h1 = manager.initializeAndVerify(forceRecheck = false)
        assertTrue(h1 is KeystoreHealthState.Healthy)
        val callsAfterFirstBoot = keystoreCalls.get()
        assertEquals(2, callsAfterFirstBoot) // 1 hasExisting + 1 createNew

        // Subsequent calls during Activity.onCreate / recomposition must incur ZERO Keystore calls!
        val h2 = manager.initializeAndVerify(forceRecheck = false)
        val h3 = manager.initializeAndVerify(forceRecheck = false)
        assertTrue(h2 is KeystoreHealthState.Healthy)
        assertTrue(h3 is KeystoreHealthState.Healthy)
        assertEquals(callsAfterFirstBoot, keystoreCalls.get())
    }

    /**
     * 验证副券插件多入口分流声明（`MAIN_TICKET` 主票 vs `SUB_TICKET` 联票）与壳层动作惰性激活分发。
     */
    @Test
    fun `pluginHomeEntriesSplitMainTicketVsSubTicketAndDispatchShellActionLazily`() = runTest {
        val fakeMeta = dev.planetarium.sky.pluginapi.PluginManifestMeta(
            id = "demo_split",
            packageName = "dev.planetarium.sky.plugin.demo_split",
            displayName = "分流测试模块",
            dataVersion = 1,
            sensitive = false,
            background = dev.planetarium.sky.pluginapi.BackgroundPolicy.None,
            permissions = emptySet(),
        )
        val fakeEntry = dev.planetarium.sky.pluginapi.PluginIndexEntry(
            meta = fakeMeta,
            factory = {
                object : dev.planetarium.sky.pluginapi.Plugin {
                    override val manifest = fakeMeta
                    override fun register(registry: dev.planetarium.sky.pluginapi.PluginRegistry) {
                        registry.registerHomeEntry(
                            dev.planetarium.sky.pluginapi.HomeEntrySpec(
                                title = "交互服务",
                                subtitle = "回到主票承载",
                                routePath = "service",
                                badgeCode = "主票",
                                target = dev.planetarium.sky.pluginapi.PluginSurfaceTarget.MAIN_TICKET,
                            ),
                        )
                        registry.registerHomeEntry(
                            dev.planetarium.sky.pluginapi.HomeEntrySpec(
                                title = "功能页面",
                                subtitle = "前往联票承载",
                                routePath = "panel",
                                badgeCode = "联票",
                                target = dev.planetarium.sky.pluginapi.PluginSurfaceTarget.SUB_TICKET,
                            ),
                        )
                    }

                    override suspend fun activate(context: dev.planetarium.sky.pluginapi.PluginContext) = Unit

                    override suspend fun deactivate() = Unit

                    override suspend fun handleShellAction(
                        action: String,
                        payloadJson: String,
                        context: dev.planetarium.sky.pluginapi.PluginContext,
                    ): String = """{"ack":"$action"}"""
                }
            },
        )

        val manager = PluginManager(
            entries = listOf(fakeEntry),
            safeMode = false,
        )
        manager.bootstrap()

        val rawJson = encodeKernelSnapshotJson(manager.snapshots.value, renderQualityMode = "ultra")
        val decoded = shellJson.decodeFromString(BridgeKernelSnapshotDto.serializer(), rawJson)
        val dto = decoded.plugins.single()
        assertEquals("REGISTERED", dto.state)
        assertEquals("MAIN_TICKET", dto.homeEntries[0].target)
        assertEquals("SUB_TICKET", dto.homeEntries[1].target)

        val resp = manager.dispatchPluginShellAction("demo_split", "PING", "{}")
        assertEquals("""{"ack":"PING"}""", resp)
        assertEquals(PluginState.ACTIVE, manager.getState("demo_split"))

        // Uninstalling a plugin must completely hide it from the Planetarium shell snapshot JSON
        assertTrue(manager.uninstallPlugin("demo_split", wipeData = false))
        val afterUninstallJson = encodeKernelSnapshotJson(manager.snapshots.value, renderQualityMode = "ultra")
        val afterDecoded = shellJson.decodeFromString(BridgeKernelSnapshotDto.serializer(), afterUninstallJson)
        assertTrue(afterDecoded.plugins.isEmpty())
    }
}
