package cn.edu.qut.campus

import cn.edu.qut.campus.data.model.Grade
import cn.edu.qut.campus.domain.GradeCalculator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GradeLogicTest {

    private fun grade(
        id: String,
        name: String,
        score: String,
        year: String = "2025-2026",
        sem: String = "1",
        nature: String = "正常考试",
        credit: Double = 2.0,
        type: String = "必修"
    ): Grade = Grade(
        id = id,
        courseName = name,
        score = score,
        scoreNumber = score.toDoubleOrNull() ?: 0.0,
        gradePoint = 0.0,
        credit = credit,
        courseType = type,
        academicYear = year,
        semester = sem,
        examNature = nature
    )

    @Test
    fun `isPassed handles numeric scores including 0_00 regression`() {
        assertFalse(GradeCalculator.isPassed("0.00", 0.0))
        assertFalse(GradeCalculator.isPassed("0", 0.0))
        assertFalse(GradeCalculator.isPassed("59.5", 59.5))
        assertFalse(GradeCalculator.isPassed("-1", -1.0))
        assertTrue(GradeCalculator.isPassed("60", 60.0))
        assertTrue(GradeCalculator.isPassed("60.0", 60.0))
        assertTrue(GradeCalculator.isPassed("95.5", 95.5))
    }

    @Test
    fun `isPassed matches F exactly and recognizes Chinese grade labels`() {
        assertFalse(GradeCalculator.isPassed("F", 0.0))
        assertFalse(GradeCalculator.isPassed("f", 0.0))
        // 不再使用子串 contains("F")，避免误伤含字母 f 的描述
        assertTrue(GradeCalculator.isPassed("Pass(Full)", 0.0))

        assertTrue(GradeCalculator.isPassed("优秀", 0.0))
        assertTrue(GradeCalculator.isPassed("良好", 0.0))
        assertTrue(GradeCalculator.isPassed("合格", 0.0))
        assertTrue(GradeCalculator.isPassed("免修", 0.0))

        assertFalse(GradeCalculator.isPassed("不及格", 0.0))
        assertFalse(GradeCalculator.isPassed("不合格", 0.0))
        assertFalse(GradeCalculator.isPassed("缺考", 0.0))
        assertFalse(GradeCalculator.isPassed("缓考", 0.0))
        assertFalse(GradeCalculator.isPassed("违纪", 0.0))
        assertFalse(GradeCalculator.isPassed("", 0.0))
    }

    @Test
    fun `isElective classifies xuanxiu renxuan and gongxuan accurately`() {
        assertTrue(GradeCalculator.isElective("专业选修课"))
        assertTrue(GradeCalculator.isElective("通识任选"))
        assertTrue(GradeCalculator.isElective("公选课"))
        assertFalse(GradeCalculator.isElective("专业必修课"))
        assertTrue(GradeCalculator.isCompulsory("专业必修课"))
    }

    @Test
    fun `deduplicateGrades preserves distinct normal-exam courses across semesters`() {
        val pe1 = grade("pe1", "大学体育", "85", year = "2024-2025", sem = "1", credit = 1.0)
        val pe2 = grade("pe2", "大学体育", "88", year = "2024-2025", sem = "2", credit = 1.0)
        val pe3 = grade("pe3", "大学体育", "90", year = "2025-2026", sem = "1", credit = 1.0)

        val deduped = GradeCalculator.deduplicateGrades(listOf(pe1, pe2, pe3))
        assertEquals(3, deduped.size)
        assertEquals(3.0, deduped.sumOf { it.credit }, 0.001)
    }

    @Test
    fun `deduplicateGrades replaces failed record when passed via makeup or retake`() {
        val failed = grade("m1", "高等数学", "45", year = "2024-2025", sem = "1", nature = "正常考试")
        val makeup = grade("m2", "高等数学", "65", year = "2024-2025", sem = "1", nature = "补考一")

        val res1 = GradeCalculator.deduplicateGrades(listOf(failed, makeup))
        assertEquals(1, res1.size)
        assertEquals("65", res1.first().score)
        assertTrue(res1.first().isPassed)

        val retake = grade("m3", "高等数学", "82", year = "2025-2026", sem = "1", nature = "重修")
        val res2 = GradeCalculator.deduplicateGrades(listOf(failed, retake))
        assertEquals(1, res2.size)
        assertEquals("82", res2.first().score)
    }

    @Test
    fun `deduplicateGrades keeps passed semester and replaces failed semester in multi-semester course`() {
        val pe1Pass = grade("pe1", "大学体育", "85", year = "2024-2025", sem = "1", nature = "正常考试", credit = 1.0)
        val pe2Fail = grade("pe2", "大学体育", "45", year = "2024-2025", sem = "2", nature = "正常考试", credit = 1.0)
        val pe2Retake = grade("pe3", "大学体育", "76", year = "2025-2026", sem = "1", nature = "重修", credit = 1.0)

        val deduped = GradeCalculator.deduplicateGrades(listOf(pe1Pass, pe2Fail, pe2Retake))
        assertEquals(2, deduped.size)
        assertTrue(deduped.all { it.isPassed })
        assertEquals(setOf("85", "76"), deduped.map { it.score }.toSet())
    }

    @Test
    fun `deduplicateGrades collapses multiple failed attempts into one highest failed record`() {
        val f1 = grade("c1", "大学物理", "40", year = "2024-2025", sem = "1", nature = "正常考试")
        val f2 = grade("c2", "大学物理", "52", year = "2024-2025", sem = "1", nature = "补考一")
        val f3 = grade("c3", "大学物理", "55", year = "2025-2026", sem = "1", nature = "重修")

        val deduped = GradeCalculator.deduplicateGrades(listOf(f1, f2, f3))
        assertEquals(1, deduped.size)
        assertEquals("55", deduped.first().score)
        assertFalse(deduped.first().isPassed)
    }
}
