package cn.edu.qut.campus

import cn.edu.qut.campus.domain.WidgetLayoutCalculator
import org.junit.Assert.assertEquals
import org.junit.Test

class WidgetLayoutCalculatorTest {

    @Test
    fun `resolveAvailableHeightDp never mixes px with dp via max`() {
        // 480dpi (density = 3.0) 下 120dp 对应的 minHeightPx = 360px：
        // 必须直接采用 OPTION_APPWIDGET_MIN_HEIGHT (120dp)，不能被 360px 污染成 3 行档！
        val resolved = WidgetLayoutCalculator.resolveAvailableHeightDp(
            minHeightDp = 120,
            maxHeightDp = 180,
            declaredMinHeightPx = 360,
            density = 3.0f
        )
        assertEquals(120, resolved)
    }

    @Test
    fun `resolveAvailableHeightDp falls back cleanly through maxHeight, px conversion, and fallback`() {
        assertEquals(
            160,
            WidgetLayoutCalculator.resolveAvailableHeightDp(
                minHeightDp = 0,
                maxHeightDp = 160,
                declaredMinHeightPx = 360,
                density = 3.0f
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
        assertEquals(0, WidgetLayoutCalculator.visibleRowsFor(79))
        assertEquals(1, WidgetLayoutCalculator.visibleRowsFor(80))
        assertEquals(1, WidgetLayoutCalculator.visibleRowsFor(120))
        assertEquals(1, WidgetLayoutCalculator.visibleRowsFor(144))
        assertEquals(2, WidgetLayoutCalculator.visibleRowsFor(145))
        assertEquals(2, WidgetLayoutCalculator.visibleRowsFor(179))
        assertEquals(3, WidgetLayoutCalculator.visibleRowsFor(180))
        assertEquals(3, WidgetLayoutCalculator.visibleRowsFor(260))
    }

    @Test
    fun `computeSlotPlan displays all courses when count fits rowCount and reaches row 3`() {
        // 3 行档位遇到 3 门课：完整显示 3 门课，第 3 行真正可达
        assertEquals(
            WidgetLayoutCalculator.WidgetSlotPlan(displayedCourses = 3, moreCount = 0),
            WidgetLayoutCalculator.computeSlotPlan(totalCourses = 3, visibleRows = 3)
        )
        // 2 行档位遇到 2 门课：完整显示 2 门课，不再出现「1 门课 + 还有 1 门课」
        assertEquals(
            WidgetLayoutCalculator.WidgetSlotPlan(displayedCourses = 2, moreCount = 0),
            WidgetLayoutCalculator.computeSlotPlan(totalCourses = 2, visibleRows = 2)
        )
        // 3 行档位遇到 4 门课：前 2 行课 + 第 3 行「还有 2 门课」
        assertEquals(
            WidgetLayoutCalculator.WidgetSlotPlan(displayedCourses = 2, moreCount = 2),
            WidgetLayoutCalculator.computeSlotPlan(totalCourses = 4, visibleRows = 3)
        )
        // 2 行档位遇到 3 门课：第 1 行课 + 第 2 行「还有 2 门课」
        assertEquals(
            WidgetLayoutCalculator.WidgetSlotPlan(displayedCourses = 1, moreCount = 2),
            WidgetLayoutCalculator.computeSlotPlan(totalCourses = 3, visibleRows = 2)
        )
        // 1 行档位遇到多门课：展示第 1 门课，不把唯一课程隐藏成提示
        assertEquals(
            WidgetLayoutCalculator.WidgetSlotPlan(displayedCourses = 1, moreCount = 0),
            WidgetLayoutCalculator.computeSlotPlan(totalCourses = 4, visibleRows = 1)
        )
        // 0 行档位（极端压扁）：仅展示「还有 N 门课」
        assertEquals(
            WidgetLayoutCalculator.WidgetSlotPlan(displayedCourses = 0, moreCount = 3),
            WidgetLayoutCalculator.computeSlotPlan(totalCourses = 3, visibleRows = 0)
        )
        // 无课
        assertEquals(
            WidgetLayoutCalculator.WidgetSlotPlan(displayedCourses = 0, moreCount = 0),
            WidgetLayoutCalculator.computeSlotPlan(totalCourses = 0, visibleRows = 3)
        )
    }
}
