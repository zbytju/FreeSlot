package com.freeslot.app.engine

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Deterministic 3-layer schedule sanitization engine.
 *
 * Layer 1: System calendar events (filtered by all-day / availability / declined, split at midnight)
 * Layer 2: In-app manual schedules (one-time & weekly repeating)
 * Layer 3: Manual override rules (highest priority: FORCE_FREE carves out busy/tentative;
 *          FORCE_BUSY / FORCE_TENTATIVE elevates or replaces; newer createdAt wins)
 *
 * Output strictly strips all titles, notes, locations, and identifiers.
 */
object ScheduleSanitizerEngine {

    const val AVAILABILITY_BUSY = 0
    const val AVAILABILITY_FREE = 1
    const val AVAILABILITY_TENTATIVE = 2
    const val ATTENDEE_STATUS_DECLINED = 2

    private val DATE_FMT: DateTimeFormatter = DateTimeFormatter.ISO_LOCAL_DATE

    fun formatMinutes(mins: Int): String {
        val clamped = mins.coerceIn(0, 1440)
        val h = clamped / 60
        val m = clamped % 60
        return "%02d:%02d".format(h, m)
    }

    fun formatDurationCn(mins: Int): String {
        val safe = mins.coerceAtLeast(0)
        if (safe < 60) return "${safe} 分钟"
        val h = safe / 60
        val m = safe % 60
        return when {
            m == 0 -> "${h} 小时"
            m == 30 -> "${h}.5 小时"
            else -> "${h} 小时 ${m} 分"
        }
    }

    private data class MinuteSegment(
        val startMin: Int,
        val endMin: Int,
        val status: SlotStatus,
    )

    private enum class MinuteCell {
        FREE,
        TENTATIVE,
        BUSY,
    }

    fun shouldIncludeCalendarEvent(ev: RawCalendarEvent, config: FilterConfig): Boolean {
        if (ev.endEpochMs <= ev.startEpochMs) return false
        if (ev.eventId in config.ignoredEventIds) return false
        if (config.ignoreAllDay && ev.allDay) return false
        if (config.ignoreFreeEvents && ev.availability == AVAILABILITY_FREE) return false
        if (config.ignoreDeclined && ev.selfAttendeeStatus == ATTENDEE_STATUS_DECLINED) return false
        if (config.ignoreLongEvents) {
            val thresholdMs = config.maxEventDurationHours.coerceIn(6, 72) * 3_600_000L
            if ((ev.endEpochMs - ev.startEpochMs) >= thresholdMs) return false
        }
        return true
    }

    /**
     * Count distinct calendar events currently filtered out solely by the long/multi-day rule.
     */
    fun countFilteredLongEvents(
        calendarEvents: List<RawCalendarEvent>,
        config: FilterConfig,
    ): Int {
        if (!config.ignoreLongEvents) return 0
        val thresholdMs = config.maxEventDurationHours.coerceIn(6, 72) * 3_600_000L
        return calendarEvents
            .asSequence()
            .filter { ev ->
                ev.endEpochMs > ev.startEpochMs &&
                    ev.eventId !in config.ignoredEventIds &&
                    !(config.ignoreAllDay && ev.allDay) &&
                    !(config.ignoreFreeEvents && ev.availability == AVAILABILITY_FREE) &&
                    !(config.ignoreDeclined && ev.selfAttendeeStatus == ATTENDEE_STATUS_DECLINED) &&
                    (ev.endEpochMs - ev.startEpochMs) >= thresholdMs
            }
            .map { it.eventId }
            .distinct()
            .count()
    }

    fun isSkippedByCourseHoliday(
        ev: RawCalendarEvent,
        dateStr: String,
        config: FilterConfig,
    ): Boolean {
        if (!config.skipHolidaysForCourses) return false
        if (ev.calendarId !in config.courseCalendarIds) return false
        return dateStr in config.holidayDateLabels
    }

