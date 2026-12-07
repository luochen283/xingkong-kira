package dev.planetarium.sky.plugin.vocab.core

import dev.planetarium.sky.plugin.vocab.data.AudioRefs
import dev.planetarium.sky.plugin.vocab.data.Card
import dev.planetarium.sky.plugin.vocab.data.Deck
import dev.planetarium.sky.plugin.vocab.data.DeckCounts
import dev.planetarium.sky.plugin.vocab.data.Note
import dev.planetarium.sky.plugin.vocab.data.NoteDraft
import dev.planetarium.sky.plugin.vocab.data.NoteSort
import dev.planetarium.sky.plugin.vocab.data.VocabKeys
import dev.planetarium.sky.plugin.vocab.data.VocabRepository
import dev.planetarium.sky.plugin.vocab.data.VocabSettings
import dev.planetarium.sky.plugin.vocab.data.VocabSettingsSnapshot
import dev.planetarium.sky.plugin.vocab.data.deleteNotesCascade
import dev.planetarium.sky.plugin.vocab.data.ensureCardsForNote
import dev.planetarium.sky.plugin.vocab.data.insertDeck
import dev.planetarium.sky.plugin.vocab.data.insertNote
import dev.planetarium.sky.plugin.vocab.data.moveNotes
import dev.planetarium.sky.plugin.vocab.data.nextManualOrder
import dev.planetarium.sky.plugin.vocab.data.selectCard
import dev.planetarium.sky.plugin.vocab.data.selectCardsForNote
import dev.planetarium.sky.plugin.vocab.data.selectDeck
import dev.planetarium.sky.plugin.vocab.data.selectDeckByName
import dev.planetarium.sky.plugin.vocab.data.selectNote
import dev.planetarium.sky.plugin.vocab.data.selectNoteByWord
import dev.planetarium.sky.plugin.vocab.data.selectNotesByIds
import dev.planetarium.sky.plugin.vocab.data.selectNotesWithTag
import dev.planetarium.sky.plugin.vocab.data.setCardsQueue
import dev.planetarium.sky.plugin.vocab.data.setNoteManualOrder
import dev.planetarium.sky.plugin.vocab.data.setNoteStarred
import dev.planetarium.sky.plugin.vocab.data.setNoteTags
import dev.planetarium.sky.plugin.vocab.data.updateDeck
import dev.planetarium.sky.plugin.vocab.data.updateNoteFields
import dev.planetarium.sky.plugin.vocab.data.deleteDeckCascade
import dev.planetarium.sky.plugin.vocab.fsrs.FsrsScheduler
import dev.planetarium.sky.plugin.vocab.session.CardQueue
import dev.planetarium.sky.plugin.vocab.session.DayIndex
import dev.planetarium.sky.plugin.vocab.util.VocabGuid
import dev.planetarium.sky.pluginapi.PluginContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicBoolean

/** 用户可见的业务错误（文案直接展示）。 */
class VocabException(message: String) : IllegalArgumentException(message)

/** 词书 + 计数。 */
data class DeckOverview(val deck: Deck, val counts: DeckCounts)

/** 日界相关的“今天”。 */
data class TodayContext(
    val nowMs: Long,
    val dayIndex: Long,
    val nextCutoffMs: Long,
    val zoneOffsetMs: Long,
    val cutoffHour: Int,
)

/**
 * 词卡学习的业务用例层（适配层）：组合纯逻辑层与 `PluginContext` 能力，所有写入都在当下事务内落库。
 *
 * - 不持有会话内存状态：学习 / 复习进度全部以 `vocab_sessions.state_json` 为准，进程被杀后可恢复；
 * - 时间由 [clock] / [zoneOffset] 注入，纯逻辑层不读系统时钟，便于测试重放；
 * - 其余用例按主题拆在 LearnOps / ReviewOps / ImportExportOps / StatsOps 的扩展函数里。
 */
