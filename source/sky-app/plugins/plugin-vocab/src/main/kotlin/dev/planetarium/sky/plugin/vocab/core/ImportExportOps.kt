package dev.planetarium.sky.plugin.vocab.core

import dev.planetarium.sky.plugin.vocab.compat.AnkiTextCodec
import dev.planetarium.sky.plugin.vocab.compat.ExportNote
import dev.planetarium.sky.plugin.vocab.compat.ImportParseResult
import dev.planetarium.sky.plugin.vocab.compat.ImportedRow
import dev.planetarium.sky.plugin.vocab.compat.OptimizerRevlogCsv
import dev.planetarium.sky.plugin.vocab.compat.VocabBackupJson
import dev.planetarium.sky.plugin.vocab.data.AudioRefs
import dev.planetarium.sky.plugin.vocab.data.ImageRefs
import dev.planetarium.sky.plugin.vocab.data.Card
import dev.planetarium.sky.plugin.vocab.data.NoteDraft
import dev.planetarium.sky.plugin.vocab.data.ReviewLogEntry
import dev.planetarium.sky.plugin.vocab.data.VocabSettings
import dev.planetarium.sky.plugin.vocab.data.countLogsForCard
import dev.planetarium.sky.plugin.vocab.data.ensureCardsForNote
import dev.planetarium.sky.plugin.vocab.data.insertCardWithState
import dev.planetarium.sky.plugin.vocab.data.insertDeck
import dev.planetarium.sky.plugin.vocab.data.insertLog
import dev.planetarium.sky.plugin.vocab.data.insertNote
import dev.planetarium.sky.plugin.vocab.data.nextManualOrder
import dev.planetarium.sky.plugin.vocab.data.selectCardsForNote
import dev.planetarium.sky.plugin.vocab.data.selectDeck
import dev.planetarium.sky.plugin.vocab.data.selectDeckByName
import dev.planetarium.sky.plugin.vocab.data.selectNote
import dev.planetarium.sky.plugin.vocab.data.selectNoteByGuid
import dev.planetarium.sky.plugin.vocab.data.selectNoteByWord
import dev.planetarium.sky.plugin.vocab.data.updateCard
import dev.planetarium.sky.plugin.vocab.data.updateNoteFields
import dev.planetarium.sky.plugin.vocab.fsrs.FsrsCard
import dev.planetarium.sky.plugin.vocab.fsrs.FsrsState
import dev.planetarium.sky.plugin.vocab.session.CardQueue
import dev.planetarium.sky.plugin.vocab.util.VocabGuid
import dev.planetarium.sky.pluginapi.DocumentSaveResult
import dev.planetarium.sky.pluginapi.DocumentShareResult
import dev.planetarium.sky.pluginapi.PluginSqlTransaction

/*
 * 导入 / 导出（计划第 7 节 V1）：文本粘贴导入、Anki 文本导出、fsrs-optimizer 日志 CSV、JSON 全量备份。
 * 导出先 storage.writeAtomic("exports/<name>") 留档，再复制到剪贴板（sensitive = false）。
 */

/** 常规列 → 字段的映射（0 起的列下标；null 表示忽略）。 */
data class ImportMapping(
    val word: Int? = 0,
    val meaning: Int? = 1,
    val reading: Int? = 2,
    val example: Int? = 3,
    val note: Int? = 4,
) {
    fun draft(row: ImportedRow, source: String): NoteDraft {
        fun col(i: Int?): String = i?.let { row.fields.getOrNull(it) }?.trim().orEmpty()
        return NoteDraft(
            word = col(word),
            meaning = col(meaning),
            reading = col(reading),
            example = col(example),
            note = col(note),
            tags = row.tags.joinToString(" "),
            guid = VocabGuid.sanitize(row.guid),
            source = source,
        )
    }

    companion object {
        /** 默认映射：第 1 列单词、第 2 列释义、第 3 列读音、第 4 列例句、第 5 列备注；列数不足的置空。 */
        fun forColumns(count: Int): ImportMapping = ImportMapping(
            word = 0.takeIf { count > 0 },
            meaning = 1.takeIf { count > 1 },
            reading = 2.takeIf { count > 2 },
            example = 3.takeIf { count > 3 },
            note = 4.takeIf { count > 4 },
        )
    }
}

