package dev.planetarium.sky.kernel

import dev.planetarium.sky.pluginapi.BackgroundPolicy
import dev.planetarium.sky.pluginapi.HomeEntrySpec
import dev.planetarium.sky.pluginapi.InputPortSpec
import dev.planetarium.sky.pluginapi.OutputPortSpec
import dev.planetarium.sky.pluginapi.PipeDeliveryStatus
import dev.planetarium.sky.pluginapi.PipeValue
import dev.planetarium.sky.pluginapi.PipelineWire
import dev.planetarium.sky.pluginapi.Plugin
import dev.planetarium.sky.pluginapi.PluginContext
import dev.planetarium.sky.pluginapi.PluginIndexEntry
import dev.planetarium.sky.pluginapi.PluginManifestMeta
import dev.planetarium.sky.pluginapi.PluginRegistry
import dev.planetarium.sky.pluginapi.PluginRoute
import dev.planetarium.sky.pluginapi.PluginState
import dev.planetarium.sky.pluginapi.PortFieldSpec
import dev.planetarium.sky.pluginapi.PortFieldType
import dev.planetarium.sky.pluginapi.RouteResult
import dev.planetarium.sky.pluginapi.SkyDiagnosticService
import dev.planetarium.sky.pluginapi.getLong
import dev.planetarium.sky.pluginapi.getText
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class KernelOpennessPipelineAndUninstallTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun meta(
        id: String,
        defaultEnabled: Boolean = true,
    ) = PluginManifestMeta(
        id = id,
        displayName = "Module $id",
        packageName = "dev.planetarium.sky.plugin.$id",
        dataVersion = 1,
        sensitive = false,
        background = BackgroundPolicy.None,
        permissions = emptySet(),
        defaultEnabled = defaultEnabled,
    )

    @Test
    fun `default plugins start enabled while non-default start disabled and user overrides persist`() = runTest {
        val controlFile = File(tempFolder.newFolder(), "plugin_control_state.json")
        val controlStore = PluginControlStore(controlFile)

        val builtinEntry = PluginIndexEntry(
            meta = meta("builtin_ledger", defaultEnabled = true),
            factory = {
                object : Plugin {
                    override val manifest = meta("builtin_ledger", defaultEnabled = true)
                    override fun register(registry: PluginRegistry) = Unit
                    override suspend fun activate(context: PluginContext) = Unit
                    override suspend fun deactivate() = Unit
                }
            },
        )
        val optionalEntry = PluginIndexEntry(
            meta = meta("optional_focus", defaultEnabled = false),
            factory = {
                object : Plugin {
                    override val manifest = meta("optional_focus", defaultEnabled = false)
                    override fun register(registry: PluginRegistry) = Unit
                    override suspend fun activate(context: PluginContext) = Unit
                    override suspend fun deactivate() = Unit
                }
            },
        )
        val entries = listOf(builtinEntry, optionalEntry)

        // Boot 1: builtin_ledger -> REGISTERED, optional_focus -> DISABLED
        val boot1State = controlStore.loadAndInitializeDefaults(entries)
        val mgr1 = PluginManager(
            entries = entries,
            initialDisabledIds = boot1State.disabledIds,
            initialUninstalledIds = boot1State.uninstalledIds,
            initialInitializedIds = boot1State.initializedPluginIds,
            onControlStateChanged = { disabled, quarantined ->
                controlStore.save(disabledIds = disabled, quarantinedIds = quarantined)
            },
        )
        mgr1.bootstrap()
        assertEquals(PluginState.REGISTERED, mgr1.getState("builtin_ledger"))
        assertEquals(PluginState.DISABLED, mgr1.getState("optional_focus"))

        // User enables optional_focus manually -> must remain REGISTERED on Boot 2!
        mgr1.setPluginEnabled("optional_focus", true)
        assertEquals(PluginState.REGISTERED, mgr1.getState("optional_focus"))

        val boot2State = controlStore.loadAndInitializeDefaults(entries)
        val mgr2 = PluginManager(
            entries = entries,
            initialDisabledIds = boot2State.disabledIds,
            initialUninstalledIds = boot2State.uninstalledIds,
            initialInitializedIds = boot2State.initializedPluginIds,
        )
        mgr2.bootstrap()
        assertEquals(PluginState.REGISTERED, mgr2.getState("builtin_ledger"))
        assertEquals(PluginState.REGISTERED, mgr2.getState("optional_focus"))
    }

    @Test
    fun `built-in default plugin can be uninstalled with optional data wipe and cleanly reinstalled`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val controlFile = File(tempFolder.newFolder(), "plugin_control_state.json")
        val controlStore = PluginControlStore(controlFile)
        val capProvider = InMemoryTestCapabilityProvider()

        val builtinMeta = meta("variables_hub", defaultEnabled = true)
        val builtinEntry = PluginIndexEntry(
            meta = builtinMeta,
            factory = {
                object : Plugin {
                    override val manifest = builtinMeta
                    override fun register(registry: PluginRegistry) {
                        registry.registerHomeEntry(HomeEntrySpec(title = "变量中枢", routePath = "main"))
                        registry.registerScreen("main") {}
                    }
                    override suspend fun activate(context: PluginContext) {
                        val prev = context.kv.getLong("coins") ?: 0L
                        context.kv.putLong("coins", prev + 100L)
                        context.services.register(
                            SkyDiagnosticService::class,
                            object : SkyDiagnosticService {
                                override fun pingSummary(): String = "coins=${prev + 100L}"
                            },
                        )
                    }
                    override suspend fun deactivate() = Unit
                }
            },
        )

        var latestUninstalled = emptySet<String>()
        val mgr = PluginManager(
            entries = listOf(builtinEntry),
            capabilityProvider = capProvider,
            pluginDispatcher = dispatcher,
            onUninstalledIdsChanged = { latestUninstalled = it },
            onControlStateChanged = { disabled, quarantined ->
                controlStore.save(
                    disabledIds = disabled,
                    quarantinedIds = quarantined,
                    uninstalledIds = latestUninstalled,
                )
            },
        )
        mgr.bootstrap()
        assertTrue(mgr.activatePlugin("variables_hub"))
        assertEquals(100L, capProvider.kvFor(builtinMeta).getLong("coins"))
        assertNotNull(mgr.serviceLocator.find(SkyDiagnosticService::class))

        // 1. Uninstall WITHOUT wiping data -> detaches entries, services, routes, persists UNINSTALLED
        assertTrue(mgr.uninstallPlugin("variables_hub", wipeData = false))
        assertEquals(PluginState.UNINSTALLED, mgr.getState("variables_hub"))
        assertNull(mgr.serviceLocator.find(SkyDiagnosticService::class))
        assertTrue(mgr.snapshots.value.single().homeEntries.isEmpty())
        val blockedNav = mgr.router.navigate(PluginRoute("variables_hub", "main"))
        assertTrue(blockedNav is RouteResult.TargetUnavailable)
        assertEquals(PluginState.UNINSTALLED, (blockedNav as RouteResult.TargetUnavailable).state)
        assertTrue("variables_hub" in controlStore.load().uninstalledIds)

        // 2. Reinstall -> data preserved (100 + 100 = 200)
        assertTrue(mgr.reinstallPlugin("variables_hub"))
        assertEquals(PluginState.REGISTERED, mgr.getState("variables_hub"))
        assertEquals(1, mgr.snapshots.value.single().homeEntries.size)
        assertTrue(mgr.activatePlugin("variables_hub"))
        assertEquals(200L, capProvider.kvFor(builtinMeta).getLong("coins"))

        // 3. Uninstall WITH wipeData = true -> erases KV data, reinstall starts fresh (0 + 100 = 100)
        assertTrue(mgr.uninstallPlugin("variables_hub", wipeData = true))
        assertNull(capProvider.kvFor(builtinMeta).getLong("coins"))
        assertTrue(mgr.reinstallPlugin("variables_hub"))
        assertTrue(mgr.activatePlugin("variables_hub"))
        assertEquals(100L, capProvider.kvFor(builtinMeta).getLong("coins"))
    }

    @Test
    fun `pipeline ports have zero coupling by default and deliver isolated packets only when user wires them`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val wireFile = File(tempFolder.newFolder(), "pipeline_wires.json")
        val wireStore = PipelineWireStore(wireFile)

        var sourceCtx: PluginContext? = null
        val ledgerBalances = linkedMapOf<String, Long>()
        var forceLedgerThrow = false

        val timerMeta = meta("focus_timer", defaultEnabled = true)
        val timerEntry = PluginIndexEntry(
            meta = timerMeta,
            factory = {
                object : Plugin {
                    override val manifest = timerMeta
                    override fun register(registry: PluginRegistry) {
                        registry.registerOutputPort(
                            OutputPortSpec(
                                portId = "session_done",
                                displayName = "专注完成",
                                fields = listOf(PortFieldSpec("minutes", "分钟数", PortFieldType.INT)),
                            )
                        )
                    }
                    override suspend fun activate(context: PluginContext) {
                        sourceCtx = context
                    }
                    override suspend fun deactivate() {
                        sourceCtx = null
                    }
                }
            },
        )

        val ledgerMeta = meta("var_ledger", defaultEnabled = true)
        val ledgerEntry = PluginIndexEntry(
            meta = ledgerMeta,
            factory = {
                object : Plugin {
                    override val manifest = ledgerMeta
                    override fun register(registry: PluginRegistry) {
                        registry.registerInputPort(
                            InputPortSpec(
                                portId = "mutate_item",
                                displayName = "变更物品数量",
                                fields = listOf(
                                    PortFieldSpec("item_key", "物品标识", PortFieldType.TEXT, required = true),
                                    PortFieldSpec("delta", "变更值", PortFieldType.INT, required = true),
                                ),
                            )
                        ) { _, packet ->
                            if (forceLedgerThrow) {
                                throw IllegalStateException("Simulated downstream ledger failure")
                            }
                            val itemKey = packet.payload.getText("item_key") ?: "unknown"
                            val delta = packet.payload.getLong("delta") ?: 0L
                            val next = (ledgerBalances[itemKey] ?: 0L) + delta
                            ledgerBalances[itemKey] = next
                            mapOf("balance" to PipeValue.IntVal(next))
                        }
                    }
                    override suspend fun activate(context: PluginContext) = Unit
                    override suspend fun deactivate() = Unit
                }
            },
        )

        val mgr = PluginManager(
            entries = listOf(timerEntry, ledgerEntry),
            pipelineWireStore = wireStore,
            pluginDispatcher = dispatcher,
        )
        mgr.bootstrap()
        assertTrue(mgr.activatePlugin("focus_timer"))
        assertEquals(PluginState.REGISTERED, mgr.getState("var_ledger"))

        // 1. Default zero coupling: emitting with no user wire does NOT activate or touch var_ledger!
        assertFalse(sourceCtx!!.pipes.hasActiveWires("session_done"))
        val unwiredReceipts = sourceCtx!!.pipes.emit(
            portId = "session_done",
            payload = mapOf("minutes" to PipeValue.IntVal(25L)),
        )
        assertTrue(unwiredReceipts.isEmpty())
        assertEquals(PluginState.REGISTERED, mgr.getState("var_ledger"))
        assertTrue(ledgerBalances.isEmpty())

        // 2. User explicitly creates a wire mapping `minutes -> delta` + binding `item_key = "star_coin"`
        mgr.pipelineBroker.upsertWire(
            PipelineWire(
                wireId = "w1",
                name = "专注奖励金币",
                sourcePluginId = "focus_timer",
                sourcePortId = "session_done",
                targetPluginId = "var_ledger",
                targetPortId = "mutate_item",
                fieldMapping = mapOf("minutes" to "delta"),
                staticBindings = mapOf("item_key" to PipeValue.Text("star_coin")),
            )
        )
        assertTrue(sourceCtx!!.pipes.hasActiveWires("session_done"))
        assertEquals(1, wireStore.load().size)

        val wiredReceipts = sourceCtx!!.pipes.emit(
            portId = "session_done",
            payload = mapOf("minutes" to PipeValue.IntVal(25L)),
        )
        assertEquals(1, wiredReceipts.size)
        assertEquals(PipeDeliveryStatus.DELIVERED, wiredReceipts.single().status)
        assertEquals(25L, wiredReceipts.single().response.getLong("balance"))
        assertEquals(PluginState.ACTIVE, mgr.getState("var_ledger"))
        assertEquals(25L, ledgerBalances["star_coin"])

        // 3. Fault isolation: downstream exception NEVER crashes upstream emitter!
        forceLedgerThrow = true
        val errReceipts = sourceCtx!!.pipes.emit(
            portId = "session_done",
            payload = mapOf("minutes" to PipeValue.IntVal(10L)),
        )
        assertEquals(PipeDeliveryStatus.FAILED_TARGET_ERROR, errReceipts.single().status)
        assertEquals(PluginState.ACTIVE, mgr.getState("focus_timer"))
        forceLedgerThrow = false

        // 4. Uninstall isolation: uninstalling var_ledger cleanly skips the wire without breaking focus_timer
        assertTrue(mgr.uninstallPlugin("var_ledger", wipeData = false))
        val skippedReceipts = sourceCtx!!.pipes.emit(
            portId = "session_done",
            payload = mapOf("minutes" to PipeValue.IntVal(15L)),
        )
        assertEquals(PipeDeliveryStatus.SKIPPED_TARGET_UNAVAILABLE, skippedReceipts.single().status)
        assertEquals("w1", mgr.pipelineBroker.wires.value.single().wireId)
        assertEquals("w1", wireStore.load().single().wireId)

        // Wiping a plugin's private data is not consent to remove the user's connections.
        assertTrue(mgr.reinstallPlugin("var_ledger"))
        assertTrue(mgr.uninstallPlugin("var_ledger", wipeData = true))
        assertEquals("w1", mgr.pipelineBroker.wires.value.single().wireId)
        assertEquals("w1", wireStore.load().single().wireId)
        assertEquals(PipeDeliveryStatus.SKIPPED_TARGET_UNAVAILABLE,
            sourceCtx!!.pipes.emit("session_done", mapOf("minutes" to PipeValue.IntVal(1L))).single().status)
        assertTrue(mgr.reinstallPlugin("var_ledger"))
        assertEquals(PipeDeliveryStatus.DELIVERED,
            sourceCtx!!.pipes.emit("session_done", mapOf("minutes" to PipeValue.IntVal(1L))).single().status)
    }

    @Test
    fun `pipeline cycle guard stops mutual A to B to A loop at bounded hop depth`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        var pingHops = 0

        fun loopNode(id: String) = PluginIndexEntry(
            meta = meta(id),
            factory = {
                object : Plugin {
                    override val manifest = meta(id)
                    override fun register(registry: PluginRegistry) {
                        registry.registerOutputPort(OutputPortSpec("out", "Out"))
                        registry.registerInputPort(InputPortSpec("in", "In")) { ctx, _ ->
                            pingHops += 1
                            ctx.pipes.emit("out", emptyMap())
                            emptyMap()
                        }
                    }
                    override suspend fun activate(context: PluginContext) = Unit
                    override suspend fun deactivate() = Unit
                }
            },
        )

        val mgr = PluginManager(
            entries = listOf(loopNode("node_a"), loopNode("node_b")),
            pluginDispatcher = dispatcher,
        )
        mgr.bootstrap()
        mgr.pipelineBroker.upsertWire(
            PipelineWire(
                wireId = "a_to_b",
                sourcePluginId = "node_a",
                sourcePortId = "out",
                targetPluginId = "node_b",
                targetPortId = "in",
            )
        )
        mgr.pipelineBroker.upsertWire(
            PipelineWire(
                wireId = "b_to_a",
                sourcePluginId = "node_b",
                sourcePortId = "out",
                targetPluginId = "node_a",
                targetPortId = "in",
            )
        )

        assertTrue(mgr.activatePlugin("node_a"))
        val ctxA = mgr.getContextIfActive("node_a")!!
        val receipts = ctxA.pipes.emit("out", emptyMap())
        assertEquals(KernelPipelineBroker.MAX_PIPELINE_HOPS, pingHops)
        assertEquals(PipeDeliveryStatus.DELIVERED, receipts.single().status)
    }
}
