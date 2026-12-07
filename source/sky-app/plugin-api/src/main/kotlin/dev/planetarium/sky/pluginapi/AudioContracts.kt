package dev.planetarium.sky.pluginapi

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

enum class AudioUsage {
    SPEECH,
    CUE,
    MEDIA,
}

enum class SystemSoundCue {
    SUCCESS,
    FAILURE,
    TICK,
    CHIME,
    ALERT,
}

/**
 * Typed audio playback sources supported by [AudioPlayer].
 *
 * - [Blob]: Zero-heap-copy encrypted stream passed via Event-Pipe v2 (`PipeValue.BlobRef`).
 * - [Stored]: Encrypted file inside the caller plugin's own [PluginStorage].
 * - [Encoded]: Small in-memory encoded audio buffer (`<= maxClipBytes`).
 * - [Cue]: Built-in low-latency synthesized astronomical UI sound cue.
 */
sealed interface AudioClip {
    data class Blob(val ref: PipeValue.BlobRef) : AudioClip

    data class Stored(
        val relativePath: String,
        val mimeType: String = "audio/mpeg",
        val inCache: Boolean = false,
    ) : AudioClip

    data class Encoded(
        val bytes: ByteArray,
        val mimeType: String = "audio/mpeg",
    ) : AudioClip {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Encoded) return false
            return mimeType == other.mimeType && bytes.contentEquals(other.bytes)
        }

        override fun hashCode(): Int = 31 * bytes.contentHashCode() + mimeType.hashCode()
    }

    data class Cue(val cue: SystemSoundCue) : AudioClip
}

data class PlaybackOptions(
    val usage: AudioUsage = AudioUsage.SPEECH,
    val volume: Float = 1.0f,
    val speed: Float = 1.0f,
    val tag: String = "",
    /** Logical upstream plugin ID when mediated by the headless `audio` sink. */
    val originPluginId: String = "",
)

enum class PlaybackStatus {
    COMPLETED,
    STOPPED,
    SKIPPED_MUTED,
    UNAVAILABLE,
    FAILED,
}

data class PlaybackResult(
    val status: PlaybackStatus,
    val durationMs: Long = 0L,
    val diagnosticMessage: String? = null,
) {
    companion object {
        fun unavailable(reason: String = "宿主音频引擎不可用"): PlaybackResult =
            PlaybackResult(PlaybackStatus.UNAVAILABLE, diagnosticMessage = reason)
    }
}

data class AudioCapabilities(
    val available: Boolean = false,
    val maxClipBytes: Long = 20L * 1024L * 1024L,
) {
    companion object {
        val UNAVAILABLE = AudioCapabilities(available = false)
    }
}

data class AudioPlaybackState(
    val isPlaying: Boolean = false,
    val activeTag: String = "",
    val activeSourcePluginId: String = "",
)

/**
 * PLAN.md D-04 — Scoped Host Audio Playback Capability (`PluginContext.audio`).
 *
 * Retains `@Deferred("D-04")` during Stage 1 integration so `DeferredRegistryTest` remains
 * bidirectionally consistent until hardware speaker verification promotes D-04 to `[已完成]`.
 */
@Deferred("D-04")
interface AudioPlayer {
    val capabilities: AudioCapabilities
        get() = AudioCapabilities.UNAVAILABLE

    suspend fun play(
        clip: AudioClip,
        options: PlaybackOptions = PlaybackOptions(),
    ): PlaybackResult = PlaybackResult.unavailable()

    fun stopAll() {}

    fun observePlayback(): Flow<AudioPlaybackState> = emptyFlow()

    @Deferred("D-04")
    fun ensureAvailable(): Nothing = throw DeferredFeatureException("D-04")
}
