package dev.planetarium.sky.plugin.vocab.core

import dev.planetarium.sky.plugin.vocab.compat.AnkiTextCodec
import dev.planetarium.sky.plugin.vocab.compat.ApkgCard
import dev.planetarium.sky.plugin.vocab.compat.ApkgFormat
import dev.planetarium.sky.plugin.vocab.compat.ApkgNote
import dev.planetarium.sky.plugin.vocab.compat.ApkgPackage
import dev.planetarium.sky.plugin.vocab.compat.ApkgReader
import dev.planetarium.sky.plugin.vocab.compat.ApkgRevlog
import dev.planetarium.sky.plugin.vocab.data.AudioRefs
import dev.planetarium.sky.plugin.vocab.data.Card
import dev.planetarium.sky.plugin.vocab.data.CardJson
import dev.planetarium.sky.plugin.vocab.data.Deck
import dev.planetarium.sky.plugin.vocab.data.ImageRefs
import dev.planetarium.sky.plugin.vocab.data.NoteDraft
import dev.planetarium.sky.plugin.vocab.data.ReviewLogEntry
import dev.planetarium.sky.plugin.vocab.data.VocabQueries
import dev.planetarium.sky.plugin.vocab.data.VocabSchema
import dev.planetarium.sky.plugin.vocab.data.countLogsForCard
import dev.planetarium.sky.plugin.vocab.data.insertDeck
import dev.planetarium.sky.plugin.vocab.data.insertLog
import dev.planetarium.sky.plugin.vocab.data.nextManualOrder
import dev.planetarium.sky.plugin.vocab.data.selectCardsForNote
import dev.planetarium.sky.plugin.vocab.data.selectDeck
import dev.planetarium.sky.plugin.vocab.data.selectDeckByName
import dev.planetarium.sky.plugin.vocab.data.updateCard
import dev.planetarium.sky.plugin.vocab.fsrs.FsrsCard
import dev.planetarium.sky.plugin.vocab.fsrs.FsrsRating
import dev.planetarium.sky.plugin.vocab.fsrs.FsrsScheduler
import dev.planetarium.sky.plugin.vocab.fsrs.FsrsState
import dev.planetarium.sky.plugin.vocab.session.CardQueue
import dev.planetarium.sky.plugin.vocab.util.MiniJson
import dev.planetarium.sky.plugin.vocab.util.VocabGuid
import dev.planetarium.sky.plugin.vocab.util.asJsonObject
import dev.planetarium.sky.plugin.vocab.util.double
import dev.planetarium.sky.pluginapi.DocumentPickResult
import dev.planetarium.sky.pluginapi.PickedDocument
import dev.planetarium.sky.pluginapi.PluginSqlTransaction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/*
 * Anki `.apkg` 导入（计划第 7.2 节 V2）。流程：
 *
 *   选择文件（宿主 PluginContext.documents → 复制进插件缓存区）→ 读取摘要（ApkgReader 第一遍）→ 用户确认词书 / 字段对应 / 选项
 *   → 导入词条（按 guid 去重，每 200 条一个事务）→ 导入学习进度（复习记录用 FSRS 重算；本地已有进度不覆盖）
 *   → 导入媒体（ApkgReader 第二遍：[sound:] → 发音文件，<img> → 宿主媒体库）→ 删除缓存文件。
 *
 * 任务跑在 pluginScope（离开页面不中断），状态通过 VocabService.apkgState 暴露给页面。
 * 本体只依赖宿主能力（documents / storage / mediaStore / database），不涉及其他插件。
 */

/** 一个笔记类型的字段 → 词条字段的对应（字段下标；null 表示不对应）。 */
data class ApkgFieldMapping(
    val word: Int? = 0,
    val meaning: Int? = 1,
    val reading: Int? = null,
    val example: Int? = null,
    val note: Int? = null,
) {
    val mapped: Set<Int> get() = setOfNotNull(word, meaning, reading, example, note)

    companion object {
        private val WORD = listOf("单词", "單詞", "单字", "生词", "词语", "word", "front", "expression", "vocab", "term", "単語", "表現", "kanji", "漢字", "汉字", "hanzi", "headword", "text", "lemma")
        private val READING = listOf("读音", "讀音", "拼音", "pinyin", "reading", "読み", "よみ", "kana", "furigana", "pronunciation", "发音", "發音", "音标", "音標", "ipa", "phonetic", "yomi", "hiragana", "romaji")
        private val MEANING = listOf("释义", "釋義", "意思", "含义", "解释", "翻译", "meaning", "definition", "back", "answer", "translation", "意味", "gloss", "sense", "中文", "日本語訳", "english", "deutsch")
        private val EXAMPLE = listOf("例句", "例文", "example", "sentence", "usage", "用例", "context", "sample", "例")
        private val NOTE = listOf("备注", "備考", "注释", "注釋", "笔记", "note", "extra", "remark", "memo", "comment", "hint", "mnemonic", "etymology", "补充", "説明", "说明")

        /** 按字段名猜一个合理的对应：先按关键词，再按位置兜底（第 1 个未用字段 = 单词，第 2 个 = 释义）。 */
        fun guess(fieldNames: List<String>): ApkgFieldMapping {
            val used = HashSet<Int>()
            fun pick(keys: List<String>): Int? {
                for ((i, raw) in fieldNames.withIndex()) {
                    if (i in used) continue
                    val n = raw.trim().lowercase()
                    if (n.isEmpty()) continue
                    if (keys.any { k -> n == k || n.contains(k) }) {
                        used += i
                        return i
                    }
                }
                return null
            }
            var word = pick(WORD)
            val reading = pick(READING)
            var meaning = pick(MEANING)
            val example = pick(EXAMPLE)
            val note = pick(NOTE)
            if (word == null) word = fieldNames.indices.firstOrNull { it !in used }?.also { used += it }
            if (meaning == null) meaning = fieldNames.indices.firstOrNull { it !in used }?.also { used += it }
            return ApkgFieldMapping(word = word, meaning = meaning, reading = reading, example = example, note = note)
        }
    }
}

