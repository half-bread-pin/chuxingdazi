package com.visualzyzy.chuxingdazi.ui.trip

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.visualzyzy.chuxingdazi.data.db.dao.ScheduleWithPlaceRow
import com.visualzyzy.chuxingdazi.data.db.entity.ScheduleEntity
import com.visualzyzy.chuxingdazi.data.repo.TripScheduleRange
import java.time.LocalDate
import java.util.UUID

@Composable
internal fun ScheduleEditPanel(
    tripId: String,
    tripName: String,
    tripStart: LocalDate,
    tripDays: Int,
    placeId: String,
    placeName: String,
    existing: ScheduleEntity?,
    initialDate: LocalDate,
    initialStartMin: Int,
    initialEndMin: Int,
    allSchedules: List<ScheduleWithPlaceRow>,
    onSave: (ScheduleEntity, (Boolean, String?) -> Unit) -> Unit,
    onRemove: (((String?) -> Unit) -> Unit)?,
    onClose: () -> Unit,
    titleOverride: String? = null,
    onRepeat: (() -> Unit)? = null,
    onGoHere: (() -> Unit)? = null,
    emptyTime: Boolean = false,
    onSwitchSegment: ((ScheduleWithPlaceRow) -> Unit)? = null,
    wizardProgress: String? = null,
    onSkip: (() -> Unit)? = null,
    onSaved: () -> Unit = onClose,
    hasTripDates: Boolean = true,
) {
    val title = titleOverride ?: if (existing == null) "安排「$placeName」" else "修改「$placeName」的安排"
    val draftId = remember { existing?.id ?: UUID.randomUUID().toString() }
    var planDate by remember { mutableStateOf(existing?.let { LocalDate.parse(it.planDate) } ?: initialDate) }
    var startMin by remember { mutableStateOf(if (emptyTime) -1 else existing?.startMin ?: initialStartMin) }
    val initialEnd = existing?.endMin ?: initialEndMin
    var endClock by remember { mutableStateOf(if (emptyTime) -1 else initialEnd % 1440) }
    var endOffset by remember { mutableStateOf(if (emptyTime) 0 else initialEnd / 1440) }
    var editingStart by remember { mutableStateOf<Boolean?>(null) }
    var errorText by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    var confirmRemove by remember { mutableStateOf(false) }

    var pendingExit by remember { mutableStateOf<(() -> Unit)?>(null) }
    val changed = planDate != (existing?.let { LocalDate.parse(it.planDate) } ?: initialDate) ||
        startMin != (if (emptyTime) -1 else existing?.startMin ?: initialStartMin) ||
        endClock != (if (emptyTime) -1 else initialEnd % 1440) ||
        endOffset != (if (emptyTime) 0 else initialEnd / 1440)

    fun leave(action: () -> Unit) {
        if (saving || pendingExit != null) return
        if (changed) pendingExit = action else action()
    }

    val endMin = endOffset * 1440 + endClock
    val timeEmpty = startMin < 0 || endClock < 0
    val duration = endMin - startMin
    val validTimes = !timeEmpty && duration in 0..43200
    val tripEnd = tripStart.plusDays((tripDays - 1).toLong())
    val draft = ScheduleEntity(
        id = draftId,
        tripId = tripId,
        placeId = placeId,
        planDate = planDate.toString(),
        startMin = startMin,
        endMin = endMin,
        sortHint = existing?.sortHint ?: 0,
        createdAt = existing?.createdAt ?: 0L,
        updatedAt = existing?.updatedAt ?: 0L,
    )
    val outOfTrip = hasTripDates && validTimes &&
        TripScheduleRange.fitsWithin(draft, tripStart.toString(), tripEnd.toString()) == false
    val conflict = if (validTimes && duration > 0) allSchedules.firstOrNull { row ->
        val schedule = row.schedule
        val offset = TripTime.dayOffset(planDate, schedule.planDate) * 1440
        schedule.id != existing?.id && schedule.endMin > schedule.startMin &&
            offset + schedule.startMin < endMin && offset + schedule.endMin > startMin
    } else null

    TripEditorDialog(title = title, busy = saving, onClose = { leave(onClose) }) {
        Column(
            modifier = Modifier.verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(
                    title,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f).padding(top = 12.dp).semantics { heading() },
                )
                TextButton(enabled = !saving, onClick = { leave(onSkip ?: onClose) }) {
                    Text(if (onSkip == null) "关闭" else "跳过本项")
                }
            }
            Text("$tripName · 开始日期 $planDate ${TripTime.weekdayText(planDate)}")
            if (wizardProgress != null) {
                Text(wizardProgress, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                TextButton(enabled = !saving, onClick = { leave(onClose) }) { Text("结束向导") }
            }
            if (onRepeat != null || onGoHere != null) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (onGoHere != null) {
                        TextButton(enabled = !saving, onClick = { leave(onGoHere) }) { Text("到这里去") }
                    }
                    if (onRepeat != null) {
                        TextButton(enabled = !saving, onClick = { leave(onRepeat) }) { Text("＋添加安排") }
                    }
                }
            }

            Text(
                if (existing != null) "切换已有安排" else "选择开始日期",
                style = MaterialTheme.typography.labelLarge,
            )
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (existing != null && onSwitchSegment != null) {
                    allSchedules.filter { it.schedule.placeId == placeId }
                        .sortedWith(compareBy({ it.schedule.planDate }, { it.schedule.startMin }, { it.schedule.createdAt }))
                        .forEach { row ->
                            SegmentChoice(
                                text = scheduleRangeText(row.schedule),
                                selected = existing.id == row.schedule.id,
                                enabled = !saving,
                            ) { if (row.schedule.id != existing.id) leave { onSwitchSegment(row) } }
                        }
                } else {
                    repeat(tripDays) { index ->
                        val date = tripStart.plusDays(index.toLong())
                        SegmentChoice(
                            text = "$date ${TripTime.weekdayText(date)}",
                            selected = date == planDate,
                            enabled = !saving,
                        ) { planDate = date }
                    }
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TextButton(
                    modifier = Modifier.weight(1f),
                    enabled = !saving,
                    onClick = { editingStart = true },
                ) { Text("开始时间 ${if (startMin < 0) "待填写" else TripTime.minutesText(startMin)}") }
                TextButton(
                    modifier = Modifier.weight(1f),
                    enabled = !saving,
                    onClick = { editingStart = false },
                ) { Text("结束时间 ${if (endClock < 0) "待填写" else TripTime.minutesText(endClock)}") }
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
            ) {
                Text(
                    "结束日期 ${planDate.plusDays(endOffset.toLong())}",
                    modifier = Modifier.weight(1f),
                )
                TextButton(enabled = !saving && endOffset > 0, onClick = { endOffset-- }) { Text("结束日 −1 天") }
                TextButton(enabled = !saving && endOffset < 30, onClick = { endOffset++ }) { Text("结束日 +1 天") }
            }

            if (validTimes) Text("预计停留 ${durationCrossText(duration)}")
            if (!timeEmpty && !validTimes) {
                ScheduleMessage(if (duration < 0) "结束早于开始。请调整结束日期或时间。" else "一段安排最多持续 30 天。")
            }
            if (conflict != null) {
                ScheduleMessage("与「${conflict.placeName}」重叠（${scheduleRangeText(conflict.schedule)}），仍可保存。")
            }
            if (outOfTrip) {
                ScheduleMessage("安排超出行程日期（$tripStart 至 $tripEnd），仍可保存。")
            }
            errorText?.let { ScheduleMessage(it) }

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (onRemove != null) {
                    TextButton(enabled = !saving, onClick = { confirmRemove = true }) { Text("移出时间轴") }
                }
                Button(
                    modifier = Modifier.weight(1f),
                    enabled = !saving && validTimes,
                    onClick = {
                        if (!saving) {
                            saving = true
                            errorText = null
                            val now = System.currentTimeMillis()
                            onSave(draft.copy(createdAt = existing?.createdAt ?: now, updatedAt = now)) { ok, error ->
                                saving = false
                                if (ok) onSaved() else errorText = error ?: "保存安排失败，请重试"
                            }
                        }
                    },
                ) {
                    Text(when {
                        saving -> "正在保存…"
                        timeEmpty -> "请填开始和结束时间"
                        else -> "保存安排"
                    })
                }
            }
        }
    }

    editingStart?.let { isStart ->
        val minutes = if (isStart) startMin else endClock
        ScheduleTimeDialog(
            title = if (isStart) "输入开始时间（24 小时制）" else "输入结束时间（24 小时制）",
            initialMinutes = if (minutes < 0) (if (isStart) 9 else 10) * 60 else minutes,
            onClose = { editingStart = null },
            onConfirm = { picked ->
                if (isStart) {
                    startMin = picked
                    if (endClock < 0) endClock = (picked + 60).coerceAtMost(1439)
                } else {
                    endClock = picked
                }
                editingStart = null
            },
        )
    }

    pendingExit?.let { proceed ->
        AlertDialog(
            onDismissRequest = { pendingExit = null },
            title = { Text("放弃这段安排的修改？") },
            text = { Text("「$placeName」的这段安排还没有保存，继续将放弃刚才填写的日期和时间。") },
            confirmButton = {
                TextButton(onClick = {
                    if (pendingExit != null) {
                        pendingExit = null
                        proceed()
                    }
                }) { Text("放弃修改并继续") }
            },
            dismissButton = { TextButton(onClick = { pendingExit = null }) { Text("继续编辑") } },
        )
    }

    if (confirmRemove && onRemove != null) {
        val close = { if (!saving) confirmRemove = false }
        AlertDialog(
            onDismissRequest = close,
            title = { Text("移出这段安排？") },
            text = { Text("「$placeName」会保留在行程中。移出的安排为 ${scheduleRangeText(checkNotNull(existing))}。") },
            confirmButton = {
                TextButton(
                    enabled = !saving,
                    onClick = {
                        if (!saving) {
                            saving = true
                            onRemove { error ->
                                saving = false
                                confirmRemove = false
                                if (error == null) onClose() else errorText = error
                            }
                        }
                    },
                ) { Text(if (saving) "正在移出…" else "移出这段安排") }
            },
            dismissButton = { TextButton(enabled = !saving, onClick = close) { Text("取消") } },
        )
    }
}

