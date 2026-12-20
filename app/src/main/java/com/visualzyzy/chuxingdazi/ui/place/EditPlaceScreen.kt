package com.visualzyzy.chuxingdazi.ui.place

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.selection.toggleable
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.visualzyzy.chuxingdazi.data.db.entity.PlaceEntity
import com.visualzyzy.chuxingdazi.data.model.FieldSchemaCodec
import com.visualzyzy.chuxingdazi.data.model.FieldValuesCodec
import com.visualzyzy.chuxingdazi.data.model.excludingCustomFieldKeys
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * 保存点位的提交闸门：同一时刻只允许一次保存，重复点击被忽略；成功或失败后调用 [finish] 恢复可提交。
 */
internal class PlaceSaveSubmitState {
    var saving by mutableStateOf(false)
        private set

    fun tryBegin(): Boolean {
        if (saving) return false
        saving = true
        return true
    }

    fun finish() {
        saving = false
    }
}

/**
 * S08 编辑点位：名称 / 分类方块 / 地址块（调整→S06）/ 分类专属字段区（数据驱动）/
 * 加入清单 chips / 备注 / 底部保存。切换分类时已填的同 key 字段值保留。
 *
 * 分类横排使用与 S05 添加点位 / S06 添加卡片同一组件
 * （CategorySelectorRow：56dp 方块、分类色图标、横滚、＋新建块）——横滚，不截断为固定数量。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EditPlaceScreen(
    onClose: () -> Unit,
    onAdjustCoords: (placeId: String) -> Unit,
    // 新建分类「新建颜色」：S18 草稿调色回传（savedStateHandle 链，与 S09 同语义）
    draftColorFlow: kotlinx.coroutines.flow.StateFlow<String>? = null,
    onConsumeDraftColor: () -> Unit = {},
    onPickDraftColor: (initialHex: String) -> Unit = {},
    onSaved: () -> Unit = onClose,
) {
    val viewModel: EditPlaceViewModel = hiltViewModel()
    val scope = rememberCoroutineScope()
    val density = androidx.compose.ui.platform.LocalDensity.current

    val place by viewModel.place.collectAsStateWithLifecycle()
    val categories by viewModel.categories.collectAsStateWithLifecycle()
    val allLists by viewModel.allLists.collectAsStateWithLifecycle()

    val saveState by viewModel.saveState.collectAsStateWithLifecycle()
    val savingPlace = saveState == PlaceSaveState.Saving
    val pendingLists = saveState as? PlaceSaveState.ListsPending
    val saveFailure = saveState as? PlaceSaveState.Failed
    var formError by remember { mutableStateOf<String?>(null) }
    var separateSaveFeedback by remember { mutableStateOf<String?>(null) }

    val draft = viewModel.draft
    val loaded = draft.base.value != null
    var loadFailed by remember { mutableStateOf(false) }
    var loadAttempt by remember { mutableStateOf(0) }
    var basePlace by draft.base
    var nameInput by draft.name
    var selectedCategoryId by draft.categoryId
    var noteInput by draft.note
    val fieldInputs = draft.fields
    var customDefs by draft.customDefs
    var selectedListIds by draft.selectedLists
    var originalListIds by draft.originalLists
    var customIconKey by draft.icon
    var showIconPicker by remember { mutableStateOf(false) }
    var visitedInput by draft.visited
    var showDeleteConfirm by remember { mutableStateOf(false) }
    var deleteImpactText by remember { mutableStateOf("") }
    var deleteImpactLoaded by remember { mutableStateOf(false) }
    var showDiscardConfirm by remember { mutableStateOf(false) }
    var showNewListDialog by remember { mutableStateOf(false) }
    // 新建分类（与添加卡片同操作）：rememberSaveable——去 S18 调色跨页往返恢复
    var showNewCategoryDialog by rememberSaveable { mutableStateOf(false) }
    var pendingCustomColor by remember { mutableStateOf<String?>(null) }
    var categoryError by remember { mutableStateOf<String?>(null) }
    val createCategorySubmit = remember { PlaceSaveSubmitState() }
    val draftColor = draftColorFlow?.collectAsStateWithLifecycle(initialValue = "")?.value
    LaunchedEffect(draftColor) {
        if (!draftColor.isNullOrBlank()) {
            pendingCustomColor = draftColor
            onConsumeDraftColor()
        }
    }

    // 分类横排滚动：进入时把选中分类滚进视野 + 新建分类后滚到行末（与 S06 同行为）
    val categoryScrollState = rememberScrollState()
    var pendingScrollToEnd by remember { mutableStateOf(false) }
    LaunchedEffect(categories.size, pendingScrollToEnd) {
        if (pendingScrollToEnd && categories.isNotEmpty()) {
            categoryScrollState.animateScrollTo(categoryScrollState.maxValue)
            pendingScrollToEnd = false
        }
    }
    var initialCategoryScrollDone by remember { mutableStateOf(false) }
    LaunchedEffect(categories.isNotEmpty(), selectedCategoryId) {
        if (!initialCategoryScrollDone && categories.isNotEmpty() && selectedCategoryId != null) {
            initialCategoryScrollDone = true
            androidx.compose.runtime.withFrameNanos { }
            val target = com.visualzyzy.chuxingdazi.ui.common.categoryRowScrollTargetPx(
                categories, selectedCategoryId!!, density,
            )
            if (target != null) {
                categoryScrollState.scrollTo(target.coerceIn(0, categoryScrollState.maxValue))
            }
        }
    }

    // 把点位行装进表单：进入页面时装一次（S06 调整模式保存回来时 place Flow 自动刷新，
    // 但不覆盖用户正在编辑的内容）；保存冲突后保留用户草稿，不重填表单。
    suspend fun loadForm(p: PlaceEntity) {
        val listIds = viewModel.memberListIds()
        viewModel.onFormLoaded(p)
        nameInput = p.name
        selectedCategoryId = p.categoryId
        noteInput = p.note.orEmpty()
        originalListIds = listIds
        selectedListIds = listIds
        fieldInputs.clear()
        FieldValuesCodec.decode(p.fieldValues).forEach { (key, element) ->
            fieldInputs[key] = FieldValuesCodec.toTextInput(element)
        }
        customDefs = com.visualzyzy.chuxingdazi.data.model.FieldSchemaCodec.decode(p.customSchema)
        customIconKey = p.iconKey
        visitedInput = p.visited
        basePlace = p
    }

    LaunchedEffect(place?.id, loadAttempt) {
        val p = place ?: return@LaunchedEffect
        if (loaded) return@LaunchedEffect
        try {
            loadFailed = false
            loadForm(p)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            loadFailed = true
        }
    }

    val selectedCategory = categories.firstOrNull { it.id == selectedCategoryId }
    val initial = basePlace
    val dirty = initial != null && (
        nameInput != initial.name ||
            selectedCategoryId != initial.categoryId ||
            noteInput != initial.note.orEmpty() ||
            customIconKey.orEmpty() != initial.iconKey.orEmpty() ||
            visitedInput != initial.visited ||
            selectedListIds != originalListIds ||
            customDefs != FieldSchemaCodec.decode(initial.customSchema) ||
            fieldInputs.filterValues { it.isNotBlank() } != FieldValuesCodec.decode(initial.fieldValues)
                .mapValues { FieldValuesCodec.toTextInput(it.value) }
                .filterValues { it.isNotBlank() }
        )

    fun requestClose() {
        if (savingPlace || saveState == PlaceSaveState.Saved) return
        if (dirty || pendingLists != null) showDiscardConfirm = true else onClose()
    }
    BackHandler { requestClose() }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        // 顶部导航：取消 / 编辑点位 / 保存（S08 布局 1）
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = { requestClose() }, enabled = !savingPlace) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
            }
            Text(
                text = "编辑点位",
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
                modifier = Modifier.weight(1f).semantics { heading() },
            )
            Spacer(modifier = Modifier.width(48.dp))
        }
        Spacer(modifier = Modifier.height(4.dp))

        if (savingPlace || saveState == PlaceSaveState.Saved || pendingLists != null || !loaded || place == null) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val status = when {
                    savingPlace -> "正在保存点位…"
                    saveState == PlaceSaveState.Saved -> "点位已保存"
                    pendingLists?.placeMissing == true -> "点位已被删除，清单归属未同步"
                    pendingLists != null -> "点位已保存，但清单归属未同步"
                    loadFailed -> "无法读取点位的清单归属"
                    loaded -> "点位已被删除"
                    else -> "正在读取点位…"
                }
                Text(status, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                if (loadFailed) {
                    TextButton(onClick = { loadAttempt++ }) { Text("重新读取") }
                }
                if (pendingLists != null) {
                    if (pendingLists.readFailed) Text("暂时无法读取当前清单归属。")
                    val listNames = allLists.associate { it.id to it.name }
                    for (change in pendingLists.completed) {
                        val name = listNames[change.listId] ?: "已不可用的清单"
                        Text(if (change.add) "已加入「$name」" else "已移出「$name」")
                    }
                    for (change in pendingLists.remaining) {
                        val name = listNames[change.listId] ?: "已不可用的清单"
                        Text(if (change.add) "待确认加入「$name」" else "待确认移出「$name」")
                    }
                    if (!pendingLists.placeMissing) {
                        TextButton(onClick = { viewModel.retryLists(onSaved) }) {
                            Text("重查并重试未完成的清单")
                        }
                    }
                }
            }
        } else {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp),
            ) {
                // 名称（S08 布局 2）
                OutlinedTextField(
                    value = nameInput,
                    onValueChange = { nameInput = com.visualzyzy.chuxingdazi.ui.common.NameLimit.clamp(it) },
                    singleLine = true,
                    shape = RoundedCornerShape(13.dp),
                    label = { Text("地点名称") },
                    isError = saveFailure?.nameError == true || nameInput.isBlank(),
                    supportingText = if (nameInput.isBlank()) {
                        { Text("请填写地点名称") }
                    } else {
                        null
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(modifier = Modifier.height(14.dp))

                // 分类：横排方块（与 S05/S06 同一组件——横滚 + ＋新建）
                Text(
                    text = "分类",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.semantics { heading() },
                )
                Spacer(modifier = Modifier.height(6.dp))
                com.visualzyzy.chuxingdazi.ui.common.CategorySelectorRow(
                    categories = categories,
                    selectedId = selectedCategoryId.orEmpty(),
                    onSelect = { selectedCategoryId = it },
                    onNewCategory = {
                        categoryError = null
                        showNewCategoryDialog = true
                    },
                    scrollState = categoryScrollState,
                )
                if (selectedCategoryId != basePlace?.categoryId) {
                    Text(
                        "更换分类会更新分类模板。新分类中没有对应字段的旧模板值将被移除。",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(modifier = Modifier.height(14.dp))

                // 图标行：跟随分类 / 自定义图标
                val iconCategory = selectedCategory
                com.visualzyzy.chuxingdazi.ui.common.PlaceIconRow(
                    categoryColorHex = iconCategory?.color,
                    categoryIconKey = iconCategory?.iconKey,
                    customIconKey = customIconKey,
                    onPick = { showIconPicker = true },
                )
                Spacer(modifier = Modifier.height(14.dp))

                // 地址块：浅灰 + 坐标 + 调整（S08 布局 4）
                Surface(
                    shape = RoundedCornerShape(13.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "地址",
                                fontSize = 12.sp,
                                modifier = Modifier.semantics { heading() },
                            )
                            Text(text = place?.address?.takeIf { it.isNotBlank() } ?: "暂无地址", fontSize = 13.sp)
                            place?.let {
                                Text(
                                    text = "%.4f, %.4f · GCJ02".format(it.lat, it.lng),
                                    fontSize = 10.5.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.clearAndSetSemantics {},
                                )
                            }
                        }
                        TextButton(onClick = { onAdjustCoords(viewModel.placeId) }) { Text("调整地址") }
                    }
                }
                Spacer(modifier = Modifier.height(14.dp))

                // 分类专属字段区（S08 布局 5）：切换分类立即重渲染（保留同 key 已填值）
                // 空模板（如「其他」）不渲染「来自分类模板」的空块（与 S06/S05b 一致）
                if (selectedCategory != null) {
                    val schema = FieldSchemaCodec.decode(selectedCategory.fieldSchema).excludingCustomFieldKeys(customDefs)
                    if (schema.isNotEmpty()) {
                    Text(
                        text = "${selectedCategory.name}信息 · 来自「${selectedCategory.name}」分类模板",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.semantics { heading() },
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    schema.chunked(2).forEach { rowDefs ->
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            rowDefs.forEach { def ->
                                com.visualzyzy.chuxingdazi.ui.common.TemplateFieldCell(
                                    def = def,
                                    value = fieldInputs[def.key].orEmpty(),
                                    onValueChange = { fieldInputs[def.key] = it },
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            if (rowDefs.size == 1) Spacer(modifier = Modifier.weight(1f))
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                    }
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                }

                // 点位自定义字段区：分类模板字段之后、加入清单之前
                com.visualzyzy.chuxingdazi.ui.common.CustomFieldsSection(
                    defs = customDefs,
                    templateLabels = (selectedCategory?.let { FieldSchemaCodec.decode(it.fieldSchema) } ?: emptyList())
                        .map { it.label }
                        .toSet(),
                    values = fieldInputs,
                    onValueChange = { key, value ->
                        if (value.isBlank()) fieldInputs.remove(key) else fieldInputs[key] = value
                    },
                    onDefsChanged = { customDefs = it },
                )
                Spacer(modifier = Modifier.height(14.dp))

                // 加入清单：多选 chips + ＋新建（S08 布局 6）
                Text(
                    text = "加入清单",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.semantics { heading() },
                )
                val membershipText = if (selectedListIds.isEmpty()) "未加入任何清单" else "已选择 ${selectedListIds.size} 个清单"
                Text(membershipText, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                separateSaveFeedback?.let {
                    Text(it, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }, fontSize = 12.sp)
                }
                Spacer(modifier = Modifier.height(6.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    allLists.forEach { list ->
                        val selected = list.id in selectedListIds
                        Text(
                            text = list.name,
                            fontSize = 12.sp,
                            color = if (selected) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(
                                    if (selected) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.surfaceVariant
                                    },
                                )
                                .toggleable(selected, role = Role.Checkbox) { checked ->
                                    selectedListIds = if (checked) selectedListIds + list.id else selectedListIds - list.id
                                }
                                .padding(horizontal = 12.dp, vertical = 16.dp),
                        )
                    }
                    Text(
                        text = "新建清单",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.08f))
                            .clickable(role = Role.Button) { showNewListDialog = true }
                            .padding(horizontal = 12.dp, vertical = 16.dp),
                    )
                }
                Spacer(modifier = Modifier.height(14.dp))

                // 已到访开关：随「保存」统一落库
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .toggleable(visitedInput, role = Role.Switch) { visitedInput = it },
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(text = "已到访", fontSize = 13.5.sp)
                        Text(
                            text = "勾选后可被「只看未到访」筛选排除",
                            fontSize = 10.5.sp,
                            lineHeight = 13.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = visitedInput,
                        onCheckedChange = null,
                        modifier = Modifier.padding(vertical = 8.dp),
                    )
                }
                Spacer(modifier = Modifier.height(14.dp))

                // 备注：74dp 多行输入（S08 布局 7）
                OutlinedTextField(
                    value = noteInput,
                    onValueChange = { noteInput = it },
                    shape = RoundedCornerShape(13.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(74.dp),
                    label = { Text("备注") },
                    placeholder = { Text("想记点什么都可以（选填）", fontSize = 13.sp) },
                )
                Spacer(modifier = Modifier.height(14.dp))

                // 删除行：红底垃圾桶 + 影响说明
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .background(Color(0x1AB3382E), RoundedCornerShape(14.dp))
                            .clickable(role = Role.Button) {
                                showDeleteConfirm = true
                                deleteImpactLoaded = false
                                deleteImpactText = "正在统计影响…"
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Delete,
                            contentDescription = "删除点位",
                            tint = MaterialTheme.colorScheme.error,
                        )
                    }
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = "删除「${nameInput.ifBlank { "此点位" }}」会把它从所有清单移除；若它已在行程里排了时间，对应安排会一起删掉。",
                        fontSize = 11.sp,
                        lineHeight = 15.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                }
                Spacer(modifier = Modifier.height(16.dp))
            }

            val saveEnabled = nameInput.isNotBlank() && selectedCategory != null
            Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                (formError ?: saveFailure?.message)?.let { error ->
                    Text(
                        text = error,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier
                            .padding(bottom = 8.dp)
                            .semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .background(
                            if (saveEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                            RoundedCornerShape(14.dp),
                        )
                        .clickable(enabled = saveEnabled, role = Role.Button) {
                            val category = selectedCategory ?: return@clickable
                            val initialPlace = basePlace ?: return@clickable
                            formError = null
                            try {
                                val initialValues = FieldValuesCodec.decode(initialPlace.fieldValues)
                                val previousValues = if (category.id == initialPlace.categoryId) {
                                    initialValues
                                } else {
                                    val retainedCustomKeys = FieldSchemaCodec.decode(initialPlace.customSchema)
                                        .map { it.key }.intersect(customDefs.map { it.key })
                                    initialValues.filterKeys { it in retainedCustomKeys }
                                }
                                val schema = FieldSchemaCodec.decode(category.fieldSchema)
                                val valuesJson = FieldValuesCodec.fromTextInputs(
                                    schema.excludingCustomFieldKeys(customDefs) + customDefs,
                                    fieldInputs,
                                    previousValues,
                                )
                                viewModel.save(
                                    name = nameInput,
                                    categoryId = category.id,
                                    note = noteInput,
                                    fieldValuesJson = valuesJson,
                                    customSchemaJson = FieldSchemaCodec.encode(customDefs),
                                    iconKey = customIconKey,
                                    visited = visitedInput,
                                    selectedListIds = selectedListIds,
                                    originalListIds = originalListIds,
                                    onSaved = onSaved,
                                )
                            } catch (_: Exception) {
                                formError = "保存失败，请重试"
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "保存点位",
                        color = if (saveEnabled) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }

    if (showDiscardConfirm) {
        AlertDialog(
            onDismissRequest = { showDiscardConfirm = false },
            title = { Text(if (pendingLists != null) "退出点位编辑？" else "放弃修改？") },
            text = {
                val effect = when {
                    pendingLists != null -> "点位和已完成的清单改动已保存。退出会放弃尚未完成的清单改动。"
                    separateSaveFeedback != null -> "退出会放弃点位表单的修改。已创建的分类和清单会保留。"
                    else -> "退出后将不保存这次改动。"
                }
                Text(effect, fontSize = 13.sp)
            },
            confirmButton = {
                TextButton(onClick = {
                    showDiscardConfirm = false
                    onClose()
                }) {
                    Text(if (pendingLists != null) "退出" else "放弃修改", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDiscardConfirm = false }) { Text("继续编辑") }
            },
        )
    }

    // 图标选择对话框（与添加卡片同款组件）
    if (showIconPicker) {
        com.visualzyzy.chuxingdazi.ui.common.IconPickerDialog(
            currentKey = customIconKey,
            categoryIconKey = selectedCategory?.iconKey,
            categoryColorHex = selectedCategory?.color,
            onDismiss = { showIconPicker = false },
            onConfirm = { key ->
                customIconKey = key
                showIconPicker = false
            },
        )
    }

    // 删除确认（影响统计：清单数 + 行程安排数）
    if (showDeleteConfirm) {
        androidx.compose.runtime.LaunchedEffect(Unit) {
            val impact = viewModel.impactOfDelete()
            val listNames = viewModel.memberLists().map { it.name }
            deleteImpactText = buildString {
                append("「${place?.name.orEmpty()}」将从 ${listNames.size} 个清单移除")
                if (listNames.isNotEmpty()) append("（${listNames.joinToString("、")}）")
                if (impact.tripCount > 0) {
                    append("；并从 ${impact.tripCount} 个行程删除 ${impact.scheduleCount} 段安排")
                } else {
                    append("；它在行程里没有安排")
                }
                append("。此操作不可恢复。")
            }
            deleteImpactLoaded = true
        }
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            title = { Text(text = "删除「${place?.name.orEmpty()}」？") },
            text = { Text(text = deleteImpactText, fontSize = 13.sp) },
            confirmButton = {
                Text(
                    text = "删除",
                    color = if (deleteImpactLoaded) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.outline
                    },
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.clickable(enabled = deleteImpactLoaded) {
                        showDeleteConfirm = false
                        viewModel.deletePlace(onDone = onClose)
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

    if (showNewListDialog) {
        var newListName by remember { mutableStateOf("") }
        val createListSubmit = remember { PlaceSaveSubmitState() }
        val creatingList = createListSubmit.saving
        var listError by remember { mutableStateOf<String?>(null) }
        val dismiss = { if (!creatingList) showNewListDialog = false }
        AlertDialog(
            onDismissRequest = dismiss,
            title = { Text(text = "新建清单") },
            text = {
                Column {
                    Text("清单会立即创建。保存点位后才会加入新清单。", fontSize = 12.sp)
                    OutlinedTextField(
                        value = newListName,
                        onValueChange = {
                            newListName = com.visualzyzy.chuxingdazi.ui.common.NameLimit.clamp(it)
                            listError = null
                        },
                        label = { Text("清单名称") },
                        singleLine = true,
                        enabled = !creatingList,
                        isError = listError != null,
                        supportingText = listError?.let { error ->
                            { Text(error, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
                        },
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !creatingList && newListName.isNotBlank(),
                    onClick = createList@{
                        if (!createListSubmit.tryBegin()) return@createList
                        scope.launch {
                            try {
                                val created = viewModel.createList(newListName)
                                if (created != null) {
                                    selectedListIds = selectedListIds + created.id
                                    separateSaveFeedback = "已创建清单「${created.name}」。保存点位后加入清单。"
                                    showNewListDialog = false
                                } else {
                                    listError = "已有同名清单"
                                }
                            } catch (cancel: CancellationException) {
                                throw cancel
                            } catch (_: Exception) {
                                listError = "创建清单失败，请重试"
                            } finally {
                                createListSubmit.finish()
                            }
                        }
                    },
                ) { Text(if (creatingList) "创建中…" else "创建清单") }
            },
            dismissButton = {
                TextButton(enabled = !creatingList, onClick = dismiss) { Text("取消") }
            },
        )
    }

    // 新建分类（与 S05/S06 卡片同操作）：页内创建 + 自动选中 + 滚到行末
    if (showNewCategoryDialog) {
        com.visualzyzy.chuxingdazi.ui.common.NewCategoryDialog(
            onDismiss = { if (!createCategorySubmit.saving) showNewCategoryDialog = false },
            onCreate = createCategory@{ name, iconKey, color ->
                if (!createCategorySubmit.tryBegin()) return@createCategory
                categoryError = null
                scope.launch {
                    try {
                        val created = viewModel.createCategory(name, iconKey, color)
                        if (created == null) {
                            categoryError = "已有同名分类"
                        } else {
                            selectedCategoryId = created.id
                            separateSaveFeedback = "已创建分类「${created.name}」。保存点位后应用分类。"
                            showNewCategoryDialog = false
                            pendingScrollToEnd = true
                        }
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (_: Exception) {
                        categoryError = "创建分类失败，请重试"
                    } finally {
                        createCategorySubmit.finish()
                    }
                }
            },
            onPickCustomColor = { currentHex -> onPickDraftColor(currentHex) },
            pendingCustomColor = pendingCustomColor,
            onConsumeCustomColor = { pendingCustomColor = null },
            creationNotice = "分类会立即创建。保存点位后才会应用新分类。",
            createError = categoryError,
            creating = createCategorySubmit.saving,
        )
    }
}
