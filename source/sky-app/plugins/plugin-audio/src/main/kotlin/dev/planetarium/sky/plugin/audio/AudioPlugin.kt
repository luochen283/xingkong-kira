package dev.planetarium.sky.plugin.audio

import dev.planetarium.sky.pluginapi.AudioClip
import dev.planetarium.sky.pluginapi.AudioUsage
import dev.planetarium.sky.pluginapi.InputPortSpec
import dev.planetarium.sky.pluginapi.OutputPortSpec
import dev.planetarium.sky.pluginapi.PipePacket
import dev.planetarium.sky.pluginapi.PipeValue
import dev.planetarium.sky.pluginapi.PlaybackOptions
import dev.planetarium.sky.pluginapi.PlaybackStatus
import dev.planetarium.sky.pluginapi.Plugin
import dev.planetarium.sky.pluginapi.PluginContext
import dev.planetarium.sky.pluginapi.PluginManifestMeta
import dev.planetarium.sky.pluginapi.PluginPipeProtocols
import dev.planetarium.sky.pluginapi.PluginRegistry
import dev.planetarium.sky.pluginapi.PortFieldSpec
import dev.planetarium.sky.pluginapi.PortFieldType
import dev.planetarium.sky.pluginapi.SystemSoundCue
import dev.planetarium.sky.pluginapi.getBlobRef
import dev.planetarium.sky.pluginapi.getDouble
import dev.planetarium.sky.pluginapi.getText
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.ArrayDeque
import java.util.concurrent.atomic.AtomicLong

/**
 * Built-in Headless Audio Playback Plugin (`:plugins:plugin-audio`).
 *
 * Design Invariants:
 * 1. **Zero Shell/Sidebar Surface**: Registers zero `HomeEntrySpec`s and zero Compose screens.
 * 2. **Zero-Coupling Default Sink**: Declares `play_in` with `protocolId = sky.audio.play.v1` and
 *    `isDefaultSystemSink = true` so upstream plugins (`plugin-vocab`, `plugin-focus`, etc.) emit
 *    to their own local output ports with zero compile-time or runtime reference to `audio`.
 * 3. **Bounded Memory & Deduplication**: Accepts `PipeValue.BlobRef` encrypted stream tokens or
 *    `SystemSoundCue` names; caps pending queue at [MAX_QUEUE_DEPTH] (`32`) and deduplicates
 *    identical burst taps within [DEDUP_WINDOW_MS] (`600ms`).
 */
class AudioPlugin : Plugin {

    companion object {
        const val PORT_PLAY_IN = "play_in"
        const val PORT_STOP_IN = "stop_in"
        const val PORT_PLAYBACK_STARTED = "playback_started"
        const val PORT_PLAYBACK_FINISHED = "playback_finished"

        const val MAX_QUEUE_DEPTH = 32
        const val DEDUP_WINDOW_MS = 600L
    }

    private enum class QueuePriority { NORMAL, HIGH, INTERRUPT }

    private data class QueuedAudioJob(
        val requestId: String,
        val sourcePluginId: String,
        val clip: AudioClip,
        val label: String,
        val tag: String,
        val priority: QueuePriority,
        val volume: Float,
        val speed: Float,
        val dedupKey: String,
    )

    override val manifest: PluginManifestMeta = GeneratedManifest.META

    private val queueMutex = Mutex()
    private val pendingQueue = ArrayDeque<QueuedAudioJob>()
    private val recentSubmits = LinkedHashMap<String, Long>()
    private val requestCounter = AtomicLong(0L)

    @Volatile
    private var activeContext: PluginContext? = null

    @Volatile
    private var workerJob: Job? = null

    @Volatile
    private var currentRunningJob: QueuedAudioJob? = null

    var clockMs: () -> Long = { System.currentTimeMillis() }

