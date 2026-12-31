package com.freeslot.app.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.freeslot.app.engine.FilterConfig
import com.freeslot.app.engine.VacationRange
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private val Context.freeSlotDataStore: DataStore<Preferences> by preferencesDataStore(name = "freeslot_prefs")

data class FreeSlotSettings(
    val syncEndpoint: String = "",
    val syncToken: String = "",
    val previewPageUrl: String = "",
    val selectedCalendarIds: Set<Long> = emptySet(),
    val calendarsInitialized: Boolean = false,
    val courseCalendarIds: Set<Long> = emptySet(),
    val courseCalendarsInitialized: Boolean = false,
    val targetWriteCalendarId: Long = -1L,
    val skipHolidaysForCourses: Boolean = true,
    val skipStatutoryHolidays: Boolean = true,
    val vacationRanges: List<VacationRange> = emptyList(),
    val windowDays: Int = 14,
    val activeStartMin: Int = 8 * 60,
    val activeEndMin: Int = 23 * 60,
    val ignoreAllDay: Boolean = true,
    val ignoreLongEvents: Boolean = true,
    val maxEventDurationHours: Int = 18,
    val ignoreFreeEvents: Boolean = true,
    val ignoreDeclined: Boolean = true,
    val ignoredEventIds: Set<Long> = emptySet(),
    val ignoredEventLabels: Map<Long, String> = emptyMap(),
    val inboxCalendarEventMap: Map<String, Long> = emptyMap(),
    val notifiedInboxIds: Set<String> = emptySet(),
    val autoSyncEnabled: Boolean = true,
    val syncIntervalMinutes: Int = 30,
    val foregroundGuardianEnabled: Boolean = true,
    val excludeFromRecents: Boolean = false,
    val inboxPollMinutes: Int = 3,
    val lastSyncedAtMs: Long = 0L,
    val lastSyncedBlockCount: Int = 0,
    val lastSyncError: String = "",
) {
    val isBound: Boolean
        get() = syncEndpoint.isNotBlank() && syncToken.isNotBlank()

    fun toFilterConfig(holidayDateLabels: Map<String, String> = emptyMap()): FilterConfig = FilterConfig(
        ignoreAllDay = ignoreAllDay,
        ignoreLongEvents = ignoreLongEvents,
        maxEventDurationHours = maxEventDurationHours,
        ignoreFreeEvents = ignoreFreeEvents,
        ignoreDeclined = ignoreDeclined,
        ignoredEventIds = ignoredEventIds,
        skipHolidaysForCourses = skipHolidaysForCourses,
        courseCalendarIds = courseCalendarIds,
        holidayDateLabels = holidayDateLabels,
        activeStartMin = activeStartMin,
        activeEndMin = activeEndMin,
    )
}

