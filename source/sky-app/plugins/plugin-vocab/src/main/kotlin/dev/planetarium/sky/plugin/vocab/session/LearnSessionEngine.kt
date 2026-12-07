package dev.planetarium.sky.plugin.vocab.session

import dev.planetarium.sky.plugin.vocab.fsrs.FsrsRating
import dev.planetarium.sky.plugin.vocab.util.MiniJson
import dev.planetarium.sky.plugin.vocab.util.asJsonList
import dev.planetarium.sky.plugin.vocab.util.asJsonObject
import dev.planetarium.sky.plugin.vocab.util.bool
import dev.planetarium.sky.plugin.vocab.util.int
import dev.planetarium.sky.plugin.vocab.util.list
import dev.planetarium.sky.plugin.vocab.util.long
import dev.planetarium.sky.plugin.vocab.util.string
import kotlin.random.Random

/** 词卡上的字段，用于遮盖判断。 */
enum class CardField { WORD, READING, MEANING, EXAMPLE }

/** 词卡阶段的遮盖模式（构思第 3 条）。 */
enum class MaskMode {
    NONE,
    WORD_ONLY,
    MEANING_ONLY,
    READING_ONLY,
    ALL;

    fun hides(field: CardField): Boolean = when (this) {
        NONE -> false
        WORD_ONLY -> field == CardField.WORD
        MEANING_ONLY -> field == CardField.MEANING || field == CardField.EXAMPLE
        READING_ONLY -> field == CardField.READING
        ALL -> true
    }
}

/** 列式二次自测的可见列。 */
enum class ListColumn { WORD, READING, MEANING }

enum class LearnPhase { CARDS, LIST, FINISHED }

/** 一张卡在本次学习会话中的最终产出：它的首次 FSRS 评分。 */
data class Graduation(
    val cardId: Long,
    val rating: FsrsRating,
    val attempts: Int,
    val forced: Boolean,
    val markedEasy: Boolean,
)

/**
 * 学习会话的完整可持久化状态。每次操作返回新对象；适配层把 [LearnSessionEngine.toJson] 的结果写进
 * `vocab_sessions.state_json`，并在同一事务里持久化 [LearnTransition.graduations]。
 */
data class LearnSessionState(
    /** 批次列表；补学批会被插在当前批之后，同一张卡可以出现在多个批里。 */
    val batches: List<List<Long>>,
    val batchIndex: Int = 0,
    val cardIndex: Int = 0,
    val phase: LearnPhase = LearnPhase.CARDS,
    val maskMode: MaskMode = MaskMode.NONE,
    val listColumns: Set<ListColumn> = setOf(ListColumn.MEANING),
    val shuffleList: Boolean = true,
    val maxRetryRounds: Int = 3,
    val seed: Long = 0L,
    /** 每张卡在列式自测中失败的次数。 */
    val attempts: Map<Long, Int> = emptyMap(),
    val easyMarked: Set<Long> = emptySet(),
    /** 会话中被暂停 / 移出的卡。 */
    val removed: Set<Long> = emptySet(),
    /** 当前批列式自测的作答。 */
    val listAnswers: Map<Long, Boolean> = emptyMap(),
    val graduated: Map<Long, Graduation> = emptyMap(),
) {
    val currentBatch: List<Long>
        get() = batches.getOrNull(batchIndex)?.filterNot { it in removed || it in graduated } ?: emptyList()

    val currentCardId: Long? get() = currentBatch.getOrNull(cardIndex)

    val isLastCardOfBatch: Boolean get() = currentBatch.isNotEmpty() && cardIndex >= currentBatch.size - 1

    /** 列式自测的行（已标记"太简单"的卡不参加）；洗牌种子固定，恢复会话后顺序不变。 */
    val listItems: List<Long>
        get() {
            val base = currentBatch.filterNot { it in easyMarked }
            return if (shuffleList) base.shuffled(Random(seed * 31 + batchIndex)) else base
        }

    val allListAnswered: Boolean get() = listItems.all { it in listAnswers }

    val totalCards: Int get() = batches.flatten().distinct().count { it !in removed }
    val graduatedCount: Int get() = graduated.size
    val remainingCount: Int get() = totalCards - graduatedCount
    val isFinished: Boolean get() = phase == LearnPhase.FINISHED

    /** 当前第几批 / 共几批（补学批计入）。 */
    val batchNumber: Int get() = (batchIndex + 1).coerceAtMost(batches.size)
    val batchCount: Int get() = batches.size
}

