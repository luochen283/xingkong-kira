package dev.planetarium.sky.plugin.vocab.data

import dev.planetarium.sky.plugin.vocab.fsrs.FsrsCard
import dev.planetarium.sky.plugin.vocab.fsrs.FsrsState
import dev.planetarium.sky.plugin.vocab.session.CardQueue
import dev.planetarium.sky.plugin.vocab.session.LearnCandidate
import dev.planetarium.sky.plugin.vocab.session.LearnOrder
import dev.planetarium.sky.plugin.vocab.session.ReviewCandidate
import dev.planetarium.sky.plugin.vocab.session.ReviewOrder
import dev.planetarium.sky.pluginapi.PluginSqlTransaction
import dev.planetarium.sky.pluginapi.SqlRow

/*
 * 全部 SQL 与行映射（薄层，只做映射，不含业务规则；计划第 10.1 节 `data/VocabRepository.kt` 的语句部分）。
 *
 * 事务级函数是 [PluginSqlTransaction] 的扩展，便于 Service 把“更新卡片 + 插入日志 + 重写会话检查点”放进一个事务；
 * 只读语句的 SQL 文本放在 [VocabQueries]，供 [VocabRepository] 走 `PluginDatabase.query`。
 */

internal object VocabQueries {
    const val DECKS = "SELECT * FROM vocab_decks ORDER BY archived ASC, sort_order ASC, id ASC"
    const val DECK_BY_ID = "SELECT * FROM vocab_decks WHERE id = ?"
    const val DECK_BY_NAME = "SELECT * FROM vocab_decks WHERE name = ? LIMIT 1"
    const val NOTE_BY_ID = "SELECT * FROM vocab_notes WHERE id = ?"
    const val NOTE_BY_GUID = "SELECT * FROM vocab_notes WHERE guid = ? LIMIT 1"
    const val NOTE_BY_WORD = "SELECT * FROM vocab_notes WHERE deck_id = ? AND word = ? LIMIT 1"
    const val CARD_BY_ID = "SELECT * FROM vocab_cards WHERE id = ?"
    const val CARDS_FOR_NOTE = "SELECT * FROM vocab_cards WHERE note_id = ? ORDER BY id"
    const val SESSION_BY_ID = "SELECT * FROM vocab_sessions WHERE id = ?"
    const val ACTIVE_SESSION = "SELECT * FROM vocab_sessions WHERE kind = ? AND finished_ms IS NULL ORDER BY id DESC LIMIT 1"
    const val LAST_LOG_FOR_CARD = "SELECT * FROM vocab_review_log WHERE card_id = ? ORDER BY id DESC LIMIT 1"
    const val LOGS_FOR_CARD = "SELECT * FROM vocab_review_log WHERE card_id = ? ORDER BY review_ms DESC, id DESC LIMIT ?"
    const val NOTE_COUNTS = "SELECT deck_id, COUNT(*) AS cnt FROM vocab_notes GROUP BY deck_id"
    const val NEW_CARD_COUNT_ALL = "SELECT COUNT(*) AS cnt FROM vocab_cards WHERE queue = 'new'"
    const val NEW_CARD_COUNT_DECK =
        "SELECT COUNT(*) AS cnt FROM vocab_cards c JOIN vocab_notes n ON n.id = c.note_id WHERE c.queue = 'new' AND n.deck_id = ?"
    const val LEARNED_ON_DAY_ALL = "SELECT COUNT(*) AS cnt FROM vocab_cards WHERE learned_day = ?"
    const val LEARNED_ON_DAY_DECK =
        "SELECT COUNT(*) AS cnt FROM vocab_cards c JOIN vocab_notes n ON n.id = c.note_id WHERE c.learned_day = ? AND n.deck_id = ?"
    const val LOG_STATS_BETWEEN =
        "SELECT kind, rating, COUNT(*) AS cnt, COALESCE(SUM(duration_ms), 0) AS dur FROM vocab_review_log " +
            "WHERE review_ms >= ? AND review_ms < ? GROUP BY kind, rating"
    const val DUE_FORECAST = "SELECT due_ms FROM vocab_cards WHERE queue = 'review' AND due_ms >= ? AND due_ms < ?"

