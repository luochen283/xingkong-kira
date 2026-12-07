package dev.planetarium.sky

import dev.planetarium.sky.kernel.InMemoryTestCapabilityProvider
import dev.planetarium.sky.kernel.PluginCapabilityProvider
import dev.planetarium.sky.kernel.PluginManager
import dev.planetarium.sky.plugin.variables.VariablesPlugin
import dev.planetarium.sky.pluginapi.BackgroundPolicy
import dev.planetarium.sky.pluginapi.PipeDeliveryStatus
import dev.planetarium.sky.pluginapi.PipelineWire
import dev.planetarium.sky.pluginapi.Plugin
import dev.planetarium.sky.pluginapi.PluginContext
import dev.planetarium.sky.pluginapi.PluginDatabase
import dev.planetarium.sky.pluginapi.PluginIndexEntry
import dev.planetarium.sky.pluginapi.PluginManifestMeta
import dev.planetarium.sky.pluginapi.PluginRegistry
import dev.planetarium.sky.pluginapi.VariableAction
import dev.planetarium.sky.pluginapi.VariableBatchResult
import dev.planetarium.sky.pluginapi.VariableFailure
import dev.planetarium.sky.pluginapi.VariableResult
import dev.planetarium.sky.pluginapi.VariableValue
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

/** Real plugin + real kernel in a JVM harness; the database is still a transaction simulator. */
class M2VariablePluginIntegrationTest {
    private fun callerMeta() = PluginManifestMeta("focus", "focus", "dev.planetarium.sky.plugin.focus", 1, false, BackgroundPolicy.None, emptySet())
    private fun provider(database: PluginDatabase): PluginCapabilityProvider {
        val others = InMemoryTestCapabilityProvider()
        return object : PluginCapabilityProvider by others {
            override fun databaseFor(meta: PluginManifestMeta): PluginDatabase =
                if (meta.id == "variables") database else others.databaseFor(meta)
        }
    }
    private fun entries(onContext: (PluginContext) -> Unit): List<PluginIndexEntry> {
        val variables = VariablesPlugin().manifest
        return listOf(
            PluginIndexEntry(variables) { VariablesPlugin() },
            PluginIndexEntry(callerMeta()) {
                object : Plugin {
                    override val manifest = callerMeta()
                    override fun register(registry: PluginRegistry) = Unit
                    override suspend fun activate(context: PluginContext) { onContext(context) }
                    override suspend fun deactivate() = Unit
                }
            },
        )
    }

    @Test fun `headless provider starts empty persists and reloads through real kernel gateway`() = runTest {
        val db = DiagnosticMemoryDatabase()
        var ctx: PluginContext? = null
        fun manager() = PluginManager(entries = entries { ctx = it }, capabilityProvider = provider(db))
        val first = manager()
        first.bootstrap()
        val snapshot = first.snapshots.value.single { it.meta.id == "variables" }
        assertEquals("变量服务", snapshot.meta.displayName)
        assertTrue(snapshot.homeEntries.isEmpty())
        assertTrue(snapshot.registeredRoutes.isEmpty())
        assertTrue(snapshot.inputPorts.isEmpty())
        assertTrue(snapshot.outputPorts.isEmpty())
        assertTrue(first.activatePlugin("focus"))
        val client = ctx!!.services.findVariableService()!!
        assertEquals(VariableResult.Rejected(VariableFailure.UNREGISTERED), client.read("focus.counter"))
        assertEquals(VariableResult.Rejected(VariableFailure.UNREGISTERED), client.dispatch(VariableAction.Add("focus.counter", VariableValue.Whole(1))))
        assertTrue(client.dispatch(VariableAction.Register("focus.counter", VariableValue.Whole(5))) is VariableResult.Success)
        assertTrue(client.dispatch(VariableAction.Add("focus.counter", VariableValue.Whole(2))) is VariableResult.Success)
        assertEquals(VariableResult.Rejected(VariableFailure.REGISTRATION_CONFLICT), client.dispatch(VariableAction.Register("focus.counter", VariableValue.Text("bad"))))
        assertEquals(VariableResult.Rejected(VariableFailure.FORBIDDEN), client.read("other.counter"))
        assertTrue(first.deactivatePlugin("variables"))
        assertEquals(VariableResult.Unavailable, client.read("focus.counter"))
        assertTrue(first.deactivatePlugin("focus"))

        // A new manager/plugin/coordinator uses the same simulated durable database.
        val restored = manager()
        restored.bootstrap()
        assertTrue(restored.activatePlugin("focus"))
        val value = (ctx!!.services.findVariableService()!!.read("focus.counter") as VariableResult.Success).record.value
        assertEquals(VariableValue.Whole(7), value)
    }

