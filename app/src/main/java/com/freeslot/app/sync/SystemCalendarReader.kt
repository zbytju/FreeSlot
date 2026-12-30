package com.freeslot.app.sync

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import androidx.core.content.ContextCompat
import com.freeslot.app.engine.DeviceCalendar
import com.freeslot.app.engine.HolidayCalendarEngine
import com.freeslot.app.engine.RawCalendarEvent
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

class SystemCalendarReader(private val context: Context) {

    fun hasCalendarPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_CALENDAR,
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun listCalendars(): List<DeviceCalendar> {
        if (!hasCalendarPermission()) return emptyList()
        val projection = arrayOf(
            CalendarContract.Calendars._ID,
            CalendarContract.Calendars.CALENDAR_DISPLAY_NAME,
            CalendarContract.Calendars.ACCOUNT_NAME,
            CalendarContract.Calendars.ACCOUNT_TYPE,
            CalendarContract.Calendars.CALENDAR_COLOR,
            CalendarContract.Calendars.IS_PRIMARY,
            CalendarContract.Calendars.VISIBLE,
        )
        val out = mutableListOf<DeviceCalendar>()
        runCatching {
            context.contentResolver.query(
                CalendarContract.Calendars.CONTENT_URI,
                projection,
                null,
                null,
                "${CalendarContract.Calendars.IS_PRIMARY} DESC, ${CalendarContract.Calendars.CALENDAR_DISPLAY_NAME} ASC",
            )?.use { c ->
                val idxId = c.getColumnIndexOrThrow(CalendarContract.Calendars._ID)
                val idxName = c.getColumnIndexOrThrow(CalendarContract.Calendars.CALENDAR_DISPLAY_NAME)
                val idxAcc = c.getColumnIndexOrThrow(CalendarContract.Calendars.ACCOUNT_NAME)
                val idxType = c.getColumnIndexOrThrow(CalendarContract.Calendars.ACCOUNT_TYPE)
                val idxColor = c.getColumnIndexOrThrow(CalendarContract.Calendars.CALENDAR_COLOR)
                val idxPrimary = c.getColumnIndex(CalendarContract.Calendars.IS_PRIMARY)
                while (c.moveToNext()) {
                    val id = c.getLong(idxId)
                    val name = c.getString(idxName).orEmpty().ifBlank { "日历 #$id" }
                    val acc = c.getString(idxAcc).orEmpty()
                    val accType = c.getString(idxType).orEmpty()
                    val color = c.getInt(idxColor)
                    val primary = idxPrimary >= 0 && c.getInt(idxPrimary) == 1
                    out.add(DeviceCalendar(id, name, acc, accType, color, primary))
                }
            }
        }
        return out
    }

    /**
     * Suggest default selected calendars on first run: select non-holiday calendars.
     */
    fun suggestDefaultCalendarIds(calendars: List<DeviceCalendar>): Set<Long> {
        val holidayKeywords = listOf("holiday", "节假日", "节日", "生日", "birthday", "lunar", "农历", "黄历", "天气")
        val preferred = calendars.filter { cal ->
            val lower = "${cal.displayName} ${cal.accountName}".lowercase()
            holidayKeywords.none { kw -> lower.contains(kw) }
        }
        return (preferred.ifEmpty { calendars }).map { it.id }.toSet()
    }

    /**
     * Suggest calendars that look like academic course timetables so they automatically
     * skip public holidays & winter/summer vacations out of the box.
     */
    fun suggestDefaultCourseCalendarIds(calendars: List<DeviceCalendar>): Set<Long> {
        val courseKeywords = listOf(
            "coursetable", "course", "timetable", "课表", "课程",
            "大学", "学院", "学校", "学期", "class_schedule",
        )
        return calendars.filter { cal ->
            val lower = "${cal.displayName} ${cal.accountName} ${cal.accountType}".lowercase()
            courseKeywords.any { kw -> lower.contains(kw) }
        }.map { it.id }.toSet()
    }