    /**
     * 学习日历：每个"日界日"的学习 / 复习记录条数。day = (review_ms + 位移) / 一天，
     * 位移 = 时区偏移 − 日界小时数 × 1 小时，与 `DayIndex.of` 同义（review_ms 为正，整除即向下取整）。不含手工改期记录。
     */
    const val LOGS_PER_DAY =
        "SELECT ((review_ms + ?) / 86400000) AS day, COUNT(*) AS cnt FROM vocab_review_log " +
            "WHERE review_ms >= ? AND review_ms < ? AND kind IN ('${VocabSchema.LogKind.LEARN_SESSION}', '${VocabSchema.LogKind.LEARN}', " +
            "'${VocabSchema.LogKind.REVIEW}', '${VocabSchema.LogKind.RELEARN}') GROUP BY day"

    /** 各词书一段时间内的复习回忆率（只算复习 / 再学习评分，与总览的"近 30 天回忆率"同口径）。 */
    const val DECK_RETENTION =
        "SELECT n.deck_id AS deck_id, COUNT(*) AS cnt, SUM(CASE WHEN l.rating > 1 THEN 1 ELSE 0 END) AS recalled " +
            "FROM vocab_review_log l JOIN vocab_cards c ON c.id = l.card_id JOIN vocab_notes n ON n.id = c.note_id " +
            "WHERE l.review_ms >= ? AND l.review_ms < ? AND l.kind IN ('${VocabSchema.LogKind.REVIEW}', '${VocabSchema.LogKind.RELEARN}') " +
            "GROUP BY n.deck_id"
    const val REVLOG_EXPORT =
        "SELECT card_id, review_ms, rating, optimizer_state, duration_ms FROM vocab_review_log ORDER BY review_ms ASC, id ASC"
    const val ALL_LOGS = "SELECT * FROM vocab_review_log ORDER BY review_ms ASC, id ASC"
    const val ALL_CARDS = "SELECT * FROM vocab_cards ORDER BY id ASC"
    const val ALL_NOTES = "SELECT * FROM vocab_notes ORDER BY deck_id ASC, manual_order ASC, id ASC"
    const val LEECH_CARDS =
        "SELECT c.* FROM vocab_cards c JOIN vocab_notes n ON n.id = c.note_id WHERE c.leech = 1 ORDER BY c.lapses DESC, c.id ASC LIMIT ?"

    /** 卡片按词书 / 队列计数，同时统计“此刻可复习”。参数：nowMs, nextCutoffMs。 */
    const val CARD_COUNTS =
        "SELECT n.deck_id AS deck_id, c.queue AS queue, COUNT(*) AS cnt, " +
            "SUM(CASE WHEN (c.queue IN ('learning','relearning') AND c.due_ms <= ?) " +
            "OR (c.queue = 'review' AND c.due_ms < ?) THEN 1 ELSE 0 END) AS due_cnt " +
            "FROM vocab_cards c JOIN vocab_notes n ON n.id = c.note_id GROUP BY n.deck_id, c.queue"

    const val LEARN_CANDIDATES =
        "SELECT c.id AS card_id, n.word AS word, n.created_at_ms AS created_at_ms, n.manual_order AS manual_order, " +
            "n.starred AS starred, n.tags AS tags FROM vocab_cards c JOIN vocab_notes n ON n.id = c.note_id " +
            "WHERE c.queue = 'new' AND n.deck_id = ? ORDER BY n.manual_order ASC, c.id ASC"

    private const val REVIEW_CANDIDATES_BASE =
        "SELECT c.*, n.manual_order AS manual_order FROM vocab_cards c JOIN vocab_notes n ON n.id = c.note_id " +
            "WHERE c.queue IN ('learning','review','relearning','buried') AND c.due_ms < ?"
    const val REVIEW_CANDIDATES_ALL = "$REVIEW_CANDIDATES_BASE ORDER BY c.due_ms ASC, c.id ASC"
    const val REVIEW_CANDIDATES_DECK = "$REVIEW_CANDIDATES_BASE AND n.deck_id = ? ORDER BY c.due_ms ASC, c.id ASC"

    // 自定义学习（第 5.6 节）：遗忘回顾 = 最近评过「重来」的未暂停卡；随机抽查 = 范围内全部未暂停卡（含新卡）
    private const val FORGOTTEN_BASE =
        "SELECT c.*, n.manual_order AS manual_order FROM vocab_cards c JOIN vocab_notes n ON n.id = c.note_id " +
            "WHERE c.queue IN ('learning','review','relearning','buried') " +
            "AND c.id IN (SELECT card_id FROM vocab_review_log WHERE rating = 1 AND review_ms >= ?)"
    const val FORGOTTEN_CANDIDATES_ALL = "$FORGOTTEN_BASE ORDER BY c.due_ms ASC, c.id ASC"
    const val FORGOTTEN_CANDIDATES_DECK = "$FORGOTTEN_BASE AND n.deck_id = ? ORDER BY c.due_ms ASC, c.id ASC"