    /**
     * Count how many course-calendar segments on targetDate were automatically skipped due to holiday/vacation.
     */
    fun countSkippedHolidayCourseItems(
        targetDate: LocalDate,
        zoneId: ZoneId,
        calendarEvents: List<RawCalendarEvent>,
        config: FilterConfig,
    ): Pair<Int, String?> {
        if (!config.skipHolidaysForCourses || config.courseCalendarIds.isEmpty()) return 0 to null
        val dateStr = targetDate.format(DATE_FMT)
        val reason = config.holidayDateLabels[dateStr] ?: return 0 to null
        var count = 0
        for (ev in calendarEvents) {
            if (!shouldIncludeCalendarEvent(ev, config)) continue
            if (ev.calendarId !in config.courseCalendarIds) continue
            val hits = splitAcrossMidnights(ev.startEpochMs, ev.endEpochMs, zoneId)
                .count { it.first == dateStr && it.third > it.second }
            count += hits
        }
        return count to reason
    }

    fun buildPayload(
        windowStartDate: LocalDate,
        windowDays: Int,
        zoneId: ZoneId,
        calendarEvents: List<RawCalendarEvent>,
        manualRules: List<ManualRuleInput>,
        overrideRules: List<OverrideRuleInput>,
        config: FilterConfig,
    ): ScheduleSyncPayload {
        val safeDays = windowDays.coerceIn(1, 60)
        val windowEndDate = windowStartDate.plusDays((safeDays - 1).toLong())
        val validDates = (0 until safeDays).map { windowStartDate.plusDays(it.toLong()) }
        val dateSet = validDates.map { it.format(DATE_FMT) }.toSet()

        val baseByDate = mutableMapOf<String, MutableList<MinuteSegment>>()

        // Layer 1: System calendar events
        for (ev in calendarEvents) {
            if (!shouldIncludeCalendarEvent(ev, config)) continue

            val slotStatus = if (ev.availability == AVAILABILITY_TENTATIVE) {
                SlotStatus.TENTATIVE
            } else {
                SlotStatus.BUSY
            }

            splitAcrossMidnights(ev.startEpochMs, ev.endEpochMs, zoneId).forEach { (dateStr, sMin, eMin) ->
                if (dateStr in dateSet && eMin > sMin && !isSkippedByCourseHoliday(ev, dateStr, config)) {
                    baseByDate.getOrPut(dateStr) { mutableListOf() }
                        .add(MinuteSegment(sMin, eMin, slotStatus))
                }
            }
        }

        // Layer 2: In-app manual schedules
        for (rule in manualRules) {
            if (!rule.enabled) continue
            val sMin = rule.startMin.coerceIn(0, 1439)
            val eMin = rule.endMin.coerceIn(1, 1440)
            if (eMin <= sMin) continue

            if (!rule.date.isNullOrBlank()) {
                if (rule.date in dateSet) {
                    baseByDate.getOrPut(rule.date) { mutableListOf() }
                        .add(MinuteSegment(sMin, eMin, rule.status))
                }
            } else if (rule.repeatDaysMask != 0) {
                for (d in validDates) {
                    val bit = 1 shl (d.dayOfWeek.value - 1) // Mon=1 -> bit 0 .. Sun=7 -> bit 6
                    if ((rule.repeatDaysMask and bit) != 0) {
                        val dateStr = d.format(DATE_FMT)
                        baseByDate.getOrPut(dateStr) { mutableListOf() }
                            .add(MinuteSegment(sMin, eMin, rule.status))
                    }
                }
            }
        }

        // Layer 3: Overrides grouped by date and sorted by createdAt ascending (later overrides earlier)
        val overridesByDate = overrideRules
            .filter { it.date in dateSet && it.endMin > it.startMin }
            .groupBy { it.date }
            .mapValues { (_, list) -> list.sortedBy { it.createdAt } }

        // Resolve each day at exact 1-minute resolution (1440 mins/day -> tiny & bug-free!)
        val allBlocks = mutableListOf<SanitizedBlock>()
        for (d in validDates) {
            val dateStr = d.format(DATE_FMT)
            val baseSegs = baseByDate[dateStr].orEmpty()
            val dayOverrides = overridesByDate[dateStr].orEmpty()
            if (baseSegs.isEmpty() && dayOverrides.isEmpty()) continue

            val cells = Array(1440) { MinuteCell.FREE }

            // Paint base layer: BUSY dominates TENTATIVE
            for (seg in baseSegs) {
                val from = seg.startMin.coerceIn(0, 1440)
                val to = seg.endMin.coerceIn(0, 1440)
                for (m in from until to) {
                    if (seg.status == SlotStatus.BUSY) {
                        cells[m] = MinuteCell.BUSY
                    } else if (cells[m] == MinuteCell.FREE) {
                        cells[m] = MinuteCell.TENTATIVE
                    }
                }
            }

            // Paint override layer in chronological order (highest priority)
            for (ov in dayOverrides) {
                val from = ov.startMin.coerceIn(0, 1440)
                val to = ov.endMin.coerceIn(0, 1440)
                val target = when (ov.effect) {
                    OverrideEffect.FORCE_BUSY -> MinuteCell.BUSY
                    OverrideEffect.FORCE_TENTATIVE -> MinuteCell.TENTATIVE
                    OverrideEffect.FORCE_FREE -> MinuteCell.FREE
                }
                for (m in from until to) {
                    cells[m] = target
                }
            }

            // Compress contiguous runs into clean merged SanitizedBlock entries
            var idx = 0
            while (idx < 1440) {
                val c = cells[idx]
                if (c == MinuteCell.FREE) {
                    idx++
                    continue
                }
                var end = idx + 1
                while (end < 1440 && cells[end] == c) end++
                allBlocks.add(
                    SanitizedBlock(
                        date = dateStr,
                        start = formatMinutes(idx),
                        end = formatMinutes(end),
                        status = if (c == MinuteCell.BUSY) SlotStatus.BUSY.wireValue else SlotStatus.TENTATIVE.wireValue,
                    )
                )
                idx = end
            }
        }

        val offsetMinutes = zoneId.rules.getOffset(Instant.now()).totalSeconds / 60
        return ScheduleSyncPayload(
            schemaVersion = 1,
            timezone = zoneId.id,
            utcOffsetMinutes = offsetMinutes,
            rangeStart = windowStartDate.format(DATE_FMT),
            rangeEnd = windowEndDate.format(DATE_FMT),
            windowDays = safeDays,
            activeHours = ActiveHoursDto(
                start = formatMinutes(config.activeStartMin),
                end = formatMinutes(config.activeEndMin),
            ),
            blocks = allBlocks,
        )
    }