/** 同词书同单词（或同 guid）已存在时的处理。 */
enum class DuplicatePolicy { SKIP, UPDATE, APPEND }

data class ImportReport(
    val imported: Int = 0,
    val updated: Int = 0,
    val skipped: Int = 0,
    val failed: Int = 0,
    val mediaSkipped: Int = 0,
    val errors: List<String> = emptyList(),
    /** zip 备份恢复时写回的发音文件数。 */
    val audioRestored: Int = 0,
) {
    val total: Int get() = imported + updated + skipped + failed
    fun summary(): String = buildString {
        append("新增 $imported")
        if (updated > 0) append("，更新 $updated")
        if (skipped > 0) append("，跳过 $skipped")
        if (failed > 0) append("，失败 $failed")
        if (audioRestored > 0) append("；恢复发音文件 $audioRestored 个")
        if (mediaSkipped > 0) append("；$mediaSkipped 个图片 / 音频引用无法导入")
    }
}

data class ExportResult(
    val fileName: String,
    val text: String,
    val copiedToClipboard: Boolean,
    /** 二进制导出（zip 备份）的大小；文本导出为 null，按文本字节数算。 */
    val sizeBytes: Int? = null,
    /** zip 备份 / .apkg 里包含的发音文件数 / 因超出内存上限未包含的数。 */
    val audioFiles: Int = 0,
    val audioSkipped: Int = 0,
    /** .apkg：带图片但图片没有随包导出的词条数（宿主媒体库不可读出字节）。 */
    val imagesSkipped: Int = 0,
    /** .apkg：导出的词条 / 卡片 / 复习记录数。 */
    val notes: Int = 0,
    val cards: Int = 0,
    val logs: Int = 0,
) {
    val bytes: Int get() = sizeBytes ?: text.toByteArray(Charsets.UTF_8).size
    val tooLargeForClipboard: Boolean get() = bytes > CLIPBOARD_SOFT_LIMIT
    /** 文本导出才会进剪贴板；zip 只能保存 / 分享。 */
    val isBinary: Boolean get() = sizeBytes != null

    companion object {
        const val CLIPBOARD_SOFT_LIMIT: Int = 1024 * 1024
    }
}

/** 把导出留档（`exports/<fileName>`）交给用户：另存为 / 分享（宿主文件契约，第 7.3 节 v0.8）。 */
sealed interface ExportDelivery {
    data class Saved(val displayName: String, val sizeBytes: Long) : ExportDelivery
    data object Shared : ExportDelivery
    data object Cancelled : ExportDelivery
    data class Failed(val message: String) : ExportDelivery
}

fun exportMime(fileName: String): String = when (fileName.substringAfterLast('.', "").lowercase()) {
    "json" -> "application/json"
    "csv" -> "text/csv"
    "zip" -> "application/zip"
    "apkg" -> "application/octet-stream"
    else -> "text/plain"
}

suspend fun VocabService.saveExportAs(fileName: String): ExportDelivery {
    val name = exportFileName(fileName) ?: return ExportDelivery.Failed("文件名非法")
    return when (
        val r = context.documents.saveAs(
            sourceRelativePath = "exports/$name",
            suggestedFileName = name,
            mimeType = exportMime(name),
            inCache = false,
        )
    ) {
        is DocumentSaveResult.Saved -> ExportDelivery.Saved(name, r.sizeBytes)
        DocumentSaveResult.Cancelled -> ExportDelivery.Cancelled
        DocumentSaveResult.Busy -> ExportDelivery.Failed("已有另一个文件保存操作正在进行，请稍后再试")
        DocumentSaveResult.Unavailable -> ExportDelivery.Failed("当前宿主尚未开放文件保存能力")
        DocumentSaveResult.MissingSource -> ExportDelivery.Failed("导出文件不存在，请重新导出")
        is DocumentSaveResult.Failed -> ExportDelivery.Failed(r.reason)
    }
}

suspend fun VocabService.shareExport(fileName: String): ExportDelivery {
    val name = exportFileName(fileName) ?: return ExportDelivery.Failed("文件名非法")
    return when (
        val r = context.documents.share(
            sourceRelativePath = "exports/$name",
            displayFileName = name,
            mimeType = exportMime(name),
        )
    ) {
        DocumentShareResult.Launched -> ExportDelivery.Shared
        DocumentShareResult.Unavailable -> ExportDelivery.Failed("当前宿主尚未开放文件分享能力")
        DocumentShareResult.MissingSource -> ExportDelivery.Failed("导出文件不存在，请重新导出")
        is DocumentShareResult.Failed -> ExportDelivery.Failed(r.reason)
    }
}

