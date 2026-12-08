package cn.edu.qut.campus.data.network

import cn.edu.qut.campus.data.model.AcademicProgress
import cn.edu.qut.campus.data.model.Course
import cn.edu.qut.campus.data.model.Exam
import cn.edu.qut.campus.data.model.Grade
import cn.edu.qut.campus.data.model.User
import cn.edu.qut.campus.data.network.ZhengFangParser.optString
import com.google.gson.Gson
import com.google.gson.JsonObject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okio.Buffer
import java.io.IOException
import java.math.BigInteger
import java.security.KeyFactory
import java.security.spec.RSAPublicKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern
import javax.crypto.Cipher
import kotlin.coroutines.resumeWithException

class ZhengFangClient internal constructor(
    private val baseUrl: String = BASE_URL,
    private val ssoEntryUrl: String = SSO_ENTRY_URL,
    private val cookieJar: SimpleCookieJar = SimpleCookieJar(),
    customClient: OkHttpClient? = null,
    private val enforceQutHostAllowlist: Boolean = true
) {
    private val client: OkHttpClient = customClient ?: createDefaultClient(cookieJar)

    constructor() : this(
        baseUrl = BASE_URL,
        ssoEntryUrl = SSO_ENTRY_URL
    )

    companion object {
        const val BASE_URL = "https://jxgl.qut.edu.cn/jwglxt"
        const val SSO_ENTRY_URL = "https://jxgl.qut.edu.cn/sso/ktiotlogin"
        const val MAX_RESPONSE_BYTES: Long = 4L * 1024 * 1024 // 4 MB 响应体上限

        private const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Mobile Safari/537.36"

        val COURSE_COLORS: List<String> get() = ZhengFangParser.COURSE_COLORS

        private fun createDefaultClient(jar: SimpleCookieJar): OkHttpClient =
            OkHttpClient.Builder()
                .cookieJar(jar)
                .addInterceptor { chain ->
                    val req = chain.request()
                    val nextReq = if (req.header("User-Agent") == null) {
                        req.newBuilder().header("User-Agent", USER_AGENT).build()
                    } else {
                        req
                    }
                    chain.proceed(nextReq)
                }
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .callTimeout(30, TimeUnit.SECONDS)
                .followRedirects(false)
                .followSslRedirects(false)
                .build()

        /** 创建默认客户端（对外工厂方法） */
        fun create(): ZhengFangClient = ZhengFangClient()

        /**
         * 校验跳转或表单提交目标是否属于受信任的青理 HTTPS 域：
         * - 仅允许 https
         * - 仅允许 jxgl.qut.edu.cn、sso.qut.edu.cn 或 *.qut.edu.cn
         */
        fun isAllowedQutHttpsUrl(url: HttpUrl): Boolean {
            if (!url.scheme.equals("https", ignoreCase = true)) return false
            return isAllowedQutHost(url.host)
        }

        private fun isAllowedQutHost(rawHost: String): Boolean {
            val host = rawHost.lowercase(Locale.US)
            return host == "jxgl.qut.edu.cn" ||
                host == "sso.qut.edu.cn" ||
                host.endsWith(".qut.edu.cn")
        }

        /**
         * 校验并规范化青理跳转地址：
         * - 严格限制域名在受信任白名单内（jxgl.qut.edu.cn / sso.qut.edu.cn / *.qut.edu.cn）；
         * - 青理教务 Tomcat 处于 TLS 终止反向代理之后（未透传 X-Forwarded-Proto），
         *   会在 302 Location 中返回默认 80 端口的 http://jxgl.qut.edu.cn/... 回调；
         *   此处将其原地升级为 https://（443 端口），确保既兼容学校真实跳转链，
         *   又保证线上零明文 HTTP 流量（network_security_config 维持全局禁明文）。
         */
        fun normalizeTrustedQutRedirectUrl(url: HttpUrl): HttpUrl? {
            if (!isAllowedQutHost(url.host)) return null
            return when {
                url.scheme.equals("https", ignoreCase = true) -> url
                url.scheme.equals("http", ignoreCase = true) && url.port == 80 ->
                    url.newBuilder().scheme("https").port(443).build()
                else -> null
            }
        }

        /** 跨跳转剥离 Referer 中的 query 参数和 fragment，避免票据/敏感参数泄漏 */
        fun stripQueryAndFragment(url: HttpUrl): String =
            url.newBuilder().query(null).fragment(null).build().toString()

        /** 受限响应体读取：上限 4 MB，防止异常/恶意超大响应导致 OOM */
        internal fun readBodyBounded(response: Response, maxBytes: Long = MAX_RESPONSE_BYTES): String {
            val source = response.body?.source() ?: return ""
            val buffer = Buffer()
            var total = 0L
            while (true) {
                val toRead = minOf(8192L, maxBytes - total + 1)
                val read = source.read(buffer, toRead)
                if (read == -1L) break
                total += read
                if (total > maxBytes) {
                    throw IOException("服务器响应体积超过上限，已中止读取")
                }
            }
            return buffer.readUtf8()
        }
    }

    private val gson = Gson()

    /** 清空所有内存会话 Cookie（退出登录或切换账号前调用） */
    fun clearCookies() {
        cookieJar.clear()
    }

    private fun isUrlAllowed(url: HttpUrl): Boolean =
        if (enforceQutHostAllowlist) isAllowedQutHttpsUrl(url) else true

    private fun resolveTrustedRedirectUrl(url: HttpUrl): HttpUrl? =
        if (enforceQutHostAllowlist) normalizeTrustedQutRedirectUrl(url) else url

    /** 将 OkHttp Call 与协程取消绑定，协程取消时立刻中断底层连接 */
    private suspend fun Call.executeCancellable(): Response = suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation { cancel() }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) cont.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                if (cont.isActive) {
                    cont.resume(response) { _, _, _ -> response.close() }
                } else {
                    response.close()
                }
            }
        })
    }

    // 原生 RSA 加密（正方直连）
    private fun encryptPassword(password: String, modulusB64: String, exponentB64: String): String {
        val modulusBytes = Base64.getMimeDecoder().decode(modulusB64)
        val exponentBytes = Base64.getMimeDecoder().decode(exponentB64)
        val spec = RSAPublicKeySpec(BigInteger(1, modulusBytes), BigInteger(1, exponentBytes))
        val keyFactory = KeyFactory.getInstance("RSA")
        val publicKey = keyFactory.generatePublic(spec)
        val cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding")
        cipher.init(Cipher.ENCRYPT_MODE, publicKey)
        val encrypted = cipher.doFinal(password.toByteArray(Charsets.UTF_8))
        return Base64.getEncoder().encodeToString(encrypted)
    }

    /** 校验教务主页是否返回 HTTP 200 且停留在教务主机（未被 302 踢回登录/SSO） */
    private suspend fun verifyAcademicHomeSession(): Boolean {
        var req = Request.Builder()
            .url("$baseUrl/xtgl/index_initMenu.html")
            .build()
        var res = client.newCall(req).executeCancellable()
        try {
            var hop = 0
            while (res.isRedirect && hop < 4) {
                val loc = res.header("Location") ?: break
                val rawNext = res.request.url.resolve(loc) ?: return false
                val nextUrl = resolveTrustedRedirectUrl(rawNext) ?: return false
                if (nextUrl.encodedPath.contains("login", ignoreCase = true) ||
                    nextUrl.host.equals("sso.qut.edu.cn", ignoreCase = true)
                ) {
                    return false
                }
                val referer = stripQueryAndFragment(res.request.url)
                res.close()
                req = Request.Builder()
                    .url(nextUrl)
                    .header("Referer", referer)
                    .get()
                    .build()
                res = client.newCall(req).executeCancellable()
                hop++
            }
            val finalUrl = res.request.url
            val onJwHost = if (enforceQutHostAllowlist) {
                isAllowedQutHttpsUrl(finalUrl) && finalUrl.host.equals("jxgl.qut.edu.cn", ignoreCase = true)
            } else {
                true
            }
            return res.code == 200 &&
                onJwHost &&
                !finalUrl.encodedPath.contains("login", ignoreCase = true)
        } finally {
            res.close()
        }
    }

    suspend fun login(studentId: String, password: String): Result<User> = withContext(Dispatchers.IO) {
        try {
            clearCookies()

            // 1. 获取登录页 csrftoken
            val loginPageReq = Request.Builder()
                .url("$baseUrl/xtgl/login_slogin.html")
                .build()
            val html = client.newCall(loginPageReq).executeCancellable().use { res ->
                readBodyBounded(res)
            }

            val tokenMatcher = Pattern.compile("id=\"csrftoken\" value=\"([^\"]+)\"").matcher(html)
            val csrfToken = if (tokenMatcher.find()) tokenMatcher.group(1).orEmpty() else ""

            // 2. 获取 RSA 公钥
            val time = System.currentTimeMillis()
            val keyReq = Request.Builder()
                .url("$baseUrl/xtgl/login_getPublicKey.html?time=$time")
                .build()
            val keyBody = client.newCall(keyReq).executeCancellable().use { res ->
                readBodyBounded(res)
            }
            val keyJson = runCatching { gson.fromJson(keyBody, JsonObject::class.java) }.getOrNull()
                ?: return@withContext Result.failure(IllegalStateException("未获取到登录加密公钥，请稍后重试"))
            val modulus = keyJson.optString("modulus")
            val exponent = keyJson.optString("exponent")
            if (modulus.isBlank() || exponent.isBlank()) {
                return@withContext Result.failure(IllegalStateException("登录加密公钥异常，请稍后重试"))
            }

            // 3. 执行加密
            val encryptedPassword = encryptPassword(password, modulus, exponent)

            // 4. POST 提交登录
            val formBody = FormBody.Builder()
                .add("csrftoken", csrfToken)
                .add("language", "zh_CN")
                .add("yhm", studentId)
                .add("mm", encryptedPassword)
                .add("hidMm", "")
                .add("ydType", "")
                .build()

            val loginReq = Request.Builder()
                .url("$baseUrl/xtgl/login_slogin.html")
                .header("Referer", "$baseUrl/xtgl/login_slogin.html")
                .post(formBody)
                .build()

            var currentRes = client.newCall(loginReq).executeCancellable()
            val isSuccessRedirect: Boolean
            try {
                val locationHeader = currentRes.header("Location").orEmpty()
                isSuccessRedirect = currentRes.code in 301..302 || locationHeader.contains("index_initMenu")
                if (!isSuccessRedirect) {
                    return@withContext Result.failure(Exception("登录失败，请检查学号与密码是否正确"))
                }

                // 安全跟随所有重定向跳点：通过 HttpUrl.resolve 解析，白名单内默认 80 端口 http 自动升级为 https
                var hop = 0
                while (currentRes.isRedirect && hop < 6) {
                    val loc = currentRes.header("Location") ?: break
                    val rawNextUrl = currentRes.request.url.resolve(loc)
                        ?: return@withContext Result.failure(IllegalStateException("登录跳转地址异常，已中止登录"))
                    val nextUrl = resolveTrustedRedirectUrl(rawNextUrl)
                        ?: return@withContext Result.failure(
                            IllegalStateException("登录跳转目标不是受信任的安全连接，为保护账号已中止登录")
                        )
                    val referer = stripQueryAndFragment(currentRes.request.url)
                    currentRes.close()
                    val nextReq = Request.Builder()
                        .url(nextUrl)
                        .header("Referer", referer)
                        .get()
                        .build()
                    currentRes = client.newCall(nextReq).executeCancellable()
                    hop++
                }
            } finally {
                currentRes.close()
            }

            // 5. 必须验证教务系统主页返回 HTTP 200 且落在 jxgl.qut.edu.cn，确认 Session 真正建立
            if (!verifyAcademicHomeSession()) {
                return@withContext Result.failure(Exception("登录失败，请检查学号与密码是否正确"))
            }

            val user = User(
                studentId = studentId,
                name = "",
                className = "",
                major = "",
                grade = "",
                campus = ""
            )
            Result.success(user)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    // 统一身份认证直连登录 (sso.qut.edu.cn)
    suspend fun loginViaSSO(username: String, password: String): Result<User> = withContext(Dispatchers.IO) {
        try {
            clearCookies()

            // 1. 请求教务系统的统一身份认证入口并安全跟随重定向至 SSO 表单页
            var currentReq = Request.Builder().url(ssoEntryUrl).build()
            var currentRes = client.newCall(currentReq).executeCancellable()

            val loginPageHtml: String
            val loginPageUrl: HttpUrl
            try {
                var redirectCount = 0
                while (currentRes.isRedirect && redirectCount < 8) {
                    val loc = currentRes.header("Location") ?: break
                    val rawNextUrl = currentRes.request.url.resolve(loc)
                        ?: return@withContext Result.failure(IllegalStateException("统一身份认证跳转地址异常，请稍后重试"))
                    val nextUrl = resolveTrustedRedirectUrl(rawNextUrl)
                        ?: return@withContext Result.failure(
                            IllegalStateException("统一身份认证页面不是安全连接，为保护密码已中止登录，请稍后重试")
                        )
                    val referer = stripQueryAndFragment(currentRes.request.url)
                    currentRes.close()
                    currentReq = Request.Builder()
                        .url(nextUrl)
                        .header("Referer", referer)
                        .get()
                        .build()
                    currentRes = client.newCall(currentReq).executeCancellable()
                    redirectCount++
                }
                loginPageUrl = currentRes.request.url
                loginPageHtml = readBodyBounded(currentRes)
            } finally {
                currentRes.close()
            }

            // 关键安全门禁：必须在读取公钥或提交密码之前校验登录表单页 URL 属于受信任的 HTTPS 域，
            // 防止中间人在明文 HTTP 页面注入伪造 RSA 公钥骗取密码。
            if (!isUrlAllowed(loginPageUrl)) {
                return@withContext Result.failure(
                    IllegalStateException("统一身份认证页面不是安全连接，为保护密码已中止登录，请稍后重试")
                )
            }

            // 2. 从表单页面中提取 pid 和 publicKey
            val pidMatcher = Pattern.compile(
                "name=[\"']?pid[\"']?[^>]*value=[\"']?([^\"'\\s>]+)[\"']?|value=[\"']?([^\"'\\s>]+)[\"']?[^>]*name=[\"']?pid[\"']?",
                Pattern.CASE_INSENSITIVE
            ).matcher(loginPageHtml)
            val pid = if (pidMatcher.find()) {
                val g1 = pidMatcher.group(1)
                if (!g1.isNullOrEmpty()) g1 else pidMatcher.group(2).orEmpty()
            } else ""

            val keyMatcher = Pattern.compile(
                "name=[\"']?publicKey[\"']?[^>]*value=[\"']?([^\"'\\s>]*)[\"']?|value=[\"']?([^\"'\\s>]*)[\"']?[^>]*name=[\"']?publicKey[\"']?",
                Pattern.CASE_INSENSITIVE
            ).matcher(loginPageHtml)
            val publicKey = if (keyMatcher.find()) {
                val g1 = keyMatcher.group(1)
                if (!g1.isNullOrEmpty()) g1 else keyMatcher.group(2).orEmpty()
            } else ""

            // 3. 密码处理：提供公钥时必须加密（失败即中止）；无公钥时已在上方强制验证 HTTPS + 域名白名单
            val finalPassword = if (publicKey.isNotBlank()) {
                encryptSsoPassword(password, publicKey)
                    ?: return@withContext Result.failure(
                        IllegalStateException("密码加密失败，为保护密码已中止登录，请稍后重试或改用教务直接登录")
                    )
            } else {
                password
            }

            // 4. POST 提交统一身份认证表单
            val formBody = FormBody.Builder()
                .add("username", username.trim())
                .add("password", finalPassword)
                .add("pid", pid)
                .build()

            val postReq = Request.Builder()
                .url(loginPageUrl)
                .header("Referer", stripQueryAndFragment(loginPageUrl))
                .post(formBody)
                .build()

            var postRes = client.newCall(postReq).executeCancellable()
            try {
                // 如果返回 200，说明仍在登录页面（通常提示密码错误或验证码）
                if (postRes.code == 200) {
                    val errHtml = readBodyBounded(postRes)
                    val errMatcher = Pattern.compile(
                        "id=[\"']?errormes[\"']?[^>]*value=[\"']?([^\"'>]*)[\"']?",
                        Pattern.CASE_INSENSITIVE
                    ).matcher(errHtml)
                    val errMsg = if (errMatcher.find()) errMatcher.group(1)?.trim().orEmpty() else ""
                    val errFinal = if (errMsg.isNotBlank()) errMsg else "统一身份认证失败，请检查账号密码"
                    return@withContext Result.failure(Exception(errFinal))
                }

                // 登录成功时会返回 302/303 重定向回教务系统
                if (!postRes.isRedirect) {
                    return@withContext Result.failure(Exception("登录响应异常(HTTP ${postRes.code})"))
                }

                var loginRedirectCount = 0
                while (postRes.isRedirect && loginRedirectCount < 10) {
                    val loc = postRes.header("Location") ?: break
                    val rawNextUrl = postRes.request.url.resolve(loc)
                        ?: return@withContext Result.failure(IllegalStateException("统一身份认证回调地址异常，请稍后重试"))
                    val nextUrl = resolveTrustedRedirectUrl(rawNextUrl)
                        ?: return@withContext Result.failure(
                            IllegalStateException("统一身份认证回调地址不是安全连接，已中止登录")
                        )
                    val referer = stripQueryAndFragment(postRes.request.url)
                    postRes.close()
                    val followReq = Request.Builder()
                        .url(nextUrl)
                        .header("Referer", referer)
                        .get()
                        .build()
                    postRes = client.newCall(followReq).executeCancellable()
                    loginRedirectCount++
                }
            } finally {
                postRes.close()
            }

            // 5. 校验教务主页返回 HTTP 200 且停留在 jxgl.qut.edu.cn，确认 SSO 票据真正换取了有效教务 Session
            if (!verifyAcademicHomeSession()) {
                return@withContext Result.failure(Exception("统一身份认证失败，请检查账号密码"))
            }

            val user = User(
                studentId = username.trim(),
                name = "",
                className = "",
                major = "",
                grade = "",
                campus = ""
            )
            Result.success(user)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun encryptSsoPassword(password: String, pubKeyPem: String): String? {
        return try {
            val cleanKey = pubKeyPem
                .replace("-----BEGIN PUBLIC KEY-----", "")
                .replace("-----END PUBLIC KEY-----", "")
                .replace("-----BEGIN RSA PUBLIC KEY-----", "")
                .replace("-----END RSA PUBLIC KEY-----", "")
                .replace("\\s+".toRegex(), "")
            val keyBytes = Base64.getMimeDecoder().decode(cleanKey)
            val spec = X509EncodedKeySpec(keyBytes)
            val keyFactory = KeyFactory.getInstance("RSA")
            val pubKey = keyFactory.generatePublic(spec)
            val cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding")
            cipher.init(Cipher.ENCRYPT_MODE, pubKey)
            val encrypted = cipher.doFinal(password.toByteArray(Charsets.UTF_8))
            Base64.getEncoder().encodeToString(encrypted)
        } catch (_: Exception) {
            null
        }
    }

    // 抓取全量课表（常规课 kbList + 实践环节 sjkList）
    suspend fun fetchSchedule(xnm: String, xqm: String): Result<List<Course>> = withContext(Dispatchers.IO) {
        try {
            val form = FormBody.Builder()
                .add("xnm", xnm)
                .add("xqm", xqm)
                .add("kzlx", "ck")
                .build()

            val req = Request.Builder()
                .url("$baseUrl/kbcx/xskbcx_cxXsKb.html?gnmkpath=N2151")
                .header("X-Requested-With", "XMLHttpRequest")
                .header("Referer", "$baseUrl/kbcx/xskbcx_cxXskbcxIndex.html")
                .post(form)
                .build()

            val jsonStr = client.newCall(req).executeCancellable().use { readBodyBounded(it) }
            ZhengFangParser.parseScheduleJson(jsonStr)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    // 抓取历年成绩（支持全部记录，含考试性质）
    suspend fun fetchGrades(): Result<List<Grade>> = withContext(Dispatchers.IO) {
        try {
            val form = FormBody.Builder()
                .add("xnm", "")
                .add("xqm", "")
                .add("_search", "false")
                .add("nd", System.currentTimeMillis().toString())
                .add("queryModel.showCount", "500")
                .add("queryModel.currentPage", "1")
                .add("queryModel.sortName", "")
                .add("queryModel.sortOrder", "asc")
                .add("time", "0")
                .build()

            val req = Request.Builder()
                .url("$baseUrl/cjcx/cjcx_cxDgXscj.html?doType=query&gnmkpath=N305005")
                .header("X-Requested-With", "XMLHttpRequest")
                .header("Referer", "$baseUrl/cjcx/cjcx_cxDgXscj.html")
                .post(form)
                .build()

            val jsonStr = client.newCall(req).executeCancellable().use { readBodyBounded(it) }
            ZhengFangParser.parseGradesJson(jsonStr)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    // 抓取学生学业情况查询（官方 GPA、毕业学分进度、各平台模块要求）
    suspend fun fetchAcademicProgress(studentId: String): Result<AcademicProgress> = withContext(Dispatchers.IO) {
        try {
            // 1. 激活功能模块权限
            val bczjReq = Request.Builder()
                .url("$baseUrl/xtgl/index_cxBczjsygnmk.html")
                .post(FormBody.Builder().add("gndm", "N105515").build())
                .build()
            client.newCall(bczjReq).executeCancellable().close()

            // 2. 获取学业情况主页面（含 alertBox 统计卡片与模块学分树）
            val mainUrl = "$baseUrl/xsxy/xsxyqk_cxXsxyqkIndex.html?gnmkdm=N105515&layout=default"
            val mainReq = Request.Builder()
                .url(mainUrl)
                .header("Referer", "$baseUrl/xtgl/index_initMenu.html")
                .get()
                .build()
            val htmlContent = client.newCall(mainReq).executeCancellable().use { readBodyBounded(it) }
            if (!htmlContent.contains("alertBox") && !htmlContent.contains("xsxyqk")) {
                return@withContext Result.failure(IllegalStateException("学业情况获取失败，教务系统会话可能已过期"))
            }

            // 3. 查询必修与选修的分项官方 GPA
            val kczxReq = Request.Builder()
                .url("$baseUrl/xsxy/xsxyqk_cxKczxAllIndex.html?doType=query&gnmkdm=N105515")
                .header("X-Requested-With", "XMLHttpRequest")
                .header("Referer", "$baseUrl/xsxy/xsxyqk_cxXsxyqkIndex.html")
                .post(FormBody.Builder().add("xh_id", studentId).build())
                .build()
            val kczxJson = client.newCall(kczxReq).executeCancellable().use { readBodyBounded(it) }

            val progress = ZhengFangParser.parseAcademicProgress(htmlContent, kczxJson)
            if (progress.overview.officialGpa == 0.0 && progress.modules.isEmpty()) {
                return@withContext Result.failure(IllegalStateException("学业数据解析为空，会话可能已过期"))
            }
            Result.success(progress)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    // 抓取考试安排（包含考场地点与座位号）
    suspend fun fetchExams(xnm: String, xqm: String): Result<List<Exam>> = withContext(Dispatchers.IO) {
        try {
            val form = FormBody.Builder()
                .add("xnm", xnm)
                .add("xqm", xqm)
                .add("_search", "false")
                .add("nd", System.currentTimeMillis().toString())
                .add("queryModel.showCount", "50")
                .add("queryModel.currentPage", "1")
                .add("queryModel.sortName", "")
                .add("queryModel.sortOrder", "asc")
                .build()

            val req = Request.Builder()
                .url("$baseUrl/kwgl/kscx_cxXsksxxIndex.html?doType=query&gnmkpath=N358105")
                .header("X-Requested-With", "XMLHttpRequest")
                .header("Referer", "$baseUrl/kwgl/kscx_cxXsksxxIndex.html")
                .post(form)
                .build()

            val jsonStr = client.newCall(req).executeCancellable().use { readBodyBounded(it) }
            ZhengFangParser.parseExamsJson(jsonStr)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}

// 内存 CookieJar 管理 Session（支持退出登录 / 切换账号时彻底清空）
internal class SimpleCookieJar : CookieJar {
    private val lock = Any()
    private val cookieStore = mutableListOf<Cookie>()

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        synchronized(lock) {
            cookieStore.removeAll { old ->
                cookies.any { new -> new.name == old.name && new.domain == old.domain && new.path == old.path }
            }
            cookieStore.addAll(cookies)
        }
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        val now = System.currentTimeMillis()
        synchronized(lock) {
            cookieStore.removeAll { it.expiresAt < now }
            return cookieStore.filter { it.matches(url) }
        }
    }

    fun clear() {
        synchronized(lock) {
            cookieStore.clear()
        }
    }
}
