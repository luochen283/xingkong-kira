package dev.planetarium.sky.plugin.vocab.session

import dev.planetarium.sky.plugin.vocab.fsrs.FsrsCard
import dev.planetarium.sky.plugin.vocab.fsrs.FsrsConfig
import dev.planetarium.sky.plugin.vocab.fsrs.FsrsRating
import dev.planetarium.sky.plugin.vocab.fsrs.FsrsScheduler
import dev.planetarium.sky.plugin.vocab.fsrs.FsrsState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 自定义学习（第 5.6 节）的纯逻辑部分：提前复习的到期窗口、不看到期的队列、抽查模式的会话规则与持久化。 */
class CustomStudyEngineTest {
    private val scheduler = FsrsScheduler(FsrsConfig(enableFuzz = false))
    private val day = DayIndex.DAY_MS
    private val now = 1_768_100_000_000L
    private val today = DayIndex.of(now, 4, 0L)

    private fun review(id: Long, dueOffsetMs: Long, queue: CardQueue = CardQueue.REVIEW) =
        ReviewCandidate(id, queue, FsrsCard(FsrsState.REVIEW, null, 10.0, 5.0, now + dueOffsetMs, now - 10 * day), manualOrder = id)

    private fun build(c: List<ReviewCandidate>, aheadDays: Int) =
        ReviewQueueBuilder.build(c, now, today, 4, 0L, ReviewOrder.DUE_FIRST, null, scheduler, aheadDays = aheadDays)

    @Test
    fun `aheadDays widens the due window`() {
        val c = listOf(review(1, 0), review(2, 1 * day), review(3, 3 * day), review(4, 10 * day))
        assertEquals(listOf(1L), build(c, 0).reviewCardIds)
        assertEquals(listOf(1L, 2L), build(c, 1).reviewCardIds)
        assertEquals(listOf(1L, 2L, 3L), build(c, 5).reviewCardIds)
        assertEquals(listOf(1L, 2L, 3L, 4L), build(c, 30).reviewCardIds)
        assertEquals(listOf(1L), build(c, -5).reviewCardIds)
    }

    @Test
    fun `buildAll ignores due dates and can include new cards with a limit`() {
        val c = listOf(
            review(1, 10 * day),
            review(2, 20 * day),
            ReviewCandidate(3, CardQueue.NEW, FsrsCard.newCard(now)),
            review(4, 0, CardQueue.SUSPENDED),
        )
        val all = ReviewQueueBuilder.buildAll(c, now, ReviewOrder.DUE_FIRST, scheduler)
        assertEquals(listOf(1L, 2L), all.reviewCardIds)
        val withNew = ReviewQueueBuilder.buildAll(c, now, ReviewOrder.DUE_FIRST, scheduler, allowNew = true)
        assertEquals(listOf(3L, 1L, 2L), withNew.reviewCardIds)
        val limited = ReviewQueueBuilder.buildAll(c, now, ReviewOrder.RANDOM, scheduler, seed = 7, allowNew = true, limit = 2)
        assertEquals(2, limited.reviewCardIds.size)
        assertTrue(limited.steppingCardIds.isEmpty())
        assertEquals(0, limited.truncated)
        assertTrue(ReviewQueueBuilder.buildAll(c, now, ReviewOrder.DUE_FIRST, scheduler, limit = 0).isEmpty)
    }

    @Test
    fun `practice mode requeues again cards never steps and keeps mode across json`() {
        var s = ReviewSessionEngine.start(1L, 0L, listOf(1L, 2L, 3L), mode = ReviewMode.PRACTICE, modeParam = 3)
        assertTrue(s.isPractice)
        assertEquals(1L, s.currentCardId)
        // 抽查里 stillStepping 被忽略：答错的卡直接排到队尾
        s = ReviewSessionEngine.afterGrade(s, 1L, FsrsRating.AGAIN, newDueMs = 999L, stillStepping = true, nowMs = 1L)
        assertEquals(2L, s.currentCardId)
        assertEquals(listOf(3L, 1L), s.queue)
        assertTrue(s.pending.isEmpty())
        s = ReviewSessionEngine.afterGrade(s, 2L, FsrsRating.GOOD, 0L, false, 2L)
        s = ReviewSessionEngine.afterGrade(s, 3L, FsrsRating.GOOD, 0L, false, 3L)
        assertEquals(1L, s.currentCardId)
        s = ReviewSessionEngine.afterGrade(s, 1L, FsrsRating.GOOD, 0L, false, 4L)
        assertTrue(s.finished)
        assertEquals(4, s.gradedCount)
        assertEquals(3, s.distinctGradedCount)
        assertEquals(1, s.againCount)

        val back = ReviewSessionEngine.fromJson(ReviewSessionEngine.toJson(s))
        assertEquals(s, back)
        assertEquals(ReviewMode.PRACTICE, back.mode)
        assertEquals(3, back.modeParam)

        // 旧版检查点没有 mode 字段 → 普通复习
        val legacy = ReviewSessionEngine.fromJson(
            """{"v":1,"deckId":null,"startedMs":0,"queue":[5],"pending":[],"currentCardId":5,"answerShown":false,"history":[],"truncated":0,"finished":false}""",
        )
        assertEquals(ReviewMode.NORMAL, legacy.mode)
        assertFalse(legacy.isPractice)

        // 普通模式下 AGAIN 仍走阶梯
        var n = ReviewSessionEngine.start(1L, 0L, listOf(1L, 2L))
        n = ReviewSessionEngine.afterGrade(n, 1L, FsrsRating.AGAIN, newDueMs = 600_000L, stillStepping = true, nowMs = 1L)
        assertEquals(listOf(PendingCard(1L, 600_000L)), n.pending)
        assertEquals(emptyList<Long>(), n.queue)
    }
}