data class LearnTransition(
    val state: LearnSessionState,
    val graduations: List<Graduation> = emptyList(),
)

/**
 * 学习会话状态机（构思第 1、3、4 条）：
 *
 * 词卡阶段（全显核对 / 自触发遮盖）→ 列式二次自测（选择可见列、逐行 认识/不认识）→
 * 失败卡进入补学批重走两段 → 通过卡按表现得到首次评分：
 * 太简单 = Easy，一次通过 = Good，失败 1 次后通过 = Hard，失败 ≥ 2 次或强制毕业 = Again。
 */
object LearnSessionEngine {

    fun start(
        cardIds: List<Long>,
        batchSize: Int,
        maskMode: MaskMode = MaskMode.NONE,
        listColumns: Set<ListColumn> = setOf(ListColumn.MEANING),
        shuffleList: Boolean = true,
        maxRetryRounds: Int = 3,
        seed: Long = 0L,
    ): LearnSessionState {
        require(batchSize in 1..50) { "批大小必须在 1..50" }
        require(maxRetryRounds in 0..10) { "补学轮数必须在 0..10" }
        require(listColumns.isNotEmpty()) { "列式自测至少显示一列" }
        val distinct = cardIds.distinct()
        require(distinct.isNotEmpty()) { "学习会话至少需要一张卡" }
        return LearnSessionState(
            batches = distinct.chunked(batchSize),
            maskMode = maskMode,
            listColumns = listColumns,
            shuffleList = shuffleList,
            maxRetryRounds = maxRetryRounds,
            seed = seed,
        )
    }

    fun setMask(state: LearnSessionState, mode: MaskMode): LearnSessionState = state.copy(maskMode = mode)

    fun setListColumns(state: LearnSessionState, columns: Set<ListColumn>): LearnSessionState {
        require(columns.isNotEmpty()) { "列式自测至少显示一列" }
        return state.copy(listColumns = columns)
    }

    fun setShuffleList(state: LearnSessionState, shuffle: Boolean): LearnSessionState = state.copy(shuffleList = shuffle)

    /** 下一张；在本批最后一张上调用等价于 [finishCards]。 */
    fun next(state: LearnSessionState): LearnTransition {
        requirePhase(state, LearnPhase.CARDS)
        return if (state.isLastCardOfBatch || state.currentBatch.isEmpty()) {
            finishCards(state)
        } else {
            LearnTransition(state.copy(cardIndex = state.cardIndex + 1))
        }
    }

    fun previous(state: LearnSessionState): LearnSessionState {
        requirePhase(state, LearnPhase.CARDS)
        return state.copy(cardIndex = (state.cardIndex - 1).coerceAtLeast(0))
    }

    /** 切换"太简单"标记（仅词卡阶段、仅当前批）。 */
    fun toggleEasy(state: LearnSessionState, cardId: Long): LearnSessionState {
        requirePhase(state, LearnPhase.CARDS)
        require(cardId in state.currentBatch) { "卡片 $cardId 不在当前批" }
        val next = if (cardId in state.easyMarked) state.easyMarked - cardId else state.easyMarked + cardId
        return state.copy(easyMarked = next)
    }

