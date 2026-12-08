package cn.edu.qut.campus

import androidx.lifecycle.SavedStateHandle
import cn.edu.qut.campus.data.error.AppError
import cn.edu.qut.campus.data.model.Exam
import cn.edu.qut.campus.data.model.Grade
import cn.edu.qut.campus.data.repository.ExamsDataSource
import cn.edu.qut.campus.data.repository.GradesDataSource
import cn.edu.qut.campus.domain.ExamTimeParser
import cn.edu.qut.campus.ui.viewmodel.ExamsViewModel
import cn.edu.qut.campus.ui.viewmodel.GradesViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.UnknownHostException
import java.time.ZonedDateTime

@OptIn(ExperimentalCoroutinesApi::class)
class ViewModelSyncTest {

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private class FakeGradesDataSource(
        initialGrades: List<Grade> = emptyList(),
        override var lastSyncAt: Long = 0L,
        var syncHandler: suspend () -> Result<List<Grade>> = { Result.success(emptyList()) }
    ) : GradesDataSource {
        val state = MutableStateFlow(initialGrades)
        override val gradesFlow: Flow<List<Grade>> = state
        var syncCallCount = 0

        override suspend fun getLocalGradeCount(): Int = state.value.size

        override suspend fun syncGrades(): Result<List<Grade>> {
            syncCallCount++
            val res = syncHandler()
            res.getOrNull()?.let { if (it.isNotEmpty()) state.value = it }
            return res
        }
    }

    private class FakeExamsDataSource(
        initialExams: List<Exam> = emptyList(),
        override var lastSyncAt: Long = 0L,
        var syncHandler: suspend () -> Result<List<Exam>> = { Result.success(emptyList()) }
    ) : ExamsDataSource {
        val state = MutableStateFlow(initialExams)
        override val examsFlow: Flow<List<Exam>> = state
        private val _campus = MutableStateFlow("黄岛校区")
        override val campusFlow: StateFlow<String> = _campus
        override val currentCampus: String get() = _campus.value
        var syncCallCount = 0

        override suspend fun getLocalExamCount(): Int = state.value.size

        override suspend fun syncExams(): Result<List<Exam>> {
            syncCallCount++
            val res = syncHandler()
            res.getOrNull()?.let { if (it.isNotEmpty()) state.value = it }
            return res
        }
    }

    @Test
    fun `GradesViewModel autoSyncIfNeeded does NOT deadlock on empty database`() = runTest(testDispatcher) {
        val sampleGrade = Grade("g1", "高等数学", "90", 90.0, 4.0, 5.0, "必修", "2025-2026", "1")
        val fake = FakeGradesDataSource(
            initialGrades = emptyList(),
            lastSyncAt = 0L,
            syncHandler = {
                delay(50)
                Result.success(listOf(sampleGrade))
            }
        )
        val vm = GradesViewModel(fake, SavedStateHandle(), nowMs = { 10_000L })

        vm.autoSyncIfNeeded()
        advanceUntilIdle()

        // 回归验证 QUT-BUG-01：autoSyncIfNeeded 必须真正执行 syncGrades 并退出 syncInProgress
        assertEquals(1, fake.syncCallCount)
        assertFalse(vm.isRefreshing.value)
        assertFalse(vm.syncInProgress.value)
        assertNull(vm.syncError.value)
        assertEquals(10_000L, fake.lastSyncAt)
    }

    @Test
    fun `ExamsViewModel autoSyncIfNeeded does NOT deadlock on empty database`() = runTest(testDispatcher) {
        val sampleExam = Exam("e1", "数据结构", "2026-09-09(14:00-15:50)", "B203", "12", "黄岛校区")
        val fake = FakeExamsDataSource(
            initialExams = emptyList(),
            lastSyncAt = 0L,
            syncHandler = {
                delay(50)
                Result.success(listOf(sampleExam))
            }
        )
        val vm = ExamsViewModel(fake, SavedStateHandle(), nowMs = { 20_000L })

        vm.autoSyncIfNeeded()
        advanceUntilIdle()

        assertEquals(1, fake.syncCallCount)
        assertFalse(vm.isSyncing.value)
        assertFalse(vm.syncInProgress.value)
        assertNull(vm.syncError.value)
        assertEquals(20_000L, fake.lastSyncAt)
    }