    fun practiceCandidatesQuery(byDeck: Boolean, starredOnly: Boolean, withTag: Boolean, countOnly: Boolean): String {
        val select = if (countOnly) "SELECT COUNT(*) AS cnt" else "SELECT c.*, n.manual_order AS manual_order"
        val where = "WHERE c.queue <> 'suspended'" +
            (if (byDeck) " AND n.deck_id = ?" else "") +
            (if (starredOnly) " AND n.starred = 1" else "") +
            (if (withTag) " AND (' ' || n.tags || ' ') LIKE ?" else "")
        return "$select FROM vocab_cards c JOIN vocab_notes n ON n.id = c.note_id $where" + if (countOnly) "" else " ORDER BY c.id ASC"
    }

    /** 标签列是规范化的单空格分隔串，前后补空格后 LIKE '% tag %' 即精确匹配一个标签。 */
    private const val TAG_MATCH = "(' ' || tags || ' ') LIKE ?"
    private const val SEARCH_MATCH = "(word LIKE ? OR meaning LIKE ? OR reading LIKE ? OR tags LIKE ?)"

    private fun noteConditions(withSearch: Boolean, withTag: Boolean): String {
        val conditions = mutableListOf("deck_id = ?")
        if (withSearch) conditions += SEARCH_MATCH
        if (withTag) conditions += TAG_MATCH
        return conditions.joinToString(" AND ")
    }

    fun notesQuery(withSearch: Boolean, withTag: Boolean, sort: NoteSort): String {
        val order = when (sort) {
            NoteSort.MANUAL -> "manual_order ASC, id ASC"
            NoteSort.ALPHABETICAL -> "word COLLATE NOCASE ASC, id ASC"
            NoteSort.NEWEST -> "created_at_ms DESC, id DESC"
            NoteSort.STARRED -> "starred DESC, manual_order ASC, id ASC"
        }
        return "SELECT * FROM vocab_notes WHERE ${noteConditions(withSearch, withTag)} ORDER BY $order LIMIT ? OFFSET ?"
    }

    fun countNotesQuery(withSearch: Boolean, withTag: Boolean): String =
        "SELECT COUNT(*) AS cnt FROM vocab_notes WHERE ${noteConditions(withSearch, withTag)}"

    fun likeArg(query: String): String = "%" + query.trim().replace("%", "").replace("_", "") + "%"

    fun tagArg(tag: String): String = "% ${tag.trim()} %"

    fun searchArgs(deckId: Long, query: String?, tag: String? = null): List<Any?> {
        val args = ArrayList<Any?>()
        args.add(deckId)
        val q = query?.trim().orEmpty()
        if (q.isNotEmpty()) {
            val like = likeArg(q)
            args.addAll(listOf(like, like, like, like))
        }
        if (!tag.isNullOrBlank()) args.add(tagArg(tag))
        return args
    }

    // 标签 / 全局搜索 / 重复词（第 3.4 节）
    const val TAGS_ALL = "SELECT tags FROM vocab_notes WHERE tags <> ''"
    const val TAGS_DECK = "SELECT tags FROM vocab_notes WHERE deck_id = ? AND tags <> ''"
    fun notesWithTagQuery(byDeck: Boolean): String =
        "SELECT * FROM vocab_notes WHERE $TAG_MATCH" + (if (byDeck) " AND deck_id = ?" else "") + " ORDER BY id ASC"
    const val SEARCH_ALL_NOTES = "SELECT * FROM vocab_notes WHERE $SEARCH_MATCH ORDER BY word COLLATE NOCASE ASC, id ASC LIMIT ?"
    const val DUPLICATE_WORDS =
        "SELECT lower(trim(word)) AS w, COUNT(*) AS cnt FROM vocab_notes GROUP BY lower(trim(word)) HAVING COUNT(*) > 1 ORDER BY cnt DESC, w ASC LIMIT ?"
    fun notesByLowerWordsQuery(n: Int): String =
        "SELECT * FROM vocab_notes WHERE lower(trim(word)) IN (${placeholders(n)}) ORDER BY created_at_ms ASC, id ASC"

    fun placeholders(n: Int): String = List(n) { "?" }.joinToString(",")
}

/** 词条列表排序。 */
enum class NoteSort { MANUAL, ALPHABETICAL, NEWEST, STARRED }

// ----------------------------------------------------------------------
// 行映射
// ----------------------------------------------------------------------

private fun SqlRow.l(column: String): Long = requireNotNull(long(column)) { "列 $column 为空" }
private fun SqlRow.s(column: String): String = requireNotNull(string(column)) { "列 $column 为空" }
private fun SqlRow.flag(column: String): Boolean = (long(column) ?: 0L) != 0L