    /**
     * Build local full-detail items for a single day so the user can inspect real event titles
     * and tap any item to create a targeted override.
     */
    fun buildLocalDayItems(
        targetDate: LocalDate,
        zoneId: ZoneId,
        calendarEvents: List<RawCalendarEvent>,
        manualRules: List<ManualRuleInput>,
        overrideRules: List<OverrideRuleInput>,
        config: FilterConfig,
    ): List<LocalDayItem> {
        val dateStr = targetDate.format(DATE_FMT)
        val out = mutableListOf<LocalDayItem>()

        for (ev in calendarEvents) {
            if (!shouldIncludeCalendarEvent(ev, config)) continue
            val isTent = ev.availability == AVAILABILITY_TENTATIVE
            splitAcrossMidnights(ev.startEpochMs, ev.endEpochMs, zoneId)
                .filter { it.first == dateStr && it.third > it.second && !isSkippedByCourseHoliday(ev, it.first, config) }
                .forEachIndexed { idx, (_, sMin, eMin) ->
                    out.add(
                        LocalDayItem(
                            uniqueKey = "cal_${ev.instanceId}_${ev.eventId}_${sMin}_${idx}",
                            date = dateStr,
                            startMin = sMin,
                            endMin = eMin,
                            title = ev.title.ifBlank { "（无标题日程）" },
                            subtitle = "系统日历 · ${ev.calendarName}",
                            sourceType = LocalSourceType.CALENDAR,
                            statusLabel = if (isTent) "轻忙" else "忙碌",
                            isBusy = !isTent,
                            isTentative = isTent,
                            isForcedFree = false,
                            sourceId = ev.eventId,
                        )
                    )
                }
        }

        val dowBit = 1 shl (targetDate.dayOfWeek.value - 1)
        for (rule in manualRules) {
            if (!rule.enabled || rule.endMin <= rule.startMin) continue
            val matches = if (!rule.date.isNullOrBlank()) {
                rule.date == dateStr
            } else {
                (rule.repeatDaysMask and dowBit) != 0
            }
            if (!matches) continue
            val isTent = rule.status == SlotStatus.TENTATIVE
            out.add(
                LocalDayItem(
                    uniqueKey = "man_${rule.id}_$dateStr",
                    date = dateStr,
                    startMin = rule.startMin,
                    endMin = rule.endMin,
                    title = rule.title.ifBlank { if (isTent) "手动轻忙" else "手动忙碌" },
                    subtitle = if (rule.date.isNullOrBlank()) "每周重复日程" else "单次手动日程",
                    sourceType = LocalSourceType.MANUAL,
                    statusLabel = rule.status.labelCn,
                    isBusy = !isTent,
                    isTentative = isTent,
                    isForcedFree = false,
                    sourceId = rule.id,
                )
            )
        }

        for (ov in overrideRules.filter { it.date == dateStr && it.endMin > it.startMin }) {
            out.add(
                LocalDayItem(
                    uniqueKey = "ov_${ov.id}",
                    date = dateStr,
                    startMin = ov.startMin,
                    endMin = ov.endMin,
                    title = ov.label.ifBlank { ov.effect.labelCn },
                    subtitle = "手动覆盖（最高优先级）",
                    sourceType = LocalSourceType.OVERRIDE,
                    statusLabel = ov.effect.labelCn,
                    isBusy = ov.effect == OverrideEffect.FORCE_BUSY,
                    isTentative = ov.effect == OverrideEffect.FORCE_TENTATIVE,
                    isForcedFree = ov.effect == OverrideEffect.FORCE_FREE,
                    sourceId = ov.id,
                )
            )
        }

        return out.sortedWith(compareBy<LocalDayItem> { it.startMin }.thenBy { it.endMin })
    }

