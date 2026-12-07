package dev.planetarium.sky.plugin.vocab.compat

import dev.planetarium.sky.plugin.vocab.util.MiniJson
import dev.planetarium.sky.plugin.vocab.util.ProtoReader
import dev.planetarium.sky.plugin.vocab.util.asJsonList
import dev.planetarium.sky.plugin.vocab.util.asJsonObject
import dev.planetarium.sky.plugin.vocab.util.int
import dev.planetarium.sky.plugin.vocab.util.long
import dev.planetarium.sky.plugin.vocab.util.string
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.InputStream
import java.util.zip.ZipException
import java.util.zip.ZipInputStream

/**
 * Anki `.apkg` 读取（计划第 7.2 节 V2）。`.apkg` 是一个 zip，有三代：
 *
 * - **新版**（Anki 2.1.50+ 默认；AnkiDroid 2.16+ 同）：`collection.anki21b` = zstd 压缩的 SQLite（模式 18：
 *   笔记类型 / 字段 / 模板 / 牌组在各自的表里，部分为 WITHOUT ROWID），`media` = zstd 压缩的 protobuf
 *   `MediaEntries`，媒体文件按序号命名且逐个 zstd 压缩，`meta` = protobuf `PackageMetadata{version=3}`；
 *   另带一个只含"请升级"提示的 `collection.anki2` 占位库。
 * - **旧版 2**（导出时勾选「支持旧版 Anki」）：`collection.anki21`（模式 11：`col` 的 `models` / `decks` JSON）、
 *   `media` 为 JSON 索引 `{"0": "原文件名.mp3", ...}`、媒体文件不压缩、`meta{version=2}`、同样的 `.anki2` 占位库。
 * - **旧版 1**（Anki 2.0）：只有 `collection.anki2`。
 *
 * 两遍读取：第一遍只取 collection 与索引（媒体条目跳过）；第二遍按需取媒体文件。zip 由调用方的 InputStream 提供，
 * 插件自身不接触文件系统。`notes.flds` 以 `\u001f` 分隔。
 */
enum class ApkgFormat(val label: String) {
    LEGACY_ANKI21("旧版格式 collection.anki21（Anki 2.1.x 勾选「支持旧版 Anki」导出）"),
    LEGACY_ANKI2("旧版格式 collection.anki2（Anki 2.0 / 兼容导出）"),
    NEW_ANKI21B("新版格式 collection.anki21b（Anki 2.1.50+ 默认导出，zstd 压缩）"),
}

class ApkgNoteType(
    val id: Long,
    val name: String,
    val fields: List<String>,
    val isCloze: Boolean,
    val templateCount: Int,
)

class ApkgNote(
    val id: Long,
    val guid: String,
    val noteTypeId: Long,
    val tags: List<String>,
    /** 原始字段（可能含 HTML / `[sound:]`），顺序与笔记类型的字段一致。 */
    val fields: List<String>,
)

class ApkgCard(
    val id: Long,
    val noteId: Long,
    val deckId: Long,
    val ord: Int,
    /** 0 新卡 / 1 学习中 / 2 复习 / 3 重学。 */
    val type: Int,
    /** -3/-2 搁置 / -1 暂停 / 0 新卡 / 1 学习 / 2 复习 / 3 当日学习 / 4 预览。 */
    val queue: Int,
    val due: Long,
    val ivl: Long,
    val factor: Long,
    val reps: Int,
    val lapses: Int,
    val odue: Long,
    val odid: Long,
    val data: String,
) {
    /** 筛选牌组里的卡用原牌组。 */
    val homeDeckId: Long get() = if (odid != 0L) odid else deckId
    val suspended: Boolean get() = queue == -1
    val hasProgress: Boolean get() = type != 0 && queue != 0
}

class ApkgRevlog(
    /** 复习时间（epoch 毫秒；Anki 以它做主键）。 */
    val id: Long,
    val cardId: Long,
    /** 1–4；0 表示手动调整，不是评分。 */
    val ease: Int,
    val ivl: Long,
    val lastIvl: Long,
    val factor: Long,
    val timeMs: Long,
    /** 0 学习 / 1 复习 / 2 重学 / 3 筛选 / 4 手动 / 5 重排。 */
    val type: Int,
) {
    val isRating: Boolean get() = ease in 1..4 && type != 4 && type != 5
}

