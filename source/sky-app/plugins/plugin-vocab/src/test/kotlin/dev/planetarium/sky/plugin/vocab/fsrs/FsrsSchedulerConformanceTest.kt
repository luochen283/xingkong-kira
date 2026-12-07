package dev.planetarium.sky.plugin.vocab.fsrs

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 用参考实现 py-fsrs 生成的向量（FsrsConformanceVectors，由 research/gen_fsrs_vectors.py 生成）逐步回放。
 * 任何一步的状态、阶梯步数、稳定性、难度、间隔、到期时间不一致都会失败。
 */
class FsrsSchedulerConformanceTest {

    private fun schedulerFor(sc: FsrsConformanceVectors.Scenario): FsrsScheduler = FsrsScheduler(
        FsrsConfig(
            parameters = FsrsParameters.of(sc.parameters),
            desiredRetention = sc.desiredRetention,
            learningStepsSeconds = sc.learningStepsSeconds,
            relearningStepsSeconds = sc.relearningStepsSeconds,
            maximumIntervalDays = sc.maximumInterval,
            enableFuzz = false,
        ),
    )

    @Test
    fun `replays every py-fsrs scenario step by step`() {
        var checked = 0
        for (sc in FsrsConformanceVectors.scenarios) {
            val scheduler = schedulerFor(sc)
            var card = FsrsCard.newCard(FsrsConformanceVectors.BASE_TIME_MS)
            for (st in sc.steps) {
                val label = "${sc.name} / step ${checked} rating=${st.rating}"
                assertEquals(label, st.stateBefore, card.state.name)
                if (st.retrievabilityBefore != null) {
                    assertEquals(label, st.retrievabilityBefore, scheduler.retrievability(card, st.reviewTimeMs), 1e-9)
                }
                val result = scheduler.review(card, FsrsRating.valueOf(st.rating.uppercase()), st.reviewTimeMs)
                card = result.card
                assertEquals(label, st.stateAfter, card.state.name)
                assertEquals(label, st.stepAfter, card.step)
                assertNotNull(label, card.stability)
                assertNotNull(label, card.difficulty)
                assertEquals(label, st.stability, card.stability!!, 1e-4)
                assertEquals(label, st.difficulty, card.difficulty!!, 1e-4)
                assertEquals(label, st.intervalMs, result.intervalMs)
                assertEquals(label, st.dueMs, card.dueEpochMs)
                assertEquals(label, st.reviewTimeMs, card.lastReviewEpochMs)
                checked++
            }
        }
        assertTrue("expected a meaningful number of vector steps, got $checked", checked >= 60)
    }

    @Test
    fun `canonical interval history matches the published ts-fsrs and py-fsrs vector`() {
        val sc = FsrsConformanceVectors.scenarios.first { it.name.startsWith("canonical") }
        val scheduler = schedulerFor(sc)
        var card = FsrsCard.newCard(FsrsConformanceVectors.BASE_TIME_MS)
        val history = mutableListOf<Int>()
        var now = FsrsConformanceVectors.BASE_TIME_MS
        for (st in sc.steps) {
            val result = scheduler.review(card, FsrsRating.valueOf(st.rating.uppercase()), now)
            card = result.card
            history += (result.intervalMs / FsrsScheduler.DAY_MS).toInt()
            now = card.dueEpochMs
        }
        assertEquals(listOf(0, 2, 11, 46, 163, 498, 0, 0, 2, 4, 7, 12, 21), history)
    }

    @Test
    fun `fuzz bounds match py-fsrs for random extremes`() {
        val config = FsrsConfig(enableFuzz = true)
        val lowest = FsrsScheduler(config, random = { 0.0 })
        val highest = FsrsScheduler(config, random = { 0.999999999 })
        for (fb in FsrsConformanceVectors.fuzzBounds) {
            assertEquals("min for ${fb.intervalDays}d", fb.minDays, lowest.fuzzIntervalDays(fb.intervalDays))
            assertEquals("max for ${fb.intervalDays}d", fb.maxDays, highest.fuzzIntervalDays(fb.intervalDays))
        }
    }

