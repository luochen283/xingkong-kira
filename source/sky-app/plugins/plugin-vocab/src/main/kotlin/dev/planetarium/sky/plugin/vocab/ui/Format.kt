package dev.planetarium.sky.plugin.vocab.ui

import dev.planetarium.sky.plugin.vocab.data.LearnMode
import dev.planetarium.sky.plugin.vocab.data.LeechAction
import dev.planetarium.sky.plugin.vocab.data.NoteSort
import dev.planetarium.sky.plugin.vocab.fsrs.FsrsRating
import dev.planetarium.sky.plugin.vocab.fsrs.FsrsState
import dev.planetarium.sky.plugin.vocab.session.CardQueue
import dev.planetarium.sky.plugin.vocab.session.LearnOrder
import dev.planetarium.sky.plugin.vocab.session.ListColumn
import dev.planetarium.sky.plugin.vocab.session.MaskMode
import dev.planetarium.sky.plugin.vocab.session.ReviewOrder
import dev.planetarium.sky.plugin.vocab.session.ReviewQueueBuilder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 平实中文文案与格式化（AGENTS.md 红线 8）。 */
internal object Format {

    fun interval(ms: Long): String = ReviewQueueBuilder.formatInterval(ms)

    fun dateTime(ms: Long): String = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(ms))

    fun shortDateTime(ms: Long): String = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(ms))

    fun due(dueMs: Long, nowMs: Long): String {
        val diff = dueMs - nowMs
        return when {
            diff <= 0 -> "已到期"
            diff < 3_600_000L -> "${(diff / 60_000L).coerceAtLeast(1)} 分钟后"
            diff < 86_400_000L -> "${diff / 3_600_000L} 小时后"
            else -> "${diff / 86_400_000L} 天后（${shortDateTime(dueMs)}）"
        }
    }

    fun duration(ms: Long): String {
        val totalSec = ms / 1000L
        val min = totalSec / 60L
        val sec = totalSec % 60L
        return if (min > 0) "$min 分 $sec 秒" else "$sec 秒"
    }

    fun percent(ratio: Double?): String = if (ratio == null) "—" else "${(ratio * 100).toInt()}%"

    fun oneDecimal(v: Double?): String = if (v == null) "—" else String.format(Locale.ROOT, "%.1f", v)

    fun twoDecimal(v: Double?): String = if (v == null) "—" else String.format(Locale.ROOT, "%.2f", v)

    fun mask(mode: MaskMode): String = when (mode) {
        MaskMode.NONE -> "不遮盖"
        MaskMode.WORD_ONLY -> "遮单词"
        MaskMode.MEANING_ONLY -> "遮释义"
        MaskMode.READING_ONLY -> "遮读音"
        MaskMode.ALL -> "全部遮盖"
    }

    fun column(column: ListColumn): String = when (column) {
        ListColumn.WORD -> "单词"
        ListColumn.READING -> "读音"
        ListColumn.MEANING -> "释义"
    }

    fun learnOrder(order: LearnOrder): String = when (order) {
        LearnOrder.DECK_ORDER -> "词书顺序"
        LearnOrder.RANDOM -> "随机"
        LearnOrder.ALPHABETICAL -> "字母 / 假名顺序"
        LearnOrder.NEWEST_FIRST -> "最近添加优先"
        LearnOrder.OLDEST_FIRST -> "最早添加优先"
        LearnOrder.STARRED_FIRST -> "收藏优先"
        LearnOrder.BY_TAG -> "按标签分组"
    }

    fun reviewOrder(order: ReviewOrder): String = when (order) {
        ReviewOrder.DUE_FIRST -> "到期先后"
        ReviewOrder.RANDOM -> "随机"
        ReviewOrder.RETRIEVABILITY_ASC -> "最易遗忘优先"
        ReviewOrder.DIFFICULTY_DESC -> "难度优先"
        ReviewOrder.DECK_ORDER -> "词书顺序"
    }

    fun noteSort(sort: NoteSort): String = when (sort) {
        NoteSort.MANUAL -> "词书顺序"
        NoteSort.ALPHABETICAL -> "字母顺序"
        NoteSort.NEWEST -> "最近添加"
        NoteSort.STARRED -> "收藏优先"
    }

    fun queue(queue: CardQueue): String = when (queue) {
        CardQueue.NEW -> "新卡"
        CardQueue.LEARNING -> "学习中"
        CardQueue.REVIEW -> "复习"
        CardQueue.RELEARNING -> "重学中"
        CardQueue.SUSPENDED -> "已暂停"
        CardQueue.BURIED -> "已搁置"
    }

    fun state(state: FsrsState): String = when (state) {
        FsrsState.LEARNING -> "学习"
        FsrsState.REVIEW -> "复习"
        FsrsState.RELEARNING -> "重学"
    }

    fun rating(rating: FsrsRating): String = when (rating) {
        FsrsRating.AGAIN -> "重来"
        FsrsRating.HARD -> "困难"
        FsrsRating.GOOD -> "良好"
        FsrsRating.EASY -> "简单"
    }

    fun ratingValue(value: Int): String = FsrsRating.entries.firstOrNull { it.value == value }?.let { rating(it) } ?: value.toString()

    fun direction(direction: String): String = when (direction) {
        "forward" -> "正向（词 → 义）"
        "reverse" -> "反向（义 → 词）"
        "reading" -> "读音（读音 → 词）"
        else -> direction
    }

    fun learnMode(mode: LearnMode): String = when (mode) {
        LearnMode.DIRECT -> "直接毕业（推荐）"
        LearnMode.ANKI_STEPS -> "Anki 学习步"
    }

    fun leechAction(action: LeechAction): String = when (action) {
        LeechAction.SUSPEND -> "标记并暂停"
        LeechAction.TAG_ONLY -> "仅标记"
    }

    fun logKind(kind: String): String = when (kind) {
        "learn_session" -> "学习会话"
        "learn" -> "学习"
        "review" -> "复习"
        "relearn" -> "重学"
        "manual" -> "手动"
        else -> kind
    }

    fun kb(bytes: Int): String = if (bytes < 1024) "$bytes B" else "${bytes / 1024} KB"
}
