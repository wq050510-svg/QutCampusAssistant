package cn.edu.qut.campus.data.local

import android.content.Context
import android.content.SharedPreferences
import cn.edu.qut.campus.domain.TermCalendar
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.LocalDate

class AppPreferences(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences("qut_campus_prefs", Context.MODE_PRIVATE)

    private val passwordLock = Any()

    private fun normalizeCampus(raw: String?): String =
        raw?.trim().orEmpty().ifEmpty { DEFAULT_CAMPUS }

    private val _darkModeFlow = MutableStateFlow(prefs.getInt("key_dark_mode_option", 0))
    val darkModeFlow: StateFlow<Int> = _darkModeFlow.asStateFlow()

    private val _campusFlow = MutableStateFlow(normalizeCampus(prefs.getString("key_campus", DEFAULT_CAMPUS)))
    val campusFlow: StateFlow<String> = _campusFlow.asStateFlow()

    private val _termLabelFlow = MutableStateFlow(computeTermLabel())
    val termLabelFlow: StateFlow<String> = _termLabelFlow.asStateFlow()

    var darkModeOption: Int // 0: 跟随系统, 1: 浅色模式, 2: 深色模式
        get() = prefs.getInt("key_dark_mode_option", 0)
        set(value) {
            prefs.edit().putInt("key_dark_mode_option", value).apply()
            _darkModeFlow.value = value
        }

    var studentId: String
        get() = prefs.getString("key_student_id", "")?.trim() ?: ""
        set(value) = prefs.edit().putString("key_student_id", value.trim()).apply()

    // ------------------------------------------------------------------
    // 密码：Keystore 加密后落盘，内存缓存明文避免重复解密；读写与迁移均加锁同步
    // ------------------------------------------------------------------
    @Volatile
    private var cachedPassword: String? = null

    var password: String
        get() = synchronized(passwordLock) {
            cachedPassword?.let { return it }
            val encrypted = prefs.getString("key_password_enc", null)
            val legacyPlain = prefs.getString("key_password", null)
            if (!encrypted.isNullOrEmpty()) {
                // 即使密文解密失败，也必须清除可能残留的旧版明文 key_password
                if (legacyPlain != null) {
                    prefs.edit().remove("key_password").apply()
                }
                val decrypted = CredentialCipher.decrypt(encrypted) ?: return ""
                cachedPassword = decrypted
                return decrypted
            }
            if (!legacyPlain.isNullOrEmpty()) {
                // 老版本明文密码：读取时静默升级为密文，并删除明文
                val reEncrypted = CredentialCipher.encrypt(legacyPlain)
                prefs.edit().apply {
                    if (reEncrypted != null) putString("key_password_enc", reEncrypted)
                    remove("key_password")
                }.apply()
                cachedPassword = legacyPlain
                return legacyPlain
            }
            if (legacyPlain != null) {
                prefs.edit().remove("key_password").apply()
            }
            ""
        }
        set(value) = synchronized(passwordLock) {
            cachedPassword = value
            val encrypted = CredentialCipher.encrypt(value)
            prefs.edit().apply {
                if (encrypted != null) {
                    putString("key_password_enc", encrypted)
                } else {
                    // 加密不可用时宁可不保存密码，也不落明文
                    remove("key_password_enc")
                }
                remove("key_password")
            }.apply()
        }

    var studentName: String
        get() = prefs.getString("key_student_name", "") ?: ""
        set(value) = prefs.edit().putString("key_student_name", value).apply()

    var studentClass: String
        get() = prefs.getString("key_student_class", "") ?: ""
        set(value) = prefs.edit().putString("key_student_class", value).apply()

    var studentMajor: String
        get() = prefs.getString("key_student_major", "") ?: ""
        set(value) = prefs.edit().putString("key_student_major", value).apply()

    var campus: String
        get() = normalizeCampus(prefs.getString("key_campus", DEFAULT_CAMPUS))
        set(value) {
            val normalized = normalizeCampus(value)
            prefs.edit().putString("key_campus", normalized).apply()
            _campusFlow.value = normalized
        }

    var termStartDate: String
        get() = prefs.getString("key_term_start", DEFAULT_TERM_START)?.ifBlank { DEFAULT_TERM_START } ?: DEFAULT_TERM_START
        set(value) {
            prefs.edit().putString("key_term_start", value.trim()).apply()
            _termLabelFlow.value = computeTermLabel()
        }

    var calendarReminderMinutes: Int
        get() = prefs.getInt("key_reminder_minutes", DEFAULT_REMINDER_MINUTES)
        set(value) = prefs.edit().putInt("key_reminder_minutes", value).apply()

    var academicProgressJson: String
        get() = prefs.getString("key_academic_progress_json", "") ?: ""
        set(value) = prefs.edit().putString("key_academic_progress_json", value).apply()

    var isLoggedIn: Boolean
        get() = prefs.getBoolean("key_is_logged_in", false)
        set(value) = prefs.edit().putBoolean("key_is_logged_in", value).apply()

    var loginType: String // "zf" (教务处直连) 或 "sso" (统一身份认证)
        get() = prefs.getString("key_login_type", "sso") ?: "sso"
        set(value) = prefs.edit().putString("key_login_type", value).apply()

    /** 最近一次全量/单项同步成功的时间戳，用于「上次同步」展示与自动同步节流 */
    var lastSyncAt: Long
        get() = prefs.getLong("key_last_sync_at", 0L)
        set(value) = prefs.edit().putLong("key_last_sync_at", value).apply()

    // ------------------------------------------------------------------
    // 学期参数：由 TermCalendar 统一推导（春季 1~7 月归属上一年开始的学年）
    // ------------------------------------------------------------------
    private val termStart: LocalDate
        get() = TermCalendar.parseTermStart(termStartDate)

    /** 学年，例如 2026（对应 2026-2027 学年） */
    var termYear: Int
        get() = prefs.getInt("key_term_year", 0).takeIf { it > 0 } ?: TermCalendar.deriveTermYear(termStart)
        set(value) {
            if (value > 0) {
                prefs.edit().putInt("key_term_year", value).apply()
            } else {
                prefs.edit().remove("key_term_year").apply()
            }
            _termLabelFlow.value = computeTermLabel()
        }

    /** 正方学期编码：3 = 第一学期（秋季），12 = 第二学期（春季） */
    var termSemesterCode: Int
        get() = prefs.getInt("key_term_semester_code", 0).takeIf { it > 0 }
            ?: TermCalendar.deriveSemesterCode(termStart)
        set(value) {
            if (value > 0) {
                prefs.edit().putInt("key_term_semester_code", value).apply()
            } else {
                prefs.edit().remove("key_term_semester_code").apply()
            }
            _termLabelFlow.value = computeTermLabel()
        }

    /** 是否手动覆写了学年/学期（否则随开学日期自动推导） */
    val hasManualTermOverride: Boolean
        get() = prefs.getInt("key_term_year", 0) > 0 || prefs.getInt("key_term_semester_code", 0) > 0

    /** 一次性更新学期配置；year/semesterCode 传 null 表示按 startDate 自动推导 */
    fun updateTermConfig(startDate: String, year: Int? = null, semesterCode: Int? = null) {
        prefs.edit().apply {
            putString("key_term_start", startDate.trim())
            if (year != null && year > 0) putInt("key_term_year", year) else remove("key_term_year")
            if (semesterCode != null && semesterCode > 0) putInt("key_term_semester_code", semesterCode) else remove("key_term_semester_code")
        }.apply()
        _termLabelFlow.value = computeTermLabel()
    }

    private fun computeTermLabel(): String = TermCalendar.formatTermLabel(termYear, termSemesterCode)

    /** 形如 "2026-2027-1" 的学期显示名，随开学日期或手动配置变化 */
    val termLabel: String
        get() = computeTermLabel()

    // ------------------------------------------------------------------
    // 桌面小组件：按 appWidgetId 隔离存储相对日期偏移，并记录写入日期自动跨零点复位
    // ------------------------------------------------------------------
    fun getWidgetDayOffset(appWidgetId: Int, today: LocalDate = LocalDate.now()): Int {
        val savedDate = prefs.getString(widgetDateKey(appWidgetId), null)
        val todayStr = today.toString()
        if (savedDate != todayStr) {
            if (savedDate != null) {
                prefs.edit()
                    .putInt(widgetOffsetKey(appWidgetId), 0)
                    .putString(widgetDateKey(appWidgetId), todayStr)
                    .apply()
            }
            return 0
        }
        return prefs.getInt(widgetOffsetKey(appWidgetId), 0)
    }

    fun setWidgetDayOffset(appWidgetId: Int, offset: Int, today: LocalDate = LocalDate.now()) {
        prefs.edit()
            .putInt(widgetOffsetKey(appWidgetId), offset)
            .putString(widgetDateKey(appWidgetId), today.toString())
            .apply()
    }

    fun clearWidgetDayOffset(appWidgetId: Int) {
        prefs.edit()
            .remove(widgetOffsetKey(appWidgetId))
            .remove(widgetDateKey(appWidgetId))
            .apply()
    }

    fun resetAllWidgetDayOffsets(appWidgetIds: IntArray, today: LocalDate = LocalDate.now()) {
        val todayStr = today.toString()
        prefs.edit().apply {
            remove("key_widget_day_offset")
            for (id in appWidgetIds) {
                putInt(widgetOffsetKey(id), 0)
                putString(widgetDateKey(id), todayStr)
            }
        }.apply()
    }

    private fun widgetOffsetKey(appWidgetId: Int) = "key_widget_day_offset_$appWidgetId"
    private fun widgetDateKey(appWidgetId: Int) = "key_widget_day_offset_date_$appWidgetId"

    fun clear() {
        synchronized(passwordLock) {
            cachedPassword = null
            prefs.edit().clear().apply()
        }
        _darkModeFlow.value = 0
        _campusFlow.value = DEFAULT_CAMPUS
        _termLabelFlow.value = computeTermLabel()
    }

    companion object {
        const val DEFAULT_CAMPUS = "黄岛校区"
        const val DEFAULT_TERM_START = TermCalendar.DEFAULT_TERM_START
        const val DEFAULT_REMINDER_MINUTES = 20

        /** 全 App 统一的课前提醒候选值，避免「我的」与「日历」两套选项互相覆盖 */
        val REMINDER_OPTIONS = listOf(10, 15, 20, 30)
    }
}