    fun computeLiveStatus(
        payload: ScheduleSyncPayload,
        nowDateTime: LocalDateTime,
    ): LiveStatusSummary {
        val todayStr = nowDateTime.toLocalDate().format(DATE_FMT)
        val nowMin = nowDateTime.hour * 60 + nowDateTime.minute
        val actStart = parseMinutes(payload.activeHours.start, 8 * 60)
        val actEnd = parseMinutes(payload.activeHours.end, 23 * 60)
        val todayBlocks = payload.blocks
            .filter { it.date == todayStr }
            .map {
                Triple(
                    parseMinutes(it.start, 0),
                    parseMinutes(it.end, 0),
                    if (it.status == SlotStatus.TENTATIVE.wireValue) LiveState.TENTATIVE else LiveState.BUSY
                )
            }
            .filter { it.second > it.first }
            .sortedBy { it.first }

        // Build full 1440-minute state map for today
        val cells = Array(1440) { m ->
            if (m in actStart until actEnd) LiveState.FREE else LiveState.REST
        }
        for ((s, e, st) in todayBlocks) {
            for (m in s.coerceIn(0, 1440) until e.coerceIn(0, 1440)) {
                if (st == LiveState.BUSY || cells[m] != LiveState.BUSY) {
                    cells[m] = st
                }
            }
        }

        val current = cells[nowMin.coerceIn(0, 1439)]
        // Find next state transition minute
        var nextChangeMin = nowMin + 1
        while (nextChangeMin < 1440 && cells[nextChangeMin] == current) {
            nextChangeMin++
        }

        return when (current) {
            LiveState.BUSY -> {
                val sub = if (nextChangeMin < 1440) {
                    val nextLabel = when (cells[nextChangeMin]) {
                        LiveState.FREE -> "空闲"
                        LiveState.TENTATIVE -> "轻忙"
                        else -> "休息"
                    }
                    "预计 ${formatMinutes(nextChangeMin)} 转为$nextLabel（约 ${formatDurationCn(nextChangeMin - nowMin)}后）"
                } else {
                    "忙碌持续至今日结束"
                }
                LiveStatusSummary(LiveState.BUSY, LiveState.BUSY.labelCn, sub)
            }
            LiveState.TENTATIVE -> {
                val sub = if (nextChangeMin < 1440) {
                    "当前时段弹性安排，预计 ${formatMinutes(nextChangeMin)} 后切换"
                } else {
                    "轻忙持续至今日结束"
                }
                LiveStatusSummary(LiveState.TENTATIVE, LiveState.TENTATIVE.labelCn, sub)
            }
            LiveState.REST -> {
                LiveStatusSummary(
                    LiveState.REST,
                    LiveState.REST.labelCn,
                    "每日活跃时段 ${payload.activeHours.start}–${payload.activeHours.end}",
                )
            }
            LiveState.FREE -> {
                val nextBusyMin = (nowMin + 1 until 1440).firstOrNull {
                    cells[it] == LiveState.BUSY || cells[it] == LiveState.TENTATIVE
                }
                val sub = if (nextBusyMin != null) {
                    val kind = if (cells[nextBusyMin] == LiveState.BUSY) "忙碌" else "轻忙"
                    "距下段$kind（${formatMinutes(nextBusyMin)}）还有 ${formatDurationCn(nextBusyMin - nowMin)}"
                } else {
                    "今日余下活跃时段（至 ${payload.activeHours.end}）均空闲"
                }
                LiveStatusSummary(LiveState.FREE, LiveState.FREE.labelCn, sub)
            }
        }
    }

