package dev.planetarium.sky.kernel

import dev.planetarium.sky.pluginapi.PipeDeliveryStatus
import dev.planetarium.sky.pluginapi.PipeValue
import dev.planetarium.sky.pluginapi.PipelineWire
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PipelineWireStoreSafetyTest {
    @get:Rule val temp = TemporaryFolder()

    private fun broker(file: File) = KernelPipelineBroker(
        wireStore = PipelineWireStore(file),
        isTargetEligible = { true },
        ensureTargetActivated = { null },
        resolveInputHandler = { _, _ -> null },
    )
    private fun wire(id: String = "w1") = PipelineWire(
        wireId = id, sourcePluginId = "focus", sourcePortId = "out",
        targetPluginId = "ledger", targetPortId = "in",
    )

    @Test fun `unreadable newer or malformed ledger is not overwritten`() {
        val documents = listOf(
            "not json",
            """{"formatVersion":2,"wires":[]}""",
            """{"formatVersion":1,"wires":[],"future_setting":true}""",
            """{"formatVersion":1,"wires":[{"wireId":"w1","sourcePluginId":"focus","sourcePortId":"out","targetPluginId":"ledger","targetPortId":"in","staticBindings":{"amount":{"kind":"int","raw":"bad"}}}]}""",
            """{"formatVersion":1,"wires":[{"wireId":"w1","sourcePluginId":"focus","sourcePortId":"out","targetPluginId":"ledger","targetPortId":"in"},{"wireId":"w1","sourcePluginId":"focus","sourcePortId":"out","targetPluginId":"ledger","targetPortId":"in"}]}""",
        )
        documents.forEachIndexed { index, document ->
            val file = File(temp.root, "ledger-$index.json").apply { writeText(document) }
            val engine = broker(file)
            assertEquals(PipelineStoreStatus.READ_FAILED, engine.storageStatus.value)
            assertTrue(engine.wires.value.isEmpty())
            assertFalse(engine.upsertWire(wire("new")))
            assertEquals(document, file.readText())
            assertEquals(PipelineStoreStatus.READ_FAILED, engine.storageStatus.value)
        }
    }

    @Test fun `failed save does not publish candidate and pauses subsequent delivery and writes`() = runBlocking {
        val parent = temp.newFolder("current")
        val file = File(parent, "wires.json")
        val engine = broker(file)
        assertTrue(engine.upsertWire(wire()))
        val committed = file.readText()
        val backup = File(temp.root, "saved")
        assertTrue(parent.renameTo(backup))
        assertTrue(parent.createNewFile()) // Reproduce a failed atomic write without deleting saved data.
        assertFalse(engine.setWireEnabled("w1", false))
        assertEquals(PipelineStoreStatus.WRITE_FAILED, engine.storageStatus.value)
        assertTrue(engine.wires.value.single().enabled)
        assertEquals(committed, File(backup, "wires.json").readText())
        assertFalse(engine.upsertWire(wire("w2")))
        assertEquals(1, engine.wires.value.size)
        assertFalse(engine.scopedEndpoint("focus").hasActiveWires("out"))
        val receipt = engine.dispatchFromPort("focus", "out", emptyMap()).single()
        assertEquals(PipeDeliveryStatus.SKIPPED_STORE_UNAVAILABLE, receipt.status)
    }

    @Test fun `saved mappings are isolated from caller mutable collections`() {
        val file = File(temp.root, "wires.json")
        val engine = broker(file)
        val mapping = linkedMapOf("source" to "target")
        val bindings = linkedMapOf<String, PipeValue>("amount" to PipeValue.IntVal(1))
        assertTrue(engine.upsertWire(wire().copy(fieldMapping = mapping, staticBindings = bindings)))
        mapping["source"] = "tampered"
        bindings["amount"] = PipeValue.IntVal(999)
        assertEquals("target", engine.wires.value.single().fieldMapping["source"])
        assertEquals(PipeValue.IntVal(1), engine.wires.value.single().staticBindings["amount"])
        assertEquals("target", PipelineWireStore(file).load().single().fieldMapping["source"])
    }
}
