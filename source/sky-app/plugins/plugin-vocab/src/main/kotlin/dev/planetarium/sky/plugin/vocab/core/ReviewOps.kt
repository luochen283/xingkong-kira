package dev.planetarium.sky.plugin.vocab.core

import dev.planetarium.sky.plugin.vocab.data.Card
import dev.planetarium.sky.plugin.vocab.data.CardJson
import dev.planetarium.sky.plugin.vocab.data.CardView
import dev.planetarium.sky.plugin.vocab.data.Deck
import dev.planetarium.sky.plugin.vocab.data.LeechAction
import dev.planetarium.sky.plugin.vocab.data.ReviewLogEntry
import dev.planetarium.sky.plugin.vocab.data.SessionRow
import dev.planetarium.sky.plugin.vocab.data.VocabKeys
import dev.planetarium.sky.plugin.vocab.data.VocabSchema
import dev.planetarium.sky.plugin.vocab.data.VocabSettingsSnapshot
import dev.planetarium.sky.plugin.vocab.data.abandonActiveSessions
import dev.planetarium.sky.plugin.vocab.data.buryCard
import dev.planetarium.sky.plugin.vocab.data.countPracticeCandidates
import dev.planetarium.sky.plugin.vocab.data.deleteLog
import dev.planetarium.sky.plugin.vocab.data.finishSession
import dev.planetarium.sky.plugin.vocab.data.insertLog
import dev.planetarium.sky.plugin.vocab.data.insertSession
import dev.planetarium.sky.plugin.vocab.data.pruneFinishedSessions
import dev.planetarium.sky.plugin.vocab.data.selectCard
import dev.planetarium.sky.plugin.vocab.data.selectForgottenCandidates
import dev.planetarium.sky.plugin.vocab.data.selectLastLog
import dev.planetarium.sky.plugin.vocab.data.selectLogsForCardAsc
import dev.planetarium.sky.plugin.vocab.data.selectNote
import dev.planetarium.sky.plugin.vocab.data.selectPracticeCandidates
import dev.planetarium.sky.plugin.vocab.data.selectReviewCandidates
import dev.planetarium.sky.plugin.vocab.data.setCardsQueue
import dev.planetarium.sky.plugin.vocab.data.setNoteStarred
import dev.planetarium.sky.plugin.vocab.data.setNoteTags
import dev.planetarium.sky.plugin.vocab.data.unburyExpired
import dev.planetarium.sky.plugin.vocab.data.updateCard
import dev.planetarium.sky.plugin.vocab.data.updateSessionState
import dev.planetarium.sky.plugin.vocab.fsrs.FsrsCard
import dev.planetarium.sky.plugin.vocab.fsrs.FsrsRating
import dev.planetarium.sky.plugin.vocab.fsrs.FsrsScheduler
import dev.planetarium.sky.plugin.vocab.fsrs.FsrsState
import dev.planetarium.sky.plugin.vocab.session.CardQueue
import dev.planetarium.sky.plugin.vocab.session.DayIndex
import dev.planetarium.sky.plugin.vocab.session.ReviewMode
import dev.planetarium.sky.plugin.vocab.session.ReviewOrder
import dev.planetarium.sky.plugin.vocab.session.ReviewQueueBuilder
import dev.planetarium.sky.plugin.vocab.session.ReviewQueueResult
import dev.planetarium.sky.plugin.vocab.session.ReviewSessionEngine
import dev.planetarium.sky.plugin.vocab.session.ReviewSessionState
import dev.planetarium.sky.pluginapi.PluginSqlTransaction

/*
 * 复习会话用例（计划第 5 节）：队列构成 → 翻面 → 四按钮评分（预览间隔）→ 撤销 / 暂停 / 搁置 / 难词。
 * 每次评分 = 一个事务：更新 vocab_cards、插入 vocab_review_log（含 prev_card_json）、重写会话检查点。
 *
 * 自定义学习（第 5.6 节）复用同一套会话：提前复习 / 遗忘回顾是真实复习（只是候选集不同、不受每日上限约束）；
 * 随机抽查只练不记——不改卡片、不写日志、不算连续天数与每日目标，答错的卡排到队尾再来。
 */

