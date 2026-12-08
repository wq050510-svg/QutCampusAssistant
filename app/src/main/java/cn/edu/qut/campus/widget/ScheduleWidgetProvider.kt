package cn.edu.qut.campus.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.view.View
import android.widget.RemoteViews
import cn.edu.qut.campus.QutApplication
import cn.edu.qut.campus.R
import cn.edu.qut.campus.data.model.CampusPeriod
import cn.edu.qut.campus.data.model.Course
import cn.edu.qut.campus.data.model.cleanClassroom
import cn.edu.qut.campus.data.model.dayNameOf
import cn.edu.qut.campus.domain.TermCalendar
import cn.edu.qut.campus.domain.WidgetLayoutCalculator
import cn.edu.qut.campus.ui.MainActivity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import java.time.LocalDate
import java.time.format.DateTimeFormatter

class ScheduleWidgetProvider : AppWidgetProvider() {

    companion object {
        private const val TAG = "ScheduleWidget"
        const val ACTION_PREV_DAY = "cn.edu.qut.campus.ACTION_WIDGET_PREV_DAY"
        const val ACTION_NEXT_DAY = "cn.edu.qut.campus.ACTION_WIDGET_NEXT_DAY"
        const val ACTION_REFRESH = "cn.edu.qut.campus.ACTION_WIDGET_REFRESH"

        /** 异步更新硬超时（小于 BroadcastReceiver goAsync ~10s 上限，防止 ANR） */
        private const val WIDGET_UPDATE_TIMEOUT_MS = 8_000L

        /** 允许切换的相对日期范围：-1 昨日 / 0 今日 / 1 明日 */
        private const val MIN_DAY_OFFSET = -1
        private const val MAX_DAY_OFFSET = 1

        private val OFFSET_NAME_RES = mapOf(
            -1 to R.string.widget_offset_yesterday,
            0 to R.string.widget_offset_today,
            1 to R.string.widget_offset_tomorrow
        )

        private const val REQ_PREV_DAY = 1
        private const val REQ_NEXT_DAY = 2
        private const val REQ_REFRESH = 3
        private const val REQ_OPEN_APP = 4

        private val DATE_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy/M/d")

        /** 布局里预置的 3 行课程（RemoteViews 不能动态添加 View，按槽位计划显隐） */
        private val COURSE_ROWS = arrayOf(
            CourseRowIds(R.id.layout_course1, R.id.tv_course1_time, R.id.tv_course1_title, R.id.tv_course1_desc),
            CourseRowIds(R.id.layout_course2, R.id.tv_course2_time, R.id.tv_course2_title, R.id.tv_course2_desc),
            CourseRowIds(R.id.layout_course3, R.id.tv_course3_time, R.id.tv_course3_title, R.id.tv_course3_desc)
        )

        private fun offsetName(context: Context, offset: Int): String =
            context.getString(OFFSET_NAME_RES[offset] ?: R.string.widget_offset_today)

        /** 向全部小组件广播刷新指令（退出登录 / 切校区 / 改学期 / 课表同步成功时调用） */
        fun requestRefresh(context: Context) {
            val appContext = context.applicationContext
            val refreshIntent = Intent(appContext, ScheduleWidgetProvider::class.java).apply {
                action = ACTION_REFRESH
            }
            appContext.sendBroadcast(refreshIntent)
        }
    }

