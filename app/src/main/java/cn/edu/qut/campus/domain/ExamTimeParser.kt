package cn.edu.qut.campus.domain

import cn.edu.qut.campus.data.model.Exam
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * 考试时间解析、结束判定（Asia/Shanghai 时区）与稳定排序（纯 Kotlin）。
 *
 * 支持格式：
 * - "2026-09-09(14:00-15:50)"
 * - "2026-9-5(8:30-10:30)"（单数字月/日/小时）
 * - "2026-09-09 14:00~15:50" / "14:00至15:50" / "14:00—15:50"
 * - 仅有日期 "2026-09-09"（默认 00:00 ~ 23:59）
 */
object ExamTimeParser {

    val SHANGHAI_ZONE: ZoneId = ZoneId.of("Asia/Shanghai")

    private val DATE_REGEX = Regex("""(\d{4})-(\d{1,2})-(\d{1,2})""")
    private val TIME_RANGE_REGEX = Regex("""(\d{1,2}):(\d{2})\s*[-~至—]\s*(\d{1,2}):(\d{2})""")
    private val SINGLE_TIME_REGEX = Regex("""(\d{1,2}):(\d{2})""")

    data class ExamInterval(
        val start: LocalDateTime,
        val end: LocalDateTime
    )

    fun parseInterval(examTime: String): ExamInterval? {
        val dateMatch = DATE_REGEX.find(examTime) ?: return null
        val date = try {
            LocalDate.of(
                dateMatch.groupValues[1].toInt(),
                dateMatch.groupValues[2].toInt(),
                dateMatch.groupValues[3].toInt()
            )
        } catch (_: Exception) {
            return null
        }

        val rangeMatch = TIME_RANGE_REGEX.find(examTime)
        if (rangeMatch != null) {
            return try {
                val startTime = LocalTime.of(
                    rangeMatch.groupValues[1].toInt(),
                    rangeMatch.groupValues[2].toInt()
                )
                val endTime = LocalTime.of(
                    rangeMatch.groupValues[3].toInt(),
                    rangeMatch.groupValues[4].toInt()
                )
                ExamInterval(
                    start = LocalDateTime.of(date, startTime),
                    end = LocalDateTime.of(date, endTime)
                )
            } catch (_: Exception) {
                null
            }
        }

        val singleMatch = SINGLE_TIME_REGEX.find(examTime)
        if (singleMatch != null) {
            return try {
                val startTime = LocalTime.of(
                    singleMatch.groupValues[1].toInt(),
                    singleMatch.groupValues[2].toInt()
                )
                ExamInterval(
                    start = LocalDateTime.of(date, startTime),
                    end = LocalDateTime.of(date, LocalTime.of(23, 59))
                )
            } catch (_: Exception) {
                null
            }
        }

        return ExamInterval(
            start = LocalDateTime.of(date, LocalTime.MIDNIGHT),
            end = LocalDateTime.of(date, LocalTime.of(23, 59))
        )
    }

    fun parseStartTime(examTime: String): LocalDateTime? = parseInterval(examTime)?.start

    fun parseEndTime(examTime: String): LocalDateTime? = parseInterval(examTime)?.end

    /** 以北京时间（Asia/Shanghai）判断考试是否已结束 */
    fun isFinished(
        examTime: String,
        now: ZonedDateTime = ZonedDateTime.now(SHANGHAI_ZONE)
    ): Boolean {
        val end = parseEndTime(examTime) ?: return false
        return end.atZone(SHANGHAI_ZONE).isBefore(now)
    }

    /** 稳定排序：已解析的按开始时间排序（同时间按 id），未解析的原顺序置于末尾 */
    fun sortExamsByTime(exams: List<Exam>, descending: Boolean): List<Exam> {
        val withTime = exams.map { it to parseStartTime(it.examTime) }
        val parsed = withTime.filter { it.second != null }
        val unparsed = withTime.filter { it.second == null }
        val comparator = (if (descending) {
            compareByDescending<Pair<Exam, LocalDateTime?>> { it.second }
        } else {
            compareBy<Pair<Exam, LocalDateTime?>> { it.second }
        }).thenBy { it.first.id }
        return parsed.sortedWith(comparator).map { it.first } + unparsed.map { it.first }
    }
}