internal fun rowToDeck(row: SqlRow): Deck = Deck(
    id = row.l("id"),
    name = row.s("name"),
    description = row.string("description").orEmpty(),
    sortOrder = row.long("sort_order") ?: 0L,
    archived = row.flag("archived"),
    newPerDay = row.long("new_per_day")?.toInt(),
    reviewLimit = row.long("review_limit")?.toInt(),
    desiredRetention = row.double("desired_retention"),
    cardDirections = Deck.parseDirections(row.string("card_directions") ?: VocabSchema.Direction.FORWARD),
    learnOrder = row.string("learn_order")?.let { v -> LearnOrder.entries.firstOrNull { it.name == v } },
    reviewOrder = row.string("review_order")?.let { v -> ReviewOrder.entries.firstOrNull { it.name == v } },
    fsrsParams = row.string("fsrs_params")?.ifBlank { null },
    createdAtMs = row.long("created_at_ms") ?: 0L,
    updatedAtMs = row.long("updated_at_ms") ?: 0L,
)

internal fun rowToNote(row: SqlRow): Note = Note(
    id = row.l("id"),
    deckId = row.l("deck_id"),
    guid = row.s("guid"),
    word = row.s("word"),
    reading = row.string("reading").orEmpty(),
    meaning = row.string("meaning").orEmpty(),
    example = row.string("example").orEmpty(),
    note = row.string("note").orEmpty(),
    tags = row.string("tags").orEmpty(),
    imageRef = row.string("image_ref"),
    audioRef = row.string("audio_ref"),
    starred = row.flag("starred"),
    manualOrder = row.long("manual_order") ?: 0L,
    source = row.string("source") ?: "manual",
    createdAtMs = row.long("created_at_ms") ?: 0L,
    updatedAtMs = row.long("updated_at_ms") ?: 0L,
)

internal fun rowToCard(row: SqlRow): Card = Card(
    id = row.l("id"),
    noteId = row.l("note_id"),
    direction = row.s("direction"),
    queue = CardQueue.fromDb(row.s("queue")),
    fsrs = FsrsCard(
        state = FsrsState.valueOf(row.s("state")),
        step = row.long("step")?.toInt(),
        stability = row.double("stability"),
        difficulty = row.double("difficulty"),
        dueEpochMs = row.l("due_ms"),
        lastReviewEpochMs = row.long("last_review_ms"),
    ),
    reps = (row.long("reps") ?: 0L).toInt(),
    lapses = (row.long("lapses") ?: 0L).toInt(),
    leech = row.flag("leech"),
    learnedDay = row.long("learned_day"),
    buriedUntilDay = row.long("buried_until_day"),
)

internal fun rowToLog(row: SqlRow): ReviewLogEntry = ReviewLogEntry(
    id = row.l("id"),
    cardId = row.l("card_id"),
    reviewMs = row.l("review_ms"),
    rating = row.l("rating").toInt(),
    kind = row.s("kind"),
    stateBefore = row.s("state_before"),
    optimizerState = row.l("optimizer_state").toInt(),
    scheduledMs = row.long("scheduled_ms") ?: 0L,
    elapsedMs = row.long("elapsed_ms") ?: 0L,
    durationMs = row.long("duration_ms"),
    stabilityAfter = row.double("stability_after"),
    difficultyAfter = row.double("difficulty_after"),
    prevCardJson = row.string("prev_card_json") ?: "{}",
)

internal fun rowToSession(row: SqlRow): SessionRow = SessionRow(
    id = row.l("id"),
    kind = row.s("kind"),
    deckId = row.long("deck_id"),
    dayIndex = row.long("day_index") ?: 0L,
    startedMs = row.long("started_ms") ?: 0L,
    finishedMs = row.long("finished_ms"),
    stateJson = row.string("state_json") ?: "{}",
)

internal fun rowToLearnCandidate(row: SqlRow): LearnCandidate = LearnCandidate(
    cardId = row.l("card_id"),
    word = row.string("word").orEmpty(),
    createdAtMs = row.long("created_at_ms") ?: 0L,
    manualOrder = row.long("manual_order") ?: 0L,
    starred = row.flag("starred"),
    tags = row.string("tags").orEmpty(),
)

internal fun rowToReviewCandidate(row: SqlRow): ReviewCandidate {
    val card = rowToCard(row)
    return ReviewCandidate(
        cardId = card.id,
        queue = card.queue,
        fsrs = card.fsrs,
        manualOrder = row.long("manual_order") ?: 0L,
        buriedUntilDay = card.buriedUntilDay,
    )
}

