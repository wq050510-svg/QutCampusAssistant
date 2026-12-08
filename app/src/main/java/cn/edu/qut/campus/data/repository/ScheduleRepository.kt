package cn.edu.qut.campus.data.repository

import cn.edu.qut.campus.QutApplication
import cn.edu.qut.campus.data.error.AppError
import cn.edu.qut.campus.data.error.toAppError
import cn.edu.qut.campus.data.local.AppPreferences
import cn.edu.qut.campus.data.local.CourseEntity
import cn.edu.qut.campus.data.local.ExamEntity
import cn.edu.qut.campus.data.local.GradeEntity
import cn.edu.qut.campus.data.model.AcademicProgress
import cn.edu.qut.campus.data.model.Course
import cn.edu.qut.campus.data.model.Exam
import cn.edu.qut.campus.data.model.Grade
import cn.edu.qut.campus.data.model.User
import cn.edu.qut.campus.data.network.ZhengFangClient
import cn.edu.qut.campus.domain.TermCalendar
import cn.edu.qut.campus.widget.ScheduleWidgetProvider
import com.google.gson.Gson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.util.concurrent.atomic.AtomicLong

/** 成绩页数据源抽象，使 GradesViewModel 可以在纯 JVM 单元测试中直接验证同步逻辑 */
interface GradesDataSource {
    val gradesFlow: Flow<List<Grade>>
    var lastSyncAt: Long
    suspend fun getLocalGradeCount(): Int
    suspend fun syncGrades(): Result<List<Grade>>
}

/** 考试页数据源抽象，使 ExamsViewModel 可以在纯 JVM 单元测试中直接验证同步逻辑 */
interface ExamsDataSource {
    val examsFlow: Flow<List<Exam>>
    val campusFlow: StateFlow<String>
    val currentCampus: String
    var lastSyncAt: Long
    suspend fun getLocalExamCount(): Int
    suspend fun syncExams(): Result<List<Exam>>
}

/**
 * 数据仓库：网络抓取 + Room 缓存 + 偏好读写。
 *
 * 关键不变量：
 * 1. [sessionGeneration] 在退出登录时递增：任何在退出前启动的在途同步任务完成后不会把旧用户数据回写进 Room/Prefs。
 * 2. [sessionEpoch] + [loginMutex] 取代盲目 60s 锁死窗口：并发请求仅在 epoch 未变化时触发重登，且仅针对会话失效/结构异常，
 *    绝不在离线或超时时盲目重登；若重登本身失败，则向上传播重登失败原因。
 * 3. 课表更新后广播刷新桌面小组件。
 */