data class ApkgNoteTypeSummary(
    val id: Long,
    val name: String,
    val fieldNames: List<String>,
    val noteCount: Int,
    /** 第一条笔记各字段去 HTML 后的前 40 个字符，供页面示例。 */
    val sample: List<String>,
    val isCloze: Boolean,
    val suggested: ApkgFieldMapping,
)

data class ApkgDeckSummary(val id: Long, val name: String, val noteCount: Int) {
    /** 我们这边的词书名：`父::子` → `父 / 子`。 */
    val localName: String get() = ankiDeckToLocalName(name)
}

data class ApkgInspection(
    val fileName: String,
    val sizeBytes: Long,
    val format: ApkgFormat,
    val supported: Boolean,
    val noteTypes: List<ApkgNoteTypeSummary>,
    val decks: List<ApkgDeckSummary>,
    val totalNotes: Int,
    val totalCards: Int,
    val cardsWithProgress: Int,
    val revlogEntries: Int,
    val mediaFiles: Int,
    val notesWithAudio: Int,
    val notesWithImages: Int,
    val warnings: List<String>,
)

enum class ApkgDeckMode { PER_ANKI_DECK, SINGLE_DECK }

data class ApkgImportOptions(
    val deckMode: ApkgDeckMode = ApkgDeckMode.PER_ANKI_DECK,
    /** SINGLE_DECK 时的目标词书。 */
    val targetDeckId: Long? = null,
    /** 笔记类型 id → 字段对应；缺省用猜测值。 */
    val mappings: Map<Long, ApkgFieldMapping> = emptyMap(),
    /** 只导入这些笔记类型；null 表示全部。 */
    val includedNoteTypes: Set<Long>? = null,
    val importProgress: Boolean = true,
    val importMedia: Boolean = true,
    /** 没有 guid 命中、但同词书已有同单词时的处理。 */
    val duplicatePolicy: DuplicatePolicy = DuplicatePolicy.SKIP,
) {
    companion object {
        fun defaults(inspection: ApkgInspection): ApkgImportOptions = ApkgImportOptions(
            deckMode = ApkgDeckMode.PER_ANKI_DECK,
            mappings = inspection.noteTypes.associate { it.id to it.suggested },
        )
    }
}

data class ApkgImportReport(
    val notesImported: Int = 0,
    val notesUpdated: Int = 0,
    val notesSkipped: Int = 0,
    val notesFailed: Int = 0,
    val decksCreated: Int = 0,
    val cardsWithProgress: Int = 0,
    /** Anki 里在学但没有复习记录的卡：无法可靠还原阶梯，按新卡处理。 */
    val cardsReset: Int = 0,
    val logsImported: Int = 0,
    val audioAttached: Int = 0,
    val imagesAttached: Int = 0,
    val mediaMissing: Int = 0,
    val mediaSkipped: Int = 0,
    val errors: List<String> = emptyList(),
) {
    fun summary(): String = buildString {
        append("新增 $notesImported")
        if (notesUpdated > 0) append("，更新 $notesUpdated")
        if (notesSkipped > 0) append("，跳过 $notesSkipped")
        if (notesFailed > 0) append("，失败 $notesFailed")
        if (decksCreated > 0) append("；新建词书 $decksCreated 本")
        if (cardsWithProgress > 0) append("；恢复进度 $cardsWithProgress 张（复习记录 $logsImported 条）")
        if (cardsReset > 0) append("，$cardsReset 张在学的卡按新卡处理")
        if (audioAttached > 0 || imagesAttached > 0) append("；发音 $audioAttached 条，图片 $imagesAttached 张")
        if (mediaMissing > 0) append("；$mediaMissing 个媒体文件在包里缺失")
        if (mediaSkipped > 0) append("；$mediaSkipped 个媒体文件因格式或大小跳过")
    }
}

data class ApkgProgress(val phase: String, val done: Int, val total: Int)

sealed interface ApkgJobState {
    data object Idle : ApkgJobState
    data class Inspecting(val fileName: String, val detail: String = "") : ApkgJobState
    data class Ready(val inspection: ApkgInspection) : ApkgJobState
    data class Running(val progress: ApkgProgress) : ApkgJobState
    data class Done(val report: ApkgImportReport) : ApkgJobState
    data class Failed(val message: String) : ApkgJobState
}

/** 已读取、等待确认的包。 */
class ApkgHandle(val document: PickedDocument, val pkg: ApkgPackage, val inspection: ApkgInspection)

internal const val APKG_IMPORT_DIR = "imports"
internal const val APKG_SOURCE = "import:apkg"
private const val APKG_BATCH = 200
private const val MAX_ERRORS = 50
private const val MAX_IMAGE_BYTES = 5 * 1024 * 1024
private const val DAY_MS = 86_400_000L
private const val PHASE_NOTES = "导入词条"
private const val PHASE_PROGRESS = "导入学习进度"
private const val PHASE_MEDIA = "导入媒体"