class ApkgPackage(
    val format: ApkgFormat,
    val collectionEntry: String?,
    val schemaVersion: Long,
    val creationEpochSec: Long,
    val noteTypes: Map<Long, ApkgNoteType>,
    /** 牌组 id → 完整名称（`父::子`）。 */
    val decks: Map<Long, String>,
    /** zip 条目名（数字）→ 原始媒体文件名。 */
    val mediaIndex: Map<String, String>,
    /** 新版包的媒体文件逐个 zstd 压缩。 */
    val mediaCompressed: Boolean,
    /** `meta` 里的包版本（1 / 2 / 3）；旧版 1 没有 `meta`。 */
    val packageVersion: Int?,
    val warnings: List<String>,
    private val reader: SqliteReader?,
) {
    val supported: Boolean get() = reader != null

    private fun requireReader(): SqliteReader = reader ?: throw IllegalArgumentException(warnings.firstOrNull() ?: format.label)

    fun notes(): Sequence<ApkgNote> = requireReader().rows("notes").mapNotNull { row ->
        val id = row.long("id") ?: return@mapNotNull null
        ApkgNote(
            id = id,
            guid = row.text("guid").orEmpty(),
            noteTypeId = row.long("mid") ?: 0L,
            tags = row.text("tags").orEmpty().split(' ', '\t', '\n').map { it.trim() }.filter { it.isNotEmpty() },
            fields = row.text("flds").orEmpty().split(ApkgReader.FIELD_SEPARATOR),
        )
    }

    fun cards(): Sequence<ApkgCard> = requireReader().rows("cards").mapNotNull { row ->
        val id = row.long("id") ?: return@mapNotNull null
        ApkgCard(
            id = id,
            noteId = row.long("nid") ?: return@mapNotNull null,
            deckId = row.long("did") ?: 0L,
            ord = row.int("ord") ?: 0,
            type = row.int("type") ?: 0,
            queue = row.int("queue") ?: 0,
            due = row.long("due") ?: 0L,
            ivl = row.long("ivl") ?: 0L,
            factor = row.long("factor") ?: 0L,
            reps = row.int("reps") ?: 0,
            lapses = row.int("lapses") ?: 0,
            odue = row.long("odue") ?: 0L,
            odid = row.long("odid") ?: 0L,
            data = row.text("data").orEmpty(),
        )
    }

    fun revlog(): Sequence<ApkgRevlog> {
        val r = requireReader()
        if (!r.hasTable("revlog")) return emptySequence()
        return r.rows("revlog").mapNotNull { row ->
            val id = row.long("id") ?: return@mapNotNull null
            ApkgRevlog(
                id = id,
                cardId = row.long("cid") ?: return@mapNotNull null,
                ease = row.int("ease") ?: 0,
                ivl = row.long("ivl") ?: 0L,
                lastIvl = row.long("lastIvl") ?: 0L,
                factor = row.long("factor") ?: 0L,
                timeMs = row.long("time") ?: 0L,
                type = row.int("type") ?: 0,
            )
        }
    }

    fun countNotes(): Int = if (reader == null) 0 else reader.count("notes")
    fun countCards(): Int = if (reader == null) 0 else reader.count("cards")
    fun countRevlog(): Int = if (reader == null || !reader.hasTable("revlog")) 0 else reader.count("revlog")
}

object ApkgReader {
    const val FIELD_SEPARATOR: Char = '\u001f'
    const val ENTRY_ANKI21 = "collection.anki21"
    const val ENTRY_ANKI2 = "collection.anki2"
    const val ENTRY_ANKI21B = "collection.anki21b"
    const val ENTRY_MEDIA = "media"
    const val ENTRY_META = "meta"

    /** 整包 `.apkg` 上限（256 MiB，与宿主 SAF 导入上限一致）。 */
    const val MAX_APKG_PACKAGE_BYTES: Long = 256L * 1024L * 1024L

    /** 单个媒体条目解压后上限（20 MiB）。 */
    const val MAX_MEDIA_ENTRY_BYTES: Long = 20L * 1024L * 1024L

    /** 单个 `.apkg` 允许的最大 zip 目录条目数（防御目录炸弹）。 */
    const val MAX_ZIP_ENTRIES: Int = 50_000

    /** Zip-Bomb 膨胀比阈值（压缩后超过 64 KiB 时，解压字节 / 压缩字节不得超过 100 倍）。 */
    const val MAX_COMPRESSION_RATIO: Long = 100L
    private const val RATIO_CHECK_MIN_UNCOMPRESSED_BYTES: Long = 4L * 1024L * 1024L