    override fun register(registry: PluginRegistry) {
        // Deliberately NO registerHomeEntry(...) and NO registerScreen(...): headless background plugin!
        registry.registerInputPort(
            spec = InputPortSpec(
                portId = PORT_PLAY_IN,
                displayName = "系统默认音频与发音播报",
                description = "承接加密音频句柄（BlobRef）或轻量提示音（cue），支持优先级排队与打断",
                protocolId = PluginPipeProtocols.AUDIO_PLAY_V1,
                isDefaultSystemSink = true,
                fields = listOf(
                    PortFieldSpec("clip", "加密音频句柄", PortFieldType.BLOB_REF),
                    PortFieldSpec("cue", "系统提示音 (success/failure/tick/chime/alert)", PortFieldType.TEXT),
                    PortFieldSpec("label", "词条或声音标签", PortFieldType.TEXT),
                    PortFieldSpec("priority", "优先级 (normal/high/interrupt)", PortFieldType.TEXT, defaultValue = PipeValue.Text("normal")),
                    PortFieldSpec("volume", "音量 (0.0~1.0)", PortFieldType.DECIMAL, defaultValue = PipeValue.DecimalVal(1.0)),
                    PortFieldSpec("speed", "倍速 (0.5~2.0，0为跟随设置)", PortFieldType.DECIMAL, defaultValue = PipeValue.DecimalVal(0.0)),
                    PortFieldSpec("tag", "业务透传标记", PortFieldType.TEXT),
                ),
            ),
            handler = { ctx, packet -> handlePlayPacket(ctx, packet) },
        )

        registry.registerInputPort(
            spec = InputPortSpec(
                portId = PORT_STOP_IN,
                displayName = "停止播报与清空队列",
                description = "停止当前播报并按需清空待播队列",
                fields = listOf(
                    PortFieldSpec("scope", "范围 (all/current)", PortFieldType.TEXT, defaultValue = PipeValue.Text("all")),
                    PortFieldSpec("tag", "仅停止匹配的 tag（可选）", PortFieldType.TEXT),
                ),
            ),
            handler = { ctx, packet -> handleStopPacket(ctx, packet) },
        )

        registry.registerOutputPort(
            OutputPortSpec(
                portId = PORT_PLAYBACK_STARTED,
                displayName = "开始播报事件",
                fields = listOf(
                    PortFieldSpec("request_id", "请求 ID", PortFieldType.TEXT),
                    PortFieldSpec("source", "来源插件", PortFieldType.TEXT),
                    PortFieldSpec("label", "标签", PortFieldType.TEXT),
                    PortFieldSpec("tag", "业务标记", PortFieldType.TEXT),
                ),
            ),
        )

        registry.registerOutputPort(
            OutputPortSpec(
                portId = PORT_PLAYBACK_FINISHED,
                displayName = "播报结束事件",
                fields = listOf(
                    PortFieldSpec("request_id", "请求 ID", PortFieldType.TEXT),
                    PortFieldSpec("source", "来源插件", PortFieldType.TEXT),
                    PortFieldSpec("status", "结束状态", PortFieldType.TEXT),
                    PortFieldSpec("duration_ms", "耗时毫秒", PortFieldType.INT),
                    PortFieldSpec("tag", "业务标记", PortFieldType.TEXT),
                ),
            ),
        )
    }

    override suspend fun activate(context: PluginContext) {
        activeContext = context
    }

    override suspend fun deactivate() {
        val ctx = activeContext
        activeContext = null
        queueMutex.withLock {
            pendingQueue.clear()
            recentSubmits.clear()
            currentRunningJob = null
        }
        workerJob?.cancel()
        workerJob = null
        ctx?.audio?.stopAll()
    }