private fun exportFileName(raw: String): String? = raw.trim().takeIf { it.isNotEmpty() && !it.contains('/') && !it.contains("..") }

/** 完整备份里单次放进内存的发音文件总量上限（`[暂定·可扩展]`）。 */
const val MAX_BACKUP_AUDIO_BYTES: Long = 48L * 1024L * 1024L
const val BACKUP_ZIP_JSON_ENTRY: String = "backup.json"

fun VocabService.parseImport(text: String): ImportParseResult = AnkiTextCodec.parse(text)

/** 分批导入（每 200 行一个事务）；中途某批失败时保留已提交批次并记录行号。 */
suspend fun VocabService.importParsed(
    deckId: Long,
    parsed: ImportParseResult,
    mapping: ImportMapping,
    policy: DuplicatePolicy,
    source: String = "import:text",
): ImportReport {
    var imported = 0
    var updated = 0
    var skipped = 0
    var failed = 0
    val errors = mutableListOf<String>()
    val mediaSkipped = parsed.rows.sumOf { it.images.size + it.sounds.size }
    for (batch in parsed.rows.chunked(IMPORT_BATCH)) {
        try {
            repo.tx {
                val deck = selectDeck(deckId) ?: throw VocabException("词书不存在")
                var order = nextManualOrder(deckId)
                val now = nowMs()
                for (row in batch) {
                    val draft = mapping.draft(row, source)
                    if (draft.isBlank) {
                        failed++
                        if (errors.size < MAX_ERRORS) errors += "第 ${row.line} 行：单词为空"
                        continue
                    }
                    when (upsertNote(deckId, deck.cardDirections, draft, policy, order, now)) {
                        UpsertResult.INSERTED -> {
                            imported++
                            order++
                        }
                        UpsertResult.UPDATED -> updated++
                        UpsertResult.SKIPPED -> skipped++
                    }
                }
            }
        } catch (e: VocabException) {
            failed += batch.size
            if (errors.size < MAX_ERRORS) errors += "第 ${batch.first().line}–${batch.last().line} 行：${e.message}"
        } catch (e: IllegalArgumentException) {
            failed += batch.size
            if (errors.size < MAX_ERRORS) errors += "第 ${batch.first().line}–${batch.last().line} 行：${e.message ?: "数据格式错误"}"
        } catch (e: IllegalStateException) {
            failed += batch.size
            if (errors.size < MAX_ERRORS) errors += "第 ${batch.first().line}–${batch.last().line} 行：${e.message ?: "写入失败"}"
        }
    }
    return ImportReport(imported, updated, skipped, failed, mediaSkipped, errors)
}

/** 无交互导入（管道 add_cards_text）：自动探测 + 默认映射 + 跳过重复。 */
suspend fun VocabService.importText(deckName: String, text: String, policy: DuplicatePolicy = DuplicatePolicy.SKIP, source: String): ImportReport {
    val parsed = AnkiTextCodec.parse(text)
    if (parsed.rows.isEmpty()) return ImportReport(errors = listOf("没有可导入的行"))
    val deck = ensureDeck(deckName)
    return importParsed(deck.id, parsed, ImportMapping.forColumns(parsed.regularColumnCount), policy, source)
}

internal enum class UpsertResult { INSERTED, UPDATED, SKIPPED }

internal fun PluginSqlTransaction.upsertNote(
    deckId: Long,
    directions: Collection<String>,
    draft: NoteDraft,
    policy: DuplicatePolicy,
    manualOrder: Long,
    nowMs: Long,
): UpsertResult = upsertNoteWithId(deckId, directions, draft, policy, manualOrder, nowMs).first

