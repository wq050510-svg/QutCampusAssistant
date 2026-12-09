package cn.edu.qut.campus

import cn.edu.qut.campus.data.model.Course
import cn.edu.qut.campus.domain.WidgetLayoutCalculator
import org.junit.Assert.assertEquals
import org.junit.Test

class WidgetLayoutCalculatorTest {

    @Test
    fun `resolveAvailableHeightDp uses portrait maxHeight or landscape minHeight without mixing px`() {
        // 竖屏优先使用 OPTION_APPWIDGET_MAX_HEIGHT（184dp），不会被 360px 污染也不会误取横屏高度 120dp
        assertEquals(
            184,
            WidgetLayoutCalculator.resolveAvailableHeightDp(
                minHeightDp = 120,
                maxHeightDp = 184,
                declaredMinHeightPx = 360,
                density = 3.0f,
                isLandscape = false
            )
        )
        // 横屏优先使用 OPTION_APPWIDGET_MIN_HEIGHT（120dp）
        assertEquals(
            120,
            WidgetLayoutCalculator.resolveAvailableHeightDp(
                minHeightDp = 120,
                maxHeightDp = 184,
                declaredMinHeightPx = 360,
                density = 3.0f,
                isLandscape = true
            )
        )
    }

    @Test
    fun `resolveAvailableHeightDp falls back cleanly through secondary option, px conversion, and fallback`() {
        assertEquals(
            160,
            WidgetLayoutCalculator.resolveAvailableHeightDp(
                minHeightDp = 160,
                maxHeightDp = 0,
                declaredMinHeightPx = 360,
                density = 3.0f,
                isLandscape = false
            )
        )
        assertEquals(
            120,
            WidgetLayoutCalculator.resolveAvailableHeightDp(
                minHeightDp = 0,
                maxHeightDp = 0,
                declaredMinHeightPx = 360,
                density = 3.0f
            )
        )
        assertEquals(
            WidgetLayoutCalculator.FALLBACK_HEIGHT_DP,
            WidgetLayoutCalculator.resolveAvailableHeightDp(
                minHeightDp = 0,
                maxHeightDp = 0,
                declaredMinHeightPx = 0,
                density = 3.0f
            )
        )
    }

    @Test
    fun `visibleRowsFor respects height thresholds`() {
        val rows2 = WidgetLayoutCalculator.ROWS_2_MIN_HEIGHT_DP
        val rows3 = WidgetLayoutCalculator.ROWS_3_MIN_HEIGHT_DP
        assertEquals(0, WidgetLayoutCalculator.visibleRowsFor(79))
        assertEquals(1, WidgetLayoutCalculator.visibleRowsFor(80))
        assertEquals(1, WidgetLayoutCalculator.visibleRowsFor(rows2 - 1))
        assertEquals(2, WidgetLayoutCalculator.visibleRowsFor(rows2))
        assertEquals(2, WidgetLayoutCalculator.visibleRowsFor(rows3 - 1))
        assertEquals(3, WidgetLayoutCalculator.visibleRowsFor(rows3))
        assertEquals(3, WidgetLayoutCalculator.visibleRowsFor(260))
    }

    @Test
    fun `computeSlotPlan displays all courses when count fits rowCount and reaches row 3`() {
        assertEquals(
            WidgetLayoutCalculator.WidgetSlotPlan(displayedCourses = 3, moreCount = 0),
            WidgetLayoutCalculator.computeSlotPlan(totalCourses = 3, visibleRows = 3)
        )
        assertEquals(
            WidgetLayoutCalculator.WidgetSlotPlan(displayedCourses = 2, moreCount = 0),
            WidgetLayoutCalculator.computeSlotPlan(totalCourses = 2, visibleRows = 2)
        )
        assertEquals(
            WidgetLayoutCalculator.WidgetSlotPlan(displayedCourses = 2, moreCount = 2),
            WidgetLayoutCalculator.computeSlotPlan(totalCourses = 4, visibleRows = 3)
        )
        assertEquals(
            WidgetLayoutCalculator.WidgetSlotPlan(displayedCourses = 1, moreCount = 2),
            WidgetLayoutCalculator.computeSlotPlan(totalCourses = 3, visibleRows = 2)
        )
        assertEquals(
            WidgetLayoutCalculator.WidgetSlotPlan(displayedCourses = 1, moreCount = 0),
            WidgetLayoutCalculator.computeSlotPlan(totalCourses = 4, visibleRows = 1)
        )
        assertEquals(
            WidgetLayoutCalculator.WidgetSlotPlan(displayedCourses = 0, moreCount = 3),
            WidgetLayoutCalculator.computeSlotPlan(totalCourses = 3, visibleRows = 0)
        )
        assertEquals(
            WidgetLayoutCalculator.WidgetSlotPlan(displayedCourses = 0, moreCount = 0),
            WidgetLayoutCalculator.computeSlotPlan(totalCourses = 0, visibleRows = 3)
        )
    }

    @Test
    fun `formatCourseItem outputs full time range, period, cleaned classroom, teacher, and accent color`() {
        val course = Course(
            id = "c1",
            name = "结构计算分析与结构软件应用",
            classroom = "黄岛校区-土木机房",
            teacher = "李晓东",
            dayOfWeek = 3,
            startPeriod = 3,
            endPeriod = 4,
            weeksDescription = "1-16周",
            weeksList = (1..16).toList(),
            colorHex = "#F06292"
        )
        val item = WidgetLayoutCalculator.formatCourseItem(course, "黄岛校区")
        assertEquals("10:05", item.startTime)
        assertEquals("11:55", item.endTime)
        assertEquals("结构计算分析与结构软件应用", item.title)
        assertEquals("第3-4节 · 土木机房 · 李晓东", item.metaLine)
        assertEquals(0xFFF06292.toInt(), item.accentColorArgb)
    }

    @Test
    fun `formatCourseItem handles single period, blank fields, and invalid color hex gracefully`() {
        val course = Course(
            id = "c2",
            name = "大学体育",
            classroom = "",
            teacher = "  ",
            dayOfWeek = 1,
            startPeriod = 5,
            endPeriod = 5,
            weeksDescription = "1-8周",
            weeksList = (1..8).toList(),
            colorHex = "not-a-color"
        )
        val item = WidgetLayoutCalculator.formatCourseItem(course, "黄岛校区")
        assertEquals("14:00", item.startTime)
        assertEquals("14:50", item.endTime)
        assertEquals("第5节", item.metaLine)
        assertEquals(WidgetLayoutCalculator.DEFAULT_ACCENT_COLOR_ARGB, item.accentColorArgb)
    }
}
