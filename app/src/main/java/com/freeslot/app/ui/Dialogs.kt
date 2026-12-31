package com.freeslot.app.ui

import android.app.DatePickerDialog
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.freeslot.app.data.ManualEventEntity
import com.freeslot.app.engine.CloudInboxItemDto
import com.freeslot.app.engine.OverrideEffect
import com.freeslot.app.engine.ScheduleSanitizerEngine
import com.freeslot.app.engine.SlotStatus
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

private val WEEKDAY_SHORT = listOf("一", "二", "三", "四", "五", "六", "日")

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ManualEventDialog(
    editing: ManualEventEntity?,
    defaultDate: LocalDate,
    onDismiss: () -> Unit,
    onSave: (
        id: Long,
        title: String,
        date: String?,
        repeatMask: Int,
        startMin: Int,
        endMin: Int,
        status: SlotStatus,
    ) -> Unit,
) {
    var title by remember { mutableStateOf(editing?.title ?: "") }
    var isRepeating by remember { mutableStateOf(editing != null && editing.date == null) }
    var dateOffset by remember {
        mutableIntStateOf(
            if (editing?.date != null) {
                runCatching {
                    java.time.temporal.ChronoUnit.DAYS.between(
                        LocalDate.now(),
                        LocalDate.parse(editing.date),
                    ).toInt().coerceIn(0, 29)
                }.getOrDefault(0)
            } else {
                java.time.temporal.ChronoUnit.DAYS.between(LocalDate.now(), defaultDate).toInt().coerceIn(0, 29)
            }
        )
    }
    var repeatMask by remember { mutableIntStateOf(editing?.repeatDaysMask?.takeIf { it != 0 } ?: 0b0011111) }
    var startMin by remember { mutableIntStateOf(editing?.startMin ?: (9 * 60)) }
    var endMin by remember { mutableIntStateOf(editing?.endMin ?: (11 * 60)) }
    var status by remember {
        mutableStateOf(
            if (editing?.status == SlotStatus.TENTATIVE.name) SlotStatus.TENTATIVE else SlotStatus.BUSY
        )
    }

    val chosenDate = LocalDate.now().plusDays(dateOffset.toLong())
    val validTime = endMin > startMin && (!isRepeating || repeatMask != 0)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = if (editing == null) "添加手动日程" else "编辑手动日程",
                fontWeight = FontWeight.Bold,
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("本地备注名称（绝不上传）") },
                    placeholder = { Text("例如：固定自习 / 个人安排") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                Text("对外显示状态", style = MaterialTheme.typography.labelMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = status == SlotStatus.BUSY,
                        onClick = { status = SlotStatus.BUSY },
                        label = { Text("忙碌") },
                    )
                    FilterChip(
                        selected = status == SlotStatus.TENTATIVE,
                        onClick = { status = SlotStatus.TENTATIVE },
                        label = { Text("轻忙 · 可沟通") },
                    )
                }

                Text("重复方式", style = MaterialTheme.typography.labelMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = !isRepeating,
                        onClick = { isRepeating = false },
                        label = { Text("单次日期") },
                    )
                    FilterChip(
                        selected = isRepeating,
                        onClick = { isRepeating = true },
                        label = { Text("每周重复") },
                    )
                }

                if (!isRepeating) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        OutlinedButton(
                            onClick = { if (dateOffset > 0) dateOffset-- },
                            enabled = dateOffset > 0,
                        ) { Text("前一天") }
                        Text(
                            text = chosenDate.format(DateTimeFormatter.ISO_LOCAL_DATE),
                            fontWeight = FontWeight.SemiBold,
                        )
                        OutlinedButton(
                            onClick = { if (dateOffset < 29) dateOffset++ },
                            enabled = dateOffset < 29,
                        ) { Text("后一天") }
                    }
                } else {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        WEEKDAY_SHORT.forEachIndexed { idx, label ->
                            val bit = 1 shl idx
                            val sel = (repeatMask and bit) != 0
                            FilterChip(
                                selected = sel,
                                onClick = { repeatMask = repeatMask xor bit },
                                label = { Text("周$label") },
                            )
                        }
                    }
                }

                TimeStepperRow(
                    label = "开始时间",
                    minutes = startMin,
                    minBound = 0,
                    maxBound = 1410,
                    onChange = {
                        startMin = it
                        if (endMin <= startMin) endMin = (startMin + 30).coerceAtMost(1440)
                    },
                )
                TimeStepperRow(
                    label = "结束时间",
                    minutes = endMin,
                    minBound = (startMin + 15).coerceAtMost(1440),
                    maxBound = 1440,
                    onChange = { endMin = it },
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onSave(
                        editing?.id ?: 0L,
                        title,
                        if (isRepeating) null else chosenDate.format(DateTimeFormatter.ISO_LOCAL_DATE),
                        if (isRepeating) repeatMask else 0,
                        startMin,
                        endMin,
                        status,
                    )
                },
                enabled = validTime,
            ) {
                Text("保存")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

@Composable
fun OverrideRuleDialog(
    defaultDate: LocalDate,
    onDismiss: () -> Unit,
    onSave: (
        date: String,
        startMin: Int,
        endMin: Int,
        effect: OverrideEffect,
        label: String,
    ) -> Unit,
) {
    var dateOffset by remember {
        mutableIntStateOf(
            java.time.temporal.ChronoUnit.DAYS.between(LocalDate.now(), defaultDate).toInt().coerceIn(0, 29)
        )
    }
    var effect by remember { mutableStateOf(OverrideEffect.FORCE_FREE) }
    var startMin by remember { mutableIntStateOf(14 * 60) }
    var endMin by remember { mutableIntStateOf(16 * 60) }
    var label by remember { mutableStateOf("") }
    val chosenDate = LocalDate.now().plusDays(dateOffset.toLong())

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("添加时间段强制覆盖", fontWeight = FontWeight.Bold) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "覆盖规则优先级高于系统日历与手动日程，日历重新同步时不会被冲掉。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OverrideEffect.entries.forEach { eff ->
                        FilterChip(
                            selected = effect == eff,
                            onClick = { effect = eff },
                            label = { Text(eff.labelCn.removePrefix("强制")) },
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    OutlinedButton(
                        onClick = { if (dateOffset > 0) dateOffset-- },
                        enabled = dateOffset > 0,
                    ) { Text("前一天") }
                    Text(
                        text = chosenDate.format(DateTimeFormatter.ISO_LOCAL_DATE),
                        fontWeight = FontWeight.SemiBold,
                    )
                    OutlinedButton(
                        onClick = { if (dateOffset < 29) dateOffset++ },
                        enabled = dateOffset < 29,
                    ) { Text("后一天") }
                }

                TimeStepperRow(
                    label = "开始时间",
                    minutes = startMin,
                    minBound = 0,
                    maxBound = 1410,
                    onChange = {
                        startMin = it
                        if (endMin <= startMin) endMin = (startMin + 30).coerceAtMost(1440)
                    },
                )
                TimeStepperRow(
                    label = "结束时间",
                    minutes = endMin,
                    minBound = (startMin + 15).coerceAtMost(1440),
                    maxBound = 1440,
                    onChange = { endMin = it },
                )

                OutlinedTextField(
                    value = label,
                    onValueChange = { label = it },
                    label = { Text("本地说明（可选，不上传）") },
                    placeholder = { Text("例如：临时取消安排 / 临时加会") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onSave(
                        chosenDate.format(DateTimeFormatter.ISO_LOCAL_DATE),
                        startMin,
                        endMin,
                        effect,
                        label,
                    )
                },
                enabled = endMin > startMin,
            ) { Text("添加覆盖") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun VacationRangeDialog(
    onDismiss: () -> Unit,
    onSave: (name: String, startDate: String, endDate: String) -> Unit,
) {
    val context = LocalContext.current
    val today = remember { LocalDate.now() }
    var name by remember { mutableStateOf("寒假") }
    var startDate by remember { mutableStateOf(today.plusDays(1)) }
    var endDate by remember { mutableStateOf(today.plusDays(35)) }
    val fmt = remember { DateTimeFormatter.ISO_LOCAL_DATE }
    val totalDays = ChronoUnit.DAYS.between(startDate, endDate) + 1
    val valid = !endDate.isBefore(startDate)

    fun pickDate(initial: LocalDate, onPicked: (LocalDate) -> Unit) {
        DatePickerDialog(
            context,
            { _, y, m, d -> onPicked(LocalDate.of(y, m + 1, d)) },
            initial.year,
            initial.monthValue - 1,
            initial.dayOfMonth,
        ).show()
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("添加寒暑假 / 停课区间", fontWeight = FontWeight.Bold) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "区间内将自动跳过标记为「课程表」的日历日程，普通日历与手动日程仍按原计划同步。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    listOf("寒假", "暑假", "考试周", "停课假期").forEach { preset ->
                        FilterChip(
                            selected = name == preset,
                            onClick = { name = preset },
                            label = { Text(preset) },
                        )
                    }
                }

                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("假期名称（仅本地展示）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("开始日期", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                    OutlinedButton(onClick = {
                        pickDate(startDate) { picked ->
                            startDate = picked
                            if (endDate.isBefore(picked)) endDate = picked.plusDays(14)
                        }
                    }) {
                        Text(startDate.format(fmt))
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("结束日期", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                    OutlinedButton(onClick = {
                        pickDate(endDate) { picked -> endDate = picked }
                    }) {
                        Text(endDate.format(fmt))
                    }
                }

                Text(
                    text = if (valid) "共计 $totalDays 天（含首尾两天）" else "结束日期不能早于开始日期",
                    style = MaterialTheme.typography.labelMedium,
                    color = if (valid) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onSave(
                        name.trim().ifBlank { "自定义假期" },
                        startDate.format(fmt),
                        endDate.format(fmt),
                    )
                },
                enabled = valid,
            ) { Text("保存假期") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

@Composable
fun EditInboxItemDialog(
    item: CloudInboxItemDto,
    onDismiss: () -> Unit,
    onConfirm: (
        title: String,
        date: String,
        start: String,
        end: String,
        slotStatus: SlotStatus,
        location: String,
    ) -> Unit,
) {
    val context = LocalContext.current
    val fmt = remember { DateTimeFormatter.ISO_LOCAL_DATE }
    var title by remember { mutableStateOf(item.title) }
    var location by remember { mutableStateOf(item.location) }
    var date by remember {
        mutableStateOf(
            runCatching { LocalDate.parse(item.date, fmt) }.getOrDefault(LocalDate.now())
        )
    }
    var startMin by remember { mutableIntStateOf(ScheduleSanitizerEngine.parseMinutes(item.start, 14 * 60)) }
    var endMin by remember { mutableIntStateOf(ScheduleSanitizerEngine.parseMinutes(item.end, 15 * 60)) }
    var status by remember {
        mutableStateOf(
            if (item.slotStatus == SlotStatus.TENTATIVE.wireValue) SlotStatus.TENTATIVE else SlotStatus.BUSY
        )
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("确认并编辑待添加日程", fontWeight = FontWeight.Bold) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("日程标题（写入手机日历，绝不上传至公网）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = location,
                    onValueChange = { location = it },
                    label = { Text("地点（可选）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("日期", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                    OutlinedButton(onClick = {
                        DatePickerDialog(
                            context,
                            { _, y, m, d -> date = LocalDate.of(y, m + 1, d) },
                            date.year,
                            date.monthValue - 1,
                            date.dayOfMonth,
                        ).show()
                    }) {
                        Text(date.format(fmt))
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = status == SlotStatus.BUSY,
                        onClick = { status = SlotStatus.BUSY },
                        label = { Text("忙碌") },
                    )
                    FilterChip(
                        selected = status == SlotStatus.TENTATIVE,
                        onClick = { status = SlotStatus.TENTATIVE },
                        label = { Text("轻忙 · 可沟通") },
                    )
                }
                TimeStepperRow(
                    label = "开始时间",
                    minutes = startMin,
                    minBound = 0,
                    maxBound = 1410,
                    step = 15,
                    onChange = {
                        startMin = it
                        if (endMin <= startMin) endMin = (startMin + 30).coerceAtMost(1440)
                    },
                )
                TimeStepperRow(
                    label = "结束时间",
                    minutes = endMin,
                    minBound = (startMin + 15).coerceAtMost(1440),
                    maxBound = 1440,
                    step = 15,
                    onChange = { endMin = it },
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onConfirm(
                        title.trim().ifBlank { item.title },
                        date.format(fmt),
                        ScheduleSanitizerEngine.formatMinutes(startMin),
                        ScheduleSanitizerEngine.formatMinutes(endMin),
                        status,
                        location.trim(),
                    )
                },
                enabled = endMin > startMin && title.isNotBlank(),
            ) {
                Text("写入日历并同步")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

@Composable
fun TimeStepperRow(
    label: String,
    minutes: Int,
    minBound: Int,
    maxBound: Int,
    step: Int = 30,
    onChange: (Int) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = { onChange((minutes - step).coerceAtLeast(minBound)) },
                enabled = minutes > minBound,
            ) { Text("-${step}m") }
            Text(
                text = ScheduleSanitizerEngine.formatMinutes(minutes),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
            OutlinedButton(
                onClick = { onChange((minutes + step).coerceAtMost(maxBound)) },
                enabled = minutes < maxBound,
            ) { Text("+${step}m") }
        }
    }
}
