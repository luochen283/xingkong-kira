package dev.planetarium.sky.plugin.vocab.ext

import dev.planetarium.sky.plugin.vocab.core.DuplicatePolicy
import dev.planetarium.sky.plugin.vocab.core.PlayPriority
import dev.planetarium.sky.plugin.vocab.core.PronunciationPlayer
import dev.planetarium.sky.plugin.vocab.core.VocabEvents
import dev.planetarium.sky.plugin.vocab.core.VocabException
import dev.planetarium.sky.plugin.vocab.core.VocabService
import dev.planetarium.sky.plugin.vocab.core.importText
import dev.planetarium.sky.plugin.vocab.data.Note
import dev.planetarium.sky.plugin.vocab.data.NoteDraft
import dev.planetarium.sky.pluginapi.PipeDeliveryReceipt
import dev.planetarium.sky.pluginapi.PipePacket
import dev.planetarium.sky.pluginapi.PipeValue
import dev.planetarium.sky.pluginapi.PluginContext
import dev.planetarium.sky.pluginapi.PluginRegistry
import dev.planetarium.sky.pluginapi.getLong
import dev.planetarium.sky.pluginapi.getText
import kotlinx.coroutines.CancellationException

/**
 * 拓展区：把本体的事件出口接到 Event-Pipe v2 管道；把管道输入端口接到本体的用例。
 * 只有这里和 [VocabPorts] 知道"端口""连线"这些概念。无连线时一切是空操作；零直连依赖其他插件。
 */
object VocabExtension {

    const val FIELD_ACCEPTED = "accepted"

    fun events(context: PluginContext): VocabEvents = PipeVocabEvents(context)

    fun pronunciation(context: PluginContext): PronunciationPlayer = PipePronunciationPlayer(context)

    /** 在 [dev.planetarium.sky.pluginapi.Plugin.register] 里调用：声明端口并挂上处理器（先持久化再回执，异常转为失败回执）。 */
    fun register(registry: PluginRegistry, serviceFor: (PluginContext) -> VocabService) {
        VocabPorts.OUTPUTS.forEach(registry::registerOutputPort)
        registry.registerInputPort(VocabPorts.ADD_CARD) { ctx, packet -> handleAddCard(serviceFor(ctx), packet) }
        registry.registerInputPort(VocabPorts.ADD_CARDS_TEXT) { ctx, packet -> handleAddCardsText(serviceFor(ctx), packet) }
        registry.registerInputPort(VocabPorts.ADJUST_DAILY_QUOTA) { ctx, packet -> handleAdjustQuota(serviceFor(ctx), packet) }
    }

    // ------------------------------------------------------------------
    // 输入端口处理器
    // ------------------------------------------------------------------

    private suspend fun handleAddCard(service: VocabService, packet: PipePacket): Map<String, PipeValue> = portGuard {
        val fields = when (val parsed = CardPayloadParser.parse(packet.payload, VocabPorts.INBOX_DECK_NAME)) {
            is CardPayloadParser.Result.Invalid -> return@portGuard rejected(parsed.reason)
            is CardPayloadParser.Result.Ok -> parsed.fields
        }
        service.ensureSchema()
        val outcome = service.addCardIdempotent(
            fields.deck,
            NoteDraft(
                word = fields.word,
                meaning = fields.meaning,
                reading = fields.reading,
                example = fields.example,
                tags = fields.tags,
                source = "pipe:${packet.sourcePluginId}",
            ),
        )
        mapOf(
            FIELD_ACCEPTED to PipeValue.BoolVal(true),
            "note_id" to PipeValue.IntVal(outcome.note.id),
            "duplicated" to PipeValue.BoolVal(outcome.duplicated),
        )
    }

    private suspend fun handleAddCardsText(service: VocabService, packet: PipePacket): Map<String, PipeValue> = portGuard {
        service.ensureSchema()
        val text = packet.payload.getText("text").orEmpty()
        if (text.isBlank()) return@portGuard rejected("文本为空")
        if (text.length > VocabPorts.MAX_PIPE_TEXT) return@portGuard rejected("单包文本不能超过 ${VocabPorts.MAX_PIPE_TEXT} 字符")
        val deck = packet.payload.getText("deck")?.trim()?.ifEmpty { null } ?: VocabPorts.INBOX_DECK_NAME
        val report = service.importText(deck, text, DuplicatePolicy.SKIP, source = "pipe:${packet.sourcePluginId}")
        mapOf(
            FIELD_ACCEPTED to PipeValue.BoolVal(report.imported + report.updated > 0 || report.failed == 0),
            "imported" to PipeValue.IntVal(report.imported.toLong()),
            "skipped" to PipeValue.IntVal((report.skipped + report.failed).toLong()),
            "error" to PipeValue.Text(report.errors.firstOrNull().orEmpty()),
        )
    }

    private suspend fun handleAdjustQuota(service: VocabService, packet: PipePacket): Map<String, PipeValue> = portGuard {
        val delta = (packet.payload.getLong("delta") ?: 5L).coerceIn(-500L, 500L).toInt()
        val settings = service.settings()
        if (packet.payload.getText("scope") == "permanent") {
            val next = (settings.newPerDay + delta).coerceIn(0, 500)
            service.settingsStore.putNewPerDay(next)
            mapOf("new_quota" to PipeValue.IntVal(next.toLong()))
        } else {
            val day = service.today(settings).dayIndex
            val extra = service.addTodayExtraQuota(day, delta)
            mapOf("new_quota" to PipeValue.IntVal((settings.newPerDay + extra).coerceAtLeast(0).toLong()))
        }
    }

