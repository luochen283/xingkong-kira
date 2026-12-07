package dev.planetarium.sky.plugin.vocab.core

import dev.planetarium.sky.plugin.vocab.data.CardJson
import dev.planetarium.sky.plugin.vocab.data.CardView
import dev.planetarium.sky.plugin.vocab.data.Deck
import dev.planetarium.sky.plugin.vocab.data.ReviewLogEntry
import dev.planetarium.sky.plugin.vocab.data.SessionRow
import dev.planetarium.sky.plugin.vocab.data.VocabKeys
import dev.planetarium.sky.plugin.vocab.data.VocabSchema
import dev.planetarium.sky.plugin.vocab.data.finishSession
import dev.planetarium.sky.plugin.vocab.data.insertLog
import dev.planetarium.sky.plugin.vocab.data.insertSession
import dev.planetarium.sky.plugin.vocab.data.selectCard
import dev.planetarium.sky.plugin.vocab.data.selectLearnCandidates
import dev.planetarium.sky.plugin.vocab.data.setCardsQueue
import dev.planetarium.sky.plugin.vocab.data.updateCard
import dev.planetarium.sky.plugin.vocab.data.updateSessionState
import dev.planetarium.sky.plugin.vocab.data.abandonActiveSessions
import dev.planetarium.sky.plugin.vocab.fsrs.FsrsScheduler
import dev.planetarium.sky.plugin.vocab.session.CardQueue
import dev.planetarium.sky.plugin.vocab.session.Graduation
import dev.planetarium.sky.plugin.vocab.session.LearnOrder
import dev.planetarium.sky.plugin.vocab.session.LearnOrdering
import dev.planetarium.sky.plugin.vocab.session.LearnSessionEngine
import dev.planetarium.sky.plugin.vocab.session.LearnSessionState
import dev.planetarium.sky.plugin.vocab.session.LearnTransition
import dev.planetarium.sky.plugin.vocab.session.ListColumn
import dev.planetarium.sky.plugin.vocab.session.MaskMode
import dev.planetarium.sky.pluginapi.PluginSqlTransaction

/*
 * 学习会话用例（计划第 4 节）：建立 → 词卡阶段 → 列式自测 → 补学 → 首次评分毕业。
 * 每一步都把状态机 JSON 重写进 vocab_sessions，毕业的卡在同一事务里更新 cards + 写 review_log。
 */

/** 学习准备页需要的数据。 */
data class LearnPrep(
    val decks: List<Deck>,
    val deck: Deck?,
    /** 今日剩余额度（含临时追加），不会低于 0。 */
    val quotaRemaining: Int,
    val newAvailable: Int,
    val learnedToday: Int,
    val batchSize: Int,
    val order: LearnOrder,
    val mask: MaskMode,
    val listColumns: Set<ListColumn>,
    val active: LearnSessionHandle?,
)

/** 一个进行中的学习会话（不可变快照；每次操作返回新的句柄）。 */
data class LearnSessionHandle(
    val sessionId: Long,
    val deck: Deck,
    val state: LearnSessionState,
    val cards: Map<Long, CardView>,
    /** 条目完整性问题：cardId → 问题列表。 */
    val issues: Map<Long, List<String>>,
) {
    val currentCard: CardView? get() = state.currentCardId?.let { cards[it] }
}

data class LearnSummary(
    val sessionId: Long,
    val deck: Deck,
    val learned: Int,
    val hardWords: List<CardView>,
    val easyCount: Int,
    val durationMs: Long,
    val quotaRemaining: Int,
)

suspend fun VocabService.learnPrep(preferredDeckId: Long?): LearnPrep {
    val s = settings()
    val t = today(s)
    val decks = repo.listDecks().filterNot { it.archived }
    val deck = decks.firstOrNull { it.id == preferredDeckId } ?: decks.firstOrNull { it.id == s.lastDeckId } ?: decks.firstOrNull()
    val active = resumeLearn()
    val learned = deck?.let { repo.countLearnedOnDay(t.dayIndex, it.id) } ?: 0
    val quota = deck?.let { s.newQuotaFor(it) + todayExtraQuota(t.dayIndex) - learned } ?: 0
    return LearnPrep(
        decks = decks,
        deck = deck,
        quotaRemaining = quota.coerceAtLeast(0),
        newAvailable = deck?.let { repo.countNewCards(it.id) } ?: 0,
        learnedToday = learned,
        batchSize = s.batchSize,
        order = s.learnOrderFor(deck),
        mask = s.defaultMask,
        listColumns = s.listColumns,
        active = active,
    )
}

