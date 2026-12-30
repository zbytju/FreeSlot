package com.freeslot.app.sync

import android.content.Context
import com.freeslot.app.data.FreeSlotDatabase
import com.freeslot.app.data.FreeSlotPrefs
import com.freeslot.app.data.FreeSlotSettings
import com.freeslot.app.data.OverrideRuleEntity
import com.freeslot.app.data.SyncHistoryEntity
import com.freeslot.app.engine.BindUriParser
import com.freeslot.app.engine.HolidayCalendarEngine
import com.freeslot.app.engine.LiveStatusSummary
import com.freeslot.app.engine.LocalDayItem
import com.freeslot.app.engine.OverrideEffect
import com.freeslot.app.engine.RawCalendarEvent
import com.freeslot.app.engine.ScheduleSanitizerEngine
import com.freeslot.app.engine.ScheduleSyncPayload
import com.freeslot.app.widget.FreeSlotWidgetProvider
import java.io.IOException
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

data class SyncSnapshot(
    val payload: ScheduleSyncPayload,
    val calendarEvents: List<RawCalendarEvent>,
    val holidayDateLabels: Map<String, String>,
    val liveStatus: LiveStatusSummary,
)

data class SyncResult(
    val success: Boolean,
    val blockCount: Int = 0,
    val message: String,
)

