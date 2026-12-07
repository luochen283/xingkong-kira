package dev.planetarium.sky.plugin.vocab.core

import dev.planetarium.sky.plugin.vocab.compat.ApkgReader
import dev.planetarium.sky.plugin.vocab.compat.ApkgWriter
import dev.planetarium.sky.plugin.vocab.data.AudioRefs
import dev.planetarium.sky.plugin.vocab.data.Card
import dev.planetarium.sky.plugin.vocab.data.Note
import dev.planetarium.sky.plugin.vocab.data.ReviewLogEntry
import dev.planetarium.sky.plugin.vocab.data.VocabSchema
import dev.planetarium.sky.plugin.vocab.fsrs.FsrsState
import dev.planetarium.sky.plugin.vocab.session.CardQueue
import dev.planetarium.sky.plugin.vocab.session.DayIndex
import dev.planetarium.sky.plugin.vocab.util.MiniJson
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.roundToLong

/*
 * `.apkg` 导出（计划第 7.3 节 v0.10 / 剩余清单 B5）：一本词书 → 旧版 2 格式的 Anki 牌组包（见 ApkgWriter），
 * 连发音文件与学习进度（卡片状态 + 复习记录）一起导回 Anki。
 *
 * 进度映射（FSRS → Anki V2 字段）：
 * - 新卡：type 0 / queue 0 / due = 位置；
 * - 复习卡：type 2 / queue 2，due = 相对集合创建日的天数，ivl = 上次复习到到期的天数，factor 由难度反推（导入时的 easeToDifficulty 的逆），
 *   data = {"s":稳定性,"d":难度}（Anki 23.10+ 的 FSRS 记忆状态字段，老版本忽略）；
 * - 学习 / 重学中：type 1 / 3，queue 1，due = 到期的 epoch 秒，left = 1001（剩 1 步）；
 * - 暂停 queue −1、搁置 queue −3。复习记录按种类映射 type（0 学 / 1 复习 / 2 重学 / 4 手工），ivl 不足一天记为负秒数。
 * 图片不随包导出：宿主媒体库只能显示、不能读出字节（MediaStore 没有读取接口）；字段「图片」留空并在结果里计数。
 */

/** 导出用的常量；模型 id 固定，多次导出在 Anki 里会合并成同一个笔记类型。 */
object ApkgExport {
    const val MODEL_ID: Long = 1_700_000_000_777L
    const val DECK_ID_BASE: Long = 1_700_000_000_000L
    const val MAX_LATE_LEARNING_LEFT: Int = 1001
    private const val DAY_MS = DayIndex.DAY_MS

    fun ordOf(direction: String): Int = when (direction) {
        VocabSchema.Direction.REVERSE -> ApkgWriter.ORD_REVERSE
        VocabSchema.Direction.READING -> ApkgWriter.ORD_READING
        else -> ApkgWriter.ORD_FORWARD
    }

    /** 难度 → Anki ease factor（导入时 easeToDifficulty 的逆；1300–5000，空难度按 2500）。 */
    fun factorOf(difficulty: Double?): Long {
        if (difficulty == null) return 2500L
        val ease = 2.5 - (difficulty - 5.0) * 1.2 / 5.0
        return (ease * 1000.0).roundToLong().coerceIn(1300L, 5000L)
    }

    /** 间隔毫秒 → Anki 间隔：≥ 1 天记天数，不足一天记负秒数，0 记 0。 */
    fun ankiInterval(ms: Long): Long = when {
        ms <= 0L -> 0L
        ms >= DAY_MS -> (ms.toDouble() / DAY_MS).roundToLong().coerceAtLeast(1L)
        else -> -(ms / 1000L)
    }

    fun revlogType(kind: String): Int = when (kind) {
        VocabSchema.LogKind.LEARN_SESSION, VocabSchema.LogKind.LEARN -> 0
        VocabSchema.LogKind.REVIEW -> 1
        VocabSchema.LogKind.RELEARN -> 2
        else -> 4
    }

    fun memoryData(card: Card): String {
        val s = card.fsrs.stability
        val d = card.fsrs.difficulty
        return if (s == null || d == null) "" else MiniJson.encode(linkedMapOf("s" to s, "d" to d))
    }

