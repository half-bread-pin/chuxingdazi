package com.visualzyzy.chuxingdazi.ui.list

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.TextButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.visualzyzy.chuxingdazi.data.db.dao.PlaceInListRow
import com.visualzyzy.chuxingdazi.data.db.entity.CategoryEntity
import com.visualzyzy.chuxingdazi.data.db.entity.ListEntity
import com.visualzyzy.chuxingdazi.data.db.entity.PlaceEntity
import com.visualzyzy.chuxingdazi.data.repo.CategoryRepository
import com.visualzyzy.chuxingdazi.data.repo.ListRepository
import com.visualzyzy.chuxingdazi.data.repo.PlaceRepository
import com.visualzyzy.chuxingdazi.ui.common.PlaceSearchBar
import com.visualzyzy.chuxingdazi.ui.common.PlaceSearchBarsSection
import com.visualzyzy.chuxingdazi.ui.common.filterPlacesBySearchBars
import com.visualzyzy.chuxingdazi.ui.common.regionLabelOf
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

internal enum class MemberAddStatus(val label: String) {
    Pending("正在核对"),
    Added("已添加"),
    AlreadyPresent("已在清单"),
    Failed("添加失败"),
    Unverified("结果待核对"),
}

internal data class MemberAddItem(
    val place: PlaceEntity,
    val status: MemberAddStatus = MemberAddStatus.Pending,
)

internal data class MemberAddBatch(
    val items: List<MemberAddItem>,
    val running: Boolean = true,
) {
    val canRetry: Boolean get() = !running && items.any { it.status == MemberAddStatus.Failed || it.status == MemberAddStatus.Unverified }
}

internal data class MemberRemoval(val place: PlaceEntity, val running: Boolean, val succeeded: Boolean = false)

