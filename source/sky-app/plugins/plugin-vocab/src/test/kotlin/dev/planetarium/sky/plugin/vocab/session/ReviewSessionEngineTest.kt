package dev.planetarium.sky.plugin.vocab.session

import dev.planetarium.sky.plugin.vocab.fsrs.FsrsRating
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReviewSessionEngineTest {

    private val t0 = 1_700_000_000_000L

    @Test
    fun `start picks first card and finishes when queue drains`() {
        var s = ReviewSessionEngine.start(deckId = 7L, startedMs = t0, queue = listOf(1L, 2L, 2L, 3L), truncated = 5)
        assertEquals(1L, s.currentCardId)
        assertEquals(listOf(2L, 3L), s.queue)
        assertEquals(3, s.remaining)
        assertEquals(5, s.truncated)
        s = ReviewSessionEngine.afterGrade(s, 1L, FsrsRating.GOOD, t0 + 86_400_000L, stillStepping = false, nowMs = t0)
        s = ReviewSessionEngine.afterGrade(s, 2L, FsrsRating.EASY, t0 + 86_400_000L, stillStepping = false, nowMs = t0)
        s = ReviewSessionEngine.afterGrade(s, 3L, FsrsRating.HARD, t0 + 86_400_000L, stillStepping = false, nowMs = t0)
        assertTrue(s.finished)
        assertNull(s.currentCardId)
        assertEquals(3, s.gradedCount)
        assertEquals(0, s.againCount)
    }

    @Test
    fun `again card re-enters when due or when queue is empty`() {
        var s = ReviewSessionEngine.start(null, t0, listOf(1L, 2L))
        s = ReviewSessionEngine.afterGrade(s, 1L, FsrsRating.AGAIN, t0 + 600_000L, stillStepping = true, nowMs = t0)
        assertEquals(2L, s.currentCardId)
        assertEquals(1, s.pending.size)
        // 2 评分后主队列空 → 提前展示 pending 的 1（尚未到期）
        s = ReviewSessionEngine.afterGrade(s, 2L, FsrsRating.GOOD, t0 + 86_400_000L, stillStepping = false, nowMs = t0 + 1_000L)
        assertEquals(1L, s.currentCardId)
        assertFalse(s.finished)
        assertEquals(1, s.againCount)
        // 到期的 pending 优先于主队列
        var s2 = ReviewSessionEngine.start(null, t0, listOf(1L, 2L, 3L))
        s2 = ReviewSessionEngine.afterGrade(s2, 1L, FsrsRating.AGAIN, t0 + 60_000L, stillStepping = true, nowMs = t0)
        s2 = ReviewSessionEngine.afterGrade(s2, 2L, FsrsRating.GOOD, t0 + 86_400_000L, stillStepping = false, nowMs = t0 + 61_000L)
        assertEquals(1L, s2.currentCardId)
        assertEquals(listOf(3L), s2.queue)
    }

    @Test
    fun `undo restores previous card and counts`() {
        var s = ReviewSessionEngine.start(null, t0, listOf(1L, 2L, 3L))
        s = ReviewSessionEngine.showAnswer(s)
        s = ReviewSessionEngine.afterGrade(s, 1L, FsrsRating.AGAIN, t0 + 600_000L, stillStepping = true, nowMs = t0, durationMs = 3000L)
        assertEquals(2L, s.currentCardId)
        val undone = ReviewSessionEngine.undo(s)!!
        assertEquals(1L, undone.currentCardId)
        assertEquals(listOf(2L, 3L), undone.queue)
        assertTrue(undone.pending.isEmpty())
        assertEquals(0, undone.gradedCount)
        assertEquals(0, undone.againCount)
        assertFalse(undone.answerShown)
        assertNull(ReviewSessionEngine.undo(undone))
    }

    @Test
    fun `drop current and finish`() {
        var s = ReviewSessionEngine.start(null, t0, listOf(1L, 2L))
        s = ReviewSessionEngine.dropCurrent(s, t0)
        assertEquals(2L, s.currentCardId)
        s = ReviewSessionEngine.finish(s)
        assertTrue(s.finished)
        assertEquals(0, s.remaining)
    }

    @Test
    fun `json roundtrip keeps everything`() {
        var s = ReviewSessionEngine.start(3L, t0, listOf(10L, 20L, 30L), truncated = 2)
        s = ReviewSessionEngine.showAnswer(s)
        s = ReviewSessionEngine.afterGrade(s, 10L, FsrsRating.AGAIN, t0 + 600_000L, stillStepping = true, nowMs = t0, durationMs = 1234L)
        s = ReviewSessionEngine.showAnswer(s)
        val json = ReviewSessionEngine.toJson(s)
        val back = ReviewSessionEngine.fromJson(json)
        assertEquals(s, back)
        assertEquals(json, ReviewSessionEngine.toJson(back))
    }
}