data class ReviewPrep(
    val decks: List<Deck>,
    val deck: Deck?,
    val dueNow: Int,
    val truncatedByLimit: Int,
    val active: ReviewSessionHandle?,
)

data class ReviewSessionHandle(
    val sessionId: Long,
    val deck: Deck?,
    val state: ReviewSessionState,
    val current: CardView?,
    /** 四个评分按钮的预计间隔（毫秒，不含模糊）。 */
    val preview: Map<FsrsRating, Long>,
    val retrievability: Double?,
) {
    val isFinished: Boolean get() = state.finished || (current == null && state.remaining == 0)
    val mode: ReviewMode get() = state.mode
}

data class ReviewSummary(
    val sessionId: Long,
    /** 作答次数（抽查时同一张卡可能作答多次）。 */
    val reviewed: Int,
    val againCount: Int,
    val durationMs: Long,
    val dueTomorrow: Int,
    val truncated: Int,
    val mode: ReviewMode = ReviewMode.NORMAL,
    /** 涉及的不同卡片张数。 */
    val cards: Int = reviewed,
)

/** 自定义学习的三种方式（第 5.6 节）。 */
sealed interface CustomStudy {
    /** 提前复习：把未来 [days] 天内到期的复习卡一并复习，真实评分，不受每日上限约束。 */
    data class Ahead(val days: Int) : CustomStudy

    /** 遗忘回顾：最近 [days] 天评过「重来」的卡，真实评分。 */
    data class Forgotten(val days: Int) : CustomStudy

    /** 随机抽查：范围内随机 [count] 张（含新卡），可只抽收藏 / 只抽某个标签，只练不记。 */
    data class Practice(val count: Int, val starredOnly: Boolean = false, val tag: String? = null) : CustomStudy
}

data class CustomStudyCounts(val aheadDue: Int, val forgotten: Int, val practicePool: Int)

/** 自定义学习面板上次使用的参数（kv 持久化）。 */
data class CustomStudyDefaults(
    val aheadDays: Int = 1,
    val forgottenDays: Int = 7,
    val practiceCount: Int = 20,
    val starredOnly: Boolean = false,
    val practiceTag: String? = null,
)

const val CUSTOM_STUDY_MAX_DAYS: Int = 60
const val CUSTOM_STUDY_MAX_PRACTICE: Int = 500

suspend fun VocabService.customStudyDefaults(): CustomStudyDefaults = CustomStudyDefaults(
    aheadDays = (context.kv.getLong(VocabKeys.CUSTOM_AHEAD_DAYS) ?: 1L).toInt().coerceIn(1, CUSTOM_STUDY_MAX_DAYS),
    forgottenDays = (context.kv.getLong(VocabKeys.CUSTOM_FORGOTTEN_DAYS) ?: 7L).toInt().coerceIn(1, CUSTOM_STUDY_MAX_DAYS),
    practiceCount = (context.kv.getLong(VocabKeys.CUSTOM_PRACTICE_COUNT) ?: 20L).toInt().coerceIn(1, CUSTOM_STUDY_MAX_PRACTICE),
    starredOnly = context.kv.getBoolean(VocabKeys.CUSTOM_PRACTICE_STARRED) ?: false,
    practiceTag = context.kv.getString(VocabKeys.CUSTOM_PRACTICE_TAG)?.trim()?.ifEmpty { null },
)

suspend fun VocabService.saveCustomStudyDefaults(d: CustomStudyDefaults) {
    context.kv.putLong(VocabKeys.CUSTOM_AHEAD_DAYS, d.aheadDays.coerceIn(1, CUSTOM_STUDY_MAX_DAYS).toLong())
    context.kv.putLong(VocabKeys.CUSTOM_FORGOTTEN_DAYS, d.forgottenDays.coerceIn(1, CUSTOM_STUDY_MAX_DAYS).toLong())
    context.kv.putLong(VocabKeys.CUSTOM_PRACTICE_COUNT, d.practiceCount.coerceIn(1, CUSTOM_STUDY_MAX_PRACTICE).toLong())
    context.kv.putBoolean(VocabKeys.CUSTOM_PRACTICE_STARRED, d.starredOnly)
    val tag = d.practiceTag?.trim().orEmpty()
    if (tag.isEmpty()) context.kv.remove(VocabKeys.CUSTOM_PRACTICE_TAG) else context.kv.putString(VocabKeys.CUSTOM_PRACTICE_TAG, tag)
}

