package dev.planetarium.sky.plugin.vocab.compat

import dev.planetarium.sky.plugin.vocab.util.MiniJson
import java.security.MessageDigest

/**
 * 生成旧版 2 格式的 Anki 牌组包内容（计划第 7.3 节 v0.10 / 剩余清单 B5）：
 * `meta`（版本 2）+ `collection.anki21`（模式 11，V2 调度器）+ 占位 `collection.anki2`（提示升级）+ `media` JSON 索引 + 编号媒体文件。
 * 这是 Anki 2.1.x 勾选「支持旧版 Anki」时的导出格式，当前 Anki / AnkiDroid 都能导入；不需要 zstd 压缩器。
 *
 * 笔记类型固定为「kira词卡」：单词 / 读音 / 释义 / 例句 / 备注 / 发音 / 图片，模板 正向 / 反向 / 读音（ord 0 / 1 / 2，
 * 与本插件的卡片方向一一对应）。字段里是 HTML（换行 → `<br>`，特殊字符已转义）。
 * 本文件只做"数据 → 字节"，不读数据库；取数与媒体在 `core/ApkgExportOps.kt`。
 */
object ApkgWriter {
    const val MODEL_NAME = "kira词卡"
    val FIELDS: List<String> = listOf("单词", "读音", "释义", "例句", "备注", "发音", "图片")
    const val ORD_FORWARD = 0
    const val ORD_REVERSE = 1
    const val ORD_READING = 2
    const val DEFAULT_DECK_ID = 1L
    const val SCHEMA_VERSION = 11

    /** 旧版 2 的 meta：`PackageMetadata { version = 2 }`（protobuf：字段 1 varint 2）。 */
    val META_V2: ByteArray = byteArrayOf(0x08, 0x02)

    data class NoteRow(val id: Long, val guid: String, val fields: List<String>, val tags: List<String>, val modSec: Long)

    data class CardRow(
        val id: Long,
        val noteId: Long,
        val ord: Int,
        val type: Int,
        val queue: Int,
        val due: Long,
        val ivl: Long,
        val factor: Long,
        val reps: Int,
        val lapses: Int,
        val left: Int,
        val data: String,
        val modSec: Long,
    )

    data class RevlogRow(val id: Long, val cardId: Long, val ease: Int, val ivl: Long, val lastIvl: Long, val factor: Long, val timeMs: Long, val type: Int)

    data class Collection(
        /** 集合创建时间（epoch 秒，落在日界上）；复习卡的 `due` 是相对它的天数。 */
        val crtSec: Long,
        val nowMs: Long,
        val deckId: Long,
        val deckName: String,
        val modelId: Long,
        val notes: List<NoteRow>,
        val cards: List<CardRow>,
        val revlog: List<RevlogRow>,
    )

    // ------------------------------------------------------------------
    // 模式 11
    // ------------------------------------------------------------------

    private const val SQL_COL = "CREATE TABLE col (id integer primary key, crt integer not null, mod integer not null, scm integer not null, " +
        "ver integer not null, dty integer not null, usn integer not null, ls integer not null, conf text not null, models text not null, " +
        "decks text not null, dconf text not null, tags text not null)"
    private const val SQL_NOTES = "CREATE TABLE notes (id integer primary key, guid text not null, mid integer not null, mod integer not null, " +
        "usn integer not null, tags text not null, flds text not null, sfld integer not null, csum integer not null, flags integer not null, data text not null)"
    private const val SQL_CARDS = "CREATE TABLE cards (id integer primary key, nid integer not null, did integer not null, ord integer not null, " +
        "mod integer not null, usn integer not null, type integer not null, queue integer not null, due integer not null, ivl integer not null, " +
        "factor integer not null, reps integer not null, lapses integer not null, left integer not null, odue integer not null, odid integer not null, " +
        "flags integer not null, data text not null)"
    private const val SQL_REVLOG = "CREATE TABLE revlog (id integer primary key, cid integer not null, usn integer not null, ease integer not null, " +
        "ivl integer not null, lastIvl integer not null, factor integer not null, time integer not null, type integer not null)"
    private const val SQL_GRAVES = "CREATE TABLE graves (usn integer not null, oid integer not null, type integer not null)"

    private const val CSS = ".card { font-family: arial; font-size: 20px; text-align: center; color: black; background-color: white; }\n" +
        ".word { font-size: 28px; }\n.reading { color: #555; }\n"

