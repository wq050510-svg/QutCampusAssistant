package cn.edu.qut.campus.data.network

import cn.edu.qut.campus.data.model.AcademicModule
import cn.edu.qut.campus.data.model.AcademicOverview
import cn.edu.qut.campus.data.model.AcademicProgress
import cn.edu.qut.campus.data.model.Course
import cn.edu.qut.campus.data.model.Exam
import cn.edu.qut.campus.data.model.Grade
import cn.edu.qut.campus.domain.WeekParser
import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject

/**
 * 正方教务 V9 接口 JSON / HTML 解析器（纯 Kotlin，无 Android 依赖）。
 *
 * 所有 Gson 读取均通过 [optString] / [optDouble] / [optInt] / [optArray] 守卫 JsonNull 与空字符串，
 * 避免单个缺失字段导致整页课表、成绩或考试解析失败。
 */
object ZhengFangParser {

    private val gson = Gson()

    /** 莫兰迪/马卡龙护眼课程柔和配色 */
    val COURSE_COLORS = listOf(
        "#4DB6AC", // 湖水青
        "#64B5F6", // 天空蓝
        "#9575CD", // 优雅紫
        "#FF8A65", // 珊瑚橘
        "#81C784", // 薄荷绿
        "#FFB74D", // 温暖杏
        "#BA68C8", // 丁香紫
        "#4DD0E1", // 清透青
        "#A1887F", // 柔和棕
        "#F06292"  // 樱花粉
    )

    private val PERIOD_RANGE_REGEX = Regex("""(\d+)(?:\s*[-~至]\s*(\d+))?""")
    private val HTML_TAG_REGEX = Regex("""<[^>]*>""")
    private val DIV_TAG_REGEX = Regex("""<(/?)div\b[^>]*>""", RegexOption.IGNORE_CASE)
    private val ALERT_BOX_OPEN_REGEX = Regex("""<div\b[^>]*\b(?:class|id)\s*=\s*["'][^"']*alertBox[^"']*["'][^>]*>""", RegexOption.IGNORE_CASE)

    private val STUDENT_NAME_HTML_REGEX = Regex("""(?:style="[^"]*">|>)\s*([^<>\s\u00a0&]+)\s*(?:&nbsp;)?\s*同学""")
    private val STUDENT_NAME_FALLBACK_REGEX = Regex("""([^<>\s\u00a0&]+)\s*同学""")
    private val AUDIT_TIME_REGEX = Regex("""统计时间[^\d]*(\d{4}-\d{2}-\d{2}\s+\d{2}:\d{2}:\d{2})""")
    private val GPA_FONT_REGEX = Regex("""GPA[）\)]\s*[:：]?\s*<font[^>]*>\s*([0-9\.]+)""")
    private val GPA_PLAIN_REGEX = Regex("""GPA[）\)]\s*[:：]?\s*([0-9\.]+)""")
    private val PLANNED_COURSES_REGEX = Regex("""计划总课程[^\d]*(\d+)""")
    private val PASSED_COURSES_REGEX = Regex("""(?<!未)通过[^\d]*(\d+)""")
    private val FAILED_COURSES_REGEX = Regex("""未通过[^\d]*(\d+)""")
    private val UNSTUDIED_COURSES_REGEX = Regex("""未修[^\d]*(\d+)""")
    private val STUDYING_COURSES_REGEX = Regex("""在读[^\d]*(\d+)""")

    private val MODULE_PATTERN = Regex(
        """"([^"&]+)&nbsp;"\s*\+\s*\$\.i18n\.get\('yqxf'\)[^:]*:([0-9\.]*)&nbsp;"\s*\+\s*\$\.i18n\.get\('hdxf'\)[^:]*:([0-9\.]*)&nbsp;&nbsp;"\s*\+\s*\$\.i18n\.get\('whdxf'\)[^:]*:([0-9\.]*)&nbsp;""""
    )

    private val ROOT_PLAN_KEYWORDS = listOf("指导教学计划", "培养方案", "教学计划", "毕业")

    fun getColorForCourse(name: String): String {
        val index = (name.hashCode() % COURSE_COLORS.size + COURSE_COLORS.size) % COURSE_COLORS.size
        return COURSE_COLORS[index]
    }

