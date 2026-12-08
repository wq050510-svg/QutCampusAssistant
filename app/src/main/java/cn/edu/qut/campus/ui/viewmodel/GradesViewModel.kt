package cn.edu.qut.campus.ui.viewmodel

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import cn.edu.qut.campus.data.error.AppError
import cn.edu.qut.campus.data.error.toAppError
import cn.edu.qut.campus.data.model.Grade
import cn.edu.qut.campus.data.repository.GradesDataSource
import cn.edu.qut.campus.data.repository.ScheduleRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong

private const val AUTO_SYNC_THROTTLE_MS = 30 * 60 * 1000L

/** 一次性错误提示事件（带单调递增 id，确保重试命中相同 AppError 时 Snackbar 仍会触发，消费后切 Tab 不会重放） */
data class UiErrorEvent(
    val id: Long,
    val error: AppError
)

class GradesViewModel(
    private val dataSource: GradesDataSource,
    private val savedStateHandle: SavedStateHandle,
    private val nowMs: () -> Long = { System.currentTimeMillis() }
) : ViewModel() {

    val grades: StateFlow<List<Grade>> = dataSource.gradesFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _isRefreshing = MutableStateFlow(false)
    val isRefreshing: StateFlow<Boolean> = _isRefreshing.asStateFlow()

    private val _syncError = MutableStateFlow<AppError?>(null)
    /** 持久错误状态：用于空列表时渲染 ErrorState 卡片 */
    val syncError: StateFlow<AppError?> = _syncError.asStateFlow()

    private val errorEventSeq = AtomicLong(0L)
    private val _snackbarErrorEvent = MutableStateFlow<UiErrorEvent?>(null)
    /** 一次性错误事件：仅用于弹 Snackbar，消费后置空，不与重试或切 Tab 冲突 */
    val snackbarErrorEvent: StateFlow<UiErrorEvent?> = _snackbarErrorEvent.asStateFlow()

    private val _syncSucceeded = MutableStateFlow(false)
    private val _syncTriggered = MutableStateFlow(false)

    val syncInProgress: StateFlow<Boolean> =
        combine(_isRefreshing, _syncTriggered, _syncSucceeded, _syncError) { refreshing, triggered, succeeded, error ->
            refreshing || (triggered && !succeeded && error == null)
        }.stateIn(viewModelScope, SharingStarted.Eagerly, false)

    private val _syncSuccessEvent = MutableStateFlow(false)
    val syncSuccessEvent: StateFlow<Boolean> = _syncSuccessEvent.asStateFlow()

    val isDeduplicated: StateFlow<Boolean> =
        savedStateHandle.getStateFlow(KEY_IS_DEDUPLICATED, true)

    val selectedSemester: StateFlow<String> =
        savedStateHandle.getStateFlow(KEY_SELECTED_SEMESTER, SEMESTER_ALL)

    private var autoSyncDone = false
    private var syncJob: Job? = null

    fun consumeSyncSuccess() {
        _syncSuccessEvent.value = false
    }

    fun consumeSnackbarError() {
        _snackbarErrorEvent.value = null
    }

    fun toggleDeduplicated() {
        savedStateHandle[KEY_IS_DEDUPLICATED] = !isDeduplicated.value
    }

    fun selectSemester(semester: String) {
        savedStateHandle[KEY_SELECTED_SEMESTER] = semester
    }

    /**
     * 自动同步策略：异步查询数据库真实行数而非读取首帧空 StateFlow，
     * 避免本地已有缓存时因首帧未发射而误触发网络请求。
     */
    fun autoSyncIfNeeded() {
        if (autoSyncDone) return
        autoSyncDone = true
        viewModelScope.launch {
            val localEmpty = try {
                dataSource.getLocalGradeCount() == 0
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                grades.value.isEmpty()
            }
            val stale = nowMs() - dataSource.lastSyncAt > AUTO_SYNC_THROTTLE_MS
            if (localEmpty || stale) {
                sync(showSuccessToast = false)
            }
        }
    }

    /** 手动同步：右上角刷新 / 失败重试 / 空态按钮 */
    fun refresh() = sync(showSuccessToast = true)

    private fun recordError(error: AppError) {
        _syncError.value = error
        _snackbarErrorEvent.value = UiErrorEvent(errorEventSeq.incrementAndGet(), error)
    }

    private fun sync(showSuccessToast: Boolean) {
        // 严格以 _isRefreshing / 活跃 Job 做防重入守卫，绝不用派生态 syncInProgress（避免自锁死锁）
        if (_isRefreshing.value || syncJob?.isActive == true) return
        _isRefreshing.value = true
        _syncTriggered.value = true
        syncJob = viewModelScope.launch {
            try {
                val res = dataSource.syncGrades()
                val err = res.exceptionOrNull()
                if (res.isSuccess) {
                    _syncError.value = null
                    _syncSucceeded.value = true
                    dataSource.lastSyncAt = nowMs()
                    if (showSuccessToast) {
                        _syncSuccessEvent.value = true
                    }
                } else {
                    recordError(err.toAppError())
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                recordError(e.toAppError())
            } finally {
                _isRefreshing.value = false
            }
        }
    }

    companion object {
        const val SEMESTER_ALL = "全部学期"

        private const val KEY_SELECTED_SEMESTER = "grades_selected_semester"
        private const val KEY_IS_DEDUPLICATED = "grades_is_deduplicated"

        fun factory(repository: ScheduleRepository): ViewModelProvider.Factory = viewModelFactory {
            initializer { GradesViewModel(repository, createSavedStateHandle()) }
        }
    }
}
