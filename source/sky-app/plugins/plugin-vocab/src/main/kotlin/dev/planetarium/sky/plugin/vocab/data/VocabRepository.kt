package dev.planetarium.sky.plugin.vocab.data

import dev.planetarium.sky.plugin.vocab.compat.RevlogRow
import dev.planetarium.sky.plugin.vocab.session.CardQueue
import dev.planetarium.sky.pluginapi.PluginDatabase
import dev.planetarium.sky.pluginapi.PluginSqlTransaction

/**
 * `context.database` 上的薄仓储：只读查询走 `query`，写入与多语句读取走 [tx]（一个 SQLCipher 事务）。
 * 业务规则（评分、毕业、导入去重）在 Service 层组合这些原语。
 */
class VocabRepository(private val db: PluginDatabase) {

    suspend fun createSchema() {
        db.inTransaction { VocabSchema.CREATE_STATEMENTS.forEach { exec(it) } }
    }

    suspend fun <T> tx(block: PluginSqlTransaction.() -> T): T = db.inTransaction(block)

    // ---- 词书

    suspend fun listDecks(): List<Deck> = db.query(VocabQueries.DECKS).map(::rowToDeck)
    suspend fun getDeck(id: Long): Deck? = db.query(VocabQueries.DECK_BY_ID, listOf(id)).firstOrNull()?.let(::rowToDeck)
    suspend fun findDeckByName(name: String): Deck? = db.query(VocabQueries.DECK_BY_NAME, listOf(name.trim())).firstOrNull()?.let(::rowToDeck)

    /** 词书维度计数（含“此刻可复习”）。 */
    suspend fun deckCounts(nowMs: Long, nextCutoffMs: Long): Map<Long, DeckCounts> {
        val out = linkedMapOf<Long, DeckCounts>()
        db.query(VocabQueries.NOTE_COUNTS).forEach { row ->
            val deckId = row.long("deck_id") ?: return@forEach
            out[deckId] = DeckCounts(deckId = deckId, notes = (row.long("cnt") ?: 0L).toInt())
        }
        db.query(VocabQueries.CARD_COUNTS, listOf(nowMs, nextCutoffMs)).forEach { row ->
            val deckId = row.long("deck_id") ?: return@forEach
            val cnt = (row.long("cnt") ?: 0L).toInt()
            val due = (row.long("due_cnt") ?: 0L).toInt()
            val base = out[deckId] ?: DeckCounts(deckId)
            out[deckId] = when (row.string("queue")) {
                CardQueue.NEW.dbValue -> base.copy(newCards = base.newCards + cnt)
                CardQueue.LEARNING.dbValue, CardQueue.RELEARNING.dbValue -> base.copy(learning = base.learning + cnt, dueNow = base.dueNow + due)
                CardQueue.REVIEW.dbValue -> base.copy(review = base.review + cnt, dueNow = base.dueNow + due)
                CardQueue.SUSPENDED.dbValue -> base.copy(suspended = base.suspended + cnt)
                CardQueue.BURIED.dbValue -> base.copy(buried = base.buried + cnt)
                else -> base
            }
        }
        return out
    }

    // ---- 词条

    suspend fun getNote(id: Long): Note? = db.query(VocabQueries.NOTE_BY_ID, listOf(id)).firstOrNull()?.let(::rowToNote)
    suspend fun findNoteByGuid(guid: String): Note? = db.query(VocabQueries.NOTE_BY_GUID, listOf(guid)).firstOrNull()?.let(::rowToNote)
    suspend fun findNoteByWord(deckId: Long, word: String): Note? =
        db.query(VocabQueries.NOTE_BY_WORD, listOf(deckId, word.trim())).firstOrNull()?.let(::rowToNote)

    suspend fun listNotes(deckId: Long, query: String?, sort: NoteSort, limit: Int, offset: Int, tag: String? = null): List<Note> {
        val withSearch = !query.isNullOrBlank()
        val withTag = !tag.isNullOrBlank()
        return db.query(VocabQueries.notesQuery(withSearch, withTag, sort), VocabQueries.searchArgs(deckId, query, tag) + listOf(limit.toLong(), offset.toLong()))
            .map(::rowToNote)
    }