    /**
     * Extract statutory off-days from device holiday calendars (if present) as a supplement
     * to the built-in holiday table. Properly handles UTC-midnight ALL_DAY instances.
     */
    fun readSystemHolidayDates(
        windowStartDate: LocalDate,
        windowDays: Int,
        zoneId: ZoneId,
    ): Map<String, String> {
        if (!hasCalendarPermission()) return emptyMap()
        val holidayCalKeywords = listOf("holiday", "节假日")
        val holidayCalIds = listCalendars()
            .filter { cal ->
                val lower = "${cal.displayName} ${cal.accountName} ${cal.accountType}".lowercase()
                holidayCalKeywords.any { kw -> lower.contains(kw) }
            }
            .map { it.id }
            .toSet()
        if (holidayCalIds.isEmpty()) return emptyMap()

        val queryStartMs = windowStartDate.minusDays(1).atStartOfDay(zoneId).toInstant().toEpochMilli()
        val queryEndMs = windowStartDate.plusDays((windowDays + 2).toLong()).atStartOfDay(zoneId).toInstant().toEpochMilli()

        val uriBuilder = CalendarContract.Instances.CONTENT_URI.buildUpon()
        ContentUris.appendId(uriBuilder, queryStartMs)
        ContentUris.appendId(uriBuilder, queryEndMs)

        val projection = arrayOf(
            CalendarContract.Instances.CALENDAR_ID,
            CalendarContract.Instances.TITLE,
            CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.END,
            CalendarContract.Instances.ALL_DAY,
        )

        val fmt = DateTimeFormatter.ISO_LOCAL_DATE
        val out = linkedMapOf<String, String>()
        runCatching {
            context.contentResolver.query(
                uriBuilder.build(),
                projection,
                null,
                null,
                "${CalendarContract.Instances.BEGIN} ASC",
            )?.use { c ->
                val idxCal = c.getColumnIndexOrThrow(CalendarContract.Instances.CALENDAR_ID)
                val idxTitle = c.getColumnIndexOrThrow(CalendarContract.Instances.TITLE)
                val idxBegin = c.getColumnIndexOrThrow(CalendarContract.Instances.BEGIN)
                val idxEnd = c.getColumnIndexOrThrow(CalendarContract.Instances.END)
                val idxAllDay = c.getColumnIndexOrThrow(CalendarContract.Instances.ALL_DAY)

                while (c.moveToNext()) {
                    if (c.getLong(idxCal) !in holidayCalIds) continue
                    val title = c.getString(idxTitle).orEmpty().trim()
                    if (!HolidayCalendarEngine.isSystemHolidayOffTitle(title)) continue
                    val begin = c.getLong(idxBegin)
                    val end = c.getLong(idxEnd)
                    if (end <= begin) continue
                    val isAllDay = c.getInt(idxAllDay) == 1
                    val targetZone = if (isAllDay) ZoneOffset.UTC else zoneId
                    val startDate = Instant.ofEpochMilli(begin).atZone(targetZone).toLocalDate()
                    val endDateExclusive = Instant.ofEpochMilli(end - 1L).atZone(targetZone).toLocalDate()
                    var cur = startDate
                    var guard = 0
                    while (!cur.isAfter(endDateExclusive) && guard < 30) {
                        out[cur.format(fmt)] = title.take(16)
                        cur = cur.plusDays(1)
                        guard++
                    }
                }
            }
        }
        return out
    }

    fun readInstances(
        windowStartDate: LocalDate,
        windowDays: Int,
        zoneId: ZoneId,
        selectedCalendarIds: Set<Long>,
    ): List<RawCalendarEvent> {
        if (!hasCalendarPermission() || selectedCalendarIds.isEmpty()) return emptyList()

        // Expand query range by +-1 day to safely capture cross-midnight events
        val queryStartMs = windowStartDate.minusDays(1).atStartOfDay(zoneId).toInstant().toEpochMilli()
        val queryEndMs = windowStartDate.plusDays((windowDays + 1).toLong()).atStartOfDay(zoneId).toInstant().toEpochMilli()

        val calMap = listCalendars().associateBy { it.id }

        val uriBuilder = CalendarContract.Instances.CONTENT_URI.buildUpon()
        ContentUris.appendId(uriBuilder, queryStartMs)
        ContentUris.appendId(uriBuilder, queryEndMs)

        val projection = arrayOf(
            CalendarContract.Instances._ID,
            CalendarContract.Instances.EVENT_ID,
            CalendarContract.Instances.CALENDAR_ID,
            CalendarContract.Instances.TITLE,
            CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.END,
            CalendarContract.Instances.ALL_DAY,
            CalendarContract.Instances.AVAILABILITY,
            CalendarContract.Instances.SELF_ATTENDEE_STATUS,
        )

        val out = mutableListOf<RawCalendarEvent>()
        runCatching {
            context.contentResolver.query(
                uriBuilder.build(),
                projection,
                null,
                null,
                "${CalendarContract.Instances.BEGIN} ASC",
            )?.use { c ->
                val idxId = c.getColumnIndexOrThrow(CalendarContract.Instances._ID)
                val idxEventId = c.getColumnIndexOrThrow(CalendarContract.Instances.EVENT_ID)
                val idxCalId = c.getColumnIndexOrThrow(CalendarContract.Instances.CALENDAR_ID)
                val idxTitle = c.getColumnIndexOrThrow(CalendarContract.Instances.TITLE)
                val idxBegin = c.getColumnIndexOrThrow(CalendarContract.Instances.BEGIN)
                val idxEnd = c.getColumnIndexOrThrow(CalendarContract.Instances.END)
                val idxAllDay = c.getColumnIndexOrThrow(CalendarContract.Instances.ALL_DAY)
                val idxAvail = c.getColumnIndexOrThrow(CalendarContract.Instances.AVAILABILITY)
                val idxSelf = c.getColumnIndexOrThrow(CalendarContract.Instances.SELF_ATTENDEE_STATUS)

                while (c.moveToNext()) {
                    val calId = c.getLong(idxCalId)
                    if (calId !in selectedCalendarIds) continue
                    val begin = c.getLong(idxBegin)
                    val end = c.getLong(idxEnd)
                    if (end <= begin) continue
                    out.add(
                        RawCalendarEvent(
                            instanceId = c.getLong(idxId),
                            eventId = c.getLong(idxEventId),
                            calendarId = calId,
                            calendarName = calMap[calId]?.displayName ?: "系统日历",
                            title = c.getString(idxTitle).orEmpty(),
                            startEpochMs = begin,
                            endEpochMs = end,
                            allDay = c.getInt(idxAllDay) == 1,
                            availability = c.getInt(idxAvail),
                            selfAttendeeStatus = c.getInt(idxSelf),
                        )
                    )
                }
            }
        }
        return out
    }
}
