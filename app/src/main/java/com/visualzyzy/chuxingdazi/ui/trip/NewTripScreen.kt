package com.visualzyzy.chuxingdazi.ui.trip

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.mapSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.toMutableStateList
import androidx.compose.runtime.toMutableStateMap
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.visualzyzy.chuxingdazi.data.db.entity.PlaceEntity
import com.visualzyzy.chuxingdazi.ui.common.SimpleDatePickerDialog
import com.visualzyzy.chuxingdazi.ui.common.fullDateText
import com.visualzyzy.chuxingdazi.ui.theme.Primary
import java.time.LocalDate
import java.time.YearMonth

/** S24 新建行程（§6 S24）：名称 + 日期 + 初始点位（选填）→ 创建并进时间轴。
 *  P31（2026-11-02）：所选点位逐行给可选时间（开始/结束/持续三栏联动），全选填。 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun NewTripScreen(
    onClose: () -> Unit,
    onCreated: (tripId: String) -> Unit,
) {
    val viewModel: NewTripViewModel = hiltViewModel()
    val places by viewModel.places.collectAsStateWithLifecycle()
    val categories by viewModel.categories.collectAsStateWithLifecycle()
    val isCreating by viewModel.isCreating.collectAsStateWithLifecycle()
    val creationError by viewModel.creationError.collectAsStateWithLifecycle()
    androidx.activity.compose.BackHandler(enabled = isCreating) {}
    val categoriesById = remember(categories) { categories.associateBy { it.id } }
    val placesById = remember(places) { places.associateBy { it.id } }

    var name by rememberSaveable { mutableStateOf("") }
    var startDate by rememberSaveable { mutableStateOf<LocalDate?>(null) }
    var endDate by rememberSaveable { mutableStateOf<LocalDate?>(null) }
    var showDatePicker by rememberSaveable { mutableStateOf(false) }
    var pickingStart by rememberSaveable { mutableStateOf(true) }
    var showPlacePicker by rememberSaveable { mutableStateOf(false) }
    val selectedPlaceIds = rememberSaveable(
        saver = listSaver(
            save = { it.toList() },
            restore = { it.toMutableStateList() },
        ),
    ) { androidx.compose.runtime.mutableStateListOf<String>() }
    val placeTimes = rememberSaveable(
        saver = mapSaver(
            save = { it.toMap() },
            restore = { entries -> entries.map { (id, value) -> id to (value as PlaceTimeInput) }.toMutableStateMap() },
        ),
    ) { androidx.compose.runtime.mutableStateMapOf<String, PlaceTimeInput>() }
    var startPickFor by rememberSaveable { mutableStateOf<String?>(null) }
    var endPickFor by rememberSaveable { mutableStateOf<String?>(null) }

    val formError = newTripFormError(selectedPlaceIds, placesById, placeTimes)
    val initialTimes = initialTripTimes(startDate, selectedPlaceIds, placeTimes)
    val dateText = when {
        startDate != null && endDate != null ->
            "共 ${java.time.temporal.ChronoUnit.DAYS.between(startDate, endDate).toInt() + 1} 天"
        startDate != null -> "结束日期未定"
        else -> "未定日期（之后还能补）"
    }

    Box(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Column(modifier = Modifier.fillMaxSize().statusBarsPadding()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "返回",
                    modifier = Modifier
                        .size(26.dp)
                        .clickable(enabled = !isCreating, role = Role.Button, onClick = onClose),
                )
                Text(
                    text = "新建行程",
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    modifier = Modifier.weight(1f).semantics { heading() },
                )
                Spacer(modifier = Modifier.width(26.dp))
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp),
            ) {
                Spacer(modifier = Modifier.height(6.dp))
                OutlinedTextField(
                    value = name,
                    onValueChange = {
                        name = com.visualzyzy.chuxingdazi.ui.common.NameLimit.clampTo(
                            it, TRIP_NAME_MAX_WIDTH, "行程名称最多20个字",
                        )
                    },
                    singleLine = true,
                    enabled = !isCreating,
                    label = { Text("行程名称") },
                    placeholder = { Text("例：杭州三日游", fontSize = 14.sp) },
                    shape = RoundedCornerShape(13.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(modifier = Modifier.height(14.dp))

                Text(text = "日期", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(modifier = Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 52.dp)
                            .clip(RoundedCornerShape(13.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant)
                            .clickable(enabled = !isCreating, role = Role.Button) {
                                pickingStart = true
                                showDatePicker = true
                            }
                            .padding(horizontal = 12.dp),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        Text(
                            text = startDate?.let { "开始 ${fullDateText(it)}" } ?: "开始日期",
                            fontSize = 13.5.sp,
                            color = if (startDate == null) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.onSurface,
                        )
                    }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 52.dp)
                            .clip(RoundedCornerShape(13.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant)
                            .clickable(enabled = !isCreating && startDate != null, role = Role.Button) {
                                pickingStart = false
                                showDatePicker = true
                            }
                            .padding(horizontal = 12.dp),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        Text(
                            text = endDate?.let { "结束 ${fullDateText(it)}" } ?: "结束日期",
                            fontSize = 13.5.sp,
                            color = if (endDate == null) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = dateText,
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(modifier = Modifier.height(14.dp))

                // 初始点位（选填）：从点位库挑（§6 S24 布局 4）+ P31 逐行可选时间
                Text(text = "地点（选填）", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(modifier = Modifier.height(6.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    selectedPlaceIds.forEach { id ->
                        val place = placesById[id]
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant)
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                        ) {
                            Text(
                                text = place?.name ?: "点位已删除",
                                fontSize = 12.sp,
                                color = if (place == null) MaterialTheme.colorScheme.error else Color.Unspecified,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.width(80.dp),
                            )
                            Text(
                                text = "×",
                                fontSize = 13.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier
                                    .semantics { contentDescription = "移除 ${place?.name ?: "已删除的点位"}" }
                                    .clickable(enabled = !isCreating, role = Role.Button) {
                                        selectedPlaceIds.remove(id)
                                        placeTimes.remove(id)
                                    },
                            )
                        }
                    }
                    Text(
                        text = "＋ 从点位库挑",
                        fontSize = 12.5.sp,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(Primary.copy(alpha = 0.08f))
                            .clickable(enabled = !isCreating, role = Role.Button) { showPlacePicker = true }
                            .padding(horizontal = 12.dp, vertical = 7.dp),
                    )
                }
                Spacer(modifier = Modifier.height(10.dp))

                // P31（2026-11-02）逐行时间设置；第九轮（2026-11-08）改为点击选择：
                // 开始 = 点选时间（24 小时制，可选「全天」= 00:00–24:00）；结束 = 点选时间 + ±1 天跨天；
                // 持续时间 = 只读计算结果（可为 0，不为负）。结束不得早于开始（点早了自动贴齐开始）。
                selectedPlaceIds.forEachIndexed { idx, id ->
                    val place = placesById[id] ?: return@forEachIndexed
                    val input = placeTimes[id] ?: PlaceTimeInput()
                    val duration = if (input.startMin != null && input.hasEnd) input.endMin - input.startMin else null
                    // 跨天徽标：24:00 当天不算跨天；超过 1440 显示 [+N]
                    val crossDays = if (input.hasEnd && input.endMin > 1440) input.endMin / 1440 else 0
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp)
                            .clip(RoundedCornerShape(11.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f))
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = "${idx + 1}. ${place.name}",
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight(600),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            if (duration != null) {
                                Text(
                                    text = "共 ${durationShortText(duration)}",
                                    fontSize = 10.5.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TimePickBox(
                                placeName = place.name,
                                label = "开始",
                                text = when {
                                    input.allDay -> "全天"
                                    input.startMin != null -> minutesToHhmm(input.startMin)
                                    else -> "点击选择"
                                },
                                filled = input.startMin != null,
                                enabled = !isCreating && startDate != null,
                                onClick = { startPickFor = id },
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            TimePickBox(
                                placeName = place.name,
                                label = "结束",
                                text = when {
                                    !input.hasEnd -> if (input.startMin != null) "点击选择" else "—"
                                    input.endMin == 1440 -> "24:00"
                                    else -> minutesToHhmm(input.endMin % 1440)
                                },
                                filled = input.hasEnd,
                                enabled = !isCreating && startDate != null && input.startMin != null,
                                onClick = { endPickFor = id },
                            )
                            if (crossDays > 0) {
                                Spacer(modifier = Modifier.width(3.dp))
                                Box(
                                    modifier = Modifier
                                        .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(4.dp))
                                        .padding(horizontal = 3.dp, vertical = 1.dp),
                                ) {
                                    Text(
                                        text = "+$crossDays",
                                        fontSize = 9.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.width(6.dp))
                            // ±1 天：处理结束与开始跨天的情况（结束不得早于开始）
                            Column {
                                Text(
                                    text = "结束日期",
                                    fontSize = 8.5.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Spacer(modifier = Modifier.height(2.dp))
                                Row {
                                    val canMinus = !isCreating && input.hasEnd && input.endMin - 1440 >= (input.startMin ?: 0)
                                    val canPlus = !isCreating && input.hasEnd &&
                                        input.endMin + 1440 <= (input.startMin ?: 0) + MAX_INITIAL_SCHEDULE_MINUTES
                                    Text(
                                        text = "−1天",
                                        fontSize = 10.sp,
                                        color = if (canMinus) Primary else MaterialTheme.colorScheme.outlineVariant,
                                        modifier = Modifier
                                            .border(
                                                1.dp,
                                                if (canMinus) Primary.copy(alpha = 0.5f) else MaterialTheme.colorScheme.outlineVariant,
                                                RoundedCornerShape(6.dp),
                                            )
                                            .semantics { contentDescription = "将${place.name}的结束日期提前一天" }
                                            .clickable(enabled = canMinus, role = Role.Button) {
                                                placeTimes[id] = input.copy(endMin = input.endMin - 1440)
                                            }
                                            .padding(horizontal = 5.dp, vertical = 2.dp),
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(
                                        text = "+1天",
                                        fontSize = 10.sp,
                                        color = if (canPlus) Primary else MaterialTheme.colorScheme.outlineVariant,
                                        modifier = Modifier
                                            .border(
                                                1.dp,
                                                if (canPlus) Primary.copy(alpha = 0.5f) else MaterialTheme.colorScheme.outlineVariant,
                                                RoundedCornerShape(6.dp),
                                            )
                                            .semantics { contentDescription = "将${place.name}的结束日期延后一天" }
                                            .clickable(enabled = canPlus, role = Role.Button) {
                                                placeTimes[id] = input.copy(endMin = input.endMin + 1440)
                                            }
                                            .padding(horizontal = 5.dp, vertical = 2.dp),
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.width(6.dp))
                            // 持续时间 = 计算结果，只读展示（可为 0）
                            TimePickBox(
                                label = "持续时间（分钟）",
                                text = duration?.toString() ?: "—",
                                filled = duration != null,
                                enabled = false,
                            )
                        }
                    }
                }
                if (selectedPlaceIds.isNotEmpty() && startDate == null) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "先选「开始日期」才能给点位排时间；不填时间的点位会进待安排池",
                        fontSize = 10.5.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = "已填齐起止时间的点位会出现在时间轴，其余点位进入待安排池。",
                    fontSize = 11.5.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    lineHeight = 17.sp,
                )
                Spacer(modifier = Modifier.height(16.dp))
            }

            // 创建按钮（P31 inset 修复：补 navigationBarsPadding，避免被手势条盖住）
            Column(
                modifier = Modifier
                    .navigationBarsPadding()
                    .padding(16.dp),
            ) {
                (formError ?: creationError)?.let { message ->
                    Text(
                        text = message,
                        color = MaterialTheme.colorScheme.error,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(bottom = 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
                val canCreate = name.isNotBlank() && formError == null && !isCreating
                if (selectedPlaceIds.isNotEmpty()) {
                    Text(
                        text = "${initialTimes.size} 个点位已填完整时间，" +
                            "${selectedPlaceIds.size - initialTimes.size} 个点位创建后待安排",
                        fontSize = 12.sp,
                        modifier = Modifier.padding(bottom = 8.dp),
                    )
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .background(
                            if (canCreate) Primary else MaterialTheme.colorScheme.surfaceVariant,
                            RoundedCornerShape(14.dp),
                        )
                        .clickable(enabled = canCreate, role = Role.Button) {
                            viewModel.create(name, startDate, endDate, selectedPlaceIds.toSet(), initialTimes) { tripId ->
                                onCreated(tripId)
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = if (isCreating) "正在创建…" else "创建并开始排布",
                        color = if (canCreate) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }

        if (showDatePicker) {
            SimpleDatePickerDialog(
                title = if (pickingStart) "选择开始日期" else "选择结束日期",
                initialSelected = if (pickingStart) startDate else endDate,
                initialMonth = (if (pickingStart) startDate else endDate ?: startDate)?.let(YearMonth::from),
                earliestDate = if (pickingStart) null else startDate,
                onDismiss = { showDatePicker = false },
                onConfirm = { date ->
                    if (pickingStart) {
                        startDate = date
                        if (endDate != null && endDate!!.isBefore(date)) endDate = date
                    } else if (startDate != null && !date.isBefore(startDate)) {
                        endDate = date
                    }
                    showDatePicker = false
                },
            )
        }

        startPickFor?.let { id ->
            val input = placeTimes[id] ?: PlaceTimeInput()
            InitialTimeDialog(
                title = "${placesById[id]?.name.orEmpty()} · 开始时间",
                initialMinuteOfDay = input.startMin ?: 540,
                allowMidnightEnd = false,
                onDismiss = { startPickFor = null },
                onAllDay = {
                    placeTimes[id] = PlaceTimeInput(startMin = 0, allDay = true, endMin = 1440, hasEnd = true)
                    startPickFor = null
                },
                onConfirm = { picked ->
                    val end = if (input.hasEnd) maxOf(input.endMin, picked) else input.endMin
                    placeTimes[id] = input.copy(startMin = picked, allDay = false, endMin = end)
                    startPickFor = null
                },
            )
        }

        endPickFor?.let { id ->
            val input = placeTimes[id] ?: PlaceTimeInput()
            val start = input.startMin ?: 0
            val dayShift = if (input.hasEnd && input.endMin > 1440) input.endMin / 1440 else 0
            val initialMinute = if (input.hasEnd) input.endMin - dayShift * 1440 else (start + 60).coerceAtMost(1439)
            InitialTimeDialog(
                title = "${placesById[id]?.name.orEmpty()} · 结束时间",
                initialMinuteOfDay = initialMinute,
                allowMidnightEnd = dayShift == 0,
                onDismiss = { endPickFor = null },
                onConfirm = { picked ->
                    val end = maxOf(start, dayShift * 1440 + picked)
                    placeTimes[id] = input.copy(endMin = end, hasEnd = true, allDay = false)
                    endPickFor = null
                },
            )
        }

        if (showPlacePicker) {
            var pickerBars by remember { mutableStateOf(listOf(com.visualzyzy.chuxingdazi.ui.common.PlaceSearchBar())) }
            val markedProvinces = remember(places) {
                places.mapNotNull { it.province?.takeIf { p -> p.isNotBlank() } }.distinct()
            }
            val pickerCandidates = remember(places, pickerBars) {
                com.visualzyzy.chuxingdazi.ui.common.filterPlacesBySearchBars(
                    places = places,
                    bars = pickerBars,
                )
            }
            Dialog(onDismissRequest = { showPlacePicker = false }) {
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.surface,
                shadowElevation = 8.dp,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(16.dp).navigationBarsPadding()) {
                    Text(
                        text = "从点位库挑（可多选）",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.semantics { heading() },
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    com.visualzyzy.chuxingdazi.ui.common.PlaceSearchBarsSection(
                        bars = pickerBars,
                        onBarsChange = { pickerBars = it },
                        categories = categories,
                        markedProvinces = markedProvinces,
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Column(
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .heightIn(max = 430.dp)
                            .verticalScroll(rememberScrollState()),
                    ) {
                        pickerCandidates.forEach { place ->
                            val selected = place.id in selectedPlaceIds
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .toggleable(value = selected, role = Role.Checkbox) { checked ->
                                        if (!checked) {
                                            selectedPlaceIds.remove(place.id)
                                            placeTimes.remove(place.id)
                                        } else if (place.id !in selectedPlaceIds) {
                                            selectedPlaceIds.add(place.id)
                                        }
                                    }
                                    .padding(vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = if (selected) "✓" else " ",
                                    color = Color.White,
                                    fontSize = 12.sp,
                                    modifier = Modifier
                                        .size(20.dp)
                                        .background(
                                            if (selected) Primary else Color.Transparent,
                                            CircleShape,
                                        )
                                        .border(1.5.dp, Primary, CircleShape)
                                        .clearAndSetSemantics { },
                                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = place.name,
                                        fontSize = 14.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        // 遗留 #9（2026-11-18）：regionLabelOf 去重直辖市「北京市-北京市」
                                        text = listOfNotNull(
                                            categoriesById[place.categoryId]?.name,
                                            com.visualzyzy.chuxingdazi.ui.common.regionLabelOf(place.province, place.city),
                                        ).joinToString(" · ").ifBlank {
                                            "%.5f, %.5f".format(place.lat, place.lng)
                                        },
                                        fontSize = 10.5.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                        if (pickerCandidates.isEmpty()) {
                            Text(
                                text = "没有匹配的点位",
                                fontSize = 12.5.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(vertical = 12.dp),
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(44.dp)
                            .background(Primary, RoundedCornerShape(13.dp))
                            .clickable(role = Role.Button) { showPlacePicker = false },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(text = "完成", color = Color.White, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
            }
        }
    }
}

// ---------- P31 逐行时间设置（2026-11-02）／第九轮（2026-11-08）改点击选择 ----------

/**
 * 单个点位的时间状态（开始/结束均为「当天第 N 分钟」的绝对分钟存储，结束可 >1440 表示跨天）。
 * allDay = 「全天」（开始 00:00 – 结束 24:00）。持续 = endMin - startMin，只作计算结果展示。
 */
