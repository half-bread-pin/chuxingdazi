package com.visualzyzy.chuxingdazi.ui.packing

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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
import kotlinx.coroutines.delay

/** 撤销条背景（原型深色条，亮/暗同款）。 */
private val UndoBarBg = Color(0xFF283734)

/**
 * S32 物资清单（路由 travel_supplies_list?tripId={tripId}）。
 * 顶栏/上下文/进度/新增/筛选固定，列表独立滚动；底部叠撤销条（5 秒，仅最近一次删除）。
 * 输入与键盘：进页 250ms 自动聚焦，离开页面收起；点击「＋ 添加」与 IME Done 走同一提交函数。
 */
@Composable
fun PackingListScreen(
    onClose: () -> Unit,
    viewModel: PackingListViewModel = hiltViewModel(),
) {
    val trip by viewModel.trip.collectAsStateWithLifecycle()
    val items by viewModel.items.collectAsStateWithLifecycle()
    val undo by viewModel.undo.collectAsStateWithLifecycle()

    var filter by rememberSaveable { mutableStateOf(PackingFilter.ALL) }
    var input by rememberSaveable { mutableStateOf("") }
    var pendingScrollId by remember { mutableStateOf<String?>(null) }

    val listState = rememberLazyListState()
    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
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

    fun submit() {
        // tripId 为空（深链/异常进入）时不要静默清空输入：提示并保留已输入内容
        if (viewModel.tripId.isBlank()) {
            android.widget.Toast.makeText(context, "行程信息缺失", android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        val raw = input
        if (raw.isBlank()) {
            focusRequester.requestFocus() // 空白不新增、不提示，保留焦点
            return
        }
        // 先同步清空输入再发起写库：连点第二击读到空串直接返回
        input = ""
        filter = PackingFilter.ALL
        viewModel.clearUndo()
        viewModel.addItem(raw)
        focusRequester.requestFocus()
    }

    LaunchedEffect(Unit) {
        delay(250)
        // 组合尚未挂载 FocusRequester 时忽略（导航转场中的极短窗口）
        runCatching { focusRequester.requestFocus() }
    }
    DisposableEffect(Unit) {
        onDispose { keyboard?.hide() }
    }
    LaunchedEffect(Unit) {
        viewModel.events.collect { msg ->
            android.widget.Toast.makeText(context, msg, android.widget.Toast.LENGTH_SHORT).show()
        }
    }
    LaunchedEffect(Unit) {
        viewModel.addedIds.collect { pendingScrollId = it }
    }
    LaunchedEffect(pendingScrollId, visibleItems) {
        val id = pendingScrollId ?: return@LaunchedEffect
        val index = visibleItems.indexOfFirst { it.id == id }
        if (index >= 0) {
            listState.animateScrollToItem(index)
            pendingScrollId = null
        }
    }
    // 撤销条 5 秒自动关闭；token 递增保证旧计时器不会清掉下一次删除
    LaunchedEffect(undo?.token) {
        val token = undo?.token ?: return@LaunchedEffect
        delay(5_000)
        viewModel.clearUndo(token)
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
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "返回",
                    modifier = Modifier.size(26.dp).clip(CircleShape).clickable(onClick = onClose),
                )
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = "物资清单",
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold,
                    lineHeight = 22.sp,
                    maxLines = 1,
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
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        text = "准备进度",
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                        color = Color.White.copy(alpha = 0.85f),
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = "$done",
                        fontSize = 24.sp,
                        lineHeight = 28.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                    )
                    Text(
                        text = " / $total",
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
                        input = NameLimit.clampTo(it, PACKING_NAME_MAX_WIDTH, "物资名称最多100个汉字")
                    },
                    singleLine = true,
                    textStyle = TextStyle(
                        fontSize = 14.sp,
                        lineHeight = 20.sp,
                        color = MaterialTheme.colorScheme.onSurface,
                    ),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { submit() }),
                    modifier = Modifier
                        .weight(1f)
                        .height(44.dp)
                        .focusRequester(focusRequester),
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
                    onClick = { submit() },
                    shape = RoundedCornerShape(9.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Primary, contentColor = Color.White),
                    contentPadding = PaddingValues(horizontal = 15.dp, vertical = 0.dp),
                    modifier = Modifier.height(44.dp),
                ) {
                    Text(text = "＋ 添加", fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium)
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // 筛选栏：数量恒为全量统计
            Row(
                horizontalArrangement = Arrangement.spacedBy(19.dp),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            ) {
                PackingFilterTab("全部", total, filter == PackingFilter.ALL) {
                    filter = PackingFilter.ALL
                    viewModel.clearUndo()
                }
                PackingFilterTab("待确认", pending, filter == PackingFilter.PENDING) {
                    filter = PackingFilter.PENDING
                    viewModel.clearUndo()
                }
                PackingFilterTab("已确认", done, filter == PackingFilter.DONE) {
                    filter = PackingFilter.DONE
                    viewModel.clearUndo()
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
                if (visibleItems.isEmpty()) {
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
                                text = "这个筛选下暂时没有物品",
                                fontSize = 12.sp,
                                lineHeight = 16.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                items(visibleItems, key = { it.id }) { item ->
                    PackingRow(
                        item = item,
                        onToggle = { viewModel.setDone(item, it) },
                        onDelete = { viewModel.deleteItem(item) },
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
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        onClick = { viewModel.undoDelete() },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    ) {
                        Text(text = "撤销", fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Bold, color = PrimaryBright)
                    }
                }
            }
        }
    }
}

/** 筛选页签：选中主色 + 18dp 下划线；数量为全量统计；触控高度 ≥48dp 并暴露 Tab/selected 语义。 */
@Composable
private fun PackingFilterTab(label: String, count: Int, selected: Boolean, onClick: () -> Unit) {
    val color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = Modifier
            .heightIn(min = 48.dp)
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
    onToggle: (Boolean) -> Unit,
    onDelete: () -> Unit,
) {
    val primary = MaterialTheme.colorScheme.primary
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
                    .toggleable(value = item.isDone, role = Role.Checkbox, onValueChange = onToggle)
                    .semantics { contentDescription = "确认 ${item.name}" },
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
            IconButton(onClick = onDelete) {
                Icon(
                    painter = painterResource(R.drawable.ic_packing_trash),
                    contentDescription = "删除 ${item.name}",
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
