package dev.planetarium.sky.kernel

import dev.planetarium.sky.pluginapi.BackgroundPolicy
import dev.planetarium.sky.pluginapi.InputPortSpec
import dev.planetarium.sky.pluginapi.OutputPortSpec
import dev.planetarium.sky.pluginapi.PipeChannelKind
import dev.planetarium.sky.pluginapi.PipeDeliveryStatus
import dev.planetarium.sky.pluginapi.PipeValue
import dev.planetarium.sky.pluginapi.PipelineWire
import dev.planetarium.sky.pluginapi.Plugin
import dev.planetarium.sky.pluginapi.PluginContext
import dev.planetarium.sky.pluginapi.PluginIndexEntry
import dev.planetarium.sky.pluginapi.PluginManifestMeta
import dev.planetarium.sky.pluginapi.PluginPipeProtocols
import dev.planetarium.sky.pluginapi.PluginRegistry
import dev.planetarium.sky.pluginapi.PortFieldSpec
import dev.planetarium.sky.pluginapi.PortFieldType
import dev.planetarium.sky.pluginapi.getBlobRef
import dev.planetarium.sky.pluginapi.getText
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EventPipeV2AndBlobBrokerTest {

    private fun meta(id: String) = PluginManifestMeta(
        id = id,
        displayName = id,
        packageName = "dev.planetarium.sky.plugin.$id",
        dataVersion = 1,
        sensitive = false,
        background = BackgroundPolicy.None,
        permissions = emptySet(),
    )

    @Test
    fun `default system sink auto-wires protocol port, streams scoped BlobRef, and revokes on owner deactivate`() = runBlocking {
        var vocabCtx: PluginContext? = null
        var streamedBytesInAudio: ByteArray? = null
        var capturedBlobToken: String? = null
        var audioCtxRef: PluginContext? = null

        val vocabEntry = PluginIndexEntry(meta("vocab")) {
            object : Plugin {
                override val manifest = meta("vocab")
                override fun register(registry: PluginRegistry) {
                    registry.registerOutputPort(
                        OutputPortSpec(
                            portId = "pronounce_out",
                            displayName = "单词发音请求",
                            protocolId = PluginPipeProtocols.AUDIO_PLAY_V1,
                            fields = listOf(
                                PortFieldSpec("clip", "音频", PortFieldType.BLOB_REF),
                                PortFieldSpec("text", "朗读文本", PortFieldType.TEXT),
                            ),
                        )
                    )
                }
                override suspend fun activate(context: PluginContext) {
                    vocabCtx = context
                }
                override suspend fun deactivate() = Unit
            }
        }

        val audioEntry = PluginIndexEntry(meta("audio")) {
            object : Plugin {
                override val manifest = meta("audio")
                override fun register(registry: PluginRegistry) {
                    registry.registerInputPort(
                        InputPortSpec(
                            portId = "play_in",
                            displayName = "系统默认播报入口",
                            protocolId = PluginPipeProtocols.AUDIO_PLAY_V1,
                            isDefaultSystemSink = true,
                            fields = listOf(
                                PortFieldSpec("clip", "音频", PortFieldType.BLOB_REF),
                                PortFieldSpec("text", "朗读文本", PortFieldType.TEXT),
                            ),
                        )
                    ) { ctx, packet ->
                        audioCtxRef = ctx
                        val blob = packet.payload.getBlobRef("clip")
                        capturedBlobToken = blob?.token
                        streamedBytesInAudio = blob?.let { ref ->
                            ctx.blobs.openBlobStream(ref.token)?.use { it.readBytes() }
                        }
                        mapOf("accepted" to PipeValue.BoolVal(true))
                    }
                }
                override suspend fun activate(context: PluginContext) {
                    audioCtxRef = context
                }
                override suspend fun deactivate() = Unit
            }
        }

        val manager = PluginManager(entries = listOf(vocabEntry, audioEntry))
        manager.bootstrap()
        assertTrue(manager.activatePlugin("vocab"))

        val vCtx = checkNotNull(vocabCtx)
        assertTrue(vCtx.pipes.hasActiveWires("pronounce_out"))

        val sampleMp3 = "ID3-MOCK-AUDIO-PAYLOAD".encodeToByteArray()
        vCtx.storage.writeAtomic("media/word_01.mp3", sampleMp3)
        val blobRef = vCtx.blobs.mintStorageBlob(
            relativePath = "media/word_01.mp3",
            mimeType = "audio/mpeg",
            byteSize = sampleMp3.size.toLong(),
        )

        val receipts = vCtx.pipes.emit(
            "pronounce_out",
            mapOf(
                "clip" to blobRef,
                "text" to PipeValue.Text("stellar"),
            ),
        )
        assertEquals(1, receipts.size)
        assertEquals(PipeDeliveryStatus.DELIVERED, receipts.single().status)
        assertArrayEquals(sampleMp3, streamedBytesInAudio)

        // Deactivating owner ("vocab") immediately revokes the capability token!
        assertTrue(manager.deactivatePlugin("vocab"))
        val tokenAfterDeactivate = checkNotNull(capturedBlobToken)
        assertNull(audioCtxRef!!.blobs.openBlobStream(tokenAfterDeactivate))
    }

    @Test
    fun `explicit user wire overrides default system sink and inline payload cap blocks oversized packets`() = runBlocking {
        var sourceCtx: PluginContext? = null
        var defaultSinkHits = 0
        var customSinkHits = 0

        val source = PluginIndexEntry(meta("vocab")) {
            object : Plugin {
                override val manifest = meta("vocab")
                override fun register(registry: PluginRegistry) {
                    registry.registerOutputPort(
                        OutputPortSpec(
                            portId = "pronounce_out",
                            displayName = "发音",
                            protocolId = PluginPipeProtocols.AUDIO_PLAY_V1,
                        )
                    )
                }
                override suspend fun activate(context: PluginContext) { sourceCtx = context }
                override suspend fun deactivate() = Unit
            }
        }
        val defaultAudio = PluginIndexEntry(meta("audio")) {
            object : Plugin {
                override val manifest = meta("audio")
                override fun register(registry: PluginRegistry) {
                    registry.registerInputPort(
                        InputPortSpec(
                            portId = "play_in",
                            displayName = "默认音频",
                            protocolId = PluginPipeProtocols.AUDIO_PLAY_V1,
                            isDefaultSystemSink = true,
                        )
                    ) { _, _ -> defaultSinkHits++; emptyMap() }
                }
                override suspend fun activate(context: PluginContext) = Unit
                override suspend fun deactivate() = Unit
            }
        }
        val customLogger = PluginIndexEntry(meta("custom_sink")) {
            object : Plugin {
                override val manifest = meta("custom_sink")
                override fun register(registry: PluginRegistry) {
                    registry.registerInputPort(
                        InputPortSpec(
                            portId = "capture",
                            displayName = "自定义接收",
                            channelKind = PipeChannelKind.STATE_SIGNAL,
                        )
                    ) { _, _ -> customSinkHits++; emptyMap() }
                }
                override suspend fun activate(context: PluginContext) = Unit
                override suspend fun deactivate() = Unit
            }
        }

        val manager = PluginManager(entries = listOf(source, defaultAudio, customLogger))
        manager.bootstrap()
        assertTrue(manager.activatePlugin("vocab"))

        // Explicit wire overrides default system sink
        assertTrue(
            manager.pipelineBroker.upsertWire(
                PipelineWire(
                    wireId = "user-override-1",
                    sourcePluginId = "vocab",
                    sourcePortId = "pronounce_out",
                    targetPluginId = "custom_sink",
                    targetPortId = "capture",
                )
            )
        )

        val okReceipt = sourceCtx!!.pipes.emit("pronounce_out", mapOf("word" to PipeValue.Text("rigel"))).single()
        assertEquals(PipeDeliveryStatus.DELIVERED, okReceipt.status)
        assertEquals(0, defaultSinkHits)
        assertEquals(1, customSinkHits)

        val retained = manager.pipelineBroker.scopedEndpoint("custom_sink").observeStateSignal("capture").first()
        assertEquals("rigel", retained.getText("word"))

        // Oversized (>256 KiB) inline string is rejected before hitting target
        val hugeString = "X".repeat(150_000) // ~300 KiB UTF-16
        val rejected = sourceCtx!!.pipes.emit("pronounce_out", mapOf("blob_in_disguise" to PipeValue.Text(hugeString))).single()
        assertEquals(PipeDeliveryStatus.REJECTED_PAYLOAD_TOO_LARGE, rejected.status)
        assertEquals(1, customSinkHits)
    }

    @Test
    fun `blob broker rejects path traversal and staging suffixes`() {
        val forbidden = listOf("../secret.db", "/etc/passwd", "media/a..b/../../x", "media/clip.mp3.tmp", "media/clip.rollback")
        for (bad in forbidden) {
            val threw = runCatching { KernelScopedBlobBroker.validateConfinedRelativePath(bad) }.isFailure
            assertTrue("Expected traversal/staging rejection for '$bad'", threw)
        }
        assertEquals("media/clip_01.mp3", KernelScopedBlobBroker.validateConfinedRelativePath("media/clip_01.mp3"))
    }
}