private fun Boolean.toDb(): Long = if (this) 1L else 0L

// ----------------------------------------------------------------------
// 事务级写入 / 读取
// ----------------------------------------------------------------------

internal fun PluginSqlTransaction.lastInsertId(): Long =
    query("SELECT last_insert_rowid() AS id").firstOrNull()?.long("id") ?: error("无法读取新插入行的 id")

// ---- 词书

internal fun PluginSqlTransaction.insertDeck(name: String, description: String, nowMs: Long): Long {
    exec(
        "INSERT INTO vocab_decks(name, description, sort_order, created_at_ms, updated_at_ms) " +
            "VALUES(?, ?, (SELECT COALESCE(MAX(sort_order), 0) + 1 FROM vocab_decks), ?, ?)",
        listOf(name, description, nowMs, nowMs),
    )
    return lastInsertId()
}

internal fun PluginSqlTransaction.updateDeck(deck: Deck, nowMs: Long) {
    exec(
        "UPDATE vocab_decks SET name = ?, description = ?, sort_order = ?, archived = ?, new_per_day = ?, review_limit = ?, " +
            "desired_retention = ?, card_directions = ?, learn_order = ?, review_order = ?, fsrs_params = ?, updated_at_ms = ? WHERE id = ?",
        listOf(
            deck.name, deck.description, deck.sortOrder, deck.archived.toDb(), deck.newPerDay?.toLong(), deck.reviewLimit?.toLong(),
            deck.desiredRetention, Deck.formatDirections(deck.cardDirections), deck.learnOrder?.name, deck.reviewOrder?.name,
            deck.fsrsParams, nowMs, deck.id,
        ),
    )
}

internal fun PluginSqlTransaction.deleteDeckCascade(deckId: Long) {
    exec(
        "DELETE FROM vocab_review_log WHERE card_id IN (SELECT c.id FROM vocab_cards c JOIN vocab_notes n ON n.id = c.note_id WHERE n.deck_id = ?)",
        listOf(deckId),
    )
    exec("DELETE FROM vocab_cards WHERE note_id IN (SELECT id FROM vocab_notes WHERE deck_id = ?)", listOf(deckId))
    exec("DELETE FROM vocab_notes WHERE deck_id = ?", listOf(deckId))
    exec("DELETE FROM vocab_decks WHERE id = ?", listOf(deckId))
}

internal fun PluginSqlTransaction.selectDeck(id: Long): Deck? = query(VocabQueries.DECK_BY_ID, listOf(id)).firstOrNull()?.let(::rowToDeck)
internal fun PluginSqlTransaction.selectDeckByName(name: String): Deck? =
    query(VocabQueries.DECK_BY_NAME, listOf(name)).firstOrNull()?.let(::rowToDeck)
internal fun PluginSqlTransaction.selectDecks(): List<Deck> = query(VocabQueries.DECKS).map(::rowToDeck)

// ---- 词条

internal fun PluginSqlTransaction.nextManualOrder(deckId: Long): Long =
    (query("SELECT COALESCE(MAX(manual_order), 0) AS m FROM vocab_notes WHERE deck_id = ?", listOf(deckId)).firstOrNull()?.long("m") ?: 0L) + 1L

internal fun PluginSqlTransaction.insertNote(deckId: Long, draft: NoteDraft, guid: String, manualOrder: Long, nowMs: Long): Long {
    exec(
        "INSERT INTO vocab_notes(deck_id, guid, word, reading, meaning, example, note, tags, image_ref, audio_ref, starred, manual_order, source, created_at_ms, updated_at_ms) " +
            "VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
        listOf(
            deckId, guid, draft.word.trim(), draft.reading.trim(), draft.meaning.trim(), draft.example.trim(), draft.note.trim(),
            normalizeTags(draft.tags), draft.imageRef, draft.audioRef, draft.starred.toDb(), manualOrder, draft.source, nowMs, nowMs,
        ),
    )
    return lastInsertId()
}

internal fun PluginSqlTransaction.updateNoteFields(noteId: Long, draft: NoteDraft, nowMs: Long) {
    exec(
        "UPDATE vocab_notes SET word = ?, reading = ?, meaning = ?, example = ?, note = ?, tags = ?, image_ref = ?, audio_ref = ?, starred = ?, updated_at_ms = ? WHERE id = ?",
        listOf(
            draft.word.trim(), draft.reading.trim(), draft.meaning.trim(), draft.example.trim(), draft.note.trim(), normalizeTags(draft.tags),
            draft.imageRef, draft.audioRef, draft.starred.toDb(), nowMs, noteId,
        ),
    )
}

