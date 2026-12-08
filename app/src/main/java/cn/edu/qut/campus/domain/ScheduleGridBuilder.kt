package cn.edu.qut.campus.domain

import cn.edu.qut.campus.data.model.CampusPeriod
import cn.edu.qut.campus.data.model.Course
import cn.edu.qut.campus.data.model.cleanClassroom

/**
 * 课表周网格与日视图索引构建、冲突检测与教室文案格式化（纯 Kotlin）。
 */
object ScheduleGridBuilder {

    /** 课表大节起始节次：1-2 / 3-4 / 5-6 / 7-8 / 9-10 */
    val GRID_START_PERIODS: List<Int> =
        CampusPeriod.STANDARD_PERIODS.filterIndexed { index, _ -> index % 2 == 0 }.map { it.periodNumber }

    /** 一个课表格子的预计算结果：本周生效课程、非本周课程、是否存在真实时间重叠冲突 */
    data class ScheduleCell(
        val active: List<Course>,
        val inactive: List<Course>,
        val hasConflict: Boolean
    )

    val EMPTY_CELL = ScheduleCell(emptyList(), emptyList(), false)

    /** 日视图的课程列表与冲突伙伴映射 */
    data class DaySchedule(
        val courses: List<Course>,
        val conflictPartners: Map<String, List<Course>>
    )

    /** 课程身份：同名 + 同一天 + 同起止节次视为同一门课（单双周不同教室合并去重） */
    fun courseIdentity(course: Course): String =
        "${course.name}|${course.dayOfWeek}|${course.startPeriod}|${course.endPeriod}"

    /** 严格闭区间重叠判断：仅当两门课的节次区间真正相交才算时间冲突 */
    fun periodsOverlap(a: Course, b: Course): Boolean =
        a.startPeriod <= b.endPeriod && b.startPeriod <= a.endPeriod

    /** 判定列表内是否存在任意两门课程时间重叠 */
    fun hasTrueConflict(courses: List<Course>): Boolean {
        for (i in courses.indices) {
            for (j in (i + 1) until courses.size) {
                if (periodsOverlap(courses[i], courses[j])) return true
            }
        }
        return false
    }

    /**
     * 一次性构建「星期 → 大节起始节次 → 格子」索引。
     *
     * 例如同一天第 1 节（1-1）与第 2 节（2-2）虽然落入同一个 1-2 大节格，
     * 但区间不相交，因此 hasConflict = false，不会误报冲突。
     */
    fun buildScheduleGrid(
        courses: List<Course>,
        selectedWeek: Int,
        gridStartPeriods: List<Int> = GRID_START_PERIODS
    ): Map<Int, Map<Int, ScheduleCell>> {
        val buckets = HashMap<Int, HashMap<Int, MutableList<Course>>>()
        for (course in courses) {
            if (course.isPractice) continue
            if (course.dayOfWeek !in 1..7) continue
            for (start in gridStartPeriods) {
                val end = start + 1
                if (course.startPeriod <= end && course.endPeriod >= start) {
                    buckets.getOrPut(course.dayOfWeek) { HashMap() }
                        .getOrPut(start) { mutableListOf() }
                        .add(course)
                }
            }
        }

        val grid = HashMap<Int, Map<Int, ScheduleCell>>(buckets.size)
        for ((day, cells) in buckets) {
            val dayCells = HashMap<Int, ScheduleCell>(cells.size)
            for ((start, records) in cells) {
                val active = mutableListOf<Course>()
                val inactive = mutableListOf<Course>()
                for ((_, group) in records.groupBy { courseIdentity(it) }) {
                    val activeInGroup = group.firstOrNull { it.isActiveInWeek(selectedWeek) }
                    if (activeInGroup != null) {
                        active.add(activeInGroup)
                    } else {
                        inactive.add(group.first())
                    }
                }
                active.sortWith(compareBy<Course> { it.startPeriod }.thenBy { it.name })
                inactive.sortWith(compareBy<Course> { it.startPeriod }.thenBy { it.name })
                dayCells[start] = ScheduleCell(
                    active = active,
                    inactive = inactive,
                    hasConflict = hasTrueConflict(active)
                )
            }
            grid[day] = dayCells
        }
        return grid
    }

    /** 构建日视图的当日生效课程及真实重叠冲突伙伴 */
    fun buildDaySchedule(courses: List<Course>, activeDay: Int, selectedWeek: Int): DaySchedule {
        val dayCourses = courses
            .filter { it.dayOfWeek == activeDay && it.isActiveInWeek(selectedWeek) && !it.isPractice }
            .distinctBy { courseIdentity(it) }
            .sortedWith(compareBy<Course> { it.startPeriod }.thenBy { it.name })

        val partners = HashMap<String, List<Course>>()
        for (course in dayCourses) {
            val others = dayCourses.filter { other ->
                other.id != course.id &&
                    other.name != course.name &&
                    periodsOverlap(course, other)
            }
            if (others.isNotEmpty()) {
                partners[course.id] = others
            }
        }
        return DaySchedule(dayCourses, partners)
    }

    private val NON_CAMPUS_ROOM_KEYWORDS = listOf("线上", "实践", "网络", "在线", "待定", "腾讯会议", "慕课")

    /**
     * 格式化详情页上课地点：
     * 实践环节 / 线上教室 / 空白地点不强行拼接 `($currentCampus)`，避免出现「实践/线上环节 (黄岛校区)」。
     */
    fun formatDetailClassroom(
        rawClassroom: String,
        currentCampus: String,
        isPractice: Boolean
    ): String {
        val cleaned = cleanClassroom(rawClassroom)
        if (cleaned.isBlank()) return ""
        if (isPractice || NON_CAMPUS_ROOM_KEYWORDS.any { cleaned.contains(it) }) {
            return cleaned
        }
        val explicitCampus = when {
            rawClassroom.contains("市北") -> "市北校区"
            rawClassroom.contains("黄岛") || rawClassroom.contains("嘉陵江") -> "黄岛校区"
            rawClassroom.contains("临沂") -> "临沂校区"
            else -> currentCampus.trim()
        }
        return if (explicitCampus.isNotEmpty()) "$cleaned ($explicitCampus)" else cleaned
    }
}