    // ------------------------------------------------------------------
    // 安全 Gson 扩展：统一守卫 null / JsonNull / 非基本类型 / 空字符串
    // ------------------------------------------------------------------

    fun JsonObject.optString(key: String, default: String = ""): String {
        val elem = get(key) ?: return default
        if (elem.isJsonNull || !elem.isJsonPrimitive) return default
        return runCatching { elem.asString }.getOrDefault(default)
    }

    fun JsonObject.optDouble(key: String, default: Double = 0.0): Double {
        val elem = get(key) ?: return default
        if (elem.isJsonNull || !elem.isJsonPrimitive) return default
        val prim = elem.asJsonPrimitive
        if (prim.isNumber) {
            return runCatching { prim.asDouble }.getOrDefault(default)
        }
        val raw = runCatching { prim.asString.trim() }.getOrDefault("")
        return if (raw.isEmpty()) default else raw.toDoubleOrNull() ?: default
    }

    fun JsonObject.optInt(key: String, default: Int = 0): Int {
        val elem = get(key) ?: return default
        if (elem.isJsonNull || !elem.isJsonPrimitive) return default
        val prim = elem.asJsonPrimitive
        if (prim.isNumber) {
            return runCatching { prim.asInt }.getOrDefault(default)
        }
        val raw = runCatching { prim.asString.trim() }.getOrDefault("")
        return if (raw.isEmpty()) default else raw.toIntOrNull() ?: default
    }

    fun JsonObject.optArray(key: String): JsonArray? {
        val elem = get(key) ?: return null
        if (elem.isJsonNull || !elem.isJsonArray) return null
        return elem.asJsonArray
    }

    /** 解析节次范围字符串（如 "5-6"、"3"、"1~2"、"7至8"、"第3-4节"） */
    fun parsePeriodRange(jcs: String): Pair<Int, Int> {
        val match = PERIOD_RANGE_REGEX.find(jcs) ?: return 1 to 1
        val start = match.groupValues[1].toIntOrNull()?.coerceIn(1, 12) ?: 1
        val endStr = match.groupValues[2]
        val end = if (endStr.isNotEmpty()) {
            endStr.toIntOrNull()?.coerceIn(start, 12) ?: start
        } else {
            start
        }
        return start to end
    }

    /** 清理学业页面抓取的学生姓名中的 HTML 碎片（全 App 唯一清洗入口） */
    fun cleanStudentName(raw: String): String {
        if (raw.isBlank()) return ""
        return raw
            .replace(HTML_TAG_REGEX, "")
            .replace("bold\">", "")
            .replace("&nbsp;", "")
            .replace("\u00a0", "")
            .replace(">", "")
            .replace("\"", "")
            .replace("'", "")
            .trim()
    }

    private fun entityKeyPrefix(obj: JsonObject, fallbackName: String): String {
        val kchId = obj.optString("kch_id").trim()
        val jxbId = obj.optString("jxb_id").trim()
        val ids = listOf(kchId, jxbId).filter { it.isNotEmpty() }
        return if (ids.isNotEmpty()) ids.joinToString("_") else fallbackName
    }

    // ------------------------------------------------------------------
    // 课表 JSON 解析
    // ------------------------------------------------------------------

