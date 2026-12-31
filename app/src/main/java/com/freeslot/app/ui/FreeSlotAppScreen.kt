package com.freeslot.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.EventNote
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.CloudSync
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Inbox
import androidx.compose.material.icons.rounded.OpenInBrowser
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.SettingsApplications
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.freeslot.app.data.ManualEventEntity
import com.freeslot.app.data.OverrideRuleEntity
import com.freeslot.app.engine.CloudInboxItemDto
import com.freeslot.app.engine.LiveState
import com.freeslot.app.engine.LocalDayItem
import com.freeslot.app.engine.LocalSourceType
import com.freeslot.app.engine.OverrideEffect
import com.freeslot.app.engine.SanitizedBlock
import com.freeslot.app.engine.ScheduleSanitizerEngine
import com.freeslot.app.engine.SlotStatus
import com.freeslot.app.sync.KeepAliveHelper
import java.text.SimpleDateFormat
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.Locale

private enum class MainTab(val label: String) {
    OVERVIEW("概览"),
    INBOX("待确认"),
    MANAGE("手动"),
    CALENDARS("日历源"),
    SYNC("同步"),
}

private val DOW_CN = listOf("周一", "周二", "周三", "周四", "周五", "周六", "周日")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FreeSlotAppScreen(
    state: FreeSlotUiState,
    viewModel: FreeSlotViewModel,
    openInboxSignal: Int = 0,
    onRequestCalendarPermission: () -> Unit,
    onRequestWriteCalendarPermission: () -> Unit,
    onLaunchQrScanner: () -> Unit,
) {
    var activeTab by remember { mutableStateOf(MainTab.OVERVIEW) }
    var showManualDialog by remember { mutableStateOf(false) }
    var editingManual by remember { mutableStateOf<ManualEventEntity?>(null) }
    var showOverrideDialog by remember { mutableStateOf(false) }
    var showVacationDialog by remember { mutableStateOf(false) }
    var editingInboxItem by remember { mutableStateOf<CloudInboxItemDto?>(null) }
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(openInboxSignal) {
        if (openInboxSignal > 0) {
            activeTab = MainTab.INBOX
            viewModel.refreshCloudInbox()
        }
    }

    LaunchedEffect(state.snackMessage) {
        val msg = state.snackMessage
        if (!msg.isNullOrBlank()) {
            snackbarHostState.showSnackbar(msg)
            viewModel.consumeSnack()
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("空隙 · FreeSlot", fontWeight = FontWeight.Bold)
                        Surface(
                            color = MaterialTheme.colorScheme.primaryContainer,
                            shape = RoundedCornerShape(999.dp),
                        ) {
                            Text(
                                text = "本地脱敏",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            )
                        }
                    }
                },
                actions = {
                    IconButton(
                        onClick = { viewModel.triggerSync("顶栏手动同步") },
                        enabled = !state.isSyncing,
                    ) {
                        if (state.isSyncing) {
                            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(Icons.Rounded.Sync, contentDescription = "立即同步")
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                ),
            )
        },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = activeTab == MainTab.OVERVIEW,
                    onClick = { activeTab = MainTab.OVERVIEW },
                    icon = { Icon(Icons.Rounded.Schedule, contentDescription = null) },
                    label = { Text(MainTab.OVERVIEW.label) },
                )
                NavigationBarItem(
                    selected = activeTab == MainTab.INBOX,
                    onClick = {
                        activeTab = MainTab.INBOX
                        viewModel.refreshCloudInbox()
                    },
                    icon = {
                        BadgedBox(
                            badge = {
                                if (state.pendingInboxCount > 0) {
                                    Badge { Text("${state.pendingInboxCount}") }
                                }
                            },
                        ) {
                            Icon(Icons.Rounded.Inbox, contentDescription = null)
                        }
                    },
                    label = { Text(MainTab.INBOX.label) },
                )
                NavigationBarItem(
                    selected = activeTab == MainTab.MANAGE,
                    onClick = { activeTab = MainTab.MANAGE },
                    icon = { Icon(Icons.AutoMirrored.Rounded.EventNote, contentDescription = null) },
                    label = { Text(MainTab.MANAGE.label) },
                )
                NavigationBarItem(
                    selected = activeTab == MainTab.CALENDARS,
                    onClick = { activeTab = MainTab.CALENDARS },
                    icon = { Icon(Icons.Rounded.CalendarMonth, contentDescription = null) },
                    label = { Text(MainTab.CALENDARS.label) },
                )
                NavigationBarItem(
                    selected = activeTab == MainTab.SYNC,
                    onClick = { activeTab = MainTab.SYNC },
                    icon = { Icon(Icons.Rounded.CloudSync, contentDescription = null) },
                    label = { Text(MainTab.SYNC.label) },
                )
            }
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            when (activeTab) {
                MainTab.OVERVIEW -> OverviewTab(
                    state = state,
                    onSelectDate = { viewModel.selectDate(it) },
                    onToggleSanitized = { viewModel.setShowSanitizedPreview(it) },
                    onQuickOverride = { mins, eff, lbl -> viewModel.applyQuickOverrideNow(mins, eff, lbl) },
                    onOverrideCalendarItem = { item, eff -> viewModel.overrideCalendarItem(item, eff) },
                    onIgnoreCalendarItem = { item -> viewModel.ignoreCalendarEvent(item) },
                    onDeleteOverride = { viewModel.deleteOverrideRule(it) },
                    onSyncNow = { viewModel.triggerSync("概览一键同步") },
                    onGoToSyncTab = { activeTab = MainTab.SYNC },
                    onGoToCalendarsTab = { activeTab = MainTab.CALENDARS },
                )
                MainTab.INBOX -> InboxTab(
                    state = state,
                    onRefresh = { viewModel.refreshCloudInbox() },
                    onRequestWritePermission = onRequestWriteCalendarPermission,
                    onSelectWriteCalendar = { viewModel.selectTargetWriteCalendar(it) },
                    onAcceptDirect = { viewModel.acceptInboxItem(it) },
                    onEditThenAccept = { editingInboxItem = it },
                    onDismissItem = { viewModel.dismissInboxItem(it.id) },
                    onRevertItem = { viewModel.revertInboxItem(it) },
                    onGoToSyncTab = { activeTab = MainTab.SYNC },
                )
                MainTab.MANAGE -> ManageTab(
                    state = state,
                    onAddManual = {
                        editingManual = null
                        showManualDialog = true
                    },
                    onEditManual = {
                        editingManual = it
                        showManualDialog = true
                    },
                    onToggleManual = { id, en -> viewModel.toggleManualEvent(id, en) },
                    onDeleteManual = { viewModel.deleteManualEvent(it) },
                    onAddOverride = { showOverrideDialog = true },
                    onDeleteOverride = { viewModel.deleteOverrideRule(it) },
                )
                MainTab.CALENDARS -> CalendarsTab(
                    state = state,
                    onRequestPermission = onRequestCalendarPermission,
                    onRefreshCalendars = { viewModel.refreshCalendars() },
                    onToggleCalendar = { viewModel.toggleCalendarSelection(it) },
                    onToggleCourseCalendar = { viewModel.toggleCourseCalendar(it) },
                    onUpdateCourseHolidayRules = { skipCourses, skipStat ->
                        viewModel.updateCourseHolidayRules(skipCourses, skipStat)
                    },
                    onAddVacationRange = { showVacationDialog = true },
                    onToggleVacationRange = { id, en -> viewModel.toggleVacationRange(id, en) },
                    onDeleteVacationRange = { viewModel.deleteVacationRange(it) },
                    onUpdateFilters = { w, aS, aE, allDay, longEv, maxHrs, free, dec ->
                        viewModel.updateFilters(w, aS, aE, allDay, longEv, maxHrs, free, dec)
                    },
                    onUnignoreEvent = { viewModel.unignoreCalendarEvent(it) },
                )
                MainTab.SYNC -> SyncTab(
                    state = state,
                    onScanQr = onLaunchQrScanner,
                    onParseBindUri = { viewModel.handleBindInput(it) },
                    onSaveConnection = { ep, tok, pg -> viewModel.saveConnection(ep, tok, pg, false) },
                    onTestConnection = { ep, tok -> viewModel.testConnection(ep, tok) },
                    onSyncNow = { viewModel.triggerSync("设置页立即同步") },
                    onUpdateAutoSync = { en, iv -> viewModel.updateAutoSync(en, iv) },
                    onUpdateForegroundGuardian = { en, poll -> viewModel.updateForegroundGuardian(en, poll) },
                    onUpdateExcludeFromRecents = { viewModel.updateExcludeFromRecents(it) },
                    onRearmSchedule = { viewModel.rearmBackgroundSchedule() },
                    onRefreshKeepAlive = { viewModel.refreshKeepAliveStatus() },
                    onCopyFeedback = { viewModel.showSnack(it) },
                )
            }
        }
    }

    if (showManualDialog) {
        ManualEventDialog(
            editing = editingManual,
            defaultDate = state.selectedDate,
            onDismiss = { showManualDialog = false },
            onSave = { id, title, date, mask, start, end, status ->
                viewModel.saveManualEvent(id, title, date, mask, start, end, status)
                showManualDialog = false
            },
        )
    }

    if (showOverrideDialog) {
        OverrideRuleDialog(
            defaultDate = state.selectedDate,
            onDismiss = { showOverrideDialog = false },
            onSave = { date, start, end, eff, lbl ->
                viewModel.saveOverrideRule(date, start, end, eff, lbl)
                showOverrideDialog = false
            },
        )
    }

    if (showVacationDialog) {
        VacationRangeDialog(
            onDismiss = { showVacationDialog = false },
            onSave = { name, start, end ->
                viewModel.addVacationRange(name, start, end)
                showVacationDialog = false
            },
        )
    }

    editingInboxItem?.let { target ->
        EditInboxItemDialog(
            item = target,
            onDismiss = { editingInboxItem = null },
            onConfirm = { title, date, start, end, slotStatus, loc ->
                viewModel.acceptInboxItem(target, title, date, start, end, slotStatus, loc)
                editingInboxItem = null
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OverviewTab(
    state: FreeSlotUiState,
    onSelectDate: (LocalDate) -> Unit,
    onToggleSanitized: (Boolean) -> Unit,
    onQuickOverride: (Int, OverrideEffect, String) -> Unit,
    onOverrideCalendarItem: (LocalDayItem, OverrideEffect) -> Unit,
    onIgnoreCalendarItem: (LocalDayItem) -> Unit,
    onDeleteOverride: (Long) -> Unit,
    onSyncNow: () -> Unit,
    onGoToSyncTab: () -> Unit,
    onGoToCalendarsTab: () -> Unit,
) {
    val today = remember { LocalDate.now() }
    val windowDays = remember(state.settings.windowDays) {
        (0 until state.settings.windowDays).map { today.plusDays(it.toLong()) }
    }
    val blocksByDate = remember(state.payload) {
        state.payload?.blocks?.groupBy { it.date }.orEmpty()
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // 1. Live Status Hero Card
        item(key = "hero_live") {
            val accent = when (state.liveStatus.state) {
                LiveState.FREE -> FreeSlotColors.Emerald
                LiveState.BUSY -> FreeSlotColors.Rose
                LiveState.TENTATIVE -> FreeSlotColors.Amber
                LiveState.REST -> FreeSlotColors.Slate
            }
            Card(
                shape = RoundedCornerShape(24.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
            ) {
                Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(accent.copy(alpha = 0.14f)),
                                contentAlignment = Alignment.Center,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(12.dp)
                                        .clip(CircleShape)
                                        .background(accent)
                                )
                            }
                            Column {
                                Text(
                                    text = state.liveStatus.headline,
                                    style = MaterialTheme.typography.titleLarge,
                                    fontWeight = FontWeight.Bold,
                                )
                                Text(
                                    text = state.liveStatus.subtitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val syncText = when {
                            !state.settings.isBound -> "尚未绑定同步服务端"
                            state.settings.lastSyncError.isNotBlank() -> "上次失败：${state.settings.lastSyncError}"
                            state.settings.lastSyncedAtMs > 0L -> {
                                val t = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())
                                    .format(Date(state.settings.lastSyncedAtMs))
                                "已同步 ${state.settings.lastSyncedBlockCount} 段 · $t"
                            }
                            else -> "已绑定，等待首次同步"
                        }
                        Text(
                            text = syncText,
                            style = MaterialTheme.typography.labelMedium,
                            color = if (state.settings.lastSyncError.isNotBlank()) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(Modifier.width(8.dp))
                        if (state.settings.isBound) {
                            FilledTonalButton(
                                onClick = onSyncNow,
                                enabled = !state.isSyncing,
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                            ) {
                                Text(if (state.isSyncing) "同步中…" else "立即同步")
                            }
                        } else {
                            Button(
                                onClick = onGoToSyncTab,
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                            ) {
                                Text("去扫码绑定")
                            }
                        }
                    }
                }
            }
        }

        // 2. Onboarding banner if calendar permission not granted
        if (!state.hasCalendarPermission) {
            item(key = "perm_banner") {
                Card(
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("开启系统日历自动读取", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "仅在本地计算忙闲时段，日历标题与详情绝不离开手机",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f),
                            )
                        }
                        TextButton(onClick = onGoToCalendarsTab) { Text("去开启") }
                    }
                }
            }
        }

        // 3. Quick Override Pills
        item(key = "quick_pills") {
            Card(
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("此刻一键临时覆盖（立刻同步）", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        QuickPill("忙 1h", FreeSlotColors.Rose) {
                            onQuickOverride(60, OverrideEffect.FORCE_BUSY, "临时忙碌 1 小时")
                        }
                        QuickPill("忙 2h", FreeSlotColors.Rose) {
                            onQuickOverride(120, OverrideEffect.FORCE_BUSY, "临时忙碌 2 小时")
                        }
                        QuickPill("轻忙 1h", FreeSlotColors.Amber) {
                            onQuickOverride(60, OverrideEffect.FORCE_TENTATIVE, "临时轻忙 1 小时")
                        }
                        QuickPill("闲 1h", FreeSlotColors.Emerald) {
                            onQuickOverride(60, OverrideEffect.FORCE_FREE, "临时空闲 1 小时")
                        }
                        QuickPill("闲 2h", FreeSlotColors.Emerald) {
                            onQuickOverride(120, OverrideEffect.FORCE_FREE, "临时空闲 2 小时")
                        }
                    }
                }
            }
        }

        // 4. 14-day Date Picker Strip + Mode Toggle
        item(key = "day_strip") {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(windowDays, key = { "day_${it}" }) { d ->
                        val dateStr = d.format(DateTimeFormatter.ISO_LOCAL_DATE)
                        val isSel = d == state.selectedDate
                        val isToday = d == today
                        val dayBlocks = blocksByDate[dateStr].orEmpty()
                        val hasBusy = dayBlocks.any { it.status == SlotStatus.BUSY.wireValue }
                        val hasTent = dayBlocks.any { it.status == SlotStatus.TENTATIVE.wireValue }
                        val bg = if (isSel) MaterialTheme.colorScheme.onBackground else MaterialTheme.colorScheme.surface
                        val fg = if (isSel) MaterialTheme.colorScheme.background else MaterialTheme.colorScheme.onSurface

                        Column(
                            modifier = Modifier
                                .clip(RoundedCornerShape(16.dp))
                                .background(bg)
                                .clickable { onSelectDate(d) }
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Text(
                                text = if (isToday) "今天" else DOW_CN[d.dayOfWeek.value - 1],
                                style = MaterialTheme.typography.labelSmall,
                                color = fg.copy(alpha = 0.72f),
                            )
                            Text(
                                text = "${d.monthValue}/${d.dayOfMonth}",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = fg,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                                if (hasBusy) Box(Modifier.size(5.dp).clip(CircleShape).background(FreeSlotColors.Rose))
                                if (hasTent) Box(Modifier.size(5.dp).clip(CircleShape).background(FreeSlotColors.Amber))
                                if (!hasBusy && !hasTent) Box(Modifier.size(5.dp).clip(CircleShape).background(FreeSlotColors.Emerald))
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = !state.showSanitizedPreview,
                            onClick = { onToggleSanitized(false) },
                            label = { Text("本地完整视图") },
                        )
                        FilterChip(
                            selected = state.showSanitizedPreview,
                            onClick = { onToggleSanitized(true) },
                            leadingIcon = { Icon(Icons.Rounded.Shield, contentDescription = null, modifier = Modifier.size(16.dp)) },
                            label = { Text("脱敏上传预览") },
                        )
                    }
                    Text(
                        text = state.selectedDate.format(DateTimeFormatter.ISO_LOCAL_DATE),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        // 5. Day items (Local detail OR Sanitized preview)
        if (!state.showSanitizedPreview) {
            if (state.skippedHolidayCourseCount > 0 && !state.selectedDateHolidayName.isNullOrBlank()) {
                item(key = "holiday_course_skipped_notice") {
                    Surface(
                        onClick = onGoToCalendarsTab,
                        color = FreeSlotColors.Emerald.copy(alpha = 0.12f),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = "当天为「${state.selectedDateHolidayName}」假期，已自动跳过 ${state.skippedHolidayCourseCount} 条课程表日程（其他普通日程照常同步）",
                            style = MaterialTheme.typography.bodySmall,
                            color = FreeSlotColors.EmeraldDark,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(12.dp),
                        )
                    }
                }
            }
            if (state.filteredLongEventCount > 0) {
                item(key = "long_filtered_notice") {
                    Surface(
                        onClick = onGoToCalendarsTab,
                        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.65f),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = "已自动忽略 ${state.filteredLongEventCount} 条持续 ≥${state.settings.maxEventDurationHours} 小时的跨天背景日程（点击前往「日历源」可调整阈值）",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.padding(12.dp),
                        )
                    }
                }
            }
            if (state.localDayItems.isEmpty()) {
                item(key = "local_empty") {
                    EmptyCard("当天暂无日程安排", "活跃时段内网页端将显示为空闲。")
                }
            } else {
                items(state.localDayItems, key = { "local_${it.uniqueKey}" }) { item ->
                    LocalDayItemCard(
                        item = item,
                        onMarkFree = { onOverrideCalendarItem(item, OverrideEffect.FORCE_FREE) },
                        onMarkTentative = { onOverrideCalendarItem(item, OverrideEffect.FORCE_TENTATIVE) },
                        onIgnoreForever = { onIgnoreCalendarItem(item) },
                        onDeleteOverride = { onDeleteOverride(item.sourceId) },
                    )
                }
            }
        } else {
            item(key = "san_notice") {
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.65f),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = "以下为当天实际上传到服务器的全部脱敏时间块：零标题、零地点、零备注，重叠已合并。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(12.dp),
                    )
                }
            }
            if (state.sanitizedDayBlocks.isEmpty()) {
                item(key = "san_empty") {
                    EmptyCard("当天无忙碌/轻忙块", "上传数据为空列表，网页端在活跃时段内展示为全天空闲。")
                }
            } else {
                items(state.sanitizedDayBlocks, key = { "san_${it.date}_${it.start}_${it.end}_${it.status}" }) { blk ->
                    SanitizedBlockCard(blk)
                }
            }
        }
    }
}