    suspend fun countNotes(deckId: Long, query: String?, tag: String? = null): Int {
        val withSearch = !query.isNullOrBlank()
        val withTag = !tag.isNullOrBlank()
        return (db.query(VocabQueries.countNotesQuery(withSearch, withTag), VocabQueries.searchArgs(deckId, query, tag)).firstOrNull()?.long("cnt") ?: 0L).toInt()
    }

    /** 标签 → 词条数，按数量降序、名称升序；[deckId] 为 null 时统计全部词书。 */
    suspend fun tagCounts(deckId: Long?): Map<String, Int> {
        val rows = if (deckId == null) db.query(VocabQueries.TAGS_ALL) else db.query(VocabQueries.TAGS_DECK, listOf(deckId))
        val counts = HashMap<String, Int>()
        for (row in rows) {
            for (tag in row.string("tags").orEmpty().split(' ')) {
                if (tag.isNotEmpty()) counts[tag] = (counts[tag] ?: 0) + 1
            }
        }
        return counts.entries
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
            .associateTo(LinkedHashMap()) { it.key to it.value }
    }

    /** 跨词书搜索（单词 / 释义 / 读音 / 标签），按单词排序。 */
    suspend fun searchAllNotes(query: String, limit: Int): List<Note> {
        val like = VocabQueries.likeArg(query)
        return db.query(VocabQueries.SEARCH_ALL_NOTES, listOf(like, like, like, like, limit.toLong())).map(::rowToNote)
    }

    /** 跨词书重复的单词（忽略大小写与首尾空白），每组按创建时间升序。 */
    suspend fun duplicateWordGroups(limit: Int): List<List<Note>> {
        val words = db.query(VocabQueries.DUPLICATE_WORDS, listOf(limit.toLong())).mapNotNull { it.string("w") }
        if (words.isEmpty()) return emptyList()
        val notes = words.chunked(CHUNK).flatMap { chunk -> db.query(VocabQueries.notesByLowerWordsQuery(chunk.size), chunk).map(::rowToNote) }
        val grouped = notes.groupBy { it.word.trim().lowercase() }
        return words.mapNotNull { w -> grouped[w]?.takeIf { it.size > 1 } }
    }

    suspend fun allNotes(): List<Note> = db.query(VocabQueries.ALL_NOTES).map(::rowToNote)

    // ---- 卡片

    suspend fun getCard(id: Long): Card? = db.query(VocabQueries.CARD_BY_ID, listOf(id)).firstOrNull()?.let(::rowToCard)
    suspend fun cardsForNote(noteId: Long): List<Card> = db.query(VocabQueries.CARDS_FOR_NOTE, listOf(noteId)).map(::rowToCard)
    suspend fun allCards(): List<Card> = db.query(VocabQueries.ALL_CARDS).map(::rowToCard)

    /** 多个词条的全部卡片，按词条 id 分组（词条列表的状态点）。 */
    suspend fun cardsForNotes(noteIds: Collection<Long>): Map<Long, List<Card>> = noteIds.chunked(CHUNK).flatMap { chunk ->
        db.query("SELECT * FROM vocab_cards WHERE note_id IN (${VocabQueries.placeholders(chunk.size)}) ORDER BY id", chunk).map(::rowToCard)
    }.groupBy { it.noteId }

    suspend fun cardsByIds(ids: Collection<Long>): List<Card> = ids.chunked(CHUNK).flatMap { chunk ->
        db.query("SELECT * FROM vocab_cards WHERE id IN (${VocabQueries.placeholders(chunk.size)})", chunk).map(::rowToCard)
    }

    suspend fun notesByIds(ids: Collection<Long>): List<Note> = ids.chunked(CHUNK).flatMap { chunk ->
        db.query("SELECT * FROM vocab_notes WHERE id IN (${VocabQueries.placeholders(chunk.size)})", chunk).map(::rowToNote)
    }

    /** 卡片 + 词条 + 词书名，按给定 id 顺序返回（缺失的 id 跳过）。 */
    suspend fun cardViews(ids: List<Long>): List<CardView> {
        if (ids.isEmpty()) return emptyList()
        val cards = cardsByIds(ids).associateBy { it.id }
        val notes = notesByIds(cards.values.map { it.noteId }.distinct()).associateBy { it.id }
        val decks = listDecks().associateBy { it.id }
        return ids.mapNotNull { id ->
            val card = cards[id] ?: return@mapNotNull null
            val note = notes[card.noteId] ?: return@mapNotNull null
            CardView(card, note, decks[note.deckId]?.name ?: "")
        }
    }