    fun parseScheduleJson(jsonStr: String): Result<List<Course>> {
        if (!jsonStr.trim().startsWith("{")) {
            return Result.failure(IllegalStateException("课表获取失败，教务系统会话可能已过期"))
        }
        val root = runCatching { gson.fromJson(jsonStr, JsonObject::class.java) }.getOrNull()
            ?: return Result.failure(IllegalStateException("课表数据格式错误"))

        if (!root.has("kbList") && !root.has("sjkList")) {
            return Result.failure(
                IllegalStateException("教务系统未返回课表数据，可能接口已调整或登录已过期")
            )
        }

        val courses = mutableListOf<Course>()

        val kbList = root.optArray("kbList")
        if (kbList != null) {
            for (elem in kbList) {
                if (!elem.isJsonObject) continue
                val obj = elem.asJsonObject
                val name = obj.optString("kcmc").trim()
                if (name.isEmpty()) continue
                val room = obj.optString("cdmc").trim()
                val teacher = obj.optString("xm").trim()
                val dayOfWeek = obj.optInt("xqj", 1).coerceIn(1, 7)
                val jcs = obj.optString("jcs").trim()
                val (startPeriod, endPeriod) = parsePeriodRange(jcs)
                val zcd = obj.optString("zcd").trim()
                val xf = obj.optDouble("xf", 0.0)
                val cxbj = obj.optString("cxbj").trim() == "1"
                val keyPrefix = entityKeyPrefix(obj, name)

                courses.add(
                    Course(
                        id = "${keyPrefix}_${dayOfWeek}_${startPeriod}-${endPeriod}_${zcd}",
                        name = name,
                        classroom = room,
                        teacher = teacher,
                        dayOfWeek = dayOfWeek,
                        startPeriod = startPeriod,
                        endPeriod = endPeriod,
                        weeksDescription = zcd,
                        weeksList = WeekParser.parseWeeks(zcd),
                        credit = xf,
                        isRetake = cxbj,
                        isPractice = false,
                        colorHex = getColorForCourse(name)
                    )
                )
            }
        }

        val sjkList = root.optArray("sjkList")
        if (sjkList != null) {
            for (elem in sjkList) {
                if (!elem.isJsonObject) continue
                val obj = elem.asJsonObject
                val name = obj.optString("kcmc").trim()
                if (name.isEmpty()) continue
                val teacher = obj.optString("jsxm").trim()
                val zcd = obj.optString("qsjsz").trim()
                val xf = obj.optDouble("xf", 0.0)
                val keyPrefix = entityKeyPrefix(obj, name)

                courses.add(
                    Course(
                        id = "practice_${keyPrefix}_$zcd",
                        name = name,
                        classroom = "实践/线上环节",
                        teacher = teacher,
                        dayOfWeek = 7,
                        startPeriod = 11,
                        endPeriod = 12,
                        weeksDescription = zcd,
                        weeksList = WeekParser.parseWeeks(zcd),
                        credit = xf,
                        isRetake = false,
                        isPractice = true,
                        colorHex = getColorForCourse(name)
                    )
                )
            }
        }

        return Result.success(courses)
    }

    // ------------------------------------------------------------------
    // 成绩 JSON 解析
    // ------------------------------------------------------------------

    fun parseGradesJson(jsonStr: String): Result<List<Grade>> {
        if (!jsonStr.trim().startsWith("{")) {
            return Result.failure(IllegalStateException("成绩获取失败，教务系统会话可能已过期"))
        }
        val root = runCatching { gson.fromJson(jsonStr, JsonObject::class.java) }.getOrNull()
            ?: return Result.failure(IllegalStateException("成绩数据格式错误"))

        if (!root.has("items") && !root.has("totalResult")) {
            return Result.failure(
                IllegalStateException("教务系统未返回成绩数据，可能接口已调整或登录已过期")
            )
        }

        val items = root.optArray("items")
        val grades = mutableListOf<Grade>()
        if (items != null) {
            for (elem in items) {
                if (!elem.isJsonObject) continue
                val obj = elem.asJsonObject
                val name = obj.optString("kcmc").trim()
                if (name.isEmpty()) continue
                // bfzcj 为空字符串时回退到 cj（如等级制课程「优秀」「合格」仅写在 cj 字段）
                val cj = obj.optString("bfzcj").trim().ifBlank { obj.optString("cj").trim() }
                val scoreNum = cj.toDoubleOrNull() ?: 0.0
                val jd = obj.optDouble("jd", 0.0)
                val xf = obj.optDouble("xf", 0.0)
                val kcxzmc = obj.optString("kcxzmc").trim()
                val xnmmc = obj.optString("xnmmc").trim()
                val xqmmc = obj.optString("xqmmc").trim()
                val ksxz = obj.optString("ksxz").trim().ifEmpty { "正常考试" }
                val jgmc = obj.optString("jgmc").trim()
                val keyPrefix = entityKeyPrefix(obj, name)

                grades.add(
                    Grade(
                        id = "${keyPrefix}_${xnmmc}_${xqmmc}_$ksxz",
                        courseName = name,
                        score = cj,
                        scoreNumber = scoreNum,
                        gradePoint = jd,
                        credit = xf,
                        courseType = kcxzmc,
                        academicYear = xnmmc,
                        semester = xqmmc,
                        examNature = ksxz,
                        college = jgmc
                    )
                )
            }
        }
        return Result.success(grades)
    }