    private suspend fun handlePlayPacket(
        context: PluginContext,
        packet: PipePacket,
    ): Map<String, PipeValue> {
        if (!context.audio.capabilities.available) {
            return mapOf(
                "accepted" to PipeValue.BoolVal(false),
                "reason" to PipeValue.Text("audio_unavailable"),
            )
        }

        val blobRef = packet.payload.getBlobRef("clip")
        val cueRaw = packet.payload.getText("cue")?.trim()?.uppercase().orEmpty()
        val resolvedClip: AudioClip = when {
            blobRef != null && blobRef.token.isNotBlank() -> AudioClip.Blob(blobRef)
            cueRaw.isNotEmpty() -> {
                val cue = SystemSoundCue.entries.firstOrNull { it.name == cueRaw }
                    ?: return mapOf(
                        "accepted" to PipeValue.BoolVal(false),
                        "reason" to PipeValue.Text("invalid_cue"),
                    )
                AudioClip.Cue(cue)
            }
            else -> return mapOf(
                "accepted" to PipeValue.BoolVal(false),
                "reason" to PipeValue.Text("missing_clip_or_cue"),
            )
        }

        val label = packet.payload.getText("label")?.trim().orEmpty()
        val tag = packet.payload.getText("tag")?.trim().orEmpty()
        val priority = when (packet.payload.getText("priority")?.trim()?.lowercase()) {
            "interrupt" -> QueuePriority.INTERRUPT
            "high" -> QueuePriority.HIGH
            else -> QueuePriority.NORMAL
        }
        val volume = (packet.payload.getDouble("volume") ?: 1.0).toFloat().coerceIn(0.05f, 1.0f)
        val speed = (packet.payload.getDouble("speed") ?: 0.0).toFloat().let {
            if (it <= 0f) 0f else it.coerceIn(0.5f, 2.0f)
        }

        // Cues fire immediately without entering the speech queue or dedup filter
        if (resolvedClip is AudioClip.Cue) {
            val reqId = "cue-${requestCounter.incrementAndGet()}"
            context.pluginScope.launch {
                val res = context.audio.play(
                    clip = resolvedClip,
                    options = PlaybackOptions(
                        usage = AudioUsage.CUE,
                        volume = volume,
                        speed = 1.0f,
                        tag = tag,
                        originPluginId = packet.sourcePluginId,
                    ),
                )
                emitFinishedIfWired(context, reqId, packet.sourcePluginId, res.status, res.durationMs, tag)
            }
            return mapOf(
                "accepted" to PipeValue.BoolVal(true),
                "request_id" to PipeValue.Text(reqId),
                "position" to PipeValue.IntVal(0L),
            )
        }

        val dedupIdentity = "${packet.sourcePluginId}|${label.ifEmpty { (resolvedClip as AudioClip.Blob).ref.token }}"
        val reqId = "req-${requestCounter.incrementAndGet()}"
        var position = 0
        var shouldPreemptCurrent = false

        val rejectReason: String? = queueMutex.withLock {
            val now = clockMs()
            val iter = recentSubmits.entries.iterator()
            while (iter.hasNext()) {
                if (now - iter.next().value > DEDUP_WINDOW_MS) iter.remove()
            }
            if (priority != QueuePriority.INTERRUPT && recentSubmits.containsKey(dedupIdentity)) {
                return@withLock "duplicate_within_window"
            }
            if (pendingQueue.size >= MAX_QUEUE_DEPTH && priority != QueuePriority.INTERRUPT) {
                return@withLock "queue_full"
            }
            recentSubmits[dedupIdentity] = now

            val job = QueuedAudioJob(
                requestId = reqId,
                sourcePluginId = packet.sourcePluginId,
                clip = resolvedClip,
                label = label,
                tag = tag,
                priority = priority,
                volume = volume,
                speed = speed,
                dedupKey = dedupIdentity,
            )
            when (priority) {
                QueuePriority.INTERRUPT -> {
                    pendingQueue.addFirst(job)
                    position = 0
                    shouldPreemptCurrent = currentRunningJob != null
                }
                QueuePriority.HIGH -> {
                    pendingQueue.addFirst(job)
                    position = if (currentRunningJob != null) 1 else 0
                }
                QueuePriority.NORMAL -> {
                    pendingQueue.addLast(job)
                    position = pendingQueue.size - 1 + (if (currentRunningJob != null) 1 else 0)
                }
            }
            ensureDrainWorkerLocked(context)
            null
        }

        if (rejectReason != null) {
            return mapOf(
                "accepted" to PipeValue.BoolVal(false),
                "skipped" to PipeValue.BoolVal(true),
                "reason" to PipeValue.Text(rejectReason),
            )
        }

        if (shouldPreemptCurrent) {
            context.audio.stopAll()
        }

        return mapOf(
            "accepted" to PipeValue.BoolVal(true),
            "request_id" to PipeValue.Text(reqId),
            "position" to PipeValue.IntVal(position.toLong()),
        )
    }

