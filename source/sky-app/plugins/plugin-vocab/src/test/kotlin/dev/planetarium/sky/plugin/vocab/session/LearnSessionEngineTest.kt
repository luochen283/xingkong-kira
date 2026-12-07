package dev.planetarium.sky.plugin.vocab.session

import dev.planetarium.sky.plugin.vocab.fsrs.FsrsRating
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LearnSessionEngineTest {

    private fun walkCards(state: LearnSessionState): LearnTransition {
        var s = state
        var last: LearnTransition? = null
        while (s.phase == LearnPhase.CARDS) {
            last = LearnSessionEngine.next(s)
            s = last.state
        }
        return last ?: LearnTransition(s)
    }

    @Test
    fun `happy path graduates every card as Good after one list pass`() {
        var s = LearnSessionEngine.start(cardIds = (1L..10L).toList(), batchSize = 4, seed = 7)
        assertEquals(3, s.batchCount)
        assertEquals(listOf(1L, 2L, 3L, 4L), s.currentBatch)
        assertEquals(1L, s.currentCardId)

        val allGraduations = mutableListOf<Graduation>()
        while (!s.isFinished) {
            val afterCards = walkCards(s)
            allGraduations += afterCards.graduations
            s = afterCards.state
            assertEquals(LearnPhase.LIST, s.phase)
            s = LearnSessionEngine.markAllKnown(s)
            val afterList = LearnSessionEngine.finishList(s)
            allGraduations += afterList.graduations
            s = afterList.state
        }
        assertEquals(10, allGraduations.size)
        assertTrue(allGraduations.all { it.rating == FsrsRating.GOOD && it.attempts == 0 && !it.forced })
        assertEquals(10, s.graduatedCount)
        assertEquals(0, s.remainingCount)
    }

    @Test
    fun `failed cards form a retry batch inserted right after the current batch and get Hard`() {
        var s = LearnSessionEngine.start(cardIds = listOf(1, 2, 3, 4, 5, 6), batchSize = 3, shuffleList = false)
        s = walkCards(s).state
        s = LearnSessionEngine.answerList(s, 1, known = true)
        s = LearnSessionEngine.answerList(s, 2, known = false)
        assertFalse(s.allListAnswered)
        s = LearnSessionEngine.answerList(s, 3, known = false)
        val t = LearnSessionEngine.finishList(s)
        assertEquals(listOf(1L), t.graduations.map { it.cardId })
        assertEquals(FsrsRating.GOOD, t.graduations.single().rating)
        s = t.state
        // retry batch [2,3] comes before [4,5,6]
        assertEquals(listOf(listOf(1L, 2L, 3L), listOf(2L, 3L), listOf(4L, 5L, 6L)), s.batches)
        assertEquals(LearnPhase.CARDS, s.phase)
        assertEquals(listOf(2L, 3L), s.currentBatch)
        assertEquals(mapOf(2L to 1, 3L to 1), s.attempts)
        assertEquals(6, s.totalCards)

        s = walkCards(s).state
        s = LearnSessionEngine.markAllKnown(s)
        val t2 = LearnSessionEngine.finishList(s)
        assertEquals(setOf(2L, 3L), t2.graduations.map { it.cardId }.toSet())
        assertTrue(t2.graduations.all { it.rating == FsrsRating.HARD && it.attempts == 1 })
        assertEquals(listOf(4L, 5L, 6L), t2.state.currentBatch)
    }

    @Test
    fun `cards failing more than maxRetryRounds are force graduated with Again`() {
        var s = LearnSessionEngine.start(cardIds = listOf(1, 2), batchSize = 2, maxRetryRounds = 2, shuffleList = false)
        val forced = mutableListOf<Graduation>()
        var rounds = 0
        while (!s.isFinished) {
            s = walkCards(s).state
            s = LearnSessionEngine.answerList(s, 1, known = false)
            if (2L in s.listItems) s = LearnSessionEngine.answerList(s, 2, known = rounds >= 1)
            val t = LearnSessionEngine.finishList(s)
            forced += t.graduations
            s = t.state
            rounds++
            assertTrue("runaway loop", rounds < 10)
        }
        val one = forced.single { it.cardId == 1L }
        assertEquals(FsrsRating.AGAIN, one.rating)
        assertTrue(one.forced)
        assertEquals(3, one.attempts) // failed in round 0,1,2 -> attempts 3 > maxRetryRounds 2
        val two = forced.single { it.cardId == 2L }
        assertEquals(FsrsRating.HARD, two.rating)
        assertEquals(1, two.attempts)
        assertEquals(3, rounds)
    }

    @Test
    fun `easy marked cards skip the list test and graduate as Easy`() {
        var s = LearnSessionEngine.start(cardIds = listOf(1, 2, 3), batchSize = 3, shuffleList = false)
        s = LearnSessionEngine.toggleEasy(s, 2)
        s = LearnSessionEngine.toggleEasy(s, 3)
        s = LearnSessionEngine.toggleEasy(s, 3) // toggle back
        val t = walkCards(s)
        assertEquals(listOf(2L), t.graduations.map { it.cardId })
        assertEquals(FsrsRating.EASY, t.graduations.single().rating)
        assertTrue(t.graduations.single().markedEasy)
        assertEquals(listOf(1L, 3L), t.state.listItems)
    }

    @Test
    fun `all easy batch skips straight to the next batch`() {
        var s = LearnSessionEngine.start(cardIds = listOf(1, 2), batchSize = 1, shuffleList = false)
        s = LearnSessionEngine.toggleEasy(s, 1)
        val t = LearnSessionEngine.finishCards(s)
        assertEquals(1, t.graduations.size)
        assertEquals(LearnPhase.CARDS, t.state.phase)
        assertEquals(listOf(2L), t.state.currentBatch)
    }

    @Test
    fun `removing cards adjusts the cursor and skips empty batches`() {
        var s = LearnSessionEngine.start(cardIds = listOf(1, 2, 3, 4), batchSize = 2, shuffleList = false)
        s = LearnSessionEngine.next(s).state
        assertEquals(2L, s.currentCardId)
        s = LearnSessionEngine.removeCard(s, 2).state
        assertEquals(1L, s.currentCardId)
        assertEquals(listOf(1L), s.currentBatch)
        s = LearnSessionEngine.removeCard(s, 1).state
        assertEquals(LearnPhase.CARDS, s.phase)
        assertEquals(listOf(3L, 4L), s.currentBatch)
        assertEquals(2, s.totalCards)
        s = walkCards(s).state
        s = LearnSessionEngine.removeCard(s, 3).state
        assertEquals(listOf(4L), s.listItems)
        s = LearnSessionEngine.removeCard(s, 4).state
        assertTrue(s.isFinished)
    }

    @Test
    fun `previous never goes below zero and next on last card enters list phase`() {
        var s = LearnSessionEngine.start(cardIds = listOf(1, 2), batchSize = 2)
        s = LearnSessionEngine.previous(s)
        assertEquals(0, s.cardIndex)
        s = LearnSessionEngine.next(s).state
        assertTrue(s.isLastCardOfBatch)
        s = LearnSessionEngine.next(s).state
        assertEquals(LearnPhase.LIST, s.phase)
    }

    @Test
    fun `list order is shuffled deterministically by seed and batch`() {
        val a = LearnSessionEngine.start(cardIds = (1L..8L).toList(), batchSize = 8, seed = 42, shuffleList = true)
        val b = LearnSessionEngine.start(cardIds = (1L..8L).toList(), batchSize = 8, seed = 42, shuffleList = true)
        assertEquals(a.listItems, b.listItems)
        assertEquals((1L..8L).toSet(), a.listItems.toSet())
        val c = LearnSessionEngine.setShuffleList(a, false)
        assertEquals((1L..8L).toList(), c.listItems)
    }

    @Test
    fun `json checkpoint round trips mid session`() {
        var s = LearnSessionEngine.start(cardIds = listOf(10, 20, 30, 40, 50), batchSize = 3, maskMode = MaskMode.WORD_ONLY, listColumns = setOf(ListColumn.WORD, ListColumn.READING), seed = 99)
        s = LearnSessionEngine.toggleEasy(s, 20)
        s = walkCards(s).state
        s = LearnSessionEngine.answerList(s, 10, known = false)
        s = LearnSessionEngine.answerList(s, 30, known = true)
        s = LearnSessionEngine.finishList(s).state
        s = LearnSessionEngine.removeCard(s, 40).state
        val json = LearnSessionEngine.toJson(s)
        val restored = LearnSessionEngine.fromJson(json)
        assertEquals(s, restored)
        assertEquals(json, LearnSessionEngine.toJson(restored))
        assertEquals(MaskMode.WORD_ONLY, restored.maskMode)
        assertEquals(setOf(ListColumn.WORD, ListColumn.READING), restored.listColumns)
        assertEquals(mapOf(10L to 1), restored.attempts)
        assertEquals(setOf(20L, 30L), restored.graduated.keys)
    }

    @Test
    fun `mask modes hide the expected fields`() {
        assertTrue(MaskMode.ALL.hides(CardField.EXAMPLE))
        assertTrue(MaskMode.MEANING_ONLY.hides(CardField.EXAMPLE))
        assertFalse(MaskMode.MEANING_ONLY.hides(CardField.WORD))
        assertTrue(MaskMode.WORD_ONLY.hides(CardField.WORD))
        assertFalse(MaskMode.NONE.hides(CardField.MEANING))
        assertTrue(MaskMode.READING_ONLY.hides(CardField.READING))
    }

    @Test
    fun `invalid operations are rejected`() {
        val s = LearnSessionEngine.start(cardIds = listOf(1, 2), batchSize = 2)
        assertTrue(runCatching { LearnSessionEngine.answerList(s, 1, true) }.isFailure)
        assertTrue(runCatching { LearnSessionEngine.finishList(s) }.isFailure)
        assertTrue(runCatching { LearnSessionEngine.start(emptyList(), 5) }.isFailure)
        assertTrue(runCatching { LearnSessionEngine.start(listOf(1), 0) }.isFailure)
        assertTrue(runCatching { LearnSessionEngine.setListColumns(s, emptySet()) }.isFailure)
        assertNull(LearnSessionEngine.start(listOf(1), 1).let { LearnSessionEngine.removeCard(it, 1).state.currentCardId })
    }

    @Test
    fun `ordering modes are deterministic`() {
        val c = listOf(
            LearnCandidate(1, "banana", createdAtMs = 300, manualOrder = 2, starred = false, tags = "fruit"),
            LearnCandidate(2, "Apple", createdAtMs = 100, manualOrder = 3, starred = true, tags = "fruit red"),
            LearnCandidate(3, "cherry", createdAtMs = 200, manualOrder = 1, starred = false, tags = "berry"),
        )
        assertEquals(listOf(3L, 1L, 2L), LearnOrdering.order(c, LearnOrder.DECK_ORDER).map { it.cardId })
        assertEquals(listOf(2L, 1L, 3L), LearnOrdering.order(c, LearnOrder.ALPHABETICAL).map { it.cardId })
        assertEquals(listOf(1L, 3L, 2L), LearnOrdering.order(c, LearnOrder.NEWEST_FIRST).map { it.cardId })
        assertEquals(listOf(2L, 3L, 1L), LearnOrdering.order(c, LearnOrder.OLDEST_FIRST).map { it.cardId })
        assertEquals(listOf(2L, 3L, 1L), LearnOrdering.order(c, LearnOrder.STARRED_FIRST).map { it.cardId })
        assertEquals(listOf(3L, 1L, 2L), LearnOrdering.order(c, LearnOrder.BY_TAG).map { it.cardId })
        assertEquals(LearnOrdering.order(c, LearnOrder.RANDOM, 5), LearnOrdering.order(c, LearnOrder.RANDOM, 5))
        assertEquals(listOf(3L, 1L), LearnOrdering.pick(c, LearnOrder.DECK_ORDER, 2))
    }
}
