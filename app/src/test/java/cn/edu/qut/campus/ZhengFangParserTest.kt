package cn.edu.qut.campus

import cn.edu.qut.campus.data.network.SimpleCookieJar
import cn.edu.qut.campus.data.network.ZhengFangClient
import cn.edu.qut.campus.data.network.ZhengFangParser
import kotlinx.coroutines.test.runTest
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ZhengFangParserTest {

    @Test
    fun `parseScheduleJson guards JsonNull, parses flexible jcs, and includes kch_id jxb_id in keys`() {
        val json = """
            {
              "kbList": [
                {
                  "kch_id": "CS101",
                  "jxb_id": "JXB01",
                  "kcmc": "数据结构",
                  "cdmc": "黄岛校区-B203",
                  "xm": "李老师",
                  "xqj": "3",
                  "jcs": "5~6",
                  "zcd": "1-16周(单)",
                  "xf": "4.0",
                  "cxbj": "0"
                },
                {
                  "kch_id": "CS102",
                  "jxb_id": null,
                  "kcmc": "数据结构",
                  "cdmc": null,
                  "xm": null,
                  "xqj": 3,
                  "jcs": "7",
                  "zcd": "第2-4周",
                  "xf": "",
                  "cxbj": null
                }
              ],
              "sjkList": [
                {
                  "kch_id": "PR01",
                  "kcmc": "课程设计",
                  "jsxm": "王老师",
                  "qsjsz": "17-18周",
                  "xf": 2.0
                }
              ]
            }
        """.trimIndent()

        val result = ZhengFangParser.parseScheduleJson(json)
        assertTrue(result.isSuccess)
        val courses = result.getOrThrow()
        assertEquals(3, courses.size)

        val c1 = courses[0]
        assertTrue(c1.id.startsWith("CS101_JXB01_"))
        assertEquals(3, c1.dayOfWeek)
        assertEquals(5, c1.startPeriod)
        assertEquals(6, c1.endPeriod)
        assertEquals(listOf(1, 3, 5, 7, 9, 11, 13, 15), c1.weeksList)
        assertEquals(4.0, c1.credit, 0.001)

        val c2 = courses[1]
        assertTrue(c2.id.startsWith("CS102_"))
        assertEquals(7, c2.startPeriod)
        assertEquals(7, c2.endPeriod)
        assertEquals("", c2.classroom)
        assertEquals(0.0, c2.credit, 0.001)

        val p1 = courses[2]
        assertTrue(p1.isPractice)
        assertTrue(p1.id.startsWith("practice_PR01_"))
    }

    @Test
    fun `parseGradesJson falls back from empty bfzcj to cj and guards JsonNull`() {
        val json = """
            {
              "totalResult": 2,
              "items": [
                {
                  "kch_id": "PE101",
                  "jxb_id": "J01",
                  "kcmc": "大学体育",
                  "bfzcj": "",
                  "cj": "优秀",
                  "jd": null,
                  "xf": "1.0",
                  "kcxzmc": "必修",
                  "xnmmc": "2025-2026",
                  "xqmmc": "1",
                  "ksxz": ""
                },
                {
                  "kch_id": "MATH01",
                  "kcmc": "高等数学",
                  "bfzcj": "0.00",
                  "cj": "0",
                  "jd": "0.0",
                  "xf": "5.0",
                  "kcxzmc": "必修",
                  "xnmmc": "2025-2026",
                  "xqmmc": "1",
                  "ksxz": "正常考试"
                }
              ]
            }
        """.trimIndent()

        val result = ZhengFangParser.parseGradesJson(json)
        assertTrue(result.isSuccess)
        val grades = result.getOrThrow()
        assertEquals(2, grades.size)

        assertEquals("优秀", grades[0].score)
        assertTrue(grades[0].isPassed)
        assertEquals("正常考试", grades[0].examNature)
        assertTrue(grades[0].id.startsWith("PE101_J01_"))

        assertEquals("0.00", grades[1].score)
        assertFalse(grades[1].isPassed)
    }

    @Test
    fun `parseExamsJson extracts xqmc campus and guards JsonNull`() {
        val json = """
            {
              "totalResult": 1,
              "items": [
                {
                  "kch_id": "CS201",
                  "jxb_id": "J88",
                  "kcmc": "操作系统",
                  "kssj": "2026-09-09(14:00-15:50)",
                  "cdmc": "黄岛校区-B301",
                  "zwh": null,
                  "xqmc": "黄岛校区"
                }
              ]
            }
        """.trimIndent()

        val result = ZhengFangParser.parseExamsJson(json)
        assertTrue(result.isSuccess)
        val exam = result.getOrThrow().single()
        assertEquals("黄岛校区", exam.campus)
        assertEquals("", exam.seatNumber)
        assertTrue(exam.id.startsWith("CS201_J88_"))
    }

    @Test
    fun `parseAcademicProgress scopes regexes to alertBox, avoids negative lookbehind bug, and picks generic root plan`() {
        val html = """
            <html>
            <body>
              <div>页面顶部说明：本系统累计通过 99999 人次</div>
              <div class="alert alert-info alertBox">
                <span style="font-weight: bold">张三&nbsp;同学</span>
                <span>统计时间：2026-05-01 10:20:30</span>
                <span>平均学分绩点（GPA）：<font color="red">3.72</font></span>
                <p>计划总课程 50 门，未通过 2 门，通过 38 门，在读 6 门，未修 4 门</p>
              </div>
              <script>
                var nodes = [
                  "计算机科学与技术指导教学计划&nbsp;" + ${'$'}.i18n.get('yqxf') + ":170.0&nbsp;" + ${'$'}.i18n.get('hdxf') + ":120.5&nbsp;&nbsp;" + ${'$'}.i18n.get('whdxf') + ":49.5&nbsp;",
                  "通识教育平台&nbsp;" + ${'$'}.i18n.get('yqxf') + ":45.0&nbsp;" + ${'$'}.i18n.get('hdxf') + ":45.0&nbsp;&nbsp;" + ${'$'}.i18n.get('whdxf') + ":0.0&nbsp;"
                ];
              </script>
            </body>
            </html>
        """.trimIndent()
        val kczx = """
            {"items":[{"kcxzmc":"必修","gpa":"3.80"},{"kcxzmc":"选修","gpa":3.45}]}
        """.trimIndent()

        val progress = ZhengFangParser.parseAcademicProgress(html, kczx)
        assertEquals("张三", progress.overview.studentName)
        assertEquals("2026-05-01 10:20:30", progress.overview.auditTime)
        assertEquals(3.72, progress.overview.officialGpa, 0.001)
        assertEquals(3.80, progress.overview.compulsoryGpa, 0.001)
        assertEquals(3.45, progress.overview.electiveGpa, 0.001)
        assertEquals(50, progress.overview.totalPlannedCourses)
        // 绝不能被「未通过 2 门」或 alertBox 外的「通过 99999」误匹配！
        assertEquals(38, progress.overview.passedCourses)
        assertEquals(2, progress.overview.failedCourses)
        assertEquals(6, progress.overview.studyingCourses)
        assertEquals(4, progress.overview.unstudiedCourses)
        // 通用识别指导教学计划（无需硬编码「智能建造」）
        assertEquals(170.0, progress.overview.totalRequiredCredits, 0.001)
        assertEquals(120.5, progress.overview.totalEarnedCredits, 0.001)
        assertEquals(49.5, progress.overview.totalRemainingCredits, 0.001)
        assertEquals(2, progress.modules.size)
    }

    @Test
    fun `isAllowedQutHttpsUrl enforces HTTPS and QUT host allowlist`() {
        assertTrue(ZhengFangClient.isAllowedQutHttpsUrl("https://jxgl.qut.edu.cn/jwglxt".toHttpUrl()))
        assertTrue(ZhengFangClient.isAllowedQutHttpsUrl("https://sso.qut.edu.cn/login".toHttpUrl()))
        assertTrue(ZhengFangClient.isAllowedQutHttpsUrl("https://sub.qut.edu.cn/path".toHttpUrl()))

        assertFalse(ZhengFangClient.isAllowedQutHttpsUrl("http://jxgl.qut.edu.cn/jwglxt".toHttpUrl()))
        assertFalse(ZhengFangClient.isAllowedQutHttpsUrl("http://sso.qut.edu.cn/login".toHttpUrl()))
        assertFalse(ZhengFangClient.isAllowedQutHttpsUrl("https://evil-qut.edu.cn/login".toHttpUrl()))
        assertFalse(ZhengFangClient.isAllowedQutHttpsUrl("https://qut.edu.cn.attacker.com/login".toHttpUrl()))
    }

    @Test
    fun `normalizeTrustedQutRedirectUrl upgrades trusted default-port HTTP redirects to HTTPS and rejects untrusted hosts`() {
        val oauthCallback = "http://jxgl.qut.edu.cn/sso/ktiotlogin?status=success&code=ABC".toHttpUrl()
        assertEquals(
            "https://jxgl.qut.edu.cn/sso/ktiotlogin?status=success&code=ABC",
            ZhengFangClient.normalizeTrustedQutRedirectUrl(oauthCallback)?.toString()
        )

        val jwglxtHttp = "http://jxgl.qut.edu.cn/jwglxt".toHttpUrl()
        assertEquals(
            "https://jxgl.qut.edu.cn/jwglxt",
            ZhengFangClient.normalizeTrustedQutRedirectUrl(jwglxtHttp)?.toString()
        )

        val ssoHttps = "https://sso.qut.edu.cn/sso/login?x_started=true".toHttpUrl()
        assertEquals(ssoHttps.toString(), ZhengFangClient.normalizeTrustedQutRedirectUrl(ssoHttps)?.toString())

        // 非白名单域名与非标准 HTTP 端口仍严格拒绝
        assertEquals(null, ZhengFangClient.normalizeTrustedQutRedirectUrl("http://evil.com/sso".toHttpUrl()))
        assertEquals(null, ZhengFangClient.normalizeTrustedQutRedirectUrl("https://qut.edu.cn.attacker.com/sso".toHttpUrl()))
        assertEquals(null, ZhengFangClient.normalizeTrustedQutRedirectUrl("http://jxgl.qut.edu.cn:8080/sso".toHttpUrl()))
    }

    @Test
    fun `stripQueryAndFragment removes sensitive ticket parameters from Referer`() {
        val url = "https://sso.qut.edu.cn/login?ticket=SECRET123&service=foo#frag".toHttpUrl()
        assertEquals("https://sso.qut.edu.cn/login", ZhengFangClient.stripQueryAndFragment(url))
    }

    @Test
    fun `ZhengFangClient rejects oversized response bodies and sends User-Agent via interceptor`() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            // 1. 正常课表响应验证 User-Agent 自动注入
            server.enqueue(MockResponse().setBody("""{"kbList":[]}"""))
            val jar = SimpleCookieJar()
            val client = ZhengFangClient(
                baseUrl = server.url("/jwglxt").toString().removeSuffix("/"),
                ssoEntryUrl = server.url("/sso/ktiotlogin").toString(),
                cookieJar = jar,
                enforceQutHostAllowlist = false
            )
            val okRes = client.fetchSchedule("2026", "3")
            assertTrue(okRes.isSuccess)
            val recorded = server.takeRequest()
            assertTrue(recorded.getHeader("User-Agent").orEmpty().contains("Mozilla/5.0"))

            // 2. 超过 4MB 的响应体应被安全中止而非 OOM
            val hugeBody = "{" + "a".repeat((ZhengFangClient.MAX_RESPONSE_BYTES + 1024).toInt()) + "}"
            server.enqueue(MockResponse().setBody(hugeBody))
            val hugeRes = client.fetchSchedule("2026", "3")
            assertTrue(hugeRes.isFailure)
        } finally {
            server.shutdown()
        }
    }
}
