package dev.planetarium.sky.plugin.vocab.compat

/**
 * Anki 文本格式（"Notes in Plain Text" 导出 / 文本导入）的编解码。
 *
 * 解析端兼容 Anki 2.1.54+ 的 `#key:value` 头部：separator / html / tags / columns / notetype / deck /
 * notetype column / deck column / tags column / guid column；无头部时自动探测分隔符；字段支持 CSV 双引号。
 * 导出端生成带头部的 Tab 分隔文本（Basic 两列或五字段自定义笔记类型），可被 Anki 直接导入。
 */
data class AnkiHeader(
    val separator: Char? = null,
    val html: Boolean? = null,
    val tags: List<String> = emptyList(),
    val columns: List<String> = emptyList(),
    val notetype: String? = null,
    val deck: String? = null,
    val notetypeColumn: Int? = null,
    val deckColumn: Int? = null,
    val tagsColumn: Int? = null,
    val guidColumn: Int? = null,
) {
    val specialColumns: Set<Int> get() = setOfNotNull(notetypeColumn, deckColumn, tagsColumn, guidColumn)
}

data class ImportedRow(
    /** 原文件中的行号（1 起），用于报错定位。 */
    val line: Int,
    /** 剔除特殊列后的常规列，按原顺序；html 模式下已去标签。 */
    val fields: List<String>,
    val guid: String? = null,
    val deck: String? = null,
    val notetype: String? = null,
    val tags: List<String> = emptyList(),
    /** 字段中引用到但无法随文本导入的媒体文件名。 */
    val images: List<String> = emptyList(),
    val sounds: List<String> = emptyList(),
)

data class ImportParseResult(
    val header: AnkiHeader,
    val separator: Char,
    val html: Boolean,
    val rows: List<ImportedRow>,
    val warnings: List<String>,
) {
    val regularColumnCount: Int get() = rows.maxOfOrNull { it.fields.size } ?: 0
}

data class ExportNote(
    val guid: String,
    val word: String,
    val reading: String = "",
    val meaning: String = "",
    val example: String = "",
    val note: String = "",
    val tags: List<String> = emptyList(),
)

object AnkiTextCodec {

    const val FIVE_FIELD_NOTETYPE: String = "kira词卡"

    private val SEPARATOR_NAMES = mapOf(
        "tab" to '\t', "comma" to ',', "semicolon" to ';', "space" to ' ', "pipe" to '|', "colon" to ':',
    )
    private val CANDIDATE_SEPARATORS = listOf('\t', ',', ';', '|')
    private val HTML_HINTS = listOf("<br", "<div", "<img", "&nbsp;", "<b>", "<i>", "<span", "<p>")

    // ------------------------------------------------------------------
    // 解析
    // ------------------------------------------------------------------

    fun parse(text: String): ImportParseResult {
        val warnings = mutableListOf<String>()
        val normalized = text.removePrefix("﻿").replace("\r\n", "\n").replace('\r', '\n')
        val lines = normalized.split('\n')

        var header = AnkiHeader()
        var index = 0
        while (index < lines.size) {
            val raw = lines[index]
            if (raw.isBlank()) {
                index++
                continue
            }
            if (!raw.startsWith("#")) break
            header = applyHeaderLine(header, raw.substring(1), warnings)
            index++
        }
        val bodyLines = lines.drop(index)
        val bodyStartLine = index + 1

        val dataLines = bodyLines.filter { it.isNotBlank() && !it.startsWith("#") }
        val separator = header.separator ?: detectSeparator(dataLines)
        val html = header.html ?: dataLines.any { line -> HTML_HINTS.any { hint -> line.contains(hint, ignoreCase = true) } }

        var records = readRecords(bodyLines, separator, bodyStartLine, warnings)
        if (records.isNotEmpty() && records.all { it.second.size == 1 } && header.separator == null) {
            val split = splitSingleColumn(records)
            if (split != null) {
                records = split
                warnings += "未检测到分隔符，已按「单词 + 空格/冒号/短横 + 释义」的规则拆分每一行，请在预览中核对。"
            }
        }

        val rows = records.map { (line, cells) ->
            fun special(column: Int?): String? = column?.let { cells.getOrNull(it - 1)?.trim()?.ifBlank { null } }
            val regular = cells.filterIndexed { i, _ -> (i + 1) !in header.specialColumns }
            val images = mutableListOf<String>()
            val sounds = mutableListOf<String>()
            val fields = regular.map { cell ->
                if (html) {
                    val stripped = stripHtml(cell)
                    images += stripped.images
                    sounds += stripped.sounds
                    stripped.text
                } else {
                    extractSounds(cell, sounds).trim()
                }
            }
            val rowTags = (header.tags + (special(header.tagsColumn)?.split(Regex("\\s+")) ?: emptyList()))
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
            ImportedRow(
                line = line,
                fields = fields,
                guid = special(header.guidColumn),
                deck = special(header.deckColumn),
                notetype = special(header.notetypeColumn),
                tags = rowTags,
                images = images,
                sounds = sounds,
            )
        }
        return ImportParseResult(header, separator, html, rows, warnings)
    }