    @Test fun `batch API is caller scoped and recovers a coherent snapshot`() = runTest {
        val db = DiagnosticMemoryDatabase()
        var ctx: PluginContext? = null
        val manager = PluginManager(entries = entries { ctx = it }, capabilityProvider = provider(db))
        manager.bootstrap()
        assertTrue(manager.activatePlugin("focus"))
        val service = ctx!!.services.findVariableService()!!
        val registered = service.dispatchBatch(listOf(
            VariableAction.Register("focus.a", VariableValue.Whole(1)),
            VariableAction.Register("focus.b", VariableValue.Whole(2)),
        )) as VariableBatchResult.Success
        assertEquals(registered.records.getValue("focus.a").revision, registered.records.getValue("focus.b").revision)
        assertEquals(VariableBatchResult.Rejected(VariableFailure.FORBIDDEN, 1), service.dispatchBatch(listOf(
            VariableAction.Add("focus.a", VariableValue.Whole(1)),
            VariableAction.Register("other.b", VariableValue.Whole(3)),
        )))
        assertTrue(manager.deactivatePlugin("variables"))
        assertEquals(VariableBatchResult.Unavailable, service.readSnapshot(listOf("focus.a", "focus.b")))
        val reloaded = ctx!!.services.findVariableService()!!
        val snapshot = reloaded.readSnapshot(listOf("focus.a", "focus.b")) as VariableBatchResult.Success
        assertEquals(VariableValue.Whole(1), snapshot.records.getValue("focus.a").value)
        assertEquals(VariableValue.Whole(2), snapshot.records.getValue("focus.b").value)
        assertEquals(registered.revision, snapshot.revision)
    }

    @Test fun `failed commit revokes reads until provider is reloaded`() = runTest {
        val db = DiagnosticMemoryDatabase()
        var ctx: PluginContext? = null
        val manager = PluginManager(entries = entries { ctx = it }, capabilityProvider = provider(db))
        manager.bootstrap()
        assertTrue(manager.activatePlugin("focus"))
        val service = ctx!!.services.findVariableService()!!
        assertTrue(service.dispatch(VariableAction.Register("focus.counter", VariableValue.Whole(5))) is VariableResult.Success)
        db.fail = true
        assertEquals(VariableResult.Unavailable, service.dispatch(VariableAction.Add("focus.counter", VariableValue.Whole(1))))
        assertEquals(VariableResult.Unavailable, service.read("focus.counter"))
        assertTrue(manager.deactivatePlugin("variables"))
        db.fail = false
        val restored = ctx!!.services.findVariableService()!!
        assertEquals(VariableValue.Whole(5), (restored.read("focus.counter") as VariableResult.Success).record.value)
        assertEquals(VariableResult.Unavailable, service.read("focus.counter"))
    }

    @Test fun `device M2 diagnostic runs twice through the actual plugin and gateway`() = runTest {
        val db = DiagnosticMemoryDatabase()
        var ctx: PluginContext? = null
        val manager = PluginManager(entries = entries { ctx = it }, capabilityProvider = provider(db))
        manager.bootstrap()
        assertTrue(manager.activatePlugin("focus"))
        val first = M2DiagnosticRunner.run(ctx!!)
        assertTrue(first, first.contains("上次保存数值：首次运行（未注册）"))
        assertTrue(first, first.contains("结果：全部通过"))
        assertTrue(manager.deactivatePlugin("variables"))
        val second = M2DiagnosticRunner.run(ctx!!)
        assertTrue(second, second.contains("上次保存数值：16"))
        assertTrue(second, second.contains("结果：全部通过"))
    }

    @Test fun `legacy target wire is retained but missing input is not delivered`() = runTest {
        val db = DiagnosticMemoryDatabase()
        val manager = PluginManager(entries = entries {}, capabilityProvider = provider(db), storedDataVersions = mapOf("variables" to 1))
        manager.bootstrap()
        val oldWire = PipelineWire("legacy", sourcePluginId = "focus", sourcePortId = "tick", targetPluginId = "variables", targetPortId = "apply_delta")
        manager.pipelineBroker.upsertWire(oldWire)
        val result = manager.pipelineBroker.dispatchFromPort("focus", "tick", emptyMap())
        assertEquals(PipeDeliveryStatus.SKIPPED_TARGET_UNAVAILABLE, result.single().status)
        assertEquals(oldWire, manager.pipelineBroker.wires.value.single())
    }
}
