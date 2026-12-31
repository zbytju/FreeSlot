package com.freeslot.app.sync

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import androidx.core.content.ContextCompat
import com.freeslot.app.engine.DeviceCalendar
import com.freeslot.app.engine.HolidayCalendarEngine
import com.freeslot.app.engine.RawCalendarEvent
import com.freeslot.app.engine.ScheduleSanitizerEngine
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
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

    fun hasCalendarWritePermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.WRITE_CALENDAR,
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
            CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL,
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
                val idxAccess = c.getColumnIndex(CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL)
                while (c.moveToNext()) {
                    val id = c.getLong(idxId)
                    val name = c.getString(idxName).orEmpty().ifBlank { "日历 #$id" }
                    val acc = c.getString(idxAcc).orEmpty()
                    val accType = c.getString(idxType).orEmpty()
                    val color = c.getInt(idxColor)
                    val primary = idxPrimary >= 0 && c.getInt(idxPrimary) == 1
                    val access = if (idxAccess >= 0) c.getInt(idxAccess) else 0
                    val writable = access >= CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR
                    out.add(DeviceCalendar(id, name, acc, accType, color, primary, writable))
                }
            }
        }
        return out
    }

    fun suggestDefaultWriteCalendarId(calendars: List<DeviceCalendar>): Long? {
        val skipKeywords = listOf(
            "holiday", "节假日", "节日", "生日", "birthday", "lunar", "农历",
            "coursetable", "course", "课表", "message", "重要日",
        )
        val writable = calendars.filter { it.isWritable }
        val preferred = writable.firstOrNull { cal ->
            val lower = "${cal.displayName} ${cal.accountName} ${cal.accountType}".lowercase()
            skipKeywords.none { kw -> lower.contains(kw) }
        }
        return (preferred ?: writable.firstOrNull())?.id
    }

    /**
     * Check if the phone's System Calendar already contains a near-duplicate event
     * (same date, high time overlap, and similar title) before inserting a new AI schedule.
     */
    fun findExistingSimilarEventId(
        title: String,
        dateStr: String,
        startHHMM: String,
        endHHMM: String,
        calendarIds: Set<Long> = emptySet(),
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): Long? {
        if (!hasCalendarPermission() || title.isBlank()) return null
        return runCatching {
            val date = LocalDate.parse(dateStr.trim(), DateTimeFormatter.ISO_LOCAL_DATE)
            val sMin = ScheduleSanitizerEngine.parseMinutes(startHHMM, 9 * 60)
            val eMin = ScheduleSanitizerEngine.parseMinutes(endHHMM, (sMin + 60).coerceAtMost(1440))
            if (eMin <= sMin) return@runCatching null

            val dayStartMs = date.atStartOfDay(zoneId).toInstant().toEpochMilli()
            val dayEndMs = date.plusDays(1).atStartOfDay(zoneId).toInstant().toEpochMilli()

            val builder = CalendarContract.Instances.CONTENT_URI.buildUpon()
            ContentUris.appendId(builder, dayStartMs)
            ContentUris.appendId(builder, dayEndMs)

            val projection = arrayOf(
                CalendarContract.Instances.EVENT_ID,
                CalendarContract.Instances.CALENDAR_ID,
                CalendarContract.Instances.TITLE,
                CalendarContract.Instances.BEGIN,
                CalendarContract.Instances.END,
                CalendarContract.Instances.ALL_DAY,
            )

            context.contentResolver.query(builder.build(), projection, null, null, null)?.use { c ->
                val idxEventId = c.getColumnIndexOrThrow(CalendarContract.Instances.EVENT_ID)
                val idxCalId = c.getColumnIndexOrThrow(CalendarContract.Instances.CALENDAR_ID)
                val idxTitle = c.getColumnIndexOrThrow(CalendarContract.Instances.TITLE)
                val idxBegin = c.getColumnIndexOrThrow(CalendarContract.Instances.BEGIN)
                val idxEnd = c.getColumnIndexOrThrow(CalendarContract.Instances.END)
                val idxAllDay = c.getColumnIndexOrThrow(CalendarContract.Instances.ALL_DAY)

                while (c.moveToNext()) {
                    if (c.getInt(idxAllDay) == 1) continue
                    val calId = c.getLong(idxCalId)
                    if (calendarIds.isNotEmpty() && calId !in calendarIds) continue
                    val evTitle = c.getString(idxTitle).orEmpty()
                    val evBeginMs = c.getLong(idxBegin)
                    val evEndMs = c.getLong(idxEnd)
                    if (evEndMs <= evBeginMs) continue

                    val evStartZdt = Instant.ofEpochMilli(evBeginMs).atZone(zoneId)
                    val evEndZdt = Instant.ofEpochMilli(evEndMs).atZone(zoneId)
                    val evStartMin = if (evStartZdt.toLocalDate() < date) 0 else evStartZdt.hour * 60 + evStartZdt.minute
                    val evEndMin = if (evEndZdt.toLocalDate() > date) 1440 else evEndZdt.hour * 60 + evEndZdt.minute

                    if (isNearDuplicateEvent(title, sMin, eMin, evTitle, evStartMin, evEndMin)) {
                        return@runCatching c.getLong(idxEventId)
                    }
                }
            }
            null
        }.getOrNull()
    }

    fun insertEvent(
        calendarId: Long,
        title: String,
        dateStr: String,
        startHHMM: String,
        endHHMM: String,
        location: String,
        description: String,
        isTentative: Boolean,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): Long? {
        if (!hasCalendarWritePermission() || calendarId <= 0L) return null
        return runCatching {
            val date = LocalDate.parse(dateStr.trim(), DateTimeFormatter.ISO_LOCAL_DATE)
            val sMin = ScheduleSanitizerEngine.parseMinutes(startHHMM, 9 * 60)
            val eMin = ScheduleSanitizerEngine.parseMinutes(endHHMM, (sMin + 60).coerceAtMost(1440))
            if (eMin <= sMin) return@runCatching null

            val startMs = date.atTime(LocalTime.of(sMin / 60, sMin % 60)).atZone(zoneId).toInstant().toEpochMilli()
            val endMs = if (eMin >= 1440) {
                date.plusDays(1).atStartOfDay(zoneId).toInstant().toEpochMilli()
            } else {
                date.atTime(LocalTime.of(eMin / 60, eMin % 60)).atZone(zoneId).toInstant().toEpochMilli()
            }

            val values = ContentValues().apply {
                put(CalendarContract.Events.CALENDAR_ID, calendarId)
                put(CalendarContract.Events.TITLE, title.trim().ifBlank { "AI 提炼日程" })
                put(CalendarContract.Events.DTSTART, startMs)
                put(CalendarContract.Events.DTEND, endMs)
                put(CalendarContract.Events.EVENT_TIMEZONE, zoneId.id)
                put(
                    CalendarContract.Events.AVAILABILITY,
                    if (isTentative) CalendarContract.Events.AVAILABILITY_TENTATIVE else CalendarContract.Events.AVAILABILITY_BUSY,
                )
                if (location.isNotBlank()) {
                    put(CalendarContract.Events.EVENT_LOCATION, location.trim())
                }
                if (description.isNotBlank()) {
                    put(CalendarContract.Events.DESCRIPTION, description.trim())
                }
            }
            val uri = context.contentResolver.insert(CalendarContract.Events.CONTENT_URI, values) ?: return@runCatching null
            ContentUris.parseId(uri)
        }.getOrNull()
    }

    /**
     * Idempotently update a local calendar event's availability (BUSY vs TENTATIVE).
     * Returns true ONLY when the stored availability actually changed (preventing observer loops).
     */
    fun updateEventAvailability(eventId: Long, isTentative: Boolean): Boolean {
        if (!hasCalendarPermission() || !hasCalendarWritePermission() || eventId <= 0L) return false
        val target = if (isTentative) {
            CalendarContract.Events.AVAILABILITY_TENTATIVE
        } else {
            CalendarContract.Events.AVAILABILITY_BUSY
        }
        return runCatching {
            val uri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, eventId)
            val current = context.contentResolver.query(
                uri,
                arrayOf(CalendarContract.Events.AVAILABILITY),
                null,
                null,
                null,
            )?.use { c ->
                if (c.moveToFirst()) c.getInt(0) else null
            }
            if (current == null || current == target) return@runCatching false
            val values = ContentValues().apply {
                put(CalendarContract.Events.AVAILABILITY, target)
            }
            context.contentResolver.update(uri, values, null, null) > 0
        }.getOrDefault(false)
    }

    fun deleteEvent(eventId: Long): Boolean {
        if (!hasCalendarWritePermission() || eventId <= 0L) return false
        return runCatching {
            val uri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, eventId)
            context.contentResolver.delete(uri, null, null) > 0
        }.getOrDefault(false)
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

    companion object {
        fun normalizeTitleForDedup(raw: String): String {
            val sb = StringBuilder(raw.length)
            for (ch in raw.lowercase()) {
                if (ch.isLetterOrDigit() || ch in '\u4E00'..'\u9FFF') {
                    sb.append(ch)
                }
            }
            return sb.toString()
        }

        fun isSimilarTitle(a: String, b: String): Boolean {
            val na = normalizeTitleForDedup(a)
            val nb = normalizeTitleForDedup(b)
            if (na.isEmpty() || nb.isEmpty()) return false
            if (na == nb) return true
            if (minOf(na.length, nb.length) >= 2 && (na.contains(nb) || nb.contains(na))) return true
            if (na.length < 2 || nb.length < 2) {
                val sa = na.toSet()
                val sb = nb.toSet()
                val inter = sa.intersect(sb).size
                return (2.0 * inter) / maxOf(1, sa.size + sb.size) >= 0.45
            }
            val ba = (0 until na.length - 1).map { na.substring(it, it + 2) }.toSet()
            val bb = (0 until nb.length - 1).map { nb.substring(it, it + 2) }.toSet()
            val bigramDice = (2.0 * ba.intersect(bb).size) / maxOf(1, ba.size + bb.size)
            if (bigramDice >= 0.40) return true
            // Also catch Chinese abbreviations (e.g. "高等数学期末考试" vs "高数期末考试（A卷）")
            val sa = na.toSet()
            val sb = nb.toSet()
            val charInter = sa.intersect(sb).size
            val charOverlap = charInter.toDouble() / maxOf(1, minOf(sa.size, sb.size))
            return charInter >= 3 && charOverlap >= 0.60
        }

        fun isNearDuplicateEvent(
            titleA: String,
            startMinA: Int,
            endMinA: Int,
            titleB: String,
            startMinB: Int,
            endMinB: Int,
        ): Boolean {
            val overlap = maxOf(0, minOf(endMinA, endMinB) - maxOf(startMinA, startMinB))
            val minDur = maxOf(1, minOf(endMinA - startMinA, endMinB - startMinB))
            val timeClose = (startMinA == startMinB && endMinA == endMinB) ||
                ((overlap.toDouble() / minDur.toDouble()) >= 0.6 && kotlin.math.abs(startMinA - startMinB) <= 30)
            return timeClose && isSimilarTitle(titleA, titleB)
        }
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