    /** 一张本地卡 → Anki 卡行。[position] 新卡在牌组里的顺序；[crtDay] 集合创建日的 dayIndex。 */
    fun toCardRow(
        card: Card,
        ankiId: Long,
        ankiNoteId: Long,
        position: Long,
        crtDay: Long,
        cutoffHour: Int,
        zoneOffsetMs: Long,
        nowSec: Long,
    ): ApkgWriter.CardRow {
        val fsrs = card.fsrs
        fun dayOf(ms: Long): Long = DayIndex.of(ms, cutoffHour, zoneOffsetMs) - crtDay
        fun queueOr(active: Int): Int = when (card.queue) {
            CardQueue.SUSPENDED -> -1
            CardQueue.BURIED -> -3
            else -> active
        }
        val ord = ordOf(card.direction)
        return when {
            fsrs.isNew -> ApkgWriter.CardRow(
                id = ankiId, noteId = ankiNoteId, ord = ord, type = 0, queue = queueOr(0), due = position, ivl = 0L, factor = 0L,
                reps = card.reps, lapses = card.lapses, left = 0, data = "", modSec = nowSec,
            )
            fsrs.state == FsrsState.REVIEW -> {
                val last = fsrs.lastReviewEpochMs ?: (fsrs.dueEpochMs - DAY_MS)
                val ivl = ((fsrs.dueEpochMs - last).toDouble() / DAY_MS).roundToLong().coerceAtLeast(1L)
                ApkgWriter.CardRow(
                    id = ankiId, noteId = ankiNoteId, ord = ord, type = 2, queue = queueOr(2), due = dayOf(fsrs.dueEpochMs), ivl = ivl,
                    factor = factorOf(fsrs.difficulty), reps = card.reps, lapses = card.lapses, left = 0, data = memoryData(card), modSec = nowSec,
                )
            }
            fsrs.state == FsrsState.RELEARNING -> ApkgWriter.CardRow(
                id = ankiId, noteId = ankiNoteId, ord = ord, type = 3, queue = queueOr(1), due = fsrs.dueEpochMs / 1000L,
                ivl = (fsrs.stability ?: 1.0).roundToLong().coerceAtLeast(1L), factor = factorOf(fsrs.difficulty),
                reps = card.reps, lapses = card.lapses, left = MAX_LATE_LEARNING_LEFT, data = memoryData(card), modSec = nowSec,
            )
            else -> ApkgWriter.CardRow(
                id = ankiId, noteId = ankiNoteId, ord = ord, type = 1, queue = queueOr(1), due = fsrs.dueEpochMs / 1000L, ivl = 0L, factor = 0L,
                reps = card.reps, lapses = card.lapses, left = MAX_LATE_LEARNING_LEFT, data = memoryData(card), modSec = nowSec,
            )
        }
    }

    fun toRevlogRow(log: ReviewLogEntry, ankiId: Long, ankiCardId: Long): ApkgWriter.RevlogRow {
        val type = revlogType(log.kind)
        return ApkgWriter.RevlogRow(
            id = ankiId,
            cardId = ankiCardId,
            ease = if (type == 4) 0 else log.rating.coerceIn(1, 4),
            ivl = ankiInterval(log.scheduledMs),
            lastIvl = ankiInterval(log.elapsedMs),
            factor = if (type == 0) 0L else factorOf(log.difficultyAfter),
            timeMs = (log.durationMs ?: 0L).coerceIn(0L, 600_000L),
            type = type,
        )
    }

    /** 笔记字段：单词 / 读音 / 释义 / 例句 / 备注 / 发音 / 图片（图片留空，见文件头注释）。 */
    fun fieldsOf(note: Note, soundFileName: String?): List<String> = listOf(
        ApkgWriter.htmlField(note.word),
        ApkgWriter.htmlField(note.reading),
        ApkgWriter.htmlField(note.meaning),
        ApkgWriter.htmlField(note.example),
        ApkgWriter.htmlField(note.note),
        soundFileName?.let { ApkgWriter.soundTag(it) }.orEmpty(),
        "",
    )
}

