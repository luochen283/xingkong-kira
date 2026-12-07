package dev.planetarium.sky.plugin.vocab.session

import org.junit.Assert.assertEquals
import org.junit.Test

class DayIndexTest {
    private val cst = 8 * DayIndex.HOUR_MS // UTC+8

    /** 2026-01-10 03:59 (UTC+8) 与 04:00 (UTC+8) 分属两天（日界 04:00）。 */
    @Test
    fun `cutoff hour splits days at local 4am`() {
        val localMidnight20260110Utc = 1768003200000L - cst // 2026-01-10T00:00+08:00
        val at0359 = localMidnight20260110Utc + 3 * DayIndex.HOUR_MS + 59 * 60_000L
        val at0400 = localMidnight20260110Utc + 4 * DayIndex.HOUR_MS
        assertEquals(DayIndex.of(at0359, 4, cst) + 1, DayIndex.of(at0400, 4, cst))
        assertEquals(DayIndex.of(at0359, 0, cst), DayIndex.of(at0400, 0, cst))
    }

    @Test
    fun `start of day and next cutoff are consistent`() {
        val now = 1_768_100_000_000L
        val day = DayIndex.of(now, 4, cst)
        val start = DayIndex.startEpochMs(day, 4, cst)
        assertEquals(day, DayIndex.of(start, 4, cst))
        assertEquals(day - 1, DayIndex.of(start - 1, 4, cst))
        val next = DayIndex.nextCutoffEpochMs(now, 4, cst)
        assertEquals(day + 1, DayIndex.of(next, 4, cst))
        assertEquals(day, DayIndex.of(next - 1, 4, cst))
    }

    @Test
    fun `next local hour rolls to tomorrow when already passed`() {
        val localMidnightUtc = 1768003200000L - cst
        val now = localMidnightUtc + 21 * DayIndex.HOUR_MS // 21:00 local
        val reminder = DayIndex.nextLocalHourEpochMs(now, 20, cst)
        assertEquals(localMidnightUtc + DayIndex.DAY_MS + 20 * DayIndex.HOUR_MS, reminder)
        val early = DayIndex.nextLocalHourEpochMs(localMidnightUtc + 5 * DayIndex.HOUR_MS, 20, cst)
        assertEquals(localMidnightUtc + 20 * DayIndex.HOUR_MS, early)
    }

    @Test
    fun `negative zone offsets work`() {
        val nyc = -5 * DayIndex.HOUR_MS
        val t = 1_768_100_000_000L
        assertEquals(Math.floorDiv(t + nyc - 4 * DayIndex.HOUR_MS, DayIndex.DAY_MS), DayIndex.of(t, 4, nyc))
    }
}
