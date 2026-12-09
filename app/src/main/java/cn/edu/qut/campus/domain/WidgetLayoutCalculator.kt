package cn.edu.qut.campus.domain

import cn.edu.qut.campus.data.model.CampusPeriod
import cn.edu.qut.campus.data.model.Course
import cn.edu.qut.campus.data.model.cleanClassroom

/**
 * 桌面小组件高度预算、槽位计算与课程文案格式化（纯 Kotlin，无 Android 依赖）。
 */
object WidgetLayoutCalculator {

    const val ROOT_VERTICAL_PADDING_DP = 12
    const val HEADER_HEIGHT_DP = 36
    const val COURSE_AREA_TOP_PADDING_DP = 4
    const val COURSE_ROW_HEIGHT_DP = 40
    const val COURSE_ROW_GAP_DP = 4

    const val FIXED_TOP_DP = ROOT_VERTICAL_PADDING_DP + HEADER_HEIGHT_DP + COURSE_AREA_TOP_PADDING_DP
    const val HEIGHT_SAFETY_MARGIN_DP = 8
    const val ROWS_1_MIN_HEIGHT_DP = 80
    const val FALLBACK_HEIGHT_DP = 120
    const val MAX_ROW_SLOTS = 3

    const val DEFAULT_ACCENT_COLOR_ARGB: Int = 0xCCFFFFFF.toInt()

    fun contentHeightDp(rows: Int): Int =
        FIXED_TOP_DP + rows * COURSE_ROW_HEIGHT_DP + (rows - 1).coerceAtLeast(0) * COURSE_ROW_GAP_DP

    fun roundUpTo5(value: Int): Int = (value + 4) / 5 * 5

    val ROWS_2_MIN_HEIGHT_DP: Int = roundUpTo5(contentHeightDp(2) + HEIGHT_SAFETY_MARGIN_DP)
    val ROWS_3_MIN_HEIGHT_DP: Int = roundUpTo5(contentHeightDp(3) + HEIGHT_SAFETY_MARGIN_DP)

    /**
     * 计算小组件当前方向下的可用高度（单位：dp）。
     *
     * 按 Android AppWidgetManager 规范：
     * - 竖屏（默认）使用 OPTION_APPWIDGET_MAX_HEIGHT（竖屏高度），缺失时回退 MIN_HEIGHT；
     * - 横屏使用 OPTION_APPWIDGET_MIN_HEIGHT（横屏高度），缺失时回退 MAX_HEIGHT；
     * - 仅当 options 两者均 <= 0 时，才把 declaredMinHeightPx / density 换算成 dp 兜底，
     *   绝不将 px 与 dp 混用比较。
     */
    fun resolveAvailableHeightDp(
        minHeightDp: Int,
        maxHeightDp: Int,
        declaredMinHeightPx: Int,
        density: Float,
        isLandscape: Boolean = false
    ): Int {
        val primary = if (isLandscape) minHeightDp else maxHeightDp
        val secondary = if (isLandscape) maxHeightDp else minHeightDp
        if (primary > 0) return primary
        if (secondary > 0) return secondary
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

    /** 单门课程在桌面小组件上的完整展示数据 */
    data class WidgetCourseItem(
        val stableId: Long,
        val startTime: String,
        val endTime: String,
        val title: String,
        val metaLine: String,
        val accentColorArgb: Int
    )

    /** 格式化课程节次，如「第3-4节」或「第3节」 */
    fun formatPeriodRange(startPeriod: Int, endPeriod: Int): String =
        if (endPeriod > startPeriod) "第${startPeriod}-${endPeriod}节" else "第${startPeriod}节"

    /** 将单门课程转为桌面小组件完整展示项（起止时间 + 课名 + 节次/教室/教师 + 课程色条） */
    fun formatCourseItem(course: Course, campus: String): WidgetCourseItem {
        val (startTime, endTime) = CampusPeriod.getTimeRange(course.startPeriod, course.endPeriod, campus)
        val periodLabel = formatPeriodRange(course.startPeriod, course.endPeriod)
        val classroom = cleanClassroom(course.classroom)
        val teacher = course.teacher.trim()
        val metaLine = listOf(periodLabel, classroom, teacher)
            .filter { it.isNotBlank() }
            .joinToString(" · ")
        val stableId = (course.id.hashCode().toLong() shl 16) xor
            ((course.dayOfWeek shl 8) or course.startPeriod).toLong()
        return WidgetCourseItem(
            stableId = stableId,
            startTime = startTime,
            endTime = endTime,
            title = course.name.trim(),
            metaLine = metaLine,
            accentColorArgb = parseHexColorArgb(course.colorHex)
        )
    }

    /** 纯 Kotlin 解析 #RRGGBB / #AARRGGBB，非法值安全回退默认半透明白色 */
    fun parseHexColorArgb(raw: String, fallback: Int = DEFAULT_ACCENT_COLOR_ARGB): Int {
        val hex = raw.trim().removePrefix("#")
        return when (hex.length) {
            6 -> hex.toLongOrNull(16)?.let { (0xFF000000L or it).toInt() } ?: fallback
            8 -> hex.toLongOrNull(16)?.toInt() ?: fallback
            else -> fallback
        }
    }
}
