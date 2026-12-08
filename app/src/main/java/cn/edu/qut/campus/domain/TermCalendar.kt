package cn.edu.qut.campus.domain

import cn.edu.qut.campus.data.model.Course
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters

/**
 * 学期与教学周日历计算的唯一真实来源（纯 Kotlin）。
 *
 * 关键不变量：
 * 1. 所有教学周计算均以开学日期所在周的「周一」为第 1 周周一（previousOrSame(MONDAY)），
 *    避免用户把开学日填成周二/周三时，周次与日历同步日期整体错位。
 * 2. 正方教务学年 xnm 规则：春季学期（1~7 月开学）属于上一自然年开启的学年，
 *    例如 2027-02-22 开学对应 xnm=2026、xqm=12（2026-2027-2）。
 * 3. 提供 rawWeekNumber（开学前返回 <= 0）与 clampedWeekNumber（UI 兜底 1..maxWeek）。
 */
object TermCalendar {

    const val DEFAULT_TERM_START = "2026-08-31"
    const val SEMESTER_FALL = 3
    const val SEMESTER_SPRING = 12
    const val MAX_WEEK = WeekParser.MAX_WEEK
    const val MIN_DISPLAY_WEEKS = 20

    fun parseTermStart(
        raw: String,
        fallback: LocalDate = LocalDate.parse(DEFAULT_TERM_START)
    ): LocalDate = runCatching { LocalDate.parse(raw.trim()) }.getOrElse { fallback }

    /** 将任意开学日期对齐到其所在周的周一，作为第 1 周第 1 天 */
    fun mondayAlignedStart(termStart: LocalDate): LocalDate =
        termStart.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))

    /** 由开学日期推导正方学年 xnm（春季 1~7 月归属上一年开始的学年） */
    fun deriveTermYear(termStart: LocalDate): Int =
        if (termStart.monthValue in 1..7) termStart.year - 1 else termStart.year

    /** 由开学日期推导正方学期码 xqm：3=第一学期（秋），12=第二学期（春） */
    fun deriveSemesterCode(termStart: LocalDate): Int =
        if (termStart.monthValue in 1..7) SEMESTER_SPRING else SEMESTER_FALL

    /** 生成形如 "2026-2027-1" 或 "2026-2027-2" 的学期标签 */
    fun formatTermLabel(termYear: Int, semesterCode: Int): String {
        val index = if (semesterCode == SEMESTER_SPRING) 2 else 1
        return "$termYear-${termYear + 1}-$index"
    }

    /**
     * 计算目标日期相对第 1 周周一的原始教学周次：
     * - 第 1 周周一至周日 → 1
     * - 开学前（假期）→ <= 0
     */
    fun rawWeekNumber(termStart: LocalDate, targetDate: LocalDate): Int {
        val week1Monday = mondayAlignedStart(termStart)
        val days = ChronoUnit.DAYS.between(week1Monday, targetDate)
        return Math.floorDiv(days, 7L).toInt() + 1
    }

    /** UI 展示用教学周次，钳制在 1..maxWeek */
    fun clampedWeekNumber(
        termStart: LocalDate,
        targetDate: LocalDate,
        maxWeek: Int = MAX_WEEK
    ): Int = rawWeekNumber(termStart, targetDate).coerceIn(1, maxWeek)

    /** 计算第 [week] 周星期 [dayOfWeek]（1=周一..7=周日）对应的公历日期 */
    fun dateFor(termStart: LocalDate, week: Int, dayOfWeek: Int): LocalDate {
        val week1Monday = mondayAlignedStart(termStart)
        val safeDay = dayOfWeek.coerceIn(1, 7)
        return week1Monday
            .plusWeeks((week - 1).toLong())
            .plusDays((safeDay - 1).toLong())
    }

    /** 课表周次选择器动态最大周数：至少 20 周，若课程或当前周超过 20 周则自动扩展至最多 30 周 */
    fun displayWeekCount(
        courses: List<Course>,
        currentWeek: Int,
        minWeeks: Int = MIN_DISPLAY_WEEKS,
        maxWeek: Int = MAX_WEEK
    ): Int {
        var maxCourseWeek = 0
        for (course in courses) {
            val w = course.weeksList.maxOrNull() ?: 0
            if (w > maxCourseWeek) maxCourseWeek = w
        }
        return maxOf(minWeeks, maxCourseWeek, currentWeek).coerceIn(minWeeks, maxWeek)
    }
}
