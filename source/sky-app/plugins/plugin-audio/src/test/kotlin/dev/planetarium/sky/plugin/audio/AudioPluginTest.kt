package dev.planetarium.sky.plugin.audio

import dev.planetarium.sky.pluginapi.AudioClip
import dev.planetarium.sky.pluginapi.BackgroundPolicy
import dev.planetarium.sky.pluginapi.PipeValue
import dev.planetarium.sky.pluginapi.PluginManifestMeta
import dev.planetarium.sky.pluginapi.PluginPipeProtocols
import dev.planetarium.sky.pluginapi.SystemSoundCue
import dev.planetarium.sky.pluginapi.getBoolean
import dev.planetarium.sky.pluginapi.getText
import dev.planetarium.sky.pluginapi.testing.FakePluginContext
import dev.planetarium.sky.pluginapi.testing.FakePluginRegistry
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AudioPluginTest {

    private val testManifest = PluginManifestMeta(
        id = "audio",
        displayName = "音频播报引擎",
        packageName = "dev.planetarium.sky.plugin.audio",
        dataVersion = 1,
        sensitive = false,
        background = BackgroundPolicy.None,
        permissions = emptySet(),
        defaultEnabled = true,
    )

    @Test
    fun `plugin registers zero home entries and zero screens while exposing default audio sink`() {
        val plugin = AudioPlugin()
        val registry = FakePluginRegistry("audio")
        plugin.register(registry)

        assertTrue("Headless audio plugin must have ZERO sidebar/home entries", registry.homeEntries.isEmpty())
        assertTrue("Headless audio plugin must have ZERO UI routes", registry.screenRoutes.isEmpty())

        val playIn = checkNotNull(registry.inputPorts[AudioPlugin.PORT_PLAY_IN])
        assertEquals(PluginPipeProtocols.AUDIO_PLAY_V1, playIn.protocolId)
        assertTrue(playIn.isDefaultSystemSink)
    }

    @Test
    fun `blob playback deduplicates burst taps and plays cues immediately`() = runTest {
        var nowMs = 1_000L
        val plugin = AudioPlugin().apply { clockMs = { nowMs } }
        val registry = FakePluginRegistry("audio")
        plugin.register(registry)

        val ctx = FakePluginContext(
            manifest = testManifest,
            dispatcher = UnconfinedTestDispatcher(testScheduler),
        )
        plugin.activate(ctx)

        ctx.storage.writeAtomic("media/word.mp3", byteArrayOf(1, 2, 3, 4))
        val blob = ctx.blobs.mintStorageBlob("media/word.mp3", "audio/mpeg", 4L)

        val first = registry.invokeInputPort(
            portId = AudioPlugin.PORT_PLAY_IN,
            context = ctx,
            sourcePluginId = "vocab",
            payload = mapOf(
                "clip" to blob,
                "label" to PipeValue.Text("nebula"),
                "speed" to PipeValue.DecimalVal(1.25),
            ),
        )
        assertEquals(true, first.getBoolean("accepted"))
        advanceUntilIdle()
        assertEquals(1, ctx.audio.playedClips.size)
        assertEquals("vocab", ctx.audio.playedClips.single().options.originPluginId)

        // Immediate duplicate tap within 600ms is skipped
        nowMs = 1_200L
        val dup = registry.invokeInputPort(
            portId = AudioPlugin.PORT_PLAY_IN,
            context = ctx,
            sourcePluginId = "vocab",
            payload = mapOf(
                "clip" to blob,
                "label" to PipeValue.Text("nebula"),
            ),
        )
        assertEquals(false, dup.getBoolean("accepted"))
        assertEquals("duplicate_within_window", dup.getText("reason"))

        // Cue bypasses speech dedup
        val cueReply = registry.invokeInputPort(
            portId = AudioPlugin.PORT_PLAY_IN,
            context = ctx,
            sourcePluginId = "vocab",
            payload = mapOf("cue" to PipeValue.Text("success")),
        )
        assertEquals(true, cueReply.getBoolean("accepted"))
        advanceUntilIdle()
        assertEquals(2, ctx.audio.playedClips.size)
        assertEquals(AudioClip.Cue(SystemSoundCue.SUCCESS), ctx.audio.playedClips.last().clip)

        ctx.shutdown(plugin)
    }
}
