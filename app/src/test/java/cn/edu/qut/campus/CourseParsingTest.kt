package cn.edu.qut.campus

import cn.edu.qut.campus.data.model.Course
import cn.edu.qut.campus.data.model.cleanClassroom
import cn.edu.qut.campus.domain.WeekParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CourseParsingTest {

    @Test
    fun `parses standard continuous range`() {
        assertEquals((1..16).toList(), WeekParser.parseWeeks("1-16周"))
        assertEquals((1..16).toList(), Course.parseWeeks("1-16周"))
    }

    @Test
    fun `parses mixed ranges with odd and even parity`() {
        assertEquals(listOf(4, 5, 6, 8, 10, 12), WeekParser.parseWeeks("4-6周,8-12周(双)"))
        assertEquals(listOf(7, 9, 11, 13), WeekParser.parseWeeks("7-13周(单)"))
    }

    @Test
    fun `parses prefix Di and inline parity forms`() {
        assertEquals(listOf(5, 6, 7, 8, 9, 10), WeekParser.parseWeeks("第5-10周"))
        assertEquals(listOf(5), WeekParser.parseWeeks("5周(单)"))
        assertEquals(emptyList<Int>(), WeekParser.parseWeeks("5周(双)"))
        assertEquals(listOf(1, 3, 5, 7, 9, 11, 13, 15), WeekParser.parseWeeks("1-16单周"))
        assertEquals(listOf(2, 4, 6, 8, 10, 12, 14, 16), WeekParser.parseWeeks("1-16双周"))
        assertEquals(listOf(3), WeekParser.parseWeeks("第3周"))
    }

    @Test
    fun `normalizes fullwidth punctuation and Chinese separators`() {
        assertEquals(
            listOf(1, 3, 5, 8, 10),
            WeekParser.parseWeeks("1～5周（单），8、10周")
        )
        assertEquals(
            listOf(2, 3, 4, 6, 7, 8),
            WeekParser.parseWeeks("2至4周；6~8周")
        )
        assertEquals(listOf(1, 2, 3), WeekParser.parseWeeks("１－３周"))
    }

    @Test
    fun `discards malformed tokens without fabricating week 1`() {
        assertTrue(WeekParser.parseWeeks("").isEmpty())
        assertTrue(WeekParser.parseWeeks("   ").isEmpty())
        assertTrue(WeekParser.parseWeeks("abc-def").isEmpty())
        assertTrue(WeekParser.parseWeeks("-5周").isEmpty())
        assertTrue(WeekParser.parseWeeks("5-周").isEmpty())
        assertTrue(WeekParser.parseWeeks("10-5周").isEmpty())
        assertTrue(WeekParser.parseWeeks("0周").isEmpty())
        assertTrue(WeekParser.parseWeeks("35周").isEmpty())
        assertTrue(WeekParser.parseWeeks("第周").isEmpty())
        // 混合非法与合法片段：仅保留合法部分
        assertEquals(listOf(8, 9), WeekParser.parseWeeks("abc-def,8-9周,0-2周"))
    }

    @Test
    fun `caps ranges at MAX_WEEK`() {
        assertEquals(listOf(28, 29, 30), WeekParser.parseWeeks("28-35周"))
    }

    @Test
    fun `cleanClassroom removes campus prefixes consistently`() {
        assertEquals("B203", cleanClassroom("黄岛校区-B203"))
        assertEquals("A105", cleanClassroom("市北校区-A105"))
        assertEquals("C301", cleanClassroom("嘉陵江路校区-C301"))
        assertEquals("D402", cleanClassroom("临沂校区-D402"))
        assertEquals("", cleanClassroom(""))
    }
}
