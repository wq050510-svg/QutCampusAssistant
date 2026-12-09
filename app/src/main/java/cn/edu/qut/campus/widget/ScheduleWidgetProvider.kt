package cn.edu.qut.campus.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.View
import android.widget.RemoteViews
import androidx.annotation.RequiresApi
import cn.edu.qut.campus.QutApplication
import cn.edu.qut.campus.R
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

    internal data class WidgetDayState(
        val dayOffset: Int,
        val targetDate: LocalDate,
        val rawWeekNumber: Int,
        val dayOfWeek: Int,
        val termLabel: String,
        val courseItems: List<WidgetLayoutCalculator.WidgetCourseItem>,
        val loadFailed: Boolean = false
    )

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
        private const val REQ_OPEN_APP_TEMPLATE = 5

        private val DATE_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy/M/d")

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

        /** 读取指定小组件实例目标日期与当日全部课程（Provider 与 API 26~30 Service 共用） */
        internal suspend fun loadWidgetDayState(
            app: QutApplication,
            appWidgetId: Int,
            today: LocalDate = LocalDate.now()
        ): WidgetDayState {
            val prefs = app.preferences
            val dayOffset = prefs.getWidgetDayOffset(appWidgetId, today)
                .coerceIn(MIN_DAY_OFFSET, MAX_DAY_OFFSET)
            val campus = prefs.campus
            val targetDate = today.plusDays(dayOffset.toLong())
            val termStartDate = TermCalendar.parseTermStart(prefs.termStartDate)
            val rawWeekNumber = TermCalendar.rawWeekNumber(termStartDate, targetDate)
            val dayOfWeek = targetDate.dayOfWeek.value // 1 (周一) 至 7 (周日)

            if (rawWeekNumber <= 0) {
                return WidgetDayState(
                    dayOffset = dayOffset,
                    targetDate = targetDate,
                    rawWeekNumber = rawWeekNumber,
                    dayOfWeek = dayOfWeek,
                    termLabel = prefs.termLabel,
                    courseItems = emptyList()
                )
            }

            return try {
                val courseItems = app.database.courseDao().getCoursesForDay(dayOfWeek)
                    .map { it.toModel() }
                    .filter { it.isActiveInWeek(rawWeekNumber) && !it.isPractice }
                    .sortedBy { it.startPeriod }
                    .map { WidgetLayoutCalculator.formatCourseItem(it, campus) }
                WidgetDayState(
                    dayOffset = dayOffset,
                    targetDate = targetDate,
                    rawWeekNumber = rawWeekNumber,
                    dayOfWeek = dayOfWeek,
                    termLabel = prefs.termLabel,
                    courseItems = courseItems
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Error fetching courses for widget", e)
                WidgetDayState(
                    dayOffset = dayOffset,
                    targetDate = targetDate,
                    rawWeekNumber = rawWeekNumber,
                    dayOfWeek = dayOfWeek,
                    termLabel = prefs.termLabel,
                    courseItems = emptyList(),
                    loadFailed = true
                )
            }
        }

        /** 构造单门课程卡片 RemoteViews（API 31+ 内联集合与 API 26~30 Factory 共用） */
        internal fun buildCourseItemViews(
            packageName: String,
            item: WidgetLayoutCalculator.WidgetCourseItem
        ): RemoteViews = RemoteViews(packageName, R.layout.widget_course_item).apply {
            setTextViewText(R.id.tv_item_start_time, item.startTime)
            setTextViewText(R.id.tv_item_end_time, item.endTime)
            setTextViewText(R.id.tv_item_title, item.title)
            setTextViewText(R.id.tv_item_meta, item.metaLine)
            setInt(R.id.iv_item_accent, "setColorFilter", item.accentColorArgb)
            setOnClickFillInIntent(R.id.layout_widget_course_item, Intent())
        }
    }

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
        val state = loadWidgetDayState(app, appWidgetId)
        val dateString = state.targetDate.format(DATE_FORMATTER)

        val weekSegment = if (state.rawWeekNumber <= 0) {
            context.getString(R.string.widget_vacation_label)
        } else {
            context.getString(R.string.widget_week_n, state.rawWeekNumber)
        }
        val baseSubtitle = "${state.termLabel} | $weekSegment ${dayNameOf(state.dayOfWeek)}"
        val subtitle = if (state.courseItems.isNotEmpty()) {
            "$baseSubtitle · ${context.getString(R.string.widget_course_count, state.courseItems.size)}"
        } else {
            baseSubtitle
        }

        views.setTextViewText(R.id.tv_widget_date, dateString)
        views.setTextViewText(R.id.tv_widget_sub, subtitle)
        applyDayButtons(context, views, appWidgetId, state.dayOffset)

        val needsLegacyDataNotify: Boolean
        when {
            state.rawWeekNumber <= 0 -> {
                views.setViewVisibility(R.id.layout_empty_state, View.VISIBLE)
                views.setViewVisibility(R.id.lv_widget_courses, View.GONE)
                views.setTextViewText(R.id.tv_empty_text, context.getString(R.string.widget_vacation_empty))
                needsLegacyDataNotify = false
            }
            state.loadFailed -> {
                views.setViewVisibility(R.id.layout_empty_state, View.VISIBLE)
                views.setViewVisibility(R.id.lv_widget_courses, View.GONE)
                views.setTextViewText(R.id.tv_empty_text, context.getString(R.string.widget_load_failed))
                needsLegacyDataNotify = false
            }
            state.courseItems.isEmpty() -> {
                views.setViewVisibility(R.id.layout_empty_state, View.VISIBLE)
                views.setViewVisibility(R.id.lv_widget_courses, View.GONE)
                views.setTextViewText(R.id.tv_empty_text, emptyTextOf(context, state.dayOffset))
                needsLegacyDataNotify = false
            }
            else -> {
                views.setViewVisibility(R.id.layout_empty_state, View.GONE)
                views.setViewVisibility(R.id.lv_widget_courses, View.VISIBLE)
                views.setPendingIntentTemplate(R.id.lv_widget_courses, openAppTemplatePending(context))
                needsLegacyDataNotify = bindCourseList(context, views, appWidgetId, state.courseItems)
            }
        }

        views.setOnClickPendingIntent(R.id.widget_root, openAppPending(context))
        views.setOnClickPendingIntent(
            R.id.tv_empty_text,
            if (state.loadFailed) {
                broadcastPending(context, ACTION_REFRESH, appWidgetId, REQ_REFRESH)
            } else {
                openAppPending(context)
            }
        )

        Log.d(
            TAG,
            "updateAppWidget id=$appWidgetId date=$dateString week=${state.rawWeekNumber} courses=${state.courseItems.size}"
        )
        appWidgetManager.updateAppWidget(appWidgetId, views)
        if (needsLegacyDataNotify) {
            @Suppress("DEPRECATION")
            appWidgetManager.notifyAppWidgetViewDataChanged(appWidgetId, R.id.lv_widget_courses)
        }
    }

    private fun bindCourseList(
        context: Context,
        views: RemoteViews,
        appWidgetId: Int,
        items: List<WidgetLayoutCalculator.WidgetCourseItem>
    ): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            bindInlineCollection(context, views, items)
            false
        } else {
            val serviceIntent = Intent(context, ScheduleWidgetService::class.java).apply {
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
                // 每个 widgetId 独立 URI，避免不同实例复用同一套 RemoteViewsFactory
                data = Uri.parse(toUri(Intent.URI_INTENT_SCHEME))
            }
            @Suppress("DEPRECATION")
            views.setRemoteAdapter(R.id.lv_widget_courses, serviceIntent)
            true
        }
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun bindInlineCollection(
        context: Context,
        views: RemoteViews,
        items: List<WidgetLayoutCalculator.WidgetCourseItem>
    ) {
        val builder = RemoteViews.RemoteCollectionItems.Builder()
            .setHasStableIds(true)
            .setViewTypeCount(1)
        for (item in items) {
            builder.addItem(item.stableId, buildCourseItemViews(context.packageName, item))
        }
        views.setRemoteAdapter(R.id.lv_widget_courses, builder.build())
    }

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

    private fun openAppTemplatePending(context: Context): PendingIntent {
        val appIntent = Intent(context, MainActivity::class.java)
        val mutableFlag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PendingIntent.FLAG_MUTABLE
        } else {
            0
        }
        return PendingIntent.getActivity(
            context,
            REQ_OPEN_APP_TEMPLATE,
            appIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or mutableFlag
        )
    }
}
