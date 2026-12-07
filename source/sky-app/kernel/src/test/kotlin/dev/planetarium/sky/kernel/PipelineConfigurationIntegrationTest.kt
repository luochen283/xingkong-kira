package dev.planetarium.sky.kernel

import dev.planetarium.sky.pluginapi.*
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class PipelineConfigurationIntegrationTest {
    private fun meta(id: String) = PluginManifestMeta(id, id, "dev.planetarium.sky.plugin.$id", 1, false, BackgroundPolicy.None, emptySet())

    @Test fun `only session bound tool can inspect edit and explicitly wire real declared ports`() = runBlocking {
        withTimeout(15000) {
            var toolCtx: PluginContext? = null
            var intruderCtx: PluginContext? = null
            var sourceCtx: PluginContext? = null
            val received = mutableListOf<Map<String, PipeValue>>()
            fun simple(id: String, onActivate: (PluginContext) -> Unit) = PluginIndexEntry(meta(id)) {
                object : Plugin {
                    override val manifest = meta(id)
                    override fun register(registry: PluginRegistry) = Unit
                    override suspend fun activate(context: PluginContext) = onActivate(context)
                    override suspend fun deactivate() = Unit
                }
            }
            val source = PluginIndexEntry(meta("focus")) {
                object : Plugin {
                    override val manifest = meta("focus")
                    override fun register(registry: PluginRegistry) {
                        registry.registerOutputPort(OutputPortSpec("done", "完成", fields = listOf(PortFieldSpec("minutes", "分钟", PortFieldType.INT))))
                    }
                    override suspend fun activate(context: PluginContext) { sourceCtx = context }
                    override suspend fun deactivate() = Unit
                }
            }
            val target = PluginIndexEntry(meta("ledger")) {
                object : Plugin {
                    override val manifest = meta("ledger")
                    override fun register(registry: PluginRegistry) {
                        registry.registerInputPort(InputPortSpec("add", "增加", fields = listOf(
                            PortFieldSpec("delta", "数量", PortFieldType.INT, required = true),
                            PortFieldSpec("note", "说明", PortFieldType.TEXT, required = true),
                        ))) { _, packet -> received.add(packet.payload); emptyMap() }
                    }
                    override suspend fun activate(context: PluginContext) = Unit
                    override suspend fun deactivate() = Unit
                }
            }
            val manager = PluginManager(entries = listOf(source, target,
                simple("connections") { toolCtx = it }, simple("intruder") { intruderCtx = it }))
            manager.bootstrap()
            assertTrue(manager.activatePlugin("focus"))
            assertTrue(manager.activatePlugin("connections"))
            assertTrue(manager.activatePlugin("intruder"))
            assertNull(intruderCtx!!.services.find(PipelineConfiguration::class))
            assertNull(manager.serviceLocator.find(PipelineConfiguration::class))
            val unauthorized = object : PipelineConfiguration {
                override suspend fun inspect() = PipelineConfigResult.Unavailable
                override suspend fun create(draft: PipelineWireDraft) = PipelineConfigResult.Unavailable
                override suspend fun replace(expected: PipelineWire, draft: PipelineWireDraft) = PipelineConfigResult.Unavailable
                override suspend fun setEnabled(expected: PipelineWire, enabled: Boolean) = PipelineConfigResult.Unavailable
                override suspend fun delete(expected: PipelineWire) = PipelineConfigResult.Unavailable
            }
            try { intruderCtx!!.services.register(PipelineConfiguration::class, unauthorized); fail("register must be forbidden") }
            catch (_: IllegalStateException) { }
            val service = checkNotNull(toolCtx!!.services.find(PipelineConfiguration::class))
            val snapshot = (service.inspect() as PipelineConfigResult.Snapshot).value
            assertTrue(snapshot.outputs.any { it.pluginId == "focus" && it.spec.portId == "done" })
            assertTrue(snapshot.inputs.any { it.pluginId == "ledger" && it.spec.portId == "add" })
            assertTrue(sourceCtx!!.pipes.emit("done", mapOf("minutes" to PipeValue.IntVal(25))).isEmpty())
            val draft = PipelineWireDraft("专注记录", "focus", "done", "ledger", "add",
                mapOf("minutes" to "delta"), mapOf("note" to PipeValue.Text("手动连接")))
            assertTrue(service.create(draft.copy(staticBindings = emptyMap())) is PipelineConfigResult.Invalid)
            assertTrue(service.create(draft.copy(fieldMapping = mapOf("minutes" to "note"))) is PipelineConfigResult.Invalid)
            assertTrue(service.create(draft.copy(staticBindings = mapOf("note" to PipeValue.IntVal(3)))) is PipelineConfigResult.Invalid)
            val created = (service.create(draft) as PipelineConfigResult.Saved).wire
            assertEquals(PipeDeliveryStatus.DELIVERED, sourceCtx!!.pipes.emit("done", mapOf("minutes" to PipeValue.IntVal(25))).single().status)
            assertEquals(PipeValue.IntVal(25), received.single()["delta"])
            assertEquals(PipeValue.Text("手动连接"), received.single()["note"])
            val edited = (service.replace(created, draft.copy(name = "新名称", enabled = false)) as PipelineConfigResult.Saved).wire
            assertEquals(PipelineConfigResult.Conflict, service.delete(created))
            assertEquals(PipeDeliveryStatus.SKIPPED_WIRE_DISABLED, sourceCtx!!.pipes.emit("done").single().status)
            val enabled = (service.setEnabled(edited, true) as PipelineConfigResult.Saved).wire
            assertTrue(manager.uninstallPlugin("ledger", wipeData = true))
            val missing = (service.inspect() as PipelineConfigResult.Snapshot).value
            assertEquals(enabled, missing.wires.single())
            assertFalse(missing.inputs.any { it.pluginId == "ledger" })
            assertTrue(service.replace(enabled, draft) is PipelineConfigResult.Invalid)
            assertEquals(PipelineConfigResult.Deleted, service.delete(enabled))
            assertTrue(manager.deactivatePlugin("connections"))
            assertEquals(PipelineConfigResult.Unavailable, service.inspect())
            assertNull(toolCtx!!.services.find(PipelineConfiguration::class))
            assertTrue(manager.activatePlugin("connections"))
            val replacement = checkNotNull(toolCtx!!.services.find(PipelineConfiguration::class))
            assertTrue(replacement.inspect() is PipelineConfigResult.Snapshot)
            manager.setPluginEnabled("connections", false)
            assertEquals(PipelineConfigResult.Unavailable, replacement.inspect())
            assertEquals(PipelineConfigResult.Unavailable, service.inspect())
        }
    }
}
