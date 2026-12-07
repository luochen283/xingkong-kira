package dev.planetarium.sky.plugin.vocab.session

import dev.planetarium.sky.plugin.vocab.fsrs.FsrsCard
import dev.planetarium.sky.plugin.vocab.fsrs.FsrsConfig
import dev.planetarium.sky.plugin.vocab.fsrs.FsrsScheduler
import dev.planetarium.sky.plugin.vocab.fsrs.FsrsState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReviewQueueBuilderTest {
    private val scheduler = FsrsScheduler(FsrsConfig(enableFuzz = false))
    private val day = DayIndex.DAY_MS
    private val now = 1_768_100_000_000L
    private val today = DayIndex.of(now, 4, 0L)

    private fun review(id: Long, dueOffsetMs: Long, stability: Double = 10.0, difficulty: Double = 5.0, lastReviewOffsetMs: Long = -10 * day, order: Long = id) =
        ReviewCandidate(id, CardQueue.REVIEW, FsrsCard(FsrsState.REVIEW, null, stability, difficulty, now + dueOffsetMs, now + lastReviewOffsetMs), manualOrder = order)

    @Test
    fun `stepping cards come first and only due reviews are included`() {
        val candidates = listOf(
            review(1, dueOffsetMs = -2 * day),
            review(2, dueOffsetMs = +3 * day), // not due
            review(3, dueOffsetMs = -1 * day),
            ReviewCandidate(4, CardQueue.RELEARNING, FsrsCard(FsrsState.RELEARNING, 0, 1.0, 7.0, now - 60_000L, now - 600_000L)),
            ReviewCandidate(5, CardQueue.LEARNING, FsrsCard(FsrsState.LEARNING, 1, 1.0, 5.0, now + 600_000L, now - 60_000L)), // step not yet due
            ReviewCandidate(6, CardQueue.SUSPENDED, FsrsCard(FsrsState.REVIEW, null, 1.0, 5.0, now - day, now - 5 * day)),
            ReviewCandidate(7, CardQueue.BURIED, FsrsCard(FsrsState.REVIEW, null, 1.0, 5.0, now - day, now - 5 * day), buriedUntilDay = today),
            ReviewCandidate(8, CardQueue.BURIED, FsrsCard(FsrsState.REVIEW, null, 1.0, 5.0, now - day, now - 5 * day), buriedUntilDay = today - 1),
            ReviewCandidate(9, CardQueue.NEW, FsrsCard.newCard(now - day)),
        )
        val result = ReviewQueueBuilder.build(candidates, now, today, 4, 0L, ReviewOrder.DUE_FIRST, null, scheduler)
        assertEquals(listOf(4L), result.steppingCardIds)
        // 3 与 8 同为一天前到期，按 cardId 决胜
        assertEquals(listOf(1L, 3L, 8L), result.reviewCardIds)
        assertEquals(0, result.truncated)
        assertEquals(listOf(4L, 1L, 3L, 8L), result.all)
    }

    @Test
    fun `daily limit truncates reviews but never stepping cards`() {
        val candidates = (1L..5L).map { review(it, dueOffsetMs = -it * day) } +
            ReviewCandidate(99, CardQueue.RELEARNING, FsrsCard(FsrsState.RELEARNING, 0, 1.0, 7.0, now - 1, now - 600_000L))
        val limited = ReviewQueueBuilder.build(candidates, now, today, 4, 0L, ReviewOrder.DUE_FIRST, 2, scheduler)
        assertEquals(listOf(99L), limited.steppingCardIds)
        assertEquals(listOf(5L, 4L), limited.reviewCardIds)
        assertEquals(3, limited.truncated)
        val none = ReviewQueueBuilder.build(candidates, now, today, 4, 0L, ReviewOrder.DUE_FIRST, 0, scheduler)
        assertEquals(listOf(99L), none.all)
        assertEquals(5, none.truncated)
    }

    @Test
    fun `ordering modes`() {
        val candidates = listOf(
            review(1, dueOffsetMs = -1 * day, stability = 50.0, difficulty = 3.0, lastReviewOffsetMs = -51 * day, order = 30),
            review(2, dueOffsetMs = -3 * day, stability = 2.0, difficulty = 9.0, lastReviewOffsetMs = -5 * day, order = 10),
            review(3, dueOffsetMs = -2 * day, stability = 20.0, difficulty = 6.0, lastReviewOffsetMs = -22 * day, order = 20),
        )
        fun ids(order: ReviewOrder) = ReviewQueueBuilder.build(candidates, now, today, 4, 0L, order, null, scheduler, seed = 3).reviewCardIds
        assertEquals(listOf(2L, 3L, 1L), ids(ReviewOrder.DUE_FIRST))
        assertEquals(listOf(2L, 3L, 1L), ids(ReviewOrder.RETRIEVABILITY_ASC)) // most overdue relative to stability first
        assertEquals(listOf(2L, 3L, 1L), ids(ReviewOrder.DIFFICULTY_DESC))
        assertEquals(listOf(2L, 3L, 1L), ids(ReviewOrder.DECK_ORDER))
        assertEquals(ids(ReviewOrder.RANDOM), ids(ReviewOrder.RANDOM))
        assertEquals(setOf(1L, 2L, 3L), ids(ReviewOrder.RANDOM).toSet())
    }

    @Test
    fun `due today means due day index not exact time`() {
        // card due later today (after now) must still be included
        val laterToday = DayIndex.nextCutoffEpochMs(now, 4, 0L) - 1
        val c = listOf(review(1, dueOffsetMs = laterToday - now), review(2, dueOffsetMs = laterToday - now + 1))
        val r = ReviewQueueBuilder.build(c, now, today, 4, 0L, ReviewOrder.DUE_FIRST, null, scheduler)
        assertEquals(listOf(1L), r.reviewCardIds)
    }

    @Test
    fun `interval formatting follows anki style`() {
        assertEquals("<1分", ReviewQueueBuilder.formatInterval(30_000L))
        assertEquals("10分", ReviewQueueBuilder.formatInterval(600_000L))
        assertEquals("2时", ReviewQueueBuilder.formatInterval(2 * DayIndex.HOUR_MS))
        assertEquals("1天", ReviewQueueBuilder.formatInterval(day))
        assertEquals("12天", ReviewQueueBuilder.formatInterval(12 * day))
        assertEquals("1.5月", ReviewQueueBuilder.formatInterval(45 * day))
        assertEquals("2月", ReviewQueueBuilder.formatInterval(60 * day))
        assertEquals("1.4年", ReviewQueueBuilder.formatInterval(498 * day))
        assertTrue(CardQueue.fromDb("relearning") == CardQueue.RELEARNING)
        assertEquals(CardQueue.REVIEW, CardQueue.forState(FsrsState.REVIEW))
    }
}