    /** 从会话中移除一张卡（用户选择"暂停此卡"或"有问题"后删除）。 */
    fun removeCard(state: LearnSessionState, cardId: Long): LearnTransition {
        require(state.phase != LearnPhase.FINISHED) { "会话已结束" }
        var next = state.copy(
            removed = state.removed + cardId,
            easyMarked = state.easyMarked - cardId,
            listAnswers = state.listAnswers - cardId,
        )
        return when (next.phase) {
            LearnPhase.CARDS -> {
                val batch = next.currentBatch
                if (batch.isEmpty()) {
                    LearnTransition(advance(next))
                } else {
                    next = next.copy(cardIndex = next.cardIndex.coerceIn(0, batch.size - 1))
                    LearnTransition(next)
                }
            }
            LearnPhase.LIST -> if (next.listItems.isEmpty()) LearnTransition(advance(next)) else LearnTransition(next)
            LearnPhase.FINISHED -> LearnTransition(next)
        }
    }

    /** 词卡阶段结束：标记"太简单"的卡直接毕业，其余进入列式自测；若无人需要自测则直接进入下一批。 */
    fun finishCards(state: LearnSessionState): LearnTransition {
        requirePhase(state, LearnPhase.CARDS)
        val easyNow = state.currentBatch.filter { it in state.easyMarked }
        val graduations = easyNow.map { cardId ->
            val attempts = state.attempts[cardId] ?: 0
            Graduation(
                cardId = cardId,
                rating = if (attempts == 0) FsrsRating.EASY else FsrsRating.GOOD,
                attempts = attempts,
                forced = false,
                markedEasy = true,
            )
        }
        val next = state.copy(
            graduated = state.graduated + graduations.associateBy { it.cardId },
            phase = LearnPhase.LIST,
            listAnswers = emptyMap(),
        )
        return if (next.listItems.isEmpty()) {
            LearnTransition(advance(next), graduations)
        } else {
            LearnTransition(next, graduations)
        }
    }

    fun answerList(state: LearnSessionState, cardId: Long, known: Boolean): LearnSessionState {
        requirePhase(state, LearnPhase.LIST)
        require(cardId in state.listItems) { "卡片 $cardId 不在本批自测列表" }
        return state.copy(listAnswers = state.listAnswers + (cardId to known))
    }

    fun markAllKnown(state: LearnSessionState): LearnSessionState {
        requirePhase(state, LearnPhase.LIST)
        return state.copy(listAnswers = state.listAnswers + state.listItems.associateWith { true })
    }

    /**
     * 列式自测结束：通过的卡毕业；失败的卡尝试次数 +1，未超过补学轮数则组成补学批插在当前批之后，
     * 否则强制以 Again 毕业并标记。
     */
    fun finishList(state: LearnSessionState): LearnTransition {
        requirePhase(state, LearnPhase.LIST)
        require(state.allListAnswered) { "还有卡片未作答" }
        val items = state.listItems
        val attempts = state.attempts.toMutableMap()
        val graduations = mutableListOf<Graduation>()
        val retry = mutableListOf<Long>()
        for (cardId in items) {
            val known = state.listAnswers[cardId] == true
            if (known) {
                val a = attempts[cardId] ?: 0
                graduations += Graduation(cardId, ratingFor(a), a, forced = false, markedEasy = false)
            } else {
                val a = (attempts[cardId] ?: 0) + 1
                attempts[cardId] = a
                if (a > state.maxRetryRounds) {
                    graduations += Graduation(cardId, FsrsRating.AGAIN, a, forced = true, markedEasy = false)
                } else {
                    retry += cardId
                }
            }
        }
        val batches = if (retry.isEmpty()) {
            state.batches
        } else {
            state.batches.toMutableList().also { it.add(state.batchIndex + 1, retry.toList()) }
        }
        val next = state.copy(
            batches = batches,
            attempts = attempts,
            graduated = state.graduated + graduations.associateBy { it.cardId },
            listAnswers = emptyMap(),
        )
        return LearnTransition(advance(next), graduations)
    }

    fun ratingFor(attempts: Int): FsrsRating = when (attempts) {
        0 -> FsrsRating.GOOD
        1 -> FsrsRating.HARD
        else -> FsrsRating.AGAIN
    }

