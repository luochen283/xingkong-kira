package dev.planetarium.sky.plugin.vocab.core

import dev.planetarium.sky.plugin.vocab.session.DayIndex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 学习日历（热力图）的纯逻辑：周几、网格起点、今天之后留空、深浅分档。 */
class StudyCalendarTest {

    @Test
    fun `weekday is Monday-based and anchored on 1970-01-01 being a Thursday`() {
        assertEquals(3, StudyCalendar.weekdayOf(0L))
        assertEquals(4, StudyCalendar.weekdayOf(1L))
        assertEquals(6, StudyCalendar.weekdayOf(3L))
        assertEquals(0, StudyCalendar.weekdayOf(4L))
        assertEquals(2, StudyCalendar.weekdayOf(-1L)) // 1969-12-31 周三
        // 2025-11-28 是周五（东八区、日界 04:00 → dayIndex 20420）
        val day = DayIndex.of(1_764_300_000_000L, 4, 8 * 3_600_000L)
        assertEquals(20420L, day)
        assertEquals(4, StudyCalendar.weekdayOf(day))
    }

    @Test
    fun `grid has one column per week ending with the current partial week`() {
        val today = 20420L // 周五
        val first = StudyCalendar.firstDay(today)
        assertEquals(0, StudyCalendar.weekdayOf(first))
        assertEquals(today - 4 - 7L * 11, first)

        val counts = mapOf(today to 5, (today - 1) to 2, first to 1, (first - 1) to 99)
        val grid = StudyCalendar.grid(counts, today)
        assertEquals(StudyCalendar.WEEKS, grid.size)
        assertTrue(grid.all { it.size == 7 })
        // 第一列第一格就是起点；起点前一天不在网格里
        assertEquals(HeatDay(first, 1), grid[0][0])
        assertTrue(grid.flatten().none { it?.dayIndex == first - 1 })
        // 最后一列：周一到周五有值，周六周日为空
        val last = grid.last()
        assertEquals(HeatDay(today, 5), last[4])
        assertEquals(HeatDay(today - 1, 2), last[3])
        assertNull(last[5])
        assertNull(last[6])
        // 没记录的天计 0 而不是空
        assertEquals(HeatDay(today - 2, 0), last[2])
        assertEquals(7 * 11 + 5, grid.flatten().count { it != null })
    }

    @Test
    fun `levels scale with the period maximum`() {
        assertEquals(0, StudyCalendar.level(0, 10))
        assertEquals(1, StudyCalendar.level(1, 1))
        assertEquals(3, StudyCalendar.level(3, 4))
        assertEquals(4, StudyCalendar.level(4, 4))
        assertEquals(1, StudyCalendar.level(1, 100))
        assertEquals(2, StudyCalendar.level(30, 100))
        assertEquals(3, StudyCalendar.level(60, 100))
        assertEquals(4, StudyCalendar.level(100, 100))
        assertEquals(4, StudyCalendar.level(9, 9))
        assertTrue((1..9).map { StudyCalendar.level(it, 9) }.zipWithNext().all { (a, b) -> a <= b })
    }
}
