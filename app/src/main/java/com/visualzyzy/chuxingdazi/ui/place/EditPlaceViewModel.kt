package com.visualzyzy.chuxingdazi.ui.place

import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.visualzyzy.chuxingdazi.data.db.entity.CategoryEntity
import com.visualzyzy.chuxingdazi.data.db.entity.ListEntity
import com.visualzyzy.chuxingdazi.data.db.entity.PlaceEntity
import com.visualzyzy.chuxingdazi.data.model.FieldDef
import com.visualzyzy.chuxingdazi.data.repo.CategoryRepository
import com.visualzyzy.chuxingdazi.data.repo.CategoryTemplateException
import com.visualzyzy.chuxingdazi.data.repo.DuplicatePlaceException
import com.visualzyzy.chuxingdazi.data.repo.ListRepository
import com.visualzyzy.chuxingdazi.data.repo.NameConflictException
import com.visualzyzy.chuxingdazi.data.repo.PlaceRepository
import com.visualzyzy.chuxingdazi.data.repo.VersionConflictException
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

internal data class PlaceListChange(val listId: String, val add: Boolean)

internal sealed interface PlaceSaveState {
    data object Editing : PlaceSaveState
    data object Saving : PlaceSaveState
    data object Saved : PlaceSaveState
    data class Failed(val message: String, val nameError: Boolean = false) : PlaceSaveState
    data class ListsPending(
        val completed: List<PlaceListChange>,
        val remaining: List<PlaceListChange>,
        val readFailed: Boolean = false,
        val placeMissing: Boolean = false,
    ) : PlaceSaveState
}

/** 编辑页与选色、调整位置页之间往返时，草稿与原始版本始终属于同一个点位。 */
internal class PlaceEditDraft {
    val base = mutableStateOf<PlaceEntity?>(null)
    val name = mutableStateOf("")
    val categoryId = mutableStateOf<String?>(null)
    val note = mutableStateOf("")
    val fields = mutableStateMapOf<String, String>()
    val customDefs = mutableStateOf(listOf<FieldDef>())
    val selectedLists = mutableStateOf(setOf<String>())
    val originalLists = mutableStateOf(setOf<String>())
    val icon = mutableStateOf<String?>(null)
    val visited = mutableStateOf(false)
}

