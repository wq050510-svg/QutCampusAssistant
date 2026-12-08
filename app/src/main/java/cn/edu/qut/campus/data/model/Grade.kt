package cn.edu.qut.campus.data.model

import androidx.compose.runtime.Immutable
import cn.edu.qut.campus.domain.GradeCalculator

@Immutable
data class Grade(
    val id: String,
    val courseName: String,
    val score: String, // 68 或 优秀
    val scoreNumber: Double, // 68.0
    val gradePoint: Double, // 绩点 2.30
    val credit: Double, // 学分
    val courseType: String, // 必修 / 选修 / 通识
    val academicYear: String, // 2023-2024
    val semester: String, // 1 或 2
    val examNature: String = "正常考试", // 考试性质: 正常考试 / 补考一 / 重修 / 重修补考
    val college: String = ""
) {
    val isPassed: Boolean
        get() = GradeCalculator.isPassed(score, scoreNumber)

    companion object {
        fun deduplicateGrades(allGrades: List<Grade>): List<Grade> =
            GradeCalculator.deduplicateGrades(allGrades)
    }
}