class VocabService(
    val context: PluginContext,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val zoneOffset: (Long) -> Long = { TimeZone.getDefault().getOffset(it).toLong() },
    /** 事件出口（拓展区实现为 Event-Pipe v2 管道；默认空操作）。 */
    val events: VocabEvents = VocabEvents.None,
    /** 发音播放出口（拓展区实现为 `pronounce_out` 端口；默认不可用）。 */
    val pronunciation: PronunciationPlayer = PronunciationPlayer.None,
) {
    val repo: VocabRepository = VocabRepository(context.database)
    val settingsStore: VocabSettings = VocabSettings(context.kv)

    /** .apkg 导入任务状态（页面观察；任务跑在 pluginScope，离开页面不中断）。见 ApkgImportOps.kt。 */
    val apkgState: MutableStateFlow<ApkgJobState> = MutableStateFlow(ApkgJobState.Idle)
    internal var apkgHandle: ApkgHandle? = null
    internal var apkgJob: Job? = null
    private val schemaReady = AtomicBoolean(false)

    /** 建表（幂等）。activate() 会先调用；页面与端口处理器再调用一次只是保险，不会重复执行。 */
    suspend fun ensureSchema() {
        if (schemaReady.get()) return
        repo.createSchema()
        schemaReady.set(true)
    }

    fun nowMs(): Long = clock()

    suspend fun settings(): VocabSettingsSnapshot = settingsStore.load()

    fun today(settings: VocabSettingsSnapshot, nowMs: Long = nowMs()): TodayContext {
        val offset = zoneOffset(nowMs)
        val day = DayIndex.of(nowMs, settings.dayCutoffHour, offset)
        return TodayContext(
            nowMs = nowMs,
            dayIndex = day,
            nextCutoffMs = DayIndex.startEpochMs(day + 1, settings.dayCutoffHour, offset),
            zoneOffsetMs = offset,
            cutoffHour = settings.dayCutoffHour,
        )
    }

    fun scheduler(settings: VocabSettingsSnapshot, deck: Deck?): FsrsScheduler = FsrsScheduler(settings.fsrsConfig(deck))

    // ------------------------------------------------------------------
    // 词书
    // ------------------------------------------------------------------

    suspend fun listDecks(): List<Deck> = repo.listDecks()

    suspend fun deckOverviews(): List<DeckOverview> {
        val t = today(settings())
        val counts = repo.deckCounts(t.nowMs, t.nextCutoffMs)
        return repo.listDecks().map { DeckOverview(it, counts[it.id] ?: DeckCounts(it.id)) }
    }

    suspend fun getDeck(id: Long): Deck? = repo.getDeck(id)

    suspend fun createDeck(name: String, description: String = ""): Deck {
        val clean = name.trim()
        if (clean.isEmpty()) throw VocabException("词书名称不能为空")
        if (clean.length > 64) throw VocabException("词书名称不能超过 64 个字")
        val now = nowMs()
        return repo.tx {
            if (selectDeckByName(clean) != null) throw VocabException("已有同名词书「$clean」")
            val id = insertDeck(clean, description.trim(), now)
            selectDeck(id) ?: error("词书创建后读取失败")
        }
    }

    /** 查找或创建同名词书；名称为空时拒绝（默认词书名由调用方决定，本体不设"收件箱"之类的约定）。 */
    suspend fun ensureDeck(name: String): Deck {
        val clean = name.trim()
        if (clean.isEmpty()) throw VocabException("词书名称不能为空")
        repo.findDeckByName(clean)?.let { return it }
        val now = nowMs()
        return repo.tx {
            selectDeckByName(clean) ?: run {
                val id = insertDeck(clean, "", now)
                selectDeck(id) ?: error("词书创建后读取失败")
            }
        }
    }

    suspend fun updateDeck(deck: Deck): Deck {
        val clean = deck.name.trim()
        if (clean.isEmpty()) throw VocabException("词书名称不能为空")
        deck.desiredRetention?.let {
            if (it !in VocabSettingsSnapshot.MIN_RETENTION..VocabSettingsSnapshot.MAX_RETENTION) throw VocabException("期望保留率需在 0.70–0.97 之间")
        }
        deck.fsrsParams?.let {
            if (it.isNotBlank() && dev.planetarium.sky.plugin.vocab.fsrs.FsrsParameters.parse(it) == null) throw VocabException("词书的 FSRS 参数无法解析")
        }
        val now = nowMs()
        return repo.tx {
            val existing = selectDeckByName(clean)
            if (existing != null && existing.id != deck.id) throw VocabException("已有同名词书「$clean」")
            updateDeck(deck.copy(name = clean, fsrsParams = deck.fsrsParams?.ifBlank { null }), now)
            // 新开启的方向补卡（只补不删）
            query("SELECT id FROM vocab_notes WHERE deck_id = ?", listOf(deck.id)).mapNotNull { it.long("id") }
                .forEach { noteId -> ensureCardsForNote(noteId, deck.cardDirections, now) }
            selectDeck(deck.id) ?: error("词书更新后读取失败")
        }
    }

    suspend fun deleteDeck(deckId: Long) {
        repo.tx { deleteDeckCascade(deckId) }
        val s = settings()
        if (s.lastDeckId == deckId) settingsStore.putLastDeck(null)
    }

    // ------------------------------------------------------------------
    // 词条
    // ------------------------------------------------------------------

    suspend fun listNotes(deckId: Long, query: String? = null, sort: NoteSort = NoteSort.MANUAL, page: Int = 0, pageSize: Int = PAGE_SIZE, tag: String? = null): List<Note> =
        repo.listNotes(deckId, query, sort, pageSize, page * pageSize, tag)

    suspend fun countNotes(deckId: Long, query: String? = null, tag: String? = null): Int = repo.countNotes(deckId, query, tag)

    // ------------------------------------------------------------------
    // 标签 / 全局搜索 / 重复词（第 3.4 节）
    // ------------------------------------------------------------------

    suspend fun tagCounts(deckId: Long?): Map<String, Int> = repo.tagCounts(deckId)

    /** 把范围内所有词条的标签 [from] 改成 [to]；返回改动的词条数。 */
    suspend fun renameTag(deckId: Long?, from: String, to: String): Int {
        val source = validTag(from)
        val target = validTag(to)
        if (source == target) return 0
        val now = nowMs()
        return repo.tx {
            val notes = selectNotesWithTag(deckId, source)
            for (n in notes) setNoteTags(n.id, n.tagList.map { if (it == source) target else it }.distinct().joinToString(" "), now)
            notes.size
        }
    }

    /** 从范围内所有词条上去掉标签 [tag]；返回改动的词条数。 */
    suspend fun removeTag(deckId: Long?, tag: String): Int {
        val t = validTag(tag)
        val now = nowMs()
        return repo.tx {
            val notes = selectNotesWithTag(deckId, t)
            for (n in notes) setNoteTags(n.id, n.tagList.filterNot { it == t }.joinToString(" "), now)
            notes.size
        }
    }

    /** 从指定词条上去掉若干标签；返回改动的词条数。 */
    suspend fun removeTagsFromNotes(ids: Collection<Long>, tags: Collection<String>): Int {
        val remove = tags.map { validTag(it) }.toSet()
        if (remove.isEmpty() || ids.isEmpty()) return 0
        val now = nowMs()
        return repo.tx {
            var changed = 0
            for (n in selectNotesByIds(ids)) {
                val kept = n.tagList.filterNot { it in remove }
                if (kept.size != n.tagList.size) {
                    setNoteTags(n.id, kept.joinToString(" "), now)
                    changed++
                }
            }
            changed
        }
    }

    private fun validTag(raw: String): String {
        val t = raw.trim()
        if (t.isEmpty()) throw VocabException("标签不能为空")
        if (t.any { it.isWhitespace() || it == ',' || it == '，' || it == '；' }) throw VocabException("标签不能含空格或逗号")
        return t
    }

    suspend fun searchAllNotes(query: String, limit: Int = 200): List<Note> {
        if (query.isBlank()) return emptyList()
        return repo.searchAllNotes(query, limit)
    }

    suspend fun duplicateWordGroups(limit: Int = 100): List<List<Note>> = repo.duplicateWordGroups(limit)

    /** 一组重复词里保留最早创建的那条，删除其余（连同卡片与日志）；返回删除数。 */
    suspend fun dedupeKeepOldest(noteIds: Collection<Long>): Int {
        val notes = repo.notesByIds(noteIds)
        if (notes.size < 2) return 0
        val keep = notes.minWithOrNull(compareBy<Note> { it.createdAtMs }.thenBy { it.id }) ?: return 0
        val remove = notes.filter { it.id != keep.id }.map { it.id }
        deleteNotes(remove)
        return remove.size
    }

    suspend fun getNote(id: Long): Note? = repo.getNote(id)

    suspend fun cardsForNote(noteId: Long): List<Card> = repo.cardsForNote(noteId)

    suspend fun cardsForNotes(noteIds: Collection<Long>): Map<Long, List<Card>> =
        if (noteIds.isEmpty()) emptyMap() else repo.cardsForNotes(noteIds)

    suspend fun createNote(deckId: Long, draft: NoteDraft): Note {
        if (draft.isBlank) throw VocabException("单词不能为空")
        val now = nowMs()
        return repo.tx {
            val deck = selectDeck(deckId) ?: throw VocabException("词书不存在")
            val id = insertNote(deckId, draft, VocabGuid.sanitize(draft.guid) ?: VocabGuid.next(), nextManualOrder(deckId), now)
            ensureCardsForNote(id, deck.cardDirections, now)
            selectNote(id) ?: error("词条创建后读取失败")
        }
    }

    suspend fun updateNote(noteId: Long, draft: NoteDraft): Note {
        if (draft.isBlank) throw VocabException("单词不能为空")
        val now = nowMs()
        return repo.tx {
            val existing = selectNote(noteId) ?: throw VocabException("词条不存在")
            updateNoteFields(noteId, draft, now)
            selectDeck(existing.deckId)?.let { ensureCardsForNote(noteId, it.cardDirections, now) }
            selectNote(noteId) ?: error("词条更新后读取失败")
        }
    }

    suspend fun deleteNotes(ids: Collection<Long>) {
        if (ids.isEmpty()) return
        repo.tx { deleteNotesCascade(ids) }
    }

    suspend fun moveNotes(ids: Collection<Long>, deckId: Long) {
        if (ids.isEmpty()) return
        val now = nowMs()
        repo.tx {
            val deck = selectDeck(deckId) ?: throw VocabException("目标词书不存在")
            moveNotes(ids, deckId, now)
            ids.forEach { ensureCardsForNote(it, deck.cardDirections, now) }
        }
    }

    suspend fun setStarred(noteId: Long, starred: Boolean) {
        repo.tx { setNoteStarred(noteId, starred, nowMs()) }
    }

    /** 手动排序：按给定顺序写 manual_order（1..n），未包含的词条保持原值。 */
    suspend fun reorderNotes(orderedIds: List<Long>) {
        if (orderedIds.isEmpty()) return
        repo.tx { orderedIds.forEachIndexed { index, id -> setNoteManualOrder(id, (index + 1).toLong()) } }
    }

    /** 暂停 / 恢复词条下的全部卡片（恢复时按 FSRS 状态回填队列）。 */
    suspend fun setNoteSuspended(noteId: Long, suspended: Boolean) {
        repo.tx {
            val cards = selectCardsForNote(noteId)
            if (suspended) {
                setCardsQueue(cards.map { it.id }, CardQueue.SUSPENDED)
            } else {
                cards.forEach { card ->
                    val queue = if (card.fsrs.isNew) CardQueue.NEW else CardQueue.forState(card.fsrs.state)
                    setCardsQueue(listOf(card.id), queue)
                }
            }
        }
    }

    suspend fun setCardSuspended(cardId: Long, suspended: Boolean) {
        repo.tx {
            val card = selectCard(cardId) ?: throw VocabException("卡片不存在")
            val queue = when {
                suspended -> CardQueue.SUSPENDED
                card.fsrs.isNew -> CardQueue.NEW
                else -> CardQueue.forState(card.fsrs.state)
            }
            setCardsQueue(listOf(cardId), queue)
        }
    }

    /** 词条完整性检查（计划第 4.2 节“自动检查词卡条目”的第二层含义）。 */
    fun noteIssues(note: Note, deck: Deck, duplicateWords: Set<String>): List<String> {
        val issues = mutableListOf<String>()
        if (note.meaning.isBlank()) issues += "释义为空"
        if (note.reading.isBlank() && "reading" in deck.cardDirections) issues += "读音为空（词书启用了读音卡）"
        if (note.word.trim().lowercase() in duplicateWords) issues += "同词书内有重复单词"
        val fields = listOf(note.word, note.reading, note.meaning, note.example, note.note)
        if (fields.any { HTML_RESIDUE.containsMatchIn(it) }) issues += "字段含有未解析的 HTML 或 [sound:] 残留"
        return issues
    }

    // ------------------------------------------------------------------
    // 设置
    // ------------------------------------------------------------------

    suspend fun saveSettings(s: VocabSettingsSnapshot) {
        if (s.desiredRetention !in VocabSettingsSnapshot.MIN_RETENTION..VocabSettingsSnapshot.MAX_RETENTION) throw VocabException("期望保留率需在 0.70–0.97 之间")
        if (s.batchSize !in VocabSettingsSnapshot.MIN_BATCH..VocabSettingsSnapshot.MAX_BATCH) throw VocabException("批大小需在 3–20 之间")
        if (s.dayCutoffHour !in 0..23) throw VocabException("日界小时需在 0–23 之间")
        if (s.maxIntervalDays < 1) throw VocabException("最大间隔至少 1 天")
        if (s.leechThreshold < 1) throw VocabException("难词阈值至少为 1")
        if (s.listColumns.isEmpty()) throw VocabException("列式自测至少显示一列")
        settingsStore.save(s)
    }

    /** 今日临时追加的新词额度（管道 adjust_daily_quota scope=today，或准备页 +5/+10）。 */
    suspend fun todayExtraQuota(dayIndex: Long): Int {
        val day = context.kv.getLong(VocabKeys.TODAY_EXTRA_QUOTA_DAY) ?: return 0
        if (day != dayIndex) return 0
        return (context.kv.getLong(VocabKeys.TODAY_EXTRA_QUOTA) ?: 0L).toInt()
    }

    suspend fun addTodayExtraQuota(dayIndex: Long, delta: Int): Int {
        val next = (todayExtraQuota(dayIndex) + delta).coerceIn(-500, 500)
        context.kv.putLong(VocabKeys.TODAY_EXTRA_QUOTA_DAY, dayIndex)
        context.kv.putLong(VocabKeys.TODAY_EXTRA_QUOTA, next.toLong())
        return next
    }

    // ------------------------------------------------------------------
    // 连续天数 / 每日目标（事件经 VocabEvents 出口交给拓展区；无拓展时空操作）
    // ------------------------------------------------------------------

    suspend fun streakDays(): Int = (context.kv.getLong(VocabKeys.STREAK_DAYS) ?: 0L).toInt()

    /** 今天有学习 / 复习行为时调用：更新连续天数并在变化时发 streak_updated。 */
    suspend fun touchStreak(dayIndex: Long) {
        val last = context.kv.getLong(VocabKeys.STREAK_LAST_DAY)
        val current = (context.kv.getLong(VocabKeys.STREAK_DAYS) ?: 0L).toInt()
        if (last == dayIndex) return
        val next = if (last == dayIndex - 1) current + 1 else 1
        context.kv.putLong(VocabKeys.STREAK_DAYS, next.toLong())
        context.kv.putLong(VocabKeys.STREAK_LAST_DAY, dayIndex)
        events.streakUpdated(next, next > current)
    }

    /** 新词额度与到期复习全部完成时发 daily_goal_reached（每日最多一次）。 */
    suspend fun checkDailyGoal(t: TodayContext, settings: VocabSettingsSnapshot) {
        if (context.kv.getLong(VocabKeys.DAILY_GOAL_EMITTED_DAY) == t.dayIndex) return
        val learned = repo.countLearnedOnDay(t.dayIndex, null)
        val quota = settings.newPerDay + todayExtraQuota(t.dayIndex)
        val newLeft = repo.countNewCards(null)
        val dueNow = repo.deckCounts(t.nowMs, t.nextCutoffMs).values.sumOf { it.dueNow }
        val learnDone = learned >= quota || newLeft == 0
        if (!learnDone || dueNow > 0) return
        val reviewed = todayReviewedCount(t)
        context.kv.putLong(VocabKeys.DAILY_GOAL_EMITTED_DAY, t.dayIndex)
        events.dailyGoalReached(t.dayIndex, learned, reviewed)
    }

    suspend fun todayReviewedCount(t: TodayContext): Int {
        val start = DayIndex.startEpochMs(t.dayIndex, t.cutoffHour, t.zoneOffsetMs)
        return repo.logStats(start, t.nextCutoffMs).filter { it.kind == "review" || it.kind == "relearn" || it.kind == "learn" }.sumOf { it.count }
    }

    /** 发音播放出口是否就绪（由拓展区提供；无拓展时为 false，页面不显示播放按钮）。 */
    fun pronunciationAvailable(): Boolean = pronunciation.isAvailable()

    /** 词条是否带有本插件存储里的发音文件。 */
    fun hasAudio(note: Note): Boolean = AudioRefs.storagePath(note.audioRef) != null

    /**
     * 把发音文件存入本插件存储（`audio/<sha256>.<ext>`，相同内容只存一份）并写回词条的 audio_ref。
     * 供 Anki 牌组导入（V2）与后续文件导入复用；返回写入的引用。
     */
    suspend fun attachAudio(noteId: Long, bytes: ByteArray, extension: String): String {
        if (bytes.isEmpty()) throw VocabException("音频文件为空")
        if (bytes.size > MAX_AUDIO_BYTES) throw VocabException("音频文件超过 ${MAX_AUDIO_BYTES / 1024 / 1024} MB")
        val ref = try {
            AudioRefs.refFor(bytes, extension)
        } catch (e: IllegalArgumentException) {
            throw VocabException(e.message ?: "不支持的音频格式")
        }
        val path = AudioRefs.storagePath(ref) ?: throw VocabException("音频引用非法")
        if (context.storage.readBytes(path) == null) context.storage.writeAtomic(path, bytes)
        val now = nowMs()
        repo.tx {
            if (selectNote(noteId) == null) throw VocabException("词条不存在")
            exec("UPDATE vocab_notes SET audio_ref = ?, updated_at_ms = ? WHERE id = ?", listOf(ref, now, noteId))
        }
        return ref
    }

    /** 移除词条的发音引用，并清理不再被任何词条引用的发音文件。 */
    suspend fun detachAudio(noteId: Long) {
        val now = nowMs()
        repo.tx {
            if (selectNote(noteId) == null) throw VocabException("词条不存在")
            exec("UPDATE vocab_notes SET audio_ref = NULL, updated_at_ms = ? WHERE id = ?", listOf(now, noteId))
        }
        pruneUnreferencedAudio()
    }

    /** 删除 `audio/` 下没有任何词条引用的文件（发音文件按内容寻址，多个词条可共用一份）。返回删除数。 */
    suspend fun pruneUnreferencedAudio(): Int {
        val referenced = repo.tx {
            query("SELECT DISTINCT audio_ref AS r FROM vocab_notes WHERE audio_ref IS NOT NULL").mapNotNull { row -> AudioRefs.storagePath(row.string("r")) }
        }.toHashSet()
        var removed = 0
        for (path in context.storage.listFiles(AudioRefs.DIR)) {
            val normalized = if (path.startsWith(AudioRefs.DIR + "/")) path else AudioRefs.DIR + "/" + path.substringAfterLast('/')
            if (normalized in referenced) continue
            if (AudioRefs.storagePath(AudioRefs.PREFIX + normalized) == null) continue
            if (context.storage.delete(normalized)) removed++
        }
        return removed
    }

    /**
     * 请求播放发音（计划第 13 节）：出口未就绪或词条没有发音文件时零开销返回 false；
     * 只验证加密流可读并把受限存储路径交给出口签发 `BlobRef`，不在堆上拷贝整段字节。
     * [priority] 用 INTERRUPT 表示"换卡了，停掉上一条"，NORMAL 表示排在后面。
     */
    suspend fun requestAudio(note: Note, tag: String, priority: PlayPriority = PlayPriority.INTERRUPT): Boolean {
        if (!pronunciation.isAvailable()) return false
        val path = AudioRefs.storagePath(note.audioRef) ?: return false
        val probe = context.storage.openReadStream(path)
        if (probe == null) {
            context.logger.w("词卡学习：词条 ${note.id} 的发音文件缺失（$path）")
            return false
        }
        val firstByte = probe.use { it.read() }
        if (firstByte < 0) {
            context.logger.w("词卡学习：词条 ${note.id} 的发音文件为空（$path）")
            return false
        }
        return pronunciation.play(
            note = note,
            relativePath = path,
            mime = AudioRefs.mimeOf(path),
            tag = tag,
            priority = priority,
        )
    }

    // ------------------------------------------------------------------
    // 幂等添加（供拓展区的管道输入等复用：同词书同单词不重复）
    // ------------------------------------------------------------------

    data class AddCardOutcome(val note: Note, val duplicated: Boolean)

    suspend fun addCardIdempotent(deckName: String, draft: NoteDraft): AddCardOutcome {
        if (draft.isBlank) throw VocabException("缺少单词")
        val deck = ensureDeck(deckName)
        val now = nowMs()
        return repo.tx {
            val existing = selectNoteByWord(deck.id, draft.word)
            if (existing != null) {
                AddCardOutcome(existing, duplicated = true)
            } else {
                val id = insertNote(deck.id, draft.copy(word = draft.word.trim()), VocabGuid.next(), nextManualOrder(deck.id), now)
                ensureCardsForNote(id, deck.cardDirections, now)
                AddCardOutcome(selectNote(id) ?: error("词条创建后读取失败"), duplicated = false)
            }
        }
    }

    companion object {
        const val PAGE_SIZE: Int = 100
        /** 单个发音文件上限（约 3 MB）。 */
        const val MAX_AUDIO_BYTES = 3 * 1024 * 1024
        const val LEECH_TAG = "leech"
        private val HTML_RESIDUE = Regex("""<[a-zA-Z/][^>]*>|\[sound:[^]]*]|&[a-zA-Z#0-9]+;""")
    }
}