    fun collectionBytes(c: Collection): ByteArray {
        val crtMs = c.crtSec * 1000L
        val col = listOf<Any?>(
            1L, c.crtSec, c.nowMs, crtMs, SCHEMA_VERSION.toLong(), 0L, 0L, 0L,
            confJson(c), modelsJson(c.modelId, c.deckId, c.crtSec), decksJson(c.deckId, c.deckName, c.crtSec), dconfJson(), "{}",
        )
        val notes = c.notes.map { n ->
            val first = n.fields.firstOrNull().orEmpty()
            listOf<Any?>(
                n.id, n.guid, c.modelId, n.modSec, -1L,
                if (n.tags.isEmpty()) "" else n.tags.joinToString(" ", prefix = " ", postfix = " "),
                n.fields.joinToString(FIELD_SEPARATOR.toString()), stripHtml(first), fieldChecksum(first), 0L, "",
            )
        }
        val cards = c.cards.map { k ->
            listOf<Any?>(k.id, k.noteId, c.deckId, k.ord.toLong(), k.modSec, -1L, k.type.toLong(), k.queue.toLong(), k.due, k.ivl, k.factor, k.reps.toLong(), k.lapses.toLong(), k.left.toLong(), 0L, 0L, 0L, k.data)
        }
        val revlog = c.revlog.map { r -> listOf<Any?>(r.id, r.cardId, -1L, r.ease.toLong(), r.ivl, r.lastIvl, r.factor, r.timeMs, r.type.toLong()) }
        return SqliteWriter().build(
            listOf(
                SqliteWriter.TableSpec("col", SQL_COL, 0, listOf(col)),
                SqliteWriter.TableSpec("notes", SQL_NOTES, 0, notes),
                SqliteWriter.TableSpec("cards", SQL_CARDS, 0, cards),
                SqliteWriter.TableSpec("revlog", SQL_REVLOG, 0, revlog),
                SqliteWriter.TableSpec("graves", SQL_GRAVES, null, emptyList()),
            ),
        )
    }

    /** 占位 `collection.anki2`：老版本 Anki 打开时只看到一条"请升级"的笔记（与 Anki 自己的旧版 2 导出一致）。 */
    fun stubAnki2Bytes(crtSec: Long, nowMs: Long): ByteArray {
        val mid = 1L
        val model = linkedMapOf<String, Any?>(
            "id" to mid, "name" to "Basic", "type" to 0, "mod" to crtSec, "usn" to -1, "sortf" to 0, "did" to DEFAULT_DECK_ID,
            "flds" to listOf(field("Front", 0), field("Back", 1)),
            "tmpls" to listOf(template("Card 1", 0, "{{Front}}", "{{FrontSide}}<hr id=answer>{{Back}}")),
            "css" to CSS, "latexPre" to LATEX_PRE, "latexPost" to LATEX_POST, "req" to listOf(listOf(0, "all", listOf(0))), "tags" to emptyList<String>(), "vers" to emptyList<String>(),
        )
        val col = listOf<Any?>(
            1L, crtSec, nowMs, crtSec * 1000L, SCHEMA_VERSION.toLong(), 0L, 0L, 0L,
            "{}", MiniJson.encode(mapOf(mid.toString() to model)), decksJson(DEFAULT_DECK_ID, "Default", crtSec), dconfJson(), "{}",
        )
        val text = "Please update to the latest Anki version, then import the .colpkg/.apkg file again."
        val note = listOf<Any?>(1L, "kira_stub", mid, crtSec, -1L, "", text + FIELD_SEPARATOR, text, fieldChecksum(text), 0L, "")
        val card = listOf<Any?>(1L, 1L, DEFAULT_DECK_ID, 0L, crtSec, -1L, 0L, 0L, 1L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, "")
        return SqliteWriter().build(
            listOf(
                SqliteWriter.TableSpec("col", SQL_COL, 0, listOf(col)),
                SqliteWriter.TableSpec("notes", SQL_NOTES, 0, listOf(note)),
                SqliteWriter.TableSpec("cards", SQL_CARDS, 0, listOf(card)),
                SqliteWriter.TableSpec("revlog", SQL_REVLOG, 0, emptyList()),
                SqliteWriter.TableSpec("graves", SQL_GRAVES, null, emptyList()),
            ),
        )
    }

    /** `media` 条目：`{"0":"文件名", ...}`，包里的文件按序号命名。 */
    fun mediaIndexJson(names: List<String>): String = MiniJson.encode(names.withIndex().associate { (i, n) -> i.toString() to n })

    /** 字段文本（纯文本 → HTML）：转义特殊字符、换行变 `<br>`。 */
    fun htmlField(text: String): String = AnkiTextCodec.htmlEscape(text.trim())

    fun soundTag(fileName: String): String = "[sound:$fileName]"

    /** Anki 的 `csum`：去 HTML 后首字段 SHA-1 的前 8 个十六进制位。 */
    fun fieldChecksum(firstField: String): Long {
        val digest = MessageDigest.getInstance("SHA-1").digest(stripHtml(firstField).toByteArray(Charsets.UTF_8))
        val hex = digest.joinToString("") { "%02x".format(it) }
        return hex.substring(0, 8).toLong(16)
    }

    // ------------------------------------------------------------------
    // col 里的 JSON
    // ------------------------------------------------------------------