class ScheduleSyncRepository(
    private val context: Context,
    val db: FreeSlotDatabase,
    val prefs: FreeSlotPrefs,
    val calendarReader: SystemCalendarReader,
) {
    private val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }
    private val syncMutex = Mutex()
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build()

    suspend fun ensureDefaultCalendarsIfNeeded(): FreeSlotSettings {
        var current = prefs.current()
        if ((!current.calendarsInitialized || !current.courseCalendarsInitialized) && calendarReader.hasCalendarPermission()) {
            val cals = calendarReader.listCalendars()
            if (cals.isNotEmpty()) {
                if (!current.calendarsInitialized) {
                    prefs.updateSelectedCalendars(calendarReader.suggestDefaultCalendarIds(cals))
                }
                if (!current.courseCalendarsInitialized) {
                    prefs.updateCourseCalendars(calendarReader.suggestDefaultCourseCalendarIds(cals))
                }
                current = prefs.current()
            }
        }
        return current
    }

    suspend fun computeLocalSnapshot(settingsOverride: FreeSlotSettings? = null): SyncSnapshot =
        withContext(Dispatchers.IO) {
            val settings = settingsOverride ?: ensureDefaultCalendarsIfNeeded()
            val zone = ZoneId.systemDefault()
            val today = LocalDate.now(zone)
            val todayStr = today.format(DateTimeFormatter.ISO_LOCAL_DATE)

            val calEvents = calendarReader.readInstances(
                windowStartDate = today,
                windowDays = settings.windowDays,
                zoneId = zone,
                selectedCalendarIds = settings.selectedCalendarIds,
            )
            val sysHolidays = if (settings.skipHolidaysForCourses && settings.skipStatutoryHolidays) {
                calendarReader.readSystemHolidayDates(today, settings.windowDays, zone)
            } else {
                emptyMap()
            }
            val holidayMap = if (settings.skipHolidaysForCourses) {
                HolidayCalendarEngine.resolveHolidayMap(
                    windowStartDate = today,
                    windowDays = settings.windowDays,
                    includeStatutoryHolidays = settings.skipStatutoryHolidays,
                    vacationRanges = settings.vacationRanges,
                    systemHolidayMap = sysHolidays,
                )
            } else {
                emptyMap()
            }
            val manualRules = db.manualEventDao().getAllEnabled().map { it.toRuleInput() }
            val overrideRules = db.overrideRuleDao().getFromDate(todayStr).map { it.toRuleInput() }

            val payload = ScheduleSanitizerEngine.buildPayload(
                windowStartDate = today,
                windowDays = settings.windowDays,
                zoneId = zone,
                calendarEvents = calEvents,
                manualRules = manualRules,
                overrideRules = overrideRules,
                config = settings.toFilterConfig(holidayMap),
            )
            val liveStatus = ScheduleSanitizerEngine.computeLiveStatus(payload, LocalDateTime.now(zone))
            SyncSnapshot(
                payload = payload,
                calendarEvents = calEvents,
                holidayDateLabels = holidayMap,
                liveStatus = liveStatus,
            )
        }

    suspend fun buildLocalDayItems(
        targetDate: LocalDate,
        calendarEvents: List<RawCalendarEvent>,
        holidayDateLabels: Map<String, String>,
        settings: FreeSlotSettings,
    ): List<LocalDayItem> = withContext(Dispatchers.IO) {
        val zone = ZoneId.systemDefault()
        val todayStr = LocalDate.now(zone).format(DateTimeFormatter.ISO_LOCAL_DATE)
        val manualRules = db.manualEventDao().getAllEnabled().map { it.toRuleInput() }
        val overrideRules = db.overrideRuleDao().getFromDate(todayStr).map { it.toRuleInput() }
        ScheduleSanitizerEngine.buildLocalDayItems(
            targetDate = targetDate,
            zoneId = zone,
            calendarEvents = calendarEvents,
            manualRules = manualRules,
            overrideRules = overrideRules,
            config = settings.toFilterConfig(holidayDateLabels),
        )
    }

    suspend fun createQuickOverrideNow(
        durationMinutes: Int,
        effect: OverrideEffect,
        label: String,
    ) = withContext(Dispatchers.IO) {
        val zone = ZoneId.systemDefault()
        val now = LocalDateTime.now(zone)
        val startMin = now.hour * 60 + now.minute
        val endMin = (startMin + durationMinutes).coerceAtMost(1440)
        if (endMin > startMin) {
            db.overrideRuleDao().upsert(
                OverrideRuleEntity(
                    date = now.toLocalDate().format(DateTimeFormatter.ISO_LOCAL_DATE),
                    startMin = startMin,
                    endMin = endMin,
                    effect = effect.name,
                    label = label,
                    createdAt = System.currentTimeMillis(),
                )
            )
        }
    }

    suspend fun testConnection(endpoint: String, token: String): SyncResult = withContext(Dispatchers.IO) {
        val ep = endpoint.trim()
        val tok = token.trim()
        if (!BindUriParser.isValidHttpUrl(ep)) {
            return@withContext SyncResult(false, message = "同步地址须以 http:// 或 https:// 开头")
        }
        if (tok.isEmpty()) {
            return@withContext SyncResult(false, message = "请先填写 Sync Token")
        }
        val pingUrl = BindUriParser.derivePingEndpoint(ep)
        val req = Request.Builder()
            .url(pingUrl)
            .get()
            .header("Authorization", "Bearer $tok")
            .header("Accept", "application/json")
            .build()
        try {
            httpClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    SyncResult(true, message = "连接正常（HTTP ${resp.code}）")
                } else if (resp.code == 401 || resp.code == 403) {
                    SyncResult(false, message = "Token 校验失败（HTTP ${resp.code}），请重新扫码或核对令牌")
                } else {
                    SyncResult(false, message = "服务端返回 HTTP ${resp.code}")
                }
            }
        } catch (e: IOException) {
            SyncResult(false, message = "网络不可达：${e.message ?: "连接失败"}")
        } catch (e: Exception) {
            SyncResult(false, message = "连接异常：${e.message ?: "未知错误"}")
        }
    }

    suspend fun syncNow(triggerSource: String): SyncResult = syncMutex.withLock {
        withContext(Dispatchers.IO) {
            val settings = ensureDefaultCalendarsIfNeeded()
            if (!settings.isBound) {
                return@withContext SyncResult(false, message = "尚未绑定同步服务端，请先扫码或填写地址与令牌")
            }

            // Clean up overrides older than yesterday to keep DB tidy
            val yesterdayStr = LocalDate.now(ZoneId.systemDefault()).minusDays(1)
                .format(DateTimeFormatter.ISO_LOCAL_DATE)
            runCatching { db.overrideRuleDao().pruneExpired(yesterdayStr) }

            val snapshot = computeLocalSnapshot(settings)
            val bodyJson = json.encodeToString(snapshot.payload)
            val req = Request.Builder()
                .url(settings.syncEndpoint)
                .put(bodyJson.toRequestBody("application/json; charset=utf-8".toMediaType()))
                .header("Authorization", "Bearer ${settings.syncToken}")
                .header("Accept", "application/json")
                .build()

            val result = try {
                httpClient.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val cnt = snapshot.payload.blocks.size
                        prefs.recordSyncResult(true, cnt, "")
                        SyncResult(true, blockCount = cnt, message = "已同步 $cnt 段脱敏日程")
                    } else {
                        val msg = if (resp.code == 401 || resp.code == 403) {
                            "令牌无效或已重置（HTTP ${resp.code}）"
                        } else {
                            "服务端拒绝（HTTP ${resp.code}）"
                        }
                        prefs.recordSyncResult(false, 0, msg)
                        SyncResult(false, message = msg)
                    }
                }
            } catch (e: Exception) {
                val msg = "网络异常：${e.message ?: "同步失败"}"
                prefs.recordSyncResult(false, 0, msg)
                SyncResult(false, message = msg)
            }

            runCatching {
                db.syncHistoryDao().insert(
                    SyncHistoryEntity(
                        timestampMs = System.currentTimeMillis(),
                        success = result.success,
                        blockCount = result.blockCount,
                        triggerSource = triggerSource,
                        message = result.message,
                    )
                )
                db.syncHistoryDao().trimOld()
            }
            runCatching { FreeSlotWidgetProvider.refreshAll(context) }
            result
        }
    }
}