/** 建立会话：取 count 张 new 卡按排序切批，写入 vocab_sessions，记录为活动会话。 */
suspend fun VocabService.startLearn(
    deckId: Long,
    count: Int,
    order: LearnOrder,
    batchSize: Int,
    mask: MaskMode,
    listColumns: Set<ListColumn>,
): LearnSessionHandle {
    if (count <= 0) throw VocabException("今日额度已用完，可用 +5 / +10 临时追加")
    val s = settings()
    val t = today(s)
    val deck = repo.getDeck(deckId) ?: throw VocabException("词书不存在")
    val seed = t.nowMs
    val sessionId = repo.tx {
        val candidates = selectLearnCandidates(deckId)
        if (candidates.isEmpty()) throw VocabException("这本词书没有待学的新词")
        val picked = LearnOrdering.pick(candidates, order, count, seed)
        val state = LearnSessionEngine.start(
            cardIds = picked,
            batchSize = batchSize.coerceIn(1, 50),
            maskMode = mask,
            listColumns = listColumns.ifEmpty { setOf(ListColumn.MEANING) },
            seed = seed,
        )
        abandonActiveSessions(SessionRow.KIND_LEARN, t.nowMs)
        insertSession(SessionRow.KIND_LEARN, deckId, t.dayIndex, t.nowMs, LearnSessionEngine.toJson(state))
    }
    context.kv.putLong(VocabKeys.ACTIVE_LEARN_SESSION, sessionId)
    settingsStore.putLastDeck(deckId)
    return loadLearnHandle(sessionId) ?: error("学习会话创建后读取失败")
}

/** 恢复未结束的学习会话；没有则返回 null。 */
suspend fun VocabService.resumeLearn(): LearnSessionHandle? {
    val id = context.kv.getLong(VocabKeys.ACTIVE_LEARN_SESSION) ?: repo.activeSession(SessionRow.KIND_LEARN)?.id ?: return null
    val handle = loadLearnHandle(id)
    if (handle == null || handle.state.isFinished) {
        context.kv.remove(VocabKeys.ACTIVE_LEARN_SESSION)
        return null
    }
    return handle
}

suspend fun VocabService.abandonLearn(handle: LearnSessionHandle) {
    val now = nowMs()
    repo.tx { finishSession(handle.sessionId, now, LearnSessionEngine.toJson(handle.state)) }
    context.kv.remove(VocabKeys.ACTIVE_LEARN_SESSION)
}

private suspend fun VocabService.loadLearnHandle(sessionId: Long): LearnSessionHandle? {
    val row = repo.getSession(sessionId) ?: return null
    if (row.kind != SessionRow.KIND_LEARN) return null
    val state = runCatching { LearnSessionEngine.fromJson(row.stateJson) }.getOrElse { return null }
    val deck = row.deckId?.let { repo.getDeck(it) } ?: return null
    val ids = state.batches.flatten().distinct()
    val views = repo.cardViews(ids).associateBy { it.card.id }
    val lower = views.values.groupingBy { it.note.word.trim().lowercase() }.eachCount().filterValues { it > 1 }.keys
    val issues = views.mapValues { (_, v) -> noteIssues(v.note, deck, lower) }.filterValues { it.isNotEmpty() }
    return LearnSessionHandle(sessionId, deck, state, views, issues)
}

/** 词条被编辑后刷新卡片内容（状态不变）。 */
suspend fun VocabService.refreshLearn(handle: LearnSessionHandle): LearnSessionHandle =
    loadLearnHandle(handle.sessionId)?.copy(state = handle.state) ?: handle

// ---- 词卡阶段

suspend fun VocabService.learnNext(h: LearnSessionHandle): LearnSessionHandle = applyLearn(h, LearnSessionEngine.next(h.state))
suspend fun VocabService.learnPrevious(h: LearnSessionHandle): LearnSessionHandle = applyLearn(h, LearnTransition(LearnSessionEngine.previous(h.state)))
suspend fun VocabService.learnSetMask(h: LearnSessionHandle, mode: MaskMode): LearnSessionHandle =
    applyLearn(h, LearnTransition(LearnSessionEngine.setMask(h.state, mode)))
suspend fun VocabService.learnToggleEasy(h: LearnSessionHandle, cardId: Long): LearnSessionHandle =
    applyLearn(h, LearnTransition(LearnSessionEngine.toggleEasy(h.state, cardId)))
suspend fun VocabService.learnFinishCards(h: LearnSessionHandle): LearnSessionHandle = applyLearn(h, LearnSessionEngine.finishCards(h.state))

/** 移出会话：暂停此卡（queue=suspended）或仅移出（去编辑 / 删除）。 */
suspend fun VocabService.learnRemoveCard(h: LearnSessionHandle, cardId: Long, suspendCard: Boolean): LearnSessionHandle =
    applyLearn(h, LearnSessionEngine.removeCard(h.state, cardId)) { if (suspendCard) setCardsQueue(listOf(cardId), CardQueue.SUSPENDED) }

// ---- 列式自测

suspend fun VocabService.learnSetListColumns(h: LearnSessionHandle, columns: Set<ListColumn>): LearnSessionHandle =
    applyLearn(h, LearnTransition(LearnSessionEngine.setListColumns(h.state, columns)))