class FreeSlotPrefs(private val context: Context) {
    private object Keys {
        val SYNC_ENDPOINT = stringPreferencesKey("sync_endpoint")
        val SYNC_TOKEN = stringPreferencesKey("sync_token")
        val PREVIEW_PAGE_URL = stringPreferencesKey("preview_page_url")
        val SELECTED_CALENDARS = stringSetPreferencesKey("selected_calendar_ids")
        val CALENDARS_INIT = booleanPreferencesKey("calendars_initialized")
        val COURSE_CALENDARS = stringSetPreferencesKey("course_calendar_ids")
        val COURSE_CALENDARS_INIT = booleanPreferencesKey("course_calendars_initialized")
        val TARGET_WRITE_CALENDAR = stringPreferencesKey("target_write_calendar_id")
        val SKIP_HOLIDAYS_COURSES = booleanPreferencesKey("skip_holidays_for_courses")
        val SKIP_STATUTORY_HOLIDAYS = booleanPreferencesKey("skip_statutory_holidays")
        val VACATION_RANGES_JSON = stringPreferencesKey("vacation_ranges_json")
        val WINDOW_DAYS = intPreferencesKey("window_days")
        val ACTIVE_START = intPreferencesKey("active_start_min")
        val ACTIVE_END = intPreferencesKey("active_end_min")
        val IGNORE_ALL_DAY = booleanPreferencesKey("ignore_all_day")
        val IGNORE_LONG = booleanPreferencesKey("ignore_long_events")
        val MAX_EVENT_HOURS = intPreferencesKey("max_event_duration_hours")
        val IGNORE_FREE = booleanPreferencesKey("ignore_free_events")
        val IGNORE_DECLINED = booleanPreferencesKey("ignore_declined")
        val IGNORED_EVENTS = stringSetPreferencesKey("ignored_event_entries")
        val INBOX_EVENT_MAP = stringSetPreferencesKey("inbox_calendar_event_map")
        val NOTIFIED_INBOX_IDS = stringSetPreferencesKey("notified_inbox_ids")
        val AUTO_SYNC = booleanPreferencesKey("auto_sync_enabled")
        val SYNC_INTERVAL = intPreferencesKey("sync_interval_minutes")
        val FOREGROUND_GUARDIAN = booleanPreferencesKey("foreground_guardian_enabled")
        val EXCLUDE_FROM_RECENTS = booleanPreferencesKey("exclude_from_recents")
        val INBOX_POLL_MINUTES = intPreferencesKey("inbox_poll_minutes")
        val LAST_SYNC_MS = stringPreferencesKey("last_synced_at_ms")
        val LAST_SYNC_BLOCKS = intPreferencesKey("last_synced_block_count")
        val LAST_SYNC_ERR = stringPreferencesKey("last_sync_error")
    }

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    val settingsFlow: Flow<FreeSlotSettings> = context.freeSlotDataStore.data.map { p ->
        val parsedIgnored = parseIgnoredEntries(p[Keys.IGNORED_EVENTS].orEmpty())
        val parsedInboxMap = parseInboxEventMap(p[Keys.INBOX_EVENT_MAP].orEmpty())
        val parsedVacations = p[Keys.VACATION_RANGES_JSON]
            ?.takeIf { it.isNotBlank() }
            ?.let { raw -> runCatching { json.decodeFromString<List<VacationRange>>(raw) }.getOrNull() }
            .orEmpty()
        FreeSlotSettings(
            syncEndpoint = p[Keys.SYNC_ENDPOINT].orEmpty(),
            syncToken = p[Keys.SYNC_TOKEN].orEmpty(),
            previewPageUrl = p[Keys.PREVIEW_PAGE_URL].orEmpty(),
            selectedCalendarIds = p[Keys.SELECTED_CALENDARS].orEmpty().mapNotNull { it.toLongOrNull() }.toSet(),
            calendarsInitialized = p[Keys.CALENDARS_INIT] ?: false,
            courseCalendarIds = p[Keys.COURSE_CALENDARS].orEmpty().mapNotNull { it.toLongOrNull() }.toSet(),
            courseCalendarsInitialized = p[Keys.COURSE_CALENDARS_INIT] ?: false,
            targetWriteCalendarId = p[Keys.TARGET_WRITE_CALENDAR]?.toLongOrNull() ?: -1L,
            skipHolidaysForCourses = p[Keys.SKIP_HOLIDAYS_COURSES] ?: true,
            skipStatutoryHolidays = p[Keys.SKIP_STATUTORY_HOLIDAYS] ?: true,
            vacationRanges = parsedVacations,
            windowDays = (p[Keys.WINDOW_DAYS] ?: 14).coerceIn(7, 30),
            activeStartMin = (p[Keys.ACTIVE_START] ?: (8 * 60)).coerceIn(0, 1380),
            activeEndMin = (p[Keys.ACTIVE_END] ?: (23 * 60)).coerceIn(60, 1440),
            ignoreAllDay = p[Keys.IGNORE_ALL_DAY] ?: true,
            ignoreLongEvents = p[Keys.IGNORE_LONG] ?: true,
            maxEventDurationHours = (p[Keys.MAX_EVENT_HOURS] ?: 18).coerceIn(6, 72),
            ignoreFreeEvents = p[Keys.IGNORE_FREE] ?: true,
            ignoreDeclined = p[Keys.IGNORE_DECLINED] ?: true,
            ignoredEventIds = parsedIgnored.keys,
            ignoredEventLabels = parsedIgnored,
            inboxCalendarEventMap = parsedInboxMap,
            notifiedInboxIds = p[Keys.NOTIFIED_INBOX_IDS].orEmpty(),
            autoSyncEnabled = p[Keys.AUTO_SYNC] ?: true,
            syncIntervalMinutes = (p[Keys.SYNC_INTERVAL] ?: 30).coerceIn(15, 120),
            foregroundGuardianEnabled = p[Keys.FOREGROUND_GUARDIAN] ?: true,
            excludeFromRecents = p[Keys.EXCLUDE_FROM_RECENTS] ?: false,
            inboxPollMinutes = (p[Keys.INBOX_POLL_MINUTES] ?: 3).coerceIn(2, 15),
            lastSyncedAtMs = p[Keys.LAST_SYNC_MS]?.toLongOrNull() ?: 0L,
            lastSyncedBlockCount = p[Keys.LAST_SYNC_BLOCKS] ?: 0,
            lastSyncError = p[Keys.LAST_SYNC_ERR].orEmpty(),
        )
    }

