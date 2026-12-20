package com.visualzyzy.chuxingdazi.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import java.time.YearMonth

internal fun fullDateText(date: LocalDate): String =
    "${date.year}年${date.monthValue}月${date.dayOfMonth}日"

/** 中文日历以周一开头，日期节点带完整年月日和选中状态。 */
@Composable
fun SimpleDatePickerDialog(
    title: String = "选择日期",
    initialMonth: YearMonth? = null,
    initialSelected: LocalDate? = null,
    earliestDate: LocalDate? = null,
    onDismiss: () -> Unit,
    onConfirm: (LocalDate) -> Unit,
) {
    var month by rememberSaveable {
        mutableStateOf(initialMonth ?: initialSelected?.let(YearMonth::from) ?: YearMonth.now())
    }
    var selected by rememberSaveable { mutableStateOf(initialSelected) }
    val today = LocalDate.now()

    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(title, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.semantics { heading() })
        },
        text = {
            Column {
                // 月份切换行
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "${month.year}年${month.monthValue}月",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f).semantics {
                            heading()
                            liveRegion = LiveRegionMode.Polite
                        },
                    )
                    TextButton(onClick = { month = month.minusMonths(1) }) { Text("上个月") }
                    TextButton(onClick = { month = month.plusMonths(1) }) { Text("下个月") }
                }
                Spacer(modifier = Modifier.height(10.dp))
                // 星期行（周一开头）
                Row(modifier = Modifier.fillMaxWidth()) {
                    listOf("一", "二", "三", "四", "五", "六", "日").forEach { d ->
                        Text(
                            text = d,
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
                Spacer(modifier = Modifier.height(6.dp))
                // 日期网格（前导空白 = 当月 1 号是周几）
                val firstDow = month.atDay(1).dayOfWeek.value // Mon=1..Sun=7
                val leading = firstDow - 1
                val days = (1..month.lengthOfMonth()).map { month.atDay(it) }
                val cells: List<LocalDate?> =
                    List(leading) { null } + days +
                        List((7 - (leading + days.size) % 7) % 7) { null }
                Column(modifier = Modifier.selectableGroup()) {
                    cells.chunked(7).forEach { week ->
                    Row(modifier = Modifier.fillMaxWidth()) {
                        week.forEach { day ->
                            androidx.compose.foundation.layout.Box(
                                modifier = Modifier.weight(1f),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (day != null) {
                                    val isSelected = day == selected
                                    val isToday = day == today
                                    val enabled = earliestDate == null || !day.isBefore(earliestDate)
                                    androidx.compose.foundation.layout.Box(
                                        modifier = Modifier
                                            .size(34.dp)
                                            .then(
                                                when {
                                                    isSelected -> Modifier.background(
                                                        MaterialTheme.colorScheme.primary, CircleShape,
                                                    )
                                                    isToday -> Modifier.border(
                                                        1.dp, MaterialTheme.colorScheme.primary, CircleShape,
                                                    )
                                                    else -> Modifier
                                                },
                                            )
                                            .semantics {
                                                contentDescription = fullDateText(day) + if (isToday) "，今天" else ""
                                            }
                                            .selectable(
                                                selected = isSelected,
                                                enabled = enabled,
                                                role = Role.RadioButton,
                                                onClick = { selected = day },
                                            ),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            text = day.dayOfMonth.toString(),
                                            fontSize = 12.5.sp,
                                            color = if (isSelected) {
                                                androidx.compose.ui.graphics.Color.White
                                            } else if (!enabled) {
                                                MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                                            } else {
                                                MaterialTheme.colorScheme.onSurface
                                            },
                                            modifier = Modifier.clearAndSetSemantics { },
                                        )
                                    }
                                } else {
                                    Spacer(modifier = Modifier.size(34.dp))
                                }
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(2.dp))
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = selected?.let { earliestDate == null || !it.isBefore(earliestDate) } == true,
                onClick = { selected?.let(onConfirm) },
            ) { Text("确定") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

/** 依次选择起止日期，选择顺序反向时按实际日期先后排列。 */
@Composable
fun TripDateRangeDialog(
    onDismiss: () -> Unit,
    onConfirm: (start: LocalDate, end: LocalDate) -> Unit,
) {
    var picking by rememberSaveable { mutableStateOf(0) } // 0=选开始 1=选结束
    var start by rememberSaveable { mutableStateOf<LocalDate?>(null) }
    when (picking) {
        0 -> SimpleDatePickerDialog(
            title = "选定这几天 · 开始日期",
            initialSelected = start,
            onDismiss = onDismiss,
            onConfirm = {
                start = it
                picking = 1
            },
        )
        else -> SimpleDatePickerDialog(
            title = "选定这几天 · 结束日期（已选开始 ${start?.let(::fullDateText).orEmpty()}）",
            initialMonth = start?.let(YearMonth::from),
            onDismiss = onDismiss,
            onConfirm = {
                val s = start ?: return@SimpleDatePickerDialog
                val e = it
                if (!e.isBefore(s)) {
                    onConfirm(s, e)
                } else {
                    onConfirm(e, s)
                }
            },
        )
    }
}
