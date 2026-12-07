package dev.planetarium.sky.capabilities.media

import android.content.Context
import android.media.AudioAttributes as PlatformAudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import com.google.crypto.tink.Aead
import dev.planetarium.sky.capabilities.security.AtomicFileIo
import dev.planetarium.sky.pluginapi.AudioCapabilities
import dev.planetarium.sky.pluginapi.AudioClip
import dev.planetarium.sky.pluginapi.AudioPlaybackState
import dev.planetarium.sky.pluginapi.AudioPlayer
import dev.planetarium.sky.pluginapi.AudioUsage
import dev.planetarium.sky.pluginapi.PlaybackOptions
import dev.planetarium.sky.pluginapi.PlaybackResult
import dev.planetarium.sky.pluginapi.PlaybackStatus
import dev.planetarium.sky.pluginapi.PluginStorage
import dev.planetarium.sky.pluginapi.SystemSoundCue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

@Serializable
data class HostAudioSettings(
    val globalMuted: Boolean = false,
    val speechSpeed: Float = 1.0f,
    val mutedPluginIds: Set<String> = emptySet(),
) {
    fun normalized(): HostAudioSettings = copy(
        speechSpeed = speechSpeed.takeIf { it.isFinite() }?.coerceIn(0.5f, 2.0f) ?: 1.0f,
    )
}

/**
 * Deterministic in-memory PCM16 synthesizer (`<= 96 KiB` total across all 5 cues; zero disk I/O).
 */
internal object SynthesizedCueBank {
    const val SAMPLE_RATE = 22_050
    private val cache = HashMap<SystemSoundCue, ShortArray>(SystemSoundCue.entries.size)

    @Synchronized
    fun pcmFor(cue: SystemSoundCue): ShortArray = cache.getOrPut(cue) {
        when (cue) {
            SystemSoundCue.TICK -> toneSequence(listOf(880.0 to 28))
            SystemSoundCue.SUCCESS -> toneSequence(listOf(587.33 to 55, 880.0 to 95))
            SystemSoundCue.FAILURE -> toneSequence(listOf(349.23 to 70, 261.63 to 110))
            SystemSoundCue.CHIME -> toneSequence(listOf(659.25 to 60, 783.99 to 60, 1046.50 to 120))
            SystemSoundCue.ALERT -> toneSequence(listOf(784.0 to 70, 0.0 to 35, 784.0 to 90))
        }
    }

    private fun toneSequence(notes: List<Pair<Double, Int>>): ShortArray {
        val totalSamples = notes.sumOf { (_, ms) -> (SAMPLE_RATE * ms) / 1000 }.coerceAtLeast(1)
        val out = ShortArray(totalSamples)
        var offset = 0
        for ((freqHz, ms) in notes) {
            val count = ((SAMPLE_RATE * ms) / 1000).coerceAtLeast(1)
            for (i in 0 until count) {
                if (offset + i >= out.size) break
                if (freqHz <= 0.0) {
                    out[offset + i] = 0
                } else {
                    val t = i.toDouble() / SAMPLE_RATE
                    val env = minOf(1.0, i / 48.0) * exp(-t * 14.0)
                    val sample = sin(2.0 * PI * freqHz * t) * 0.38 * env
                    out[offset + i] = (sample * Short.MAX_VALUE).toInt()
                        .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                        .toShort()
                }
            }
            offset += count
        }
        return out
    }
}

/**
 * Zero-plaintext-temp-file Media3 [BaseDataSource] streaming 16 KiB decrypted chunks directly
 * from an encrypted [InputStream] (`PluginStorage` / `KernelScopedBlobBroker`).
 */
@OptIn(UnstableApi::class)
internal class EncryptedStreamDataSource(
    private val streamSupplier: () -> InputStream?,
    private val maxAllowedBytes: Long,
) : BaseDataSource(/* isNetwork = */ false) {

    private var activeStream: InputStream? = null
    private var bytesReadTotal: Long = 0L
    private var opened = false

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        val stream = streamSupplier() ?: throw java.io.IOException("Encrypted audio stream unavailable or revoked")
        if (dataSpec.position > 0L) {
            var remainingSkip = dataSpec.position
            val skipBuf = ByteArray(8 * 1024)
            while (remainingSkip > 0L) {
                val toRead = minOf(remainingSkip, skipBuf.size.toLong()).toInt()
                val n = stream.read(skipBuf, 0, toRead)
                if (n <= 0) break
                remainingSkip -= n
            }
        }
        activeStream = stream
        bytesReadTotal = dataSpec.position
        opened = true
        transferStarted(dataSpec)
        return C.LENGTH_UNSET.toLong()
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        val stream = activeStream ?: return C.RESULT_END_OF_INPUT
        val cappedLen = minOf(length, 64 * 1024)
        val n = stream.read(buffer, offset, cappedLen)
        if (n == -1) return C.RESULT_END_OF_INPUT
        bytesReadTotal += n
        if (bytesReadTotal > maxAllowedBytes) {
            throw java.io.IOException("Audio stream exceeded maxClipBytes ($maxAllowedBytes B)")
        }
        bytesTransferred(n)
        return n
    }

    override fun getUri(): android.net.Uri? = android.net.Uri.parse("skyblob://encrypted-audio")

    override fun close() {
        val stream = activeStream
        activeStream = null
        if (stream != null) {
            try {
                stream.close()
            } finally {
                if (opened) {
                    opened = false
                    transferEnded()
                }
            }
        }
    }
}

