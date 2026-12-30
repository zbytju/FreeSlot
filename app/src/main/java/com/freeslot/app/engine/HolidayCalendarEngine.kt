package com.freeslot.app.engine

import java.time.LocalDate
import java.time.format.DateTimeFormatter

/**
 * Resolves dates on which course-table calendars should be skipped:
 * 1. Built-in China statutory public holidays (2026-2027 official schedules, offline-ready)
 * 2. Optional cached online statutory holidays (for future years, e.g. 2028+)
 * 3. Optional holiday dates extracted from the device's system holiday calendar
 * 4. User-configured vacation date ranges (winter break, summer break, custom breaks)
 *
 * Non-course calendars, manual schedules, and manual overrides are NEVER skipped by this engine.
 */
object HolidayCalendarEngine {

    private val DATE_FMT: DateTimeFormatter = DateTimeFormatter.ISO_LOCAL_DATE

    private data class BuiltInRange(
        val name: String,
        val start: String,
        val end: String,
    )

    // Official statutory off-day schedules (excluding compensatory workdays)
    private val BUILT_IN_STATUTORY_RANGES: List<BuiltInRange> = listOf(
        // 2026
        BuiltInRange("元旦", "2026-01-01", "2026-01-03"),
        BuiltInRange("春节", "2026-02-15", "2026-02-23"),
        BuiltInRange("清明节", "2026-04-04", "2026-04-06"),
        BuiltInRange("劳动节", "2026-05-01", "2026-05-05"),
        BuiltInRange("端午节", "2026-06-19", "2026-06-21"),
        BuiltInRange("中秋节", "2026-09-25", "2026-09-27"),
        BuiltInRange("国庆节", "2026-10-01", "2026-10-07"),
        // 2027
        BuiltInRange("元旦", "2027-01-01", "2027-01-03"),
        BuiltInRange("春节", "2027-02-05", "2027-02-13"),
        BuiltInRange("清明节", "2027-04-03", "2027-04-05"),
        BuiltInRange("劳动节", "2027-05-01", "2027-05-05"),
        BuiltInRange("端午节", "2027-06-09", "2027-06-09"),
        BuiltInRange("中秋节", "2027-09-15", "2027-09-15"),
        BuiltInRange("国庆节", "2027-10-01", "2027-10-07"),
    )

    private val builtInMap: Map<String, String> by lazy {
        val out = linkedMapOf<String, String>()
        for (r in BUILT_IN_STATUTORY_RANGES) {
            expandRange(r.start, r.end).forEach { d -> out[d] = r.name }
        }
        out
    }

    /**
     * Expand an inclusive YYYY-MM-DD range (capped at 400 days to guard against malformed inputs).
     */
    fun expandRange(startDateStr: String, endDateStr: String): List<String> {
        val start = runCatching { LocalDate.parse(startDateStr.trim(), DATE_FMT) }.getOrNull() ?: return emptyList()
        val end = runCatching { LocalDate.parse(endDateStr.trim(), DATE_FMT) }.getOrNull() ?: return emptyList()
        if (end.isBefore(start)) return emptyList()
        val out = mutableListOf<String>()
        var cur = start
        var guard = 0
        while (!cur.isAfter(end) && guard < 400) {
            out.add(cur.format(DATE_FMT))
            cur = cur.plusDays(1)
            guard++
        }
        return out
    }

    /**
     * Build a date -> holiday/vacation reason map for the given sync window.
     */
    fun resolveHolidayMap(
        windowStartDate: LocalDate,
        windowDays: Int,
        includeStatutoryHolidays: Boolean,
        vacationRanges: List<VacationRange>,
        systemHolidayMap: Map<String, String> = emptyMap(),
        cachedOnlineHolidayMap: Map<String, String> = emptyMap(),
    ): Map<String, String> {
        val safeDays = windowDays.coerceIn(1, 60)
        val validDates = (0 until safeDays)
            .map { windowStartDate.plusDays(it.toLong()).format(DATE_FMT) }
            .toSet()

        val result = linkedMapOf<String, String>()

        if (includeStatutoryHolidays) {
            for (d in validDates) {
                val label = cachedOnlineHolidayMap[d]
                    ?: builtInMap[d]
                    ?: systemHolidayMap[d]
                if (!label.isNullOrBlank()) {
                    result[d] = label
                }
            }
        }

        // User-configured winter/summer/custom vacation ranges always apply when enabled
        for (v in vacationRanges) {
            if (!v.enabled) continue
            val label = v.name.trim().ifBlank { "自定义假期" }
            for (d in expandRange(v.startDate, v.endDate)) {
                if (d in validDates) {
                    result[d] = label
                }
            }
        }

        return result
    }

    /**
     * Classify whether a system holiday calendar event title indicates an actual day-off
     * (and NOT a compensatory workday like "补班" / "上班").
     */
    fun isSystemHolidayOffTitle(title: String): Boolean {
        val t = title.trim()
        if (t.isEmpty()) return false
        val workKeywords = listOf("班", "补班", "调休上班", "工作日", "workday")
        if (workKeywords.any { t.contains(it, ignoreCase = true) }) return false
        val offKeywords = listOf(
            "休", "假", "元旦", "春节", "除夕", "清明", "劳动节", "五一",
            "端午", "中秋", "国庆", "holiday", "vacation",
        )
        return offKeywords.any { t.contains(it, ignoreCase = true) }
    }
}
