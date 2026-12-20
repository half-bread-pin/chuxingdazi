package com.visualzyzy.chuxingdazi.ui.packing

import android.content.Context
import android.os.Build
import android.view.accessibility.AccessibilityManager
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.visualzyzy.chuxingdazi.R
import com.visualzyzy.chuxingdazi.data.db.entity.PackingItemEntity
import com.visualzyzy.chuxingdazi.data.repo.PACKING_NAME_MAX_WIDTH
import com.visualzyzy.chuxingdazi.ui.common.NameLimit
import com.visualzyzy.chuxingdazi.ui.theme.Primary
import com.visualzyzy.chuxingdazi.ui.theme.PrimaryBright
import com.visualzyzy.chuxingdazi.ui.trip.tripDateRangeText

private val UndoBarBg = Color(0xFF283734)

/** 筛选只改变列表内容。进度和页签数量始终统计该行程的全部物资。 */
@Composable
fun PackingListScreen(
    onClose: () -> Unit,
    viewModel: PackingListViewModel = hiltViewModel(),
) {
    val trip by viewModel.trip.collectAsStateWithLifecycle()
    val loadedItems by viewModel.items.collectAsStateWithLifecycle()
    val items = loadedItems.orEmpty()
    val undo by viewModel.undo.collectAsStateWithLifecycle()
    val input by viewModel.input.collectAsStateWithLifecycle()
    val adding by viewModel.adding.collectAsStateWithLifecycle()
    val pendingItemIds by viewModel.pendingItemIds.collectAsStateWithLifecycle()
    val addedId by viewModel.addedId.collectAsStateWithLifecycle()
    val feedback by viewModel.feedback.collectAsStateWithLifecycle()

    var filter by rememberSaveable { mutableStateOf(PackingFilter.ALL) }
    var deleteTarget by remember { mutableStateOf<PackingItemEntity?>(null) }
    var deleteLabel by remember { mutableStateOf("") }
    var focusAfterToggle by remember(filter) { mutableStateOf<String?>(null) }
    var deleteTrigger by remember { mutableStateOf<FocusRequester?>(null) }
    val filterFocus = remember { PackingFilter.entries.associateWith { FocusRequester() } }

    val listState = rememberLazyListState()
    val context = LocalContext.current

    val done = items.count { it.isDone }
    val total = items.size
    val pending = total - done
    val progress = if (total == 0) 0f else done / total.toFloat()

    val visibleItems = remember(items, filter) {
        when (filter) {
            PackingFilter.ALL -> items
            PackingFilter.PENDING -> items.filter { !it.isDone }
            PackingFilter.DONE -> items.filter { it.isDone }
        }
    }
    val itemsByName = remember(items) { items.groupBy { it.name } }

    LaunchedEffect(focusAfterToggle, visibleItems) {
        val id = focusAfterToggle ?: return@LaunchedEffect
        if (visibleItems.none { it.id == id }) {
            filterFocus.getValue(filter).requestFocus()
            focusAfterToggle = null
        }
    }
    LaunchedEffect(addedId) {
        if (addedId != null) filter = PackingFilter.ALL
    }
    LaunchedEffect(addedId, visibleItems, filter) {
        val id = addedId ?: return@LaunchedEffect
        if (filter != PackingFilter.ALL) return@LaunchedEffect
        val index = visibleItems.indexOfFirst { it.id == id }
        if (index >= 0) {
            listState.scrollToItem(index)
            viewModel.consumeAddedId(id)
        }
    }
    LaunchedEffect(deleteTarget, deleteTrigger) {
        if (deleteTarget == null) {
            deleteTrigger?.let { runCatching { it.requestFocus() } }
            deleteTrigger = null
        }
    }

    Box(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding(),
        ) {
            // 顶栏：返回 + 标题（右侧无内容）
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
            ) {
                IconButton(onClick = onClose) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                }
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = "物资清单",
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold,
                    lineHeight = 22.sp,
                    maxLines = 1,
                    modifier = Modifier.semantics { heading() },
                )
            }

            // 行程上下文：真实行程名 + 日期区间（无日期显示「未定日期」）+ 固定说明
            Text(
                text = "${trip?.name ?: "…"} · ${tripDateRangeText(trip?.startDate, trip?.endDate)} · 携带与购买",
                fontSize = 11.sp,
                lineHeight = 15.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            )

            // 准备进度卡：固定 Primary 实底 + 白字（实底不随暗色切 PrimaryBright）
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp)
                    .clip(RoundedCornerShape(15.dp))
                    .background(Primary)
                    .padding(18.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.Bottom,
                    modifier = Modifier.semantics(mergeDescendants = true) {
                        stateDescription = if (loadedItems == null) "正在读取"
                        else "已确认 $done 项，共 $total 项"
                    },
                ) {
                    Text(
                        text = "准备进度",
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                        color = Color.White.copy(alpha = 0.85f),
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = if (loadedItems == null) "…" else "$done",
                        fontSize = 24.sp,
                        lineHeight = 28.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                    )
                    Text(
                        text = if (loadedItems == null) "" else " / $total",
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                        color = Color.White.copy(alpha = 0.7f),
                    )
                }
                Spacer(modifier = Modifier.height(14.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(5.dp)
                        .semantics { progressBarRangeInfo = ProgressBarRangeInfo(progress, 0f..1f) }
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.3f)),
                ) {
                    if (progress > 0f) {
                        Box(
                            modifier = Modifier
                                .fillMaxHeight()
                                .fillMaxWidth(progress)
                                .clip(CircleShape)
                                .background(Color.White),
                        )
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = when {
                        loadedItems == null -> "正在读取物资"
                        total == 0 -> "添加需要携带或购买的物品吧"
                        pending > 0 -> "还有 $pending 项待确认，可在出发前或行程中逐项核对"
                        else -> "全部物资已确认，旅途中也可随时补充和核对"
                    },
                    fontSize = 10.sp,
                    lineHeight = 14.sp,
                    color = Color.White.copy(alpha = 0.75f),
                )
            }

            // 新增行
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            ) {
                BasicTextField(
                    value = input,
                    onValueChange = {
                        viewModel.updateInput(NameLimit.clampTo(it, PACKING_NAME_MAX_WIDTH, "物资名称最多100个汉字"))
                    },
                    readOnly = adding,
                    singleLine = true,
                    textStyle = TextStyle(
                        fontSize = 14.sp,
                        lineHeight = 20.sp,
                        color = MaterialTheme.colorScheme.onSurface,
                    ),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { viewModel.addItem() }),
                    modifier = Modifier
                        .weight(1f)
                        .height(44.dp)
                        .semantics { contentDescription = "物资名称" },
                    decorationBox = { innerTextField ->
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .clip(RoundedCornerShape(9.dp))
                                .background(MaterialTheme.colorScheme.surface)
                                .border(
                                    width = 1.dp,
                                    color = MaterialTheme.colorScheme.outlineVariant,
                                    shape = RoundedCornerShape(9.dp),
                                )
                                .padding(horizontal = 12.dp),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            if (input.isEmpty()) {
                                Text(
                                    text = "添加需要携带或购买的物品…",
                                    fontSize = 12.sp,
                                    lineHeight = 16.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Box(modifier = Modifier.fillMaxWidth()) { innerTextField() }
                        }
                    },
                )
                Spacer(modifier = Modifier.width(8.dp))
                Button(
                    onClick = { viewModel.addItem() },
                    enabled = input.isNotBlank() && !adding,
                    shape = RoundedCornerShape(9.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Primary, contentColor = Color.White),
                    contentPadding = PaddingValues(horizontal = 15.dp, vertical = 0.dp),
                    modifier = Modifier.height(44.dp),
                ) {
                    Text(text = if (adding) "添加中…" else "＋ 添加", fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium)
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            if (feedback != null) {
                Text(
                    text = feedback.orEmpty(),
                    fontSize = 12.sp,
                    modifier = Modifier.padding(horizontal = 16.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite },
                )
            }

            // 筛选栏：数量恒为全量统计
            Row(
                horizontalArrangement = Arrangement.spacedBy(19.dp),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).selectableGroup(),
            ) {
                PackingFilterTab("全部", total, filter == PackingFilter.ALL, filterFocus.getValue(PackingFilter.ALL)) {
                    filter = PackingFilter.ALL
                }
                PackingFilterTab("待确认", pending, filter == PackingFilter.PENDING, filterFocus.getValue(PackingFilter.PENDING)) {
                    filter = PackingFilter.PENDING
                }
                PackingFilterTab("已确认", done, filter == PackingFilter.DONE, filterFocus.getValue(PackingFilter.DONE)) {
                    filter = PackingFilter.DONE
                }
            }
            HorizontalDivider(
                thickness = 1.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                modifier = Modifier.padding(horizontal = 16.dp),
            )

            LazyColumn(
                state = listState,
                // 底部留出撤销条（约 56dp）+ 间距，三键导航下最后一项也能完整滚到
                contentPadding = PaddingValues(top = 4.dp, bottom = 72.dp),
                modifier = Modifier.fillMaxWidth().weight(1f),
            ) {
                if (loadedItems != null && visibleItems.isEmpty()) {
                    item(key = "empty") {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.fillMaxWidth().padding(vertical = 52.dp),
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_packing_luggage),
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                                modifier = Modifier.size(40.dp),
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                            Text(
                                text = if (total == 0) "还没有物资" else "这个筛选下暂时没有物品，可切回全部查看",
                                fontSize = 12.sp,
                                lineHeight = 16.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                items(visibleItems, key = { it.id }) { item ->
                    val sameName = itemsByName[item.name].orEmpty()
                    val label = if (sameName.size > 1) {
                        "${item.name}，同名第 ${sameName.indexOf(item) + 1} 项，共 ${sameName.size} 项"
                    } else {
                        item.name
                    }
                    PackingRow(
                        item = item,
                        label = label,
                        enabled = item.id !in pendingItemIds,
                        onToggle = { checked, isFocused ->
                            viewModel.setDone(item, checked) {
                                if (isFocused && filter != PackingFilter.ALL) focusAfterToggle = item.id
                            }
                        },
                        onDelete = { trigger ->
                            deleteTrigger = trigger
                            deleteLabel = label
                            deleteTarget = item
                        },
                    )
                }
            }
        }

        // 底部撤销条（叠层，不拦截空白区域触摸）
        Box(
            modifier = Modifier.fillMaxSize().navigationBarsPadding().imePadding(),
            contentAlignment = Alignment.BottomCenter,
        ) {
            undo?.let { pendingUndo ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .padding(bottom = 12.dp)
                        .clip(RoundedCornerShape(9.dp))
                        .background(UndoBarBg)
                        .padding(start = 15.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                ) {
                    Text(
                        text = "已删除“${pendingUndo.item.name}”",
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
                    )
                    TextButton(
                        enabled = pendingUndo.item.id !in pendingItemIds,
                        onClick = { viewModel.undoDelete(pendingUndo.token) },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    ) {
                        Text(text = "撤销", fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Bold, color = PrimaryBright)
                    }
                }
            }
        }
    }

    deleteTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("删除物资", modifier = Modifier.semantics { heading() }) },
            text = { Text("确定从行程的物资清单中删除“$deleteLabel”？删除后可在提示条中撤销。") },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) { Text("取消") }
            },
            confirmButton = {
                TextButton(onClick = {
                    if (deleteTarget?.id == target.id) {
                        deleteTrigger = filterFocus.getValue(filter)
                        deleteTarget = null
                        viewModel.deleteItem(target, recommendedUndoTimeout(context))
                    }
                }) { Text("删除") }
            },
        )
    }
}

