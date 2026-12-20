package com.visualzyzy.chuxingdazi.ui.search

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.visualzyzy.chuxingdazi.data.model.FieldSchemaCodec
import com.visualzyzy.chuxingdazi.data.model.FieldValuesCodec
import com.visualzyzy.chuxingdazi.data.tencent.SuggestionItem
import com.visualzyzy.chuxingdazi.ui.common.CategorySelectorRow
import com.visualzyzy.chuxingdazi.ui.common.IconPickerDialog
import com.visualzyzy.chuxingdazi.ui.common.NewCategoryDialog
import com.visualzyzy.chuxingdazi.ui.common.PlaceIconRow
import com.visualzyzy.chuxingdazi.ui.common.categoryRowScrollTargetPx
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * s05_add_point 添加点位（2026-11-19 新增独立全屏页）：
 * 原 S05b「为该位置添加标记」的屏内拖动浮层改为独立路由页（用户定调）——
 * 两条入口（S05b 底部信息卡 / 点击点位信息卡）都跳本页，元素与布局与原浮层一致：
 * 地址行 → 名称 → 分类 → 图标行 → 分类模板字段 → 备注 → 加入清单 → 取消/确认添加。
 *
 * 页面不使用系统状态栏与底部按键栏区域（statusBars/navigationBars padding）。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AddPointScreen(
    item: SuggestionItem,
    presetName: String,
    viewModel: SearchViewModel,
    draftColorFlow: StateFlow<String>,
    onConsumeDraftColor: () -> Unit,
    onPickDraftColor: (initialHex: String) -> Unit,
    onClose: () -> Unit,
    onAdded: (coords: DoubleArray) -> Unit,
    onOpenExisting: (String) -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current

    val categories by viewModel.categories.collectAsStateWithLifecycle()
    val allLists by viewModel.allLists.collectAsStateWithLifecycle()
    val places by viewModel.places.collectAsStateWithLifecycle()
    // places 未订阅前只有占位空列表；收到过实际点位数据后才以该流作为重复状态准绳。
    var placesLoaded by remember { mutableStateOf(false) }
    LaunchedEffect(places) {
        if (places.isNotEmpty()) placesLoaded = true
    }
    val draftId = rememberSaveable { UUID.randomUUID().toString() }
    val pointSave by viewModel.pointSave.collectAsStateWithLifecycle()
    val result = pointSave?.takeIf { it.first == draftId }?.second
    val saving = result == SearchPointSave.Saving
    val saved = result as? SearchPointSave.Saved

    var addCategoryId by rememberSaveable { mutableStateOf("other") }
    var addListIds by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    var listNamesAtSave by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    var addNameInput by rememberSaveable { mutableStateOf(presetName) }
    val effectiveName = effectivePlaceName(addNameInput, item.name)
    // 只按当前草稿的有效名称判断旧重复结论是否仍适用，不改写 ViewModel 的落库状态。
    val applicableExisting = (result as? SearchPointSave.Existing)
        ?.takeIf { it.appliesTo(effectiveName) }
    var addNoteInput by rememberSaveable { mutableStateOf("") }
    // 分类模板字段值跨 S18 调色往返恢复（Bundle 存扁平 k-v 列表）
    val addFieldInputs = rememberSaveable(
        stateSaver = androidx.compose.runtime.saveable.listSaver(
            save = { map -> map.entries.flatMap { listOf(it.key, it.value) } },
            restore = { flat ->
                val map = mutableMapOf<String, String>()
                var i = 0
                while (i + 1 < flat.size) {
                    map[flat[i]] = flat[i + 1]
                    i += 2
                }
                map
            },
        ),
    ) { mutableStateOf(mutableMapOf<String, String>()) }
    // 点位自定义字段 schema（字段模板升级 §3.2）：新建态存表单状态，随保存同事务落库（JSON 字符串可直接 saveable）
    var addCustomSchema by rememberSaveable { mutableStateOf("[]") }
    var addIconKey by rememberSaveable { mutableStateOf<String?>(null) }
    var showIconPicker by remember { mutableStateOf(false) }
    var showNewCategoryDialog by rememberSaveable { mutableStateOf(false) }
    var showNewListDialog by remember { mutableStateOf(false) }
    var creatingCategory by remember { mutableStateOf(false) }
    var categoryCreateError by remember { mutableStateOf<String?>(null) }
    var creationFeedback by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    val returnToMap = { place: com.visualzyzy.chuxingdazi.data.db.entity.PlaceEntity ->
        onAdded(doubleArrayOf(place.lat, place.lng))
    }
    BackHandler(enabled = saving || saved != null) { saved?.place?.let(returnToMap) }

    // 切换分类 → 图标重置为跟随新分类（图标语义跟分类走，与 S06 一致）
    fun selectCategory(id: String) {
        if (id != addCategoryId) addIconKey = null
        addCategoryId = id
    }
    val addTargetCategory = categories.firstOrNull { it.id == addCategoryId }

    // 分类横排（默认选中「其他」在行末屏外）→ 首次加载后把选中项滚进视野
    val categoryScrollState = rememberScrollState()
    var pendingScrollToEnd by remember { mutableStateOf(false) }
    LaunchedEffect(categories.isNotEmpty()) {
        if (categories.isNotEmpty()) {
            withFrameNanos { }
            val target = categoryRowScrollTargetPx(categories, addCategoryId, density)
            if (target != null) {
                categoryScrollState.scrollTo(target.coerceIn(0, categoryScrollState.maxValue))
            }
        }
    }
    // 页内新建分类 → 滚到行末并自动选中（与 S06 同行为）
    LaunchedEffect(categories.size, pendingScrollToEnd) {
        if (pendingScrollToEnd && categories.isNotEmpty()) {
            categoryScrollState.animateScrollTo(categoryScrollState.maxValue)
            pendingScrollToEnd = false
        }
    }

    // S18 草稿调色回传（新建颜色的色值）→ 注入 NewCategoryDialog
    var pendingCustomColor by remember { mutableStateOf<String?>(null) }
    val draftColor = draftColorFlow.collectAsStateWithLifecycle(initialValue = "").value
    LaunchedEffect(draftColor) {
        if (draftColor.isNotBlank()) {
            pendingCustomColor = draftColor
            onConsumeDraftColor()
        }
    }

    val submit: (Set<String>) -> Unit = { confirmedSimilarIds ->
        val selectedNames = allLists.filter { it.id in addListIds }.flatMap { listOf(it.id, it.name) }
        listNamesAtSave = ArrayList(selectedNames)
        viewModel.addSingle(
            draftId = draftId,
            item = item,
            categoryId = addCategoryId,
            listIds = addListIds.toSet(),
            customName = addNameInput,
            note = addNoteInput,
            iconKey = addIconKey,
            fieldValuesJson = FieldValuesCodec.fromTextInputs(
                addTargetCategory?.let { FieldSchemaCodec.decode(it.fieldSchema) }.orEmpty() +
                    FieldSchemaCodec.decode(addCustomSchema),
                addFieldInputs.value,
            ),
            customSchemaJson = addCustomSchema,
            confirmedSimilarIds = confirmedSimilarIds,
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            // 不使用系统状态栏 / 底部按键栏区域
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        // 窄顶栏：返回 + 标题（同 S30 形态）
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(enabled = !saving, onClick = { if (saved != null) returnToMap(saved.place) else onClose() }) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回")
            }
            Spacer(modifier = Modifier.width(10.dp))
            Text(
                text = "添加点位",
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.semantics { heading() },
            )
        }
        Spacer(modifier = Modifier.height(4.dp))

        if (saving || saved != null) {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (saving) {
                    Text("正在保存并核对点位及清单…", modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                } else if (saved != null) {
                    Text("点位已保存 · ${saved.place.name}", modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                    saved.place.address?.let { Text(it) }
                    val names = listNamesAtSave.chunked(2).associate { (id, name) -> id to name }
                    saved.memberships.forEach { (id, membership) ->
                        val name = allLists.firstOrNull { it.id == id }?.name ?: names[id] ?: "原所选清单"
                        Text("$name · ${membership.label}")
                    }
                    if (!saved.complete) {
                        Button(onClick = { viewModel.retryMemberships(draftId, saved) }) { Text("重查并补加清单") }
                    }
                    Button(onClick = { returnToMap(saved.place) }) { Text("返回地图核对") }
                }
            }
            return
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
        ) {
            // 地址行（与原浮层一致：目标点名称 + 地址/区划，静态）
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Filled.LocationOn,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = item.name.ifBlank { "为该位置添加标记" },
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    val addrLine = listOfNotNull(item.city, item.district, item.address).distinct().joinToString(" · ")
                    if (!addrLine.isNullOrBlank()) {
                        Text(
                            text = addrLine,
                            fontSize = 11.5.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(10.dp))

            // 名称（40 汉字上限，选填）
            OutlinedTextField(
                value = addNameInput,
                onValueChange = { addNameInput = com.visualzyzy.chuxingdazi.ui.common.NameLimit.clamp(it) },
                singleLine = true,
                label = { Text("地点名称（选填）") },
                placeholder = { Text("给这个地点起个名字（选填）", fontSize = 13.sp) },
                shape = RoundedCornerShape(13.dp),
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(modifier = Modifier.height(12.dp))

            // 分类横排（与 S06 卡片同一组件形态，含「＋新建」块）
            Text(text = "分类", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(modifier = Modifier.height(6.dp))
            CategorySelectorRow(
                categories = categories,
                selectedId = addCategoryId,
                onSelect = ::selectCategory,
                onNewCategory = {
                    categoryCreateError = null
                    showNewCategoryDialog = true
                },
                scrollState = categoryScrollState,
            )
            Spacer(modifier = Modifier.height(12.dp))

            // 图标行（点位自定义图标，null = 跟随分类）
            PlaceIconRow(
                categoryColorHex = addTargetCategory?.color,
                categoryIconKey = addTargetCategory?.iconKey,
                customIconKey = addIconKey,
                onPick = { showIconPicker = true },
            )
            Spacer(modifier = Modifier.height(12.dp))

            // 分类模板字段（随保存落 field_values）
            val addSchema = addTargetCategory?.let { FieldSchemaCodec.decode(it.fieldSchema) }.orEmpty()
            if (addSchema.isNotEmpty()) {
                Text(
                    text = "${addTargetCategory?.name.orEmpty()}信息（选填，也可保存后进编辑页补充）",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(modifier = Modifier.height(6.dp))
                addSchema.chunked(2).forEach { rowDefs ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        rowDefs.forEach { def ->
                            com.visualzyzy.chuxingdazi.ui.common.TemplateFieldCell(
                                def = def,
                                value = addFieldInputs.value[def.key].orEmpty(),
                                onValueChange = {
                                    addFieldInputs.value = addFieldInputs.value
                                        .toMutableMap()
                                        .also { m -> m[def.key] = it }
                                },
                                modifier = Modifier.weight(1f),
                            )
                        }
                        if (rowDefs.size == 1) Spacer(modifier = Modifier.weight(1f))
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                }
            }

            // 点位自定义字段区（字段模板升级 §3.2）：新建点位也可当场加字段
            com.visualzyzy.chuxingdazi.ui.common.CustomFieldsSection(
                defs = com.visualzyzy.chuxingdazi.data.model.FieldSchemaCodec.decode(addCustomSchema),
                templateLabels = addSchema.map { it.label }.toSet(),
                values = addFieldInputs.value,
                onValueChange = { key, value ->
                    addFieldInputs.value = addFieldInputs.value
                        .toMutableMap()
                        .also { m -> if (value.isBlank()) m.remove(key) else m[key] = value }
                },
                onDefsChanged = {
                    addCustomSchema = com.visualzyzy.chuxingdazi.data.model.FieldSchemaCodec.encode(it)
                },
            )
            Spacer(modifier = Modifier.height(12.dp))

            // 备注
            OutlinedTextField(
                value = addNoteInput,
                onValueChange = { addNoteInput = it },
                shape = RoundedCornerShape(11.dp),
                label = { Text("备注（选填）") },
                placeholder = { Text("想记点什么都可以（选填）", fontSize = 12.sp) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(64.dp),
            )
            Spacer(modifier = Modifier.height(12.dp))

            // 加入清单（多选 + ＋新建清单）
            Text(text = "加入清单（可多选）", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(modifier = Modifier.height(6.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                allLists.forEach { list ->
                    val selected = list.id in addListIds
                    Text(
                        text = list.name,
                        fontSize = 12.5.sp,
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
                            .heightIn(min = 48.dp)
                            .toggleable(value = selected, role = Role.Checkbox) { checked ->
                                addListIds = ArrayList(if (checked) addListIds + list.id else addListIds - list.id)
                            }
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                    )
                }
                Text(
                    text = "＋ 新建清单",
                    fontSize = 12.5.sp,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.08f))
                        .heightIn(min = 48.dp)
                        .clickable(role = Role.Button) { showNewListDialog = true }
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                )
            }
            Spacer(modifier = Modifier.height(16.dp))

            creationFeedback.forEach { Text(it) }
            if (result is SearchPointSave.Failed) {
                Text(result.message, color = MaterialTheme.colorScheme.error, modifier = Modifier.semantics {
                    liveRegion = LiveRegionMode.Polite
                })
            }
            // 旧重复结论适用于当前有效名称时即生效；places 流尚未加载时回退命中的点位快照，
            // 流已加载后以最新列表为准，命中点位被外部删除则不再视为重复（提交时由 ViewModel 重新查重兜底）。
            val currentExisting = applicableExisting?.place?.let { observed ->
                if (placesLoaded) places.firstOrNull { it.id == observed.id } else observed
            }
            if (currentExisting != null) {
                Text("已在点位库中 · ${currentExisting.name}", modifier = Modifier.semantics {
                    liveRegion = LiveRegionMode.Polite
                })
                currentExisting.address?.let { Text(it) }
                TextButton(onClick = { onOpenExisting(currentExisting.id) }) { Text("查看已有点位") }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onClose) { Text("取消") }
                Spacer(modifier = Modifier.width(10.dp))
                Button(
                    modifier = Modifier.weight(1f),
                    enabled = item.lat != null && item.lng != null && addTargetCategory != null && currentExisting == null,
                    onClick = { submit(emptySet()) },
                ) {
                    Text("确认添加")
                }
            }
            Spacer(modifier = Modifier.height(14.dp))
        }
    }

    if (result is SearchPointSave.ConfirmSimilar) {
        val dismiss = { viewModel.dismissSaveMessage(draftId) }
        AlertDialog(
            onDismissRequest = dismiss,
            title = { Text("核对同名或附近点位") },
            text = {
                Column(Modifier.heightIn(max = 300.dp).verticalScroll(rememberScrollState())) {
                    Text("请核对地点和地址。")
                    result.places.forEach { place ->
                        val address = place.address ?: place.city ?: "暂无地址"
                        Text("${place.name} · $address", modifier = Modifier.padding(top = 8.dp))
                        TextButton(onClick = {
                            dismiss()
                            onOpenExisting(place.id)
                        }) { Text("查看 ${place.name}") }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { submit(result.places.map { it.id }.toSet()) }) { Text("确认是不同地点，添加") }
            },
            dismissButton = { TextButton(onClick = dismiss) { Text("返回核对") } },
        )
    }

    if (showIconPicker) {
        IconPickerDialog(
            currentKey = addIconKey,
            categoryIconKey = addTargetCategory?.iconKey,
            categoryColorHex = addTargetCategory?.color,
            onDismiss = { showIconPicker = false },
            onConfirm = {
                addIconKey = it
                showIconPicker = false
            },
        )
    }

    if (showNewCategoryDialog) {
        NewCategoryDialog(
            onDismiss = { showNewCategoryDialog = false },
            onCreate = { name, iconKey, color ->
                if (!creatingCategory) {
                    creatingCategory = true
                    categoryCreateError = null
                    scope.launch {
                        try {
                            val created = viewModel.createCategory(name, iconKey, color)
                            if (created == null) {
                                categoryCreateError = "已有同名分类"
                            } else {
                                selectCategory(created.id)
                                creationFeedback = ArrayList(creationFeedback + "已创建分类「${created.name}」")
                                showNewCategoryDialog = false
                                pendingScrollToEnd = true
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            categoryCreateError = "未能创建分类，请重试"
                        } finally {
                            creatingCategory = false
                        }
                    }
                }
            },
            onPickCustomColor = { currentHex -> onPickDraftColor(currentHex) },
            pendingCustomColor = pendingCustomColor,
            onConsumeCustomColor = { pendingCustomColor = null },
            creationNotice = "创建后立即保存分类，取消添加点位时分类仍会保留。",
            createError = categoryCreateError,
            creating = creatingCategory,
        )
    }

    if (showNewListDialog) {
        var newListName by remember { mutableStateOf("") }
        var creatingList by remember { mutableStateOf(false) }
        var listCreateError by remember { mutableStateOf<String?>(null) }
        AlertDialog(
            onDismissRequest = { if (!creatingList) showNewListDialog = false },
            title = { Text(text = "新建清单") },
            text = {
                Column {
                    Text("创建后立即保存清单，取消添加点位时清单仍会保留。")
                    OutlinedTextField(
                        value = newListName,
                        onValueChange = {
                            newListName = com.visualzyzy.chuxingdazi.ui.common.NameLimit.clamp(it)
                            listCreateError = null
                        },
                        singleLine = true,
                        label = { Text("清单名称") },
                        enabled = !creatingList,
                        isError = listCreateError != null,
                    )
                    listCreateError?.let { Text(it, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
                }
            },
            confirmButton = {
                TextButton(enabled = newListName.isNotBlank() && !creatingList, onClick = {
                    if (!creatingList) {
                        creatingList = true
                        listCreateError = null
                        scope.launch {
                            try {
                                val list = viewModel.createList(newListName)
                                if (list == null) {
                                    listCreateError = "已有同名清单"
                                } else {
                                    addListIds = ArrayList(addListIds + list.id)
                                    creationFeedback = ArrayList(creationFeedback + "已创建清单「${list.name}」")
                                    showNewListDialog = false
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                listCreateError = "未能创建清单，请重试"
                            } finally {
                                creatingList = false
                            }
                        }
                    }
                }) { Text(if (creatingList) "创建中…" else "创建") }
            },
            dismissButton = {
                TextButton(enabled = !creatingList, onClick = { showNewListDialog = false }) { Text("取消") }
            },
        )
    }
}

/** 模板字段占位文案（与 PickPlaceScreen.placeholderOf 同款）。 */
