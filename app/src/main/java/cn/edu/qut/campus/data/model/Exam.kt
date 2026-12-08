package cn.edu.qut.campus.data.model

import androidx.compose.runtime.Immutable
import cn.edu.qut.campus.domain.ExamTimeParser

@Immutable
data class Exam(
    val id: String,
    val courseName: String,
    val examTime: String, // 如 2026-09-09(14:00-15:50)
    val classroom: String, // 如 B205
    val seatNumber: String, // 如 2
    val campus: String = ""
) {
    /** 以北京时间（Asia/Shanghai）判断考试是否已结束 */
    val isFinished: Boolean
        get() = ExamTimeParser.isFinished(examTime)
}