    /** collection 文件（解压后）常驻内存的上限（词库类牌组通常远小于此）。 */
    const val MAX_COLLECTION_BYTES: Long = 64L * 1024L * 1024L
    private const val MAX_MEDIA_INDEX_BYTES: Long = 16L * 1024L * 1024L
    private const val MAX_META_BYTES: Long = 4096L

    /**
     * 第一遍：读 collection 与媒体索引，不读媒体内容。阻塞 IO，请在 IO 调度器上调用。
     * @param onEntry 每读到一个 zip 条目回调一次条目名（供 UI 显示解析进度；纯观测，不影响解析）。
     * @throws IllegalArgumentException 不是 zip / 不是 Anki 牌组 / collection 超限或损坏 / 触发压缩炸弹防护
     */
    fun readPackage(input: InputStream, maxCollectionBytes: Long = MAX_COLLECTION_BYTES, onEntry: ((String) -> Unit)? = null): ApkgPackage {
        var anki21: ByteArray? = null
        var anki2: ByteArray? = null
        var anki21b: ByteArray? = null
        var mediaRaw: ByteArray? = null
        var metaRaw: ByteArray? = null
        var entries = 0
        val warnings = mutableListOf<String>()
        try {
            val counter = CountingInputStream(BufferedInputStream(input))
            ZipInputStream(counter).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    entries++
                    if (entries > MAX_ZIP_ENTRIES) {
                        throw IllegalArgumentException("不是有效的 .apkg 文件：压缩包条目数超过 $MAX_ZIP_ENTRIES 上限")
                    }
                    onEntry?.invoke(entry.name)
                    val startRaw = counter.bytesRead
                    val compressedBytesProvider = {
                        val delta = (counter.bytesRead - startRaw).coerceAtLeast(1L)
                        if (entry.compressedSize > 0L) minOf(entry.compressedSize, delta) else delta
                    }
                    when (entry.name) {
                        ENTRY_ANKI21 -> anki21 = readBounded(zip, maxCollectionBytes, entry.name, compressedBytesProvider)
                        ENTRY_ANKI2 -> anki2 = readBounded(zip, maxCollectionBytes, entry.name, compressedBytesProvider)
                        ENTRY_ANKI21B -> anki21b = decompressBounded(zip, maxCollectionBytes, entry.name, compressedBytesProvider)
                        ENTRY_MEDIA -> mediaRaw = readBoundedOrNull(zip, MAX_MEDIA_INDEX_BYTES, compressedBytesProvider)
                        ENTRY_META -> metaRaw = readBoundedOrNull(zip, MAX_META_BYTES, compressedBytesProvider)
                        else -> Unit
                    }
                    zip.closeEntry()
                }
            }
        } catch (e: ZipException) {
            throw IllegalArgumentException("不是有效的 .apkg（zip）文件：${e.message ?: "格式错误"}")
        } catch (e: EOFException) {
            throw IllegalArgumentException("文件不完整或已损坏")
        }
        if (entries == 0) throw IllegalArgumentException("不是有效的 .apkg 文件：压缩包为空")

        val packageVersion = metaRaw?.let { ProtoReader.firstVarint(it, 1)?.toInt() }
        val newFormat = anki21b
        val legacy21 = anki21
        val legacy2 = anki2
        val (format, bytes, entryName) = when {
            newFormat != null -> Triple(ApkgFormat.NEW_ANKI21B, newFormat, ENTRY_ANKI21B)
            legacy21 != null -> Triple(ApkgFormat.LEGACY_ANKI21, legacy21, ENTRY_ANKI21)
            legacy2 != null -> Triple(ApkgFormat.LEGACY_ANKI2, legacy2, ENTRY_ANKI2)
            else -> throw IllegalArgumentException("压缩包里没有 collection.anki21b / anki21 / anki2，不是 Anki 牌组文件")
        }
        val mediaIndex = parseMediaIndex(mediaRaw, warnings)
        val reader = try {
            SqliteReader.open(bytes)
        } catch (e: IllegalArgumentException) {
            throw IllegalArgumentException("$entryName 无法解析：${e.message}")
        }
        if (!reader.hasTable("notes") || !reader.hasTable("cards") || !reader.hasTable("col")) {
            throw IllegalArgumentException("$entryName 缺少 notes / cards / col 表，不是 Anki 集合")
        }
        val col = reader.rows("col").firstOrNull() ?: throw IllegalArgumentException("$entryName 的 col 表为空")
        val schemaVersion = col.long("ver") ?: 0L
        val crt = col.long("crt") ?: 0L
        val noteTypes = parseNoteTypes(col.text("models"), reader, warnings)
        val decks = parseDecks(col.text("decks"), reader, warnings)
        if (noteTypes.isEmpty()) warnings += "没有读到任何笔记类型，字段将按位置映射"
        return ApkgPackage(
            format = format,
            collectionEntry = entryName,
            schemaVersion = schemaVersion,
            creationEpochSec = crt,
            noteTypes = noteTypes,
            decks = decks,
            mediaIndex = mediaIndex,
            mediaCompressed = format == ApkgFormat.NEW_ANKI21B,
            packageVersion = packageVersion,
            warnings = warnings,
            reader = reader,
        )
    }

    /**
     * 第二遍：按原始文件名挑出需要的媒体文件，逐个回调；超过 [maxBytes]（解压后）或无法解压的条目回调 null（已跳过）。
     * 读完所有需要的条目即停止，不必走完整个 zip。
     */
    suspend fun streamMedia(
        input: InputStream,
        mediaIndex: Map<String, String>,
        wanted: Set<String>,
        maxBytes: Long,
        compressed: Boolean = false,
        sink: suspend (fileName: String, bytes: ByteArray?) -> Unit,
    ) {
        val effectiveMaxBytes = maxBytes.coerceAtMost(MAX_MEDIA_ENTRY_BYTES)
        val wantedEntries = HashMap<String, String>()
        for ((entry, fileName) in mediaIndex) if (fileName in wanted) wantedEntries[entry] = fileName
        if (wantedEntries.isEmpty()) return
        var remaining = wantedEntries.size
        var entriesSeen = 0
        try {
            val counter = CountingInputStream(BufferedInputStream(input))
            ZipInputStream(counter).use { zip ->
                while (remaining > 0) {
                    val entry = zip.nextEntry ?: break
                    entriesSeen++
                    if (entriesSeen > MAX_ZIP_ENTRIES) break
                    val fileName = wantedEntries[entry.name]
                    if (fileName != null) {
                        val startRaw = counter.bytesRead
                        val compressedBytesProvider = {
                            val delta = (counter.bytesRead - startRaw).coerceAtLeast(1L)
                            if (entry.compressedSize > 0L) minOf(entry.compressedSize, delta) else delta
                        }
                        val bytes = if (compressed) {
                            decompressOrNull(zip, effectiveMaxBytes, compressedBytesProvider)
                        } else {
                            readBoundedOrNull(zip, effectiveMaxBytes, compressedBytesProvider)
                        }
                        sink(fileName, bytes)
                        remaining--
                    }
                    zip.closeEntry()
                }
            }
        } catch (e: ZipException) {
            throw IllegalArgumentException("读取媒体文件失败：${e.message ?: "zip 格式错误"}")
        } catch (e: EOFException) {
            throw IllegalArgumentException("读取媒体文件失败：文件不完整")
        }
    }

    // ------------------------------------------------------------------

    private fun parseMediaIndex(raw: ByteArray?, warnings: MutableList<String>): Map<String, String> {
        if (raw == null) return emptyMap()
        val firstVisible = raw.indexOfFirst { it != ' '.code.toByte() && it != '\n'.code.toByte() && it != '\r'.code.toByte() && it != '\t'.code.toByte() }
        if (firstVisible >= 0 && raw[firstVisible] == '{'.code.toByte()) {
            return try {
                val obj = MiniJson.parse(String(raw, Charsets.UTF_8)).asJsonObject()
                val out = LinkedHashMap<String, String>()
                for ((k, v) in obj) {
                    val name = v as? String ?: continue
                    if (name.isNotBlank()) out[k] = name
                }
                out
            } catch (e: IllegalArgumentException) {
                warnings += "媒体索引无法解析（${e.message}），媒体文件将被忽略"
                emptyMap()
            }
        }
        if (ZstdDecoder.isZstdFrame(raw)) {
            return try {
                parseMediaEntries(ZstdDecoder.decompress(raw, MAX_MEDIA_INDEX_BYTES))
            } catch (e: IllegalArgumentException) {
                warnings += "新版媒体索引无法解析（${e.message}），媒体文件将被忽略"
                emptyMap()
            }
        }
        if (raw.isEmpty()) return emptyMap()
        // 新版索引偶见未压缩的 protobuf
        return try {
            parseMediaEntries(raw).also { if (it.isEmpty()) warnings += "媒体索引格式未知，媒体文件将被忽略" }
        } catch (e: IllegalArgumentException) {
            warnings += "媒体索引格式未知，媒体文件将被忽略"
            emptyMap()
        }
    }

    /** protobuf `MediaEntries { repeated MediaEntry entries = 1 { string name = 1; uint32 size = 2; bytes sha1 = 3; optional string legacy_zip_filename = 4 } }`。 */
    internal fun parseMediaEntries(bytes: ByteArray): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        var index = 0
        for (field in ProtoReader(bytes).fields()) {
            if (field.number != 1 || field.wireType != 2) continue
            val entryBytes = field.bytes ?: continue
            var name = ""
            var zipName: String? = null
            for (f in ProtoReader(entryBytes).fields()) {
                when {
                    f.number == 1 && f.wireType == 2 -> name = f.text
                    f.number == 4 && f.wireType == 2 -> zipName = f.text
                }
            }
            if (name.isNotBlank()) out[zipName ?: index.toString()] = name
            index++
        }
        return out
    }

    private fun parseNoteTypes(modelsJson: String?, reader: SqliteReader, warnings: MutableList<String>): Map<Long, ApkgNoteType> {
        val out = LinkedHashMap<Long, ApkgNoteType>()
        if (!modelsJson.isNullOrBlank() && modelsJson.trimStart().startsWith("{")) {
            try {
                val obj = MiniJson.parse(modelsJson).asJsonObject()
                for ((key, value) in obj) {
                    val m = (value as? Map<*, *>)?.let { value.asJsonObject() } ?: continue
                    val id = m.long("id") ?: key.toLongOrNull() ?: continue
                    val fields = m["flds"].asJsonList()
                        .mapNotNull { f -> (f as? Map<*, *>)?.let { f.asJsonObject() } }
                        .sortedBy { it.int("ord") ?: 0 }
                        .map { it.string("name").orEmpty() }
                    out[id] = ApkgNoteType(
                        id = id,
                        name = m.string("name").orEmpty().ifBlank { "笔记类型 $id" },
                        fields = fields,
                        isCloze = (m.int("type") ?: 0) == 1,
                        templateCount = m["tmpls"].asJsonList().size,
                    )
                }
            } catch (e: IllegalArgumentException) {
                warnings += "笔记类型定义无法解析：${e.message}"
            }
        }
        // 模式 15+（新版包）：笔记类型在 notetypes / fields / templates 表里；种类在 config（protobuf NotetypeConfig.kind，1 = 填空）
        if (out.isEmpty() && reader.hasTable("notetypes") && reader.hasTable("fields")) {
            val fieldsByType = HashMap<Long, MutableList<Pair<Int, String>>>()
            for (row in reader.rows("fields")) {
                val ntid = row.long("ntid") ?: continue
                fieldsByType.getOrPut(ntid) { mutableListOf() } += (row.int("ord") ?: 0) to row.text("name").orEmpty()
            }
            val templates = HashMap<Long, Int>()
            if (reader.hasTable("templates")) {
                for (row in reader.rows("templates")) {
                    val ntid = row.long("ntid") ?: continue
                    templates[ntid] = (templates[ntid] ?: 0) + 1
                }
            }
            for (row in reader.rows("notetypes")) {
                val id = row.long("id") ?: continue
                val kind = row.blob("config")?.let { ProtoReader.firstVarint(it, 1) } ?: 0L
                out[id] = ApkgNoteType(
                    id = id,
                    name = row.text("name").orEmpty().ifBlank { "笔记类型 $id" },
                    fields = fieldsByType[id].orEmpty().sortedBy { it.first }.map { it.second },
                    isCloze = kind == 1L,
                    templateCount = templates[id] ?: 1,
                )
            }
        }
        return out
    }

    private fun parseDecks(decksJson: String?, reader: SqliteReader, warnings: MutableList<String>): Map<Long, String> {
        val out = LinkedHashMap<Long, String>()
        if (!decksJson.isNullOrBlank() && decksJson.trimStart().startsWith("{")) {
            try {
                val obj = MiniJson.parse(decksJson).asJsonObject()
                for ((key, value) in obj) {
                    val d = (value as? Map<*, *>)?.let { value.asJsonObject() } ?: continue
                    val id = d.long("id") ?: key.toLongOrNull() ?: continue
                    out[id] = d.string("name").orEmpty().ifBlank { "牌组 $id" }
                }
            } catch (e: IllegalArgumentException) {
                warnings += "牌组定义无法解析：${e.message}"
            }
        }
        if (out.isEmpty() && reader.hasTable("decks")) {
            for (row in reader.rows("decks")) {
                val id = row.long("id") ?: continue
                // 模式 15+ 用 \u001f 分隔层级
                out[id] = row.text("name").orEmpty().replace(FIELD_SEPARATOR.toString(), "::").ifBlank { "牌组 $id" }
            }
        }
        return out
    }

    private class CountingInputStream(private val delegate: InputStream) : InputStream() {
        var bytesRead: Long = 0L
            private set

        override fun read(): Int {
            val b = delegate.read()
            if (b >= 0) bytesRead++
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val n = delegate.read(b, off, len)
            if (n > 0) bytesRead += n
            return n
        }

        override fun skip(n: Long): Long {
            val s = delegate.skip(n)
            if (s > 0) bytesRead += s
            return s
        }

        override fun close() = delegate.close()
    }

    private fun checkRatioOrThrow(uncompressedBytes: Long, compressedBytesProvider: () -> Long, label: String) {
        if (uncompressedBytes >= RATIO_CHECK_MIN_UNCOMPRESSED_BYTES) {
            val compressedBytes = compressedBytesProvider()
            if (compressedBytes > 0L && uncompressedBytes / compressedBytes > MAX_COMPRESSION_RATIO) {
                throw IllegalArgumentException("$label 膨胀比异常（>${MAX_COMPRESSION_RATIO}x），已拦截潜在压缩炸弹")
            }
        }
    }

    private fun isSuspiciousRatio(uncompressedBytes: Long, compressedBytesProvider: () -> Long): Boolean {
        if (uncompressedBytes < RATIO_CHECK_MIN_UNCOMPRESSED_BYTES) return false
        val compressedBytes = compressedBytesProvider()
        return compressedBytes > 0L && uncompressedBytes / compressedBytes > MAX_COMPRESSION_RATIO
    }

    private fun readBounded(
        input: InputStream,
        maxBytes: Long,
        label: String,
        compressedBytesProvider: () -> Long = { -1L },
    ): ByteArray {
        val bytes = readBoundedOrNull(input, maxBytes, compressedBytesProvider, throwOnBomb = true, label = label)
            ?: throw IllegalArgumentException("$label 超过 ${maxBytes / 1024 / 1024} MB 上限，无法在内存中解析")
        return bytes
    }

    private fun decompressBounded(
        input: InputStream,
        maxBytes: Long,
        label: String,
        compressedBytesProvider: () -> Long = { -1L },
    ): ByteArray = try {
        val out = ZstdDecoder.decompress(input, maxBytes)
        checkRatioOrThrow(out.size.toLong(), compressedBytesProvider, label)
        out
    } catch (e: ZstdLimitExceededException) {
        throw IllegalArgumentException("$label 解压后超过 ${maxBytes / 1024 / 1024} MB 上限，无法在内存中解析")
    } catch (e: ZstdException) {
        throw IllegalArgumentException("$label 无法解压：${e.message}")
    }

    private fun decompressOrNull(
        input: InputStream,
        maxBytes: Long,
        compressedBytesProvider: () -> Long = { -1L },
    ): ByteArray? = try {
        val out = ZstdDecoder.decompress(input, maxBytes)
        if (isSuspiciousRatio(out.size.toLong(), compressedBytesProvider)) null else out
    } catch (e: ZstdLimitExceededException) {
        null
    } catch (e: ZstdException) {
        null
    }

    /** 读到结尾；超过上限或触发压缩炸弹阈值时读完（丢弃）并返回 null，让 zip 流保持可继续。 */
    private fun readBoundedOrNull(
        input: InputStream,
        maxBytes: Long,
        compressedBytesProvider: () -> Long = { -1L },
        throwOnBomb: Boolean = false,
        label: String = "zipEntry",
    ): ByteArray? {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        var overflow = false
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            if (throwOnBomb) {
                checkRatioOrThrow(total, compressedBytesProvider, label)
            } else if (isSuspiciousRatio(total, compressedBytesProvider)) {
                overflow = true
                out.reset()
            }
            if (!overflow) {
                if (total > maxBytes) {
                    overflow = true
                    out.reset()
                } else {
                    out.write(buffer, 0, read)
                }
            }
        }
        return if (overflow) null else out.toByteArray()
    }
}
