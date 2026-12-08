package cn.edu.qut.campus.service

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.provider.CalendarContract
import cn.edu.qut.campus.QutApplication
import cn.edu.qut.campus.R
import cn.edu.qut.campus.data.local.AppPreferences
import cn.edu.qut.campus.data.model.CampusPeriod
import cn.edu.qut.campus.data.model.Course
import cn.edu.qut.campus.domain.TermCalendar
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Locale
import java.util.TimeZone

class CalendarSyncManager(context: Context) {

    companion object {
        private const val CALENDAR_ACCOUNT_NAME = "qut_schedule_calendar"
        private const val CALENDAR_ACCOUNT_TYPE = CalendarContract.ACCOUNT_TYPE_LOCAL

        val DEFAULT_TERM_START: String = AppPreferences.DEFAULT_TERM_START
    }

    private val appContext: Context = context.applicationContext
    private val prefs: AppPreferences = QutApplication.instance.preferences
    private val syncMutex = Mutex()

    /** 一条待写入日历的课程事件（纯数据，不含任何 I/O 结果） */
    private data class CalendarEvent(
        val title: String,
        val location: String,
        val description: String,
        val startMillis: Long,
        val endMillis: Long
    )

    private fun Uri.asSyncAdapterUri(): Uri = buildUpon()
        .appendQueryParameter(CalendarContract.CALLER_IS_SYNCADAPTER, "true")
        .appendQueryParameter(CalendarContract.Calendars.ACCOUNT_NAME, CALENDAR_ACCOUNT_NAME)
        .appendQueryParameter(CalendarContract.Calendars.ACCOUNT_TYPE, CALENDAR_ACCOUNT_TYPE)
        .build()

    private fun calendarsSyncUri(): Uri = CalendarContract.Calendars.CONTENT_URI.asSyncAdapterUri()

    private fun eventsSyncUri(): Uri = CalendarContract.Events.CONTENT_URI.asSyncAdapterUri()

    /** 只读查询已存在的青理专属日历 ID，不存在返回 -1L（绝不在清空时顺带创建新日历） */
    private fun findCalendarId(): Long {
        val uri = CalendarContract.Calendars.CONTENT_URI
        val projection = arrayOf(CalendarContract.Calendars._ID)
        val selection = "(${CalendarContract.Calendars.ACCOUNT_NAME} = ? AND ${CalendarContract.Calendars.ACCOUNT_TYPE} = ?)"
        val selectionArgs = arrayOf(CALENDAR_ACCOUNT_NAME, CALENDAR_ACCOUNT_TYPE)

        val cursor: Cursor? = appContext.contentResolver.query(uri, projection, selection, selectionArgs, null)
        cursor?.use {
            if (it.moveToFirst()) {
                return it.getLong(0)
            }
        }
        return -1L
    }

