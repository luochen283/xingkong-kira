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

/** 本会话内评分后仍处于阶梯、稍后要重现的卡。 */
data class PendingCard(val cardId: Long, val dueMs: Long)

/** 已评分记录（撤销用）。 */
data class GradedEntry(val cardId: Long, val rating: FsrsRating, val durationMs: Long?)

/**
 * 复习会话的种类（计划第 5.6 节）：普通到期复习；提前复习（未来 N 天到期，真实评分）；
 * 遗忘回顾（最近 N 天评过「重来」的卡，真实评分）；随机抽查（只练不记：不改卡片、不写日志，答错的卡排到队尾再来）。
 */
enum class ReviewMode(val dbValue: String) {
    NORMAL("normal"),
    AHEAD("ahead"),
    FORGOTTEN("forgotten"),
    PRACTICE("practice");

    companion object {
        fun fromDb(value: String?): ReviewMode = entries.firstOrNull { it.dbValue == value } ?: NORMAL
    }
}

/**
 * 复习会话的可持久化状态（计划第 5 节）。每次操作返回新对象，适配层把 [ReviewSessionEngine.toJson]
 * 写进 `vocab_sessions.state_json`，与卡片更新、日志插入同在一个事务里。
 */
data class ReviewSessionState(
    val deckId: Long?,
    val startedMs: Long,
    /** 尚未展示的主队列（阶梯卡在前，已按排序模式与上限裁剪）。 */
    val queue: List<Long>,
    /** 评分后仍在阶梯中的卡，按到期时刻重现。 */
    val pending: List<PendingCard> = emptyList(),
    val currentCardId: Long? = null,
    val answerShown: Boolean = false,
    val history: List<GradedEntry> = emptyList(),
    /** 因每日上限推迟到明天的张数（仅展示）。 */
    val truncated: Int = 0,
    val finished: Boolean = false,
    val mode: ReviewMode = ReviewMode.NORMAL,
    /** 模式参数：提前 / 回顾的天数，抽查的张数。 */
    val modeParam: Int = 0,
) {
    val gradedCount: Int get() = history.size
    val againCount: Int get() = history.count { it.rating == FsrsRating.AGAIN }
    val totalDurationMs: Long get() = history.sumOf { it.durationMs ?: 0L }
    val remaining: Int get() = queue.size + pending.size + (if (currentCardId != null) 1 else 0)
    val steppingCount: Int get() = pending.size
    val canUndo: Boolean get() = history.isNotEmpty()
    val isPractice: Boolean get() = mode == ReviewMode.PRACTICE
    /** 抽查时同一张卡可能作答多次：不同卡的张数。 */
    val distinctGradedCount: Int get() = history.map { it.cardId }.distinct().size
}

object ReviewSessionEngine {

    fun start(
        deckId: Long?,
        startedMs: Long,
        queue: List<Long>,
        truncated: Int = 0,
        mode: ReviewMode = ReviewMode.NORMAL,
        modeParam: Int = 0,
    ): ReviewSessionState {
        val state = ReviewSessionState(deckId = deckId, startedMs = startedMs, queue = queue.distinct(), truncated = truncated, mode = mode, modeParam = modeParam)
        return advance(state, startedMs)
    }

    /**
     * 选出下一张：已到期的阶梯卡优先；否则主队列；主队列空了就提前展示阶梯卡（Anki 的“提前学习”）；
     * 都没有则会话结束。
     */
    fun advance(state: ReviewSessionState, nowMs: Long): ReviewSessionState {
        val duePending = state.pending.filter { it.dueMs <= nowMs }.minByOrNull { it.dueMs }
        return when {
            duePending != null -> state.copy(
                currentCardId = duePending.cardId,
                pending = state.pending - duePending,
                answerShown = false,
                finished = false,
            )
            state.queue.isNotEmpty() -> state.copy(
                currentCardId = state.queue.first(),
                queue = state.queue.drop(1),
                answerShown = false,
                finished = false,
            )
            state.pending.isNotEmpty() -> {
                val earliest = state.pending.minByOrNull { it.dueMs }!!
                state.copy(currentCardId = earliest.cardId, pending = state.pending - earliest, answerShown = false, finished = false)
            }
            else -> state.copy(currentCardId = null, answerShown = false, finished = true)
        }
    }