/** 同 [upsertNote]，并返回词条 id（新增的、或按 guid / 单词命中的既有词条）。 */
internal fun PluginSqlTransaction.upsertNoteWithId(
    deckId: Long,
    directions: Collection<String>,
    draft: NoteDraft,
    policy: DuplicatePolicy,
    manualOrder: Long,
    nowMs: Long,
): Pair<UpsertResult, Long> {
    val byGuid = draft.guid?.let { selectNoteByGuid(it) }
    val existing = byGuid ?: if (policy == DuplicatePolicy.APPEND) null else selectNoteByWord(deckId, draft.word)
    return when {
        existing == null -> {
            val id = insertNote(deckId, draft, draft.guid ?: VocabGuid.next(), manualOrder, nowMs)
            ensureCardsForNote(id, directions, nowMs)
            UpsertResult.INSERTED to id
        }
        // 有 guid 匹配：按 guid 更新而不是重复（计划第 7.2 节第 6 条）
        byGuid != null || policy == DuplicatePolicy.UPDATE -> {
            val merged = draft.copy(
                reading = draft.reading.ifBlank { existing.reading },
                meaning = draft.meaning.ifBlank { existing.meaning },
                example = draft.example.ifBlank { existing.example },
                note = draft.note.ifBlank { existing.note },
                tags = (existing.tagList + draft.tags.split(' ').filter { it.isNotBlank() }).distinct().joinToString(" "),
                starred = existing.starred,
                imageRef = existing.imageRef,
                audioRef = existing.audioRef,
            )
            updateNoteFields(existing.id, merged, nowMs)
            ensureCardsForNote(existing.id, directions, nowMs)
            UpsertResult.UPDATED to existing.id
        }
        else -> UpsertResult.SKIPPED to existing.id
    }
}

// ----------------------------------------------------------------------
// 导出
// ----------------------------------------------------------------------

private suspend fun VocabService.exportNotes(deckId: Long): List<ExportNote> {
    val total = repo.countNotes(deckId, null)
    val out = ArrayList<ExportNote>(total)
    var page = 0
    while (true) {
        val notes = repo.listNotes(deckId, null, dev.planetarium.sky.plugin.vocab.data.NoteSort.MANUAL, 500, page * 500)
        if (notes.isEmpty()) break
        notes.mapTo(out) { ExportNote(it.guid, it.word, it.reading, it.meaning, it.example, it.note, it.tagList) }
        page++
    }
    return out
}

suspend fun VocabService.exportAnkiBasic(deckId: Long, includeReadingOnFront: Boolean = true): ExportResult {
    val deck = repo.getDeck(deckId) ?: throw VocabException("词书不存在")
    val text = AnkiTextCodec.exportBasic(deck.name, exportNotes(deckId), includeReadingOnFront)
    return deliverExport("anki-basic-${safeName(deck.name)}-${stamp()}.txt", text, "词卡导出（Anki 文本）")
}

suspend fun VocabService.exportAnkiFiveFields(deckId: Long): ExportResult {
    val deck = repo.getDeck(deckId) ?: throw VocabException("词书不存在")
    val text = AnkiTextCodec.exportFiveFields(deck.name, exportNotes(deckId))
    return deliverExport("anki-${AnkiTextCodec.FIVE_FIELD_NOTETYPE}-${safeName(deck.name)}-${stamp()}.txt", text, "词卡导出（五字段）")
}

suspend fun VocabService.exportRevlogCsv(): ExportResult {
    val rows = repo.revlogRows()
    if (rows.isEmpty()) throw VocabException("还没有复习记录可导出")
    return deliverExport("revlog-${stamp()}.csv", OptimizerRevlogCsv.encode(rows), "复习日志 CSV")
}

suspend fun VocabService.exportBackupJson(): ExportResult =
    deliverExport("vocab-backup-${stamp()}.json", backupJsonText(), "词卡备份 JSON")

/**
 * 完整备份（第 7.3 节 v0.8）：zip 里是 `backup.json`（与 JSON 备份完全相同）+ 被引用的发音文件 `audio/<sha256>.<ext>`。
 * 只留档到 `exports/`（不进剪贴板），再用「保存到… / 分享」交给用户；恢复用 [importBackupZip]。
 * 发音文件要先读进内存再写 zip（插件存储的写入回调不能挂起），总量超过 [MAX_BACKUP_AUDIO_BYTES] 的部分跳过并计数。
 */
