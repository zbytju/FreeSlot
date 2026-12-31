package com.freeslot.app

import com.freeslot.app.engine.BindUriParser
import com.freeslot.app.engine.CloudPingDto
import com.freeslot.app.engine.FilterConfig
import com.freeslot.app.engine.GuardHeartbeatAction
import com.freeslot.app.engine.GuardSyncPolicy
import com.freeslot.app.engine.HolidayCalendarEngine
import com.freeslot.app.engine.LiveState
import com.freeslot.app.engine.ManualRuleInput
import com.freeslot.app.engine.OverrideEffect
import com.freeslot.app.engine.OverrideRuleInput
import com.freeslot.app.engine.RawCalendarEvent
import com.freeslot.app.engine.ScheduleSanitizerEngine
import com.freeslot.app.engine.SlotStatus
import com.freeslot.app.engine.VacationRange
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FreeSlotEngineTest {

    private val zone = ZoneId.of("Asia/Shanghai")

    private fun epoch(date: String, hh: Int, mm: Int): Long {
        val d = LocalDate.parse(date)
        return d.atTime(hh, mm).atZone(zone).toInstant().toEpochMilli()
    }

    @Test
    fun filtersAllDayFreeAndDeclinedEventsAndStripsTitles() {
        val events = listOf(
            RawCalendarEvent(1, 10, 1, "个人", "国庆节", epoch("2026-12-26", 0, 0), epoch("2026-12-27", 0, 0), allDay = true, availability = 0, selfAttendeeStatus = 1),
            RawCalendarEvent(2, 11, 1, "个人", "标为空闲的提醒", epoch("2026-12-26", 9, 0), epoch("2026-12-26", 10, 0), allDay = false, availability = ScheduleSanitizerEngine.AVAILABILITY_FREE, selfAttendeeStatus = 1),
            RawCalendarEvent(3, 12, 1, "个人", "已拒绝会议", epoch("2026-12-26", 10, 0), epoch("2026-12-26", 11, 0), allDay = false, availability = 0, selfAttendeeStatus = ScheduleSanitizerEngine.ATTENDEE_STATUS_DECLINED),
            RawCalendarEvent(4, 13, 1, "个人", "私密项目评审", epoch("2026-12-26", 14, 0), epoch("2026-12-26", 15, 30), allDay = false, availability = 0, selfAttendeeStatus = 1),
        )

        val payload = ScheduleSanitizerEngine.buildPayload(
            windowStartDate = LocalDate.parse("2026-12-26"),
            windowDays = 7,
            zoneId = zone,
            calendarEvents = events,
            manualRules = emptyList(),
            overrideRules = emptyList(),
            config = FilterConfig(),
        )

        assertEquals(1, payload.blocks.size)
        assertEquals("2026-12-26", payload.blocks[0].date)
        assertEquals("14:00", payload.blocks[0].start)
        assertEquals("15:30", payload.blocks[0].end)
        assertEquals("busy", payload.blocks[0].status)
    }

    @Test
    fun mergesOverlapsWithBusyDominatingTentative() {
        val events = listOf(
            RawCalendarEvent(1, 10, 1, "个人", "可能开会", epoch("2026-12-26", 9, 0), epoch("2026-12-26", 12, 0), false, ScheduleSanitizerEngine.AVAILABILITY_TENTATIVE, 1),
            RawCalendarEvent(2, 11, 1, "个人", "确定忙碌", epoch("2026-12-26", 10, 0), epoch("2026-12-26", 11, 0), false, ScheduleSanitizerEngine.AVAILABILITY_BUSY, 1),
        )

        val payload = ScheduleSanitizerEngine.buildPayload(
            windowStartDate = LocalDate.parse("2026-12-26"),
            windowDays = 1,
            zoneId = zone,
            calendarEvents = events,
            manualRules = emptyList(),
            overrideRules = emptyList(),
            config = FilterConfig(),
        )

        assertEquals(3, payload.blocks.size)
        assertEquals("09:00" to "10:00", payload.blocks[0].start to payload.blocks[0].end)
        assertEquals("tentative", payload.blocks[0].status)
        assertEquals("10:00" to "11:00", payload.blocks[1].start to payload.blocks[1].end)
        assertEquals("busy", payload.blocks[1].status)
        assertEquals("11:00" to "12:00", payload.blocks[2].start to payload.blocks[2].end)
        assertEquals("tentative", payload.blocks[2].status)
    }

    @Test
    fun overrideLayerCarvesFreeOutOfBusyAndRespectsRecency() {
        val events = listOf(
            RawCalendarEvent(1, 10, 1, "课表", "下午连堂", epoch("2026-12-26", 13, 0), epoch("2026-12-26", 17, 0), false, 0, 1),
        )
        val overrides = listOf(
            OverrideRuleInput(1, "2026-12-26", 14 * 60, 16 * 60, OverrideEffect.FORCE_FREE, "临时取消", createdAt = 100L),
            OverrideRuleInput(2, "2026-12-26", 15 * 60, 15 * 60 + 30, OverrideEffect.FORCE_TENTATIVE, "短沟通", createdAt = 200L),
        )

        val payload = ScheduleSanitizerEngine.buildPayload(
            windowStartDate = LocalDate.parse("2026-12-26"),
            windowDays = 1,
            zoneId = zone,
            calendarEvents = events,
            manualRules = emptyList(),
            overrideRules = overrides,
            config = FilterConfig(),
        )

        assertEquals(3, payload.blocks.size)
        assertEquals("13:00", payload.blocks[0].start)
        assertEquals("14:00", payload.blocks[0].end)
        assertEquals("busy", payload.blocks[0].status)

        assertEquals("15:00", payload.blocks[1].start)
        assertEquals("15:30", payload.blocks[1].end)
        assertEquals("tentative", payload.blocks[1].status)

        assertEquals("16:00", payload.blocks[2].start)
        assertEquals("17:00", payload.blocks[2].end)
        assertEquals("busy", payload.blocks[2].status)
    }

    @Test
    fun splitsCrossMidnightEventsCleanlyAtMidnight() {
        val events = listOf(
            RawCalendarEvent(1, 10, 1, "个人", "跨夜值班", epoch("2026-12-26", 22, 30), epoch("2026-12-27", 1, 15), false, 0, 1),
        )

        val payload = ScheduleSanitizerEngine.buildPayload(
            windowStartDate = LocalDate.parse("2026-12-26"),
            windowDays = 2,
            zoneId = zone,
            calendarEvents = events,
            manualRules = emptyList(),
            overrideRules = emptyList(),
            config = FilterConfig(),
        )

        assertEquals(2, payload.blocks.size)
        assertEquals("2026-12-26", payload.blocks[0].date)
        assertEquals("22:30", payload.blocks[0].start)
        assertEquals("24:00", payload.blocks[0].end)

        assertEquals("2026-12-27", payload.blocks[1].date)
        assertEquals("00:00", payload.blocks[1].start)
        assertEquals("01:15", payload.blocks[1].end)
    }

    @Test
    fun expandsWeeklyRepeatingManualScheduleCorrectly() {
        // 2026-12-26 is Saturday (dayOfWeek = 6 -> bit 5)
        val satMask = 1 shl 5
        val manuals = listOf(
            ManualRuleInput(1, "周六固定训练", null, satMask, 9 * 60, 11 * 60, SlotStatus.BUSY, enabled = true),
        )

        val payload = ScheduleSanitizerEngine.buildPayload(
            windowStartDate = LocalDate.parse("2026-12-26"),
            windowDays = 14,
            zoneId = zone,
            calendarEvents = emptyList(),
            manualRules = manuals,
            overrideRules = emptyList(),
            config = FilterConfig(),
        )

        assertEquals(2, payload.blocks.size)
        assertEquals("2026-12-26", payload.blocks[0].date)
        assertEquals("2027-01-02", payload.blocks[1].date)
    }

    @Test
    fun computesLiveStatusAcrossFreeBusyAndRestWindows() {
        val payload = ScheduleSanitizerEngine.buildPayload(
            windowStartDate = LocalDate.parse("2026-12-26"),
            windowDays = 1,
            zoneId = zone,
            calendarEvents = emptyList(),
            manualRules = listOf(
                ManualRuleInput(1, "专注", "2026-12-26", 0, 10 * 60, 11 * 60 + 30, SlotStatus.BUSY, true),
            ),
            overrideRules = emptyList(),
            config = FilterConfig(activeStartMin = 8 * 60, activeEndMin = 23 * 60),
        )

        val rest = ScheduleSanitizerEngine.computeLiveStatus(payload, LocalDateTime.of(2026, 12, 26, 6, 30))
        assertEquals(LiveState.REST, rest.state)

        val free = ScheduleSanitizerEngine.computeLiveStatus(payload, LocalDateTime.of(2026, 12, 26, 9, 0))
        assertEquals(LiveState.FREE, free.state)
        assertTrue(free.subtitle.contains("10:00"))

        val busy = ScheduleSanitizerEngine.computeLiveStatus(payload, LocalDateTime.of(2026, 12, 26, 10, 30))
        assertEquals(LiveState.BUSY, busy.state)
        assertTrue(busy.subtitle.contains("11:30"))
    }

    @Test
    fun filtersLongMultiDayBackgroundEventsAndIgnoredEventIds() {
        val events = listOf(
            // 10-day non-allDay background goal banner
            RawCalendarEvent(1, 100, 1, "个人", "季度长期目标", epoch("2026-12-20", 0, 0), epoch("2027-01-01", 1, 0), allDay = false, availability = 0, selfAttendeeStatus = 1),
            // Regular 95-min appointment
            RawCalendarEvent(2, 101, 1, "个人", "常规会议", epoch("2026-12-26", 14, 0), epoch("2026-12-26", 15, 35), allDay = false, availability = 0, selfAttendeeStatus = 1),
            // Manually muted event
            RawCalendarEvent(3, 102, 1, "个人", "提醒类事件", epoch("2026-12-26", 18, 0), epoch("2026-12-26", 19, 0), allDay = false, availability = 0, selfAttendeeStatus = 1),
        )

        val cfg = FilterConfig(
            ignoreLongEvents = true,
            maxEventDurationHours = 18,
            ignoredEventIds = setOf(102L),
        )
        val payload = ScheduleSanitizerEngine.buildPayload(
            windowStartDate = LocalDate.parse("2026-12-26"),
            windowDays = 7,
            zoneId = zone,
            calendarEvents = events,
            manualRules = emptyList(),
            overrideRules = emptyList(),
            config = cfg,
        )

        assertEquals(1, ScheduleSanitizerEngine.countFilteredLongEvents(events, cfg))
        assertEquals(1, payload.blocks.size)
        assertEquals("2026-12-26", payload.blocks[0].date)
        assertEquals("14:00", payload.blocks[0].start)
        assertEquals("15:35", payload.blocks[0].end)
    }

    @Test
    fun skipsCourseCalendarOnStatutoryHolidaysAndVacationsWhileKeepingRegularEvents() {
        val courseCalId = 7L
        val regularCalId = 1L
        val events = listOf(
            // Statutory holiday (2027-01-01 New Year): course should be skipped, regular event kept
            RawCalendarEvent(1, 201, courseCalId, "课程表", "高等数学", epoch("2027-01-01", 8, 30), epoch("2027-01-01", 10, 5), false, 0, 1),
            RawCalendarEvent(2, 202, regularCalId, "个人", "元旦聚餐", epoch("2027-01-01", 18, 0), epoch("2027-01-01", 20, 0), false, 0, 1),
            // Regular teaching day (2027-01-04): course kept
            RawCalendarEvent(3, 203, courseCalId, "课程表", "线性代数", epoch("2027-01-04", 13, 30), epoch("2027-01-04", 15, 5), false, 0, 1),
            // Winter vacation day (2027-01-10): course skipped, regular event kept
            RawCalendarEvent(4, 204, courseCalId, "课程表", "大学物理", epoch("2027-01-10", 9, 0), epoch("2027-01-10", 11, 0), false, 0, 1),
            RawCalendarEvent(5, 205, regularCalId, "个人", "高铁返乡", epoch("2027-01-10", 14, 0), epoch("2027-01-10", 16, 30), false, 0, 1),
        )
        val vacations = listOf(
            VacationRange("v1", "寒假", "2027-01-09", "2027-02-20", enabled = true),
        )
        val holidayMap = HolidayCalendarEngine.resolveHolidayMap(
            windowStartDate = LocalDate.parse("2026-12-30"),
            windowDays = 14,
            includeStatutoryHolidays = true,
            vacationRanges = vacations,
        )
        val cfg = FilterConfig(
            skipHolidaysForCourses = true,
            courseCalendarIds = setOf(courseCalId),
            holidayDateLabels = holidayMap,
        )

        val payload = ScheduleSanitizerEngine.buildPayload(
            windowStartDate = LocalDate.parse("2026-12-30"),
            windowDays = 14,
            zoneId = zone,
            calendarEvents = events,
            manualRules = emptyList(),
            overrideRules = emptyList(),
            config = cfg,
        )

        assertEquals(3, payload.blocks.size)
        // 2027-01-01 keeps only regular event 18:00-20:00
        assertEquals("2027-01-01", payload.blocks[0].date)
        assertEquals("18:00", payload.blocks[0].start)
        assertEquals("20:00", payload.blocks[0].end)
        // 2027-01-04 keeps course 13:30-15:05
        assertEquals("2027-01-04", payload.blocks[1].date)
        assertEquals("13:30", payload.blocks[1].start)
        assertEquals("15:05", payload.blocks[1].end)
        // 2027-01-10 (winter vacation) keeps only regular event 14:00-16:30
        assertEquals("2027-01-10", payload.blocks[2].date)
        assertEquals("14:00", payload.blocks[2].start)
        assertEquals("16:30", payload.blocks[2].end)

        val (skippedCnt, reason) = ScheduleSanitizerEngine.countSkippedHolidayCourseItems(
            targetDate = LocalDate.parse("2027-01-01"),
            zoneId = zone,
            calendarEvents = events,
            config = cfg,
        )
        assertEquals(1, skippedCnt)
        assertEquals("元旦", reason)

        // Compensatory workdays must not be classified as off-days
        assertTrue(HolidayCalendarEngine.isSystemHolidayOffTitle("元旦 休"))
        assertTrue(!HolidayCalendarEngine.isSystemHolidayOffTitle("春节 班"))
        assertTrue(!HolidayCalendarEngine.isSystemHolidayOffTitle("调休上班"))
    }

    @Test
    fun parsesBindUriAndDerivesPingEndpoint() {
        val uri = "freeslot://bind?endpoint=https%3A%2F%2Fexample.org%2Fapi%2Fschedule%2Fsync&token=fs_abc123&page=https%3A%2F%2Fexample.org%2Fschedule%2F"
        val parsed = BindUriParser.parse(uri)
        assertNotNull(parsed)
        assertEquals("https://example.org/api/schedule/sync", parsed!!.endpoint)
        assertEquals("fs_abc123", parsed.token)
        assertEquals("https://example.org/schedule/", parsed.pageUrl)
        assertEquals("https://example.org/api/schedule/ping", BindUriParser.derivePingEndpoint(parsed.endpoint))
        assertEquals("https://example.org/api/schedule/inbox", BindUriParser.deriveInboxEndpoint(parsed.endpoint))

        assertNull(BindUriParser.parse("https://not-a-bind-uri.example.org"))
    }

    @Test
    fun detectsNearDuplicateCalendarEventsWithoutFalsePositives() {
        // Same time, slightly different AI-phrased title -> duplicate
        assertTrue(
            com.freeslot.app.sync.SystemCalendarReader.isNearDuplicateEvent(
                "全体班会（见面交流）", 9 * 60, 10 * 60,
                "全体班会", 9 * 60, 10 * 60,
            )
        )
        // 15-min shifted start, high overlap, similar title -> duplicate
        assertTrue(
            com.freeslot.app.sync.SystemCalendarReader.isNearDuplicateEvent(
                "高等数学期末考试", 9 * 60, 11 * 60,
                "高数期末考试（A卷）", 9 * 60 + 15, 11 * 60,
            )
        )
        // Same time, completely unrelated title -> NOT duplicate
        assertTrue(
            !com.freeslot.app.sync.SystemCalendarReader.isNearDuplicateEvent(
                "全体班会", 9 * 60, 10 * 60,
                "牙医复诊", 9 * 60, 10 * 60,
            )
        )
        // Same title, different time slot (morning vs afternoon) -> NOT duplicate
        assertTrue(
            !com.freeslot.app.sync.SystemCalendarReader.isNearDuplicateEvent(
                "项目评审会议", 9 * 60, 10 * 60,
                "项目评审会议", 14 * 60, 15 * 60,
            )
        )
    }

    @Test
    fun decidesGuardHeartbeatActionCorrectly() {
        val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
        val pingWithPending = json.decodeFromString<CloudPingDto>(
            """{"ok":true,"service":"freeslot-sync","blockCount":5,"pendingInboxCount":1,"autoConfirmedPendingPhoneCount":0}"""
        )
        assertTrue(pingWithPending.hasPendingWork)

        val now = 1_700_000_000_000L
        val fiveMinAgo = now - 5 * 60_000L
        val fortyMinAgo = now - 40 * 60_000L

        // Recent base sync + no pending inbox -> NONE
        val idlePing = CloudPingDto(ok = true, pendingInboxCount = 0, autoConfirmedPendingPhoneCount = 0)
        assertEquals(
            GuardHeartbeatAction.NONE,
            GuardSyncPolicy.decideAction(idlePing, now, fiveMinAgo, syncIntervalMinutes = 30),
        )

        // Recent base sync + pending inbox -> PULL_INBOX_ONLY
        assertEquals(
            GuardHeartbeatAction.PULL_INBOX_ONLY,
            GuardSyncPolicy.decideAction(pingWithPending, now, fiveMinAgo, syncIntervalMinutes = 30),
        )

        // Recent base sync + auto_confirmed waiting for phone -> PULL_INBOX_ONLY
        val autoPing = CloudPingDto(ok = true, pendingInboxCount = 0, autoConfirmedPendingPhoneCount = 2)
        assertEquals(
            GuardHeartbeatAction.PULL_INBOX_ONLY,
            GuardSyncPolicy.decideAction(autoPing, now, fiveMinAgo, syncIntervalMinutes = 30),
        )

        // Base sync interval elapsed -> FULL_SYNC
        assertEquals(
            GuardHeartbeatAction.FULL_SYNC,
            GuardSyncPolicy.decideAction(idlePing, now, fortyMinAgo, syncIntervalMinutes = 30),
        )

        // Local calendar changed -> FULL_SYNC immediately
        assertEquals(
            GuardHeartbeatAction.FULL_SYNC,
            GuardSyncPolicy.decideAction(idlePing, now, fiveMinAgo, syncIntervalMinutes = 30, calendarDirty = true),
        )
    }
}
