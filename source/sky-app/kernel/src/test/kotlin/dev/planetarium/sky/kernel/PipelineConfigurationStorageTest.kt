package dev.planetarium.sky.kernel

import dev.planetarium.sky.pluginapi.*
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PipelineConfigurationStorageTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun `configuration never overwrites unreadable ledger`() = runBlocking {
        val original = "{invalid"
        val file = File(temp.root, "wires.json").apply { writeText(original) }
        val broker = KernelPipelineBroker(PipelineWireStore(file), { true }, { null }, { _, _ -> null })
        val config = KernelPipelineConfiguration(broker) { emptyList() }
        val snapshot = (config.inspect() as PipelineConfigResult.Snapshot).value
        assertEquals(ConfigStoreState.READ_FAILED, snapshot.store)
        assertEquals(PipelineConfigResult.StoreUnavailable, config.create(PipelineWireDraft("", "x", "a", "y", "b")))
        assertEquals(original, file.readText())
    }

    @Test fun `configuration reports failed write without publishing candidate`() = runBlocking {
        val dir = temp.newFolder("wires")
        val file = File(dir, "wires.json")
        val broker = KernelPipelineBroker(PipelineWireStore(file), { true }, { null }, { _, _ -> null })
        val original = PipelineWire("existing", sourcePluginId = "x", sourcePortId = "a", targetPluginId = "y", targetPortId = "b")
        assertTrue(broker.upsertWire(original))
        val config = KernelPipelineConfiguration(broker) { emptyList() }
        assertTrue(dir.renameTo(File(temp.root, "backup")))
        assertTrue(dir.createNewFile())
        assertEquals(PipelineConfigResult.StoreUnavailable, config.setEnabled(original, false))
        val snapshot = (config.inspect() as PipelineConfigResult.Snapshot).value
        assertEquals(ConfigStoreState.WRITE_FAILED, snapshot.store)
        assertEquals(original, snapshot.wires.single())
        assertEquals(PipelineConfigResult.StoreUnavailable, config.delete(original))
        assertEquals(original, PipelineWireStore(File(temp.root, "backup/wires.json")).load().single())
    }
}