    // ------------------------------------------------------------------
    // 考试安排 JSON 解析
    // ------------------------------------------------------------------

    fun parseExamsJson(jsonStr: String): Result<List<Exam>> {
        if (!jsonStr.trim().startsWith("{")) {
            return Result.failure(IllegalStateException("考试安排获取失败，教务系统会话可能已过期"))
        }
        val root = runCatching { gson.fromJson(jsonStr, JsonObject::class.java) }.getOrNull()
            ?: return Result.failure(IllegalStateException("考试数据格式错误"))

        if (!root.has("items") && !root.has("totalResult")) {
            return Result.failure(
                IllegalStateException("教务系统未返回考试数据，可能接口已调整或登录已过期")
            )
        }

        val items = root.optArray("items")
        val exams = mutableListOf<Exam>()
        if (items != null) {
            for (elem in items) {
                if (!elem.isJsonObject) continue
                val obj = elem.asJsonObject
                val name = obj.optString("kcmc").trim()
                if (name.isEmpty()) continue
                val time = obj.optString("kssj").trim()
                val room = obj.optString("cdmc").trim()
                val seat = obj.optString("zwh").trim()
                val campus = obj.optString("xqmc").trim()
                val keyPrefix = entityKeyPrefix(obj, name)

                exams.add(
                    Exam(
                        id = "${keyPrefix}_$time",
                        courseName = name,
                        examTime = time,
                        classroom = room,
                        seatNumber = seat,
                        campus = campus
                    )
                )
            }
        }
        return Result.success(exams)
    }

    // ------------------------------------------------------------------
    // 学业审核 HTML + 必修/选修分项 GPA JSON 解析
    // ------------------------------------------------------------------

    /**
     * 精确截取页面内的 alertBox 区块（配对嵌套 div 标签），
     * 避免正文外脚本/表格中的数字误匹配成「通过课程数」或「GPA」。
     */
    internal fun extractAlertBoxBlock(html: String): String {
        val openMatch = ALERT_BOX_OPEN_REGEX.find(html)
        if (openMatch != null) {
            var depth = 0
            for (tag in DIV_TAG_REGEX.findAll(html, openMatch.range.first)) {
                val isClosing = tag.groupValues[1] == "/"
                if (isClosing) depth-- else depth++
                if (depth == 0) {
                    return html.substring(openMatch.range.first, tag.range.last + 1)
                }
            }
            // 未闭合时最多截取到下一个 <script 之前
            val scriptIdx = html.indexOf("<script", openMatch.range.first, ignoreCase = true)
            return if (scriptIdx > openMatch.range.first) {
                html.substring(openMatch.range.first, scriptIdx)
            } else {
                html.substring(openMatch.range.first)
            }
        }

        // 若页面标记了 alertBox 但不是 <div>（例如 <td>/<section>），截取 alertBox 到 <script 前
        val idx = html.indexOf("alertBox", ignoreCase = true)
        if (idx < 0) return ""
        val scriptIdx = html.indexOf("<script", idx, ignoreCase = true)
        return if (scriptIdx > idx) html.substring(idx, scriptIdx) else html.substring(idx)
    }