internal fun PluginSqlTransaction.deleteNotesCascade(ids: Collection<Long>) {
    ids.chunked(CHUNK).forEach { chunk ->
        val ph = VocabQueries.placeholders(chunk.size)
        exec("DELETE FROM vocab_review_log WHERE card_id IN (SELECT id FROM vocab_cards WHERE note_id IN ($ph))", chunk)
        exec("DELETE FROM vocab_cards WHERE note_id IN ($ph)", chunk)
        exec("DELETE FROM vocab_notes WHERE id IN ($ph)", chunk)
    }
}

internal fun PluginSqlTransaction.moveNotes(ids: Collection<Long>, deckId: Long, nowMs: Long) {
    ids.chunked(CHUNK).forEach { chunk ->
        exec("UPDATE vocab_notes SET deck_id = ?, updated_at_ms = ? WHERE id IN (${VocabQueries.placeholders(chunk.size)})", listOf(deckId, nowMs) + chunk)
    }
}

internal fun PluginSqlTransaction.setNoteStarred(noteId: Long, starred: Boolean, nowMs: Long) {
    exec("UPDATE vocab_notes SET starred = ?, updated_at_ms = ? WHERE id = ?", listOf(starred.toDb(), nowMs, noteId))
}

internal fun PluginSqlTransaction.setNoteTags(noteId: Long, tags: String, nowMs: Long) {
    exec("UPDATE vocab_notes SET tags = ?, updated_at_ms = ? WHERE id = ?", listOf(normalizeTags(tags), nowMs, noteId))
}

internal fun PluginSqlTransaction.setNoteManualOrder(noteId: Long, order: Long) {
    exec("UPDATE vocab_notes SET manual_order = ? WHERE id = ?", listOf(order, noteId))
}

internal fun PluginSqlTransaction.selectNote(id: Long): Note? = query(VocabQueries.NOTE_BY_ID, listOf(id)).firstOrNull()?.let(::rowToNote)
internal fun PluginSqlTransaction.selectNoteByGuid(guid: String): Note? = query(VocabQueries.NOTE_BY_GUID, listOf(guid)).firstOrNull()?.let(::rowToNote)
internal fun PluginSqlTransaction.selectNoteByWord(deckId: Long, word: String): Note? =
    query(VocabQueries.NOTE_BY_WORD, listOf(deckId, word.trim())).firstOrNull()?.let(::rowToNote)

internal fun PluginSqlTransaction.selectNotesByIds(ids: Collection<Long>): List<Note> =
    ids.chunked(CHUNK).flatMap { chunk ->
        query("SELECT * FROM vocab_notes WHERE id IN (${VocabQueries.placeholders(chunk.size)})", chunk).map(::rowToNote)
    }

// ---- 卡片

internal fun PluginSqlTransaction.insertCardIfMissing(noteId: Long, direction: String, nowMs: Long) {
    exec(
        "INSERT OR IGNORE INTO vocab_cards(note_id, direction, queue, state, step, due_ms) VALUES(?, ?, 'new', 'LEARNING', 0, ?)",
        listOf(noteId, direction, nowMs),
    )
}

/** 按词书方向补齐卡片；已有卡片不动（不会因为关闭某个方向而删掉进度）。 */
internal fun PluginSqlTransaction.ensureCardsForNote(noteId: Long, directions: Collection<String>, nowMs: Long) {
    directions.forEach { insertCardIfMissing(noteId, it, nowMs) }
}

internal fun PluginSqlTransaction.insertCardWithState(noteId: Long, card: Card): Long {
    exec(
        "INSERT OR IGNORE INTO vocab_cards(note_id, direction, queue, state, step, stability, difficulty, due_ms, last_review_ms, reps, lapses, leech, learned_day, buried_until_day) " +
            "VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
        listOf(
            noteId, card.direction, card.queue.dbValue, card.fsrs.state.name, card.fsrs.step?.toLong(), card.fsrs.stability, card.fsrs.difficulty,
            card.fsrs.dueEpochMs, card.fsrs.lastReviewEpochMs, card.reps.toLong(), card.lapses.toLong(), card.leech.toDb(), card.learnedDay, card.buriedUntilDay,
        ),
    )
    return lastInsertId()
}