/** 编辑点位及其清单归属。 */
@HiltViewModel
class EditPlaceViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val placeRepository: PlaceRepository,
    private val categoryRepository: CategoryRepository,
    private val listRepository: ListRepository,
) : ViewModel() {

    internal val draft = PlaceEditDraft()
    val placeId: String = savedStateHandle.get<String>("placeId").orEmpty()

    val place: StateFlow<PlaceEntity?> =
        placeRepository.observeById(placeId).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    val categories: StateFlow<List<CategoryEntity>> =
        categoryRepository.observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val allLists: StateFlow<List<ListEntity>> =
        listRepository.observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _saveState = MutableStateFlow<PlaceSaveState>(PlaceSaveState.Editing)
    internal val saveState = _saveState.asStateFlow()

    /** 兼容保存结果的事件订阅；界面直接读持续状态。 */
    private val _writeEvents = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val writeEvents = _writeEvents.asSharedFlow()

    /** 表单基线：屏层把点位装进表单时记下的那一行，保存以它的 updatedAt 作前置版本。 */
    private var formBase: PlaceEntity? = null

    suspend fun memberListIds(): Set<String> = placeRepository.listsOfPlace(placeId).map { it.id }.toSet()

    /** 屏层把点位行装进表单时调用（进入页面装载表单时）。 */
    fun onFormLoaded(place: PlaceEntity) {
        formBase = place
    }

    /** S08 删除确认的影响文案：所属清单名列表。 */
    suspend fun memberLists(): List<ListEntity> = placeRepository.listsOfPlace(placeId)

    /** @return null = 名称冲突 */
    suspend fun createList(name: String): ListEntity? = try {
        listRepository.create(name, null)
    } catch (e: NameConflictException) {
        null
    }

    /** 新建分类（S08 分类横排 CategorySelectorRow 的「＋新建」入口，与 S06 同语义）。@return null = 名称冲突 */
    suspend fun createCategory(name: String, iconKey: String, color: String): CategoryEntity? = try {
        categoryRepository.create(name, iconKey, color)
    } catch (e: NameConflictException) {
        null
    }

    /** 保存表单，再独立应用本次勾选产生的清单变化。 */
    fun save(
        name: String,
        categoryId: String,
        note: String?,
        fieldValuesJson: String,
        customSchemaJson: String = "[]",
        iconKey: String?,
        visited: Boolean,
        selectedListIds: Set<String>,
        originalListIds: Set<String>,
        onSaved: () -> Unit,
    ) {
        val state = _saveState.value
        if (state != PlaceSaveState.Editing && state !is PlaceSaveState.Failed) return
        if (!_saveState.compareAndSet(state, PlaceSaveState.Saving)) return
        val listChanges = (selectedListIds - originalListIds).map { PlaceListChange(it, add = true) } +
            (originalListIds - selectedListIds).map { PlaceListChange(it, add = false) }

        viewModelScope.launch {
            try {
                val current = placeRepository.getById(placeId)
                if (current == null) {
                    saveFailed("点位已被删除")
                    return@launch
                }
                val base = formBase ?: current
                // 调整地址或坐标后仍可保存；表单负责的字段由加载时的版本保护。
                val expected = if (formOwnedFieldsSame(base, current)) current.updatedAt else base.updatedAt
                val now = System.currentTimeMillis()
                formBase = placeRepository.updateVersioned(placeId, expected) { entity ->
                    entity.copy(
                        name = name.trim().ifBlank { entity.name },
                        categoryId = categoryId,
                        note = note?.takeIf { it.isNotBlank() },
                        fieldValues = fieldValuesJson,
                        customSchema = customSchemaJson,
                        iconKey = iconKey?.takeIf { it.isNotBlank() },
                        visited = visited,
                        visitedAt = if (visited) entity.visitedAt ?: now else null,
                    )
                }
            } catch (cancel: CancellationException) {
                _saveState.value = state
                throw cancel
            } catch (_: VersionConflictException) {
                val deleted = try {
                    placeRepository.getById(placeId) == null
                } catch (cancel: CancellationException) {
                    _saveState.value = state
                    throw cancel
                } catch (_: Exception) {
                    false
                }
                saveFailed(
                    if (deleted) "点位已被删除"
                    else "点位内容被其他操作修改，本次未保存，请返回后重新进入再修改",
                )
                return@launch
            } catch (_: DuplicatePlaceException) {
                saveFailed("已存在同名且同坐标点位，请修改名称或坐标后重试", nameError = true)
                return@launch
            } catch (e: CategoryTemplateException) {
                saveFailed(e.message ?: "模板字段与点位自定义字段冲突，请更换分类")
                return@launch
            } catch (_: IllegalArgumentException) {
                saveFailed("点位已被删除")
                return@launch
            } catch (_: Exception) {
                saveFailed("保存失败，请重试")
                return@launch
            }

            syncLists(PlaceSaveState.ListsPending(emptyList(), listChanges), onSaved)
        }
    }

    internal fun retryLists(onSaved: () -> Unit) {
        val pending = _saveState.value as? PlaceSaveState.ListsPending ?: return
        if (pending.placeMissing || !_saveState.compareAndSet(pending, PlaceSaveState.Saving)) return
        viewModelScope.launch { syncLists(pending, onSaved) }
    }

    private fun saveFailed(message: String, nameError: Boolean = false) {
        _saveState.value = PlaceSaveState.Failed(message, nameError)
        _writeEvents.tryEmit(message)
    }

    private suspend fun syncLists(pending: PlaceSaveState.ListsPending, onSaved: () -> Unit) {
        if (pending.remaining.isEmpty()) {
            finishSave(onSaved)
            return
        }
        val completed = pending.completed.toMutableList()
        val remaining = pending.remaining.toMutableList()
        try {
            if (placeRepository.getById(placeId) == null) {
                _saveState.value = pending.copy(placeMissing = true)
                _writeEvents.tryEmit("点位已被删除，清单归属未同步")
                return
            }
            val currentIds = memberListIds()
            for (change in pending.remaining) {
                try {
                    if ((change.listId in currentIds) != change.add) {
                        if (change.add) listRepository.addPlace(placeId, change.listId)
                        else listRepository.removePlace(placeId, change.listId)
                    }
                    completed.add(change)
                    remaining.remove(change)
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (_: Exception) {
                    // 保留此清单的改动待重查，继续处理其余清单。
                }
            }
        } catch (cancel: CancellationException) {
            _saveState.value = PlaceSaveState.ListsPending(completed, remaining)
            throw cancel
        } catch (_: Exception) {
            _saveState.value = PlaceSaveState.ListsPending(completed, remaining, readFailed = true)
            _writeEvents.tryEmit("点位已保存，但清单归属未同步，请重试")
            return
        }
        if (remaining.isEmpty()) {
            finishSave(onSaved)
        } else {
            _saveState.value = PlaceSaveState.ListsPending(completed, remaining)
            _writeEvents.tryEmit("点位已保存，但清单归属未同步，请重试")
        }
    }

    private fun finishSave(onSaved: () -> Unit) {
        _saveState.value = PlaceSaveState.Saved
        onSaved()
    }

    /**
     * 表单负责并会整体写回的字段是否一致。它们与基线不同即视为「别处改过表单内容」；
     * 坐标、地址、区域等不经过表单写回的字段变化不算。
     */
    private fun formOwnedFieldsSame(base: PlaceEntity, current: PlaceEntity): Boolean =
        base.name == current.name &&
            base.categoryId == current.categoryId &&
            base.note == current.note &&
            base.fieldValues == current.fieldValues &&
            base.customSchema == current.customSchema &&
            base.iconKey == current.iconKey &&
            base.visited == current.visited &&
            base.visitedAt == current.visitedAt

    /** 删除点位。
     *  级联带走它在所有行程里的 trip_place 与 schedule（repo 事务语义）。 */
    fun deletePlace(onDone: () -> Unit) {
        viewModelScope.launch {
            placeRepository.delete(placeId)
            onDone()
        }
    }

    /** 删除影响统计（清单数/行程安排数）。 */
    suspend fun impactOfDelete(): com.visualzyzy.chuxingdazi.data.repo.DeleteImpact =
        placeRepository.impactOfDelete(placeId)
}