    private fun applyHeaderLine(header: AnkiHeader, body: String, warnings: MutableList<String>): AnkiHeader {
        val colon = body.indexOf(':')
        if (colon <= 0) {
            warnings += "忽略无法识别的头部行：#$body"
            return header
        }
        val key = body.substring(0, colon).trim().lowercase().replace(Regex("\\s+"), " ")
        val value = body.substring(colon + 1).trim()
        fun column(): Int? = value.toIntOrNull()?.takeIf { it >= 1 }.also {
            if (it == null) warnings += "头部 $key 的列号 '$value' 无效，已忽略"
        }
        return when (key) {
            "separator" -> header.copy(separator = parseSeparator(value) ?: run {
                warnings += "无法识别的分隔符 '$value'，将自动探测"
                null
            })
            "html" -> header.copy(html = value.equals("true", ignoreCase = true))
            "tags" -> header.copy(tags = header.tags + value.split(Regex("\\s+")).filter { it.isNotBlank() })
            "columns" -> header.copy(columns = value.split(header.separator ?: '\t').map { it.trim() })
            "notetype" -> header.copy(notetype = value.ifBlank { null })
            "deck" -> header.copy(deck = value.ifBlank { null })
            "notetype column" -> header.copy(notetypeColumn = column())
            "deck column" -> header.copy(deckColumn = column())
            "tags column" -> header.copy(tagsColumn = column())
            "guid column" -> header.copy(guidColumn = column())
            else -> {
                warnings += "忽略未知头部 #$key"
                header
            }
        }
    }

    fun parseSeparator(value: String): Char? {
        SEPARATOR_NAMES[value.trim().lowercase()]?.let { return it }
        val unescaped = when (value) {
            "\\t" -> "\t"
            else -> value
        }
        return if (unescaped.length == 1) unescaped[0] else null
    }

    /** 在前 20 个数据行里给候选分隔符打分：出现行数一致性优先，其次总次数。 */
    fun detectSeparator(dataLines: List<String>): Char {
        val sample = dataLines.take(20)
        if (sample.isEmpty()) return '\t'
        var best: Char = '\t'
        var bestScore = -1
        for (candidate in CANDIDATE_SEPARATORS) {
            val counts = sample.map { countOutsideQuotes(it, candidate) }
            val nonZero = counts.count { it > 0 }
            if (nonZero == 0) continue
            val mode = counts.filter { it > 0 }.groupingBy { it }.eachCount().maxByOrNull { it.value }!!.key
            val consistent = counts.count { it == mode }
            val score = consistent * 1000 + nonZero * 10 + counts.sum()
            if (score > bestScore) {
                bestScore = score
                best = candidate
            }
        }
        return best
    }

    private fun countOutsideQuotes(line: String, sep: Char): Int {
        var inQuotes = false
        var count = 0
        for (c in line) {
            if (c == '"') inQuotes = !inQuotes else if (c == sep && !inQuotes) count++
        }
        return count
    }