    fun parseAcademicProgress(html: String, kczxJson: String): AcademicProgress {
        var studentName = ""
        var auditTime = ""
        var officialGpa = 0.0
        var totalPlannedCourses = 0
        var passedCourses = 0
        var failedCourses = 0
        var unstudiedCourses = 0
        var studyingCourses = 0

        // 严格限定在 alertBox 区块内匹配统计数字与姓名
        val alertBox = extractAlertBoxBlock(html)
        if (alertBox.isNotEmpty()) {
            (STUDENT_NAME_HTML_REGEX.find(alertBox) ?: STUDENT_NAME_FALLBACK_REGEX.find(alertBox))?.let {
                studentName = cleanStudentName(it.groupValues[1])
            }
            AUDIT_TIME_REGEX.find(alertBox)?.let {
                auditTime = it.groupValues[1].trim()
            }
            (GPA_FONT_REGEX.find(alertBox) ?: GPA_PLAIN_REGEX.find(alertBox))?.let {
                officialGpa = it.groupValues[1].toDoubleOrNull() ?: 0.0
            }
            PLANNED_COURSES_REGEX.find(alertBox)?.let {
                totalPlannedCourses = it.groupValues[1].toIntOrNull() ?: 0
            }
            PASSED_COURSES_REGEX.find(alertBox)?.let {
                passedCourses = it.groupValues[1].toIntOrNull() ?: 0
            }
            FAILED_COURSES_REGEX.find(alertBox)?.let {
                failedCourses = it.groupValues[1].toIntOrNull() ?: 0
            }
            UNSTUDIED_COURSES_REGEX.find(alertBox)?.let {
                unstudiedCourses = it.groupValues[1].toIntOrNull() ?: 0
            }
            STUDYING_COURSES_REGEX.find(alertBox)?.let {
                studyingCourses = it.groupValues[1].toIntOrNull() ?: 0
            }
        }

        // 解析培养方案各模块学分
        val modules = mutableListOf<AcademicModule>()
        val seen = mutableSetOf<String>()

        for (match in MODULE_PATTERN.findAll(html)) {
            val name = match.groupValues[1].replace("\u00a0", "").trim()
            val yq = match.groupValues[2].toDoubleOrNull() ?: 0.0
            val hd = match.groupValues[3].toDoubleOrNull() ?: 0.0
            val whd = match.groupValues[4].toDoubleOrNull() ?: 0.0

            if (name.isNotEmpty() && seen.add(name)) {
                modules.add(AcademicModule(name, yq, hd, whd))
            }
        }

        // 通用识别毕业总学分根节点（不依赖任何专业名硬编码）：
        // 1. 优先匹配含「指导教学计划 / 培养方案 / 教学计划 / 毕业」且要求学分 > 0 的最大节点
        // 2. 兜底取要求学分最大的顶层模块节点
        val rootPlanNode = modules
            .filter { mod -> mod.requiredCredits > 0.0 && ROOT_PLAN_KEYWORDS.any { mod.name.contains(it) } }
            .maxByOrNull { it.requiredCredits }
            ?: modules.filter { it.requiredCredits > 0.0 }.maxByOrNull { it.requiredCredits }

        val totalRequiredCredits = rootPlanNode?.requiredCredits ?: 0.0
        val totalEarnedCredits = rootPlanNode?.earnedCredits ?: 0.0
        val totalRemainingCredits = rootPlanNode?.unearnedCredits ?: 0.0

        // 解析必修 / 选修分项 GPA
        var compulsoryGpa = 0.0
        var electiveGpa = 0.0
        if (kczxJson.isNotBlank()) {
            runCatching {
                val root = gson.fromJson(kczxJson, JsonObject::class.java)
                val items = root?.optArray("items")
                if (items != null) {
                    for (el in items) {
                        if (!el.isJsonObject) continue
                        val obj = el.asJsonObject
                        val mc = obj.optString("kcxzmc").trim()
                        val gpaVal = obj.optDouble("gpa", 0.0)
                        if (mc == "必修") compulsoryGpa = gpaVal
                        if (mc == "选修") electiveGpa = gpaVal
                    }
                }
            }
        }

        val overview = AcademicOverview(
            studentName = studentName,
            officialGpa = officialGpa,
            compulsoryGpa = compulsoryGpa,
            electiveGpa = electiveGpa,
            totalPlannedCourses = totalPlannedCourses,
            passedCourses = passedCourses,
            failedCourses = failedCourses,
            unstudiedCourses = unstudiedCourses,
            studyingCourses = studyingCourses,
            totalRequiredCredits = totalRequiredCredits,
            totalEarnedCredits = totalEarnedCredits,
            totalRemainingCredits = totalRemainingCredits,
            auditTime = auditTime
        )

        return AcademicProgress(overview = overview, modules = modules)
    }
}
