package dev.planetarium.sky.plugin.vocab.session

import dev.planetarium.sky.plugin.vocab.fsrs.FsrsRating
import dev.planetarium.sky.plugin.vocab.session.ReviewGestures.Action
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReviewGesturesTest {

    private val t = 100f

    @Test
    fun `short drags do nothing and the dominant axis wins`() {
        assertNull(ReviewGestures.onSwipe(50f, 10f, t, answerShown = true, practice = false))
        assertNull(ReviewGestures.onSwipe(-99f, 0f, t, answerShown = false, practice = false))
        // 水平更大 → 按水平算，即使竖直也过阈值
        assertEquals(Action.Grade(FsrsRating.GOOD), ReviewGestures.onSwipe(200f, -150f, t, answerShown = true, practice = false))
        assertEquals(Action.Grade(FsrsRating.EASY), ReviewGestures.onSwipe(100f, -150f, t, answerShown = true, practice = false))
    }

    @Test
    fun `front side any swipe or tap shows the answer`() {
        assertEquals(Action.ShowAnswer, ReviewGestures.onSwipe(-120f, 0f, t, answerShown = false, practice = false))
        assertEquals(Action.ShowAnswer, ReviewGestures.onSwipe(0f, 120f, t, answerShown = false, practice = true))
        assertEquals(Action.ShowAnswer, ReviewGestures.onTap(answerShown = false))
        assertNull(ReviewGestures.onTap(answerShown = true))
    }

    @Test
    fun `back side maps four directions and practice only accepts left and right`() {
        assertEquals(Action.Grade(FsrsRating.AGAIN), ReviewGestures.onSwipe(-120f, 5f, t, true, false))
        assertEquals(Action.Grade(FsrsRating.GOOD), ReviewGestures.onSwipe(120f, 5f, t, true, false))
        assertEquals(Action.Grade(FsrsRating.EASY), ReviewGestures.onSwipe(5f, -120f, t, true, false))
        assertEquals(Action.Grade(FsrsRating.HARD), ReviewGestures.onSwipe(5f, 120f, t, true, false))
        assertEquals(Action.Grade(FsrsRating.AGAIN), ReviewGestures.onSwipe(-120f, 5f, t, true, true))
        assertEquals(Action.Grade(FsrsRating.GOOD), ReviewGestures.onSwipe(120f, 5f, t, true, true))
        assertNull(ReviewGestures.onSwipe(5f, -120f, t, true, true))
        assertNull(ReviewGestures.onSwipe(5f, 120f, t, true, true))
    }

    @Test
    fun `volume keys flip then grade`() {
        assertEquals(Action.ShowAnswer, ReviewGestures.onVolumeKey(volumeUp = true, answerShown = false))
        assertEquals(Action.ShowAnswer, ReviewGestures.onVolumeKey(volumeUp = false, answerShown = false))
        assertEquals(Action.Grade(FsrsRating.GOOD), ReviewGestures.onVolumeKey(volumeUp = true, answerShown = true))
        assertEquals(Action.Grade(FsrsRating.AGAIN), ReviewGestures.onVolumeKey(volumeUp = false, answerShown = true))
        assert(ReviewGestures.swipeHint(true).contains("不认识") && ReviewGestures.swipeHint(false).contains("困难"))
    }
}