@Composable
private fun QuickPill(text: String, color: Color, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(999.dp),
        color = color.copy(alpha = 0.11f),
        modifier = Modifier.border(1.dp, color.copy(alpha = 0.28f), RoundedCornerShape(999.dp)),
    ) {
        Text(
            text = text,
            color = color,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 13.dp, vertical = 7.dp),
        )
    }
}

@Composable
private fun LocalDayItemCard(
    item: LocalDayItem,
    onMarkFree: () -> Unit,
    onMarkTentative: () -> Unit,
    onIgnoreForever: () -> Unit,
    onDeleteOverride: () -> Unit,
) {
    val accent = when {
        item.isForcedFree -> FreeSlotColors.Emerald
        item.isTentative -> FreeSlotColors.Amber
        else -> FreeSlotColors.Rose
    }
    Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.size(8.dp).clip(CircleShape).background(accent))
                    Text(
                        text = "${ScheduleSanitizerEngine.formatMinutes(item.startMin)}–${ScheduleSanitizerEngine.formatMinutes(item.endMin)}",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                    )
                }
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = accent.copy(alpha = 0.12f),
                ) {
                    Text(
                        text = item.statusLabel,
                        color = accent,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp),
                    )
                }
            }
            Text(text = item.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = item.subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (item.sourceType == LocalSourceType.OVERRIDE) {
                        TextButton(onClick = onDeleteOverride, contentPadding = PaddingValues(horizontal = 8.dp)) {
                            Text("撤销覆盖", color = MaterialTheme.colorScheme.error)
                        }
                    } else {
                        TextButton(onClick = onMarkFree, contentPadding = PaddingValues(horizontal = 8.dp)) {
                            Text("改空闲", color = FreeSlotColors.EmeraldDark)
                        }
                        if (item.isBusy) {
                            TextButton(onClick = onMarkTentative, contentPadding = PaddingValues(horizontal = 8.dp)) {
                                Text("改轻忙", color = FreeSlotColors.AmberDark)
                            }
                        }
                        if (item.sourceType == LocalSourceType.CALENDAR && item.sourceId > 0L) {
                            TextButton(onClick = onIgnoreForever, contentPadding = PaddingValues(horizontal = 8.dp)) {
                                Text("屏蔽", color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SanitizedBlockCard(block: SanitizedBlock) {
    val isTent = block.status == SlotStatus.TENTATIVE.wireValue
    val accent = if (isTent) FreeSlotColors.Amber else FreeSlotColors.Rose
    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = accent.copy(alpha = 0.08f)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "${block.start} – ${block.end}",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
            Surface(shape = RoundedCornerShape(999.dp), color = accent.copy(alpha = 0.16f)) {
                Text(
                    text = if (isTent) "轻忙 · 可沟通" else "忙碌",
                    color = accent,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun InboxTab(
    state: FreeSlotUiState,
    onRefresh: () -> Unit,
    onRequestWritePermission: () -> Unit,
    onSelectWriteCalendar: (Long) -> Unit,
    onAcceptDirect: (CloudInboxItemDto) -> Unit,
    onEditThenAccept: (CloudInboxItemDto) -> Unit,
    onDismissItem: (CloudInboxItemDto) -> Unit,
    onRevertItem: (CloudInboxItemDto) -> Unit,
    onGoToSyncTab: () -> Unit,
) {
    val pendingItems = remember(state.cloudInboxItems) {
        state.cloudInboxItems.filter { it.state == "pending" }
    }
    val processedItems = remember(state.cloudInboxItems) {
        state.cloudInboxItems.filter { it.state != "pending" }
    }
    val writableCalendars = remember(state.deviceCalendars) {
        state.deviceCalendars.filter { it.isWritable }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "inbox_hdr") {
            Card(
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("AI 日程收件箱（私密通道）", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                            Text(
                                "来自 macOS 伴侣端提炼的待确认活动与已自动生效日程；确认后同时写入手机系统日历与云端闲忙。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        FilledTonalButton(
                            onClick = onRefresh,
                            enabled = !state.isLoadingInbox && state.settings.isBound,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        ) {
                            Text(if (state.isLoadingInbox) "刷新中…" else "刷新")
                        }
                    }

                    if (!state.settings.isBound) {
                        Button(onClick = onGoToSyncTab, modifier = Modifier.fillMaxWidth()) {
                            Text("请先绑定同步服务端")
                        }
                    } else if (!state.hasCalendarWritePermission) {
                        Surface(
                            color = FreeSlotColors.Amber.copy(alpha = 0.12f),
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = "尚未授予「写入日历」权限，确认后将无法直接写入手机系统日历。",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = FreeSlotColors.AmberDark,
                                    modifier = Modifier.weight(1f),
                                )
                                TextButton(onClick = onRequestWritePermission) { Text("去授权") }
                            }
                        }
                    } else if (writableCalendars.isNotEmpty()) {
                        Text("写入目标系统日历", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            writableCalendars.forEach { cal ->
                                val selected = state.settings.targetWriteCalendarId == cal.id
                                FilterChip(
                                    selected = selected,
                                    onClick = { onSelectWriteCalendar(cal.id) },
                                    label = { Text(cal.displayName) },
                                )
                            }
                        }
                    }
                }
            }
        }

        item(key = "inbox_pending_title") {
            Text(
                text = "待你决定（${pendingItems.size}）",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
        }

        if (pendingItems.isEmpty()) {
            item(key = "inbox_pending_empty") {
                EmptyCard("暂无待确认活动", "macOS 伴侣端遇到不确定是否参加的活动通知时，会自动推送到这里等待你确认。")
            }
        } else {
            items(pendingItems, key = { "inb_p_${it.id}" }) { item ->
                InboxItemCard(
                    item = item,
                    isPending = true,
                    onAcceptDirect = { onAcceptDirect(item) },
                    onEditThenAccept = { onEditThenAccept(item) },
                    onDismiss = { onDismissItem(item) },
                    onRevert = { onRevertItem(item) },
                )
            }
        }

        if (processedItems.isNotEmpty()) {
            item(key = "inbox_hist_title") {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "已自动生效与近期记录（${processedItems.size}）",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )
            }
            items(processedItems.take(30), key = { "inb_h_${it.id}" }) { item ->
                InboxItemCard(
                    item = item,
                    isPending = false,
                    onAcceptDirect = { onAcceptDirect(item) },
                    onEditThenAccept = { onEditThenAccept(item) },
                    onDismiss = { onDismissItem(item) },
                    onRevert = { onRevertItem(item) },
                )
            }
        }
    }
}

@Composable
private fun InboxItemCard(
    item: CloudInboxItemDto,
    isPending: Boolean,
    onAcceptDirect: () -> Unit,
    onEditThenAccept: () -> Unit,
    onDismiss: () -> Unit,
    onRevert: () -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val statusText = when (item.state) {
        "pending" -> "待确认"
        "auto_confirmed" -> if (item.phoneSynced) "自动生效 · 已入日历" else "自动生效 · 待入日历"
        "accepted" -> if (item.phoneSynced) "已添加 · 已入日历" else "已添加"
        "dismissed" -> "已忽略"
        "reverted" -> "已撤销"
        else -> item.state
    }
    val accent = when (item.state) {
        "pending" -> FreeSlotColors.Amber
        "auto_confirmed", "accepted" -> FreeSlotColors.Emerald
        else -> FreeSlotColors.Slate
    }

    Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "${item.date}  ${item.start}–${item.end}",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = FreeSlotColors.Indigo,
                )
                Surface(shape = RoundedCornerShape(999.dp), color = accent.copy(alpha = 0.14f)) {
                    Text(
                        text = statusText,
                        color = accent,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp),
                    )
                }
            }

            Text(item.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)

            val metaParts = buildList {
                add(if (item.slotStatus == SlotStatus.TENTATIVE.wireValue) "轻忙" else "忙碌")
                if (item.location.isNotBlank()) add(item.location)
                if (item.sourceSender.isNotBlank()) add("来自：${item.sourceSender}")
            }
            Text(
                text = metaParts.joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (item.decisionReason.isNotBlank()) {
                Text(
                    text = "AI 说明：${item.decisionReason}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (item.sourceExcerpt.isNotBlank()) {
                Text(
                    text = if (expanded) "原文：${item.sourceExcerpt}" else "原文：${item.sourceExcerpt.take(64)}${if (item.sourceExcerpt.length > 64) "…" else ""}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.85f),
                    modifier = Modifier.clickable { expanded = !expanded },
                )
            }

            if (isPending) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(
                        onClick = onAcceptDirect,
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                    ) {
                        Text("确认添加")
                    }
                    FilledTonalButton(
                        onClick = onEditThenAccept,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    ) {
                        Text("编辑")
                    }
                    OutlinedButton(
                        onClick = onDismiss,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    ) {
                        Text("忽略")
                    }
                }
            } else if (item.state == "auto_confirmed" || item.state == "accepted") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    TextButton(onClick = onRevert) {
                        Text("撤销（同步删日历与云端）", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
    }
}

@Composable
private fun ManageTab(
    state: FreeSlotUiState,
    onAddManual: () -> Unit,
    onEditManual: (ManualEventEntity) -> Unit,
    onToggleManual: (Long, Boolean) -> Unit,
    onDeleteManual: (Long) -> Unit,
    onAddOverride: () -> Unit,
    onDeleteOverride: (Long) -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "hdr_manual") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column {
                    Text("手动日程（单次 / 每周重复）", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text("与系统日历合并计算，标题仅本地可见", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                FilledTonalButton(onClick = onAddManual) {
                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("添加")
                }
            }
        }

        if (state.manualEvents.isEmpty()) {
            item(key = "man_empty") {
                EmptyCard("暂无手动日程", "可添加固定作息、每周重复安排或单次行程。")
            }
        } else {
            items(state.manualEvents, key = { "man_${it.id}" }) { ev ->
                val isTent = ev.status == SlotStatus.TENTATIVE.name
                val scheduleDesc = if (!ev.date.isNullOrBlank()) {
                    ev.date
                } else {
                    val days = (0..6).filter { (ev.repeatDaysMask and (1 shl it)) != 0 }.joinToString("·") { DOW_CN[it].removePrefix("周") }
                    "每周 $days"
                }
                Card(
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(ev.title, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyLarge)
                                Text(
                                    text = if (isTent) "轻忙" else "忙碌",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (isTent) FreeSlotColors.AmberDark else FreeSlotColors.RoseDark,
                                )
                            }
                            Text(
                                text = "$scheduleDesc · ${ScheduleSanitizerEngine.formatMinutes(ev.startMin)}–${ScheduleSanitizerEngine.formatMinutes(ev.endMin)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(checked = ev.enabled, onCheckedChange = { onToggleManual(ev.id, it) })
                        IconButton(onClick = { onEditManual(ev) }) {
                            Icon(Icons.Rounded.Edit, contentDescription = "编辑")
                        }
                        IconButton(onClick = { onDeleteManual(ev.id) }) {
                            Icon(Icons.Rounded.Delete, contentDescription = "删除", tint = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
        }

        item(key = "hdr_override") {
            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column {
                    Text("强制覆盖规则（最高优先级）", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text("用于把已有日历时段改空闲，或临时覆盖为忙碌", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                FilledTonalButton(onClick = onAddOverride) {
                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("新增")
                }
            }
        }

        if (state.overrideRules.isEmpty()) {
            item(key = "ov_empty") {
                EmptyCard("暂无生效中的覆盖规则", "在「概览」点单条日历日程或快捷按钮也会出现在这里。")
            }
        } else {
            items(state.overrideRules, key = { "ov_${it.id}" }) { ov ->
                val eff = runCatching { OverrideEffect.valueOf(ov.effect) }.getOrDefault(OverrideEffect.FORCE_BUSY)
                val accent = when (eff) {
                    OverrideEffect.FORCE_FREE -> FreeSlotColors.Emerald
                    OverrideEffect.FORCE_TENTATIVE -> FreeSlotColors.Amber
                    OverrideEffect.FORCE_BUSY -> FreeSlotColors.Rose
                }
                Card(
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(eff.labelCn, color = accent, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelMedium)
                                Text(ov.label, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Text(
                                text = "${ov.date} · ${ScheduleSanitizerEngine.formatMinutes(ov.startMin)}–${ScheduleSanitizerEngine.formatMinutes(ov.endMin)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        IconButton(onClick = { onDeleteOverride(ov.id) }) {
                            Icon(Icons.Rounded.Delete, contentDescription = "删除覆盖", tint = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CalendarsTab(
    state: FreeSlotUiState,
    onRequestPermission: () -> Unit,
    onRefreshCalendars: () -> Unit,
    onToggleCalendar: (Long) -> Unit,
    onToggleCourseCalendar: (Long) -> Unit,
    onUpdateCourseHolidayRules: (Boolean, Boolean) -> Unit,
    onAddVacationRange: () -> Unit,
    onToggleVacationRange: (String, Boolean) -> Unit,
    onDeleteVacationRange: (String) -> Unit,
    onUpdateFilters: (Int, Int, Int, Boolean, Boolean, Int, Boolean, Boolean) -> Unit,
    onUnignoreEvent: (Long) -> Unit,
) {
    val s = state.settings
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item(key = "cal_perm") {
            Card(
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("系统日历数据源", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        if (state.hasCalendarPermission) {
                            TextButton(onClick = onRefreshCalendars) { Text("刷新列表") }
                        }
                    }
                    if (!state.hasCalendarPermission) {
                        Text(
                            "需要读取日历权限（READ_CALENDAR）以自动展开系统日历中的重复日程；应用仅在本地提取时间段，绝不上传日历标题或备注。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Button(onClick = onRequestPermission, modifier = Modifier.fillMaxWidth()) {
                            Text("授予日历读取权限")
                        }
                    } else if (state.deviceCalendars.isEmpty()) {
                        Text(
                            "未检测到可见系统日历账户，您仍可使用「手动/覆盖」维护日程。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        Text(
                            "勾选要纳入闲忙计算的日历（建议不勾选节假日与生日日历）：",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        if (state.hasCalendarPermission && state.deviceCalendars.isNotEmpty()) {
            items(state.deviceCalendars, key = { "cal_${it.id}" }) { cal ->
                val checked = cal.id in s.selectedCalendarIds
                val isCourse = cal.id in s.courseCalendarIds
                Card(
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    modifier = Modifier.clickable { onToggleCalendar(cal.id) },
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(12.dp)
                                    .clip(CircleShape)
                                    .background(Color(cal.color or 0xFF000000.toInt())),
                            )
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(cal.displayName, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyMedium)
                                if (cal.accountName.isNotBlank()) {
                                    Text(cal.accountName, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                            Checkbox(checked = checked, onCheckedChange = { onToggleCalendar(cal.id) })
                        }
                        if (checked) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = if (isCourse) "节假日与寒暑假自动跳过此日历" else "普通日程（节假日照常执行）",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (isCourse) FreeSlotColors.Indigo else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                FilterChip(
                                    selected = isCourse,
                                    onClick = { onToggleCourseCalendar(cal.id) },
                                    label = { Text(if (isCourse) "课程表 · 假期跳过" else "标为课程表") },
                                )
                            }
                        }
                    }
                }
            }
        }

        item(key = "course_holiday_card") {
            Card(
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("课程表节假日与寒暑假跳过", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                            Text(
                                "仅对上方标为「课程表」的日历生效，普通日历与手动日程照常执行",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    FilterSwitchRow("课程表自动跳过节假日与假期", s.skipHolidaysForCourses) {
                        onUpdateCourseHolidayRules(it, s.skipStatutoryHolidays)
                    }

                    if (s.skipHolidaysForCourses) {
                        FilterSwitchRow("自动跳过法定节假日（内置 2026–2027 放假表 + 系统节假日）", s.skipStatutoryHolidays) {
                            onUpdateCourseHolidayRules(true, it)
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("寒暑假 / 自定义停课区间", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                            FilledTonalButton(
                                onClick = onAddVacationRange,
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            ) {
                                Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("添加假期")
                            }
                        }

                        if (s.vacationRanges.isEmpty()) {
                            Surface(
                                color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.5f),
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    text = "尚未配置寒暑假区间。点击上方「添加假期」填入寒假、暑假或考试周起止日期，区间内课程表将自动停课跳过，其他日程不受影响。",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.padding(11.dp),
                                )
                            }
                        } else {
                            s.vacationRanges.forEach { vr ->
                                val days = com.freeslot.app.engine.HolidayCalendarEngine.expandRange(vr.startDate, vr.endDate).size
                                Surface(
                                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                                    shape = RoundedCornerShape(14.dp),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 12.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(vr.name, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyMedium)
                                            Text(
                                                text = "${vr.startDate} ~ ${vr.endDate}（共 ${days} 天）",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                        Switch(
                                            checked = vr.enabled,
                                            onCheckedChange = { onToggleVacationRange(vr.id, it) },
                                        )
                                        IconButton(onClick = { onDeleteVacationRange(vr.id) }) {
                                            Icon(Icons.Rounded.Delete, contentDescription = "删除假期", tint = MaterialTheme.colorScheme.error)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        item(key = "cal_filters") {
            Card(
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Rounded.Tune, contentDescription = null, modifier = Modifier.size(18.dp))
                        Text("过滤规则与活跃时段", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    }

                    FilterSwitchRow("忽略全天日程（防节假日/生日占满整天）", s.ignoreAllDay) {
                        onUpdateFilters(s.windowDays, s.activeStartMin, s.activeEndMin, it, s.ignoreLongEvents, s.maxEventDurationHours, s.ignoreFreeEvents, s.ignoreDeclined)
                    }
                    FilterSwitchRow("忽略跨天/超长背景日程（防多日目标占满整天）", s.ignoreLongEvents) {
                        onUpdateFilters(s.windowDays, s.activeStartMin, s.activeEndMin, s.ignoreAllDay, it, s.maxEventDurationHours, s.ignoreFreeEvents, s.ignoreDeclined)
                    }
                    if (s.ignoreLongEvents) {
                        Text(
                            text = "单条日程持续达到以下时长时自动忽略" +
                                if (state.filteredLongEventCount > 0) "（当前已过滤 ${state.filteredLongEventCount} 条）" else "",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(12, 18, 24, 48).forEach { hrs ->
                                FilterChip(
                                    selected = s.maxEventDurationHours == hrs,
                                    onClick = {
                                        onUpdateFilters(s.windowDays, s.activeStartMin, s.activeEndMin, s.ignoreAllDay, true, hrs, s.ignoreFreeEvents, s.ignoreDeclined)
                                    },
                                    label = { Text("≥${hrs}h") },
                                )
                            }
                        }
                    }
                    FilterSwitchRow("忽略系统日历中标为「空闲」的事件", s.ignoreFreeEvents) {
                        onUpdateFilters(s.windowDays, s.activeStartMin, s.activeEndMin, s.ignoreAllDay, s.ignoreLongEvents, s.maxEventDurationHours, it, s.ignoreDeclined)
                    }
                    FilterSwitchRow("忽略我已拒绝的日程邀请", s.ignoreDeclined) {
                        onUpdateFilters(s.windowDays, s.activeStartMin, s.activeEndMin, s.ignoreAllDay, s.ignoreLongEvents, s.maxEventDurationHours, s.ignoreFreeEvents, it)
                    }

                    Text("同步未来天数", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(7, 14, 30).forEach { d ->
                            FilterChip(
                                selected = s.windowDays == d,
                                onClick = {
                                    onUpdateFilters(d, s.activeStartMin, s.activeEndMin, s.ignoreAllDay, s.ignoreLongEvents, s.maxEventDurationHours, s.ignoreFreeEvents, s.ignoreDeclined)
                                },
                                label = { Text("${d} 天") },
                            )
                        }
                    }

                    Text("每日活跃时段（时段外在网页显示为「休息中」）", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                    TimeStepperRow(
                        label = "活跃开始",
                        minutes = s.activeStartMin,
                        minBound = 0,
                        maxBound = (s.activeEndMin - 60).coerceAtLeast(0),
                        step = 30,
                        onChange = {
                            onUpdateFilters(s.windowDays, it, s.activeEndMin, s.ignoreAllDay, s.ignoreLongEvents, s.maxEventDurationHours, s.ignoreFreeEvents, s.ignoreDeclined)
                        },
                    )
                    TimeStepperRow(
                        label = "活跃结束",
                        minutes = s.activeEndMin,
                        minBound = (s.activeStartMin + 60).coerceAtMost(1440),
                        maxBound = 1440,
                        step = 30,
                        onChange = {
                            onUpdateFilters(s.windowDays, s.activeStartMin, it, s.ignoreAllDay, s.ignoreLongEvents, s.maxEventDurationHours, s.ignoreFreeEvents, s.ignoreDeclined)
                        },
                    )
                }
            }
        }

        if (s.ignoredEventLabels.isNotEmpty()) {
            item(key = "ignored_events_card") {
                Card(
                    shape = RoundedCornerShape(20.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("已屏蔽的系统日程", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Text(
                            "以下日程不会计入忙闲统计，点击右侧可随时恢复：",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        s.ignoredEventLabels.entries.forEach { (evId, title) ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = title,
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                TextButton(onClick = { onUnignoreEvent(evId) }) {
                                    Text("恢复")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FilterSwitchRow(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun SyncTab(
    state: FreeSlotUiState,
    onScanQr: () -> Unit,
    onParseBindUri: (String) -> Unit,
    onSaveConnection: (String, String, String) -> Unit,
    onTestConnection: (String, String) -> Unit,
    onSyncNow: () -> Unit,
    onUpdateAutoSync: (Boolean, Int) -> Unit,
    onUpdateForegroundGuardian: (Boolean, Int) -> Unit,
    onUpdateExcludeFromRecents: (Boolean) -> Unit,
    onRearmSchedule: () -> Unit,
    onRefreshKeepAlive: () -> Unit,
    onCopyFeedback: (String) -> Unit,
) {
    val context = LocalContext.current
    val s = state.settings
    var endpoint by remember(s.syncEndpoint) { mutableStateOf(s.syncEndpoint) }
    var token by remember(s.syncToken) { mutableStateOf(s.syncToken) }
    var pageUrl by remember(s.previewPageUrl) { mutableStateOf(s.previewPageUrl) }
    var showToken by remember { mutableStateOf(false) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item(key = "sync_bind") {
            Card(
                shape = RoundedCornerShape(22.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("服务端连接绑定", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text(
                        "在你的网页后台打开「日程同步」扫码，或复制绑定口令一键填入。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(
                            onClick = onScanQr,
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Rounded.QrCodeScanner, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("扫码绑定")
                        }
                        OutlinedButton(
                            onClick = {
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                val clip = cm.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                                onParseBindUri(clip)
                            },
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("粘贴绑定口令")
                        }
                    }

                    OutlinedTextField(
                        value = endpoint,
                        onValueChange = { endpoint = it },
                        label = { Text("同步接口地址（Sync Endpoint）") },
                        placeholder = { Text("https://example.com/api/schedule/sync") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = token,
                        onValueChange = { token = it },
                        label = { Text("独立同步令牌（Sync Token）") },
                        singleLine = true,
                        visualTransformation = if (showToken) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            IconButton(onClick = { showToken = !showToken }) {
                                Icon(
                                    if (showToken) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                    contentDescription = "切换显示令牌",
                                )
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = pageUrl,
                        onValueChange = { pageUrl = it },
                        label = { Text("公开日程分享页地址（可选）") },
                        placeholder = { Text("https://example.com/schedule/") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(
                            onClick = { onSaveConnection(endpoint, token, pageUrl) },
                            modifier = Modifier.weight(1f),
                        ) { Text("保存配置") }
                        OutlinedButton(
                            onClick = { onTestConnection(endpoint, token) },
                            enabled = !state.isTestingConnection,
                            modifier = Modifier.weight(1f),
                        ) { Text(if (state.isTestingConnection) "测试中…" else "测试连接") }
                    }

                    Button(
                        onClick = {
                            onSaveConnection(endpoint, token, pageUrl)
                            onSyncNow()
                        },
                        enabled = !state.isSyncing && endpoint.isNotBlank() && token.isNotBlank(),
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(containerColor = FreeSlotColors.Indigo),
                    ) {
                        Icon(Icons.Rounded.CloudDone, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(if (state.isSyncing) "正在同步…" else "保存并立即同步")
                    }

                    if (pageUrl.isNotBlank()) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            FilledTonalButton(
                                onClick = {
                                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                    cm.setPrimaryClip(ClipData.newPlainText("schedule_url", pageUrl))
                                    onCopyFeedback("已复制日程分享链接")
                                },
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("复制分享链接")
                            }
                            FilledTonalButton(
                                onClick = {
                                    runCatching {
                                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(pageUrl)))
                                    }
                                },
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(Icons.Rounded.OpenInBrowser, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("打开网页")
                            }
                        }
                    }
                }
            }
        }

        item(key = "sync_auto") {
            Card(
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    FilterSwitchRow("低耗电自动同步（日历变更触发 + 定时兜底）", s.autoSyncEnabled) {
                        onUpdateAutoSync(it, s.syncIntervalMinutes)
                    }
                    if (s.autoSyncEnabled) {
                        Text("定时兜底间隔", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(15, 30, 60).forEach { mins ->
                                FilterChip(
                                    selected = s.syncIntervalMinutes == mins,
                                    onClick = { onUpdateAutoSync(true, mins) },
                                    label = { Text("${mins} 分钟") },
                                )
                            }
                        }
                    }
                }
            }
        }

        item(key = "sync_keep_alive") {
            val ka = state.keepAliveStatus
            val guardExpected = s.isBound && s.autoSyncEnabled && s.foregroundGuardianEnabled
            val guardHealthy = !guardExpected || ka.guardianServiceRunning
            val ready = ka.allHealthy && guardHealthy && s.isBound && s.autoSyncEnabled
            val badgeColor = if (ready) FreeSlotColors.Emerald else FreeSlotColors.Amber
            val hbText = if (ka.lastHeartbeatMs > 0L) {
                SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(ka.lastHeartbeatMs))
            } else {
                ""
            }
            Card(
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(Icons.Rounded.BatteryChargingFull, contentDescription = null, modifier = Modifier.size(19.dp))
                            Text("后台防杀与保活自检", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        }
                        Surface(shape = RoundedCornerShape(999.dp), color = badgeColor.copy(alpha = 0.14f)) {
                            Text(
                                text = if (ready) "守护运行中" else "建议优化",
                                color = badgeColor,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp),
                            )
                        }
                    }

                    Text(
                        text = "开启轻量静默前台守护后，进程优先级将提升以防止系统误杀，并绕过系统后台调度延迟，每数分钟仅用百字节心跳检查云端新日程与本地日历变动。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    FilterSwitchRow("常驻防杀守护（静默低耗电 + 收件箱快检）", s.foregroundGuardianEnabled) {
                        onUpdateForegroundGuardian(it, s.inboxPollMinutes)
                    }
                    if (s.foregroundGuardianEnabled) {
                        Text("云端收件箱快检间隔", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(2, 3, 5, 10).forEach { mins ->
                                FilterChip(
                                    selected = s.inboxPollMinutes == mins,
                                    onClick = { onUpdateForegroundGuardian(true, mins) },
                                    label = { Text("${mins} 分钟") },
                                )
                            }
                        }
                    }
                    FilterSwitchRow("隐藏最近任务卡片（防止误划卡强停）", s.excludeFromRecents) {
                        onUpdateExcludeFromRecents(it)
                    }

                    KeepAliveCheckRow(
                        title = "常驻防杀守护服务",
                        passed = ka.guardianServiceRunning || !s.foregroundGuardianEnabled,
                        statusText = when {
                            !s.isBound -> "待绑定服务端"
                            !s.autoSyncEnabled -> "自动同步已关闭"
                            !s.foregroundGuardianEnabled -> "已手动关闭"
                            ka.guardianServiceRunning && hbText.isNotBlank() -> "运行中 · 上次快检 $hbText"
                            ka.guardianServiceRunning -> "运行中"
                            else -> "未启动"
                        },
                    )
                    KeepAliveCheckRow(
                        title = "电池优化白名单",
                        passed = ka.batteryOptimizationIgnored,
                        statusText = if (ka.batteryOptimizationIgnored) "已无限制" else "受省电限制",
                    )
                    KeepAliveCheckRow(
                        title = "后台网络访问",
                        passed = ka.backgroundDataAllowed,
                        statusText = if (ka.backgroundDataAllowed) "已允许" else "流量节省受限",
                    )
                    val schedOk = ka.schedulerActive && s.isBound && s.autoSyncEnabled
                    val schedText = when {
                        !s.isBound -> "待绑定服务端"
                        !s.autoSyncEnabled -> "自动同步已关闭"
                        ka.calendarObserverActive && ka.periodicWorkActive -> "日历监听 + 定时兜底"
                        ka.schedulerActive -> "系统队列运行中"
                        else -> "未挂起"
                    }
                    KeepAliveCheckRow(
                        title = "系统后台调度兜底",
                        passed = schedOk,
                        statusText = schedText,
                    )

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        if (!ka.batteryOptimizationIgnored) {
                            Button(
                                onClick = {
                                    val launched = KeepAliveHelper.openBatteryOptimizationSettings(context)
                                    if (!launched) onCopyFeedback("无法自动打开设置，请手动在系统电池设置中设为无限制")
                                },
                                modifier = Modifier.weight(1f),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                            ) {
                                Text("一键关闭电池优化")
                            }
                        } else {
                            FilledTonalButton(
                                onClick = {
                                    KeepAliveHelper.openBatteryOptimizationSettings(context)
                                },
                                modifier = Modifier.weight(1f),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                            ) {
                                Text("查看电池设置")
                            }
                        }
                        OutlinedButton(
                            onClick = {
                                val launched = KeepAliveHelper.openAppDetailsSettings(context)
                                if (!launched) onCopyFeedback("请在系统设置 → 应用管理中允许本应用自启动与后台活动")
                            },
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        ) {
                            Icon(Icons.Rounded.SettingsApplications, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("启动管理 / 详情")
                        }
                    }

                    if (!ka.backgroundDataAllowed || ((!schedOk || !guardHealthy) && s.isBound)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            if (!ka.backgroundDataAllowed) {
                                OutlinedButton(
                                    onClick = { KeepAliveHelper.openBackgroundDataSettings(context) },
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text("放行后台流量")
                                }
                            }
                            if ((!schedOk || !guardHealthy) && s.isBound) {
                                FilledTonalButton(
                                    onClick = onRearmSchedule,
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text("重新拉起守护")
                                }
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "提示：在系统应用启动管理中改为手动管理并全开「自启动 / 关联启动 / 后台活动」，可避免划卡或待机后被回收",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = onRefreshKeepAlive, contentPadding = PaddingValues(horizontal = 8.dp)) {
                            Text("重新检测")
                        }
                    }
                }
            }
        }

        item(key = "hist_hdr") {
            Text("近期同步记录", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        }
        if (state.syncHistory.isEmpty()) {
            item(key = "hist_empty") {
                EmptyCard("暂无同步记录", "完成首次同步后将在此展示记录与耗时状态。")
            }
        } else {
            items(state.syncHistory, key = { "hist_${it.id}" }) { h ->
                val timeStr = SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault()).format(Date(h.timestampMs))
                Card(
                    shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "${h.triggerSource} · ${h.message}",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                                color = if (h.success) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error,
                            )
                            Text(timeStr, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (h.success) {
                            Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = FreeSlotColors.Emerald, modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun KeepAliveCheckRow(title: String, passed: Boolean, statusText: String) {
    val accent = if (passed) FreeSlotColors.Emerald else FreeSlotColors.AmberDark
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(accent.copy(alpha = 0.08f))
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.weight(1f),
        ) {
            Icon(
                imageVector = if (passed) Icons.Rounded.CheckCircle else Icons.Rounded.WarningAmber,
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(16.dp),
            )
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
        }
        Text(
            text = statusText,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold,
            color = accent,
        )
    }
}

@Composable
private fun EmptyCard(title: String, subtitle: String) {
    Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