    private fun confJson(c: Collection): String = MiniJson.encode(
        linkedMapOf(
            "nextPos" to (c.notes.size + 1), "estTimes" to true, "activeDecks" to listOf(c.deckId), "sortType" to "noteFld", "timeLim" to 0,
            "sortBackwards" to false, "addToCur" to true, "curDeck" to c.deckId, "newBury" to true, "newSpread" to 0, "dueCounts" to true,
            "curModel" to c.modelId, "collapseTime" to 1200, "schedVer" to 2, "dayLearnFirst" to false, "creationOffset" to 0,
        ),
    )

    private fun field(name: String, ord: Int): Map<String, Any?> =
        linkedMapOf("name" to name, "ord" to ord, "sticky" to false, "rtl" to false, "font" to "Arial", "size" to 20, "media" to emptyList<String>())

    private fun template(name: String, ord: Int, qfmt: String, afmt: String): Map<String, Any?> =
        linkedMapOf("name" to name, "ord" to ord, "qfmt" to qfmt, "afmt" to afmt, "bqfmt" to "", "bafmt" to "", "did" to null)

    fun modelsJson(modelId: Long, deckId: Long, crtSec: Long): String {
        val back = "<br><div class=reading>{{读音}}</div>{{释义}}<br>{{例句}}<br>{{备注}}{{发音}}{{图片}}"
        val model = linkedMapOf<String, Any?>(
            "id" to modelId, "name" to MODEL_NAME, "type" to 0, "mod" to crtSec, "usn" to -1, "sortf" to 0, "did" to deckId,
            "flds" to FIELDS.mapIndexed { i, f -> field(f, i) },
            "tmpls" to listOf(
                template("正向", ORD_FORWARD, "<div class=word>{{单词}}</div>", "{{FrontSide}}<hr id=answer>$back"),
                template("反向", ORD_REVERSE, "{{释义}}{{图片}}", "{{FrontSide}}<hr id=answer><div class=word>{{单词}}</div><div class=reading>{{读音}}</div>{{例句}}<br>{{备注}}{{发音}}"),
                template("读音", ORD_READING, "<div class=reading>{{读音}}</div>", "{{FrontSide}}<hr id=answer><div class=word>{{单词}}</div>{{释义}}<br>{{例句}}<br>{{备注}}{{发音}}{{图片}}"),
            ),
            "css" to CSS, "latexPre" to LATEX_PRE, "latexPost" to LATEX_POST,
            "req" to listOf(listOf(ORD_FORWARD, "all", listOf(0)), listOf(ORD_REVERSE, "all", listOf(2)), listOf(ORD_READING, "all", listOf(1))),
            "tags" to emptyList<String>(), "vers" to emptyList<String>(),
        )
        return MiniJson.encode(mapOf(modelId.toString() to model))
    }

    fun decksJson(deckId: Long, deckName: String, crtSec: Long): String {
        fun deck(id: Long, name: String): Map<String, Any?> = linkedMapOf(
            "id" to id, "name" to name, "mod" to crtSec, "usn" to -1, "lrnToday" to listOf(0, 0), "revToday" to listOf(0, 0), "newToday" to listOf(0, 0),
            "timeToday" to listOf(0, 0), "collapsed" to false, "desc" to "", "dyn" to 0, "conf" to 1, "extendNew" to 10, "extendRev" to 50,
        )
        val decks = linkedMapOf<String, Any?>(DEFAULT_DECK_ID.toString() to deck(DEFAULT_DECK_ID, "Default"))
        if (deckId != DEFAULT_DECK_ID) decks[deckId.toString()] = deck(deckId, deckName)
        return MiniJson.encode(decks)
    }

    private fun dconfJson(): String = MiniJson.encode(
        mapOf(
            "1" to linkedMapOf(
                "id" to 1, "name" to "Default", "mod" to 0, "usn" to 0, "maxTaken" to 60, "autoplay" to true, "timer" to 0, "replayq" to true,
                "new" to linkedMapOf("bury" to false, "delays" to listOf(1, 10), "initialFactor" to 2500, "ints" to listOf(1, 4, 0), "order" to 1, "perDay" to 20, "separate" to true),
                "rev" to linkedMapOf("bury" to false, "ease4" to 1.3, "fuzz" to 0.05, "ivlFct" to 1, "maxIvl" to 36500, "minSpace" to 1, "perDay" to 200, "hardFactor" to 1.2),
                "lapse" to linkedMapOf("delays" to listOf(10), "leechAction" to 1, "leechFails" to 8, "minInt" to 1, "mult" to 0),
                "dyn" to false,
            ),
        ),
    )

    private fun stripHtml(html: String): String = AnkiTextCodec.stripHtml(html).text.trim()

    const val FIELD_SEPARATOR: Char = '\u001f'
    private const val LATEX_PRE = "\\documentclass[12pt]{article}\n\\special{papersize=3in,5in}\n\\usepackage[utf8]{inputenc}\n\\usepackage{amssymb,amsmath}\n\\pagestyle{empty}\n\\setlength{\\parindent}{0in}\n\\begin{document}\n"
    private const val LATEX_POST = "\\end{document}"
}