/** 自定义学习面板的三个数字：N 天内到期、最近 N 天遗忘、可抽查总数。 */
suspend fun VocabService.customStudyCounts(deckId: Long?, d: CustomStudyDefaults): CustomStudyCounts {
    val s = settings()
    val t = today(s)
    val deck = deckId?.let { repo.getDeck(it) }
    val ahead = buildQueue(s, t, deck, aheadDays = d.aheadDays, ignoreLimit = true).all.size
    val sched = scheduler(s, deck)
    val (forgotten, pool) = repo.tx {
        val f = ReviewQueueBuilder.buildAll(
            selectForgottenCandidates(deck?.id, t.nowMs - d.forgottenDays * DayIndex.DAY_MS),
            t.nowMs,
            ReviewOrder.DUE_FIRST,
            sched,
        ).all.size
        f to countPracticeCandidates(deck?.id, d.starredOnly, d.practiceTag)
    }
    return CustomStudyCounts(aheadDue = ahead, forgotten = forgotten, practicePool = pool)
}

suspend fun VocabService.reviewPrep(preferredDeckId: Long?): ReviewPrep {
    val s = settings()
    val t = today(s)
    val decks = repo.listDecks().filterNot { it.archived }
    val deck = decks.firstOrNull { it.id == preferredDeckId }
    repo.tx { unburyExpired(t.dayIndex) }
    val queue = buildQueue(s, t, deck)
    return ReviewPrep(
        decks = decks,
        deck = deck,
        dueNow = queue.all.size,
        truncatedByLimit = queue.truncated,
        active = resumeReview(),
    )
}

private suspend fun VocabService.buildQueue(
    s: VocabSettingsSnapshot,
    t: TodayContext,
    deck: Deck?,
    aheadDays: Int = 0,
    ignoreLimit: Boolean = false,
): ReviewQueueResult {
    val reviewedToday = todayReviewedCount(t)
    val limit = if (ignoreLimit) null else s.reviewLimitFor(deck)?.let { (it - reviewedToday).coerceAtLeast(0) }
    val sched = scheduler(s, deck)
    val beforeMs = t.nextCutoffMs + aheadDays.coerceAtLeast(0) * DayIndex.DAY_MS
    return repo.tx {
        val candidates = selectReviewCandidates(deck?.id, beforeMs)
        ReviewQueueBuilder.build(
            candidates = candidates,
            nowMs = t.nowMs,
            todayIndex = t.dayIndex,
            cutoffHour = t.cutoffHour,
            zoneOffsetMs = t.zoneOffsetMs,
            order = s.reviewOrderFor(deck),
            dailyLimit = limit,
            scheduler = sched,
            seed = t.nowMs,
            aheadDays = aheadDays,
        )
    }
}