suspend fun VocabService.exportBackupZip(): ExportResult {
    val json = backupJsonText().toByteArray(Charsets.UTF_8)
    val referenced = repo.tx {
        query("SELECT DISTINCT audio_ref AS r FROM vocab_notes WHERE audio_ref IS NOT NULL").mapNotNull { row -> AudioRefs.storagePath(row.string("r")) }
    }.distinct().sorted()
    val audio = ArrayList<Pair<String, ByteArray>>()
    var skipped = 0
    var budget = MAX_BACKUP_AUDIO_BYTES
    for (path in referenced) {
        val bytes = context.storage.readBytes(path) ?: continue
        if (bytes.size > budget) {
            skipped++
            continue
        }
        budget -= bytes.size
        audio += path to bytes
    }
    val fileName = "vocab-backup-${stamp()}.zip"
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
        java.util.zip.ZipOutputStream(counting).use { zip ->
            zip.putNextEntry(java.util.zip.ZipEntry(BACKUP_ZIP_JSON_ENTRY))
            zip.write(json)
            zip.closeEntry()
            for ((path, bytes) in audio) {
                val entry = java.util.zip.ZipEntry(path)
                entry.method = java.util.zip.ZipEntry.STORED // 音频本身已压缩
                entry.size = bytes.size.toLong()
                entry.compressedSize = bytes.size.toLong()
                entry.crc = java.util.zip.CRC32().also { it.update(bytes) }.value
                zip.putNextEntry(entry)
                zip.write(bytes)
                zip.closeEntry()
            }
        }
    }
    return ExportResult(fileName, text = "", copiedToClipboard = false, sizeBytes = total.toInt(), audioFiles = audio.size, audioSkipped = skipped)
}

/**
 * 从 zip 备份恢复（宿主文件选择契约）：先把 `audio/` 下合法命名的文件写回存储（已存在的跳过），再按 JSON 备份合并词条。
 * 返回 null 表示用户取消。
 */
suspend fun VocabService.importBackupZip(): ImportReport? {
    val picked = when (val r = pickBinaryFile(MAX_BACKUP_FILE_BYTES)) {
        BinaryFileResult.Cancelled -> return null
        is BinaryFileResult.Failed -> throw VocabException(r.message)
        is BinaryFileResult.Loaded -> r
    }
    var json: String? = null
    var audioRestored = 0
    var audioSkipped = 0
    try {
        java.util.zip.ZipInputStream(java.io.ByteArrayInputStream(picked.bytes)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val name = entry.name
                when {
                    name == BACKUP_ZIP_JSON_ENTRY -> json = String(zip.readBytes(), Charsets.UTF_8)
                    name.startsWith(AudioRefs.DIR + "/") && AudioRefs.storagePath(AudioRefs.PREFIX + name) != null -> {
                        val bytes = zip.readBytes()
                        if (bytes.isEmpty() || bytes.size > VocabService.MAX_AUDIO_BYTES) {
                            audioSkipped++
                        } else if (context.storage.readBytes(name) == null) {
                            context.storage.writeAtomic(name, bytes)
                            audioRestored++
                        }
                    }
                    else -> audioSkipped += if (name.startsWith(AudioRefs.DIR + "/")) 1 else 0
                }
                zip.closeEntry()
            }
        }
    } catch (e: java.util.zip.ZipException) {
        throw VocabException("「${picked.fileName}」不是有效的 zip 备份：${e.message ?: "格式错误"}")
    } catch (e: java.io.IOException) {
        throw VocabException("读取备份失败：${e.message ?: "读写错误"}")
    }
    val text = json ?: throw VocabException("「${picked.fileName}」里没有 $BACKUP_ZIP_JSON_ENTRY，不是本插件的备份")
    val report = importBackupJson(text)
    return report.copy(audioRestored = audioRestored, mediaSkipped = report.mediaSkipped + audioSkipped)
}

