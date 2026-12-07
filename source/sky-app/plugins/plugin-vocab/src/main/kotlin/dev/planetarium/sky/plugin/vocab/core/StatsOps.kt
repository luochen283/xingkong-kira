package dev.planetarium.sky.plugin.vocab.core

import dev.planetarium.sky.plugin.vocab.data.CardView
import dev.planetarium.sky.plugin.vocab.data.DeckCounts
import dev.planetarium.sky.plugin.vocab.data.VocabSchema
import dev.planetarium.sky.plugin.vocab.session.DayIndex

/*
 * 统计（计划附录 A “统计页”）：今日 / 预测 / 保留率 / 各词书进度 / 难词清单。
 */

data class TodayOverview(
    val dayIndex: Long,
    /** 今日还可学的新词（额度剩余与可用新卡取小）。 */
    val toLearn: Int,
    val quotaRemaining: Int,
    val newAvailable: Int,
    val dueNow: Int,
    val learnedToday: Int,
    val reviewedToday: Int,
    val streakDays: Int,
    val hasActiveLearn: Boolean,
    val hasActiveReview: Boolean,
    val hasDecks: Boolean,
)

data class StatsSnapshot(
    val today: TodayOverview,
    val todayAgainRate: Double?,
    val todayDurationMs: Long,
    /** 自明天起 7 天 / 30 天每天的到期张数。 */
    val forecast7: List<Int>,
    val forecast30: List<Int>,
    /** 近 30 天复习（不含学习会话）的回忆率。 */
    val retention30: Double?,
    val reviews30: Int,
    val decks: List<DeckOverview>,
    val totals: DeckCounts,
    val leeches: List<CardView>,
    /** 学习日历（v0.8）：近 [StudyCalendar.WEEKS] 周每个日界日的学习 + 复习记录条数，只含有记录的天。 */
    val calendar: Map<Long, Int> = emptyMap(),
    val calendarActiveDays: Int = 0,
    val calendarTotal: Int = 0,
    /** 各词书近 30 天的复习回忆率与目标保留率（每本词书都有一项，没复习过的次数为 0）。 */
    val deckRetention30: Map<Long, RetentionStat> = emptyMap(),
)

/** 一本词书近 30 天的回忆率：复习次数、回忆成功次数（评分 > 重来）、目标保留率。 */
data class RetentionStat(val reviews: Int, val recalled: Int, val target: Double) {
    val ratio: Double? get() = if (reviews > 0) recalled.toDouble() / reviews else null
}

/** 学习日历里的一格。 */
data class HeatDay(val dayIndex: Long, val count: Int)

/**
 * 学习日历（热力图）的纯逻辑：按日界日计数，排成"列 = 周、行 = 周一到周日"的网格，最后一列是本周（今天之后的格子为空）。
 */
object StudyCalendar {
    const val WEEKS = 12

    /** 周几：0 = 周一 … 6 = 周日（dayIndex 0 = 1970-01-01 是周四）。 */
    fun weekdayOf(dayIndex: Long): Int = Math.floorMod(dayIndex + 3L, 7L).toInt()

    /** 网格覆盖的第一天：本周周一再往前 weeks − 1 个整周。 */
    fun firstDay(todayDay: Long, weeks: Int = WEEKS): Long = todayDay - weekdayOf(todayDay) - 7L * (weeks - 1)

    /** 按周分列；每列 7 格（周一到周日），今天之后的格子为 null。 */
    fun grid(counts: Map<Long, Int>, todayDay: Long, weeks: Int = WEEKS): List<List<HeatDay?>> {
        val first = firstDay(todayDay, weeks)
        return (0 until weeks).map { w ->
            (0 until 7).map { d ->
                val day = first + w * 7L + d
                if (day > todayDay) null else HeatDay(day, counts[day] ?: 0)
            }
        }
    }

    /** 深浅档 0–4：0 = 没学；最大值不超过 4 时直接取次数，否则按当期最大值四等分。 */
    fun level(count: Int, max: Int): Int = when {
        count <= 0 -> 0
        max <= 4 -> count.coerceAtMost(4)
        else -> 1 + ((count - 1) * 4 / max).coerceIn(0, 3)
    }
}