data class PlaceTimeInput(
    val startMin: Int? = null,
    val allDay: Boolean = false,
    val endMin: Int = 0,
    val hasEnd: Boolean = false,
) : java.io.Serializable

private const val MAX_INITIAL_SCHEDULE_MINUTES = 30 * 1440

internal fun initialTripTimes(
    startDate: LocalDate?,
    selectedPlaceIds: List<String>,
    placeTimes: Map<String, PlaceTimeInput>,
): Map<String, Pair<Int, Int>> {
    if (startDate == null) return emptyMap()
    return selectedPlaceIds.mapNotNull { id ->
        val input = placeTimes[id] ?: return@mapNotNull null
        val start = input.startMin ?: return@mapNotNull null
        if (!input.hasEnd) return@mapNotNull null
        id to (start to input.endMin)
    }.toMap()
}

internal fun newTripFormError(
    selectedPlaceIds: List<String>,
    placesById: Map<String, PlaceEntity>,
    placeTimes: Map<String, PlaceTimeInput>,
): String? {
    if (selectedPlaceIds.any { it !in placesById }) {
        return "有已删除的点位，请移除后再创建"
    }
    for (placeId in selectedPlaceIds) {
        val input = placeTimes[placeId] ?: continue
        val start = input.startMin ?: continue
        if (input.hasEnd && input.endMin - start > MAX_INITIAL_SCHEDULE_MINUTES) {
            return "「${placesById.getValue(placeId).name}」的安排不能超过 30 天，请调整时间"
        }
    }
    return null
}