private fun recommendedUndoTimeout(context: Context): Long {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return 10_000L
    val manager = context.getSystemService(AccessibilityManager::class.java)
    return manager?.getRecommendedTimeoutMillis(
        5_000,
        AccessibilityManager.FLAG_CONTENT_TEXT or AccessibilityManager.FLAG_CONTENT_CONTROLS,
    )?.toLong() ?: 10_000L
}

/** 筛选页签：选中主色 + 18dp 下划线；数量为全量统计；触控高度 ≥48dp 并暴露 Tab/selected 语义。 */
@Composable
private fun PackingFilterTab(
    label: String,
    count: Int,
    selected: Boolean,
    focus: FocusRequester,
    onClick: () -> Unit,
) {
    val color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = Modifier
            .heightIn(min = 48.dp)
            .focusRequester(focus)
            .selectable(selected = selected, role = Role.Tab, onClick = onClick)
            .padding(top = 6.dp, bottom = 7.dp),
    ) {
        Text(
            text = "$label $count",
            fontSize = 12.sp,
            lineHeight = 16.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
            color = color,
            maxLines = 1,
        )
        Spacer(modifier = Modifier.height(5.dp))
        Box(
            modifier = Modifier
                .width(18.dp)
                .height(2.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(if (selected) MaterialTheme.colorScheme.primary else Color.Transparent),
        )
    }
}

