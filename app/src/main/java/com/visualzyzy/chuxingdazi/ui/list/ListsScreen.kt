package com.visualzyzy.chuxingdazi.ui.list

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.IconButton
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.visualzyzy.chuxingdazi.data.db.entity.ListEntity
import com.visualzyzy.chuxingdazi.data.db.entity.PlaceListEntity
import com.visualzyzy.chuxingdazi.data.repo.ListRepository
import com.visualzyzy.chuxingdazi.data.repo.NameConflictException
import com.visualzyzy.chuxingdazi.ui.common.NameLimit
import com.visualzyzy.chuxingdazi.ui.common.RenameResult
import com.visualzyzy.chuxingdazi.ui.common.renameFromBaseline
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

private data class ListColor(val name: String, val hex: String?) {
    val label: String get() = hex?.let { "$name $it" } ?: name
}

private val LIST_COLORS = listOf(
    ListColor("橙色", "#F97316"), ListColor("绿色", "#2E9E6B"),
    ListColor("蓝色", "#3B82F6"), ListColor("紫色", "#8B5CF6"),
    ListColor("粉色", "#EC4899"), ListColor("红色", "#E5484D"),
    ListColor("青色", "#0E7490"), ListColor("棕色", "#9A6700"),
    ListColor("蓝灰色", "#64748B"), ListColor("黑色", "#14171C"),
    ListColor("默认灰色", null),
)

private fun listColorLabel(hex: String?): String =
    LIST_COLORS.firstOrNull { it.hex.equals(hex, ignoreCase = true) }?.label ?: "自定义颜色 $hex"

internal data class ListDeletePreview(val list: ListEntity, val relations: List<PlaceListEntity>)