    private data class CourseRowIds(
        val container: Int,
        val time: Int,
        val title: Int,
        val desc: Int
    )

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        if (appWidgetIds.isEmpty()) return
        val appContext = context.applicationContext
        val app = appContext as? QutApplication ?: QutApplication.instance
        val pendingResult = goAsync()
        app.applicationScope.launch(Dispatchers.IO) {
            try {
                withTimeout(WIDGET_UPDATE_TIMEOUT_MS) {
                    for (widgetId in appWidgetIds) {
                        updateAppWidget(appContext, app, appWidgetManager, widgetId)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Error updating widgets", e)
            } finally {
                pendingResult?.finish()
            }
        }
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle
    ) {
        val appContext = context.applicationContext
        val app = appContext as? QutApplication ?: QutApplication.instance
        val pendingResult = goAsync()
        app.applicationScope.launch(Dispatchers.IO) {
            try {
                withTimeout(WIDGET_UPDATE_TIMEOUT_MS) {
                    updateAppWidget(appContext, app, appWidgetManager, appWidgetId)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Error updating widget after resize", e)
            } finally {
                pendingResult?.finish()
            }
        }
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        super.onDeleted(context, appWidgetIds)
        val app = context.applicationContext as? QutApplication ?: QutApplication.instance
        for (id in appWidgetIds) {
            app.preferences.clearWidgetDayOffset(id)
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        val appContext = context.applicationContext
        val app = appContext as? QutApplication ?: QutApplication.instance
        val manager = AppWidgetManager.getInstance(appContext)
        val allIds = manager.getAppWidgetIds(ComponentName(appContext, ScheduleWidgetProvider::class.java))
        if (allIds.isEmpty()) return

        when (intent.action) {
            ACTION_PREV_DAY -> {
                val targetId = intent.getIntExtra(
                    AppWidgetManager.EXTRA_APPWIDGET_ID,
                    AppWidgetManager.INVALID_APPWIDGET_ID
                )
                val idsToUpdate = if (targetId != AppWidgetManager.INVALID_APPWIDGET_ID) intArrayOf(targetId) else allIds
                for (id in idsToUpdate) shiftDay(app, id, -1)
                onUpdate(appContext, manager, idsToUpdate)
            }
            ACTION_NEXT_DAY -> {
                val targetId = intent.getIntExtra(
                    AppWidgetManager.EXTRA_APPWIDGET_ID,
                    AppWidgetManager.INVALID_APPWIDGET_ID
                )
                val idsToUpdate = if (targetId != AppWidgetManager.INVALID_APPWIDGET_ID) intArrayOf(targetId) else allIds
                for (id in idsToUpdate) shiftDay(app, id, +1)
                onUpdate(appContext, manager, idsToUpdate)
            }
            ACTION_REFRESH -> {
                onUpdate(appContext, manager, allIds)
            }
            Intent.ACTION_DATE_CHANGED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED -> {
                app.preferences.resetAllWidgetDayOffsets(allIds)
                onUpdate(appContext, manager, allIds)
            }
            else -> return
        }
    }

    private fun shiftDay(app: QutApplication, appWidgetId: Int, delta: Int) {
        val today = LocalDate.now()
        val current = app.preferences.getWidgetDayOffset(appWidgetId, today)
            .coerceIn(MIN_DAY_OFFSET, MAX_DAY_OFFSET)
        val next = (current + delta).coerceIn(MIN_DAY_OFFSET, MAX_DAY_OFFSET)
        app.preferences.setWidgetDayOffset(appWidgetId, next, today)
    }

    private fun broadcastPending(
        context: Context,
        action: String,
        appWidgetId: Int,
        requestCodeOffset: Int
    ): PendingIntent {
        val intent = Intent(context, ScheduleWidgetProvider::class.java)
            .setAction(action)
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
        val requestCode = appWidgetId * 10 + requestCodeOffset
        return PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private suspend fun updateAppWidget(
        context: Context,
        app: QutApplication,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int
    ) {
        val views = RemoteViews(context.packageName, R.layout.widget_schedule_layout)
        val prefs = app.preferences

        val today = LocalDate.now()
        // 按实例读取偏移，并自动检测跨零点（即使 Android 8+ 屏蔽静态 DATE_CHANGED 也能正确归零）
        val dayOffset = prefs.getWidgetDayOffset(appWidgetId, today).coerceIn(MIN_DAY_OFFSET, MAX_DAY_OFFSET)
        val campus = prefs.campus

        val targetDate = today.plusDays(dayOffset.toLong())
        val dateString = targetDate.format(DATE_FORMATTER)

        val termStartDate = TermCalendar.parseTermStart(prefs.termStartDate)
        val rawWeekNumber = TermCalendar.rawWeekNumber(termStartDate, targetDate)
        val dayOfWeekInt = targetDate.dayOfWeek.value // 1 (周一) 至 7 (周日)

        val weekSegment = if (rawWeekNumber <= 0) {
            context.getString(R.string.widget_vacation_label)
        } else {
            context.getString(R.string.widget_week_n, rawWeekNumber)
        }
        val subtitle = "${prefs.termLabel} | $weekSegment ${dayNameOf(dayOfWeekInt)}"

        val availableHeightDp = resolveAvailableHeightDp(context, appWidgetManager, appWidgetId)
        val visibleRows = WidgetLayoutCalculator.visibleRowsFor(availableHeightDp)

        views.setTextViewText(R.id.tv_widget_date, dateString)
        views.setTextViewText(R.id.tv_widget_sub, subtitle)
        applyDayButtons(context, views, appWidgetId, dayOffset)

        var loadFailed = false

        if (rawWeekNumber <= 0) {
            // 开学前假期：展示清晰的假期空状态，绝不伪装成第 1 周有课
            views.setViewVisibility(R.id.layout_empty_state, View.VISIBLE)
            views.setViewVisibility(R.id.layout_courses_state, View.GONE)
            views.setTextViewText(R.id.tv_empty_text, context.getString(R.string.widget_vacation_empty))
        } else {
            try {
                val targetCourses = app.database.courseDao().getCoursesForDay(dayOfWeekInt)
                    .map { it.toModel() }
                    .filter { it.isActiveInWeek(rawWeekNumber) && !it.isPractice }
                    .sortedBy { it.startPeriod }

                if (targetCourses.isEmpty()) {
                    views.setViewVisibility(R.id.layout_empty_state, View.VISIBLE)
                    views.setViewVisibility(R.id.layout_courses_state, View.GONE)
                    views.setTextViewText(R.id.tv_empty_text, emptyTextOf(context, dayOffset))
                } else {
                    views.setViewVisibility(R.id.layout_empty_state, View.GONE)
                    views.setViewVisibility(R.id.layout_courses_state, View.VISIBLE)
                    bindCourseRows(context, views, targetCourses, visibleRows, campus)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Error fetching courses for widget", e)
                loadFailed = true
                views.setViewVisibility(R.id.layout_empty_state, View.VISIBLE)
                views.setViewVisibility(R.id.layout_courses_state, View.GONE)
                views.setTextViewText(R.id.tv_empty_text, context.getString(R.string.widget_load_failed))
            }
        }

        views.setOnClickPendingIntent(R.id.widget_root, openAppPending(context))

        views.setOnClickPendingIntent(
            R.id.tv_empty_text,
            if (loadFailed) {
                broadcastPending(context, ACTION_REFRESH, appWidgetId, REQ_REFRESH)
            } else {
                openAppPending(context)
            }
        )

        appWidgetManager.updateAppWidget(appWidgetId, views)
    }

    private fun bindCourseRows(
        context: Context,
        views: RemoteViews,
        courses: List<Course>,
        visibleRows: Int,
        campus: String
    ) {
        val plan = WidgetLayoutCalculator.computeSlotPlan(
            totalCourses = courses.size,
            visibleRows = visibleRows,
            maxRowSlots = COURSE_ROWS.size
        )

        for (index in COURSE_ROWS.indices) {
            val row = COURSE_ROWS[index]
            val course = courses.getOrNull(index)
            if (index < plan.displayedCourses && course != null) {
                views.setViewVisibility(row.container, View.VISIBLE)
                val (startTime, _) = CampusPeriod.getTimeRange(course.startPeriod, course.endPeriod, campus)
                views.setTextViewText(row.time, startTime)
                views.setTextViewText(row.title, course.name)
                val desc = listOf(cleanClassroom(course.classroom), course.teacher)
                    .filter { it.isNotBlank() }
                    .joinToString(" | ")
                views.setTextViewText(row.desc, desc)
            } else {
                views.setViewVisibility(row.container, View.GONE)
            }
        }

        if (plan.moreCount > 0) {
            views.setViewVisibility(R.id.tv_course_more, View.VISIBLE)
            views.setTextViewText(
                R.id.tv_course_more,
                context.getString(R.string.widget_more_courses, plan.moreCount)
            )
        } else {
            views.setViewVisibility(R.id.tv_course_more, View.GONE)
        }
    }

    private fun resolveAvailableHeightDp(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int
    ): Int = runCatching {
        val options = appWidgetManager.getAppWidgetOptions(appWidgetId)
        val minHeightDp = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0) ?: 0
        val maxHeightDp = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 0) ?: 0
        val declaredMinHeightPx = runCatching {
            appWidgetManager.getAppWidgetInfo(appWidgetId)?.minHeight
        }.getOrNull() ?: 0
        val density = context.resources.displayMetrics.density
        WidgetLayoutCalculator.resolveAvailableHeightDp(
            minHeightDp = minHeightDp,
            maxHeightDp = maxHeightDp,
            declaredMinHeightPx = declaredMinHeightPx,
            density = density
        )
    }.getOrDefault(WidgetLayoutCalculator.FALLBACK_HEIGHT_DP)

    private fun applyDayButtons(
        context: Context,
        views: RemoteViews,
        appWidgetId: Int,
        dayOffset: Int
    ) {
        val prevTarget = (dayOffset - 1).coerceAtLeast(MIN_DAY_OFFSET)
        val nextTarget = (dayOffset + 1).coerceAtMost(MAX_DAY_OFFSET)

        views.setOnClickPendingIntent(
            R.id.btn_widget_prev_day,
            broadcastPending(context, ACTION_PREV_DAY, appWidgetId, REQ_PREV_DAY)
        )
        views.setOnClickPendingIntent(
            R.id.btn_widget_toggle_day,
            broadcastPending(context, ACTION_NEXT_DAY, appWidgetId, REQ_NEXT_DAY)
        )

        if (prevTarget == dayOffset) {
            views.setViewVisibility(R.id.btn_widget_prev_day, View.INVISIBLE)
        } else {
            views.setViewVisibility(R.id.btn_widget_prev_day, View.VISIBLE)
            views.setTextViewText(
                R.id.btn_widget_prev_day,
                context.getString(R.string.widget_button_prev_to, offsetName(context, prevTarget))
            )
        }

        if (nextTarget == dayOffset) {
            views.setViewVisibility(R.id.btn_widget_toggle_day, View.INVISIBLE)
        } else {
            views.setViewVisibility(R.id.btn_widget_toggle_day, View.VISIBLE)
            views.setTextViewText(
                R.id.btn_widget_toggle_day,
                context.getString(R.string.widget_button_next_to, offsetName(context, nextTarget))
            )
        }
    }

    private fun emptyTextOf(context: Context, dayOffset: Int): String = when (dayOffset) {
        -1 -> context.getString(R.string.widget_no_courses_yesterday)
        1 -> context.getString(R.string.widget_no_courses_tomorrow)
        else -> context.getString(R.string.no_courses_today)
    }

    private fun openAppPending(context: Context): PendingIntent {
        val appIntent = Intent(context, MainActivity::class.java)
        return PendingIntent.getActivity(
            context,
            REQ_OPEN_APP,
            appIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}
