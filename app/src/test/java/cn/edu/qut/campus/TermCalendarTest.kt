package cn.edu.qut.campus

import cn.edu.qut.campus.data.model.Course
import cn.edu.qut.campus.domain.TermCalendar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate

class TermCalendarTest {

    @Test
    fun `mondayAlignedStart always aligns to Monday of the same week`() {
        val monday = LocalDate.of(2026, 8, 31)
        val wednesday = LocalDate.of(2026, 9, 2)
        val sunday = LocalDate.of(2026, 9, 6)

        assertEquals(monday, TermCalendar.mondayAlignedStart(monday))
        assertEquals(monday, TermCalendar.mondayAlignedStart(wednesday))
        assertEquals(monday, TermCalendar.mondayAlignedStart(sunday))
        assertEquals(DayOfWeek.MONDAY, TermCalendar.mondayAlignedStart(wednesday).dayOfWeek)
    }

    @Test
    fun `deriveTermYear fixes Spring semester off-by-one bug`() {
        // 2026-2027 学年第 1 学期（秋季）
        val fallStart = LocalDate.of(2026, 8, 31)
        assertEquals(2026, TermCalendar.deriveTermYear(fallStart))
        assertEquals(TermCalendar.SEMESTER_FALL, TermCalendar.deriveSemesterCode(fallStart))
        assertEquals("2026-2027-1", TermCalendar.formatTermLabel(2026, TermCalendar.SEMESTER_FALL))

        // 2026-2027 学年第 2 学期（春季 2027-02-22 开学）→ xnm 必须是 2026 而非 2027
        val springStart = LocalDate.of(2027, 2, 22)
        assertEquals(2026, TermCalendar.deriveTermYear(springStart))
        assertEquals(TermCalendar.SEMESTER_SPRING, TermCalendar.deriveSemesterCode(springStart))
        assertEquals("2026-2027-2", TermCalendar.formatTermLabel(2026, TermCalendar.SEMESTER_SPRING))
    }

    @Test
    fun `rawWeekNumber distinguishes vacation from Week 1 and aligns non-Monday starts`() {
        // 开学日设为周三 2026-09-02，第 1 周周一应为 2026-08-31
        val wedStart = LocalDate.of(2026, 9, 2)

        assertEquals(0, TermCalendar.rawWeekNumber(wedStart, LocalDate.of(2026, 8, 30)))
        assertTrue(TermCalendar.rawWeekNumber(wedStart, LocalDate.of(2026, 8, 20)) <= 0)
        assertEquals(1, TermCalendar.rawWeekNumber(wedStart, LocalDate.of(2026, 8, 31)))
        assertEquals(1, TermCalendar.rawWeekNumber(wedStart, LocalDate.of(2026, 9, 2)))
        assertEquals(1, TermCalendar.rawWeekNumber(wedStart, LocalDate.of(2026, 9, 6)))
        assertEquals(2, TermCalendar.rawWeekNumber(wedStart, LocalDate.of(2026, 9, 7)))
    }

    @Test
    fun `clampedWeekNumber bounds pre-term and overflow weeks`() {
        val start = LocalDate.of(2026, 8, 31)
        assertEquals(1, TermCalendar.clampedWeekNumber(start, LocalDate.of(2026, 8, 1)))
        assertEquals(30, TermCalendar.clampedWeekNumber(start, start.plusWeeks(45)))
    }

    @Test
    fun `dateFor computes exact calendar date even when termStart is not Monday`() {
        val wedStart = LocalDate.of(2026, 9, 2) // Wednesday
        assertEquals(LocalDate.of(2026, 8, 31), TermCalendar.dateFor(wedStart, week = 1, dayOfWeek = 1))
        assertEquals(LocalDate.of(2026, 9, 2), TermCalendar.dateFor(wedStart, week = 1, dayOfWeek = 3))
        assertEquals(LocalDate.of(2026, 9, 7), TermCalendar.dateFor(wedStart, week = 2, dayOfWeek = 1))
        assertEquals(LocalDate.of(2026, 9, 13), TermCalendar.dateFor(wedStart, week = 2, dayOfWeek = 7))
    }

    @Test
    fun `displayWeekCount expands dynamically beyond 20 weeks up to 30`() {
        assertEquals(20, TermCalendar.displayWeekCount(emptyList(), currentWeek = 5))
        val longCourse = Course(
            id = "c1", name = "实训", classroom = "A101", teacher = "张",
            dayOfWeek = 1, startPeriod = 1, endPeriod = 2,
            weeksDescription = "1-24周", weeksList = (1..24).toList()
        )
        assertEquals(24, TermCalendar.displayWeekCount(listOf(longCourse), currentWeek = 5))
        assertEquals(22, TermCalendar.displayWeekCount(emptyList(), currentWeek = 22))
        assertEquals(30, TermCalendar.displayWeekCount(emptyList(), currentWeek = 40))
    }
}
