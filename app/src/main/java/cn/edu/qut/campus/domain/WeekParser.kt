package cn.edu.qut.campus.domain

/**
 * 正方教务周次描述解析器（纯 Kotlin，无 Android 依赖）。
 *
 * 支持常见与非常规写法：
 * - "1-16周"、"4-6周,8-12周(双)"、"7-13周(单)"
 * - "第3周"、"第5-10周"、"5周(单)"、"1-16单周"、"2-16双周"
 * - 全角标点（（）、，、～、至 等）与多余空白
 * - 非法片段直接丢弃，绝不伪造第 1 周
 */
object WeekParser {

    /** 学期最多按 30 周处理，防止异常数据构造超大区间 */
    const val MAX_WEEK = 30

    private val TOKEN_REGEX = Regex("""^(\d+)(?:-(\d+))?(?:\(?(单|双)\)?)?$""")
    private val STRIP_NOISE_REGEX = Regex("""[第周\s]+""")

    fun parseWeeks(raw: String, maxWeek: Int = MAX_WEEK): List<Int> {
        if (raw.isBlank() || maxWeek < 1) return emptyList()

        val normalized = normalizePunctuation(raw)
        val result = mutableSetOf<Int>()

        for (rawPart in normalized.split(',')) {
            val cleaned = rawPart.replace(STRIP_NOISE_REGEX, "")
            if (cleaned.isEmpty()) continue

            val match = TOKEN_REGEX.matchEntire(cleaned) ?: continue
            val start = match.groupValues[1].toIntOrNull() ?: continue
            val endStr = match.groupValues[2]
            val end = if (endStr.isEmpty()) start else (endStr.toIntOrNull() ?: continue)
            val parity = match.groupValues[3]

            // 丢弃 0、负数、倒挂区间（如 10-5）以及完全越界的周次
            if (start < 1 || end < start || start > maxWeek) continue
            val clampedEnd = end.coerceAtMost(maxWeek)

            for (w in start..clampedEnd) {
                when (parity) {
                    "单" -> if (w % 2 != 0) result.add(w)
                    "双" -> if (w % 2 == 0) result.add(w)
                    else -> result.add(w)
                }
            }
        }
        return result.sorted()
    }

    private fun normalizePunctuation(input: String): String {
        val sb = StringBuilder(input.length)
        for (ch in input) {
            when (ch) {
                '（' -> sb.append('(')
                '）' -> sb.append(')')
                '，', '、', '；', ';' -> sb.append(',')
                '~', '～', '至', '—', '–', '－' -> sb.append('-')
                in '０'..'９' -> sb.append(('0'.code + (ch.code - '０'.code)).toChar())
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }
}
