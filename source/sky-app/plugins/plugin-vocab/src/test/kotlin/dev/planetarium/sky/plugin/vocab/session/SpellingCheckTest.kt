package dev.planetarium.sky.plugin.vocab.session

import dev.planetarium.sky.plugin.vocab.session.SpellingCheck.Kind
import dev.planetarium.sky.plugin.vocab.session.SpellingCheck.Segment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpellingCheckTest {

    @Test
    fun `case and surrounding whitespace do not matter but accents do`() {
        assertTrue(SpellingCheck.isCorrect("Serendipity", " serendipity "))
        assertTrue(SpellingCheck.isCorrect("ice  cream", "Ice Cream"))
        assertFalse(SpellingCheck.isCorrect("café", "cafe"))
        val ok = SpellingCheck.compare("Apple", "apple")
        assertTrue(ok.correct)
        assertEquals(listOf(Segment("Apple", Kind.OK)), ok.segments)
        assertTrue(SpellingCheck.compare("", "").correct)
        assertTrue(SpellingCheck.compare("", "").segments.isEmpty())
    }

    @Test
    fun `missing and extra characters are aligned and merged into runs`() {
        val r = SpellingCheck.compare("necessary", "neccesary")
        assertFalse(r.correct)
        // 对齐后拼起来的 OK + MISSING 段 = 正确答案；EXTRA 段 = 多打的
        assertEquals("necessary", r.segments.filter { it.kind != Kind.EXTRA }.joinToString("") { it.text })
        assertEquals("c", r.segments.filter { it.kind == Kind.EXTRA }.joinToString("") { it.text })
        assertEquals("s", r.segments.filter { it.kind == Kind.MISSING }.joinToString("") { it.text })
        assertTrue(r.segments.zipWithNext().none { (x, y) -> x.kind == y.kind })

        val empty = SpellingCheck.compare("word", "")
        assertEquals(listOf(Segment("word", Kind.MISSING)), empty.segments)
        val extra = SpellingCheck.compare("cat", "cats")
        assertEquals(listOf(Segment("cat", Kind.OK), Segment("s", Kind.EXTRA)), extra.segments)
        val wrong = SpellingCheck.compare("abc", "xyz")
        assertEquals("abc", wrong.segments.filter { it.kind == Kind.MISSING }.joinToString("") { it.text })
        assertEquals("xyz", wrong.segments.filter { it.kind == Kind.EXTRA }.joinToString("") { it.text })
    }

    @Test
    fun `very long input is bounded`() {
        val long = "a".repeat(5_000)
        val r = SpellingCheck.compare("a".repeat(10), long)
        assertFalse(r.correct)
        assertTrue(r.segments.sumOf { it.text.length } <= 2 * SpellingCheck.MAX_COMPARE_CHARS)
    }

    @Test
    fun `examples get the word blanked out`() {
        assertEquals("I like ＿＿ very much.", SpellingCheck.blankOut("I like apples very much.", "apples"))
        assertEquals("An ＿＿ a day; ＿＿ pie.", SpellingCheck.blankOut("An apple a day; Apple pie.", "apple"))
        // 整词匹配不到时退回子串
        assertEquals("un＿＿able", SpellingCheck.blankOut("unbreakable", "break"))
        // 太短的词不挖，避免把句子挖烂
        assertEquals("a cat", SpellingCheck.blankOut("a cat", "a"))
        assertEquals("", SpellingCheck.blankOut("", "word"))
    }
}