    /** CSV 状态机：双引号内的分隔符与换行按字面处理，`""` 还原为 `"`；记录可以跨行。 */
    internal fun readRecords(
        bodyLines: List<String>,
        separator: Char,
        firstLineNumber: Int,
        warnings: MutableList<String>,
    ): List<Pair<Int, List<String>>> {
        val records = mutableListOf<Pair<Int, List<String>>>()
        var cells = mutableListOf<String>()
        var cell = StringBuilder()
        var inQuotes = false
        var recordStartLine = -1
        var commentWarned = false

        fun endRecord() {
            cells += cell.toString()
            if (cells.any { it.isNotBlank() }) records += recordStartLine to cells.toList()
            cells = mutableListOf()
            cell = StringBuilder()
        }

        bodyLines.forEachIndexed { offset, line ->
            val lineNumber = firstLineNumber + offset
            if (!inQuotes) {
                if (line.isBlank()) return@forEachIndexed
                if (line.startsWith("#")) {
                    if (!commentWarned) {
                        warnings += "数据区内以 # 开头的行按注释忽略（第 $lineNumber 行起）"
                        commentWarned = true
                    }
                    return@forEachIndexed
                }
                recordStartLine = lineNumber
            } else {
                cell.append('\n')
            }
            var i = 0
            while (i < line.length) {
                val c = line[i]
                when {
                    inQuotes && c == '"' && i + 1 < line.length && line[i + 1] == '"' -> {
                        cell.append('"')
                        i++
                    }
                    inQuotes && c == '"' -> inQuotes = false
                    !inQuotes && c == '"' && cell.isEmpty() -> inQuotes = true
                    !inQuotes && c == separator -> {
                        cells += cell.toString()
                        cell = StringBuilder()
                    }
                    else -> cell.append(c)
                }
                i++
            }
            if (!inQuotes) endRecord()
        }
        if (inQuotes) {
            warnings += "最后一条记录的引号未闭合，已按原样导入"
            endRecord()
        }
        return records
    }

    private val SINGLE_COLUMN_DELIMITERS = listOf("：", " - ", " – ", " — ", "\t", ":")

    private fun splitSingleColumn(records: List<Pair<Int, List<String>>>): List<Pair<Int, List<String>>>? {
        fun split(text: String): List<String>? {
            val t = text.trim()
            for (d in SINGLE_COLUMN_DELIMITERS) {
                val at = t.indexOf(d)
                if (at > 0) return listOf(t.substring(0, at).trim(), t.substring(at + d.length).trim())
            }
            val ws = Regex("\\s+").find(t) ?: return null
            return listOf(t.substring(0, ws.range.first), t.substring(ws.range.last + 1).trim())
        }
        val result = records.map { (line, cells) -> line to (split(cells[0]) ?: cells) }
        val splitCount = result.count { it.second.size == 2 }
        return if (splitCount * 10 >= records.size * 6) result else null
    }

    // ------------------------------------------------------------------
    // HTML 处理
    // ------------------------------------------------------------------

    data class StrippedHtml(val text: String, val images: List<String>, val sounds: List<String>)

    private val IMG_REGEX = Regex("""<img[^>]*?src\s*=\s*["']?([^"'\s>]+)["']?[^>]*>""", RegexOption.IGNORE_CASE)
    private val SOUND_REGEX = Regex("""\[sound:([^]]+)]""")
    private val BR_REGEX = Regex("""<br\s*/?>""", RegexOption.IGNORE_CASE)
    private val BLOCK_END_REGEX = Regex("""</(div|p|li|tr|h[1-6])>""", RegexOption.IGNORE_CASE)
    private val TAG_REGEX = Regex("""<[^>]+>""")
    // 注意：右花括号在 Android 的 ICU 正则引擎里必须转义（`}}` 会让 Pattern.compile 抛
    // PatternSyntaxException，静态初始化失败 → ExceptionInInitializerError，整个导入路径炸掉）。
    // JVM 上的 java.util.regex 能容忍裸 `}`，所以单测发现不了，只有真机（API 31 ICU）会崩。
    private val CLOZE_REGEX = Regex("""\{\{c\d+::(.*?)(?:::[^}]*)?\}\}""")

    fun stripHtml(input: String): StrippedHtml {
        val images = IMG_REGEX.findAll(input).map { it.groupValues[1] }.toList()
        val sounds = mutableListOf<String>()
        var text = extractSounds(input, sounds)
        text = text.replace(BR_REGEX, "\n").replace(BLOCK_END_REGEX, "\n").replace(TAG_REGEX, "")
        text = decodeEntities(text)
        text = text.replace(CLOZE_REGEX, "$1")
        val cleaned = text.split('\n').map { it.trim() }.dropWhile { it.isEmpty() }.dropLastWhile { it.isEmpty() }
            .joinToString("\n").replace(Regex("\n{3,}"), "\n\n")
        return StrippedHtml(cleaned, images, sounds)
    }

