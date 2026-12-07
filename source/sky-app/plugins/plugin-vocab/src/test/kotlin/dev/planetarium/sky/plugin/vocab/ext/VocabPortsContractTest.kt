package dev.planetarium.sky.plugin.vocab.ext

import dev.planetarium.sky.pluginapi.PluginPipeProtocols
import dev.planetarium.sky.pluginapi.PortFieldType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 协议契约：`pronounce_out` 使用 `sky.audio.play.v1` 协议与 `PipeValue.BlobRef` 零堆拷贝加密句柄，
 * 与系统默认音频接收端（`isDefaultSystemSink = true`）及手动连线均零映射兼容。
 */
class VocabPortsContractTest {

    @Test
    fun `pronounce_out exposes sky audio play v1 blob fields`() {
        assertEquals(PluginPipeProtocols.AUDIO_PLAY_V1, VocabPorts.PRONOUNCE_OUT.protocolId)
        val keys = VocabPorts.PRONOUNCE_OUT.fields.map { it.key }.toSet()
        assertEquals(setOf("clip", "label", "priority", "tag"), keys)
    }

    @Test
    fun `clip blob ref is required`() {
        val clipField = VocabPorts.PRONOUNCE_OUT.fields.first { it.key == "clip" }
        assertTrue(clipField.required)
        assertEquals(PortFieldType.BLOB_REF, clipField.type)
    }

    @Test
    fun `pronounce_out is an output port`() {
        assertTrue(VocabPorts.OUTPUTS.any { it.portId == "pronounce_out" })
        assertEquals("pronounce_out", VocabPorts.PRONOUNCE_OUT.portId)
    }
}