/** 开始复习；[custom] 为 null 时是普通的到期复习。 */
suspend fun VocabService.startReview(deckId: Long?, custom: CustomStudy? = null): ReviewSessionHandle {
    val s = settings()
    val t = today(s)
    val deck = deckId?.let { repo.getDeck(it) }
    repo.tx { unburyExpired(t.dayIndex) }
    val plan: Triple<ReviewQueueResult, ReviewMode, Int> = when (custom) {
        null -> {
            val q = buildQueue(s, t, deck)
            if (q.isEmpty) throw VocabException("现在没有到期的卡片")
            Triple(q, ReviewMode.NORMAL, 0)
        }
        is CustomStudy.Ahead -> {
            val days = custom.days.coerceIn(1, CUSTOM_STUDY_MAX_DAYS)
            val q = buildQueue(s, t, deck, aheadDays = days, ignoreLimit = true)
            if (q.isEmpty) throw VocabException("未来 $days 天内没有到期的卡片")
            Triple(q, ReviewMode.AHEAD, days)
        }
        is CustomStudy.Forgotten -> {
            val days = custom.days.coerceIn(1, CUSTOM_STUDY_MAX_DAYS)
            val sched = scheduler(s, deck)
            val q = repo.tx {
                ReviewQueueBuilder.buildAll(
                    selectForgottenCandidates(deck?.id, t.nowMs - days * DayIndex.DAY_MS),
                    t.nowMs,
                    s.reviewOrderFor(deck),
                    sched,
                    seed = t.nowMs,
                )
            }
            if (q.isEmpty) throw VocabException("最近 $days 天没有评过「重来」的卡片")
            Triple(q, ReviewMode.FORGOTTEN, days)
        }
        is CustomStudy.Practice -> {
            val count = custom.count.coerceIn(1, CUSTOM_STUDY_MAX_PRACTICE)
            val sched = scheduler(s, deck)
            val q = repo.tx {
                ReviewQueueBuilder.buildAll(
                    selectPracticeCandidates(deck?.id, custom.starredOnly, custom.tag),
                    t.nowMs,
                    ReviewOrder.RANDOM,
                    sched,
                    seed = t.nowMs,
                    allowNew = true,
                    limit = count,
                )
            }
            if (q.isEmpty) {
                throw VocabException(
                    when {
                        !custom.tag.isNullOrBlank() -> "范围内没有带标签「${custom.tag}」的卡片"
                        custom.starredOnly -> "范围内没有收藏的词条"
                        else -> "范围内没有可抽查的卡片"
                    },
                )
            }
            Triple(q, ReviewMode.PRACTICE, count)
        }
    }
    val (queue, mode, param) = plan
    val state = ReviewSessionEngine.start(deck?.id, t.nowMs, queue.all, queue.truncated, mode, param)
    val sessionId = repo.tx {
        abandonActiveSessions(SessionRow.KIND_REVIEW, t.nowMs)
        pruneFinishedSessions(t.nowMs - SESSION_RETENTION_MS)
        insertSession(SessionRow.KIND_REVIEW, deck?.id, t.dayIndex, t.nowMs, ReviewSessionEngine.toJson(state))
    }
    context.kv.putLong(VocabKeys.ACTIVE_REVIEW_SESSION, sessionId)
    if (deck != null) settingsStore.putLastDeck(deck.id)
    return buildHandle(sessionId, deck, state, s, t)
}

suspend fun VocabService.resumeReview(): ReviewSessionHandle? {
    val id = context.kv.getLong(VocabKeys.ACTIVE_REVIEW_SESSION) ?: repo.activeSession(SessionRow.KIND_REVIEW)?.id ?: return null
    val row = repo.getSession(id)
    if (row == null || row.kind != SessionRow.KIND_REVIEW || row.finishedMs != null) {
        context.kv.remove(VocabKeys.ACTIVE_REVIEW_SESSION)
        return null
    }
    val state = runCatching { ReviewSessionEngine.fromJson(row.stateJson) }.getOrElse {
        context.kv.remove(VocabKeys.ACTIVE_REVIEW_SESSION)
        return null
    }
    if (state.finished) {
        context.kv.remove(VocabKeys.ACTIVE_REVIEW_SESSION)
        return null
    }
    val s = settings()
    val t = today(s)
    val deck = row.deckId?.let { repo.getDeck(it) }
    return buildHandle(id, deck, state, s, t)
}

private suspend fun VocabService.buildHandle(
    sessionId: Long,
    deck: Deck?,
    stateIn: ReviewSessionState,
    s: VocabSettingsSnapshot,
    t: TodayContext,
): ReviewSessionHandle {
    var state = stateIn
    var view: CardView? = null
    // 跳过已被删除 / 暂停的卡
    while (true) {
        val currentId = state.currentCardId ?: break
        val v = repo.cardViews(listOf(currentId)).firstOrNull()
        if (v != null && v.card.queue != CardQueue.SUSPENDED) {
            view = v
            break
        }
        state = ReviewSessionEngine.dropCurrent(state, t.nowMs)
    }
    if (state != stateIn) repo.tx { updateSessionState(sessionId, ReviewSessionEngine.toJson(state)) }
    val cardDeck = view?.let { v -> repo.getDeck(v.note.deckId) } ?: deck
    val scheduler = scheduler(s, cardDeck)
    val preview = if (state.isPractice) emptyMap() else view?.let { scheduler.previewIntervals(it.card.fsrs, t.nowMs) } ?: emptyMap()
    val retrievability = view?.takeUnless { it.card.fsrs.isNew }?.let { scheduler.retrievability(it.card.fsrs, t.nowMs) }
    return ReviewSessionHandle(sessionId, deck, state, view, preview, retrievability)
}