    private fun parseIgnoredEntries(rawSet: Set<String>): Map<Long, String> {
        val out = linkedMapOf<Long, String>()
        for (entry in rawSet) {
            val sep = entry.indexOf('|')
            if (sep > 0) {
                val id = entry.substring(0, sep).toLongOrNull() ?: continue
                val label = entry.substring(sep + 1).ifBlank { "日程 #$id" }
                out[id] = label
            } else {
                val id = entry.toLongOrNull() ?: continue
                out[id] = "日程 #$id"
            }
        }
        return out
    }

    private fun parseInboxEventMap(rawSet: Set<String>): Map<String, Long> {
        val out = linkedMapOf<String, Long>()
        for (entry in rawSet) {
            val sep = entry.indexOf('|')
            if (sep > 0) {
                val k = entry.substring(0, sep)
                val v = entry.substring(sep + 1).toLongOrNull() ?: continue
                out[k] = v
            }
        }
        return out
    }

    suspend fun setTargetWriteCalendarId(calendarId: Long) {
        context.freeSlotDataStore.edit { p ->
            p[Keys.TARGET_WRITE_CALENDAR] = calendarId.toString()
        }
    }

    suspend fun saveInboxLocalCalendarEvent(inboxId: String, localEventId: Long) {
        context.freeSlotDataStore.edit { p ->
            val current = parseInboxEventMap(p[Keys.INBOX_EVENT_MAP].orEmpty()).toMutableMap()
            current[inboxId] = localEventId
            val trimmed = current.entries.toList().takeLast(120)
            p[Keys.INBOX_EVENT_MAP] = trimmed.map { "${it.key}|${it.value}" }.toSet()
        }
    }

    suspend fun removeInboxLocalCalendarEvent(inboxId: String) {
        context.freeSlotDataStore.edit { p ->
            val current = parseInboxEventMap(p[Keys.INBOX_EVENT_MAP].orEmpty()).toMutableMap()
            current.remove(inboxId)
            p[Keys.INBOX_EVENT_MAP] = current.entries.map { "${it.key}|${it.value}" }.toSet()
        }
    }

    suspend fun markInboxNotified(ids: Collection<String>) {
        if (ids.isEmpty()) return
        context.freeSlotDataStore.edit { p ->
            val merged = (p[Keys.NOTIFIED_INBOX_IDS].orEmpty() + ids).toList().takeLast(200).toSet()
            p[Keys.NOTIFIED_INBOX_IDS] = merged
        }
    }

    suspend fun current(): FreeSlotSettings = settingsFlow.first()

    suspend fun updateConnection(endpoint: String, token: String, pageUrl: String) {
        context.freeSlotDataStore.edit { p ->
            p[Keys.SYNC_ENDPOINT] = endpoint.trim()
            p[Keys.SYNC_TOKEN] = token.trim()
            p[Keys.PREVIEW_PAGE_URL] = pageUrl.trim()
        }
    }

    suspend fun updateSelectedCalendars(ids: Set<Long>) {
        context.freeSlotDataStore.edit { p ->
            p[Keys.SELECTED_CALENDARS] = ids.map { it.toString() }.toSet()
            p[Keys.CALENDARS_INIT] = true
        }
    }

    suspend fun updateCourseCalendars(ids: Set<Long>) {
        context.freeSlotDataStore.edit { p ->
            p[Keys.COURSE_CALENDARS] = ids.map { it.toString() }.toSet()
            p[Keys.COURSE_CALENDARS_INIT] = true
        }
    }

    suspend fun updateCourseHolidayRules(skipForCourses: Boolean, skipStatutory: Boolean) {
        context.freeSlotDataStore.edit { p ->
            p[Keys.SKIP_HOLIDAYS_COURSES] = skipForCourses
            p[Keys.SKIP_STATUTORY_HOLIDAYS] = skipStatutory
        }
    }

    suspend fun upsertVacationRange(range: VacationRange) {
        context.freeSlotDataStore.edit { p ->
            val current = p[Keys.VACATION_RANGES_JSON]
                ?.takeIf { it.isNotBlank() }
                ?.let { raw -> runCatching { json.decodeFromString<List<VacationRange>>(raw) }.getOrNull() }
                .orEmpty()
                .toMutableList()
            val idx = current.indexOfFirst { it.id == range.id }
            if (idx >= 0) current[idx] = range else current.add(range)
            current.sortBy { it.startDate }
            p[Keys.VACATION_RANGES_JSON] = json.encodeToString(current)
        }
    }