/** 一本词书导出为 `.apkg`（留档 `exports/`，再由导出页「保存到… / 分享」交给用户）。 */
suspend fun VocabService.exportApkg(deckId: Long): ExportResult {
    val deck = getDeck(deckId) ?: throw VocabException("词书不存在或已删除")
    val s = settings()
    val now = nowMs()
    val t = today(s, now)
    val notes = repo.allNotes().filter { it.deckId == deckId }.sortedWith(compareBy({ it.manualOrder }, { it.id }))
    if (notes.isEmpty()) throw VocabException("「${deck.name}」没有词条，无法导出")
    val noteIds = notes.mapTo(HashSet()) { it.id }
    val cards = repo.allCards().filter { it.noteId in noteIds }
    val cardIds = cards.mapTo(HashSet()) { it.id }
    val logs = repo.allLogs().filter { it.cardId in cardIds }

    // 集合创建日：比最早的数据再早一天，落在用户日界上，保证所有"相对天数"非负
    val earliest = listOfNotNull(
        deck.createdAtMs,
        notes.minOf { it.createdAtMs },
        logs.minOfOrNull { it.reviewMs },
        cards.mapNotNull { it.fsrs.lastReviewEpochMs }.minOrNull(),
    ).min()
    val crtDay = DayIndex.of(earliest, t.cutoffHour, t.zoneOffsetMs) - 1
    val crtSec = DayIndex.startEpochMs(crtDay, t.cutoffHour, t.zoneOffsetMs) / 1000L
    val nowSec = now / 1000L

    // 发音文件：内容寻址，包内文件名 = sha256.ext；超出内存预算的跳过（字段里也不写 [sound:]，避免 Anki 报缺媒体）
    val audio = ArrayList<Pair<String, ByteArray>>()
    val audioNameByPath = HashMap<String, String>()
    var audioSkipped = 0
    var budget = MAX_BACKUP_AUDIO_BYTES
    for (path in notes.mapNotNull { AudioRefs.storagePath(it.audioRef) }.distinct().sorted()) {
        val bytes = context.storage.readBytes(path) ?: continue
        if (bytes.size > budget) {
            audioSkipped++
            continue
        }
        budget -= bytes.size
        val name = path.substringAfterLast('/')
        audio += name to bytes
        audioNameByPath[path] = name
    }
    val imagesSkipped = notes.count { !it.imageRef.isNullOrBlank() }

    val usedNoteIds = HashSet<Long>()
    val usedLogIds = HashSet<Long>()
    fun unique(id: Long, used: HashSet<Long>): Long {
        var x = id
        while (!used.add(x)) x++
        return x
    }
    val ankiNoteId = HashMap<Long, Long>()
    val noteRows = notes.map { n ->
        val id = unique(n.createdAtMs.coerceAtLeast(1L), usedNoteIds)
        ankiNoteId[n.id] = id
        val sound = AudioRefs.storagePath(n.audioRef)?.let { audioNameByPath[it] }
        ApkgWriter.NoteRow(id = id, guid = n.guid, fields = ApkgExport.fieldsOf(n, sound), tags = n.tagList, modSec = n.updatedAtMs / 1000L)
    }
    val position = HashMap<Long, Long>()
    notes.forEachIndexed { i, n -> position[n.id] = (i + 1).toLong() }
    val ankiCardId = HashMap<Long, Long>()
    val cardRows = cards.sortedWith(compareBy({ ankiNoteId.getValue(it.noteId) }, { ApkgExport.ordOf(it.direction) })).map { c ->
        val nid = ankiNoteId.getValue(c.noteId)
        val cid = nid * 10L + ApkgExport.ordOf(c.direction)
        ankiCardId[c.id] = cid
        ApkgExport.toCardRow(c, cid, nid, position.getValue(c.noteId), crtDay, t.cutoffHour, t.zoneOffsetMs, nowSec)
    }
    val revlogRows = logs.sortedWith(compareBy({ it.reviewMs }, { it.id })).map { l ->
        ApkgExport.toRevlogRow(l, unique(l.reviewMs, usedLogIds), ankiCardId.getValue(l.cardId))
    }

    val collection = ApkgWriter.collectionBytes(
        ApkgWriter.Collection(
            crtSec = crtSec, nowMs = now, deckId = ApkgExport.DECK_ID_BASE + deckId, deckName = deck.name,
            modelId = ApkgExport.MODEL_ID, notes = noteRows, cards = cardRows, revlog = revlogRows,
        ),
    )
    val stub = ApkgWriter.stubAnki2Bytes(crtSec, now)
    val mediaIndex = ApkgWriter.mediaIndexJson(audio.map { it.first }).toByteArray(Charsets.UTF_8)

    val fileName = "anki-${safeName(deck.name)}-${stamp()}.apkg"
    var total = 0L
    context.storage.writeStreamAtomic("exports/$fileName") { raw ->
        val counting = object : java.io.FilterOutputStream(raw) {
            override fun write(b: Int) {
                out.write(b)
                total++
            }

            override fun write(b: ByteArray, off: Int, len: Int) {
                out.write(b, off, len)
                total += len
            }

            override fun close() {
                flush() // 底层流由存储层关闭
            }
        }
        ZipOutputStream(counting).use { zip ->
            fun deflated(name: String, bytes: ByteArray) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
            deflated("meta", ApkgWriter.META_V2)
            deflated(ApkgReader.ENTRY_ANKI21, collection)
            deflated(ApkgReader.ENTRY_ANKI2, stub)
            deflated(ApkgReader.ENTRY_MEDIA, mediaIndex)
            audio.forEachIndexed { i, (_, bytes) ->
                val entry = ZipEntry(i.toString())
                entry.method = ZipEntry.STORED // 音频本身已压缩
                entry.size = bytes.size.toLong()
                entry.compressedSize = bytes.size.toLong()
                entry.crc = CRC32().also { it.update(bytes) }.value
                zip.putNextEntry(entry)
                zip.write(bytes)
                zip.closeEntry()
            }
        }
    }
    return ExportResult(
        fileName = fileName, text = "", copiedToClipboard = false, sizeBytes = total.toInt(),
        audioFiles = audio.size, audioSkipped = audioSkipped, imagesSkipped = imagesSkipped,
        notes = notes.size, cards = cards.size, logs = logs.size,
    )
}