    private suspend fun portGuard(block: suspend () -> Map<String, PipeValue>): Map<String, PipeValue> = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: VocabException) {
        rejected(e.message ?: "请求被拒绝")
    } catch (e: IllegalArgumentException) {
        rejected(e.message ?: "数据格式错误")
    } catch (e: IllegalStateException) {
        rejected(e.message ?: "写入失败")
    }

    private fun rejected(reason: String): Map<String, PipeValue> =
        mapOf(FIELD_ACCEPTED to PipeValue.BoolVal(false), "error" to PipeValue.Text(reason))
}

/** 事件 → 输出端口。只记录回执，不弹窗、不重试、不阻塞（计划第 8.3 节）。 */
class PipeVocabEvents(private val context: PluginContext) : VocabEvents {

    override suspend fun cardLearned(word: String, deck: String, firstRating: Int, attempts: Int) {
        emit(
            VocabPorts.CARD_LEARNED.portId,
            mapOf(
                "word" to PipeValue.Text(word),
                "deck" to PipeValue.Text(deck),
                "first_rating" to PipeValue.IntVal(firstRating.toLong()),
                "attempts" to PipeValue.IntVal(attempts.toLong()),
            ),
        )
    }

    override suspend fun sessionFinished(kind: String, cards: Int, againCount: Int, durationSec: Long, deck: String) {
        emit(
            VocabPorts.SESSION_FINISHED.portId,
            mapOf(
                "kind" to PipeValue.Text(kind),
                "cards" to PipeValue.IntVal(cards.toLong()),
                "again_count" to PipeValue.IntVal(againCount.toLong()),
                "duration_sec" to PipeValue.IntVal(durationSec),
                "deck" to PipeValue.Text(deck),
            ),
        )
    }

    override suspend fun dailyGoalReached(day: Long, learned: Int, reviewed: Int) {
        emit(
            VocabPorts.DAILY_GOAL_REACHED.portId,
            mapOf(
                "day" to PipeValue.IntVal(day),
                "learned" to PipeValue.IntVal(learned.toLong()),
                "reviewed" to PipeValue.IntVal(reviewed.toLong()),
            ),
        )
    }

    override suspend fun streakUpdated(streakDays: Int, increased: Boolean) {
        emit(
            VocabPorts.STREAK_UPDATED.portId,
            mapOf(
                "streak_days" to PipeValue.IntVal(streakDays.toLong()),
                "increased" to PipeValue.BoolVal(increased),
            ),
        )
    }

    override suspend fun leechDetected(word: String, lapses: Int) {
        emit(
            VocabPorts.LEECH_DETECTED.portId,
            mapOf(
                "word" to PipeValue.Text(word),
                "lapses" to PipeValue.IntVal(lapses.toLong()),
            ),
        )
    }

    override suspend fun learnedTotalIncreased(by: Long) {
        // 统计计数保留在本插件加密库与输出事件流中，不再写入跨插件全局可变黑板。
    }

    suspend fun emit(portId: String, payload: Map<String, PipeValue>): List<PipeDeliveryReceipt> {
        if (!context.pipes.hasActiveWires(portId)) return emptyList()
        return try {
            val receipts = context.pipes.emit(portId, payload)
            receipts.forEach { r -> context.logger.d("端口 $portId → ${r.targetPluginId}.${r.targetPortId}: ${r.status}") }
            receipts
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            context.logger.w("端口 $portId 发送失败：${t.message}")
            emptyList()
        }
    }
}

/**
 * 发音出口 → `pronounce_out` 端口（`sky.audio.play.v1` + `PipeValue.BlobRef` 零堆拷贝句柄）。
 * 当系统音频接收端启用或用户手动连线时 `hasActiveWires` 为 true；绝不在堆上拼装 Base64 字节数组。
 */
class PipePronunciationPlayer(private val context: PluginContext) : PronunciationPlayer {

    override fun isAvailable(): Boolean = context.pipes.hasActiveWires(VocabPorts.PRONOUNCE_OUT.portId)

    override fun statusHint(): String =
        if (isAvailable()) "「请求播放发音」通道已就绪，带发音文件的词条会显示「播放发音」按钮。"
        else "发音播报当前不可用：请确认系统音频服务已启用，或在「连接配置」中将「请求播放发音」连到具备音频播报能力的模块。"

    override suspend fun play(
        note: Note,
        relativePath: String,
        mime: String,
        byteSize: Long,
        tag: String,
        priority: PlayPriority,
    ): Boolean {
        if (!isAvailable()) return false
        val blobRef = try {
            context.blobs.mintStorageBlob(
                relativePath = relativePath,
                mimeType = mime,
                byteSize = byteSize,
                inCache = false,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            context.logger.w("词卡学习：签发发音句柄失败（$relativePath）：${t.message}")
            return false
        }
        if (blobRef.token.isBlank()) return false
        val receipts = PipeVocabEvents(context).emit(
            VocabPorts.PRONOUNCE_OUT.portId,
            mapOf(
                "clip" to blobRef,
                "label" to PipeValue.Text(note.word),
                "priority" to PipeValue.Text(if (priority == PlayPriority.INTERRUPT) "interrupt" else "normal"),
                "tag" to PipeValue.Text(tag),
            ),
        )
        return receipts.isNotEmpty()
    }
}
