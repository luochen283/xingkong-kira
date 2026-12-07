package dev.planetarium.sky.plugin.vocab.compat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AnkiTextCodecTest {

    @Test
    fun `parses anki export with headers special columns and html`() {
        val text = """
            #separator:tab
            #html:true
            #guid column:1
            #notetype column:2
            #deck column:3
            #tags column:6
            #columns:guid	notetype	deck	Front	Back	Tags
            abc123	Basic	日语::N2	勉強 [べんきょう]	学习<br>毎日<b>日本語</b>を勉強します。<img src="benkyou.png">[sound:benkyou.mp3]	n2 verb
            def456	Basic	日语::N2	"引号 ""内"" 字段"	含 &amp; 实体 &nbsp; 与 &#x4e2d;&#25991;
        """.trimIndent()
        val result = AnkiTextCodec.parse(text)
        assertEquals('\t', result.separator)
        assertTrue(result.html)
        assertEquals(1, result.header.guidColumn)
        assertEquals(6, result.header.tagsColumn)
        assertEquals(listOf("guid", "notetype", "deck", "Front", "Back", "Tags"), result.header.columns)
        assertEquals(2, result.rows.size)

        val first = result.rows[0]
        assertEquals("abc123", first.guid)
        assertEquals("Basic", first.notetype)
        assertEquals("日语::N2", first.deck)
        assertEquals(listOf("n2", "verb"), first.tags)
        assertEquals(listOf("勉強 [べんきょう]", "学习\n毎日日本語を勉強します。"), first.fields)
        assertEquals(listOf("benkyou.png"), first.images)
        assertEquals(listOf("benkyou.mp3"), first.sounds)
        assertEquals(8, first.line)

        val second = result.rows[1]
        assertEquals("引号 \"内\" 字段", second.fields[0])
        assertEquals("含 & 实体   与 中文", second.fields[1])
        assertTrue(second.tags.isEmpty())
    }

    @Test
    fun `detects separators without headers and applies global tags`() {
        val csv = """
            #tags:lesson1
            "apple, red",苹果,ˈæpəl
            banana,香蕉,bəˈnɑːnə
        """.trimIndent()
        val r = AnkiTextCodec.parse(csv)
        assertEquals(',', r.separator)
        assertEquals(listOf("apple, red", "苹果", "ˈæpəl"), r.rows[0].fields)
        assertEquals(listOf("lesson1"), r.rows[1].tags)

        val semi = AnkiTextCodec.parse("a;b\nc;d\n")
        assertEquals(';', semi.separator)
        val pipe = AnkiTextCodec.parse("a|b\nc|d\ne|f")
        assertEquals('|', pipe.separator)
        val tab = AnkiTextCodec.parse("a\tb, c\nd\te")
        assertEquals('\t', tab.separator)
    }

    @Test
    fun `single column input is split heuristically`() {
        val r = AnkiTextCodec.parse("apple 苹果\nbanana：香蕉\ncherry - 樱桃\n")
        assertEquals(3, r.rows.size)
        assertEquals(listOf("apple", "苹果"), r.rows[0].fields)
        assertEquals(listOf("banana", "香蕉"), r.rows[1].fields)
        assertEquals(listOf("cherry", "樱桃"), r.rows[2].fields)
        assertTrue(r.warnings.any { it.contains("拆分") })
    }

    @Test
    fun `quoted fields may span lines and comment lines are skipped`() {
        val text = "front\t\"line one\nline two\"\n# a comment\nsecond\tback\n"
        val r = AnkiTextCodec.parse(text)
        assertEquals(2, r.rows.size)
        assertEquals("line one\nline two", r.rows[0].fields[1])
        assertEquals(4, r.rows[1].line)
        assertTrue(r.warnings.any { it.contains("注释") })
    }

    @Test
    fun `header edge cases`() {
        val r = AnkiTextCodec.parse("#separator:Semicolon\n#html:false\n#unknown:x\n#tags column:zero\nq;a\n")
        assertEquals(';', r.separator)
        assertTrue(!r.html)
        assertNull(r.header.tagsColumn)
        assertTrue(r.warnings.any { it.contains("未知头部") })
        assertTrue(r.warnings.any { it.contains("列号") })
        assertEquals('\t', AnkiTextCodec.parseSeparator("\\t"))
        assertEquals(' ', AnkiTextCodec.parseSeparator("Space"))
        assertNull(AnkiTextCodec.parseSeparator("multi"))
        val bom = AnkiTextCodec.parse("﻿#separator:Comma\na,b\n")
        assertEquals(',', bom.separator)
        assertEquals(listOf("a", "b"), bom.rows.single().fields)
    }

    @Test
    fun `strip html handles cloze lists and entities`() {
        val s = AnkiTextCodec.stripHtml("<div>{{c1::東京::city}}は<i>日本</i>の首都</div><ul><li>一</li><li>二</li></ul>&lt;tag&gt;")
        assertEquals("東京は日本の首都\n一\n二\n<tag>", s.text)
        assertEquals("a & b", AnkiTextCodec.decodeEntities("a &amp; b"))
        assertEquals("&unknown;", AnkiTextCodec.decodeEntities("&unknown;"))
    }

    private val notes = listOf(
        ExportNote("g1", "勉強", "べんきょう", "学习", "毎日日本語を勉強します。", "备注<含标签>", listOf("n2", "verb")),
        ExportNote("g2", "引用\"号\"", "", "多行\n释义", "", "", emptyList()),
    )

    @Test
    fun `basic export round trips through the parser`() {
        val text = AnkiTextCodec.exportBasic("日语::N2", notes)
        assertTrue(text.startsWith("#separator:tab\n#html:true\n#notetype:Basic\n#deck:日语::N2\n#guid column:1\n#tags column:4\n#columns:guid\tFront\tBack\tTags\n"))
        val r = AnkiTextCodec.parse(text)
        assertEquals(2, r.rows.size)
        assertEquals("g1", r.rows[0].guid)
        assertEquals("勉強 [べんきょう]", r.rows[0].fields[0])
        assertEquals("学习\n毎日日本語を勉強します。\n备注<含标签>", r.rows[0].fields[1])
        assertEquals(listOf("n2", "verb"), r.rows[0].tags)
        assertEquals("引用\"号\"", r.rows[1].fields[0])
        assertEquals("多行\n释义", r.rows[1].fields[1])
        assertEquals(2, r.rows[1].fields.size)
    }

    @Test
    fun `five field export round trips`() {
        val text = AnkiTextCodec.exportFiveFields("词书A", notes)
        assertTrue(text.contains("#notetype:kira词卡\n"))
        assertTrue(text.contains("#tags column:7\n"))
        val r = AnkiTextCodec.parse(text)
        assertEquals(listOf("勉強", "べんきょう", "学习", "毎日日本語を勉強します。", "备注<含标签>"), r.rows[0].fields)
        assertEquals(listOf("引用\"号\"", "", "多行\n释义", "", ""), r.rows[1].fields)
        assertEquals("g2", r.rows[1].guid)
    }
}