    fun showAnswer(state: ReviewSessionState): ReviewSessionState {
        require(state.currentCardId != null) { "没有正在复习的卡片" }
        return state.copy(answerShown = true)
    }

    /**
     * 评分完成后推进。[stillStepping] 为 true 时（评分后仍在学习 / 重学阶梯），该卡按 [newDueMs] 进入 pending。
     */
    fun afterGrade(
        state: ReviewSessionState,
        cardId: Long,
        rating: FsrsRating,
        newDueMs: Long,
        stillStepping: Boolean,
        nowMs: Long,
        durationMs: Long? = null,
    ): ReviewSessionState {
        require(state.currentCardId == cardId) { "评分的卡片 $cardId 不是当前卡片 ${state.currentCardId}" }
        // 抽查模式：答错的卡排到队尾再来一次，直到答对；不进阶梯、不碰排程
        val requeue = state.isPractice && rating == FsrsRating.AGAIN
        val pending = if (stillStepping && !state.isPractice) state.pending + PendingCard(cardId, newDueMs) else state.pending
        val next = state.copy(
            currentCardId = null,
            queue = if (requeue) state.queue + cardId else state.queue,
            pending = pending,
            history = state.history + GradedEntry(cardId, rating, durationMs),
        )
        return advance(next, nowMs)
    }

    /**
     * 撤销最近一次评分：被撤销的卡重新成为当前卡，原当前卡回到主队列队首；该卡若在 pending 中则移除。
     * 返回 null 表示没有可撤销的记录。
     */
    fun undo(state: ReviewSessionState): ReviewSessionState? {
        val last = state.history.lastOrNull() ?: return null
        val queue = (listOfNotNull(state.currentCardId) + state.queue).filterNot { it == last.cardId }
        return state.copy(
            currentCardId = last.cardId,
            answerShown = false,
            queue = queue,
            pending = state.pending.filterNot { it.cardId == last.cardId },
            history = state.history.dropLast(1),
            finished = false,
        )
    }

    /** 暂停 / 搁置 / 删除当前卡：移出会话并推进。 */
    fun dropCurrent(state: ReviewSessionState, nowMs: Long): ReviewSessionState {
        require(state.currentCardId != null) { "没有正在复习的卡片" }
        return advance(state.copy(currentCardId = null), nowMs)
    }

    /** 用户主动结束：剩余卡片不再展示。 */
    fun finish(state: ReviewSessionState): ReviewSessionState =
        state.copy(currentCardId = null, queue = emptyList(), pending = emptyList(), answerShown = false, finished = true)

    // ------------------------------------------------------------------
    // 持久化
    // ------------------------------------------------------------------

    fun toJson(state: ReviewSessionState): String = MiniJson.encode(
        linkedMapOf(
            "v" to 1,
            "deckId" to state.deckId,
            "startedMs" to state.startedMs,
            "queue" to state.queue,
            "pending" to state.pending.map { listOf(it.cardId, it.dueMs) },
            "currentCardId" to state.currentCardId,
            "answerShown" to state.answerShown,
            "history" to state.history.map { listOf(it.cardId, it.rating.value, it.durationMs) },
            "truncated" to state.truncated,
            "finished" to state.finished,
            "mode" to state.mode.dbValue,
            "modeParam" to state.modeParam,
        ),
    )

    fun fromJson(json: String): ReviewSessionState {
        val o = MiniJson.parse(json).asJsonObject()
        require(o.int("v") == 1) { "不支持的复习会话版本 ${o.string("v")}" }
        return ReviewSessionState(
            deckId = o.long("deckId"),
            startedMs = o.long("startedMs") ?: 0L,
            queue = o.list("queue").map { (it as Number).toLong() },
            pending = o.list("pending").map { p ->
                val l = p.asJsonList()
                PendingCard((l[0] as Number).toLong(), (l[1] as Number).toLong())
            },
            currentCardId = o.long("currentCardId"),
            answerShown = o.bool("answerShown") ?: false,
            history = o.list("history").map { h ->
                val l = h.asJsonList()
                GradedEntry((l[0] as Number).toLong(), FsrsRating.fromValue((l[1] as Number).toInt()), (l.getOrNull(2) as? Number)?.toLong())
            },
            truncated = o.int("truncated") ?: 0,
            finished = o.bool("finished") ?: false,
            mode = ReviewMode.fromDb(o.string("mode")),
            modeParam = o.int("modeParam") ?: 0,
        )
    }
}