suspend fun VocabService.reviewShowAnswer(h: ReviewSessionHandle): ReviewSessionHandle {
    val state = ReviewSessionEngine.showAnswer(h.state)
    repo.tx { updateSessionState(h.sessionId, ReviewSessionEngine.toJson(state)) }
    return h.copy(state = state)
}

/** 评分（计划第 5.3 节）。抽查模式只推进会话，不改卡片、不写日志。 */
suspend fun VocabService.reviewGrade(h: ReviewSessionHandle, rating: FsrsRating, durationMs: Long? = null): ReviewSessionHandle {
    val current = h.current ?: throw VocabException("没有正在复习的卡片")
    val s = settings()
    val t = today(s)
    if (h.state.isPractice) {
        val state = ReviewSessionEngine.afterGrade(h.state, current.card.id, rating, newDueMs = 0L, stillStepping = false, nowMs = t.nowMs, durationMs = durationMs)
        repo.tx { updateSessionState(h.sessionId, ReviewSessionEngine.toJson(state)) }
        return buildHandle(h.sessionId, h.deck, state, s, t)
    }
    val scheduler = scheduler(s, repo.getDeck(current.note.deckId))
    var leechHit = false
    val nextState = repo.tx {
        val card = selectCard(current.card.id) ?: throw VocabException("卡片已被删除")
        val outcome = gradeCard(card, rating, scheduler, s, t, durationMs)
        leechHit = outcome.leechTriggered
        if (outcome.leechTriggered) {
            selectNote(card.noteId)?.let { note ->
                if (VocabService.LEECH_TAG !in note.tagList) setNoteTags(note.id, (note.tagList + VocabService.LEECH_TAG).joinToString(" "), t.nowMs)
            }
        }
        val stillStepping = outcome.card.fsrs.state != FsrsState.REVIEW && outcome.card.queue != CardQueue.SUSPENDED
        val state = ReviewSessionEngine.afterGrade(h.state, card.id, rating, outcome.card.fsrs.dueEpochMs, stillStepping, t.nowMs, durationMs)
        updateSessionState(h.sessionId, ReviewSessionEngine.toJson(state))
        state
    }
    if (leechHit) {
        events.leechDetected(word = current.note.word, lapses = current.card.lapses + 1)
    }
    return buildHandle(h.sessionId, h.deck, nextState, s, t)
}

/** 撤销上一次评分：恢复 prev_card_json 并删除该条日志，同一事务（计划第 5.2 节）。抽查模式只回退会话。 */
suspend fun VocabService.reviewUndo(h: ReviewSessionHandle): ReviewSessionHandle {
    val s = settings()
    val t = today(s)
    if (h.state.isPractice) {
        val state = ReviewSessionEngine.undo(h.state) ?: throw VocabException("没有可撤销的评分")
        repo.tx { updateSessionState(h.sessionId, ReviewSessionEngine.toJson(state)) }
        return buildHandle(h.sessionId, h.deck, state, s, t)
    }
    val nextState = repo.tx {
        val last = h.state.history.lastOrNull() ?: throw VocabException("没有可撤销的评分")
        val card = selectCard(last.cardId) ?: throw VocabException("卡片已被删除")
        val log = selectLastLog(last.cardId) ?: throw VocabException("找不到上一条评分记录")
        val restored = CardJson.decode(log.prevCardJson, card.id, card.noteId, card.direction)
        updateCard(restored)
        deleteLog(log.id)
        val state = ReviewSessionEngine.undo(h.state) ?: throw VocabException("没有可撤销的评分")
        updateSessionState(h.sessionId, ReviewSessionEngine.toJson(state))
        state
    }
    return buildHandle(h.sessionId, h.deck, nextState, s, t)
}