    suspend fun toggleVacationRange(id: String, enabled: Boolean) {
        context.freeSlotDataStore.edit { p ->
            val current = p[Keys.VACATION_RANGES_JSON]
                ?.takeIf { it.isNotBlank() }
                ?.let { raw -> runCatching { json.decodeFromString<List<VacationRange>>(raw) }.getOrNull() }
                .orEmpty()
                .map { if (it.id == id) it.copy(enabled = enabled) else it }
            p[Keys.VACATION_RANGES_JSON] = json.encodeToString(current)
        }
    }

    suspend fun deleteVacationRange(id: String) {
        context.freeSlotDataStore.edit { p ->
            val current = p[Keys.VACATION_RANGES_JSON]
                ?.takeIf { it.isNotBlank() }
                ?.let { raw -> runCatching { json.decodeFromString<List<VacationRange>>(raw) }.getOrNull() }
                .orEmpty()
                .filterNot { it.id == id }
            p[Keys.VACATION_RANGES_JSON] = json.encodeToString(current)
        }
    }

    suspend fun updateFilterSettings(
        windowDays: Int,
        activeStartMin: Int,
        activeEndMin: Int,
        ignoreAllDay: Boolean,
        ignoreLongEvents: Boolean,
        maxEventDurationHours: Int,
        ignoreFreeEvents: Boolean,
        ignoreDeclined: Boolean,
    ) {
        context.freeSlotDataStore.edit { p ->
            p[Keys.WINDOW_DAYS] = windowDays.coerceIn(7, 30)
            p[Keys.ACTIVE_START] = activeStartMin.coerceIn(0, 1380)
            p[Keys.ACTIVE_END] = activeEndMin.coerceIn((activeStartMin + 60).coerceAtMost(1440), 1440)
            p[Keys.IGNORE_ALL_DAY] = ignoreAllDay
            p[Keys.IGNORE_LONG] = ignoreLongEvents
            p[Keys.MAX_EVENT_HOURS] = maxEventDurationHours.coerceIn(6, 72)
            p[Keys.IGNORE_FREE] = ignoreFreeEvents
            p[Keys.IGNORE_DECLINED] = ignoreDeclined
        }
    }

    suspend fun addIgnoredEvent(eventId: Long, title: String) {
        context.freeSlotDataStore.edit { p ->
            val current = parseIgnoredEntries(p[Keys.IGNORED_EVENTS].orEmpty()).toMutableMap()
            current[eventId] = title.trim().replace("\n", " ").take(48).ifBlank { "日程 #$eventId" }
            p[Keys.IGNORED_EVENTS] = current.entries.map { "${it.key}|${it.value}" }.toSet()
        }
    }

    suspend fun removeIgnoredEvent(eventId: Long) {
        context.freeSlotDataStore.edit { p ->
            val current = parseIgnoredEntries(p[Keys.IGNORED_EVENTS].orEmpty()).toMutableMap()
            current.remove(eventId)
            p[Keys.IGNORED_EVENTS] = current.entries.map { "${it.key}|${it.value}" }.toSet()
        }
    }

    suspend fun updateAutoSync(enabled: Boolean, intervalMinutes: Int) {
        context.freeSlotDataStore.edit { p ->
            p[Keys.AUTO_SYNC] = enabled
            p[Keys.SYNC_INTERVAL] = intervalMinutes.coerceIn(15, 120)
        }
    }

    suspend fun updateForegroundGuardian(enabled: Boolean, inboxPollMinutes: Int) {
        context.freeSlotDataStore.edit { p ->
            p[Keys.FOREGROUND_GUARDIAN] = enabled
            p[Keys.INBOX_POLL_MINUTES] = inboxPollMinutes.coerceIn(2, 15)
        }
    }

    suspend fun updateExcludeFromRecents(enabled: Boolean) {
        context.freeSlotDataStore.edit { p ->
            p[Keys.EXCLUDE_FROM_RECENTS] = enabled
        }
    }

    suspend fun recordSyncResult(success: Boolean, blockCount: Int, errorMessage: String) {
        context.freeSlotDataStore.edit { p ->
            if (success) {
                p[Keys.LAST_SYNC_MS] = System.currentTimeMillis().toString()
                p[Keys.LAST_SYNC_BLOCKS] = blockCount
                p[Keys.LAST_SYNC_ERR] = ""
            } else {
                p[Keys.LAST_SYNC_ERR] = errorMessage
            }
        }
    }
}