    /** 获取或创建青理专属日历账户；若校区变更则同步刷新显示名称 */
    private fun getOrCreateCalendarId(campus: String = AppPreferences.DEFAULT_CAMPUS): Long {
        val calendarDisplayName = appContext.getString(R.string.calendar_account_display_name, campus)
        val uri = CalendarContract.Calendars.CONTENT_URI
        val projection = arrayOf(
            CalendarContract.Calendars._ID,
            CalendarContract.Calendars.CALENDAR_DISPLAY_NAME
        )
        val selection = "(${CalendarContract.Calendars.ACCOUNT_NAME} = ? AND ${CalendarContract.Calendars.ACCOUNT_TYPE} = ?)"
        val selectionArgs = arrayOf(CALENDAR_ACCOUNT_NAME, CALENDAR_ACCOUNT_TYPE)

        val cursor: Cursor? = appContext.contentResolver.query(uri, projection, selection, selectionArgs, null)
        cursor?.use {
            if (it.moveToFirst()) {
                val calId = it.getLong(0)
                val existingName = it.getString(1).orEmpty()
                if (existingName != calendarDisplayName) {
                    val updateValues = ContentValues().apply {
                        put(CalendarContract.Calendars.NAME, calendarDisplayName)
                        put(CalendarContract.Calendars.CALENDAR_DISPLAY_NAME, calendarDisplayName)
                    }
                    val updateUri = ContentUris.withAppendedId(calendarsSyncUri(), calId)
                    runCatching { appContext.contentResolver.update(updateUri, updateValues, null, null) }
                }
                return calId
            }
        }

        val values = ContentValues().apply {
            put(CalendarContract.Calendars.ACCOUNT_NAME, CALENDAR_ACCOUNT_NAME)
            put(CalendarContract.Calendars.ACCOUNT_TYPE, CALENDAR_ACCOUNT_TYPE)
            put(CalendarContract.Calendars.NAME, calendarDisplayName)
            put(CalendarContract.Calendars.CALENDAR_DISPLAY_NAME, calendarDisplayName)
            put(CalendarContract.Calendars.CALENDAR_COLOR, 0xFF006494.toInt())
            put(CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL, CalendarContract.Calendars.CAL_ACCESS_OWNER)
            put(CalendarContract.Calendars.OWNER_ACCOUNT, CALENDAR_ACCOUNT_NAME)
            put(CalendarContract.Calendars.VISIBLE, 1)
            put(CalendarContract.Calendars.SYNC_EVENTS, 1)
        }

        val insertedUri = appContext.contentResolver.insert(calendarsSyncUri(), values)
        return insertedUri?.lastPathSegment?.toLongOrNull() ?: -1L
    }