@Composable
private fun SegmentChoice(text: String, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Text(
        text = text,
        color = if (selected) colors.onPrimaryContainer else colors.onSurfaceVariant,
        modifier = Modifier
            .background(if (selected) colors.primaryContainer else colors.surfaceVariant, RoundedCornerShape(10.dp))
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 13.dp),
    )
}

@Composable
private fun ScheduleTimeDialog(title: String, initialMinutes: Int, onClose: () -> Unit, onConfirm: (Int) -> Unit) {
    var hour by remember { mutableStateOf((initialMinutes / 60).toString().padStart(2, '0')) }
    var minute by remember { mutableStateOf((initialMinutes % 60).toString().padStart(2, '0')) }
    val hours = hour.toIntOrNull()?.takeIf { it in 0..23 }
    val minutes = minute.toIntOrNull()?.takeIf { it in 0..59 }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(title) },
        text = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = hour,
                    onValueChange = { if (it.length <= 2 && it.all { char -> char in '0'..'9' }) hour = it },
                    label = { Text("小时（00–23）") },
                    isError = hour.isNotEmpty() && hours == null,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    value = minute,
                    onValueChange = { if (it.length <= 2 && it.all { char -> char in '0'..'9' }) minute = it },
                    label = { Text("分钟（00–59）") },
                    isError = minute.isNotEmpty() && minutes == null,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f),
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = hours != null && minutes != null,
                onClick = { if (hours != null && minutes != null) onConfirm(hours * 60 + minutes) },
            ) { Text("确定") }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("取消") } },
    )
}

@Composable
internal fun ScheduleMessage(text: String) {
    Text(
        text,
        color = MaterialTheme.colorScheme.error,
        style = MaterialTheme.typography.bodySmall,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    )
}

internal fun scheduleRangeText(schedule: ScheduleEntity): String {
    val start = LocalDate.parse(schedule.planDate)
    val endDate = start.plusDays((schedule.endMin / 1440).toLong())
    val end = TripTime.minutesText(schedule.endMin % 1440)
    return "$start ${TripTime.minutesText(schedule.startMin)} 至 ${if (start == endDate) end else "$endDate $end"}"
}

internal fun durationText(minutes: Int): String = when {
    minutes < 60 -> "$minutes 分钟"
    minutes % 60 == 0 -> "${minutes / 60} 小时"
    else -> "${minutes / 60} 小时 ${minutes % 60} 分钟"
}

internal fun durationCrossText(minutes: Int): String = when {
    minutes < 1440 -> "共 ${durationText(minutes)}"
    else -> {
        val days = minutes / 1440
        val rest = minutes % 1440
        "共 $days 天${if (rest > 0) " ${durationText(rest)}" else ""}"
    }
}