private suspend fun VocabService.backupJsonText(): String {
    val decks = repo.listDecks()
    val deckNames = decks.associate { it.id to it.name }
    val notes = repo.allNotes()
    val noteGuid = notes.associate { it.id to it.guid }
    val cards = repo.allCards()
    val cardRef = cards.associate { it.id to (noteGuid[it.noteId] to it.direction) }
    val logs = repo.allLogs()
    val settings = exportSettings()
    val bundle = VocabBackupJson.Bundle(
        exportedAtMs = nowMs(),
        settings = settings,
        decks = decks.map {
            VocabBackupJson.BackupDeck(
                name = it.name, description = it.description, sortOrder = it.sortOrder, archived = it.archived, newPerDay = it.newPerDay,
                reviewLimit = it.reviewLimit, desiredRetention = it.desiredRetention,
                cardDirections = dev.planetarium.sky.plugin.vocab.data.Deck.formatDirections(it.cardDirections),
                learnOrder = it.learnOrder?.name, reviewOrder = it.reviewOrder?.name, fsrsParams = it.fsrsParams,
                createdAtMs = it.createdAtMs, updatedAtMs = it.updatedAtMs,
            )
        },
        notes = notes.mapNotNull { n ->
            val deckName = deckNames[n.deckId] ?: return@mapNotNull null
            VocabBackupJson.BackupNote(
                deckName = deckName, guid = n.guid, word = n.word, reading = n.reading, meaning = n.meaning, example = n.example,
                note = n.note, tags = n.tags, starred = n.starred, manualOrder = n.manualOrder, source = n.source,
                createdAtMs = n.createdAtMs, updatedAtMs = n.updatedAtMs,
                imageRef = n.imageRef, audioRef = n.audioRef,
            )
        },
        cards = cards.mapNotNull { c ->
            val guid = noteGuid[c.noteId] ?: return@mapNotNull null
            VocabBackupJson.BackupCard(
                noteGuid = guid, direction = c.direction, queue = c.queue.dbValue, state = c.fsrs.state.name, step = c.fsrs.step,
                stability = c.fsrs.stability, difficulty = c.fsrs.difficulty, dueMs = c.fsrs.dueEpochMs, lastReviewMs = c.fsrs.lastReviewEpochMs,
                reps = c.reps, lapses = c.lapses, leech = c.leech, learnedDay = c.learnedDay, buriedUntilDay = c.buriedUntilDay,
            )
        },
        reviewLog = logs.mapNotNull { l ->
            val (guid, direction) = cardRef[l.cardId] ?: return@mapNotNull null
            if (guid == null) return@mapNotNull null
            VocabBackupJson.BackupLog(
                noteGuid = guid, direction = direction, reviewMs = l.reviewMs, rating = l.rating, kind = l.kind, stateBefore = l.stateBefore,
                optimizerState = l.optimizerState, scheduledMs = l.scheduledMs, elapsedMs = l.elapsedMs, durationMs = l.durationMs,
                stabilityAfter = l.stabilityAfter, difficultyAfter = l.difficultyAfter, prevCardJson = l.prevCardJson,
            )
        },
    )
    return VocabBackupJson.encode(bundle)
}

/**
 * 导入 JSON 备份（按 guid 合并）：缺失的词书按名创建；词条按 guid 更新或新增；
 * 卡片仅在本地不存在或本地仍是新卡而备份有进度时写入进度；日志只为这些卡片导入。
 */
