package com.freeslot.app.engine

import kotlinx.serialization.Serializable

enum class SlotStatus(val wireValue: String, val labelCn: String) {
    BUSY("busy", "忙碌"),
    TENTATIVE("tentative", "轻忙"),
}

enum class OverrideEffect(val labelCn: String) {
    FORCE_BUSY("强制忙碌"),
    FORCE_TENTATIVE("强制轻忙"),
    FORCE_FREE("强制空闲"),
}

enum class LiveState(val labelCn: String) {
    FREE("此刻空闲"),
    BUSY("此刻忙碌中"),
    TENTATIVE("此刻轻忙 · 可沟通"),
    REST("休息时段"),
}

@Serializable
data class ActiveHoursDto(
    val start: String = "08:00",
    val end: String = "23:00",
)

@Serializable
data class SanitizedBlock(
    val date: String,
    val start: String,
    val end: String,
    val status: String,
)

@Serializable
data class ScheduleSyncPayload(
    val schemaVersion: Int = 1,
    val timezone: String,
    val utcOffsetMinutes: Int,
    val rangeStart: String,
    val rangeEnd: String,
    val windowDays: Int,
    val activeHours: ActiveHoursDto,
    val blocks: List<SanitizedBlock>,
)

data class DeviceCalendar(
    val id: Long,
    val displayName: String,
    val accountName: String,
    val accountType: String,
    val color: Int,
    val isPrimary: Boolean,
    val isWritable: Boolean = false,
)

@Serializable
data class CloudInboxItemDto(
    val id: String = "",
    val dedupHash: String = "",
    val title: String = "",
    val date: String = "",
    val start: String = "",
    val end: String = "",
    val slotStatus: String = "busy",
    val location: String = "",
    val notes: String = "",
    val sourceSender: String = "",
    val sourceExcerpt: String = "",
    val confidence: Double = 0.7,
    val decisionReason: String = "",
    val state: String = "pending", // auto_confirmed | pending | accepted | dismissed | reverted
    val phoneSynced: Boolean = false,
    val createdAt: String = "",
    val updatedAt: String = "",
)

@Serializable
data class CloudInboxListDto(
    val ok: Boolean = false,
    val updatedAt: String = "",
    val pendingCount: Int = 0,
    val autoConfirmedPendingPhoneCount: Int = 0,
    val items: List<CloudInboxItemDto> = emptyList(),
)

@Serializable
data class CloudInboxActionResultDto(
    val ok: Boolean = false,
    val item: CloudInboxItemDto? = null,
    val pendingCount: Int = 0,
    val autoConfirmedPendingPhoneCount: Int = 0,
)

@Serializable
data class CloudPingDto(
    val ok: Boolean = false,
    val service: String = "",
    val updatedAt: String = "",
    val blockCount: Int = 0,
    val pendingInboxCount: Int = 0,
    val autoConfirmedPendingPhoneCount: Int = 0,
) {
    val hasPendingWork: Boolean
        get() = pendingInboxCount > 0 || autoConfirmedPendingPhoneCount > 0
}

enum class GuardHeartbeatAction {
    NONE,
    PULL_INBOX_ONLY,
    FULL_SYNC,
}

object GuardSyncPolicy {
    fun decideAction(
        ping: CloudPingDto?,
        nowMs: Long,
        lastSyncedAtMs: Long,
        syncIntervalMinutes: Int,
        calendarDirty: Boolean = false,
    ): GuardHeartbeatAction {
        val intervalMs = syncIntervalMinutes.coerceAtLeast(15) * 60_000L
        val baseDue = calendarDirty || lastSyncedAtMs <= 0L || (nowMs - lastSyncedAtMs) >= intervalMs
        if (baseDue) return GuardHeartbeatAction.FULL_SYNC
        if (ping != null && ping.ok && ping.hasPendingWork) return GuardHeartbeatAction.PULL_INBOX_ONLY
        return GuardHeartbeatAction.NONE
    }
}

/**
 * Raw calendar event read from Android CalendarContract.Instances.
 * Title is strictly kept in local memory for user display and never serialized for upload.
 */
data class RawCalendarEvent(
    val instanceId: Long,
    val eventId: Long,
    val calendarId: Long,
    val calendarName: String,
    val title: String,
    val startEpochMs: Long,
    val endEpochMs: Long,
    val allDay: Boolean,
    val availability: Int, // 0 = BUSY, 1 = FREE, 2 = TENTATIVE
    val selfAttendeeStatus: Int, // 2 = DECLINED
)

@Serializable
data class VacationRange(
    val id: String,
    val name: String,
    val startDate: String, // YYYY-MM-DD inclusive
    val endDate: String,   // YYYY-MM-DD inclusive
    val enabled: Boolean = true,
)

data class FilterConfig(
    val ignoreAllDay: Boolean = true,
    val ignoreLongEvents: Boolean = true,
    val maxEventDurationHours: Int = 18,
    val ignoreFreeEvents: Boolean = true,
    val ignoreDeclined: Boolean = true,
    val ignoredEventIds: Set<Long> = emptySet(),
    val skipHolidaysForCourses: Boolean = true,
    val courseCalendarIds: Set<Long> = emptySet(),
    val holidayDateLabels: Map<String, String> = emptyMap(),
    val activeStartMin: Int = 8 * 60,
    val activeEndMin: Int = 23 * 60,
)

data class ManualRuleInput(
    val id: Long,
    val title: String,
    val date: String?, // YYYY-MM-DD for one-time, null for weekly repeat
    val repeatDaysMask: Int, // bit 0 = Mon .. bit 6 = Sun
    val startMin: Int,
    val endMin: Int,
    val status: SlotStatus,
    val enabled: Boolean,
)

data class OverrideRuleInput(
    val id: Long,
    val date: String,
    val startMin: Int,
    val endMin: Int,
    val effect: OverrideEffect,
    val label: String,
    val createdAt: Long,
)

enum class LocalSourceType {
    CALENDAR,
    MANUAL,
    OVERRIDE,
}

data class LocalDayItem(
    val uniqueKey: String,
    val date: String,
    val startMin: Int,
    val endMin: Int,
    val title: String,
    val subtitle: String,
    val sourceType: LocalSourceType,
    val statusLabel: String,
    val isBusy: Boolean,
    val isTentative: Boolean,
    val isForcedFree: Boolean,
    val sourceId: Long = 0L,
)

data class LiveStatusSummary(
    val state: LiveState,
    val headline: String,
    val subtitle: String,
)
