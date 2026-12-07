package dev.planetarium.sky.plugin.vocab.data

import dev.planetarium.sky.plugin.vocab.fsrs.FsrsCard
import dev.planetarium.sky.plugin.vocab.fsrs.FsrsState
import dev.planetarium.sky.plugin.vocab.session.CardQueue
import dev.planetarium.sky.plugin.vocab.session.LearnOrder
import dev.planetarium.sky.plugin.vocab.session.ReviewOrder
import dev.planetarium.sky.plugin.vocab.util.MiniJson
import dev.planetarium.sky.plugin.vocab.util.asJsonObject
import dev.planetarium.sky.plugin.vocab.util.bool
import dev.planetarium.sky.plugin.vocab.util.double
import dev.planetarium.sky.plugin.vocab.util.int
import dev.planetarium.sky.plugin.vocab.util.long
import dev.planetarium.sky.plugin.vocab.util.string

/**
 * 数据层模型（与附录 B 的表结构一一对应）。全部不可变；时间统一为 epoch 毫秒。
 */
data class Deck(
    val id: Long,
    val name: String,
    val description: String = "",
    val sortOrder: Long = 0L,
    val archived: Boolean = false,
    /** 每日新词额度覆盖；null 表示沿用全局设置。 */
    val newPerDay: Int? = null,
    val reviewLimit: Int? = null,
    val desiredRetention: Double? = null,
    /** 生成卡片的方向：forward / reverse / reading。 */
    val cardDirections: List<String> = listOf(VocabSchema.Direction.FORWARD),
    val learnOrder: LearnOrder? = null,
    val reviewOrder: ReviewOrder? = null,
    /** Anki 粘贴格式的 FSRS 参数覆盖；null 表示沿用全局。 */
    val fsrsParams: String? = null,
    val createdAtMs: Long,
    val updatedAtMs: Long,
) {
    companion object {
        /** 解析为规范顺序（forward, reverse, reading）；无合法值时回退 forward。 */
        fun parseDirections(raw: String): List<String> {
            val parsed = raw.split(',').map { it.trim() }.toSet()
            return VocabSchema.Direction.ALL.filter { it in parsed }.ifEmpty { listOf(VocabSchema.Direction.FORWARD) }
        }

        fun formatDirections(directions: Collection<String>): String =
            VocabSchema.Direction.ALL.filter { it in directions }.ifEmpty { listOf(VocabSchema.Direction.FORWARD) }.joinToString(",")
    }
}

data class Note(
    val id: Long,
    val deckId: Long,
    val guid: String,
    val word: String,
    val reading: String = "",
    val meaning: String = "",
    val example: String = "",
    val note: String = "",
    /** 空格分隔的标签。 */
    val tags: String = "",
    val imageRef: String? = null,
    val audioRef: String? = null,
    val starred: Boolean = false,
    val manualOrder: Long = 0L,
    /** manual / import:text / import:json / pipe:<pluginId>。 */
    val source: String = "manual",
    val createdAtMs: Long,
    val updatedAtMs: Long,
) {
    val tagList: List<String> get() = tags.split(' ', '\n', '\t').map { it.trim() }.filter { it.isNotEmpty() }
}

/** 词条的可编辑字段（新建 / 修改 / 导入共用）。 */
data class NoteDraft(
    val word: String,
    val reading: String = "",
    val meaning: String = "",
    val example: String = "",
    val note: String = "",
    val tags: String = "",
    val imageRef: String? = null,
    val audioRef: String? = null,
    val starred: Boolean = false,
    val guid: String? = null,
    val source: String = "manual",
) {
    val isBlank: Boolean get() = word.isBlank()
}

data class Card(
    val id: Long,
    val noteId: Long,
    val direction: String,
    val queue: CardQueue,
    val fsrs: FsrsCard,
    val reps: Int = 0,
    val lapses: Int = 0,
    val leech: Boolean = false,
    /** 学习会话中毕业的日序号（统计“今日学会”）。 */
    val learnedDay: Long? = null,
    val buriedUntilDay: Long? = null,
)

/** 会话页展示用：卡片 + 词条 + 词书名。 */
data class CardView(
    val card: Card,
    val note: Note,
    val deckName: String,
)

data class ReviewLogEntry(
    val id: Long,
    val cardId: Long,
    val reviewMs: Long,
    val rating: Int,
    val kind: String,
    val stateBefore: String,
    val optimizerState: Int,
    val scheduledMs: Long,
    val elapsedMs: Long,
    val durationMs: Long?,
    val stabilityAfter: Double?,
    val difficultyAfter: Double?,
    val prevCardJson: String,
)

data class SessionRow(
    val id: Long,
    val kind: String,
    val deckId: Long?,
    val dayIndex: Long,
    val startedMs: Long,
    val finishedMs: Long?,
    val stateJson: String,
) {
    companion object {
        const val KIND_LEARN = "learn"
        const val KIND_REVIEW = "review"
    }
}

/** 词书维度的卡片计数。 */
data class DeckCounts(
    val deckId: Long,
    val notes: Int = 0,
    val newCards: Int = 0,
    val learning: Int = 0,
    val review: Int = 0,
    val suspended: Int = 0,
    val buried: Int = 0,
    /** 此刻可复习的张数（阶梯卡到期 + 复习卡今日到期）。 */
    val dueNow: Int = 0,
)

/**
 * `vocab_review_log.prev_card_json` 的编解码：评分前卡片快照，用于撤销。
 */
object CardJson {
    fun encode(card: Card): String = MiniJson.encode(
        linkedMapOf(
            "queue" to card.queue.dbValue,
            "state" to card.fsrs.state.name,
            "step" to card.fsrs.step,
            "stability" to card.fsrs.stability,
            "difficulty" to card.fsrs.difficulty,
            "due_ms" to card.fsrs.dueEpochMs,
            "last_review_ms" to card.fsrs.lastReviewEpochMs,
            "reps" to card.reps,
            "lapses" to card.lapses,
            "leech" to card.leech,
            "learned_day" to card.learnedDay,
            "buried_until_day" to card.buriedUntilDay,
        ),
    )

    fun decode(json: String, id: Long, noteId: Long, direction: String): Card {
        val o = MiniJson.parse(json).asJsonObject()
        return Card(
            id = id,
            noteId = noteId,
            direction = direction,
            queue = CardQueue.fromDb(o.string("queue") ?: CardQueue.NEW.dbValue),
            fsrs = FsrsCard(
                state = FsrsState.valueOf(o.string("state") ?: FsrsState.LEARNING.name),
                step = o.int("step"),
                stability = o.double("stability"),
                difficulty = o.double("difficulty"),
                dueEpochMs = o.long("due_ms") ?: 0L,
                lastReviewEpochMs = o.long("last_review_ms"),
            ),
            reps = o.int("reps") ?: 0,
            lapses = o.int("lapses") ?: 0,
            leech = o.bool("leech") ?: false,
            learnedDay = o.long("learned_day"),
            buriedUntilDay = o.long("buried_until_day"),
        )
    }
}