/** 搁置到明天。 */
suspend fun VocabService.reviewBury(h: ReviewSessionHandle): ReviewSessionHandle =
    dropCurrent(h) { cardId, t -> buryCard(cardId, t.dayIndex) }

/** 暂停此卡。 */
suspend fun VocabService.reviewSuspend(h: ReviewSessionHandle): ReviewSessionHandle =
    dropCurrent(h) { cardId, _ -> setCardsQueue(listOf(cardId), CardQueue.SUSPENDED) }

suspend fun VocabService.reviewToggleStar(h: ReviewSessionHandle): ReviewSessionHandle {
    val current = h.current ?: return h
    repo.tx { setNoteStarred(current.note.id, !current.note.starred, nowMs()) }
    val s = settings()
    return buildHandle(h.sessionId, h.deck, h.state, s, today(s))
}

/** 词条被编辑后刷新当前卡。 */
suspend fun VocabService.refreshReview(h: ReviewSessionHandle): ReviewSessionHandle {
    val s = settings()
    return buildHandle(h.sessionId, h.deck, h.state, s, today(s))
}

private suspend fun VocabService.dropCurrent(h: ReviewSessionHandle, action: PluginSqlTransaction.(Long, TodayContext) -> Unit): ReviewSessionHandle {
    val current = h.current ?: throw VocabException("没有正在复习的卡片")
    val s = settings()
    val t = today(s)
    val nextState = repo.tx {
        action(current.card.id, t)
        val state = ReviewSessionEngine.dropCurrent(h.state, t.nowMs)
        updateSessionState(h.sessionId, ReviewSessionEngine.toJson(state))
        state
    }
    return buildHandle(h.sessionId, h.deck, nextState, s, t)
}

suspend fun VocabService.finishReview(h: ReviewSessionHandle): ReviewSummary {
    val s = settings()
    val t = today(s)
    val row = repo.getSession(h.sessionId)
    val state = ReviewSessionEngine.finish(h.state)
    repo.tx { finishSession(h.sessionId, t.nowMs, ReviewSessionEngine.toJson(state)) }
    context.kv.remove(VocabKeys.ACTIVE_REVIEW_SESSION)
    val durationMs = (t.nowMs - (row?.startedMs ?: t.nowMs)).coerceAtLeast(0L)
    // 抽查不是真实复习：不报事件、不算连续天数与每日目标
    if (state.gradedCount > 0 && !state.isPractice) {
        events.sessionFinished(
            kind = "review",
            cards = state.gradedCount,
            againCount = state.againCount,
            durationSec = durationMs / 1000L,
            deck = h.deck?.name ?: "全部词书",
        )
        touchStreak(t.dayIndex)
        checkDailyGoal(t, s)
    }
    val tomorrowStart = t.nextCutoffMs
    val dueTomorrow = repo.dueTimesBetween(0L, tomorrowStart + DayIndex.DAY_MS).size
    return ReviewSummary(
        sessionId = h.sessionId,
        reviewed = state.gradedCount,
        againCount = state.againCount,
        durationMs = durationMs,
        dueTomorrow = dueTomorrow,
        truncated = state.truncated,
        mode = state.mode,
        cards = state.distinctGradedCount,
    )
}

// ----------------------------------------------------------------------
// 卡片信息 / 重排
// ----------------------------------------------------------------------

data class CardInfo(
    val view: CardView,
    val retrievability: Double?,
    val preview: Map<FsrsRating, Long>,
    val logs: List<ReviewLogEntry>,
)

suspend fun VocabService.cardInfo(cardId: Long): CardInfo? {
    val view = repo.cardViews(listOf(cardId)).firstOrNull() ?: return null
    val s = settings()
    val t = today(s)
    val scheduler = scheduler(s, repo.getDeck(view.note.deckId))
    return CardInfo(
        view = view,
        retrievability = if (view.card.fsrs.isNew) null else scheduler.retrievability(view.card.fsrs, t.nowMs),
        preview = scheduler.previewIntervals(view.card.fsrs, t.nowMs),
        logs = repo.logsForCard(cardId, 50),
    )
}

