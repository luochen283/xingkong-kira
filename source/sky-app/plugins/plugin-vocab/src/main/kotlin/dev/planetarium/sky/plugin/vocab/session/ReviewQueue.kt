package dev.planetarium.sky.plugin.vocab.session

import dev.planetarium.sky.plugin.vocab.fsrs.FsrsCard
import dev.planetarium.sky.plugin.vocab.fsrs.FsrsScheduler
import dev.planetarium.sky.plugin.vocab.fsrs.FsrsState
import kotlin.random.Random

/** 业务队列（与 FSRS 状态分离存放在 vocab_cards.queue）。 */
enum class CardQueue(val dbValue: String) {
    NEW("new"),
    LEARNING("learning"),
    REVIEW("review"),
    RELEARNING("relearning"),
    SUSPENDED("suspended"),
    BURIED("buried");

    companion object {
        fun fromDb(value: String): CardQueue = entries.firstOrNull { it.dbValue == value }
            ?: throw IllegalArgumentException("未知队列值 '$value'")

        /** 评分后按 FSRS 状态回填业务队列。 */
        fun forState(state: FsrsState): CardQueue = when (state) {
            FsrsState.LEARNING -> LEARNING
            FsrsState.REVIEW -> REVIEW
            FsrsState.RELEARNING -> RELEARNING
        }
    }
}

/** 复习排序方式（第 5.1 节）。 */
enum class ReviewOrder {
    DUE_FIRST,
    RANDOM,
    RETRIEVABILITY_ASC,
    DIFFICULTY_DESC,
    DECK_ORDER,
}

data class ReviewCandidate(
    val cardId: Long,
    val queue: CardQueue,
    val fsrs: FsrsCard,
    val manualOrder: Long = 0L,
    val buriedUntilDay: Long? = null,
)

data class ReviewQueueResult(
    /** 到期的学习 / 重学阶梯卡，始终排在最前。 */
    val steppingCardIds: List<Long>,
    /** 今日到期的复习卡（已按排序模式与上限裁剪）。 */
    val reviewCardIds: List<Long>,
    /** 因每日上限被推迟到明天的张数。 */
    val truncated: Int,
) {
    val all: List<Long> get() = steppingCardIds + reviewCardIds
    val isEmpty: Boolean get() = all.isEmpty()
}

object ReviewQueueBuilder {

    /**
     * @param dailyLimit 剩余可复习张数；null 表示不限，0 表示今日已满。
     * @param aheadDays 提前复习：把未来 N 天内到期的复习卡也算作到期（0 = 只取今天）。
     */
    fun build(
        candidates: List<ReviewCandidate>,
        nowMs: Long,
        todayIndex: Long,
        cutoffHour: Int,
        zoneOffsetMs: Long,
        order: ReviewOrder,
        dailyLimit: Int?,
        scheduler: FsrsScheduler,
        seed: Long = 0L,
        aheadDays: Int = 0,
    ): ReviewQueueResult {
        val eligible = candidates.filter { c ->
            when (c.queue) {
                CardQueue.NEW, CardQueue.SUSPENDED -> false
                CardQueue.BURIED -> c.buriedUntilDay != null && c.buriedUntilDay < todayIndex
                else -> true
            }
        }
        val stepping = eligible
            .filter { it.fsrs.state != FsrsState.REVIEW && it.fsrs.dueEpochMs <= nowMs }
            .sortedWith(compareBy({ it.fsrs.dueEpochMs }, { it.cardId }))
        val horizon = todayIndex + aheadDays.coerceAtLeast(0)
        val dueReviews = eligible.filter {
            it.fsrs.state == FsrsState.REVIEW && DayIndex.of(it.fsrs.dueEpochMs, cutoffHour, zoneOffsetMs) <= horizon
        }
        val ordered = sort(dueReviews, order, nowMs, scheduler, seed)
        val limited = if (dailyLimit == null) ordered else ordered.take(dailyLimit.coerceAtLeast(0))
        return ReviewQueueResult(
            steppingCardIds = stepping.map { it.cardId },
            reviewCardIds = limited.map { it.cardId },
            truncated = ordered.size - limited.size,
        )
    }

    /**
     * 不看到期时间的队列（遗忘回顾 / 随机抽查）：所有未暂停的卡按排序模式排好；[allowNew] 为 false 时剔除新卡；
     * [limit] 裁剪张数（随机抽查用 RANDOM + limit）。
     */
    fun buildAll(
        candidates: List<ReviewCandidate>,
        nowMs: Long,
        order: ReviewOrder,
        scheduler: FsrsScheduler,
        seed: Long = 0L,
        allowNew: Boolean = false,
        limit: Int? = null,
    ): ReviewQueueResult {
        val eligible = candidates.filter { c ->
            when (c.queue) {
                CardQueue.SUSPENDED -> false
                CardQueue.NEW -> allowNew
                else -> true
            }
        }
        val ordered = sort(eligible, order, nowMs, scheduler, seed)
        val limited = if (limit == null) ordered else ordered.take(limit.coerceAtLeast(0))
        return ReviewQueueResult(steppingCardIds = emptyList(), reviewCardIds = limited.map { it.cardId }, truncated = 0)
    }

    private fun sort(cards: List<ReviewCandidate>, order: ReviewOrder, nowMs: Long, scheduler: FsrsScheduler, seed: Long): List<ReviewCandidate> =
        when (order) {
            ReviewOrder.DUE_FIRST -> cards.sortedWith(compareBy({ it.fsrs.dueEpochMs }, { it.cardId }))
            ReviewOrder.RANDOM -> cards.shuffled(Random(seed))
            ReviewOrder.RETRIEVABILITY_ASC -> cards.sortedWith(
                compareBy<ReviewCandidate> { scheduler.retrievability(it.fsrs, nowMs) }.thenBy { it.cardId },
            )
            ReviewOrder.DIFFICULTY_DESC -> cards.sortedWith(
                compareByDescending<ReviewCandidate> { it.fsrs.difficulty ?: 0.0 }.thenBy { it.cardId },
            )
            ReviewOrder.DECK_ORDER -> cards.sortedWith(compareBy({ it.manualOrder }, { it.cardId }))
        }

    /** 把毫秒间隔格式化成 Anki 风格的按钮文案：<10分 / 2天 / 3周 / 1.2年。 */
    fun formatInterval(intervalMs: Long): String {
        val minutes = intervalMs / 60_000.0
        val days = intervalMs / 86_400_000.0
        return when {
            intervalMs < 60_000L -> "<1分"
            minutes < 60 -> "${kotlin.math.ceil(minutes).toInt()}分"
            days < 1 -> "${kotlin.math.ceil(minutes / 60).toInt()}时"
            days < 30 -> "${Math.round(days)}天"
            days < 365 -> formatOneDecimal(days / 30.0) + "月"
            else -> formatOneDecimal(days / 365.0) + "年"
        }
    }

    private fun formatOneDecimal(v: Double): String {
        val rounded = Math.round(v * 10) / 10.0
        return if (rounded == Math.floor(rounded)) rounded.toInt().toString() else rounded.toString()
    }
}
