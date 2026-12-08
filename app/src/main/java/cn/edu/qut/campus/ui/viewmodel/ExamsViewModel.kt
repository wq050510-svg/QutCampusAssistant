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
import cn.edu.qut.campus.data.model.Exam
import cn.edu.qut.campus.data.repository.ExamsDataSource
import cn.edu.qut.campus.data.repository.ScheduleRepository
import cn.edu.qut.campus.domain.ExamTimeParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.ZonedDateTime
import java.util.concurrent.atomic.AtomicLong

private const val AUTO_SYNC_THROTTLE_MS = 30 * 60 * 1000L

class ExamsViewModel(
    private val dataSource: ExamsDataSource,
    private val savedStateHandle: SavedStateHandle,
    private val clock: () -> ZonedDateTime = { ZonedDateTime.now(ExamTimeParser.SHANGHAI_ZONE) },
    private val nowMs: () -> Long = { System.currentTimeMillis() }
) : ViewModel() {

    val exams: StateFlow<List<Exam>> = dataSource.examsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val campus: StateFlow<String> = dataSource.campusFlow

    private val _isSyncing = MutableStateFlow(false)
    val isSyncing: StateFlow<Boolean> = _isSyncing.asStateFlow()

    private val _syncError = MutableStateFlow<AppError?>(null)
    val syncError: StateFlow<AppError?> = _syncError.asStateFlow()

    private val errorEventSeq = AtomicLong(0L)
    private val _snackbarErrorEvent = MutableStateFlow<UiErrorEvent?>(null)
    val snackbarErrorEvent: StateFlow<UiErrorEvent?> = _snackbarErrorEvent.asStateFlow()

    private val _syncSucceeded = MutableStateFlow(false)
    private val _syncTriggered = MutableStateFlow(false)

    val syncInProgress: StateFlow<Boolean> =
        combine(_isSyncing, _syncTriggered, _syncSucceeded, _syncError) { syncing, triggered, succeeded, error ->
            syncing || (triggered && !succeeded && error == null)
        }.stateIn(viewModelScope, SharingStarted.Eagerly, false)

    val showFinishedExams: StateFlow<Boolean> =
        savedStateHandle.getStateFlow(KEY_SHOW_FINISHED_EXAMS, false)

    /** 回到前台时刷新时间刻度，确保考试结束后自动从「未结束」归入「已结束」 */
    private val _nowTick = MutableStateFlow(clock())

    val upcomingExams: StateFlow<List<Exam>> =
        combine(exams, _nowTick) { list, now ->
            ExamTimeParser.sortExamsByTime(
                list.filter { !ExamTimeParser.isFinished(it.examTime, now) },
                descending = false
            )
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val finishedExams: StateFlow<List<Exam>> =
        combine(exams, _nowTick) { list, now ->
            ExamTimeParser.sortExamsByTime(
                list.filter { ExamTimeParser.isFinished(it.examTime, now) },
                descending = true
            )
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private var autoSyncDone = false
    private var syncJob: Job? = null

    fun onResume() {
        _nowTick.value = clock()
    }

    fun consumeSnackbarError() {
        _snackbarErrorEvent.value = null
    }

    fun toggleFinishedExams() {
        savedStateHandle[KEY_SHOW_FINISHED_EXAMS] = !showFinishedExams.value
    }

    /** 异步检查数据库真实行数，避免读取首帧空 StateFlow 触发多余网络请求 */
    fun autoSyncIfNeeded() {
        if (autoSyncDone) return
        autoSyncDone = true
        viewModelScope.launch {
            val localEmpty = try {
                dataSource.getLocalExamCount() == 0
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                exams.value.isEmpty()
            }
            val stale = nowMs() - dataSource.lastSyncAt > AUTO_SYNC_THROTTLE_MS
            if (localEmpty || stale) {
                sync()
            }
        }
    }

    fun refresh() = sync()

    private fun recordError(error: AppError) {
        _syncError.value = error
        _snackbarErrorEvent.value = UiErrorEvent(errorEventSeq.incrementAndGet(), error)
    }

    private fun sync() {
        // 严格以 _isSyncing / 活跃 Job 防重入，绝不用派生态 syncInProgress（消除自锁死锁）
        if (_isSyncing.value || syncJob?.isActive == true) return
        _isSyncing.value = true
        _syncTriggered.value = true
        syncJob = viewModelScope.launch {
            try {
                val res = dataSource.syncExams()
                if (res.isSuccess) {
                    _syncError.value = null
                    _syncSucceeded.value = true
                    dataSource.lastSyncAt = nowMs()
                } else {
                    recordError(res.exceptionOrNull().toAppError())
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                recordError(e.toAppError())
            } finally {
                _isSyncing.value = false
            }
        }
    }

    companion object {
        private const val KEY_SHOW_FINISHED_EXAMS = "exams_show_finished"

        fun factory(repository: ScheduleRepository): ViewModelProvider.Factory = viewModelFactory {
            initializer { ExamsViewModel(repository, createSavedStateHandle()) }
        }
    }
}