suspend fun VocabService.importBackupJson(json: String): ImportReport {
    val bundle = try {
        VocabBackupJson.decode(json)
    } catch (e: IllegalArgumentException) {
        throw VocabException(e.message ?: "备份文件无法解析")
    }
    var imported = 0
    var updated = 0
    var skipped = 0
    val errors = mutableListOf<String>()
    val now = nowMs()
    val deckIds = repo.tx {
        bundle.decks.associate { d ->
            val existing = selectDeckByName(d.name)
            d.name to (existing?.id ?: insertDeck(d.name, d.description, now))
        }
    }
    val cardsByGuid = bundle.cards.groupBy { it.noteGuid }
    val logsByRef = bundle.reviewLog.groupBy { it.noteGuid to it.direction }
    // 发音引用只在文件确实在本地存储里时才接受（zip 恢复会先写回文件；纯 JSON 备份跨设备时文件不存在，引用丢弃）。
    val audioFiles = context.storage.listFiles(AudioRefs.DIR)
        .map { if (it.startsWith(AudioRefs.DIR + "/")) it else AudioRefs.DIR + "/" + it.substringAfterLast('/') }
        .toHashSet()
    val pluginId = context.pluginId
    for (batch in bundle.notes.chunked(IMPORT_BATCH)) {
        try {
            repo.tx {
                for (n in batch) {
                    val deckId = deckIds[n.deckName] ?: selectDeckByName(n.deckName)?.id ?: insertDeck(n.deckName, "", now)
                    val deck = selectDeck(deckId) ?: continue
                    val audioRef = n.audioRef?.takeIf { AudioRefs.storagePath(it)?.let(audioFiles::contains) == true }
                    val imageRef = n.imageRef?.takeIf { ImageRefs.decode(it, pluginId) != null }
                    val draft = NoteDraft(
                        word = n.word, reading = n.reading, meaning = n.meaning, example = n.example, note = n.note, tags = n.tags,
                        imageRef = imageRef, audioRef = audioRef,
                        starred = n.starred, guid = n.guid, source = n.source.ifBlank { "import:json" },
                    )
                    val existing = selectNoteByGuid(n.guid)
                    val noteId = if (existing == null) {
                        imported++
                        insertNote(deckId, draft, n.guid, if (n.manualOrder > 0) n.manualOrder else nextManualOrder(deckId), now)
                    } else {
                        updated++
                        // 备份里没有的媒体引用不覆盖本地已有的（旧版 JSON 备份不带引用）
                        updateNoteFields(
                            existing.id,
                            draft.copy(imageRef = imageRef ?: existing.imageRef, audioRef = audioRef ?: existing.audioRef),
                            now,
                        )
                        existing.id
                    }
                    ensureCardsForNote(noteId, deck.cardDirections, now)
                    val localCards = selectCardsForNote(noteId).associateBy { it.direction }
                    for (bc in cardsByGuid[n.guid].orEmpty()) {
                        val local = localCards[bc.direction]
                        val incoming = backupCardToCard(bc, local?.id ?: 0L, noteId)
                        val hasProgress = !incoming.fsrs.isNew
                        val cardId: Long = when {
                            local == null -> insertCardWithState(noteId, incoming)
                            local.fsrs.isNew && hasProgress -> {
                                updateCard(incoming.copy(id = local.id))
                                local.id
                            }
                            else -> {
                                skipped++
                                continue
                            }
                        }
                        if (countLogsForCard(cardId) == 0) {
                            logsByRef[n.guid to bc.direction].orEmpty().sortedBy { it.reviewMs }.forEach { l ->
                                insertLog(
                                    ReviewLogEntry(
                                        id = 0L, cardId = cardId, reviewMs = l.reviewMs, rating = l.rating, kind = l.kind, stateBefore = l.stateBefore,
                                        optimizerState = l.optimizerState, scheduledMs = l.scheduledMs, elapsedMs = l.elapsedMs, durationMs = l.durationMs,
                                        stabilityAfter = l.stabilityAfter, difficultyAfter = l.difficultyAfter, prevCardJson = l.prevCardJson,
                                    ),
                                )
                            }
                        }
                    }
                }
            }
        } catch (e: IllegalArgumentException) {
            errors += "词条「${batch.first().word}」起的一批导入失败：${e.message}"
        } catch (e: IllegalStateException) {
            errors += "词条「${batch.first().word}」起的一批导入失败：${e.message}"
        }
    }
    // 设置只在本地从未保存过设置时恢复，避免覆盖用户当前偏好
    if (bundle.settings.isNotEmpty() && context.kv.getLong(VocabSettings.KEY_NEW_PER_DAY) == null) {
        restoreSettings(bundle.settings)
    }
    return ImportReport(imported = imported, updated = updated, skipped = skipped, errors = errors)
}

private fun backupCardToCard(bc: VocabBackupJson.BackupCard, id: Long, noteId: Long): Card {
    val state = FsrsState.entries.firstOrNull { it.name == bc.state } ?: FsrsState.LEARNING
    val queue = CardQueue.entries.firstOrNull { it.dbValue == bc.queue } ?: CardQueue.NEW
    return Card(
        id = id,
        noteId = noteId,
        direction = bc.direction.ifBlank { "forward" },
        queue = queue,
        fsrs = FsrsCard(state, bc.step, bc.stability, bc.difficulty, bc.dueMs, bc.lastReviewMs),
        reps = bc.reps,
        lapses = bc.lapses,
        leech = bc.leech,
        learnedDay = bc.learnedDay,
        buriedUntilDay = bc.buriedUntilDay,
    )
}