    @Test
    fun `fuzz only applies to graduated review intervals and never exceeds maximum interval`() {
        val config = FsrsConfig(enableFuzz = true, maximumIntervalDays = 10)
        val scheduler = FsrsScheduler(config, random = { 0.999999999 })
        var card = FsrsCard.newCard(0L)
        // first Good keeps the card in LEARNING (10 minute step): no fuzz
        var result = scheduler.review(card, FsrsRating.GOOD, 0L)
        assertEquals(600_000L, result.intervalMs)
        card = result.card
        repeat(6) {
            result = scheduler.review(card, FsrsRating.EASY, card.dueEpochMs)
            card = result.card
            assertEquals(FsrsState.REVIEW, card.state)
            assertTrue(result.intervalMs <= 10L * FsrsScheduler.DAY_MS)
            assertTrue(result.intervalMs >= FsrsScheduler.DAY_MS)
        }
    }

    @Test
    fun `preview intervals are ordered Again lt Hard lt Good lt Easy for a mature card`() {
        val scheduler = FsrsScheduler(FsrsConfig())
        var card = FsrsCard.newCard(0L)
        repeat(5) { card = scheduler.review(card, FsrsRating.GOOD, card.dueEpochMs).card }
        val preview = scheduler.previewIntervals(card, card.dueEpochMs)
        val again = preview.getValue(FsrsRating.AGAIN)
        val hard = preview.getValue(FsrsRating.HARD)
        val good = preview.getValue(FsrsRating.GOOD)
        val easy = preview.getValue(FsrsRating.EASY)
        assertEquals(600_000L, again) // relearning step 10 min
        assertTrue("hard=$hard good=$good", hard < good)
        assertTrue("good=$good easy=$easy", good < easy)
    }

    @Test
    fun `new card retrievability is zero and review log encodes optimizer state`() {
        val scheduler = FsrsScheduler(FsrsConfig(enableFuzz = false))
        val card = FsrsCard.newCard(1_000L)
        assertEquals(0.0, scheduler.retrievability(card, 5_000L), 0.0)
        val first = scheduler.review(card, FsrsRating.GOOD, 1_000L)
        assertEquals(0, first.log.optimizerState)
        val second = scheduler.review(first.card, FsrsRating.GOOD, first.card.dueEpochMs)
        assertEquals(1, second.log.optimizerState)
        assertEquals(FsrsState.REVIEW, second.card.state)
        assertNull(second.card.step)
        val third = scheduler.review(second.card, FsrsRating.AGAIN, second.card.dueEpochMs)
        assertEquals(2, third.log.optimizerState)
        assertEquals(FsrsState.RELEARNING, third.card.state)
        val fourth = scheduler.review(third.card, FsrsRating.GOOD, third.card.dueEpochMs)
        assertEquals(3, fourth.log.optimizerState)
    }

    @Test
    fun `parameters are validated and anki strings are parsed including 19 parameter fsrs5 sets`() {
        val anki = "0.212, 1.2931, 2.3065, 8.2956, 6.4133, 0.8334, 3.0194, 0.001, 1.8722, 0.1666, 0.796, " +
            "1.4835, 0.0614, 0.2629, 1.6483, 0.6014, 1.8729, 0.5425, 0.0912, 0.0658, 0.1542"
        assertEquals(FsrsParameters.DEFAULT, FsrsParameters.parse(anki))
        assertEquals(FsrsParameters.DEFAULT, FsrsParameters.parse("[$anki]"))
        val fsrs5 = FsrsParameters.parse(anki.split(", ").take(19).joinToString(", "))
        assertNotNull(fsrs5)
        assertEquals(0.0, fsrs5!![19], 0.0)
        assertEquals(0.5, fsrs5[20], 0.0)
        assertNull(FsrsParameters.parse("1, 2, 3"))
        assertNull(FsrsParameters.parse("abc"))
        val tooLow = FsrsParameters.DEFAULT.values.toMutableList().also { it[20] = 0.05 }
        val error = runCatching { FsrsParameters.of(tooLow) }.exceptionOrNull()
        assertTrue(error is IllegalArgumentException)
        assertTrue(error!!.message!!.contains("w20"))
        assertEquals(anki, FsrsParameters.DEFAULT.toAnkiString())
    }
}
