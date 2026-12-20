package com.visualzyzy.chuxingdazi.ui.category

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.visualzyzy.chuxingdazi.data.db.entity.CategoryEntity
import com.visualzyzy.chuxingdazi.data.model.FieldDef
import com.visualzyzy.chuxingdazi.data.model.FieldSchemaCodec
import com.visualzyzy.chuxingdazi.ui.common.IconGridSections
import kotlinx.coroutines.flow.StateFlow

@Composable
fun CategoryManageScreen(
    onClose: () -> Unit,
    draftColorFlow: StateFlow<String>,
    onConsumeDraftColor: () -> Unit,
    onPickDraftColor: (categoryId: String?, initialHex: String, expectedVersion: Long?) -> Unit,
) {
    val viewModel: CategoryManageViewModel = hiltViewModel()

    val categories by viewModel.categories.collectAsStateWithLifecycle()
    val places by viewModel.places.collectAsStateWithLifecycle()
    val editor by viewModel.editor.collectAsStateWithLifecycle()
    val feedback by viewModel.feedback.collectAsStateWithLifecycle()
    val draft = editor
    val baseline = draft?.baseline
    val conflict = draft?.issue as? CategoryEditorIssue.Conflict
    var showDeleteConfirm by remember(baseline) { mutableStateOf(false) }
    var nameConflict by remember(baseline, draft?.name) { mutableStateOf(false) }
    var nameCheckFailed by remember(baseline, draft?.name) { mutableStateOf(false) }
    var showAddFieldDialog by remember(baseline) { mutableStateOf(false) }
    var pendingDeleteField by remember(baseline) { mutableStateOf<FieldDef?>(null) }

    val draftColor by draftColorFlow.collectAsStateWithLifecycle()
    LaunchedEffect(draftColor) {
        if (draftColor.isNotBlank()) {
            viewModel.acceptColorResult(draftColor)
            onConsumeDraftColor()
        }
    }

    LaunchedEffect(draft?.name, baseline) {
        val name = draft?.name?.trim().orEmpty()
        if (name.isNotEmpty() && name != baseline?.name) {
            try {
                nameConflict = viewModel.isNameTaken(name, baseline?.id)
            } catch (cancel: kotlinx.coroutines.CancellationException) {
                throw cancel
            } catch (_: Exception) {
                nameCheckFailed = true
            }
        }
    }

    // BoxWithConstraints（2026-11-19）：编辑面板限高 = 容器高 − 状态栏——98 图标网格全展开时
    // 面板内容比屏幕还高，底锚 + 无限高的旧实现会把面板顶进（甚至顶出）状态栏区域；
    // 限高后超出的部分走面板自身 verticalScroll。
    androidx.compose.foundation.layout.BoxWithConstraints(
        modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background),
    ) {
        val statusInsetPx = androidx.compose.foundation.layout.WindowInsets.statusBars
            .getTop(androidx.compose.ui.platform.LocalDensity.current)
        val panelMaxHeightDp = with(androidx.compose.ui.platform.LocalDensity.current) {
            maxHeight - (statusInsetPx.toDp())
        }
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                // R12（第七轮）：避让系统导航栏（三键/手势自适应——WindowInsets.navigationBars）
                .navigationBarsPadding(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onClose) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                }
                Text(
                    text = "分类管理",
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    modifier = Modifier.weight(1f).semantics { heading() },
                )
                Spacer(modifier = Modifier.width(48.dp))
            }
            // R13（第七轮）：说明文案移到顶部（原底部文案），底部说明删除
            Text(
                text = "内置分类可以改图标/颜色/名称，不可删除",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
            Spacer(modifier = Modifier.height(10.dp))
            feedback?.let { message ->
                Text(message, modifier = Modifier.padding(horizontal = 16.dp).semantics { liveRegion = LiveRegionMode.Polite })
            }

            // 分类列表卡片（§6 S09 布局 3）
            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(11.dp),
            ) {
                items(categories, key = { it.id }) { category ->
                    val count = places.count { it.categoryId == category.id }
                    val fieldCount = FieldSchemaCodec.decode(category.fieldSchema).size
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surface,
                        tonalElevation = 1.dp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                viewModel.openEditor(category)
                            },
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(38.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(parseCategoryColorSafe(category.color)),
                                contentAlignment = Alignment.Center,
                            ) {
                                CategoryIcon(category.iconKey, 22.dp)
                            }
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = category.name,
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight(600),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (category.isBuiltin) {
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(
                                            text = "内置",
                                            fontSize = 9.5.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(4.dp))
                                                .background(MaterialTheme.colorScheme.surfaceVariant)
                                                .padding(horizontal = 5.dp, vertical = 2.dp),
                                        )
                                    }
                                }
                                Text(
                                    text = "$count 个点位 · $fieldCount 个字段",
                                    fontSize = 11.5.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = null,
                                modifier = Modifier
                                    .size(18.dp)
                                    .rotate(180f),
                                tint = MaterialTheme.colorScheme.outline,
                            )
                        }
                    }
                }
                // ＋ 新建自定义分类（§6 S09 布局 4）
                // R15/R16（第七轮）：只打开未落库草稿面板；点「保存」才创建（R15）
                item {
                    androidx.compose.material3.TextButton(onClick = { viewModel.startCreating() }) {
                        Text(text = "＋ 新建自定义分类", color = MaterialTheme.colorScheme.primary)
                    }
                }
            }
        }

        // 底部编辑面板（§6 S09 布局 5）：编辑已有 与 新建草稿 共用同一形态
        // R16：新建时无垃圾桶，保存占一整行
        if (draft != null) {
            val panelTitle = baseline?.let { "编辑分类「${it.name}」" } ?: "新建自定义分类"
            Dialog(
                onDismissRequest = viewModel::closeEditor,
                properties = DialogProperties(
                    usePlatformDefaultWidth = false,
                    dismissOnBackPress = !draft.saving,
                    dismissOnClickOutside = !draft.saving,
                ),
            ) {
                val window = (LocalView.current.parent as? DialogWindowProvider)?.window
                SideEffect { window?.setGravity(android.view.Gravity.BOTTOM) }
            Surface(
                shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
                color = MaterialTheme.colorScheme.surface,
                shadowElevation = 8.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = panelMaxHeightDp)
                    .semantics { paneTitle = panelTitle },
            ) {
                val panelScrollState = rememberScrollState()
                Column(
                    modifier = Modifier
                        .verticalScroll(panelScrollState)
                        .padding(16.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(panelTitle, modifier = Modifier.weight(1f).semantics { heading() }, fontWeight = FontWeight.SemiBold)
                        IconButton(onClick = viewModel::closeEditor, enabled = !draft.saving) {
                            Icon(Icons.Filled.Close, contentDescription = "关闭分类编辑")
                        }
                    }
                        OutlinedTextField(
                            value = draft.name,
                            onValueChange = { name ->
                                viewModel.editDraft { it.copy(name = com.visualzyzy.chuxingdazi.ui.common.NameLimit.clamp(name)) }
                            },
                            readOnly = draft.saving,
                            singleLine = true,
                            label = { Text("分类名称") },
                            isError = nameConflict,
                            shape = RoundedCornerShape(11.dp),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    if (nameConflict || nameCheckFailed) {
                        Text(
                            text = if (nameConflict) "已有同名分类" else "无法预先检查名称，保存时将重新校验",
                            fontSize = 11.5.sp,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(top = 4.dp).semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }
                    Spacer(modifier = Modifier.height(12.dp))

                    // 图标网格：40 个（§6 S09：6 列，选中青蓝描边）
                    Text(
                        text = "图标与颜色 · 选一个一眼能认出来的图标",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    // 第十一轮（2026-11-11）：98 图标按前缀分组显示（组标题 + 6 列网格，
                    // 与图标选择对话框共用同一组件）；整块随面板自身的 verticalScroll 滚动
                    IconGridSections(
                        selectedKey = draft.iconKey,
                        onSelect = { icon -> viewModel.editDraft { it.copy(iconKey = icon) } },
                        scrollState = panelScrollState, // 第十六轮：组名胶囊锚点滚动
                    )
                    Spacer(modifier = Modifier.height(12.dp))

                    // 颜色行（§6 S09：26dp 色圆 + Hex + 调整›）
                    // R14（第七轮）：「颜色」→「图标背景颜色」
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(text = "图标背景颜色", fontSize = 14.sp, modifier = Modifier.weight(1f))
                        Box(
                            modifier = Modifier
                                .size(26.dp)
                                .clip(CircleShape)
                                .background(parseCategoryColorSafe(draft.color))
                                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = draft.color,
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        TextButton(
                            enabled = !draft.saving && conflict == null,
                            onClick = {
                                onPickDraftColor(baseline?.id, draft.color, baseline?.updatedAt)
                            },
                        ) { Text("调整颜色") }
                    }
                    Text(
                        text = when {
                            draft.colorSaved -> "颜色已保存，关闭分类编辑也会保留。"
                            baseline == null -> "当前颜色会随新分类一起保存。"
                            else -> "调整已有分类颜色时，可在选色页直接保存。"
                        },
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                    Spacer(modifier = Modifier.height(12.dp))

                    // 模板字段增删（字段模板升级 §3.4，2026-11-21）：内置与自定义分类同等开放
                    //（seed 幂等规则「分类行存在永不碰 schema」保证删掉的内置字段不会被加回）。
                    // 原「v1 只读」展示块废除。
                    val fields = draft.fields
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "模板字段（${fields.size} 个）",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(enabled = !draft.saving, onClick = { showAddFieldDialog = true }) {
                            Text("＋ 添加字段")
                        }
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    fields.forEach { def ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(text = def.label, fontSize = 13.sp)
                                Text(
                                    text = "${fieldTypeLabel(def.type)} · 非必填",
                                    fontSize = 11.sp,
                                    lineHeight = 14.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            TextButton(
                                enabled = !draft.saving,
                                onClick = { pendingDeleteField = def },
                                modifier = Modifier.semantics { contentDescription = "删除字段 ${def.label}" },
                            ) { Text("删除", color = MaterialTheme.colorScheme.error) }
                        }
                        Spacer(modifier = Modifier.height(2.dp))
                    }
                    Spacer(modifier = Modifier.height(10.dp))

                    val issue = draft.issue
                    if (issue is CategoryEditorIssue.Message) {
                        Text(text = issue.text, color = MaterialTheme.colorScheme.error, modifier = Modifier.semantics {
                            liveRegion = LiveRegionMode.Polite
                        })
                    }
                    if (conflict != null) {
                        CategoryConflictNotice(
                            latest = conflict.latest,
                            loadLatest = viewModel::loadLatestCategory,
                        )
                    }
                    LaunchedEffect(issue) {
                        if (issue != null) panelScrollState.animateScrollTo(panelScrollState.maxValue)
                    }

                    // 保存 + 删除（仅编辑已有自定义分类；新建草稿 = 保存占整行，R16）
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (baseline != null && !baseline.isBuiltin) {
                            IconButton(
                                enabled = !draft.saving && conflict == null,
                                onClick = { showDeleteConfirm = true },
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Delete,
                                    contentDescription = "删除分类",
                                    tint = MaterialTheme.colorScheme.error,
                                )
                            }
                            Spacer(modifier = Modifier.width(10.dp))
                        }
                        val canSave = !draft.saving && conflict == null && !nameConflict && draft.name.isNotBlank()
                        Button(
                            enabled = canSave,
                            onClick = viewModel::saveEditor,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(if (draft.saving) "处理中…" else "保存分类")
                        }
                    }
                    Spacer(modifier = Modifier.navigationBarsPadding())
                }
            }
            }
        }

        // 添加模板字段对话框（字段模板升级 §3.4；与点位自定义字段共用同一组件）
        if (showAddFieldDialog && draft != null) {
            com.visualzyzy.chuxingdazi.ui.common.AddCustomFieldDialog(
                existingLabels = draft.fields.map { it.label }.toSet(),
                onDismiss = { showAddFieldDialog = false },
                onConfirm = { def ->
                    val templateField = def.copy(key = FieldSchemaCodec.newTemplateFieldKey())
                    viewModel.editDraft { it.copy(fields = it.fields + templateField) }
                    showAddFieldDialog = false
                },
            )
        }

        // 删除模板字段确认（§3.4：落库时同事务清该分类全部点位的对应值）
        pendingDeleteField?.let { def ->
            AlertDialog(
                onDismissRequest = { pendingDeleteField = null },
                title = { Text(text = "删除字段「${def.label}」？", fontSize = 16.sp, fontWeight = FontWeight.SemiBold) },
                text = {
                    Text(
                        text = "此操作会从草稿移除字段。保存分类时可先核对待清理的点位和字段值数量。",
                        fontSize = 13.sp,
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        viewModel.editDraft { it.copy(fields = it.fields.filter { field -> field.key != def.key }) }
                        pendingDeleteField = null
                    }) { Text(text = "删除", color = MaterialTheme.colorScheme.error) }
                },
                dismissButton = { TextButton(onClick = { pendingDeleteField = null }) { Text("取消") } },
            )
        }

        draft?.deletionImpact?.let { impact ->
            AlertDialog(
                onDismissRequest = viewModel::cancelFieldDeletionImpact,
                title = { Text("保存模板字段删除？") },
                text = {
                    Text(if (impact.droppedValueCount > 0) {
                        "保存后会清理 ${impact.placeCount} 个点位里的 ${impact.droppedValueCount} 个字段值。"
                    } else {
                        "保存后会移除所选模板字段，目前没有需要清理的已填值。"
                    })
                },
                confirmButton = { TextButton(onClick = viewModel::confirmFieldDeletionImpact) { Text("确认保存") } },
                dismissButton = { TextButton(onClick = viewModel::cancelFieldDeletionImpact) { Text("返回草稿") } },
            )
        }

        // 删除确认（§6 S09：点位置回其他 + 二次确认）
        if (showDeleteConfirm && baseline != null) {
            val count = places.count { it.categoryId == baseline.id }
            AlertDialog(
                onDismissRequest = { showDeleteConfirm = false },
                title = { Text(text = "删除「${baseline.name}」？") },
                text = {
                    Text(
                        text = if (count > 0) {
                            "它名下的 $count 个点位会回落到「其他」，并清理该分类模板的字段值。"
                        } else {
                            "删除后其颜色会被释放。"
                        },
                        fontSize = 13.sp,
                    )
                },
                confirmButton = {
                    Text(
                        text = "删除",
                        color = MaterialTheme.colorScheme.error,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.clickable {
                            showDeleteConfirm = false
                            viewModel.deleteCustom()
                        }.padding(8.dp),
                    )
                },
                dismissButton = {
                    Text(
                        text = "取消",
                        modifier = Modifier.clickable { showDeleteConfirm = false }.padding(8.dp),
                    )
                },
            )
        }
    }
}