/**
 * 用当前参数按日志重放所有卡片（计划第 6.5 节第 3 步，等价 py-fsrs `reschedule_card`）。
 * 每 200 张一个事务；返回重排张数。暂停 / 搁置的卡只更新记忆状态，不改队列。
 */
suspend fun VocabService.rescheduleAllCards(): Int {
    val s = settings()
    val decks = repo.listDecks().associateBy { it.id }
    val notes = repo.allNotes().associateBy { it.id }
    val cards = repo.allCards().filter { !it.fsrs.isNew }
    var count = 0
    cards.chunked(200).forEach { chunk ->
        repo.tx {
            for (card in chunk) {
                val deck = notes[card.noteId]?.let { decks[it.deckId] }
                val scheduler = FsrsScheduler(s.fsrsConfig(deck).copy(enableFuzz = false))
                val logs = selectLogsForCardAsc(card.id)
                if (logs.isEmpty()) continue
                var fsrs = FsrsCard.newCard(logs.first().reviewMs)
                for (log in logs) {
                    val rating = FsrsRating.entries.firstOrNull { it.value == log.rating } ?: continue
                    fsrs = scheduler.review(fsrs, rating, log.reviewMs).card
                }
                val queue = when (card.queue) {
                    CardQueue.SUSPENDED, CardQueue.BURIED -> card.queue
                    else -> CardQueue.forState(fsrs.state)
                }
                updateCard(card.copy(fsrs = fsrs, queue = queue))
                count++
            }
        }
    }
    return count
}

// ----------------------------------------------------------------------

internal data class GradeOutcome(val card: Card, val leechTriggered: Boolean)

/** 对一张卡评分并落库（cards + review_log）。供复习会话与管道 / 测试复用。 */
internal fun PluginSqlTransaction.gradeCard(
    card: Card,
    rating: FsrsRating,
    scheduler: FsrsScheduler,
    s: VocabSettingsSnapshot,
    t: TodayContext,
    durationMs: Long?,
): GradeOutcome {
    val result = scheduler.review(card.fsrs, rating, t.nowMs, durationMs)
    val wasReview = card.fsrs.state == FsrsState.REVIEW
    val lapses = if (rating == FsrsRating.AGAIN && wasReview) card.lapses + 1 else card.lapses
    val threshold = s.leechThreshold.coerceAtLeast(1)
    val leechTriggered = rating == FsrsRating.AGAIN && wasReview &&
        (lapses == threshold || (lapses > threshold && (lapses - threshold) % maxOf(1, threshold / 2) == 0))
    val queue = when {
        leechTriggered && s.leechAction == LeechAction.SUSPEND -> CardQueue.SUSPENDED
        else -> CardQueue.forState(result.card.state)
    }
    val updated = card.copy(
        fsrs = result.card,
        queue = queue,
        reps = card.reps + 1,
        lapses = lapses,
        leech = card.leech || leechTriggered,
        buriedUntilDay = null,
    )
    updateCard(updated)
    val kind = when {
        card.fsrs.isNew -> VocabSchema.LogKind.LEARN
        card.fsrs.state == FsrsState.REVIEW -> VocabSchema.LogKind.REVIEW
        card.fsrs.state == FsrsState.RELEARNING -> VocabSchema.LogKind.RELEARN
        else -> VocabSchema.LogKind.LEARN
    }
    val last = card.fsrs.lastReviewEpochMs
    insertLog(
        ReviewLogEntry(
            id = 0L,
            cardId = card.id,
            reviewMs = t.nowMs,
            rating = rating.value,
            kind = kind,
            stateBefore = card.fsrs.state.name,
            optimizerState = result.log.optimizerState,
            scheduledMs = if (last == null) 0L else (card.fsrs.dueEpochMs - last).coerceAtLeast(0L),
            elapsedMs = if (last == null) 0L else (t.nowMs - last).coerceAtLeast(0L),
            durationMs = durationMs,
            stabilityAfter = result.card.stability,
            difficultyAfter = result.card.difficulty,
            prevCardJson = CardJson.encode(card),
        ),
    )
    return GradeOutcome(updated, leechTriggered)
}

private const val SESSION_RETENTION_MS: Long = 30L * 86_400_000L
