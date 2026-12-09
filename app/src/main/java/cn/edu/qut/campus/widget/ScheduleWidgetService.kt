package cn.edu.qut.campus.widget

import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.util.Log
import android.widget.RemoteViews
import android.widget.RemoteViewsService
import cn.edu.qut.campus.QutApplication
import cn.edu.qut.campus.domain.WidgetLayoutCalculator
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/**
 * Android 8~11 (API 26~30) 桌面小组件 ListView 适配器服务。
 * Android 12+ (API 31+) 已由 [ScheduleWidgetProvider] 直接通过 RemoteCollectionItems 内联推送。
 */
class ScheduleWidgetService : RemoteViewsService() {

    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory {
        val appWidgetId = intent.getIntExtra(
            AppWidgetManager.EXTRA_APPWIDGET_ID,
            AppWidgetManager.INVALID_APPWIDGET_ID
        )
        return ScheduleRemoteViewsFactory(applicationContext, appWidgetId)
    }

    private class ScheduleRemoteViewsFactory(
        private val context: Context,
        private val appWidgetId: Int
    ) : RemoteViewsFactory {

        private var items: List<WidgetLayoutCalculator.WidgetCourseItem> = emptyList()

        override fun onCreate() = Unit

        override fun onDataSetChanged() {
            val app = context.applicationContext as? QutApplication ?: QutApplication.instance
            items = runCatching {
                runBlocking {
                    withTimeout(4_000L) {
                        val state = ScheduleWidgetProvider.loadWidgetDayState(app, appWidgetId)
                        state.courseItems
                    }
                }
            }.getOrElse { e ->
                Log.e("ScheduleWidgetService", "Failed to load widget courses", e)
                emptyList()
            }
        }

        override fun onDestroy() {
            items = emptyList()
        }

        override fun getCount(): Int = items.size

        override fun getViewAt(position: Int): RemoteViews {
            val item = items.getOrNull(position) ?: return loadingView
            return ScheduleWidgetProvider.buildCourseItemViews(context.packageName, item)
        }

        override fun getLoadingView(): RemoteViews =
            RemoteViews(context.packageName, cn.edu.qut.campus.R.layout.widget_course_item)

        override fun getViewTypeCount(): Int = 1

        override fun getItemId(position: Int): Long =
            items.getOrNull(position)?.stableId ?: position.toLong()

        override fun hasStableIds(): Boolean = true
    }
}