@Composable
private fun CategoryConflictNotice(latest: CategoryEntity?, loadLatest: () -> Unit) {
    Text(
        text = if (latest == null) "分类已被删除，草稿仍保留。" else "分类已被其他操作修改，草稿仍保留。",
        color = MaterialTheme.colorScheme.error,
    )
    if (latest != null) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            CategoryIconTinted(latest.iconKey, 20.dp, parseCategoryColorSafe(latest.color))
            Spacer(modifier = Modifier.width(6.dp))
            Text("最新分类 · ${latest.name} · ${latest.color}")
        }
        val fields = remember(latest.fieldSchema) { FieldSchemaCodec.decode(latest.fieldSchema) }
        Text(
            if (fields.isEmpty()) "最新模板无字段"
            else fields.joinToString("、", prefix = "最新模板字段 · ") { "${it.label}（${fieldTypeLabel(it.type)}）" },
            fontSize = 12.sp,
        )
        TextButton(onClick = loadLatest) { Text("舍弃草稿并载入最新分类") }
    }
}

/** 列表行 / 面板色块图标（按分类色 tint，浅背景也可见）。 */
@Composable
private fun CategoryIcon(iconKey: String, size: androidx.compose.ui.unit.Dp) {
    CategoryIconTinted(iconKey, size, null)
}