private suspend fun VocabService.exportSettings(): Map<String, String> {
    val s = settings()
    return linkedMapOf(
        VocabSettings.KEY_NEW_PER_DAY to s.newPerDay.toString(),
        VocabSettings.KEY_REVIEW_LIMIT to s.reviewLimit.toString(),
        VocabSettings.KEY_DESIRED_RETENTION to s.desiredRetention.toString(),
        VocabSettings.KEY_LEARN_MODE to s.learnMode.name,
        VocabSettings.KEY_LEARNING_STEPS to VocabSettings.formatSteps(s.learningStepsSeconds),
        VocabSettings.KEY_RELEARNING_STEPS to VocabSettings.formatSteps(s.relearningStepsSeconds),
        VocabSettings.KEY_MAX_INTERVAL to s.maxIntervalDays.toString(),
        VocabSettings.KEY_FUZZ to s.fuzz.toString(),
        VocabSettings.KEY_FSRS_PARAMS to s.fsrsParams.toAnkiString(),
        VocabSettings.KEY_DAY_CUTOFF to s.dayCutoffHour.toString(),
        VocabSettings.KEY_BATCH_SIZE to s.batchSize.toString(),
        VocabSettings.KEY_DEFAULT_MASK to s.defaultMask.name,
        VocabSettings.KEY_LIST_COLUMNS to s.listColumns.joinToString(",") { it.name },
        VocabSettings.KEY_LEARN_ORDER to s.learnOrder.name,
        VocabSettings.KEY_REVIEW_ORDER to s.reviewOrder.name,
        VocabSettings.KEY_LEECH_THRESHOLD to s.leechThreshold.toString(),
        VocabSettings.KEY_LEECH_ACTION to s.leechAction.name,
    )
}

private suspend fun VocabService.restoreSettings(values: Map<String, String>) {
    val kv = context.kv
    for ((key, value) in values) {
        when (key) {
            VocabSettings.KEY_NEW_PER_DAY, VocabSettings.KEY_REVIEW_LIMIT, VocabSettings.KEY_MAX_INTERVAL, VocabSettings.KEY_DAY_CUTOFF,
            VocabSettings.KEY_BATCH_SIZE, VocabSettings.KEY_LEECH_THRESHOLD,
            -> value.toLongOrNull()?.let { kv.putLong(key, it) }
            VocabSettings.KEY_FUZZ -> value.toBooleanStrictOrNull()?.let { kv.putBoolean(key, it) }
            VocabSettings.KEY_DESIRED_RETENTION, VocabSettings.KEY_LEARN_MODE, VocabSettings.KEY_LEARNING_STEPS, VocabSettings.KEY_RELEARNING_STEPS,
            VocabSettings.KEY_FSRS_PARAMS, VocabSettings.KEY_DEFAULT_MASK, VocabSettings.KEY_LIST_COLUMNS, VocabSettings.KEY_LEARN_ORDER,
            VocabSettings.KEY_REVIEW_ORDER, VocabSettings.KEY_LEECH_ACTION,
            -> kv.putString(key, value)
            else -> Unit
        }
    }
}

private suspend fun VocabService.deliverExport(fileName: String, text: String, label: String): ExportResult {
    val bytes = text.toByteArray(Charsets.UTF_8)
    context.storage.writeAtomic("exports/$fileName", bytes)
    val copied = bytes.size <= ExportResult.CLIPBOARD_SOFT_LIMIT
    if (copied) context.clipboard.copyText(label, text, sensitive = false)
    return ExportResult(fileName, text, copied)
}

internal fun VocabService.stamp(): String {
    val ms = nowMs()
    val day = Math.floorDiv(ms, 86_400_000L)
    val secondOfDay = Math.floorMod(ms, 86_400_000L) / 1000L
    return "d${day}t$secondOfDay"
}

internal fun safeName(name: String): String = name.map { if (it.isLetterOrDigit()) it else '_' }.joinToString("").take(32).ifEmpty { "deck" }

private const val IMPORT_BATCH: Int = 200
private const val MAX_ERRORS: Int = 50

/** 供预览页使用：导入文本的前 N 行映射结果。 */
fun ImportParseResult.previewDrafts(mapping: ImportMapping, limit: Int = 50): List<NoteDraft> =
    rows.take(limit).map { mapping.draft(it, "preview") }

/** 词条编辑页需要知道某张卡是否已经有进度（用于“重置进度”提示）。 */
fun Card.hasProgress(): Boolean = !fsrs.isNew || reps > 0
