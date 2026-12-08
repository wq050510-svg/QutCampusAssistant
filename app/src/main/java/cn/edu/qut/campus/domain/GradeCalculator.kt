package cn.edu.qut.campus.domain

import cn.edu.qut.campus.data.model.Grade

/**
 * 成绩判定、课程性质分类与重修去重核心逻辑（纯 Kotlin）。
 */
object GradeCalculator {

    private val FAIL_KEYWORDS = listOf(
        "不及格", "不合格", "未通过", "缺考", "作弊", "违纪", "不达标", "缓考", "取消资格"
    )

    private val ELECTIVE_KEYWORDS = listOf("选修", "任选", "公选")

    /**
     * 判定单条成绩是否考核通过：
     * 1. 空字符串 → false
     * 2. 先按数字解析 score（如 "0.00"、"59.5"、"60"、"85.5"）→ num >= 60.0
     * 3. 精确匹配等级 "F"（忽略大小写，不用子串匹配避免误伤含字母 f 的描述）→ false
     * 4. 命中中文挂科/缺考/违纪关键字 → false
     * 5. 其余中文等级（优秀/良好/中等/及格/合格/通过/免修等）→ true
     */
    fun isPassed(score: String, scoreNumber: Double = 0.0): Boolean {
        val s = score.trim()
        if (s.isEmpty()) return false

        s.toDoubleOrNull()?.let { numeric ->
            return numeric >= 60.0
        }

        if (s.equals("F", ignoreCase = true)) return false

        if (FAIL_KEYWORDS.any { s.contains(it, ignoreCase = true) }) {
            return false
        }

        // 若原文非数字且无失败关键字，如 "优秀"、"合格"、"免修"，视为通过；
        // 仅当调用方传入负数异常值且原文仅为未知符号时仍由上面规则保证一致
        return scoreNumber >= 0.0
    }

    /** 判定课程性质是否属于选修类（选修 / 任选 / 公选） */
    fun isElective(courseType: String): Boolean =
        ELECTIVE_KEYWORDS.any { courseType.contains(it) }

    fun isCompulsory(courseType: String): Boolean = !isElective(courseType)

    /** 判定考试性质是否为重修/补考/缓考等非首考记录 */
    fun isRetakeOrMakeup(examNature: String): Boolean {
        val nature = examNature.trim()
        return nature.isNotEmpty() && nature != "正常考试"
    }

    private fun pickBest(records: List<Grade>): Grade {
        val passed = records.filter { isPassed(it.score, it.scoreNumber) }
        val pool = passed.ifEmpty { records }
        return pool.maxWithOrNull(
            compareBy<Grade> { it.scoreNumber }
                .thenBy { it.examNature.contains("重修") }
                .thenBy { it.academicYear }
                .thenBy { it.semester }
        ) ?: records.first()
    }

    /**
     * 成绩去重规则：
     * 1. 不同学期同名的「正常考试」课程（如多学期《大学体育》《形势与政策》）互不覆盖，各自保留；
     *    同一学年同一学期的重复正常考试记录去重保留最优一条。
     * 2. 当存在补考/重修记录时：
     *    - 已通过的独立学期正常考试记录全部保留（除非仅有一条正常考试且无挂科记录，此时重修视为刷分覆盖）；
     *    - 未通过的正常考试与补考/重修合并结算：若重修/补考通过，则以通过成绩覆盖未通过记录；
     *      若均未通过，合并为 1 条最高分未通过记录，避免重复统计挂科门数。
     */
    fun deduplicateGrades(allGrades: List<Grade>): List<Grade> {
        val grouped = allGrades.groupBy { it.courseName }
        val result = mutableListOf<Grade>()

        for ((_, list) in grouped) {
            val (retakeRecords, normalRecords) = list.partition { isRetakeOrMakeup(it.examNature) }

            // 同一学年同一学期的正常考试先收敛为 1 条
            val distinctNormal = normalRecords
                .groupBy { it.academicYear to it.semester }
                .values
                .map { pickBest(it) }

            if (retakeRecords.isEmpty()) {
                // 全是正常考试：不同学期的同名课程均保留（如大学体育 1/2/3/4）
                result.addAll(distinctNormal)
                continue
            }

            val (passedNormal, failedNormal) = distinctNormal.partition { isPassed(it.score, it.scoreNumber) }
            val (passedRetakes, failedRetakes) = retakeRecords.partition { isPassed(it.score, it.scoreNumber) }

            if (failedNormal.isNotEmpty()) {
                // 保留其余已通过学期的正常考试，仅用补考/重修去覆盖挂科记录
                result.addAll(passedNormal)
                if (passedRetakes.isNotEmpty()) {
                    if (failedNormal.size > 1) {
                        val passedByTerm = passedRetakes
                            .groupBy { it.academicYear to it.semester }
                            .values
                            .map { pickBest(it) }
                        result.addAll(passedByTerm)
                    } else {
                        result.add(pickBest(passedRetakes))
                    }
                } else {
                    result.add(pickBest(failedNormal + failedRetakes))
                }
            } else if (passedNormal.size >= 2) {
                // 多个学期已通过的系列课 + 额外重修/补考记录
                result.addAll(passedNormal)
                if (passedRetakes.isNotEmpty()) {
                    result.add(pickBest(passedRetakes))
                } else if (failedRetakes.isNotEmpty()) {
                    result.add(pickBest(failedRetakes))
                }
            } else {
                // 单门课场景（含：挂科无正常考记录只有补考/重修，或单门已过课重修刷分）
                result.add(pickBest(passedNormal + retakeRecords))
            }
        }

        return result.sortedWith(
            compareByDescending<Grade> { it.academicYear }
                .thenByDescending { it.semester }
                .thenBy { it.courseName }
        )
    }
}