internal fun PluginSqlTransaction.updateCard(card: Card) {
    exec(
        "UPDATE vocab_cards SET queue = ?, state = ?, step = ?, stability = ?, difficulty = ?, due_ms = ?, last_review_ms = ?, " +
            "reps = ?, lapses = ?, leech = ?, learned_day = ?, buried_until_day = ? WHERE id = ?",
        listOf(
            card.queue.dbValue, card.fsrs.state.name, card.fsrs.step?.toLong(), card.fsrs.stability, card.fsrs.difficulty,
            card.fsrs.dueEpochMs, card.fsrs.lastReviewEpochMs, card.reps.toLong(), card.lapses.toLong(), card.leech.toDb(),
            card.learnedDay, card.buriedUntilDay, card.id,
        ),
    )
}

internal fun PluginSqlTransaction.setCardsQueue(ids: Collection<Long>, queue: CardQueue) {
    ids.chunked(CHUNK).forEach { chunk ->
        exec("UPDATE vocab_cards SET queue = ?, buried_until_day = NULL WHERE id IN (${VocabQueries.placeholders(chunk.size)})", listOf(queue.dbValue) + chunk)
    }
}

internal fun PluginSqlTransaction.buryCard(id: Long, untilDay: Long) {
    exec("UPDATE vocab_cards SET queue = ?, buried_until_day = ? WHERE id = ?", listOf(CardQueue.BURIED.dbValue, untilDay, id))
}

/** 搁置到期的卡回到原队列（按 FSRS 状态回填）。 */
internal fun PluginSqlTransaction.unburyExpired(todayIndex: Long) {
    exec(
        "UPDATE vocab_cards SET queue = CASE state WHEN 'REVIEW' THEN 'review' WHEN 'RELEARNING' THEN 'relearning' ELSE 'learning' END, " +
            "buried_until_day = NULL WHERE queue = 'buried' AND buried_until_day IS NOT NULL AND buried_until_day < ?",
        listOf(todayIndex),
    )
}

internal fun PluginSqlTransaction.selectCard(id: Long): Card? = query(VocabQueries.CARD_BY_ID, listOf(id)).firstOrNull()?.let(::rowToCard)
internal fun PluginSqlTransaction.selectCardsForNote(noteId: Long): List<Card> = query(VocabQueries.CARDS_FOR_NOTE, listOf(noteId)).map(::rowToCard)

internal fun PluginSqlTransaction.selectCardsByIds(ids: Collection<Long>): List<Card> =
    ids.chunked(CHUNK).flatMap { chunk ->
        query("SELECT * FROM vocab_cards WHERE id IN (${VocabQueries.placeholders(chunk.size)})", chunk).map(::rowToCard)
    }

internal fun PluginSqlTransaction.selectLearnCandidates(deckId: Long): List<LearnCandidate> =
    query(VocabQueries.LEARN_CANDIDATES, listOf(deckId)).map(::rowToLearnCandidate)

internal fun PluginSqlTransaction.selectReviewCandidates(deckId: Long?, beforeMs: Long): List<ReviewCandidate> =
    if (deckId == null) {
        query(VocabQueries.REVIEW_CANDIDATES_ALL, listOf(beforeMs)).map(::rowToReviewCandidate)
    } else {
        query(VocabQueries.REVIEW_CANDIDATES_DECK, listOf(beforeMs, deckId)).map(::rowToReviewCandidate)
    }

/** 遗忘回顾候选：[sinceMs] 之后评过「重来」的卡（第 5.6 节）。 */
internal fun PluginSqlTransaction.selectForgottenCandidates(deckId: Long?, sinceMs: Long): List<ReviewCandidate> =
    if (deckId == null) {
        query(VocabQueries.FORGOTTEN_CANDIDATES_ALL, listOf(sinceMs)).map(::rowToReviewCandidate)
    } else {
        query(VocabQueries.FORGOTTEN_CANDIDATES_DECK, listOf(sinceMs, deckId)).map(::rowToReviewCandidate)
    }

/** 随机抽查候选：范围内全部未暂停的卡（含新卡），可限定收藏 / 标签。 */
internal fun PluginSqlTransaction.selectPracticeCandidates(deckId: Long?, starredOnly: Boolean, tag: String? = null): List<ReviewCandidate> {
    val t = tag?.trim()?.ifEmpty { null }
    return query(
        VocabQueries.practiceCandidatesQuery(deckId != null, starredOnly, withTag = t != null, countOnly = false),
        listOfNotNull(deckId, t?.let(VocabQueries::tagArg)),
    ).map(::rowToReviewCandidate)
}

