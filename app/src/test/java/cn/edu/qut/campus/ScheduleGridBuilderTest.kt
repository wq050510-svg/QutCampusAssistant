package cn.edu.qut.campus

import cn.edu.qut.campus.data.model.CampusPeriod
import cn.edu.qut.campus.data.model.Course
import cn.edu.qut.campus.domain.ScheduleGridBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScheduleGridBuilderTest {

    private fun course(
        id: String,
        name: String,
        day: Int = 1,
        start: Int = 1,
        end: Int = 2,
        weeks: List<Int> = listOf(1, 2, 3),
        room: String = "B203",
        isPractice: Boolean = false
    ) = Course(
        id = id,
        name = name,
        classroom = room,
        teacher = "张老师",
        dayOfWeek = day,
        startPeriod = start,
        endPeriod = end,
        weeksDescription = "${weeks.firstOrNull() ?: 1}-${weeks.lastOrNull() ?: 1}周",
        weeksList = weeks,
        isPractice = isPractice
    )

    @Test
    fun `adjacent single-period courses inside 1-2 block are NOT flagged as conflict`() {
        val c1 = course("c1", "形势与政策", day = 1, start = 1, end = 1, weeks = listOf(3))
        val c2 = course("c2", "安全教育", day = 1, start = 2, end = 2, weeks = listOf(3))

        val grid = ScheduleGridBuilder.buildScheduleGrid(listOf(c1, c2), selectedWeek = 3)
        val cell = grid[1]!![1]!!

        assertEquals(2, cell.active.size)
        assertFalse(cell.hasConflict)
    }

    @Test
    fun `truly overlapping courses are flagged as conflict in grid and day views`() {
        val c1 = course("c1", "高等数学", day = 2, start = 1, end = 2, weeks = listOf(3))
        val c2 = course("c2", "大学英语", day = 2, start = 2, end = 3, weeks = listOf(3))

        val grid = ScheduleGridBuilder.buildScheduleGrid(listOf(c1, c2), selectedWeek = 3)
        assertTrue(grid[2]!![1]!!.hasConflict)

        val daySchedule = ScheduleGridBuilder.buildDaySchedule(listOf(c1, c2), activeDay = 2, selectedWeek = 3)
        assertEquals(listOf(c2), daySchedule.conflictPartners["c1"])
        assertEquals(listOf(c1), daySchedule.conflictPartners["c2"])
    }

    @Test
    fun `odd-even split classrooms for same course do not trigger conflict`() {
        val odd = course("c1", "大学物理", day = 1, start = 3, end = 4, weeks = listOf(1, 3, 5), room = "B101")
        val even = course("c2", "大学物理", day = 1, start = 3, end = 4, weeks = listOf(2, 4, 6), room = "B202")

        val grid = ScheduleGridBuilder.buildScheduleGrid(listOf(odd, even), selectedWeek = 3)
        val cell = grid[1]!![3]!!

        assertEquals(1, cell.active.size)
        assertEquals("B101", cell.active.first().classroom)
        assertFalse(cell.hasConflict)
    }

    @Test
    fun `practice courses are excluded from grid cells`() {
        val practice = course("p1", "认识实习", day = 7, start = 11, end = 12, weeks = listOf(1), isPractice = true)
        val grid = ScheduleGridBuilder.buildScheduleGrid(listOf(practice), selectedWeek = 1)
        assertTrue(grid.isEmpty())
    }

    @Test
    fun `formatDetailClassroom does not force campus onto online or practice venues`() {
        assertEquals(
            "实践/线上环节",
            ScheduleGridBuilder.formatDetailClassroom("实践/线上环节", "黄岛校区", isPractice = true)
        )
        assertEquals(
            "线上腾讯会议",
            ScheduleGridBuilder.formatDetailClassroom("线上腾讯会议", "黄岛校区", isPractice = false)
        )
        assertEquals(
            "B203 (黄岛校区)",
            ScheduleGridBuilder.formatDetailClassroom("黄岛校区-B203", "市北校区", isPractice = false)
        )
        assertEquals(
            "A102 (市北校区)",
            ScheduleGridBuilder.formatDetailClassroom("A102", "市北校区", isPractice = false)
        )
    }

    @Test
    fun `CampusPeriod getTimeRange handles out-of-bounds and inverted periods safely`() {
        assertEquals("08:00" to "09:50", CampusPeriod.getTimeRange(1, 2))
        assertEquals("08:00" to "08:50", CampusPeriod.getTimeRange(0, 0))
        assertEquals("20:00" to "20:50", CampusPeriod.getTimeRange(12, 14))
        // inverted endPeriod < startPeriod clamps end to start
        assertEquals("14:00" to "14:50", CampusPeriod.getTimeRange(5, 3))
    }
}