suspend fun VocabService.todayOverview(): TodayOverview {
    val s = settings()
    val t = today(s)
    val counts = repo.deckCounts(t.nowMs, t.nextCutoffMs)
    val learned = repo.countLearnedOnDay(t.dayIndex, null)
    val quota = (s.newPerDay + todayExtraQuota(t.dayIndex) - learned).coerceAtLeast(0)
    val newAvailable = counts.values.sumOf { it.newCards }
    return TodayOverview(
        dayIndex = t.dayIndex,
        toLearn = minOf(quota, newAvailable),
        quotaRemaining = quota,
        newAvailable = newAvailable,
        dueNow = counts.values.sumOf { it.dueNow },
        learnedToday = learned,
        reviewedToday = todayReviewedCount(t),
        streakDays = streakDays(),
        hasActiveLearn = resumeLearn() != null,
        hasActiveReview = resumeReview() != null,
        hasDecks = counts.isNotEmpty() || repo.listDecks().isNotEmpty(),
    )
}

suspend fun VocabService.stats(): StatsSnapshot {
    val s = settings()
    val t = today(s)
    val overview = todayOverview()
    val dayStart = DayIndex.startEpochMs(t.dayIndex, t.cutoffHour, t.zoneOffsetMs)
    val todayStats = repo.logStats(dayStart, t.nextCutoffMs)
    val todayGraded = todayStats.filter { it.kind != VocabSchema.LogKind.LEARN_SESSION }
    val todayCount = todayGraded.sumOf { it.count }
    val todayAgain = todayGraded.filter { it.rating == 1 }.sumOf { it.count }
    val todayDuration = todayStats.sumOf { it.durationMs }

    val forecastStart = t.nextCutoffMs
    val dues = repo.dueTimesBetween(forecastStart, forecastStart + 30L * DayIndex.DAY_MS)
    val buckets = IntArray(30)
    for (due in dues) {
        val idx = ((due - forecastStart) / DayIndex.DAY_MS).toInt()
        if (idx in 0 until 30) buckets[idx]++
    }
    val overdue = repo.dueTimesBetween(0L, forecastStart).size
    val forecast30 = buckets.toList().toMutableList().also { if (it.isNotEmpty()) it[0] = it[0] + overdue }

    // 近 30 个“日界日”（含今天到当前时刻的全部记录）
    val monthStats = repo.logStats(t.nextCutoffMs - 30L * DayIndex.DAY_MS, t.nextCutoffMs)
        .filter { it.kind == VocabSchema.LogKind.REVIEW || it.kind == VocabSchema.LogKind.RELEARN }
    val reviews30 = monthStats.sumOf { it.count }
    val recalled30 = monthStats.filter { it.rating > 1 }.sumOf { it.count }

    val decks = deckOverviews()
    val totals = decks.fold(DeckCounts(0L)) { acc, d ->
        acc.copy(
            notes = acc.notes + d.counts.notes,
            newCards = acc.newCards + d.counts.newCards,
            learning = acc.learning + d.counts.learning,
            review = acc.review + d.counts.review,
            suspended = acc.suspended + d.counts.suspended,
            buried = acc.buried + d.counts.buried,
            dueNow = acc.dueNow + d.counts.dueNow,
        )
    }
    val leeches = repo.cardViews(repo.leechCards(20).map { it.id })

    // 学习日历：从网格第一天的日界起点到下一次日界（含今天到此刻的记录），按日界日在 SQL 里聚合
    val calendarFrom = DayIndex.startEpochMs(StudyCalendar.firstDay(t.dayIndex), t.cutoffHour, t.zoneOffsetMs)
    val calendar = repo.logsPerDay(calendarFrom, t.nextCutoffMs, t.zoneOffsetMs - t.cutoffHour * DayIndex.HOUR_MS)
        .filterValues { it > 0 }

    // 各词书近 30 天回忆率 + 目标保留率（词书覆盖 > 全局）
    val retentionRows = repo.deckRetention(t.nextCutoffMs - 30L * DayIndex.DAY_MS, t.nextCutoffMs).associateBy { it.deckId }
    val deckRetention = decks.associate { d ->
        val row = retentionRows[d.deck.id]
        d.deck.id to RetentionStat(row?.reviews ?: 0, row?.recalled ?: 0, s.fsrsConfig(d.deck).desiredRetention)
    }
    return StatsSnapshot(
        today = overview,
        todayAgainRate = if (todayCount > 0) todayAgain.toDouble() / todayCount else null,
        todayDurationMs = todayDuration,
        forecast7 = forecast30.take(7),
        forecast30 = forecast30,
        retention30 = if (reviews30 > 0) recalled30.toDouble() / reviews30 else null,
        reviews30 = reviews30,
        decks = decks,
        totals = totals,
        leeches = leeches,
        calendar = calendar,
        calendarActiveDays = calendar.size,
        calendarTotal = calendar.values.sum(),
        deckRetention30 = deckRetention,
    )
}