class ScheduleRepository(
    private val client: ZhengFangClient = ZhengFangClient.create(),
    private val app: QutApplication = QutApplication.instance
) : GradesDataSource, ExamsDataSource {
    private val db = app.database
    val prefs: AppPreferences = app.preferences
    private val gson = Gson()

    private val loginMutex = Mutex()
    private val sessionEpoch = AtomicLong(0L)
    private val sessionGeneration = AtomicLong(0L)

    /** 学期参数跟随用户设置（默认由 TermCalendar 按开学日期推导） */
    private val xnm: String get() = prefs.termYear.toString()
    private val xqm: String get() = prefs.termSemesterCode.toString()

    val coursesFlow: Flow<List<Course>> = db.courseDao().getAllCourses().map { list ->
        list.map { it.toModel() }
    }

    override val examsFlow: Flow<List<Exam>> = db.examDao().getAllExams().map { list ->
        list.map { it.toModel() }
    }

    override val gradesFlow: Flow<List<Grade>> = db.gradeDao().getAllGrades().map { list ->
        list.map { it.toModel() }
    }

    override val campusFlow: StateFlow<String>
        get() = prefs.campusFlow

    override val currentCampus: String
        get() = prefs.campus

    override var lastSyncAt: Long
        get() = prefs.lastSyncAt
        set(value) {
            prefs.lastSyncAt = value
        }

    private val _academicProgressFlow = MutableStateFlow<AcademicProgress?>(loadAcademicProgressFromPrefs())
    val academicProgressFlow: StateFlow<AcademicProgress?> = _academicProgressFlow.asStateFlow()

    private fun loadAcademicProgressFromPrefs(): AcademicProgress? {
        val json = prefs.academicProgressJson
        if (json.isEmpty()) return null
        return try {
            val res = gson.fromJson(json, AcademicProgress::class.java)
            if (res != null && (res.overview.officialGpa > 0.0 || res.modules.isNotEmpty())) {
                res
            } else {
                null
            }
        } catch (_: Exception) {
            null
        }
    }

    override suspend fun getLocalGradeCount(): Int = withContext(Dispatchers.IO) {
        db.gradeDao().getCount()
    }

    override suspend fun getLocalExamCount(): Int = withContext(Dispatchers.IO) {
        db.examDao().getCount()
    }

    /** 通知桌面小组件立即重绘 */
    fun notifyWidgetRefresh() {
        runCatching { ScheduleWidgetProvider.requestRefresh(app) }
    }

    private fun shouldAutoRelogin(error: AppError): Boolean =
        error is AppError.SessionExpired || error is AppError.ServerDataMissing

    /**
     * 基于 [sessionEpoch] 的并发收敛自动重登：
     * 仅当进入锁后 epoch 仍等于失败前捕获的 [failedEpoch] 时才真正发登录请求；
     * 若已有其他协程刚刚重登成功（epoch 已变化），直接复用新会话。
     */
    suspend fun ensureLoggedIn(
        failedEpoch: Long,
        expectedGeneration: Long = sessionGeneration.get()
    ): Result<Unit> {
        val (uid, pwd) = withContext(Dispatchers.IO) { prefs.studentId to prefs.password }
        if (uid.isEmpty() || pwd.isEmpty()) {
            return Result.failure(IllegalStateException("登录状态已过期，请重新登录"))
        }
        return loginMutex.withLock {
            if (sessionGeneration.get() != expectedGeneration) {
                return@withLock Result.failure(IllegalStateException("会话已失效，请重新登录"))
            }
            if (sessionEpoch.get() != failedEpoch) {
                return@withLock Result.success(Unit)
            }
            val result = try {
                if (prefs.loginType == "sso") client.loginViaSSO(uid, pwd) else client.login(uid, pwd)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
            if (result.isSuccess) {
                sessionEpoch.incrementAndGet()
                Result.success(Unit)
            } else {
                Result.failure(result.exceptionOrNull() ?: IllegalStateException("登录状态已过期，请重新登录"))
            }
        }
    }

    private suspend inline fun <T> fetchWithAutoRelogin(
        generation: Long,
        crossinline block: suspend () -> Result<T>
    ): Result<T> {
        val epochBefore = sessionEpoch.get()
        val first = block()
        if (first.isSuccess) return first

        val err = first.exceptionOrNull().toAppError()
        if (!shouldAutoRelogin(err)) return first

        val relogin = ensureLoggedIn(failedEpoch = epochBefore, expectedGeneration = generation)
        if (relogin.isFailure) {
            return Result.failure(relogin.exceptionOrNull() ?: first.exceptionOrNull()!!)
        }
        return block()
    }

    suspend fun syncAcademicProgress(): Result<AcademicProgress> {
        val gen = sessionGeneration.get()
        val studentId = prefs.studentId
        val res = fetchWithAutoRelogin(gen) { client.fetchAcademicProgress(studentId) }
        if (res.isSuccess) {
            if (sessionGeneration.get() != gen) {
                return Result.failure(IllegalStateException("会话已失效，请重新登录"))
            }
            val data = res.getOrThrow()
            val cleanName = data.overview.studentName
            if (cleanName.isNotEmpty()) {
                prefs.studentName = cleanName
            }
            if (data.overview.officialGpa > 0.0 || data.modules.isNotEmpty()) {
                prefs.academicProgressJson = gson.toJson(data)
                _academicProgressFlow.value = data
                prefs.lastSyncAt = System.currentTimeMillis()
            }
            return Result.success(data)
        }
        return res
    }

    override suspend fun syncGrades(): Result<List<Grade>> {
        val gen = sessionGeneration.get()
        val gradesRes = fetchWithAutoRelogin(gen) { client.fetchGrades() }
        val grades = gradesRes.getOrNull()
        if (gradesRes.isSuccess && !grades.isNullOrEmpty()) {
            if (sessionGeneration.get() != gen) {
                return Result.failure(IllegalStateException("会话已失效，请重新登录"))
            }
            db.gradeDao().replaceAll(grades.map { GradeEntity.fromModel(it) })
            prefs.lastSyncAt = System.currentTimeMillis()
        }
        return gradesRes
    }

    suspend fun syncSchedule(): Result<List<Course>> {
        val gen = sessionGeneration.get()
        val res = fetchWithAutoRelogin(gen) { client.fetchSchedule(xnm, xqm) }
        val courses = res.getOrNull()
        if (res.isSuccess && !courses.isNullOrEmpty()) {
            if (sessionGeneration.get() != gen) {
                return Result.failure(IllegalStateException("会话已失效，请重新登录"))
            }
            db.courseDao().replaceAll(courses.map { CourseEntity.fromModel(it) })
            prefs.lastSyncAt = System.currentTimeMillis()
            notifyWidgetRefresh()
        }
        return res
    }

    override suspend fun syncExams(): Result<List<Exam>> {
        val gen = sessionGeneration.get()
        val res = fetchWithAutoRelogin(gen) { client.fetchExams(xnm, xqm) }
        val exams = res.getOrNull()
        if (res.isSuccess && !exams.isNullOrEmpty()) {
            if (sessionGeneration.get() != gen) {
                return Result.failure(IllegalStateException("会话已失效，请重新登录"))
            }
            db.examDao().replaceAll(exams.map { ExamEntity.fromModel(it) })
            prefs.lastSyncAt = System.currentTimeMillis()
        }
        return res
    }

    /**
     * 登录后首次进入时补齐本地缺失的数据。
     */
    suspend fun autoSyncIfEmpty() {
        if (!prefs.isLoggedIn) return
        val count = getLocalGradeCount()
        if (count == 0) {
            syncGrades()
        }
        if (_academicProgressFlow.value == null) {
            syncAcademicProgress()
        }
    }

    suspend fun loginAndSyncAll(studentId: String, password: String, isSso: Boolean = true): Result<User> {
        val gen = sessionGeneration.incrementAndGet()
        val loginResult = loginMutex.withLock {
            if (sessionGeneration.get() != gen) {
                return@withLock Result.failure(IllegalStateException("登录状态已过期，请重新登录"))
            }
            val res = if (isSso) {
                client.loginViaSSO(studentId, password)
            } else {
                client.login(studentId, password)
            }
            if (res.isSuccess) {
                sessionEpoch.incrementAndGet()
            }
            res
        }
        if (loginResult.isFailure) {
            return loginResult
        }
        if (sessionGeneration.get() != gen) {
            return Result.failure(IllegalStateException("登录状态已过期，请重新登录"))
        }

        val user = loginResult.getOrThrow()
        withContext(Dispatchers.IO) {
            prefs.studentId = studentId
            prefs.password = password
            prefs.loginType = if (isSso) "sso" else "zf"
            if (user.name.isNotBlank()) prefs.studentName = user.name
            if (user.className.isNotBlank()) prefs.studentClass = user.className
            if (user.major.isNotBlank()) prefs.studentMajor = user.major
            prefs.isLoggedIn = true
        }

        // 刷新课表 / 考试 / 成绩 / 学业表现
        syncSchedule()
        syncExams()
        syncGrades()
        syncAcademicProgress()

        return Result.success(user)
    }

    /**
     * 退出登录时清空内存 Cookie 与本地全部缓存：课表 / 考试 / 成绩 / 学业画像。
     * 立即递增 [sessionGeneration] 以阻止任何在途旧协程把数据回写进 Room 或 AppPreferences。
     */
    suspend fun clearAllLocalData() = withContext(Dispatchers.IO) {
        sessionGeneration.incrementAndGet()
        sessionEpoch.incrementAndGet()
        client.clearCookies()
        runCatching { db.courseDao().clearAll() }
        runCatching { db.examDao().clearAll() }
        runCatching { db.gradeDao().clearAll() }
        prefs.academicProgressJson = ""
        _academicProgressFlow.value = null
        prefs.lastSyncAt = 0L
    }

    // 根据开学日期计算当前是第几周（周一对齐，钳制 1..30）
    fun calculateCurrentWeek(today: LocalDate = LocalDate.now()): Int {
        val start = TermCalendar.parseTermStart(prefs.termStartDate)
        return TermCalendar.clampedWeekNumber(start, today)
    }

    companion object {
        const val MAX_WEEK = TermCalendar.MAX_WEEK
    }
}