internal fun ankiDeckToLocalName(ankiName: String): String =
    ankiName.split("::").map { it.trim() }.filter { it.isNotEmpty() }.joinToString(" / ").ifEmpty { "Anki 导入" }

// ----------------------------------------------------------------------
// 状态机：选择 → 读取 → 确认 → 后台导入
// ----------------------------------------------------------------------

/**
 * 弹出宿主文件选择器并读取摘要。返回错误文案；null 表示成功进入 Ready，或用户取消（状态回到 Idle）。
 */
suspend fun VocabService.pickAndInspectApkg(): String? {
    if (apkgState.value !is ApkgJobState.Idle) return "已有一个 .apkg 导入在进行中"
    val picker = context.documents
    if (!picker.available) return "系统文件选择器暂未就绪，请稍后重试"
    val result = try {
        picker.pickAndImport(
            mimeTypes = listOf("application/octet-stream", "application/zip", "*/*"),
            targetPrefix = APKG_IMPORT_DIR,
            inCache = true,
        )
    } catch (e: CancellationException) {
        throw e
    } catch (e: IllegalArgumentException) {
        return "文件选择失败：${e.message ?: "参数错误"}"
    } catch (e: IllegalStateException) {
        return "文件选择失败：${e.message ?: "宿主状态异常"}"
    }
    val document = when (result) {
        is DocumentPickResult.Imported -> result.document
        DocumentPickResult.Cancelled -> return null
        DocumentPickResult.Busy -> return "已有另一个文件选择操作正在进行，请稍后再试"
        DocumentPickResult.Unavailable -> return "系统文件选择器暂未就绪，请稍后重试"
        is DocumentPickResult.TooLarge -> return "文件太大，超过 ${result.limitBytes / 1024 / 1024} MB 导入上限"
        is DocumentPickResult.Failed -> return result.reason
    }
    if (document.sizeBytes > ApkgReader.MAX_APKG_PACKAGE_BYTES) {
        discardApkgDocument(document)
        return "文件太大（${document.sizeBytes / 1024 / 1024} MB），上限 ${ApkgReader.MAX_APKG_PACKAGE_BYTES / 1024 / 1024} MB"
    }
    return inspectApkg(document)
}

/** 读取已复制进插件存储的 .apkg 的摘要；成功进入 Ready。返回错误文案（失败时已删除缓存文件并回到 Idle）。 */
suspend fun VocabService.inspectApkg(document: PickedDocument): String? {
    apkgState.value = ApkgJobState.Inspecting(document.displayName, "正在解压并解析牌组数据…")
    try {
        val pkg = withContext(Dispatchers.IO) {
            val stream = context.storage.openReadStream(document.relativePath, document.inCache)
                ?: throw VocabException("导入的文件已不存在，请重新选择")
            stream.use { input ->
                var seen = 0
                ApkgReader.readPackage(input) { entryName ->
                    seen++
                    // 大包可能有上万条媒体条目：只在关键条目或每 100 条时更新一次，避免刷爆重组。
                    if (seen <= 5 || seen % 100 == 0 || entryName.startsWith("collection") || entryName == "media" || entryName == "meta") {
                        apkgState.value = ApkgJobState.Inspecting(
                            document.displayName,
                            "正在解压并解析牌组数据…（已扫描 $seen 个条目：$entryName）",
                        )
                    }
                }
            }
        }
        apkgState.value = ApkgJobState.Inspecting(document.displayName, "正在分析笔记类型、牌组与媒体…")
        val inspection = withContext(Dispatchers.Default) { summarizeApkg(document, pkg) }
        if (!inspection.supported) {
            discardApkgDocumentBestEffort(document)
            apkgState.value = ApkgJobState.Idle
            return inspection.warnings.firstOrNull() ?: inspection.format.label
        }
        apkgHandle = ApkgHandle(document, pkg, inspection)
        apkgState.value = ApkgJobState.Ready(inspection)
        return null
    } catch (e: CancellationException) {
        discardApkgDocumentBestEffort(document)
        apkgState.value = ApkgJobState.Idle
        throw e
    } catch (e: IllegalArgumentException) {
        discardApkgDocumentBestEffort(document)
        apkgState.value = ApkgJobState.Idle
        return e.message ?: "文件无法解析"
    } catch (e: IllegalStateException) {
        discardApkgDocumentBestEffort(document)
        apkgState.value = ApkgJobState.Idle
        return e.message ?: "读取文件失败"
    } catch (e: OutOfMemoryError) {
        // 复杂 / 巨大的牌组包在解析期把内存打满：转成可读错误，绝不能放任其炸掉宿主进程（弹回主界面）。
        discardApkgDocumentBestEffort(document)
        apkgState.value = ApkgJobState.Idle
        return "内存不足：这个牌组文件的解压内容或媒体过多，超出了当前可用内存。请先关闭其他插件页面后重试，或改用拆分后的小牌组。"
    } catch (e: Exception) {
        // 兜底：解析器或宿主文件层抛出的任何非预期异常都不能穿透到 UI 协程（会直接杀死宿主 Activity）。
        discardApkgDocumentBestEffort(document)
        apkgState.value = ApkgJobState.Idle
        return "读取文件失败（${e.javaClass.simpleName}）：${e.message ?: "未知错误"}"
    }
}