    private fun extractSounds(input: String, sink: MutableList<String>): String {
        sink += SOUND_REGEX.findAll(input).map { it.groupValues[1] }
        return input.replace(SOUND_REGEX, "")
    }

    private val NAMED_ENTITIES = mapOf(
        "amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "nbsp" to " ",
        "hellip" to "…", "mdash" to "—", "ndash" to "–", "lsquo" to "‘", "rsquo" to "’", "ldquo" to "“", "rdquo" to "”",
    )
    private val ENTITY_REGEX = Regex("""&(#x[0-9a-fA-F]+|#\d+|[a-zA-Z]+);""")

    fun decodeEntities(text: String): String = ENTITY_REGEX.replace(text) { m ->
        val body = m.groupValues[1]
        when {
            body.startsWith("#x") || body.startsWith("#X") ->
                body.substring(2).toIntOrNull(16)?.let { codePointToString(it) } ?: m.value
            body.startsWith("#") -> body.substring(1).toIntOrNull()?.let { codePointToString(it) } ?: m.value
            else -> NAMED_ENTITIES[body] ?: m.value
        }
    }

    private fun codePointToString(cp: Int): String =
        if (cp in 0..0x10FFFF) String(Character.toChars(cp)) else ""

    // ------------------------------------------------------------------
    // 导出
    // ------------------------------------------------------------------

    /** Basic 笔记类型：Front = 单词 [读音]，Back = 释义 <br> 例句 <br> 备注。 */
    fun exportBasic(deckName: String, notes: List<ExportNote>, includeReadingOnFront: Boolean = true): String {
        val sb = StringBuilder()
        writeHeader(sb, notetype = "Basic", deckName = deckName, tagsColumn = 4, columns = listOf("guid", "Front", "Back", "Tags"))
        for (n in notes) {
            val front = if (includeReadingOnFront && n.reading.isNotBlank()) "${n.word} [${n.reading}]" else n.word
            val back = listOf(n.meaning, n.example, n.note).filter { it.isNotBlank() }.joinToString("<br>") { htmlEscape(it) }
            sb.append(cell(n.guid)).append('\t')
                .append(cell(htmlEscape(front))).append('\t')
                .append(cell(back)).append('\t')
                .append(cell(n.tags.joinToString(" ")))
                .append('\n')
        }
        return sb.toString()
    }

    /** 五字段自定义笔记类型（用户需先在 Anki 中创建同名笔记类型：单词 / 读音 / 释义 / 例句 / 备注）。 */
    fun exportFiveFields(deckName: String, notes: List<ExportNote>, notetype: String = FIVE_FIELD_NOTETYPE): String {
        val sb = StringBuilder()
        writeHeader(
            sb,
            notetype = notetype,
            deckName = deckName,
            tagsColumn = 7,
            columns = listOf("guid", "单词", "读音", "释义", "例句", "备注", "Tags"),
        )
        for (n in notes) {
            listOf(n.guid, htmlEscape(n.word), htmlEscape(n.reading), htmlEscape(n.meaning), htmlEscape(n.example), htmlEscape(n.note), n.tags.joinToString(" "))
                .joinTo(sb, separator = "\t") { cell(it) }
            sb.append('\n')
        }
        return sb.toString()
    }

    private fun writeHeader(sb: StringBuilder, notetype: String, deckName: String, tagsColumn: Int, columns: List<String>) {
        sb.append("#separator:tab\n")
        sb.append("#html:true\n")
        sb.append("#notetype:").append(notetype.replace('\n', ' ')).append('\n')
        sb.append("#deck:").append(deckName.replace('\n', ' ')).append('\n')
        sb.append("#guid column:1\n")
        sb.append("#tags column:").append(tagsColumn).append('\n')
        sb.append("#columns:").append(columns.joinToString("\t")).append('\n')
    }

    /** html:true 下的内容转义：换行用 <br>，制表符用空格，& < > 转义。 */
    fun htmlEscape(text: String): String = text
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\r\n", "\n")
        .replace("\n", "<br>")
        .replace("\t", " ")

    /** 单元格里含双引号时用 CSV 规则包裹。 */
    private fun cell(value: String): String {
        val v = value.replace("\t", " ").replace("\r\n", " ").replace('\n', ' ')
        return if (v.contains('"')) "\"" + v.replace("\"", "\"\"") + "\"" else v
    }
}