@Composable
private fun CategoryIconTinted(iconKey: String, size: androidx.compose.ui.unit.Dp, tint: Color?) {
    val context = LocalContext.current
    val id = remember(iconKey) {
        context.resources.getIdentifier("ic_cat_$iconKey", "drawable", context.packageName)
    }
    if (id != 0) {
        Image(
            painter = painterResource(id),
            contentDescription = null,
            colorFilter = tint?.let { androidx.compose.ui.graphics.ColorFilter.tint(it) },
            modifier = Modifier.size(size),
        )
    }
}

private fun parseCategoryColorSafe(hex: String?): Color =
    runCatching { Color(android.graphics.Color.parseColor(hex ?: "#64748B")) }.getOrDefault(Color(0xFF64748B))

/** 模板字段类型中文名（S09 面板字段行副标题用；与添加对话框的 9 项白名单一致）。 */
private fun fieldTypeLabel(type: com.visualzyzy.chuxingdazi.data.model.FieldType): String =
    when (type) {
        com.visualzyzy.chuxingdazi.data.model.FieldType.TEXT -> "文本"
        com.visualzyzy.chuxingdazi.data.model.FieldType.LONG_TEXT -> "长文本"
        com.visualzyzy.chuxingdazi.data.model.FieldType.NUMBER -> "数字"
        com.visualzyzy.chuxingdazi.data.model.FieldType.MONEY -> "金额"
        com.visualzyzy.chuxingdazi.data.model.FieldType.TEL -> "电话"
        com.visualzyzy.chuxingdazi.data.model.FieldType.URL -> "链接"
        com.visualzyzy.chuxingdazi.data.model.FieldType.DATETIME -> "日期时间"
        com.visualzyzy.chuxingdazi.data.model.FieldType.TIME_RANGE -> "时间段"
        com.visualzyzy.chuxingdazi.data.model.FieldType.BUSINESS_HOURS -> "营业时间"
    }
