package com.freeslot.app.sync

import android.content.Context
import com.freeslot.app.data.FreeSlotDatabase
import com.freeslot.app.data.FreeSlotPrefs
import com.freeslot.app.data.FreeSlotSettings
import com.freeslot.app.data.ManualEventEntity
import com.freeslot.app.data.OverrideRuleEntity
import com.freeslot.app.data.SyncHistoryEntity
import com.freeslot.app.engine.BindUriParser
import com.freeslot.app.engine.CloudInboxActionResultDto
import com.freeslot.app.engine.CloudInboxItemDto
import com.freeslot.app.engine.CloudInboxListDto
import com.freeslot.app.engine.CloudPingDto
import com.freeslot.app.engine.HolidayCalendarEngine
import com.freeslot.app.engine.LiveStatusSummary
import com.freeslot.app.engine.LocalDayItem
import com.freeslot.app.engine.OverrideEffect
import com.freeslot.app.engine.RawCalendarEvent
import com.freeslot.app.engine.ScheduleSanitizerEngine
import com.freeslot.app.engine.ScheduleSyncPayload
import com.freeslot.app.engine.SlotStatus
import com.freeslot.app.widget.FreeSlotWidgetProvider
import org.json.JSONObject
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
            if (result.success) {
                runCatching { pullAndProcessCloudInboxLocked(triggerFollowupPush = true) }
            }
            result
        }
    }

    suspend fun fetchAndProcessCloudInbox(): Result<List<CloudInboxItemDto>> = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            runCatching { pullAndProcessCloudInboxLocked(triggerFollowupPush = true) }
        }
    }

    suspend fun pingCloudStatus(): Result<CloudPingDto> = withContext(Dispatchers.IO) {
        val settings = prefs.current()
        if (!settings.isBound) {
            return@withContext Result.failure(IllegalStateException("尚未绑定服务端"))
        }
        val pingUrl = BindUriParser.derivePingEndpoint(settings.syncEndpoint)
        val req = Request.Builder()
            .url(pingUrl)
            .get()
            .header("Authorization", "Bearer ${settings.syncToken}")
            .header("Accept", "application/json")
            .build()
        runCatching {
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw IOException("HTTP ${resp.code}")
                }
                val raw = resp.body?.string().orEmpty()
                json.decodeFromString<CloudPingDto>(raw)
            }
        }
    }

    private suspend fun resolveWriteCalendarId(settings: FreeSlotSettings): Long? {
        if (!calendarReader.hasCalendarPermission() || !calendarReader.hasCalendarWritePermission()) return null
        val cals = calendarReader.listCalendars()
        if (settings.targetWriteCalendarId > 0L && cals.any { it.id == settings.targetWriteCalendarId && it.isWritable }) {
            return settings.targetWriteCalendarId
        }
        val suggested = calendarReader.suggestDefaultWriteCalendarId(cals)
        if (suggested != null) {
            prefs.setTargetWriteCalendarId(suggested)
        }
        return suggested
    }

    private suspend fun pullAndProcessCloudInboxLocked(triggerFollowupPush: Boolean): List<CloudInboxItemDto> {
        val settings = prefs.current()
        if (!settings.isBound) return emptyList()
        val inboxUrl = BindUriParser.deriveInboxEndpoint(settings.syncEndpoint)
        val req = Request.Builder()
            .url(inboxUrl)
            .get()
            .header("Authorization", "Bearer ${settings.syncToken}")
            .header("Accept", "application/json")
            .build()

        val listDto = httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IOException("HTTP ${resp.code}")
            }
            val raw = resp.body?.string().orEmpty()
            json.decodeFromString<CloudInboxListDto>(raw)
        }

        val items = listDto.items
        val writeCalId = resolveWriteCalendarId(settings)
        var wroteAnyAutoConfirmed = false
        val newlyNotifiedIds = mutableListOf<String>()
        val latestNotified = settings.notifiedInboxIds
        val existingEventMap = settings.inboxCalendarEventMap

        // 1. Auto-write un-synced auto_confirmed items from macOS into phone System Calendar (with pre-insert near-duplicate check)
        val checkCalendarIds = settings.selectedCalendarIds.let { sel ->
            if (writeCalId != null && sel.isNotEmpty()) sel + writeCalId else sel
        }
        for (it in items) {
            val wantTentative = it.slotStatus == SlotStatus.TENTATIVE.wireValue
            // Self-heal already-synced items whose cloud slotStatus was upgraded to BUSY while phone calendar stayed TENTATIVE
            if ((it.state == "auto_confirmed" || it.state == "accepted") && it.phoneSynced && !wantTentative && it.id.isNotBlank()) {
                val mappedId = existingEventMap[it.id] ?: calendarReader.findExistingSimilarEventId(
                    title = it.title,
                    dateStr = it.date,
                    startHHMM = it.start,
                    endHHMM = it.end,
                    calendarIds = checkCalendarIds,
                )
                if (mappedId != null && mappedId > 0L) {
                    if (calendarReader.updateEventAvailability(mappedId, isTentative = false)) {
                        wroteAnyAutoConfirmed = true
                    }
                }
                continue
            }
            if (it.state == "auto_confirmed" && !it.phoneSynced && it.id.isNotBlank()) {
                val mappedEventId = existingEventMap[it.id]
                if (mappedEventId != null && mappedEventId > 0L) {
                    if (!wantTentative) {
                        if (calendarReader.updateEventAvailability(mappedEventId, isTentative = false)) {
                            wroteAnyAutoConfirmed = true
                        }
                    }
                    postInboxActionRaw(settings, it.id, JSONObject().put("action", "ack_phone_sync"))
                    continue
                }
                if (writeCalId != null) {
                    val existingDupId = calendarReader.findExistingSimilarEventId(
                        title = it.title,
                        dateStr = it.date,
                        startHHMM = it.start,
                        endHHMM = it.end,
                        calendarIds = checkCalendarIds,
                    )
                    if (existingDupId != null && existingDupId > 0L) {
                        // Already present in phone's System Calendar -> upgrade availability to BUSY if needed, avoid duplicate insertion!
                        if (!wantTentative) {
                            if (calendarReader.updateEventAvailability(existingDupId, isTentative = false)) {
                                wroteAnyAutoConfirmed = true
                            }
                        }
                        prefs.saveInboxLocalCalendarEvent(it.id, existingDupId)
                        postInboxActionRaw(settings, it.id, JSONObject().put("action", "ack_phone_sync"))
                        if (it.id !in latestNotified) {
                            InboxNotifier.notifyInboxUpdate(
                                context,
                                "dup_${it.id}",
                                "检测到重复日程已自动跳过",
                                "${it.date} ${it.start}–${it.end} ${it.title}（手机日历中已存在相同日程，未重复写入）",
                            )
                            newlyNotifiedIds.add(it.id)
                        }
                        continue
                    }

                    val desc = buildString {
                        if (it.notes.isNotBlank()) append(it.notes).append("\n")
                        if (it.sourceSender.isNotBlank()) append("来源：").append(it.sourceSender).append("\n")
                        if (it.decisionReason.isNotBlank()) append("AI 提炼：").append(it.decisionReason)
                    }.trim()
                    val insertedId = calendarReader.insertEvent(
                        calendarId = writeCalId,
                        title = it.title,
                        dateStr = it.date,
                        startHHMM = it.start,
                        endHHMM = it.end,
                        location = it.location,
                        description = desc,
                        isTentative = it.slotStatus == SlotStatus.TENTATIVE.wireValue,
                    )
                    if (insertedId != null && insertedId > 0L) {
                        prefs.saveInboxLocalCalendarEvent(it.id, insertedId)
                        postInboxActionRaw(settings, it.id, JSONObject().put("action", "ack_phone_sync"))
                        wroteAnyAutoConfirmed = true
                        if (it.id !in latestNotified) {
                            InboxNotifier.notifyInboxUpdate(
                                context,
                                "auto_${it.id}",
                                "已自动添加重要日程",
                                "${it.date} ${it.start}–${it.end} ${it.title}（已同步至手机日历与云端，点此查看或撤销）",
                            )
                            newlyNotifiedIds.add(it.id)
                        }
                    }
                }
            } else if (it.state == "pending" && it.id.isNotBlank() && it.id !in latestNotified) {
                InboxNotifier.notifyInboxUpdate(
                    context,
                    "pend_${it.id}",
                    "新待确认日程：${it.title}",
                    "${it.date} ${it.start}–${it.end}" +
                        (if (it.location.isNotBlank()) " · ${it.location}" else "") +
                        "（点击打开「空隙」决定是否加入日程）",
                )
                newlyNotifiedIds.add(it.id)
            }
        }

        if (newlyNotifiedIds.isNotEmpty()) {
            prefs.markInboxNotified(newlyNotifiedIds)
        }

        // If we just wrote new events into the phone's System Calendar, re-push the base schedule once
        if (wroteAnyAutoConfirmed && triggerFollowupPush) {
            runCatching { pushPayloadOnlyLocked(prefs.current()) }
        }
        return items
    }

    private suspend fun pushPayloadOnlyLocked(settings: FreeSlotSettings) {
        if (!settings.isBound) return
        val snapshot = computeLocalSnapshot(settings)
        val bodyJson = json.encodeToString(snapshot.payload)
        val req = Request.Builder()
            .url(settings.syncEndpoint)
            .put(bodyJson.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .header("Authorization", "Bearer ${settings.syncToken}")
            .header("Accept", "application/json")
            .build()
        httpClient.newCall(req).execute().use { resp ->
            if (resp.isSuccessful) {
                prefs.recordSyncResult(true, snapshot.payload.blocks.size, "")
            }
        }
    }

    private fun postInboxActionRaw(settings: FreeSlotSettings, itemId: String, payload: JSONObject): CloudInboxActionResultDto {
        val base = BindUriParser.deriveInboxEndpoint(settings.syncEndpoint)
        val req = Request.Builder()
            .url("$base/$itemId/action")
            .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .header("Authorization", "Bearer ${settings.syncToken}")
            .header("Accept", "application/json")
            .build()
        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IOException("服务端返回 HTTP ${resp.code}")
            }
            val raw = resp.body?.string().orEmpty()
            return json.decodeFromString(raw)
        }
    }

    suspend fun acceptInboxItem(
        item: CloudInboxItemDto,
        title: String,
        date: String,
        start: String,
        end: String,
        slotStatus: SlotStatus,
        location: String,
    ): SyncResult = withContext(Dispatchers.IO) {
        val settings = prefs.current()
        if (!settings.isBound) return@withContext SyncResult(false, message = "尚未绑定服务端")

        val writeCalId = resolveWriteCalendarId(settings)
        var wroteToCalendar = false
        if (writeCalId != null) {
            val checkIds = if (settings.selectedCalendarIds.isNotEmpty()) settings.selectedCalendarIds + writeCalId else emptySet()
            val dupEventId = calendarReader.findExistingSimilarEventId(
                title = title,
                dateStr = date,
                startHHMM = start,
                endHHMM = end,
                calendarIds = checkIds,
            )
            if (dupEventId != null && dupEventId > 0L) {
                wroteToCalendar = true
            } else {
                val desc = buildString {
                    if (item.notes.isNotBlank()) append(item.notes).append("\n")
                    if (item.sourceSender.isNotBlank()) append("来源：").append(item.sourceSender)
                }.trim()
                val eventId = calendarReader.insertEvent(
                    calendarId = writeCalId,
                    title = title,
                    dateStr = date,
                    startHHMM = start,
                    endHHMM = end,
                    location = location,
                    description = desc,
                    isTentative = slotStatus == SlotStatus.TENTATIVE,
                )
                if (eventId != null && eventId > 0L) {
                    prefs.saveInboxLocalCalendarEvent(item.id, eventId)
                    wroteToCalendar = true
                }
            }
        }

        if (!wroteToCalendar) {
            // Fallback to in-app manual event if WRITE_CALENDAR is unavailable
            val sMin = ScheduleSanitizerEngine.parseMinutes(start, 9 * 60)
            val eMin = ScheduleSanitizerEngine.parseMinutes(end, (sMin + 60).coerceAtMost(1440))
            if (eMin > sMin) {
                db.manualEventDao().upsert(
                    ManualEventEntity(
                        title = title,
                        date = date,
                        repeatDaysMask = 0,
                        startMin = sMin,
                        endMin = eMin,
                        status = slotStatus.name,
                        enabled = true,
                    )
                )
            }
        }

        val actionRes = runCatching {
            val body = JSONObject()
                .put("action", "accept")
                .put("phoneSynced", true)
                .put("title", title)
                .put("date", date)
                .put("start", start)
                .put("end", end)
                .put("slotStatus", slotStatus.wireValue)
                .put("location", location)
            postInboxActionRaw(settings, item.id, body)
        }

        val syncRes = syncNow("确认添加 AI 日程")
        if (actionRes.isFailure) {
            return@withContext SyncResult(false, message = "云端状态更新失败：${actionRes.exceptionOrNull()?.message}")
        }
        val destText = if (wroteToCalendar) "已写入手机系统日历并同步云端" else "已添加为本地手动日程并同步云端（授写入权限后可直写系统日历）"
        SyncResult(syncRes.success, blockCount = syncRes.blockCount, message = destText)
    }

    suspend fun dismissInboxItem(itemId: String): SyncResult = withContext(Dispatchers.IO) {
        val settings = prefs.current()
        if (!settings.isBound) return@withContext SyncResult(false, message = "尚未绑定服务端")
        runCatching {
            postInboxActionRaw(settings, itemId, JSONObject().put("action", "dismiss"))
            SyncResult(true, message = "已忽略该活动")
        }.getOrElse { e ->
            SyncResult(false, message = "操作失败：${e.message ?: "网络异常"}")
        }
    }

    suspend fun revertInboxItem(item: CloudInboxItemDto): SyncResult = withContext(Dispatchers.IO) {
        val settings = prefs.current()
        if (!settings.isBound) return@withContext SyncResult(false, message = "尚未绑定服务端")
        val localEventId = settings.inboxCalendarEventMap[item.id]
        var deletedLocal = false
        if (localEventId != null && localEventId > 0L) {
            deletedLocal = calendarReader.deleteEvent(localEventId)
            prefs.removeInboxLocalCalendarEvent(item.id)
        }
        val res = runCatching {
            postInboxActionRaw(settings, item.id, JSONObject().put("action", "revert"))
        }
        if (res.isFailure) {
            return@withContext SyncResult(false, message = "撤销失败：${res.exceptionOrNull()?.message}")
        }
        syncNow("撤销 AI 日程")
        SyncResult(
            true,
            message = if (deletedLocal) "已从手机日历和云端同步撤销" else "已从云端撤销该日程",
        )
    }
}