/** 用户确认后在 pluginScope 里跑导入；页面通过 apkgState 观察。 */
fun VocabService.startApkgImport(options: ApkgImportOptions) {
    val handle = apkgHandle
    if (handle == null) {
        apkgState.value = ApkgJobState.Failed("没有待导入的文件，请重新选择")
        return
    }
    if (apkgJob?.isActive == true) return
    apkgState.value = ApkgJobState.Running(ApkgProgress("准备", 0, 0))
    apkgJob = context.pluginScope.launch {
        try {
            val report = importApkg(handle, options) { progress -> apkgState.value = ApkgJobState.Running(progress) }
            apkgState.value = ApkgJobState.Done(report)
        } catch (e: CancellationException) {
            apkgState.value = ApkgJobState.Failed("已取消；已写入的词条保留，重新导入会按 guid 去重")
            throw e
        } catch (e: IllegalArgumentException) {
            apkgState.value = ApkgJobState.Failed(e.message ?: "导入失败")
        } catch (e: IllegalStateException) {
            apkgState.value = ApkgJobState.Failed(e.message ?: "导入失败")
        } catch (e: OutOfMemoryError) {
            // 内存打满不能穿透 CoroutineExceptionHandler（会被计入插件崩溃归因，两次即隔离、踢回主界面）。
            apkgState.value = ApkgJobState.Failed("导入失败：内存不足。已写入的词条保留（按 guid 去重）；请重试时关闭「导入发音与图片」或改用拆分后的小牌组。")
        } catch (e: Exception) {
            apkgState.value = ApkgJobState.Failed("导入失败（${e.javaClass.simpleName}）：${e.message ?: "未知错误"}；已写入的词条保留，重新导入会按 guid 去重")
        } finally {
            try {
                discardApkgDocumentBestEffort(handle.document)
            } finally {
                apkgHandle = null
            }
        }
    }
}

fun VocabService.cancelApkgImport() {
    apkgJob?.cancel()
}

/** 在 Ready 状态放弃：删除缓存文件，回到 Idle。 */
suspend fun VocabService.discardApkg() {
    val handle = apkgHandle
    apkgHandle = null
    if (handle != null) discardApkgDocument(handle.document)
    if (apkgState.value !is ApkgJobState.Running) apkgState.value = ApkgJobState.Idle
}

/** Done / Failed 看完后回到 Idle。 */
fun VocabService.resetApkg() {
    if (apkgState.value is ApkgJobState.Done || apkgState.value is ApkgJobState.Failed) apkgState.value = ApkgJobState.Idle
}

internal suspend fun VocabService.discardApkgDocument(document: PickedDocument) {
    try {
        context.storage.delete(document.relativePath, document.inCache)
    } catch (e: CancellationException) {
        throw e
    } catch (e: IllegalArgumentException) {
        context.logger.w("词卡学习：清理导入缓存失败 ${e.message}")
    } catch (e: IllegalStateException) {
        context.logger.w("词卡学习：清理导入缓存失败 ${e.message}")
    } catch (e: Exception) {
        // Storage providers may throw I/O, security, or other runtime exceptions.
        // Cleanup is best-effort: don't mask the import result or the original failure.
        context.logger.w("词卡学习：清理导入缓存失败（${e.javaClass.simpleName}）：${e.message}")
    }
}

/**
 * Cleanup used while unwinding failures/cancellation. Never replace the primary outcome with cleanup errors.
 */
private suspend fun VocabService.discardApkgDocumentBestEffort(document: PickedDocument) {
    try {
        withContext(NonCancellable) { discardApkgDocument(document) }
    } catch (e: CancellationException) {
        context.logger.w("词卡学习：清理导入缓存时收到取消信号：${e.message}")
    } catch (e: Exception) {
        context.logger.w("词卡学习：清理导入缓存失败（${e.javaClass.simpleName}）：${e.message}")
    }
}

// ----------------------------------------------------------------------
// 摘要
// ----------------------------------------------------------------------

