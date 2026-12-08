package cn.edu.qut.campus.domain

/**
 * 桌面小组件高度预算与课程槽位分配算法（纯 Kotlin）。
 *
 * 高度常量与 res/layout/widget_schedule_layout.xml 严格一一对应：
 * - root paddingTop(6) + paddingBottom(6) = 12dp
 * - layout_widget_header = 34dp
 * - layout_courses_state paddingTop = 2dp
 * - 每行课程 /「还有 N 门课」= 32dp，行间距 = 3dp
 */
object WidgetLayoutCalculator {

    const val ROOT_VERTICAL_PADDING_DP = 12
    const val HEADER_HEIGHT_DP = 34
    const val COURSE_AREA_TOP_PADDING_DP = 2
    const val COURSE_ROW_HEIGHT_DP = 32
    const val COURSE_ROW_GAP_DP = 3

    const val FIXED_TOP_DP = ROOT_VERTICAL_PADDING_DP + HEADER_HEIGHT_DP + COURSE_AREA_TOP_PADDING_DP
    const val HEIGHT_SAFETY_MARGIN_DP = 30
    const val ROWS_1_MIN_HEIGHT_DP = 80
    const val FALLBACK_HEIGHT_DP = 120
    const val MAX_ROW_SLOTS = 3

    fun contentHeightDp(rows: Int): Int =
        FIXED_TOP_DP + rows * COURSE_ROW_HEIGHT_DP + (rows - 1).coerceAtLeast(0) * COURSE_ROW_GAP_DP

    fun roundUpTo5(value: Int): Int = (value + 4) / 5 * 5

    val ROWS_2_MIN_HEIGHT_DP: Int = roundUpTo5(contentHeightDp(2) + HEIGHT_SAFETY_MARGIN_DP) // 145dp
    val ROWS_3_MIN_HEIGHT_DP: Int = roundUpTo5(contentHeightDp(3) + HEIGHT_SAFETY_MARGIN_DP) // 180dp

    /**
     * 计算小组件当前可用高度（单位：dp）。
     *
     * 严格区分 dp 与 px，绝不将 AppWidgetProviderInfo.minHeight（单位 px）与 options（单位 dp）直接比较：
     * 1. 优先使用 OPTION_APPWIDGET_MIN_HEIGHT（dp，> 0 时直接采用）
     * 2. 若 MIN_HEIGHT <= 0，退回 OPTION_APPWIDGET_MAX_HEIGHT（dp，> 0 时采用）
     * 3. 仅当 options 两者均 <= 0 时，才把 declaredMinHeightPx / density 换算成 dp 兜底
     * 4. 全部不可用时回退 FALLBACK_HEIGHT_DP (120dp)
     */
    fun resolveAvailableHeightDp(
        minHeightDp: Int,
        maxHeightDp: Int,
        declaredMinHeightPx: Int,
        density: Float
    ): Int {
        if (minHeightDp > 0) return minHeightDp
        if (maxHeightDp > 0) return maxHeightDp
        if (declaredMinHeightPx > 0 && density > 0f) {
            val converted = (declaredMinHeightPx / density).toInt()
            if (converted > 0) return converted
        }
        return FALLBACK_HEIGHT_DP
    }

    /** 根据可用高度（dp）决定最多展示几行内容（0..3） */
    fun visibleRowsFor(heightDp: Int): Int = when {
        heightDp >= ROWS_3_MIN_HEIGHT_DP -> 3
        heightDp >= ROWS_2_MIN_HEIGHT_DP -> 2
        heightDp >= ROWS_1_MIN_HEIGHT_DP -> 1
        else -> 0
    }

    /** 槽位分配结果：展示 [displayedCourses] 门课程，若 [moreCount] > 0 则在末尾显示「还有 N 门课」 */
    data class WidgetSlotPlan(
        val displayedCourses: Int,
        val moreCount: Int
    )

    /**
     * 计算课程行与「还有 N 门课」提示的槽位分配：
     * - 无课 → (0, 0)
     * - 课程数 <= 可展示行数 → 全部展示，不浪费最后一行显示提示（使第 3 行真正可达）
     * - 课程数 > 可展示行数且行数 >= 2 → 留出最后一行显示「还有 N 门课」
     * - 仅 1 行可用且多门课 → 展示第 1 门课（不隐藏唯一一门课去换提示）
     * - 极限压扁（0 行可用）→ 仅展示「还有 N 门课」
     */
    fun computeSlotPlan(
        totalCourses: Int,
        visibleRows: Int,
        maxRowSlots: Int = MAX_ROW_SLOTS
    ): WidgetSlotPlan {
        if (totalCourses <= 0) return WidgetSlotPlan(0, 0)
        val rowCount = visibleRows.coerceIn(0, maxRowSlots)
        return when {
            rowCount == 0 -> WidgetSlotPlan(displayedCourses = 0, moreCount = totalCourses)
            totalCourses <= rowCount -> WidgetSlotPlan(displayedCourses = totalCourses, moreCount = 0)
            rowCount == 1 -> WidgetSlotPlan(displayedCourses = 1, moreCount = 0)
            else -> {
                val slots = rowCount - 1
                WidgetSlotPlan(displayedCourses = slots, moreCount = totalCourses - slots)
            }
        }
    }
}
