package dev.planetarium.sky.plugin.vocab.session

import kotlin.random.Random

/** 学习排序方式（构思第 2 条）。手动排序写入 manual_order 后与 DECK_ORDER 共用。 */
enum class LearnOrder {
    DECK_ORDER,
    RANDOM,
    ALPHABETICAL,
    NEWEST_FIRST,
    OLDEST_FIRST,
    STARRED_FIRST,
    BY_TAG,
}

data class LearnCandidate(
    val cardId: Long,
    val word: String,
    val createdAtMs: Long,
    val manualOrder: Long,
    val starred: Boolean,
    val tags: String = "",
) {
    val firstTag: String get() = tags.trim().split(Regex("\\s+")).firstOrNull().orEmpty()
}

object LearnOrdering {

    fun order(candidates: List<LearnCandidate>, mode: LearnOrder, seed: Long = 0L): List<LearnCandidate> = when (mode) {
        LearnOrder.DECK_ORDER -> candidates.sortedWith(compareBy({ it.manualOrder }, { it.cardId }))
        LearnOrder.RANDOM -> candidates.shuffled(Random(seed))
        LearnOrder.ALPHABETICAL -> candidates.sortedWith(
            compareBy<LearnCandidate, String>(String.CASE_INSENSITIVE_ORDER) { it.word }.thenBy { it.cardId },
        )
        LearnOrder.NEWEST_FIRST -> candidates.sortedWith(compareByDescending<LearnCandidate> { it.createdAtMs }.thenBy { it.cardId })
        LearnOrder.OLDEST_FIRST -> candidates.sortedWith(compareBy({ it.createdAtMs }, { it.cardId }))
        LearnOrder.STARRED_FIRST -> candidates.sortedWith(
            compareByDescending<LearnCandidate> { it.starred }.thenBy { it.manualOrder }.thenBy { it.cardId },
        )
        LearnOrder.BY_TAG -> candidates.sortedWith(compareBy({ it.firstTag }, { it.manualOrder }, { it.cardId }))
    }

    /** 取今日额度内的卡片 id。 */
    fun pick(candidates: List<LearnCandidate>, mode: LearnOrder, quota: Int, seed: Long = 0L): List<Long> {
        require(quota >= 0) { "额度不能为负" }
        return order(candidates, mode, seed).take(quota).map { it.cardId }
    }
}