internal fun summarizeApkg(document: PickedDocument, pkg: ApkgPackage): ApkgInspection {
    if (!pkg.supported) {
        return ApkgInspection(
            fileName = document.displayName, sizeBytes = document.sizeBytes, format = pkg.format, supported = false,
            noteTypes = emptyList(), decks = emptyList(), totalNotes = 0, totalCards = 0, cardsWithProgress = 0, revlogEntries = 0,
            mediaFiles = pkg.mediaIndex.size, notesWithAudio = 0, notesWithImages = 0, warnings = pkg.warnings,
        )
    }
    val noteDeck = HashMap<Long, Long>()
    var totalCards = 0
    var withProgress = 0
    for (card in pkg.cards()) {
        totalCards++
        if (card.hasProgress) withProgress++
        if (card.ord == 0 || !noteDeck.containsKey(card.noteId)) noteDeck[card.noteId] = card.homeDeckId
    }
    val noteTypeCounts = HashMap<Long, Int>()
    val samples = HashMap<Long, List<String>>()
    val fieldCounts = HashMap<Long, Int>()
    val deckCounts = HashMap<Long, Int>()
    var totalNotes = 0
    var withAudio = 0
    var withImages = 0
    for (note in pkg.notes()) {
        totalNotes++
        noteTypeCounts[note.noteTypeId] = (noteTypeCounts[note.noteTypeId] ?: 0) + 1
        fieldCounts[note.noteTypeId] = maxOf(fieldCounts[note.noteTypeId] ?: 0, note.fields.size)
        if (!samples.containsKey(note.noteTypeId)) {
            samples[note.noteTypeId] = note.fields.map { AnkiTextCodec.stripHtml(it).text.lineSequence().firstOrNull().orEmpty().take(40) }
        }
        if (note.fields.any { it.contains("[sound:") }) withAudio++
        if (note.fields.any { it.contains("<img", ignoreCase = true) }) withImages++
        val did = noteDeck[note.id]
        if (did != null) deckCounts[did] = (deckCounts[did] ?: 0) + 1
    }
    val noteTypes = noteTypeCounts.keys.map { id ->
        val declared = pkg.noteTypes[id]
        val fieldNames = declared?.fields?.takeIf { it.isNotEmpty() }
            ?: List(fieldCounts[id] ?: 0) { i -> "字段 ${i + 1}" }
        ApkgNoteTypeSummary(
            id = id,
            name = declared?.name ?: "未知笔记类型 $id",
            fieldNames = fieldNames,
            noteCount = noteTypeCounts[id] ?: 0,
            sample = samples[id].orEmpty(),
            isCloze = declared?.isCloze ?: false,
            suggested = ApkgFieldMapping.guess(fieldNames),
        )
    }.sortedWith(compareByDescending<ApkgNoteTypeSummary> { it.noteCount }.thenBy { it.name })
    val decks = deckCounts.keys.map { id ->
        ApkgDeckSummary(id = id, name = pkg.decks[id] ?: "牌组 $id", noteCount = deckCounts[id] ?: 0)
    }.sortedWith(compareByDescending<ApkgDeckSummary> { it.noteCount }.thenBy { it.name })
    return ApkgInspection(
        fileName = document.displayName,
        sizeBytes = document.sizeBytes,
        format = pkg.format,
        supported = true,
        noteTypes = noteTypes,
        decks = decks,
        totalNotes = totalNotes,
        totalCards = totalCards,
        cardsWithProgress = withProgress,
        revlogEntries = pkg.countRevlog(),
        mediaFiles = pkg.mediaIndex.size,
        notesWithAudio = withAudio,
        notesWithImages = withImages,
        warnings = pkg.warnings,
    )
}

// ----------------------------------------------------------------------
// 导入本体（可脱离页面与任务状态单独测试）
// ----------------------------------------------------------------------