    @Test
    fun `autoSyncIfNeeded checks DB count asynchronously and skips redundant sync when fresh cache exists`() =
        runTest(testDispatcher) {
            val cached = Grade("g1", "线性代数", "85", 85.0, 3.5, 3.0, "必修", "2025-2026", "1")
            val fake = FakeGradesDataSource(
                initialGrades = listOf(cached),
                lastSyncAt = 1_000_000L
            )
            // 此时未订阅 vm.grades，vm.grades.value 仍是空列表（模拟首帧未发射），但 DB 行数 = 1 且未过期
            val vm = GradesViewModel(fake, SavedStateHandle(), nowMs = { 1_001_000L })

            vm.autoSyncIfNeeded()
            advanceUntilIdle()

            assertEquals(0, fake.syncCallCount)
            assertFalse(vm.syncInProgress.value)
        }

    @Test
    fun `snackbarErrorEvent is one-shot and re-emits with new id on retry even for same AppError`() =
        runTest(testDispatcher) {
            val fake = FakeGradesDataSource(
                syncHandler = { Result.failure(UnknownHostException("offline")) }
            )
            val vm = GradesViewModel(fake, SavedStateHandle(), nowMs = { 100L })

            vm.refresh()
            advanceUntilIdle()

            val firstEvent = vm.snackbarErrorEvent.value
            assertNotNull(firstEvent)
            assertTrue(firstEvent!!.error is AppError.Network)
            assertTrue(vm.syncError.value is AppError.Network)

            // 消费 Snackbar 后，持久 syncError 仍保留供 ErrorState 卡片显示，而 snackbarErrorEvent 置空避免切 Tab 重放
            vm.consumeSnackbarError()
            assertNull(vm.snackbarErrorEvent.value)
            assertTrue(vm.syncError.value is AppError.Network)

            // 用户再次点击重试且依然离线：必须产生新 id 的事件让 Snackbar 再次弹出
            vm.refresh()
            advanceUntilIdle()

            val secondEvent = vm.snackbarErrorEvent.value
            assertNotNull(secondEvent)
            assertTrue(secondEvent!!.id > firstEvent.id)
            assertTrue(secondEvent.error is AppError.Network)
        }

    @Test
    fun `ExamsViewModel onResume moves newly finished exams from upcoming to finished`() =
        runTest(testDispatcher) {
            var fakeNow = ZonedDateTime.of(2026, 9, 9, 14, 30, 0, 0, ExamTimeParser.SHANGHAI_ZONE)
            val exam = Exam("e1", "操作系统", "2026-09-09(14:00-15:50)", "B301", "8", "黄岛校区")
            val fake = FakeExamsDataSource(initialExams = listOf(exam), lastSyncAt = 100L)
            val vm = ExamsViewModel(fake, SavedStateHandle(), clock = { fakeNow })

            // 启动收集以激活 WhileSubscribed 流
            val job1 = launch { vm.upcomingExams.collect {} }
            val job2 = launch { vm.finishedExams.collect {} }
            advanceUntilIdle()

            assertEquals(1, vm.upcomingExams.first().size)
            assertEquals(0, vm.finishedExams.first().size)

            // 时间推进到考试结束之后并触发 onResume
            fakeNow = ZonedDateTime.of(2026, 9, 9, 16, 0, 0, 0, ExamTimeParser.SHANGHAI_ZONE)
            vm.onResume()
            advanceUntilIdle()

            assertEquals(0, vm.upcomingExams.first().size)
            assertEquals(1, vm.finishedExams.first().size)

            job1.cancel()
            job2.cancel()
        }
}