internal fun PluginSqlTransaction.countPracticeCandidates(deckId: Long?, starredOnly: Boolean, tag: String? = null): Int {
    val t = tag?.trim()?.ifEmpty { null }
    return (
        query(
            VocabQueries.practiceCandidatesQuery(deckId != null, starredOnly, withTag = t != null, countOnly = true),
            listOfNotNull(deckId, t?.let(VocabQueries::tagArg)),
        ).firstOrNull()?.long("cnt") ?: 0L
        ).toInt()
}

/** 带某个标签的词条（标签管理用）。 */
internal fun PluginSqlTransaction.selectNotesWithTag(deckId: Long?, tag: String): List<Note> =
    query(VocabQueries.notesWithTagQuery(deckId != null), listOfNotNull(VocabQueries.tagArg(tag), deckId)).map(::rowToNote)

// ---- 复习日志

internal fun PluginSqlTransaction.insertLog(entry: ReviewLogEntry): Long {
    exec(
        "INSERT INTO vocab_review_log(card_id, review_ms, rating, kind, state_before, optimizer_state, scheduled_ms, elapsed_ms, duration_ms, stability_after, difficulty_after, prev_card_json) " +
            "VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
        listOf(
            entry.cardId, entry.reviewMs, entry.rating.toLong(), entry.kind, entry.stateBefore, entry.optimizerState.toLong(),
            entry.scheduledMs, entry.elapsedMs, entry.durationMs, entry.stabilityAfter, entry.difficultyAfter, entry.prevCardJson,
        ),
    )
    return lastInsertId()
}

internal fun PluginSqlTransaction.selectLastLog(cardId: Long): ReviewLogEntry? =
    query(VocabQueries.LAST_LOG_FOR_CARD, listOf(cardId)).firstOrNull()?.let(::rowToLog)

internal fun PluginSqlTransaction.deleteLog(id: Long) {
    exec("DELETE FROM vocab_review_log WHERE id = ?", listOf(id))
}

internal fun PluginSqlTransaction.selectLogsForCardAsc(cardId: Long): List<ReviewLogEntry> =
    query("SELECT * FROM vocab_review_log WHERE card_id = ? ORDER BY review_ms ASC, id ASC", listOf(cardId)).map(::rowToLog)

internal fun PluginSqlTransaction.countLogsForCard(cardId: Long): Int =
    (query("SELECT COUNT(*) AS cnt FROM vocab_review_log WHERE card_id = ?", listOf(cardId)).firstOrNull()?.long("cnt") ?: 0L).toInt()

// ---- 会话

internal fun PluginSqlTransaction.insertSession(kind: String, deckId: Long?, dayIndex: Long, startedMs: Long, stateJson: String): Long {
    exec(
        "INSERT INTO vocab_sessions(kind, deck_id, day_index, started_ms, finished_ms, state_json) VALUES(?, ?, ?, ?, NULL, ?)",
        listOf(kind, deckId, dayIndex, startedMs, stateJson),
    )
    return lastInsertId()
}

internal fun PluginSqlTransaction.updateSessionState(id: Long, stateJson: String) {
    exec("UPDATE vocab_sessions SET state_json = ? WHERE id = ?", listOf(stateJson, id))
}

internal fun PluginSqlTransaction.finishSession(id: Long, finishedMs: Long, stateJson: String) {
    exec("UPDATE vocab_sessions SET finished_ms = ?, state_json = ? WHERE id = ?", listOf(finishedMs, stateJson, id))
}

internal fun PluginSqlTransaction.abandonActiveSessions(kind: String, finishedMs: Long) {
    exec("UPDATE vocab_sessions SET finished_ms = ? WHERE kind = ? AND finished_ms IS NULL", listOf(finishedMs, kind))
}

internal fun PluginSqlTransaction.selectSession(id: Long): SessionRow? = query(VocabQueries.SESSION_BY_ID, listOf(id)).firstOrNull()?.let(::rowToSession)
internal fun PluginSqlTransaction.selectActiveSession(kind: String): SessionRow? =
    query(VocabQueries.ACTIVE_SESSION, listOf(kind)).firstOrNull()?.let(::rowToSession)

/** 删除 30 天前已结束的会话记录，避免表无限增长。 */
internal fun PluginSqlTransaction.pruneFinishedSessions(beforeMs: Long) {
    exec("DELETE FROM vocab_sessions WHERE finished_ms IS NOT NULL AND finished_ms < ?", listOf(beforeMs))
}

// ----------------------------------------------------------------------

internal const val CHUNK: Int = 400

/** 标签统一为单个空格分隔、去重、去空。 */
internal fun normalizeTags(raw: String): String =
    raw.split(' ', ',', '\n', '\t', '；', '，').map { it.trim() }.filter { it.isNotEmpty() }.distinct().joinToString(" ")