suspend fun VocabService.learnSetShuffle(h: LearnSessionHandle, shuffle: Boolean): LearnSessionHandle =
    applyLearn(h, LearnTransition(LearnSessionEngine.setShuffleList(h.state, shuffle)))
suspend fun VocabService.learnAnswer(h: LearnSessionHandle, cardId: Long, known: Boolean): LearnSessionHandle =
    applyLearn(h, LearnTransition(LearnSessionEngine.answerList(h.state, cardId, known)))
suspend fun VocabService.learnMarkAllKnown(h: LearnSessionHandle): LearnSessionHandle =
    applyLearn(h, LearnTransition(LearnSessionEngine.markAllKnown(h.state)))
suspend fun VocabService.learnFinishList(h: LearnSessionHandle): LearnSessionHandle = applyLearn(h, LearnSessionEngine.finishList(h.state))

/** 会话结束页：标记会话完成、发 session_finished、更新连续天数与每日目标。 */
suspend fun VocabService.finishLearn(h: LearnSessionHandle): LearnSummary {
    val s = settings()
    val t = today(s)
    val row = repo.getSession(h.sessionId)
    repo.tx { finishSession(h.sessionId, t.nowMs, LearnSessionEngine.toJson(h.state)) }
    context.kv.remove(VocabKeys.ACTIVE_LEARN_SESSION)
    val graduated = h.state.graduated.values
    val hard = graduated.filter { it.forced || it.attempts >= 2 }.mapNotNull { h.cards[it.cardId] }
    val durationMs = (t.nowMs - (row?.startedMs ?: t.nowMs)).coerceAtLeast(0L)
    if (graduated.isNotEmpty()) {
        events.sessionFinished(
            kind = "learn",
            cards = graduated.size,
            againCount = graduated.count { it.rating == dev.planetarium.sky.plugin.vocab.fsrs.FsrsRating.AGAIN },
            durationSec = durationMs / 1000L,
            deck = h.deck.name,
        )
        touchStreak(t.dayIndex)
        checkDailyGoal(t, s)
    }
    val learnedToday = repo.countLearnedOnDay(t.dayIndex, h.deck.id)
    val quota = (s.newQuotaFor(h.deck) + todayExtraQuota(t.dayIndex) - learnedToday).coerceAtLeast(0)
    return LearnSummary(
        sessionId = h.sessionId,
        deck = h.deck,
        learned = graduated.size,
        hardWords = hard,
        easyCount = graduated.count { it.markedEasy },
        durationMs = durationMs,
        quotaRemaining = quota,
    )
}

// ----------------------------------------------------------------------

/**
 * 把一次状态机转移落库：重写检查点；毕业的卡在同一事务里评分、更新、写日志。
 * 事务提交后再发送 card_learned（无连线时为空操作）。
 */
private suspend fun VocabService.applyLearn(
    h: LearnSessionHandle,
    transition: LearnTransition,
    extra: PluginSqlTransaction.() -> Unit = {},
): LearnSessionHandle {
    val s = settings()
    val t = today(s)
    val scheduler = scheduler(s, h.deck)
    val json = LearnSessionEngine.toJson(transition.state)
    repo.tx {
        extra()
        transition.graduations.forEach { g -> graduateCard(g, scheduler, t) }
        updateSessionState(h.sessionId, json)
    }
    for (g in transition.graduations) {
        val view = h.cards[g.cardId] ?: continue
        events.cardLearned(word = view.note.word, deck = h.deck.name, firstRating = g.rating.value, attempts = g.attempts)
    }
    if (transition.graduations.isNotEmpty()) {
        events.learnedTotalIncreased(transition.graduations.size.toLong())
    }
    return h.copy(state = transition.state)
}

/** 学习会话的产出 = 这张卡的首次 FSRS 评分（计划第 4.4 节）。 */
private fun PluginSqlTransaction.graduateCard(g: Graduation, scheduler: FsrsScheduler, t: TodayContext) {
    val card = selectCard(g.cardId) ?: return
    if (card.queue == CardQueue.SUSPENDED) return
    val result = scheduler.review(card.fsrs, g.rating, t.nowMs)
    val updated = card.copy(
        fsrs = result.card,
        queue = CardQueue.forState(result.card.state),
        reps = card.reps + 1,
        learnedDay = t.dayIndex,
        buriedUntilDay = null,
    )
    updateCard(updated)
    insertLog(
        ReviewLogEntry(
            id = 0L,
            cardId = card.id,
            reviewMs = t.nowMs,
            rating = g.rating.value,
            kind = VocabSchema.LogKind.LEARN_SESSION,
            stateBefore = card.fsrs.state.name,
            optimizerState = result.log.optimizerState,
            scheduledMs = 0L,
            elapsedMs = 0L,
            durationMs = null,
            stabilityAfter = result.card.stability,
            difficultyAfter = result.card.difficulty,
            prevCardJson = CardJson.encode(card),
        ),
    )
}