suspend fun VocabService.importApkg(
    handle: ApkgHandle,
    options: ApkgImportOptions,
    onProgress: suspend (ApkgProgress) -> Unit = {},
): ApkgImportReport {
    val pkg = handle.pkg
    if (!pkg.supported) throw VocabException(pkg.warnings.firstOrNull() ?: pkg.format.label)
    val settingsSnapshot = settings()
    val now = nowMs()
    val errors = mutableListOf<String>()
    fun err(message: String) {
        if (errors.size < MAX_ERRORS) errors += message
    }

    // ---------- 词书 ----------
    val singleDeck: Deck? = if (options.deckMode == ApkgDeckMode.SINGLE_DECK) {
        options.targetDeckId?.let { repo.getDeck(it) } ?: throw VocabException("请选择目标词书")
    } else null
    val fallbackAnkiDeck = pkg.decks.keys.firstOrNull()
    val ankiNoteDeck = HashMap<Long, Long>()
    for (card in pkg.cards()) {
        if (card.ord == 0 || !ankiNoteDeck.containsKey(card.noteId)) ankiNoteDeck[card.noteId] = card.homeDeckId
    }
    val deckByAnkiId = HashMap<Long, Deck>()
    var decksCreated = 0
    fun PluginSqlTransaction.deckFor(ankiDid: Long?): Deck {
        if (singleDeck != null) return singleDeck
        val key = ankiDid ?: fallbackAnkiDeck ?: -1L
        deckByAnkiId[key]?.let { return it }
        val name = ankiDeckToLocalName(pkg.decks[key] ?: "Anki 导入")
        val existing = selectDeckByName(name)
        val deck = if (existing != null) existing else {
            val id = insertDeck(name, "", now)
            decksCreated++
            selectDeck(id) ?: throw VocabException("词书「$name」创建后读取失败")
        }
        deckByAnkiId[key] = deck
        return deck
    }

    // ---------- 词条 ----------
    var imported = 0
    var updated = 0
    var skipped = 0
    var failed = 0
    val localNoteId = HashMap<Long, Long>()
    val localNoteDeck = HashMap<Long, Deck>()
    val audioWanted = HashMap<String, MutableList<Long>>()
    val imageWanted = HashMap<String, MutableList<Long>>()
    val nextOrder = HashMap<Long, Long>()
    val totalNotes = handle.inspection.totalNotes
    var processed = 0
    val batch = ArrayList<ApkgNote>(APKG_BATCH)
    onProgress(ApkgProgress(PHASE_NOTES, 0, totalNotes))

    suspend fun flushNotes() {
        if (batch.isEmpty()) return
        try {
            repo.tx {
                for (note in batch) {
                    val prepared = prepareDraft(note, pkg, options)
                    if (prepared == null) {
                        failed++
                        err("笔记 ${note.id}：没有可作为单词的内容")
                        continue
                    }
                    val deck = deckFor(ankiNoteDeck[note.id])
                    val order = nextOrder[deck.id] ?: nextManualOrder(deck.id).also { nextOrder[deck.id] = it }
                    val (result, noteId) = upsertNoteWithId(deck.id, deck.cardDirections, prepared.draft, options.duplicatePolicy, order, now)
                    when (result) {
                        UpsertResult.INSERTED -> {
                            imported++
                            nextOrder[deck.id] = order + 1
                        }
                        UpsertResult.UPDATED -> updated++
                        UpsertResult.SKIPPED -> {
                            skipped++
                            continue
                        }
                    }
                    localNoteId[note.id] = noteId
                    localNoteDeck[noteId] = deck
                    if (options.importMedia) {
                        prepared.sound?.let { audioWanted.getOrPut(it) { mutableListOf() } += noteId }
                        prepared.image?.let { imageWanted.getOrPut(it) { mutableListOf() } += noteId }
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // 一批失败不中断整体：记录后继续下一批（与计划 7.2 第 7 条一致）。注意 CancellationException
            // 继承自 IllegalStateException，必须先放行，否则「取消导入」会被当成批次失败吞掉。
            failed += batch.size
            err("笔记 ${batch.first().id} 起的一批导入失败（${e.javaClass.simpleName}）：${e.message ?: "未知错误"}")
        }
        processed += batch.size
        batch.clear()
        onProgress(ApkgProgress(PHASE_NOTES, processed, totalNotes))
    }

    val included = options.includedNoteTypes
    for (note in pkg.notes()) {
        if (included != null && note.noteTypeId !in included) {
            processed++
            continue
        }
        batch += note
        if (batch.size >= APKG_BATCH) flushNotes()
    }
    flushNotes()

    // ---------- 学习进度 ----------
    var cardsWithProgress = 0
    var cardsReset = 0
    var logsImported = 0
    if (options.importProgress && localNoteId.isNotEmpty()) {
        onProgress(ApkgProgress("扫描卡片", 0, 0))
        val wanted = LinkedHashMap<Long, ApkgCard>()
        for (card in pkg.cards()) {
            if (card.ord > 1 || !card.hasProgress) continue
            if (!localNoteId.containsKey(card.noteId)) continue
            wanted[card.id] = card
        }
        val logsByCard = HashMap<Long, MutableList<ApkgRevlog>>()
        if (wanted.isNotEmpty()) {
            onProgress(ApkgProgress("扫描复习记录", 0, 0))
            for (log in pkg.revlog()) {
                if (!log.isRating || !wanted.containsKey(log.cardId)) continue
                logsByCard.getOrPut(log.cardId) { mutableListOf() } += log
            }
        }
        val totalCards = wanted.size
        var doneCards = 0
        for (chunk in wanted.values.chunked(APKG_BATCH)) {
            try {
                repo.tx {
                    for (ankiCard in chunk) {
                        val noteId = localNoteId[ankiCard.noteId] ?: continue
                        val direction = if (ankiCard.ord == 0) VocabSchema.Direction.FORWARD else VocabSchema.Direction.REVERSE
                        val local = selectCardsForNote(noteId).firstOrNull { it.direction == direction } ?: continue
                        if (!local.fsrs.isNew || local.reps > 0) continue
                        val deck = localNoteDeck[noteId]
                        val scheduler = FsrsScheduler(settingsSnapshot.fsrsConfig(deck).copy(enableFuzz = false))
                        val logs = logsByCard[ankiCard.id]?.sortedBy { it.id }.orEmpty()
                        val outcome = if (logs.isNotEmpty()) replayAnkiRevlog(local, ankiCard, logs, scheduler)
                        else synthesizeFromAnkiCard(local, ankiCard, pkg.creationEpochSec)
                        if (outcome == null) {
                            cardsReset++
                            continue
                        }
                        updateCard(outcome.card)
                        if (outcome.logs.isNotEmpty() && countLogsForCard(local.id) == 0) {
                            outcome.logs.forEach { insertLog(it) }
                            logsImported += outcome.logs.size
                        }
                        cardsWithProgress++
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                err("学习进度一批导入失败（${e.javaClass.simpleName}）：${e.message ?: "未知错误"}")
            }
            doneCards += chunk.size
            onProgress(ApkgProgress(PHASE_PROGRESS, doneCards, totalCards))
        }
    }

    // ---------- 媒体 ----------
    var audioAttached = 0
    var imagesAttached = 0
    var mediaMissing = 0
    var mediaSkipped = 0
    if (options.importMedia && (audioWanted.isNotEmpty() || imageWanted.isNotEmpty())) {
        val wantedNames = audioWanted.keys + imageWanted.keys
        val available = pkg.mediaIndex.values.toHashSet()
        val present = wantedNames.filterTo(HashSet()) { it in available }
        mediaMissing = wantedNames.size - present.size
        val totalMedia = present.size
        var doneMedia = 0
        if (present.isNotEmpty()) {
            val maxBytes = maxOf(VocabService.MAX_AUDIO_BYTES, MAX_IMAGE_BYTES).toLong()
            val stream = context.storage.openReadStream(handle.document.relativePath, handle.document.inCache)
                ?: throw VocabException("导入文件已被清理，媒体未导入")
            withContext(Dispatchers.IO) {
                stream.use { input ->
                    try {
                        ApkgReader.streamMedia(input, pkg.mediaIndex, present, maxBytes, compressed = pkg.mediaCompressed) { fileName, bytes ->
                            try {
                                val audioIds = audioWanted[fileName].orEmpty()
                                val imageIds = imageWanted[fileName].orEmpty()
                                if (bytes == null || bytes.isEmpty()) {
                                    mediaSkipped++
                                } else {
                                    if (audioIds.isNotEmpty()) {
                                        val attached = attachAudioToNotes(fileName, bytes, audioIds, now)
                                        if (attached == null) mediaSkipped++ else audioAttached += attached
                                    }
                                    if (imageIds.isNotEmpty()) {
                                        val attached = attachImageToNotes(fileName, bytes, imageIds, now)
                                        if (attached == null) mediaSkipped++ else imagesAttached += attached
                                    }
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                // 单个媒体条目失败只跳过该条，绝不让复杂包的个别坏条目掀翻整个导入。
                                mediaSkipped++
                                err("媒体「$fileName」导入失败（${e.javaClass.simpleName}）：${e.message ?: "未知错误"}")
                            }
                            doneMedia++
                            onProgress(ApkgProgress(PHASE_MEDIA, doneMedia, totalMedia))
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        err("媒体导入中断（${e.javaClass.simpleName}）：${e.message ?: "未知错误"}；已导入的发音 / 图片保留")
                    }
                }
            }
        }
    }

    return ApkgImportReport(
        notesImported = imported,
        notesUpdated = updated,
        notesSkipped = skipped,
        notesFailed = failed,
        decksCreated = decksCreated,
        cardsWithProgress = cardsWithProgress,
        cardsReset = cardsReset,
        logsImported = logsImported,
        audioAttached = audioAttached,
        imagesAttached = imagesAttached,
        mediaMissing = mediaMissing,
        mediaSkipped = mediaSkipped,
        errors = errors,
    )
}

// ----------------------------------------------------------------------
// 词条字段
// ----------------------------------------------------------------------

internal class PreparedDraft(val draft: NoteDraft, val sound: String?, val image: String?)

/** 字段 → 词条：去 HTML、取第一条 `[sound:]` 与 `<img>`、未对应字段附加到备注。单词为空返回 null。 */
internal fun prepareDraft(note: ApkgNote, pkg: ApkgPackage, options: ApkgImportOptions): PreparedDraft? {
    val type = pkg.noteTypes[note.noteTypeId]
    val fieldNames = type?.fields?.takeIf { it.isNotEmpty() } ?: List(note.fields.size) { i -> "字段 ${i + 1}" }
    val mapping = options.mappings[note.noteTypeId] ?: ApkgFieldMapping.guess(fieldNames)
    val stripped = note.fields.map { AnkiTextCodec.stripHtml(it) }
    fun col(i: Int?): String = i?.let { stripped.getOrNull(it)?.text }.orEmpty().trim()

    var word = col(mapping.word)
    if (word.isBlank()) word = stripped.firstOrNull { it.text.isNotBlank() }?.text.orEmpty()
    word = word.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty().take(200)
    if (word.isBlank()) return null

    val extras = ArrayList<String>()
    for ((i, s) in stripped.withIndex()) {
        if (i in mapping.mapped || s.text.isBlank()) continue
        extras += "${fieldNames.getOrNull(i) ?: "字段 ${i + 1}"}：${s.text}"
    }
    val noteText = (listOf(col(mapping.note)) + extras).filter { it.isNotBlank() }.joinToString("\n")
    val draft = NoteDraft(
        word = word,
        reading = col(mapping.reading),
        meaning = col(mapping.meaning),
        example = col(mapping.example),
        note = noteText,
        tags = note.tags.joinToString(" "),
        guid = VocabGuid.sanitize(note.guid),
        source = APKG_SOURCE,
    )
    return PreparedDraft(
        draft = draft,
        sound = stripped.firstNotNullOfOrNull { it.sounds.firstOrNull()?.trim()?.ifEmpty { null } },
        image = stripped.firstNotNullOfOrNull { it.images.firstOrNull()?.trim()?.ifEmpty { null } },
    )
}

// ----------------------------------------------------------------------
// 学习进度
// ----------------------------------------------------------------------

internal class ProgressOutcome(val card: Card, val logs: List<ReviewLogEntry>)

/** 用我们的 FSRS 按时间顺序重放 Anki 的评分记录，得到卡片状态与逐条日志。 */
internal fun replayAnkiRevlog(local: Card, anki: ApkgCard, logs: List<ApkgRevlog>, scheduler: FsrsScheduler): ProgressOutcome {
    var fsrs = FsrsCard.newCard(logs.first().id)
    var reps = 0
    var lapses = 0
    val entries = ArrayList<ReviewLogEntry>(logs.size)
    for (log in logs) {
        val rating = FsrsRating.fromValue(log.ease)
        val before = fsrs
        val duration = log.timeMs.takeIf { it > 0 }
        val result = scheduler.review(before, rating, log.id, duration)
        val prev = local.copy(fsrs = before, queue = if (before.isNew) CardQueue.NEW else CardQueue.forState(before.state), reps = reps, lapses = lapses)
        val kind = when {
            before.isNew -> VocabSchema.LogKind.LEARN
            before.state == FsrsState.REVIEW -> VocabSchema.LogKind.REVIEW
            before.state == FsrsState.RELEARNING -> VocabSchema.LogKind.RELEARN
            else -> VocabSchema.LogKind.LEARN
        }
        if (rating == FsrsRating.AGAIN && before.state == FsrsState.REVIEW) lapses++
        reps++
        val last = before.lastReviewEpochMs
        entries += ReviewLogEntry(
            id = 0L,
            cardId = local.id,
            reviewMs = log.id,
            rating = rating.value,
            kind = kind,
            stateBefore = before.state.name,
            optimizerState = result.log.optimizerState,
            scheduledMs = if (last == null) 0L else (before.dueEpochMs - last).coerceAtLeast(0L),
            elapsedMs = if (last == null) 0L else (log.id - last).coerceAtLeast(0L),
            durationMs = duration,
            stabilityAfter = result.card.stability,
            difficultyAfter = result.card.difficulty,
            prevCardJson = CardJson.encode(prev),
        )
        fsrs = result.card
    }
    val queue = if (anki.suspended) CardQueue.SUSPENDED else CardQueue.forState(fsrs.state)
    return ProgressOutcome(local.copy(fsrs = fsrs, queue = queue, reps = maxOf(reps, anki.reps), lapses = maxOf(lapses, anki.lapses), buriedUntilDay = null), entries)
}

/**
 * 没有复习记录时用 Anki 自己的字段还原：只还原复习态卡（稳定度优先取 Anki FSRS 的 `data.s/d`，否则稳定度 = 间隔天数、
 * 难度由熟练度线性映射）；学习中 / 重学中的卡无法可靠还原阶梯，返回 null（按新卡处理）。
 */
internal fun synthesizeFromAnkiCard(local: Card, anki: ApkgCard, creationEpochSec: Long): ProgressOutcome? {
    if (anki.type != 2) return null
    val ivlDays = anki.ivl.coerceAtLeast(1L)
    val (stability, difficulty) = parseAnkiCardData(anki.data)
    val dueDay = if (anki.odid != 0L && anki.odue > 0L) anki.odue else anki.due
    val dueMs = (creationEpochSec + dueDay * 86_400L) * 1000L
    val fsrs = FsrsCard(
        state = FsrsState.REVIEW,
        step = null,
        stability = stability ?: ivlDays.toDouble(),
        difficulty = difficulty ?: easeToDifficulty(anki.factor),
        dueEpochMs = dueMs,
        lastReviewEpochMs = dueMs - ivlDays * DAY_MS,
    )
    val queue = if (anki.suspended) CardQueue.SUSPENDED else CardQueue.REVIEW
    return ProgressOutcome(local.copy(fsrs = fsrs, queue = queue, reps = anki.reps, lapses = anki.lapses, buriedUntilDay = null), emptyList())
}

/** Anki 的 `cards.data` 在启用 FSRS 后形如 `{"s":12.5,"d":5.2,"dr":0.9}`。 */
internal fun parseAnkiCardData(json: String): Pair<Double?, Double?> {
    if (!json.trimStart().startsWith("{")) return null to null
    return try {
        val o = MiniJson.parse(json).asJsonObject()
        val s = o.double("s")?.takeIf { it > 0.0 }
        val d = o.double("d")?.takeIf { it in 1.0..10.0 }
        s to d
    } catch (e: IllegalArgumentException) {
        null to null
    }
}

/** Anki 熟练度（×1000，默认 2500）→ FSRS 难度 1–10：2.5 → 5，1.3 → 10，更高熟练度更低难度。 */
internal fun easeToDifficulty(factor: Long): Double {
    val ease = if (factor <= 0L) 2.5 else factor / 1000.0
    return (5.0 + (2.5 - ease) / 1.2 * 5.0).coerceIn(1.0, 10.0)
}

// ----------------------------------------------------------------------
// 媒体
// ----------------------------------------------------------------------

/** 把发音文件存入 `audio/<sha256>.<ext>`，并写到还没有发音的词条上；格式或大小不合适返回 null。 */
private suspend fun VocabService.attachAudioToNotes(fileName: String, bytes: ByteArray, noteIds: List<Long>, nowMs: Long): Int? {
    val ext = try {
        AudioRefs.normalizeExtension(fileName.substringAfterLast('.', ""))
    } catch (e: IllegalArgumentException) {
        return null
    }
    if (bytes.size > VocabService.MAX_AUDIO_BYTES) return null
    val ref = AudioRefs.refFor(bytes, ext)
    val path = AudioRefs.storagePath(ref) ?: return null
    if (context.storage.readBytes(path) == null) context.storage.writeAtomic(path, bytes)
    return repo.tx { setRefIfMissing("audio_ref", ref, noteIds, nowMs) }
}

private suspend fun VocabService.attachImageToNotes(fileName: String, bytes: ByteArray, noteIds: List<Long>, nowMs: Long): Int? {
    if (!ImageRefs.isImageFileName(fileName) || bytes.size > MAX_IMAGE_BYTES) return null
    val encoded = try {
        ImageRefs.encode(context.mediaStore.putBytes(bytes, ImageRefs.mimeOf(fileName)))
    } catch (e: IllegalArgumentException) {
        return null
    } catch (e: IllegalStateException) {
        return null
    }
    return repo.tx { setRefIfMissing("image_ref", encoded, noteIds, nowMs) }
}

private fun PluginSqlTransaction.setRefIfMissing(column: String, value: String, noteIds: List<Long>, nowMs: Long): Int {
    require(column == "audio_ref" || column == "image_ref")
    var count = 0
    for (chunk in noteIds.distinct().chunked(400)) {
        val ph = VocabQueries.placeholders(chunk.size)
        val missing = query("SELECT id FROM vocab_notes WHERE $column IS NULL AND id IN ($ph)", chunk).mapNotNull { it.long("id") }
        if (missing.isEmpty()) continue
        exec(
            "UPDATE vocab_notes SET $column = ?, updated_at_ms = ? WHERE id IN (${VocabQueries.placeholders(missing.size)})",
            listOf<Any?>(value, nowMs) + missing,
        )
        count += missing.size
    }
    return count
}