    private suspend fun handleStopPacket(
        context: PluginContext,
        packet: PipePacket,
    ): Map<String, PipeValue> {
        val scope = packet.payload.getText("scope")?.trim()?.lowercase() ?: "all"
        val filterTag = packet.payload.getText("tag")?.trim().orEmpty()
        var stoppedCurrent = false
        var clearedCount = 0

        queueMutex.withLock {
            if (scope == "all") {
                if (filterTag.isEmpty()) {
                    clearedCount = pendingQueue.size
                    pendingQueue.clear()
                } else {
                    val before = pendingQueue.size
                    pendingQueue.removeIf { it.tag == filterTag }
                    clearedCount = before - pendingQueue.size
                }
            }
            val running = currentRunningJob
            if (running != null && (filterTag.isEmpty() || running.tag == filterTag)) {
                stoppedCurrent = true
            }
        }
        if (stoppedCurrent || (scope == "all" && filterTag.isEmpty())) {
            context.audio.stopAll()
        }
        return mapOf(
            "accepted" to PipeValue.BoolVal(true),
            "stopped_current" to PipeValue.BoolVal(stoppedCurrent),
            "cleared_queued" to PipeValue.IntVal(clearedCount.toLong()),
        )
    }

    private fun ensureDrainWorkerLocked(context: PluginContext) {
        if (workerJob?.isActive == true) return
        workerJob = context.pluginScope.launch {
            while (true) {
                val nextJob = queueMutex.withLock {
                    val polled = pendingQueue.pollFirst()
                    currentRunningJob = polled
                    polled
                } ?: break

                if (context.pipes.hasActiveWires(PORT_PLAYBACK_STARTED)) {
                    context.pipes.emit(
                        PORT_PLAYBACK_STARTED,
                        mapOf(
                            "request_id" to PipeValue.Text(nextJob.requestId),
                            "source" to PipeValue.Text(nextJob.sourcePluginId),
                            "label" to PipeValue.Text(nextJob.label),
                            "tag" to PipeValue.Text(nextJob.tag),
                        ),
                    )
                }

                val result = context.audio.play(
                    clip = nextJob.clip,
                    options = PlaybackOptions(
                        usage = AudioUsage.SPEECH,
                        volume = nextJob.volume,
                        speed = nextJob.speed,
                        tag = nextJob.tag,
                        originPluginId = nextJob.sourcePluginId,
                    ),
                )

                queueMutex.withLock {
                    if (currentRunningJob?.requestId == nextJob.requestId) {
                        currentRunningJob = null
                    }
                }
                emitFinishedIfWired(
                    context = context,
                    requestId = nextJob.requestId,
                    sourcePluginId = nextJob.sourcePluginId,
                    status = result.status,
                    durationMs = result.durationMs,
                    tag = nextJob.tag,
                )
            }
        }
    }

    private suspend fun emitFinishedIfWired(
        context: PluginContext,
        requestId: String,
        sourcePluginId: String,
        status: PlaybackStatus,
        durationMs: Long,
        tag: String,
    ) {
        if (!context.pipes.hasActiveWires(PORT_PLAYBACK_FINISHED)) return
        context.pipes.emit(
            PORT_PLAYBACK_FINISHED,
            mapOf(
                "request_id" to PipeValue.Text(requestId),
                "source" to PipeValue.Text(sourcePluginId),
                "status" to PipeValue.Text(status.name.lowercase()),
                "duration_ms" to PipeValue.IntVal(durationMs),
                "tag" to PipeValue.Text(tag),
            ),
        )
    }
}