/** 物资行：勾选（48dp 触控）+ 名称 + 删除（48dp 触控）+ 分隔线。 */
@Composable
private fun PackingRow(
    item: PackingItemEntity,
    label: String,
    enabled: Boolean,
    onToggle: (Boolean, Boolean) -> Unit,
    onDelete: (FocusRequester) -> Unit,
) {
    val primary = MaterialTheme.colorScheme.primary
    val deleteFocus = remember { FocusRequester() }
    var checkboxFocused by remember { mutableStateOf(false) }
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .padding(start = 16.dp, end = 4.dp),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(48.dp)
                    .onFocusChanged { checkboxFocused = it.isFocused }
                    .toggleable(value = item.isDone, enabled = enabled, role = Role.Checkbox) {
                        onToggle(it, checkboxFocused)
                    }
                    .semantics { contentDescription = "确认 $label" },
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(20.dp)
                        .clip(CircleShape)
                        .then(
                            if (item.isDone) {
                                Modifier.background(primary)
                            } else {
                                Modifier.border(1.5.dp, MaterialTheme.colorScheme.outline, CircleShape)
                            },
                        ),
                ) {
                    if (item.isDone) {
                        Icon(
                            imageVector = Icons.Filled.Check,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(13.dp),
                        )
                    }
                }
            }
            Text(
                text = item.name,
                fontSize = 14.sp,
                lineHeight = 20.sp,
                color = if (item.isDone) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                textDecoration = if (item.isDone) TextDecoration.LineThrough else null,
                modifier = Modifier.weight(1f).padding(horizontal = 6.dp),
            )
            IconButton(enabled = enabled, modifier = Modifier.focusRequester(deleteFocus), onClick = { onDelete(deleteFocus) }) {
                Icon(
                    painter = painterResource(R.drawable.ic_packing_trash),
                    contentDescription = "删除 $label",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
        HorizontalDivider(
            thickness = 1.dp,
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
            modifier = Modifier.padding(start = 16.dp),
        )
    }
}
