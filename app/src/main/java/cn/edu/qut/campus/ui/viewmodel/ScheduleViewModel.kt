package cn.edu.qut.campus.ui.viewmodel

import androidx.compose.runtime.Immutable
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import cn.edu.qut.campus.data.model.Course
import cn.edu.qut.campus.data.repository.ScheduleRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import java.time.LocalDate

/** 课程详情弹窗选中模型：显式携带 isConflict，避免非本周多门课误报「时间冲突」 */
@Immutable
data class CourseDetailSelection(
    val courses: List<Course>,
    val isConflict: Boolean
)

class ScheduleViewModel(
    private val repository: ScheduleRepository,
    private val savedStateHandle: SavedStateHandle
) : ViewModel() {

    /** 课表数据（Room → Flow）。WhileSubscribed：页面不可见 5s 后停止订阅数据库 */
    val courses: StateFlow<List<Course>> = repository.coursesFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** 当前校区（已由 AppPreferences 归一化，永不为空串） */
    val currentCampus: StateFlow<String> = repository.prefs.campusFlow

    /** 学期名（如 2026-2027-1）响应式跟随学期配置变更 */
    val termLabel: StateFlow<String> = repository.prefs.termLabelFlow

    private val initialCurrentWeek = repository.calculateCurrentWeek()

    /** 当前教学周（按开学日期推导，回到前台会重算） */
    private val _currentWeek = MutableStateFlow(initialCurrentWeek)
    val currentWeek: StateFlow<Int> = _currentWeek.asStateFlow()

    val selectedWeek: StateFlow<Int> =
        savedStateHandle.getStateFlow(KEY_SELECTED_WEEK, initialCurrentWeek)

    val isDailyView: StateFlow<Boolean> =
        savedStateHandle.getStateFlow(KEY_IS_DAILY_VIEW, false)

    private val _todayDayOfWeek = MutableStateFlow(LocalDate.now().dayOfWeek.value)
    val todayDayOfWeek: StateFlow<Int> = _todayDayOfWeek.asStateFlow()

    val activeDay: StateFlow<Int> =
        savedStateHandle.getStateFlow(KEY_ACTIVE_DAY, _todayDayOfWeek.value)

    private val _showCampusDialog = MutableStateFlow(false)
    val showCampusDialog: StateFlow<Boolean> = _showCampusDialog.asStateFlow()

    private val _selectedCourseDetail = MutableStateFlow<CourseDetailSelection?>(null)
    val selectedCourseDetail: StateFlow<CourseDetailSelection?> = _selectedCourseDetail.asStateFlow()

    fun selectWeek(week: Int) {
        savedStateHandle[KEY_SELECTED_WEEK] = week
    }

    fun toggleDailyView() {
        savedStateHandle[KEY_IS_DAILY_VIEW] = !isDailyView.value
    }

    fun selectDay(day: Int) {
        savedStateHandle[KEY_ACTIVE_DAY] = day
    }

    fun openCourseDetail(courses: List<Course>, isConflict: Boolean) {
        val unique = courses.distinctBy { it.id }
        if (unique.isEmpty()) return
        _selectedCourseDetail.value = CourseDetailSelection(
            courses = unique,
            isConflict = isConflict && unique.size > 1
        )
    }

    fun closeCourseDetail() {
        _selectedCourseDetail.value = null
    }

    fun openCampusDialog() {
        _showCampusDialog.value = true
    }

    fun closeCampusDialog() {
        _showCampusDialog.value = false
    }

    /** 切换就读校区：写 prefs 更新 campusFlow 并广播刷新桌面小组件 */
    fun selectCampus(campus: String) {
        repository.prefs.campus = campus
        repository.notifyWidgetRefresh()
    }

    fun onResume() {
        val refreshedWeek = repository.calculateCurrentWeek()
        val wasFollowingCurrentWeek = selectedWeek.value == _currentWeek.value
        _currentWeek.value = refreshedWeek
        if (wasFollowingCurrentWeek) savedStateHandle[KEY_SELECTED_WEEK] = refreshedWeek
        val refreshedToday = LocalDate.now().dayOfWeek.value
        val dayChanged = refreshedToday != _todayDayOfWeek.value
        _todayDayOfWeek.value = refreshedToday
        if (dayChanged) savedStateHandle[KEY_ACTIVE_DAY] = refreshedToday
    }

    companion object {
        private const val KEY_SELECTED_WEEK = "schedule_selected_week"
        private const val KEY_IS_DAILY_VIEW = "schedule_is_daily_view"
        private const val KEY_ACTIVE_DAY = "schedule_active_day"

        fun factory(repository: ScheduleRepository): ViewModelProvider.Factory = viewModelFactory {
            initializer { ScheduleViewModel(repository, createSavedStateHandle()) }
        }
    }
}