    fun parseMinutes(hhmm: String, fallback: Int): Int {
        val parts = hhmm.trim().split(":")
        if (parts.size != 2) return fallback
        val h = parts[0].toIntOrNull() ?: return fallback
        val m = parts[1].toIntOrNull() ?: return fallback
        return (h * 60 + m).coerceIn(0, 1440)
    }

    fun splitAcrossMidnights(
        startEpochMs: Long,
        endEpochMs: Long,
        zoneId: ZoneId,
    ): List<Triple<String, Int, Int>> {
        if (endEpochMs <= startEpochMs) return emptyList()
        val startZdt = Instant.ofEpochMilli(startEpochMs).atZone(zoneId)
        val endZdt = Instant.ofEpochMilli(endEpochMs).atZone(zoneId)
        val result = mutableListOf<Triple<String, Int, Int>>()

        var curDate = startZdt.toLocalDate()
        val endDate = endZdt.toLocalDate()

        var guard = 0
        while (!curDate.isAfter(endDate) && guard < 90) {
            guard++
            val dayStartMin = if (curDate == startZdt.toLocalDate()) {
                startZdt.hour * 60 + startZdt.minute
            } else {
                0
            }
            val dayEndMin = if (curDate == endDate) {
                val raw = endZdt.hour * 60 + endZdt.minute
                if (raw == 0 && endZdt.toLocalTime() == LocalTime.MIDNIGHT && curDate.isAfter(startZdt.toLocalDate())) {
                    0
                } else if (raw == 0 && endZdt.second > 0) {
                    1
                } else {
                    raw
                }
            } else {
                1440
            }
            if (dayEndMin > dayStartMin) {
                result.add(Triple(curDate.format(DATE_FMT), dayStartMin, dayEndMin))
            }
            curDate = curDate.plusDays(1)
        }
        return result
    }
}