    /** 清空旧课表事件（只读查找日历 ID，不创建新日历；以 SyncAdapter URI 彻底物理删除防墓碑泄漏） */
    suspend fun clearCalendar(): Boolean = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            try {
                val calId = findCalendarId()
                if (calId != -1L) {
                    appContext.contentResolver.delete(
                        eventsSyncUri(),
                        "${CalendarContract.Events.CALENDAR_ID} = ?",
                        arrayOf(calId.toString())
                    )
                }
                true
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
        }
    }

    /** 批量同步课程至系统日历（串行加锁、按周一对齐教学周、尊重 reminderMinutes == 0） */
    suspend fun syncCoursesToCalendar(
        courses: List<Course>,
        termStartDate: String = prefs.termStartDate,
        reminderMinutes: Int = prefs.calendarReminderMinutes,
        campus: String = prefs.campus
    ): Result<Int> = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            try {
                val effectiveReminder = reminderMinutes.coerceAtLeast(0)

                val calId = getOrCreateCalendarId(campus)
                if (calId == -1L) {
                    return@withLock Result.failure(
                        Exception(appContext.getString(R.string.calendar_error_no_account))
                    )
                }

                // ---------- 第一步：纯计算，先把所有事件构建好（此阶段不产生任何写入） ----------
                val termStart = TermCalendar.parseTermStart(termStartDate)
                val zone = ZoneId.systemDefault()
                val timezone = TimeZone.getDefault().id
                val pendingEvents = ArrayList<CalendarEvent>(courses.size * 4)

                for (course in courses) {
                    if (course.isPractice) continue

                    val (startTimeStr, endTimeStr) = CampusPeriod.getTimeRange(
                        course.startPeriod,
                        course.endPeriod,
                        campus
                    )
                    val startParts = startTimeStr.split(":")
                    val endParts = endTimeStr.split(":")
                    val startHour = startParts.getOrNull(0)?.toIntOrNull() ?: continue
                    val startMinute = startParts.getOrNull(1)?.toIntOrNull() ?: 0
                    val endHour = endParts.getOrNull(0)?.toIntOrNull() ?: continue
                    val endMinute = endParts.getOrNull(1)?.toIntOrNull() ?: 0

                    for (week in course.weeksList) {
                        val eventDate = TermCalendar.dateFor(termStart, week, course.dayOfWeek)
                        val startDateTime = LocalDateTime.of(
                            eventDate.year, eventDate.month, eventDate.dayOfMonth, startHour, startMinute
                        )
                        val endDateTime = LocalDateTime.of(
                            eventDate.year, eventDate.month, eventDate.dayOfMonth, endHour, endMinute
                        )

                        pendingEvents += CalendarEvent(
                            title = appContext.getString(R.string.calendar_event_title, course.name),
                            location = "${course.classroom} (${course.teacher})",
                            description = appContext.getString(
                                R.string.calendar_event_description,
                                campus,
                                course.classroom,
                                course.teacher,
                                course.startPeriod,
                                course.endPeriod,
                                String.format(Locale.US, "%.1f", course.credit)
                            ),
                            startMillis = startDateTime.atZone(zone).toInstant().toEpochMilli(),
                            endMillis = endDateTime.atZone(zone).toInstant().toEpochMilli()
                        )
                    }
                }

                // ---------- 第二步：先彻底删除旧事件，再顺序插入新事件 ----------
                var eventCount = 0
                var calendarCleared = false
                val writtenIndices = HashSet<Int>()

                try {
                    appContext.contentResolver.delete(
                        eventsSyncUri(),
                        "${CalendarContract.Events.CALENDAR_ID} = ?",
                        arrayOf(calId.toString())
                    )
                    calendarCleared = true

                    pendingEvents.forEachIndexed { index, event ->
                        val eventId = runCatching { insertEvent(calId, event, timezone) }.getOrNull()
                            ?: return@forEachIndexed
                        writtenIndices += index
                        eventCount++
                        if (effectiveReminder > 0) {
                            runCatching { insertReminder(eventId, effectiveReminder) }
                        }
                    }
                } catch (e: CancellationException) {
                    if (calendarCleared) {
                        makeUpPartialWrite(calId, pendingEvents, writtenIndices, effectiveReminder, timezone)
                    }
                    throw e
                }

                if (eventCount == 0 && pendingEvents.isNotEmpty()) {
                    Result.failure(Exception(appContext.getString(R.string.calendar_error_write_failed)))
                } else {
                    Result.success(eventCount)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        }
    }

    private fun insertEvent(calId: Long, event: CalendarEvent, timezone: String): Long? {
        val eventValues = ContentValues().apply {
            put(CalendarContract.Events.CALENDAR_ID, calId)
            put(CalendarContract.Events.TITLE, event.title)
            put(CalendarContract.Events.EVENT_LOCATION, event.location)
            put(CalendarContract.Events.DESCRIPTION, event.description)
            put(CalendarContract.Events.DTSTART, event.startMillis)
            put(CalendarContract.Events.DTEND, event.endMillis)
            put(CalendarContract.Events.EVENT_TIMEZONE, timezone)
            put(CalendarContract.Events.STATUS, CalendarContract.Events.STATUS_CONFIRMED)
        }
        val eventUri: Uri? = appContext.contentResolver.insert(CalendarContract.Events.CONTENT_URI, eventValues)
        return eventUri?.lastPathSegment?.toLongOrNull()?.takeIf { it > 0L }
    }

    private fun insertReminder(eventId: Long, minutes: Int): Boolean {
        val reminderValues = ContentValues().apply {
            put(CalendarContract.Reminders.EVENT_ID, eventId)
            put(CalendarContract.Reminders.MINUTES, minutes)
            put(CalendarContract.Reminders.METHOD, CalendarContract.Reminders.METHOD_ALERT)
        }
        val uri: Uri? = appContext.contentResolver.insert(CalendarContract.Reminders.CONTENT_URI, reminderValues)
        return uri != null
    }

    private suspend fun makeUpPartialWrite(
        calId: Long,
        events: List<CalendarEvent>,
        alreadyWritten: Set<Int>,
        reminderMinutes: Int,
        timezone: String
    ) {
        withContext(NonCancellable) {
            events.forEachIndexed { index, event ->
                if (index in alreadyWritten) return@forEachIndexed
                val eventId = runCatching { insertEvent(calId, event, timezone) }.getOrNull()
                    ?: return@forEachIndexed
                if (reminderMinutes > 0) {
                    runCatching { insertReminder(eventId, reminderMinutes) }
                }
            }
        }
    }
}
