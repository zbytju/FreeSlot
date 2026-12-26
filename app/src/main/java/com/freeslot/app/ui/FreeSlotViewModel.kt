package com.freeslot.app.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.freeslot.app.FreeSlotApplication
import com.freeslot.app.data.FreeSlotSettings
import com.freeslot.app.data.ManualEventEntity
import com.freeslot.app.data.OverrideRuleEntity
import com.freeslot.app.data.SyncHistoryEntity
import com.freeslot.app.engine.BindUriParser
import com.freeslot.app.engine.DeviceCalendar
import com.freeslot.app.engine.LiveState
import com.freeslot.app.engine.LiveStatusSummary
import com.freeslot.app.engine.LocalDayItem
import com.freeslot.app.engine.OverrideEffect
import com.freeslot.app.engine.RawCalendarEvent
import com.freeslot.app.engine.SanitizedBlock
import com.freeslot.app.engine.ScheduleSyncPayload
import com.freeslot.app.engine.SlotStatus
import com.freeslot.app.sync.KeepAliveHelper
import com.freeslot.app.sync.KeepAliveStatus
import com.freeslot.app.sync.SyncWorkScheduler
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class FreeSlotUiState(
    val settings: FreeSlotSettings = FreeSlotSettings(),
    val hasCalendarPermission: Boolean = false,
    val deviceCalendars: List<DeviceCalendar> = emptyList(),
    val selectedDate: LocalDate = LocalDate.now(),
    val showSanitizedPreview: Boolean = false,
    val liveStatus: LiveStatusSummary = LiveStatusSummary(
        LiveState.FREE,
        "正在读取日程…",
        "本地脱敏引擎就绪",
    ),
    val payload: ScheduleSyncPayload? = null,
    val localDayItems: List<LocalDayItem> = emptyList(),
    val filteredLongEventCount: Int = 0,
    val sanitizedDayBlocks: List<SanitizedBlock> = emptyList(),
    val manualEvents: List<ManualEventEntity> = emptyList(),
    val overrideRules: List<OverrideRuleEntity> = emptyList(),
    val syncHistory: List<SyncHistoryEntity> = emptyList(),
    val isSyncing: Boolean = false,
    val isTestingConnection: Boolean = false,
    val keepAliveStatus: KeepAliveStatus = KeepAliveStatus(),
    val snackMessage: String? = null,
)

class FreeSlotViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as FreeSlotApplication
    private val repo = app.repository
    private val prefs = app.prefs
    private val db = app.database

    private val _selectedDate = MutableStateFlow(LocalDate.now())
    private val _showSanitized = MutableStateFlow(false)
    private val _hasPerm = MutableStateFlow(app.calendarReader.hasCalendarPermission())
    private val _calendars = MutableStateFlow<List<DeviceCalendar>>(emptyList())
    private val _liveStatus = MutableStateFlow(
        LiveStatusSummary(LiveState.FREE, "正在读取日程…", "本地脱敏引擎就绪")
    )
    private val _payload = MutableStateFlow<ScheduleSyncPayload?>(null)
    private val _localDayState = MutableStateFlow<Pair<List<LocalDayItem>, Int>>(emptyList<LocalDayItem>() to 0)
    private val _cachedCalEvents = MutableStateFlow<List<RawCalendarEvent>>(emptyList())
    private val _isSyncing = MutableStateFlow(false)
    private val _isTesting = MutableStateFlow(false)
    private val _keepAlive = MutableStateFlow(KeepAliveStatus())
    private val _snack = MutableStateFlow<String?>(null)

    private var didInitialAutoSync = false

    private val baseFlow = combine(
        prefs.settingsFlow,
        db.manualEventDao().observeAll(),
        db.overrideRuleDao().observeAll(),
        db.syncHistoryDao().observeRecent(),
    ) { settings, manuals, overrides, history ->
        Quad(settings, manuals, overrides, history)
    }

    private val viewFlow = combine(
        _selectedDate,
        _showSanitized,
        _hasPerm,
        _calendars,
        _liveStatus,
    ) { date, showSan, hasPerm, cals, live ->
        Penta(date, showSan, hasPerm, cals, live)
    }

    private val statusFlow = combine(
        _payload,
        _localDayState,
        _isSyncing,
        _isTesting,
        combine(_keepAlive, _snack) { k, msg -> k to msg },
    ) { payload, localState, syncing, testing, extra ->
        Penta(payload, localState, syncing, testing, extra)
    }

    val uiState: StateFlow<FreeSlotUiState> = combine(baseFlow, viewFlow, statusFlow) { b, v, s ->
        val dateStr = v.a.format(DateTimeFormatter.ISO_LOCAL_DATE)
        val sanBlocks = s.a?.blocks?.filter { it.date == dateStr }.orEmpty()
        FreeSlotUiState(
            settings = b.a,
            hasCalendarPermission = v.c,
            deviceCalendars = v.d,
            selectedDate = v.a,
            showSanitizedPreview = v.b,
            liveStatus = v.e,
            payload = s.a,
            localDayItems = s.b.first,
            filteredLongEventCount = s.b.second,
            sanitizedDayBlocks = sanBlocks,
            manualEvents = b.b,
            overrideRules = b.c,
            syncHistory = b.d,
            isSyncing = s.c,
            isTestingConnection = s.d,
            keepAliveStatus = s.e.first,
            snackMessage = s.e.second,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), FreeSlotUiState())

    init {
        viewModelScope.launch {
            baseFlow.collect { (settings, _, _, _) ->
                refreshLocalData(settings)
                if (!didInitialAutoSync && settings.isBound && settings.autoSyncEnabled) {
                    didInitialAutoSync = true
                    SyncWorkScheduler.applySchedule(app, true, settings.syncIntervalMinutes, true)
                    triggerSync("打开应用自动同步", silentSuccess = true)
                }
            }
        }
    }

    fun onPermissionUpdated() {
        val granted = app.calendarReader.hasCalendarPermission()
        _hasPerm.value = granted
        viewModelScope.launch {
            val updated = repo.ensureDefaultCalendarsIfNeeded()
            refreshCalendars()
            refreshLocalData(updated)
            if (granted && updated.isBound) {
                triggerSync("授权日历后同步")
            }
        }
    }

    fun refreshCalendars() {
        viewModelScope.launch(Dispatchers.IO) {
            val granted = app.calendarReader.hasCalendarPermission()
            _hasPerm.value = granted
            _calendars.value = if (granted) app.calendarReader.listCalendars() else emptyList()
        }
    }

    fun refreshLocalData(settingsOverride: FreeSlotSettings? = null) {
        viewModelScope.launch {
            val granted = app.calendarReader.hasCalendarPermission()
            _hasPerm.value = granted
            if (granted) {
                _calendars.value = withContext(Dispatchers.IO) { app.calendarReader.listCalendars() }
            }
            val settings = settingsOverride ?: prefs.current()
            val snapshot = repo.computeLocalSnapshot(settings)
            _payload.value = snapshot.payload
            _liveStatus.value = snapshot.liveStatus
            _cachedCalEvents.value = snapshot.calendarEvents
            val items = repo.buildLocalDayItems(_selectedDate.value, snapshot.calendarEvents, settings)
            val longFiltered = com.freeslot.app.engine.ScheduleSanitizerEngine.countFilteredLongEvents(
                snapshot.calendarEvents,
                settings.toFilterConfig(),
            )
            _localDayState.value = items to longFiltered
            _keepAlive.value = withContext(Dispatchers.IO) { KeepAliveHelper.inspect(app) }
        }
    }

    fun refreshKeepAliveStatus() {
        viewModelScope.launch {
            _keepAlive.value = withContext(Dispatchers.IO) { KeepAliveHelper.inspect(app) }
        }
    }

    fun rearmBackgroundSchedule() {
        viewModelScope.launch {
            val cur = prefs.current()
            if (!cur.isBound) {
                _snack.value = "请先绑定同步服务端，再启用后台自动同步"
                return@launch
            }
            if (!cur.autoSyncEnabled) {
                prefs.updateAutoSync(true, cur.syncIntervalMinutes)
            }
            SyncWorkScheduler.applySchedule(app, true, cur.syncIntervalMinutes, true)
            _keepAlive.value = withContext(Dispatchers.IO) { KeepAliveHelper.inspect(app) }
            _snack.value = "已重新挂起日历变动监听与后台定时同步"
        }
    }

    fun selectDate(date: LocalDate) {
        _selectedDate.value = date
        viewModelScope.launch {
            val settings = prefs.current()
            val items = repo.buildLocalDayItems(date, _cachedCalEvents.value, settings)
            _localDayState.value = items to _localDayState.value.second
        }
    }

    fun setShowSanitizedPreview(show: Boolean) {
        _showSanitized.value = show
    }

    fun consumeSnack() {
        _snack.value = null
    }

    fun showSnack(msg: String) {
        _snack.value = msg
    }

    fun toggleCalendarSelection(calendarId: Long) {
        viewModelScope.launch {
            val cur = prefs.current()
            val next = cur.selectedCalendarIds.toMutableSet()
            if (!next.add(calendarId)) next.remove(calendarId)
            prefs.updateSelectedCalendars(next)
            if (cur.isBound && cur.autoSyncEnabled) {
                triggerSync("切换日历源")
            }
        }
    }

    fun updateFilters(
        windowDays: Int,
        activeStartMin: Int,
        activeEndMin: Int,
        ignoreAllDay: Boolean,
        ignoreLongEvents: Boolean,
        maxEventDurationHours: Int,
        ignoreFreeEvents: Boolean,
        ignoreDeclined: Boolean,
    ) {
        viewModelScope.launch {
            prefs.updateFilterSettings(
                windowDays,
                activeStartMin,
                activeEndMin,
                ignoreAllDay,
                ignoreLongEvents,
                maxEventDurationHours,
                ignoreFreeEvents,
                ignoreDeclined,
            )
            val cur = prefs.current()
            if (cur.isBound && cur.autoSyncEnabled) {
                triggerSync("修改筛选规则")
            }
        }
    }

    fun ignoreCalendarEvent(item: LocalDayItem) {
        if (item.sourceId <= 0L) return
        viewModelScope.launch {
            prefs.addIgnoredEvent(item.sourceId, item.title)
            val cur = prefs.current()
            if (cur.isBound && cur.autoSyncEnabled) {
                triggerSync("屏蔽系统日程")
            } else {
                refreshLocalData()
                _snack.value = "已永久屏蔽「${item.title}」（可在日历源页恢复）"
            }
        }
    }

    fun unignoreCalendarEvent(eventId: Long) {
        viewModelScope.launch {
            prefs.removeIgnoredEvent(eventId)
            val cur = prefs.current()
            if (cur.isBound && cur.autoSyncEnabled) {
                triggerSync("恢复系统日程")
            } else {
                refreshLocalData()
                _snack.value = "已恢复该系统日程"
            }
        }
    }

    fun saveConnection(endpoint: String, token: String, pageUrl: String, autoTestAndSync: Boolean = false) {
        viewModelScope.launch {
            prefs.updateConnection(endpoint, token, pageUrl)
            val updated = prefs.current()
            SyncWorkScheduler.applySchedule(app, updated.autoSyncEnabled, updated.syncIntervalMinutes, updated.isBound)
            if (autoTestAndSync && updated.isBound) {
                triggerSync("扫码绑定首次同步")
            } else {
                _snack.value = "已保存连接配置"
            }
        }
    }

    fun handleBindInput(rawText: String) {
        val parsed = BindUriParser.parse(rawText)
        if (parsed == null) {
            _snack.value = "未识别到有效的绑定口令或二维码（应为 freeslot://bind?...）"
            return
        }
        saveConnection(parsed.endpoint, parsed.token, parsed.pageUrl, autoTestAndSync = true)
    }

    fun testConnection(endpoint: String, token: String) {
        if (_isTesting.value) return
        viewModelScope.launch {
            _isTesting.value = true
            try {
                val res = repo.testConnection(endpoint, token)
                _snack.value = res.message
            } finally {
                _isTesting.value = false
            }
        }
    }

    fun updateAutoSync(enabled: Boolean, intervalMinutes: Int) {
        viewModelScope.launch {
            prefs.updateAutoSync(enabled, intervalMinutes)
            val cur = prefs.current()
            SyncWorkScheduler.applySchedule(app, enabled, intervalMinutes, cur.isBound)
            _keepAlive.value = withContext(Dispatchers.IO) { KeepAliveHelper.inspect(app) }
            _snack.value = if (enabled) "已开启后台自动同步（每 ${intervalMinutes} 分钟 + 日历变更触发）" else "已关闭后台自动同步"
        }
    }

    fun triggerSync(triggerSource: String = "手动同步", silentSuccess: Boolean = false) {
        if (_isSyncing.value) return
        viewModelScope.launch {
            _isSyncing.value = true
            try {
                val res = repo.syncNow(triggerSource)
                refreshLocalData()
                if (!silentSuccess || !res.success) {
                    _snack.value = res.message
                }
            } finally {
                _isSyncing.value = false
            }
        }
    }

    fun applyQuickOverrideNow(durationMinutes: Int, effect: OverrideEffect, label: String) {
        viewModelScope.launch {
            repo.createQuickOverrideNow(durationMinutes, effect, label)
            val cur = prefs.current()
            if (cur.isBound) {
                triggerSync("快捷状态覆盖")
            } else {
                refreshLocalData()
                _snack.value = "已添加「$label」（绑定服务端后自动上传）"
            }
        }
    }

    fun overrideCalendarItem(item: LocalDayItem, effect: OverrideEffect) {
        viewModelScope.launch {
            val label = "${item.title} → ${effect.labelCn}"
            db.overrideRuleDao().upsert(
                OverrideRuleEntity(
                    date = item.date,
                    startMin = item.startMin,
                    endMin = item.endMin,
                    effect = effect.name,
                    label = label,
                    createdAt = System.currentTimeMillis(),
                )
            )
            val cur = prefs.current()
            if (cur.isBound && cur.autoSyncEnabled) {
                triggerSync("单条日程覆盖")
            } else {
                refreshLocalData()
                _snack.value = "已添加覆盖：$label"
            }
        }
    }

    fun saveManualEvent(
        id: Long,
        title: String,
        date: String?,
        repeatDaysMask: Int,
        startMin: Int,
        endMin: Int,
        status: SlotStatus,
    ) {
        viewModelScope.launch {
            db.manualEventDao().upsert(
                ManualEventEntity(
                    id = id,
                    title = title.trim().ifBlank { status.labelCn },
                    date = date,
                    repeatDaysMask = repeatDaysMask,
                    startMin = startMin,
                    endMin = endMin,
                    status = status.name,
                    enabled = true,
                )
            )
            val cur = prefs.current()
            if (cur.isBound && cur.autoSyncEnabled) {
                triggerSync("更新手动日程")
            } else {
                _snack.value = "已保存手动日程"
            }
        }
    }

    fun toggleManualEvent(id: Long, enabled: Boolean) {
        viewModelScope.launch {
            db.manualEventDao().setEnabled(id, enabled)
            val cur = prefs.current()
            if (cur.isBound && cur.autoSyncEnabled) triggerSync("开关手动日程")
        }
    }

    fun deleteManualEvent(id: Long) {
        viewModelScope.launch {
            db.manualEventDao().deleteById(id)
            val cur = prefs.current()
            if (cur.isBound && cur.autoSyncEnabled) triggerSync("删除手动日程")
            else _snack.value = "已删除手动日程"
        }
    }

    fun saveOverrideRule(
        date: String,
        startMin: Int,
        endMin: Int,
        effect: OverrideEffect,
        label: String,
    ) {
        viewModelScope.launch {
            db.overrideRuleDao().upsert(
                OverrideRuleEntity(
                    date = date,
                    startMin = startMin,
                    endMin = endMin,
                    effect = effect.name,
                    label = label.trim().ifBlank { effect.labelCn },
                    createdAt = System.currentTimeMillis(),
                )
            )
            val cur = prefs.current()
            if (cur.isBound && cur.autoSyncEnabled) {
                triggerSync("添加时间段覆盖")
            } else {
                _snack.value = "已添加覆盖规则"
            }
        }
    }

    fun deleteOverrideRule(id: Long) {
        viewModelScope.launch {
            db.overrideRuleDao().deleteById(id)
            val cur = prefs.current()
            if (cur.isBound && cur.autoSyncEnabled) triggerSync("移除覆盖规则")
            else _snack.value = "已移除覆盖规则"
        }
    }

    private data class Quad<A, B, C, D>(val a: A, val b: B, val c: C, val d: D)
    private data class Penta<A, B, C, D, E>(val a: A, val b: B, val c: C, val d: D, val e: E)
}