@HiltViewModel
class ListDetailViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val listRepository: ListRepository,
    placeRepository: PlaceRepository,
    categoryRepository: CategoryRepository,
) : ViewModel() {

    val listId: String = savedStateHandle.get<String>("listId").orEmpty()

    /** 清单元信息（名称/颜色）。 */
    val listMeta: StateFlow<ListEntity?> = listRepository.observeAll()
        .map { lists -> lists.firstOrNull { it.id == listId } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    /** 清单内点位（最近添加在前）。 */
    val rows: StateFlow<List<PlaceInListRow>> = listRepository.observePlacesInList(listId)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** 全库点位 + 成员 id（添加浮层用：排除已在清单里的）。 */
    val allPlaces: StateFlow<List<PlaceEntity>> = placeRepository.observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val memberIds: StateFlow<Set<String>?> = listRepository.observePlaceIdsInList(listId)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    val categories: StateFlow<List<CategoryEntity>> = categoryRepository.observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _batch = MutableStateFlow<MemberAddBatch?>(null)
    internal val batch = _batch.asStateFlow()

    private val _removal = MutableStateFlow<MemberRemoval?>(null)
    internal val removal = _removal.asStateFlow()

    fun removePlace(place: PlaceEntity) {
        if (_removal.value?.running == true || _batch.value?.running == true) return
        _removal.value = MemberRemoval(place, running = true)
        viewModelScope.launch {
            try {
                listRepository.removePlace(place.id, listId)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                // 写入返回异常时仍需核对关系是否已提交。
            }
            val removed = try {
                !listRepository.isPlaceInList(place.id, listId)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                false
            }
            _removal.value = MemberRemoval(place, running = false, succeeded = removed)
        }
    }

    fun addPlaces(places: Collection<PlaceEntity>) {
        if (_batch.value != null || _removal.value?.running == true || places.isEmpty()) return
        submit(places.distinctBy { it.id }.map { MemberAddItem(it) })
    }

    fun retryMissingPlaces() {
        val current = _batch.value ?: return
        if (!current.canRetry) return
        submit(current.items.map { item ->
            when (item.status) {
                MemberAddStatus.Failed, MemberAddStatus.Unverified -> item.copy(status = MemberAddStatus.Pending)
                else -> item
            }
        })
    }

    fun clearResult() {
        if (_batch.value?.running != true) _batch.value = null
    }

    private fun submit(items: List<MemberAddItem>) {
        _batch.value = MemberAddBatch(items)
        viewModelScope.launch {
            val results = items.toMutableList()
            items.forEachIndexed { index, item ->
                if (item.status == MemberAddStatus.Pending) {
                    results[index] = item.copy(status = addMember(item.place.id))
                    _batch.value = MemberAddBatch(results.toList())
                }
            }
            _batch.value = MemberAddBatch(results.toList(), running = false)
        }
    }

    private suspend fun addMember(placeId: String): MemberAddStatus {
        try {
            if (listRepository.isPlaceInList(placeId, listId)) return MemberAddStatus.AlreadyPresent
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            return MemberAddStatus.Unverified
        }
        try {
            listRepository.addPlace(placeId, listId)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            // 写入返回异常时仍需核对关系是否已提交。
        }
        return try {
            if (listRepository.isPlaceInList(placeId, listId)) MemberAddStatus.Added else MemberAddStatus.Failed
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            MemberAddStatus.Unverified
        }
    }
}

@Composable
fun ListDetailScreen(
    onClose: () -> Unit,
    viewModel: ListDetailViewModel = hiltViewModel(),
) {
    val listMeta by viewModel.listMeta.collectAsStateWithLifecycle()
    val rows by viewModel.rows.collectAsStateWithLifecycle()
    val allPlaces by viewModel.allPlaces.collectAsStateWithLifecycle()
    val memberIds by viewModel.memberIds.collectAsStateWithLifecycle()
    val categories by viewModel.categories.collectAsStateWithLifecycle()
    val categoriesById = remember(categories) { categories.associateBy { it.id } }

    val batch by viewModel.batch.collectAsStateWithLifecycle()
    val removal by viewModel.removal.collectAsStateWithLifecycle()
    val addFocus = remember { FocusRequester() }
    var restoreAddFocus by remember { mutableStateOf(false) }
    var removeTarget by remember { mutableStateOf<PlaceEntity?>(null) }
    var focusAfterRemoval by remember { mutableStateOf<List<String>>(emptyList()) }
    val removeFocus = remember { mutableMapOf<String, FocusRequester>() }
    val addList = listMeta?.name ?: "清单"

    var searchBars by remember { mutableStateOf(listOf(PlaceSearchBar())) }
    var showAddSheet by remember { mutableStateOf(false) }
    var addBars by remember { mutableStateOf(listOf(PlaceSearchBar())) }
    var selectedForAdd by remember { mutableStateOf(setOf<String>()) }

    val markedProvinces = remember(allPlaces) {
        allPlaces.mapNotNull { it.province?.takeIf { p -> p.isNotBlank() } }.distinct()
    }

    val filteredRows = remember(rows, searchBars) {
        val filtered = filterPlacesBySearchBars(
            places = rows.map { it.place },
            bars = searchBars,
        )
        val ids = filtered.mapTo(HashSet()) { it.id }
        rows.filter { it.place.id in ids }
    }

    LaunchedEffect(showAddSheet, restoreAddFocus) {
        if (!showAddSheet && restoreAddFocus) {
            addFocus.requestFocus()
            restoreAddFocus = false
        }
    }
    LaunchedEffect(removeTarget, removal, rows, focusAfterRemoval) {
        val completed = removal ?: return@LaunchedEffect
        if (removeTarget != null || completed.running || focusAfterRemoval.isEmpty()) return@LaunchedEffect
        if (completed.succeeded && rows.any { it.place.id == completed.place.id }) return@LaunchedEffect
        val target = if (completed.succeeded) {
            focusAfterRemoval.firstNotNullOfOrNull(removeFocus::get) ?: addFocus
        } else {
            removeFocus[completed.place.id] ?: addFocus
        }
        target.requestFocus()
        focusAfterRemoval = emptyList()
    }

    val addCandidates = remember(allPlaces, memberIds, addBars) {
        val currentMembers = memberIds ?: return@remember emptyList()
        val matched = filterPlacesBySearchBars(
            places = allPlaces,
            bars = addBars,
        )
        matched.filter { it.id !in currentMembers }
    }

    Box(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Column(modifier = Modifier.fillMaxSize().statusBarsPadding()) {
            // 顶栏：返回 / 清单名 + 色点 / 计数
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onClose) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回清单列表")
                }
                Spacer(modifier = Modifier.width(10.dp))
                listMeta?.let { list ->
                    Box(
                        modifier = Modifier
                            .size(12.dp)
                            .background(
                                list.color?.let { c ->
                                    runCatching { Color(android.graphics.Color.parseColor(c)) }.getOrDefault(Color(0xFFB9C2CE))
                                } ?: Color(0xFFB9C2CE),
                                CircleShape,
                            ),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                }
                Text(
                    text = addList,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).semantics { heading() },
                )
                Text(
                    text = "${rows.size} 个点位",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(modifier = Modifier.height(4.dp))

            PlaceSearchBarsSection(
                bars = searchBars,
                onBarsChange = { searchBars = it },
                categories = categories,
                markedProvinces = markedProvinces,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            )


            removal?.takeUnless { it.running }?.let { result ->
                Text(
                    text = if (result.succeeded) "已从「$addList」移出「${result.place.name}」，点位仍保留"
                        else "未能确认「${result.place.name}」已移出，请核对清单后重试",
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp).semantics {
                        liveRegion = LiveRegionMode.Polite
                    },
                    color = if (result.succeeded) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                )
            }

            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                items(filteredRows, key = { it.place.id }) { row ->
                    val place = row.place
                    val category = categoriesById[place.categoryId]
                    Surface(
                        shape = RoundedCornerShape(15.dp),
                        color = MaterialTheme.colorScheme.surface,
                        tonalElevation = 1.dp,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(parseListColor(category?.color)),
                                contentAlignment = Alignment.Center,
                            ) {
                                ListCategoryIcon(category?.iconKey, 20.dp)
                            }
                            Spacer(modifier = Modifier.width(11.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = place.name,
                                    fontSize = 14.5.sp,
                                    fontWeight = FontWeight(600),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                                                    //（清单行此前「地址 · 经纬度」截成一行，坐标对用户没有可读价值）
                                    text = listOfNotNull(
                                        place.address
                                            ?: regionLabelOf(place.province, place.city)
                                            ?: "暂无地址",
                                        category?.name,
                                    ).joinToString(" · "),
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            val focus = remember { FocusRequester() }
                            androidx.compose.runtime.DisposableEffect(place.id, focus) {
                                removeFocus[place.id] = focus
                                onDispose { removeFocus.remove(place.id) }
                            }
                            TextButton(
                                enabled = removal?.running != true,
                                onClick = { removeTarget = place },
                                modifier = Modifier.focusRequester(focus).semantics {
                                    contentDescription = "移出 ${place.name}"
                                },
                            ) { Text("移出", color = MaterialTheme.colorScheme.error) }
                        }
                    }
                }
                if (filteredRows.isEmpty()) {
                    item {
                        Text(
                            text = when {
                                rows.isEmpty() -> "这个清单还没有点位，点下方「＋ 添加点位」"
                                else -> "没有匹配当前搜索条件的点位"
                            },
                            fontSize = 12.5.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 24.dp),
                        )
                    }
                }
            }
            Button(
                onClick = {
                    addBars = listOf(PlaceSearchBar())
                    selectedForAdd = emptySet()
                    viewModel.clearResult()
                    showAddSheet = true
                },
                enabled = listMeta != null && removal?.running != true,
                modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp).focusRequester(addFocus),
            ) { Text("＋ 添加点位") }
        }
    }

    removeTarget?.let { place ->
        val placeDetails = placeAddress(place)
        AlertDialog(
            onDismissRequest = { removeTarget = null },
            title = { Text("移出「${place.name}」？") },
            text = { Text("从「$addList」移出该点位。点位仍保留。\n$placeDetails") },
            confirmButton = {
                TextButton(onClick = {
                    val index = filteredRows.indexOfFirst { it.place.id == place.id }
                    focusAfterRemoval = listOfNotNull(
                        filteredRows.getOrNull(index + 1)?.place?.id,
                        filteredRows.getOrNull(index - 1)?.place?.id,
                        place.id,
                    )
                    viewModel.removePlace(place)
                    removeTarget = null
                }) { Text("确认移出") }
            },
            dismissButton = { TextButton(onClick = { removeTarget = null }) { Text("取消") } },
        )
    }

    if (showAddSheet) {
        val pending = batch?.running == true
        val close = {
            if (!pending) {
                viewModel.clearResult()
                restoreAddFocus = true
                showAddSheet = false
            }
        }
        val title = "添加点位到「$addList」"
        Dialog(
            onDismissRequest = close,
            properties = DialogProperties(
                usePlatformDefaultWidth = false,
                dismissOnBackPress = !pending,
                dismissOnClickOutside = !pending,
            ),
        ) {
            val dialogWindow = (LocalView.current.parent as? DialogWindowProvider)?.window
            SideEffect { dialogWindow?.setGravity(android.view.Gravity.BOTTOM) }
            Surface(
                shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp),
                modifier = Modifier.fillMaxWidth().semantics { paneTitle = title },
            ) {
                Column(modifier = Modifier.navigationBarsPadding().padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(title, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f).semantics { heading() })
                        IconButton(onClick = close, enabled = !pending) {
                            Icon(Icons.Filled.Close, contentDescription = "关闭添加点位")
                        }
                    }

                    val result = batch
                    if (result == null) {
                        PlaceSearchBarsSection(
                            bars = addBars,
                            onBarsChange = { addBars = it },
                            categories = categories,
                            markedProvinces = markedProvinces,
                        )
                        val currentMembers = memberIds
                        val selectedPlaces = if (currentMembers == null) emptyList()
                            else allPlaces.filter { it.id in selectedForAdd && it.id !in currentMembers }
                        Text("已选 ${selectedPlaces.size} 个点位", modifier = Modifier.padding(vertical = 6.dp).semantics {
                            liveRegion = LiveRegionMode.Polite
                        })
                        LazyColumn(Modifier.heightIn(max = 320.dp).weight(1f, fill = false)) {
                            items(addCandidates, key = { it.id }) { place ->
                                val selected = place.id in selectedForAdd
                                Row(
                                    modifier = Modifier.fillMaxWidth().sizeIn(minHeight = 48.dp).toggleable(
                                        value = selected,
                                        role = Role.Checkbox,
                                        onValueChange = { checked ->
                                            selectedForAdd = if (checked) selectedForAdd + place.id else selectedForAdd - place.id
                                        },
                                    ).padding(vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Checkbox(checked = selected, onCheckedChange = null)
                                    Spacer(Modifier.width(10.dp))
                                    MemberPlaceLabel(place, categoriesById[place.categoryId]?.name, Modifier.weight(1f))
                                }
                            }
                            if (addCandidates.isEmpty()) item {
                                Text(
                                    when {
                                        currentMembers == null -> "正在核对清单成员…"
                                        allPlaces.isEmpty() -> "点位库还是空的，先回主地图添加点位"
                                        else -> "没有匹配的候选点位，已在清单里的点位不会重复显示"
                                    },
                                    modifier = Modifier.padding(vertical = 16.dp),
                                )
                            }
                        }
                        Button(
                            enabled = selectedPlaces.isNotEmpty() && listMeta != null,
                            onClick = { viewModel.addPlaces(selectedPlaces) },
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text("确认添加 · ${selectedPlaces.size} 个") }
                    } else {
                        val added = result.items.count { it.status == MemberAddStatus.Added }
                        val present = result.items.count { it.status == MemberAddStatus.AlreadyPresent }
                        val failed = result.items.count { it.status == MemberAddStatus.Failed }
                        val unverified = result.items.count { it.status == MemberAddStatus.Unverified }
                        Text(
                            if (pending) "正在添加 ${result.items.size} 个点位"
                                else "已添加 $added 个，已在清单 $present 个，失败 $failed 个，待核对 $unverified 个",
                            modifier = Modifier.padding(vertical = 6.dp).semantics { liveRegion = LiveRegionMode.Polite },
                        )
                        LazyColumn(Modifier.heightIn(max = 320.dp).weight(1f, fill = false)) {
                            items(result.items, key = { it.place.id }) { item ->
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    MemberPlaceLabel(item.place, categoriesById[item.place.categoryId]?.name, Modifier.weight(1f))
                                    Text(item.status.label)
                                }
                            }
                        }
                        if (result.canRetry) {
                            Button(onClick = viewModel::retryMissingPlaces, modifier = Modifier.fillMaxWidth()) {
                                Text("核对并重试未完成项")
                            }
                        }
                        TextButton(onClick = close, enabled = !pending, modifier = Modifier.fillMaxWidth()) {
                            Text("返回清单")
                        }
                    }
                }
            }
        }
    }
}

private fun placeAddress(place: PlaceEntity): String =
    place.address?.takeIf { it.isNotBlank() } ?: regionLabelOf(place.province, place.city) ?: "暂无地址"

@Composable
private fun MemberPlaceLabel(place: PlaceEntity, categoryName: String?, modifier: Modifier = Modifier) {
    Column(modifier = modifier) {
        Text(place.name, fontWeight = FontWeight.SemiBold)
        Text(
            listOfNotNull(placeAddress(place), categoryName).joinToString(" · "),
            fontSize = 11.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ListCategoryIcon(iconKey: String?, size: androidx.compose.ui.unit.Dp) {
    if (iconKey.isNullOrBlank()) return
    val context = LocalContext.current
    val id = remember(iconKey) {
        context.resources.getIdentifier("ic_cat_$iconKey", "drawable", context.packageName)
    }
    if (id != 0) {
        Icon(
            painter = painterResource(id),
            contentDescription = null,
            modifier = Modifier.size(size),
        )
    }
}

private fun parseListColor(hex: String?): Color =
    runCatching { Color(android.graphics.Color.parseColor(hex ?: "#64748B")) }.getOrDefault(Color(0xFF64748B))