/**
 * Process-wide Warm Audio Playback Hub (`:capabilities:media`):
 * - Maintains one warm singleton [ExoPlayer] on `Dispatchers.Main` (hibernated after 60s idle or `onTrimMemory`).
 * - Streams encrypted blobs via [EncryptedStreamDataSource] with ZERO temporary plaintext files on disk.
 * - Plays short UI cues via static in-memory `AudioTrack` (`< 5ms` latency, `< 96 KiB` total PCM).
 * - Persists user mute / speed / per-plugin sound settings atomically in `filesDir/security/audio_settings.enc`.
 */
class WarmAudioEngineHub(
    private val appContext: Context,
    private val settingsFile: File,
    private val aeadProvider: () -> Aead?,
    private val maxClipBytesProvider: () -> Long,
) {
    companion object {
        private const val IDLE_HIBERNATE_MS = 60_000L
        private val SETTINGS_AAD = "sky:audio:settings:v1".toByteArray(StandardCharsets.UTF_8)
    }

    @Volatile
    var blobStreamOpener: (suspend (token: String) -> InputStream?)? = null

    private val json = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
    }
    private val hubScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _settingsFlow = MutableStateFlow(loadPersistedSettings())
    val settingsFlow: StateFlow<HostAudioSettings> = _settingsFlow.asStateFlow()

    private val _playbackState = MutableStateFlow(AudioPlaybackState())
    val playbackState: StateFlow<AudioPlaybackState> = _playbackState.asStateFlow()

    private var exoPlayer: ExoPlayer? = null
    private var activeFlight: ActiveFlight? = null
    private var idleHibernateJob: Job? = null

    private class ActiveFlight(
        val ownerPluginId: String,
        val originPluginId: String,
        val tag: String,
        val startedElapsedMs: Long,
        val completion: CompletableDeferred<PlaybackResult>,
        val playerListener: Player.Listener,
    )

    @Synchronized
    fun updateSettings(transform: (HostAudioSettings) -> HostAudioSettings): HostAudioSettings {
        val updated = transform(_settingsFlow.value).normalized()
        _settingsFlow.value = updated
        persistSettings(updated)
        if (updated.globalMuted) {
            hubScope.launch { stopActivePlayback(ownerFilter = null) }
        } else {
            val activeOrigin = _playbackState.value.activeSourcePluginId
            if (activeOrigin.isNotEmpty() && activeOrigin in updated.mutedPluginIds) {
                hubScope.launch { stopActivePlayback(ownerFilter = null) }
            }
        }
        return updated
    }

    fun playerForPlugin(
        pluginId: String,
        storage: PluginStorage,
    ): AudioPlayer = object : AudioPlayer {
        override val capabilities: AudioCapabilities
            get() = AudioCapabilities(
                available = true,
                maxClipBytes = maxClipBytesProvider(),
            )

        override suspend fun play(
            clip: AudioClip,
            options: PlaybackOptions,
        ): PlaybackResult = playScoped(
            callerPluginId = pluginId,
            callerStorage = storage,
            clip = clip,
            options = options,
        )

        override fun stopAll() {
            hubScope.launch {
                stopActivePlayback(ownerFilter = pluginId)
            }
        }

        override fun observePlayback(): Flow<AudioPlaybackState> =
            _playbackState.map { st ->
                if (st.activeSourcePluginId == pluginId || pluginId == "audio") st
                else AudioPlaybackState()
            }
    }

    fun onTrimMemory() {
        hubScope.launch {
            if (activeFlight == null) {
                releaseWarmPlayerOnMain()
            }
        }
    }

    private suspend fun playScoped(
        callerPluginId: String,
        callerStorage: PluginStorage,
        clip: AudioClip,
        options: PlaybackOptions,
    ): PlaybackResult {
        val logicalSource = options.originPluginId.ifBlank { callerPluginId }
        val cfg = _settingsFlow.value
        if (cfg.globalMuted || logicalSource in cfg.mutedPluginIds || callerPluginId in cfg.mutedPluginIds) {
            return PlaybackResult(
                status = PlaybackStatus.SKIPPED_MUTED,
                diagnosticMessage = "当前已被全局静音或分插件声音开关静音",
            )
        }

        if (clip is AudioClip.Cue) {
            return playSynthesizedCue(clip.cue, options.volume.coerceIn(0.05f, 1.0f))
        }

        val maxBytes = maxClipBytesProvider().coerceAtLeast(64 * 1024L)
        val inputStream: InputStream = withContext(Dispatchers.IO) {
            when (clip) {
                is AudioClip.Blob -> {
                    if (clip.ref.byteSize > maxBytes) {
                        return@withContext null
                    }
                    blobStreamOpener?.invoke(clip.ref.token)
                }
                is AudioClip.Stored -> callerStorage.openReadStream(clip.relativePath, inCache = clip.inCache)
                is AudioClip.Encoded -> {
                    if (clip.bytes.size.toLong() > maxBytes) null
                    else ByteArrayInputStream(clip.bytes)
                }
                is AudioClip.Cue -> null
            }
        } ?: return PlaybackResult(
            status = PlaybackStatus.FAILED,
            diagnosticMessage = "无法打开加密音频流（可能已过期、超限或不存在）",
        )

        val effectiveSpeed = when {
            options.usage == AudioUsage.CUE -> 1.0f
            cfg.speechSpeed != 1.0f -> cfg.speechSpeed.coerceIn(0.5f, 2.0f)
            options.speed > 0f -> options.speed.coerceIn(0.5f, 2.0f)
            else -> 1.0f
        }
        val effectiveVol = options.volume.takeIf { it.isFinite() && it > 0f }?.coerceIn(0.05f, 1.0f) ?: 1.0f

        return playStreamOnWarmExoPlayer(
            callerPluginId = callerPluginId,
            logicalSource = logicalSource,
            stream = inputStream,
            maxBytes = maxBytes,
            usage = options.usage,
            volume = effectiveVol,
            speed = effectiveSpeed,
            tag = options.tag,
        )
    }

    @OptIn(UnstableApi::class)
    private suspend fun playStreamOnWarmExoPlayer(
        callerPluginId: String,
        logicalSource: String,
        stream: InputStream,
        maxBytes: Long,
        usage: AudioUsage,
        volume: Float,
        speed: Float,
        tag: String,
    ): PlaybackResult = withContext(Dispatchers.Main) {
        idleHibernateJob?.cancel()
        stopActivePlaybackOnMain(ownerFilter = null)

        val player = ensureWarmPlayerOnMain()
        val attrs = AudioAttributes.Builder()
            .setUsage(
                when (usage) {
                    AudioUsage.SPEECH -> C.USAGE_ASSISTANT
                    AudioUsage.CUE -> C.USAGE_ASSISTANCE_SONIFICATION
                    AudioUsage.MEDIA -> C.USAGE_MEDIA
                },
            )
            .setContentType(
                if (usage == AudioUsage.SPEECH) C.AUDIO_CONTENT_TYPE_SPEECH
                else C.AUDIO_CONTENT_TYPE_MUSIC,
            )
            .build()
        player.setAudioAttributes(attrs, /* handleAudioFocus = */ true)
        player.volume = volume
        player.playbackParameters = PlaybackParameters(speed)

        val completion = CompletableDeferred<PlaybackResult>()
        val startedMs = SystemClock.elapsedRealtime()
        var streamConsumed = false
        val dataSourceFactory = androidx.media3.datasource.DataSource.Factory {
            EncryptedStreamDataSource(
                streamSupplier = {
                    if (streamConsumed) null
                    else {
                        streamConsumed = true
                        stream
                    }
                },
                maxAllowedBytes = maxBytes,
            )
        }
        val mediaSource = ProgressiveMediaSource.Factory(dataSourceFactory)
            .createMediaSource(MediaItem.fromUri("skyblob://play/${System.nanoTime()}"))

        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED) {
                    val elapsed = (SystemClock.elapsedRealtime() - startedMs).coerceAtLeast(0L)
                    completion.complete(PlaybackResult(PlaybackStatus.COMPLETED, durationMs = elapsed))
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                val elapsed = (SystemClock.elapsedRealtime() - startedMs).coerceAtLeast(0L)
                completion.complete(
                    PlaybackResult(
                        status = PlaybackStatus.FAILED,
                        durationMs = elapsed,
                        diagnosticMessage = error.errorCodeName,
                    ),
                )
            }
        }

        val flight = ActiveFlight(
            ownerPluginId = callerPluginId,
            originPluginId = logicalSource,
            tag = tag,
            startedElapsedMs = startedMs,
            completion = completion,
            playerListener = listener,
        )
        activeFlight = flight
        _playbackState.value = AudioPlaybackState(
            isPlaying = true,
            activeTag = tag,
            activeSourcePluginId = logicalSource,
        )
        player.addListener(listener)

        try {
            player.setMediaSource(mediaSource)
            player.prepare()
            player.playWhenReady = true
            completion.await()
        } catch (t: Throwable) {
            runCatching { stream.close() }
            val elapsed = (SystemClock.elapsedRealtime() - startedMs).coerceAtLeast(0L)
            PlaybackResult(PlaybackStatus.STOPPED, durationMs = elapsed, diagnosticMessage = t.message)
        } finally {
            player.removeListener(listener)
            if (activeFlight === flight) {
                player.stop()
                player.clearMediaItems()
                activeFlight = null
                _playbackState.value = AudioPlaybackState()
                scheduleIdleHibernateOnMain()
            }
            runCatching { stream.close() }
        }
    }

    private suspend fun playSynthesizedCue(cue: SystemSoundCue, volume: Float): PlaybackResult =
        withContext(Dispatchers.Default) {
            val pcm = SynthesizedCueBank.pcmFor(cue)
            val byteLen = pcm.size * 2
            val startMs = SystemClock.elapsedRealtime()
            var track: AudioTrack? = null
            try {
                val buf = ByteBuffer.allocate(byteLen).order(ByteOrder.LITTLE_ENDIAN)
                for (s in pcm) buf.putShort(s)
                val bytes = buf.array()
                track = AudioTrack.Builder()
                    .setAudioAttributes(
                        PlatformAudioAttributes.Builder()
                            .setUsage(PlatformAudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                            .setContentType(PlatformAudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build(),
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(SynthesizedCueBank.SAMPLE_RATE)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build(),
                    )
                    .setBufferSizeInBytes(byteLen.coerceAtLeast(2048))
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .build()
                track.write(bytes, 0, bytes.size)
                track.setVolume(volume)
                track.play()
                val durationMs = ((pcm.size * 1000L) / SynthesizedCueBank.SAMPLE_RATE).coerceIn(25L, 600L)
                delay(durationMs)
                PlaybackResult(PlaybackStatus.COMPLETED, durationMs = SystemClock.elapsedRealtime() - startMs)
            } catch (t: Throwable) {
                PlaybackResult(PlaybackStatus.FAILED, diagnosticMessage = t.message)
            } finally {
                runCatching {
                    track?.stop()
                    track?.release()
                }
            }
        }

    private suspend fun stopActivePlayback(ownerFilter: String?) = withContext(Dispatchers.Main) {
        stopActivePlaybackOnMain(ownerFilter)
    }

    private fun stopActivePlaybackOnMain(ownerFilter: String?) {
        val current = activeFlight ?: return
        if (ownerFilter != null && current.ownerPluginId != ownerFilter && current.originPluginId != ownerFilter) {
            return
        }
        val elapsed = (SystemClock.elapsedRealtime() - current.startedElapsedMs).coerceAtLeast(0L)
        current.completion.complete(PlaybackResult(PlaybackStatus.STOPPED, durationMs = elapsed))
        exoPlayer?.let { p ->
            p.removeListener(current.playerListener)
            p.stop()
            p.clearMediaItems()
        }
        activeFlight = null
        _playbackState.value = AudioPlaybackState()
        scheduleIdleHibernateOnMain()
    }

    private fun ensureWarmPlayerOnMain(): ExoPlayer {
        exoPlayer?.let { return it }
        return ExoPlayer.Builder(appContext).build().also { exoPlayer = it }
    }

    private fun scheduleIdleHibernateOnMain() {
        idleHibernateJob?.cancel()
        idleHibernateJob = hubScope.launch {
            delay(IDLE_HIBERNATE_MS)
            if (activeFlight == null) {
                releaseWarmPlayerOnMain()
            }
        }
    }

    private fun releaseWarmPlayerOnMain() {
        idleHibernateJob?.cancel()
        idleHibernateJob = null
        exoPlayer?.release()
        exoPlayer = null
    }

    private fun loadPersistedSettings(): HostAudioSettings = runCatching {
        if (!settingsFile.isFile) return@runCatching HostAudioSettings()
        val raw = settingsFile.readBytes()
        val plain = aeadProvider()?.decrypt(raw, SETTINGS_AAD) ?: raw
        json.decodeFromString(HostAudioSettings.serializer(), String(plain, StandardCharsets.UTF_8)).normalized()
    }.getOrDefault(HostAudioSettings())

    private fun persistSettings(settings: HostAudioSettings) {
        runCatching {
            val plain = json.encodeToString(HostAudioSettings.serializer(), settings.normalized())
                .toByteArray(StandardCharsets.UTF_8)
            val encoded = aeadProvider()?.encrypt(plain, SETTINGS_AAD) ?: plain
            AtomicFileIo.writeBytesAtomic(settingsFile, encoded)
        }
    }
}