    suspend fun countNewCards(deckId: Long?): Int {
        val row = if (deckId == null) db.query(VocabQueries.NEW_CARD_COUNT_ALL).firstOrNull() else db.query(VocabQueries.NEW_CARD_COUNT_DECK, listOf(deckId)).firstOrNull()
        return (row?.long("cnt") ?: 0L).toInt()
    }

    suspend fun countLearnedOnDay(dayIndex: Long, deckId: Long?): Int {
        val row = if (deckId == null) {
            db.query(VocabQueries.LEARNED_ON_DAY_ALL, listOf(dayIndex)).firstOrNull()
        } else {
            db.query(VocabQueries.LEARNED_ON_DAY_DECK, listOf(dayIndex, deckId)).firstOrNull()
        }
        return (row?.long("cnt") ?: 0L).toInt()
    }

    suspend fun leechCards(limit: Int): List<Card> = db.query(VocabQueries.LEECH_CARDS, listOf(limit.toLong())).map(::rowToCard)

    // ---- 日志与统计

    suspend fun logsForCard(cardId: Long, limit: Int): List<ReviewLogEntry> =
        db.query(VocabQueries.LOGS_FOR_CARD, listOf(cardId, limit.toLong())).map(::rowToLog)

    suspend fun allLogs(): List<ReviewLogEntry> = db.query(VocabQueries.ALL_LOGS).map(::rowToLog)

    suspend fun revlogRows(): List<RevlogRow> = db.query(VocabQueries.REVLOG_EXPORT).mapNotNull { row ->
        val rating = row.long("rating")?.toInt() ?: return@mapNotNull null
        val state = row.long("optimizer_state")?.toInt() ?: return@mapNotNull null
        if (rating !in 1..4 || state !in 0..3) return@mapNotNull null
        RevlogRow(
            cardId = row.long("card_id") ?: return@mapNotNull null,
            reviewMs = row.long("review_ms") ?: return@mapNotNull null,
            rating = rating,
            optimizerState = state,
            durationMs = row.long("duration_ms"),
        )
    }

    data class LogStat(val kind: String, val rating: Int, val count: Int, val durationMs: Long)

    suspend fun logStats(fromMs: Long, toMs: Long): List<LogStat> =
        db.query(VocabQueries.LOG_STATS_BETWEEN, listOf(fromMs, toMs)).map { row ->
            LogStat(
                kind = row.string("kind").orEmpty(),
                rating = (row.long("rating") ?: 0L).toInt(),
                count = (row.long("cnt") ?: 0L).toInt(),
                durationMs = row.long("dur") ?: 0L,
            )
        }

    suspend fun dueTimesBetween(fromMs: Long, toMs: Long): List<Long> =
        db.query(VocabQueries.DUE_FORECAST, listOf(fromMs, toMs)).mapNotNull { it.long("due_ms") }

    /** 每个日界日的学习 / 复习记录条数（key = dayIndex）。[dayShiftMs] = 时区偏移 − 日界小时 × 1 小时。 */
    suspend fun logsPerDay(fromMs: Long, toMs: Long, dayShiftMs: Long): Map<Long, Int> =
        db.query(VocabQueries.LOGS_PER_DAY, listOf(dayShiftMs, fromMs, toMs))
            .associate { (it.long("day") ?: 0L) to (it.long("cnt") ?: 0L).toInt() }

    data class DeckRetentionRow(val deckId: Long, val reviews: Int, val recalled: Int)

    suspend fun deckRetention(fromMs: Long, toMs: Long): List<DeckRetentionRow> =
        db.query(VocabQueries.DECK_RETENTION, listOf(fromMs, toMs)).map {
            DeckRetentionRow(it.long("deck_id") ?: 0L, (it.long("cnt") ?: 0L).toInt(), (it.long("recalled") ?: 0L).toInt())
        }

    // ---- 会话

    suspend fun getSession(id: Long): SessionRow? = db.query(VocabQueries.SESSION_BY_ID, listOf(id)).firstOrNull()?.let(::rowToSession)
    suspend fun activeSession(kind: String): SessionRow? = db.query(VocabQueries.ACTIVE_SESSION, listOf(kind)).firstOrNull()?.let(::rowToSession)
}