@HiltViewModel
class ListsViewModel @Inject constructor(
    private val listRepository: ListRepository,
) : ViewModel() {

    data class Row(val list: ListEntity, val placeCount: Int)

    @OptIn(ExperimentalCoroutinesApi::class)
    val rows: StateFlow<List<Row>> = listRepository.observeAll()
        .flatMapLatest { lists ->
            if (lists.isEmpty()) flowOf(emptyList())
            else combine(lists.map { list -> listRepository.observePlaceIdsInList(list.id).map { Row(list, it.size) } }) {
                it.toList()
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    internal suspend fun create(name: String): RenameResult = try {
        listRepository.create(name, null)
        RenameResult.Success
    } catch (cancel: CancellationException) {
        throw cancel
    } catch (_: NameConflictException) {
        RenameResult.DuplicateName
    } catch (_: Exception) {
        RenameResult.Failed
    }

    internal suspend fun rename(baseline: ListEntity, name: String): RenameResult =
        renameFromBaseline(
            originalName = baseline.name,
            originalUpdatedAt = baseline.updatedAt,
            readCurrent = { listRepository.getById(baseline.id)?.let { it.name to it.updatedAt } },
        ) { expectedUpdatedAt ->
            listRepository.renameVersioned(baseline.id, expectedUpdatedAt, name)
        }

    internal suspend fun setColor(id: String, color: String?): Boolean = verifyWrite {
        val current = listRepository.getById(id) ?: return@verifyWrite false
        val stored = listRepository.updateVersioned(id, current.updatedAt, null, true, color)
        stored.color == color
    }

    internal suspend fun deletePreview(id: String): ListDeletePreview? = try {
        listRepository.getById(id)?.let { ListDeletePreview(it, listRepository.listDeleteImpact(id)) }
    } catch (cancel: CancellationException) {
        throw cancel
    } catch (_: Exception) {
        null
    }

    internal suspend fun delete(preview: ListDeletePreview): Boolean = verifyWrite {
        listRepository.listDeleteVersioned(preview.list.id, preview.list.updatedAt, preview.relations)
        true
    }

    internal suspend fun move(id: String, direction: Int): Boolean = verifyWrite {
        val before = listRepository.observeAll().first()
        val index = before.indexOfFirst { it.id == id }
        if (index < 0 || index + direction !in before.indices) return@verifyWrite false
        val neighbor = before[index + direction].id
        listRepository.move(id, direction)
        val after = listRepository.observeAll().first()
        val newIndex = after.indexOfFirst { it.id == id }
        newIndex >= 0 && after.getOrNull(newIndex - direction)?.id == neighbor
    }

    private suspend fun verifyWrite(write: suspend () -> Boolean): Boolean = try {
        write()
    } catch (cancel: CancellationException) {
        throw cancel
    } catch (_: Exception) {
        false
    }
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
fun ListsScreen(
    onClose: () -> Unit,
    onOpenList: (listId: String) -> Unit = {},
) {
    val viewModel: ListsViewModel = hiltViewModel()
    val rows by viewModel.rows.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()

    var showCreate by remember { mutableStateOf(false) }
    var createInput by remember { mutableStateOf("") }
    var createError by remember { mutableStateOf<String?>(null) }
    var manageTarget by remember { mutableStateOf<ListEntity?>(null) }
    var renameInput by remember { mutableStateOf("") }
    var renameError by remember { mutableStateOf<String?>(null) }
    var dialogFeedback by remember { mutableStateOf<String?>(null) }
    var feedback by remember { mutableStateOf<String?>(null) }
    var submitting by remember { mutableStateOf(false) }
    var deleteTarget by remember { mutableStateOf<ListDeletePreview?>(null) }

    val openManagement = { list: ListEntity ->
        manageTarget = list
        renameInput = list.name
        renameError = null
        dialogFeedback = null
    }

    Column(
        modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).statusBarsPadding(),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
        ) {
            IconButton(onClick = onClose) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
            }
            Text(
                text = "清单",
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                modifier = Modifier.weight(1f).semantics { heading() },
            )
            Spacer(modifier = Modifier.width(48.dp))
        }
        Text(
            text = "点清单查看点位，长按或点「管理」可改名、换色或排序",
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
        feedback?.let { message ->
            Text(message, modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp).semantics {
                liveRegion = LiveRegionMode.Polite
            })
        }
        Spacer(modifier = Modifier.height(10.dp))

        LazyColumn(
            modifier = Modifier.weight(1f).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(11.dp),
        ) {
            itemsIndexed(rows, key = { _, row -> row.list.id }) { index, row ->
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surface,
                    tonalElevation = 1.dp,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f).combinedClickable(
                                role = Role.Button,
                                onClickLabel = "查看「${row.list.name}」的点位",
                                onLongClickLabel = "管理清单「${row.list.name}」",
                                onClick = { onOpenList(row.list.id) },
                                onLongClick = { openManagement(row.list) },
                            ).padding(14.dp),
                        ) {
                            Box(
                                modifier = Modifier.size(16.dp).background(
                                    parseListColor(row.list.color, Color(0xFFB9C2CE)),
                                    CircleShape,
                                ),
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Column {
                                Text(row.list.name, fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold)
                                Text(
                                    text = "第 ${index + 1} 项 · ${row.placeCount} 个点位 · ${listColorLabel(row.list.color)}",
                                    fontSize = 11.5.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        TextButton(
                            onClick = { openManagement(row.list) },
                            modifier = Modifier.semantics { contentDescription = "管理清单 ${row.list.name}" },
                        ) { Text("管理") }
                    }
                }
            }
        }

        Button(
            modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp),
            onClick = {
                createInput = ""
                createError = null
                showCreate = true
            },
        ) { Text("＋ 新建清单") }
    }

    if (showCreate) {
        AlertDialog(
            onDismissRequest = { if (!submitting) showCreate = false },
            title = { Text("新建清单") },
            text = {
                ListNameField(createInput, createError, enabled = !submitting) {
                    createInput = it
                    createError = null
                }
            },
            confirmButton = {
                TextButton(
                    enabled = createInput.isNotBlank() && !submitting,
                    onClick = {
                        if (submitting) return@TextButton
                        submitting = true
                        val name = createInput.trim()
                        scope.launch {
                            try {
                                when (viewModel.create(name)) {
                                    RenameResult.Success -> {
                                        feedback = "已创建清单「$name」"
                                        showCreate = false
                                    }
                                    RenameResult.DuplicateName -> createError = "已有同名清单"
                                    else -> createError = "创建失败，请重试"
                                }
                            } finally {
                                submitting = false
                            }
                        }
                    },
                ) { Text(if (submitting) "创建中…" else "创建") }
            },
            dismissButton = { TextButton(enabled = !submitting, onClick = { showCreate = false }) { Text("取消") } },
        )
    }

    manageTarget?.let { list ->
        val index = rows.indexOfFirst { it.list.id == list.id }
        val current = rows.getOrNull(index)?.list
        AlertDialog(
            onDismissRequest = { if (!submitting) manageTarget = null },
            title = { Text("管理清单「${list.name}」") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    ListNameField(renameInput, renameError, enabled = !submitting) {
                        renameInput = it
                        renameError = null
                    }
                    Text("当前颜色 · ${listColorLabel(current?.color)}", modifier = Modifier.padding(top = 10.dp))
                    Text("换色和排序即时保存，改名请点「保存名称」。", fontSize = 12.sp)
                    FlowRow {
                        LIST_COLORS.forEach { option ->
                            val selected = option.hex.equals(current?.color, ignoreCase = true)
                            Box(
                                modifier = Modifier.size(48.dp).selectable(
                                    selected = selected,
                                    enabled = !submitting && current != null,
                                    role = Role.RadioButton,
                                    onClick = {
                                        if (!submitting && !selected) {
                                            submitting = true
                                            scope.launch {
                                                try {
                                                    val saved = viewModel.setColor(list.id, option.hex)
                                                    dialogFeedback = if (saved) "颜色已保存为${option.label}"
                                                        else "颜色保存失败，请核对当前颜色后重试"
                                                    if (saved) feedback = "「${list.name}」的$dialogFeedback"
                                                } finally {
                                                    submitting = false
                                                }
                                            }
                                        }
                                    },
                                ).semantics { contentDescription = option.label },
                                contentAlignment = Alignment.Center,
                            ) {
                                Box(
                                    modifier = Modifier.size(28.dp)
                                        .background(parseListColor(option.hex, MaterialTheme.colorScheme.surfaceVariant), CircleShape)
                                        .border(
                                            if (selected) 2.5.dp else 1.dp,
                                            if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outlineVariant,
                                            CircleShape,
                                        ),
                                )
                            }
                        }
                    }
                    val move = { direction: Int ->
                        if (!submitting) {
                            submitting = true
                            val action = if (direction < 0) "上移" else "下移"
                            scope.launch {
                                try {
                                    if (viewModel.move(list.id, direction)) {
                                        feedback = "已将「${list.name}」$action 一位"
                                        manageTarget = null
                                    } else {
                                        dialogFeedback = "未能确认顺序已更新，请核对当前顺序后重试"
                                    }
                                } finally {
                                    submitting = false
                                }
                            }
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(enabled = index > 0 && !submitting, onClick = { move(-1) }) { Text("↑ 上移") }
                        TextButton(enabled = index >= 0 && index < rows.lastIndex && !submitting, onClick = { move(1) }) {
                            Text("↓ 下移")
                        }
                    }
                    TextButton(
                        enabled = current != null && !submitting,
                        onClick = {
                            if (!submitting) {
                                submitting = true
                                scope.launch {
                                    try {
                                        val preview = viewModel.deletePreview(list.id)
                                        if (preview == null) {
                                            dialogFeedback = "无法核对清单和成员，请重试"
                                        } else {
                                            dialogFeedback = null
                                            deleteTarget = preview
                                            manageTarget = null
                                        }
                                    } finally {
                                        submitting = false
                                    }
                                }
                            }
                        },
                    ) { Text("删除清单（点位保留）", color = MaterialTheme.colorScheme.error) }
                    dialogFeedback?.let { Text(it, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = renameInput.isNotBlank() && current != null && !submitting,
                    onClick = {
                        if (submitting) return@TextButton
                        submitting = true
                        val name = renameInput.trim()
                        scope.launch {
                            try {
                                when (val result = viewModel.rename(list, name)) {
                                    RenameResult.Success -> {
                                        feedback = "清单名称已保存为「$name」"
                                        manageTarget = null
                                    }
                                    is RenameResult.NameChanged -> renameError = result.message
                                    RenameResult.DuplicateName -> renameError = "已有同名清单"
                                    RenameResult.VersionConflict -> renameError = "清单刚被其他操作修改，请重试"
                                    RenameResult.NotFound -> renameError = "清单已不存在"
                                    RenameResult.Failed -> renameError = "改名失败，请重试"
                                }
                            } finally {
                                submitting = false
                            }
                        }
                    },
                ) { Text(if (submitting) "处理中…" else "保存名称") }
            },
            dismissButton = { TextButton(enabled = !submitting, onClick = { manageTarget = null }) { Text("关闭") } },
        )
    }

    deleteTarget?.let { preview ->
        val list = preview.list
        AlertDialog(
            onDismissRequest = { if (!submitting) deleteTarget = null },
            title = { Text("删除「${list.name}」？") },
            text = {
                Column {
                    Text("将删除清单并移除 ${preview.relations.size} 个成员关系。点位会保留在点位库。")
                    dialogFeedback?.let { Text(it, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
                }
            },
            confirmButton = {
                TextButton(enabled = !submitting, onClick = {
                    if (submitting) return@TextButton
                    submitting = true
                    scope.launch {
                        try {
                            if (viewModel.delete(preview)) {
                                feedback = "已删除清单「${list.name}」，点位仍保留"
                                deleteTarget = null
                            } else {
                                dialogFeedback = "删除未完成，请关闭后重新核对清单"
                            }
                        } finally {
                            submitting = false
                        }
                    }
                }) { Text(if (submitting) "删除中…" else "删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(enabled = !submitting, onClick = { deleteTarget = null }) { Text("取消") } },
        )
    }
}

@Composable
private fun ListNameField(value: String, error: String?, enabled: Boolean, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = { onChange(NameLimit.clamp(it)) },
        enabled = enabled,
        singleLine = true,
        label = { Text("清单名称") },
        isError = error != null,
        supportingText = error?.let { message ->
            { Text(message, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
        },
        modifier = Modifier.fillMaxWidth(),
    )
}

private fun parseListColor(hex: String?, fallback: Color): Color =
    if (hex == null) fallback else runCatching { Color(android.graphics.Color.parseColor(hex)) }.getOrDefault(fallback)