private fun minutesToHhmm(total: Int): String =
    "%02d:%02d".format(total / 60, total % 60)

private fun durationShortText(minutes: Int): String = when {
    minutes >= 1440 -> "${minutes / 1440} 天 ${(minutes % 1440) / 60} 小时"
    minutes >= 60 -> "${minutes / 60} 小时 ${minutes % 60} 分"
    else -> "$minutes 分钟"
}

@Composable
private fun InitialTimeDialog(
    title: String,
    initialMinuteOfDay: Int,
    allowMidnightEnd: Boolean,
    onDismiss: () -> Unit,
    onAllDay: (() -> Unit)? = null,
    onConfirm: (Int) -> Unit,
) {
    var hour by remember { mutableStateOf((initialMinuteOfDay / 60).toString().padStart(2, '0')) }
    var minute by remember { mutableStateOf((initialMinuteOfDay % 60).toString().padStart(2, '0')) }
    val value = initialTimeMinutes(hour, minute, allowMidnightEnd)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                onAllDay?.let { TextButton(onClick = it) { Text("全天（00:00 至 24:00）") } }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = hour,
                        onValueChange = { hour = it },
                        label = { Text("小时") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = minute,
                        onValueChange = { minute = it },
                        label = { Text("分钟") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                }
                Text(
                    text = if (allowMidnightEnd) "小时 0 至 23，分钟 0 至 59；当天结束可填 24:00"
                    else "小时 0 至 23，分钟 0 至 59",
                    color = if (value == null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 12.sp,
                )
            }
        },
        confirmButton = {
            TextButton(enabled = value != null, onClick = { value?.let(onConfirm) }) { Text("确定") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

internal fun initialTimeMinutes(hour: String, minute: String, allowMidnightEnd: Boolean): Int? {
    val h = hour.toIntOrNull() ?: return null
    val m = minute.toIntOrNull() ?: return null
    return when {
        h in 0..23 && m in 0..59 -> h * 60 + m
        allowMidnightEnd && h == 24 && m == 0 -> 1440
        else -> null
    }
}

@Composable
private fun TimePickBox(
    placeName: String? = null,
    label: String,
    text: String,
    filled: Boolean,
    enabled: Boolean,
    onClick: (() -> Unit)? = null,
) {
    Column(modifier = Modifier.widthIn(min = if (label.length > 3) 92.dp else 64.dp)) {
        Text(
            text = label, fontSize = 9.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
            modifier = if (onClick == null) Modifier else Modifier.clearAndSetSemantics {},
        )
        Spacer(modifier = Modifier.height(2.dp))
        Box(
            modifier = Modifier
                .heightIn(min = 30.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(
                    when {
                        !enabled -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
                        filled -> Primary.copy(alpha = 0.1f)
                        else -> MaterialTheme.colorScheme.surfaceVariant
                    },
                )
                .border(
                    1.dp,
                    if (filled && enabled) Primary.copy(alpha = 0.5f) else MaterialTheme.colorScheme.outlineVariant,
                    RoundedCornerShape(8.dp),
                )
                .then(
                    if (onClick == null) Modifier
                    else Modifier
                        .semantics { contentDescription = "$placeName，${label}时间，$text" }
                        .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
                )
                .padding(horizontal = 8.dp, vertical = 6.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = text,
                fontSize = 12.sp,
                fontWeight = if (filled) FontWeight.SemiBold else FontWeight.Normal,
                color = if (filled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline,
                modifier = if (onClick == null) Modifier else Modifier.clearAndSetSemantics {},
            )
        }
    }
}