    // ------------------------------------------------------------------
    // 持久化（vocab_sessions.state_json）
    // ------------------------------------------------------------------

    fun toJson(state: LearnSessionState): String = MiniJson.encode(
        linkedMapOf(
            "v" to 1,
            "batches" to state.batches,
            "batchIndex" to state.batchIndex,
            "cardIndex" to state.cardIndex,
            "phase" to state.phase.name,
            "maskMode" to state.maskMode.name,
            "listColumns" to state.listColumns.map { it.name }.sorted(),
            "shuffleList" to state.shuffleList,
            "maxRetryRounds" to state.maxRetryRounds,
            "seed" to state.seed,
            "attempts" to state.attempts.entries.map { listOf(it.key, it.value) },
            "easyMarked" to state.easyMarked.toList().sorted(),
            "removed" to state.removed.toList().sorted(),
            "listAnswers" to state.listAnswers.entries.map { listOf(it.key, it.value) },
            "graduated" to state.graduated.values.map { g ->
                linkedMapOf(
                    "cardId" to g.cardId,
                    "rating" to g.rating.value,
                    "attempts" to g.attempts,
                    "forced" to g.forced,
                    "markedEasy" to g.markedEasy,
                )
            },
        ),
    )

    fun fromJson(json: String): LearnSessionState {
        val o = MiniJson.parse(json).asJsonObject()
        require(o.int("v") == 1) { "不支持的学习会话版本 ${o.string("v")}" }
        fun ids(key: String): List<Long> = o.list(key).map { (it as Number).toLong() }
        return LearnSessionState(
            batches = o.list("batches").map { batch -> batch.asJsonList().map { (it as Number).toLong() } },
            batchIndex = o.int("batchIndex") ?: 0,
            cardIndex = o.int("cardIndex") ?: 0,
            phase = LearnPhase.valueOf(o.string("phase") ?: LearnPhase.CARDS.name),
            maskMode = MaskMode.valueOf(o.string("maskMode") ?: MaskMode.NONE.name),
            listColumns = o.list("listColumns").map { ListColumn.valueOf(it.toString()) }.toSet().ifEmpty { setOf(ListColumn.MEANING) },
            shuffleList = o.bool("shuffleList") ?: true,
            maxRetryRounds = o.int("maxRetryRounds") ?: 3,
            seed = o.long("seed") ?: 0L,
            attempts = o.list("attempts").associate { pair ->
                val p = pair.asJsonList()
                (p[0] as Number).toLong() to (p[1] as Number).toInt()
            },
            easyMarked = ids("easyMarked").toSet(),
            removed = ids("removed").toSet(),
            listAnswers = o.list("listAnswers").associate { pair ->
                val p = pair.asJsonList()
                (p[0] as Number).toLong() to (p[1] as Boolean)
            },
            graduated = o.list("graduated").map { it.asJsonObject() }.associate { g ->
                val id = g.long("cardId")!!
                id to Graduation(
                    cardId = id,
                    rating = FsrsRating.fromValue(g.int("rating")!!),
                    attempts = g.int("attempts") ?: 0,
                    forced = g.bool("forced") ?: false,
                    markedEasy = g.bool("markedEasy") ?: false,
                )
            },
        )
    }

    // ------------------------------------------------------------------

    private fun advance(state: LearnSessionState): LearnSessionState {
        var index = state.batchIndex + 1
        while (index < state.batches.size &&
            state.batches[index].none { it !in state.removed && it !in state.graduated }
        ) {
            index++
        }
        return if (index >= state.batches.size) {
            state.copy(phase = LearnPhase.FINISHED, batchIndex = index, cardIndex = 0, listAnswers = emptyMap())
        } else {
            state.copy(phase = LearnPhase.CARDS, batchIndex = index, cardIndex = 0, listAnswers = emptyMap())
        }
    }

    private fun requirePhase(state: LearnSessionState, phase: LearnPhase) {
        require(state.phase == phase) { "当前阶段是 ${state.phase}，不能执行 $phase 阶段的操作" }
    }
}
