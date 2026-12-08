package cn.edu.qut.campus

import cn.edu.qut.campus.data.model.Exam
import cn.edu.qut.campus.domain.ExamTimeParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZonedDateTime

class ExamTimeParserTest {

    @Test
    fun `parses standard and single-digit dates and times with varied separators`() {
        val standard = ExamTimeParser.parseInterval("2026-09-09(14:00-15:50)")!!
        assertEquals(LocalDateTime.of(2026, 9, 9, 14, 0), standard.start)
        assertEquals(LocalDateTime.of(2026, 9, 9, 15, 50), standard.end)

        val singleDigit = ExamTimeParser.parseInterval("2026-9-5(8:30~10:30)")!!
        assertEquals(LocalDateTime.of(2026, 9, 5, 8, 30), singleDigit.start)
        assertEquals(LocalDateTime.of(2026, 9, 5, 10, 30), singleDigit.end)

        val chineseSep = ExamTimeParser.parseInterval("2026-11-3 9:00 至 11:00")!!
        assertEquals(LocalDateTime.of(2026, 11, 3, 9, 0), chineseSep.start)
        assertEquals(LocalDateTime.of(2026, 11, 3, 11, 0), chineseSep.end)

        val emDash = ExamTimeParser.parseInterval("2026-12-01 18:30—20:30")!!
        assertEquals(LocalDateTime.of(2026, 12, 1, 18, 30), emDash.start)
        assertEquals(LocalDateTime.of(2026, 12, 1, 20, 30), emDash.end)

        val dateOnly = ExamTimeParser.parseInterval("2026-09-10")!!
        assertEquals(LocalDateTime.of(2026, 9, 10, 0, 0), dateOnly.start)
        assertEquals(LocalDateTime.of(2026, 9, 10, 23, 59), dateOnly.end)

        assertNull(ExamTimeParser.parseInterval("待定"))
        assertNull(ExamTimeParser.parseInterval("2026-13-45(10:00-12:00)"))
    }

    @Test
    fun `isFinished evaluates in Asia Shanghai timezone`() {
        val examTime = "2026-09-09(14:00-15:50)"
        val duringExam = ZonedDateTime.of(2026, 9, 9, 15, 49, 0, 0, ExamTimeParser.SHANGHAI_ZONE)
        val afterExam = ZonedDateTime.of(2026, 9, 9, 15, 51, 0, 0, ExamTimeParser.SHANGHAI_ZONE)

        assertFalse(ExamTimeParser.isFinished(examTime, now = duringExam))
        assertTrue(ExamTimeParser.isFinished(examTime, now = afterExam))
        assertFalse(ExamTimeParser.isFinished("时间待定", now = afterExam))
    }

    @Test
    fun `sortExamsByTime sorts parsed exams and keeps unparseable exams at the end`() {
        val e1 = Exam("1", "高数", "2026-09-12(09:00-11:00)", "B101", "1")
        val e2 = Exam("2", "英语", "2026-09-08(14:00-16:00)", "B102", "2")
        val eUnparsed1 = Exam("3", "体育", "待通知", "操场", "")
        val eUnparsed2 = Exam("4", "实验", "", "实验室", "")

        val asc = ExamTimeParser.sortExamsByTime(listOf(e1, eUnparsed1, e2, eUnparsed2), descending = false)
        assertEquals(listOf("2", "1", "3", "4"), asc.map { it.id })

        val desc = ExamTimeParser.sortExamsByTime(listOf(e1, eUnparsed1, e2, eUnparsed2), descending = true)
        assertEquals(listOf("1", "2", "3", "4"), desc.map { it.id })
    }
}
