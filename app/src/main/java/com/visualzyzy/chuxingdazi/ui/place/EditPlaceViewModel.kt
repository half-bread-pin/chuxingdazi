package com.visualzyzy.chuxingdazi.ui.place

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.visualzyzy.chuxingdazi.data.db.entity.CategoryEntity
import com.visualzyzy.chuxingdazi.data.db.entity.ListEntity
import com.visualzyzy.chuxingdazi.data.db.entity.PlaceEntity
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
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** S08 编辑点位。 */
@HiltViewModel
class EditPlaceViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val placeRepository: PlaceRepository,
    private val categoryRepository: CategoryRepository,
    private val listRepository: ListRepository,
) : ViewModel() {

    val placeId: String = savedStateHandle.get<String>("placeId").orEmpty()

    val place: StateFlow<PlaceEntity?> =
        placeRepository.observeById(placeId).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    val categories: StateFlow<List<CategoryEntity>> =
        categoryRepository.observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val allLists: StateFlow<List<ListEntity>> =
        listRepository.observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** 保存失败的一次性提示（版本冲突等），屏层收 Toast；不静默失败。 */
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

    /** 保存点位本体 + 同步清单关系（S08：名称留空回退既有名称；模板字段不校验）。
     *  customSchemaJson：点位自定义字段定义，值已在 fieldValuesJson 里。
     *  iconKey/visited 随「保存」统一落库；首次勾选已到访记 visited_at=now，取消到访置 null。
     *
     *  前置版本取表单基线（[onFormLoaded] 记下的行），不是保存瞬间现读的版本：表单打开期间
     *  别处改过表单负责的字段时，仓储报冲突，本次不写入；草稿留在表单里，基线保持为装载时的
     *  版本不随冲突更新，用户再次点保存仍会被版本守卫拒绝，需返回重新进入页面（重新
     *  [onFormLoaded]）后再修改保存。
     *  只有坐标、地址等表单之外的字段被改过（S06「调整」坐标）时，保存以当前行的版本写入，不报冲突。 */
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
        viewModelScope.launch {
            var saved = false
            try {
                val current = placeRepository.getById(placeId)
                if (current == null) {
                    _writeEvents.tryEmit("点位已被删除")
                    return@launch
                }
                // 表单没装载过时没有基线，只能以现读的行作基线（界面路径不会走到这里）。
                val base = formBase ?: current
                val expected = if (formOwnedFieldsSame(base, current)) current.updatedAt else base.updatedAt
                val now = System.currentTimeMillis()
                try {
                    placeRepository.updateVersioned(placeId, expected) { entity ->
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
                } catch (e: VersionConflictException) {
                    val latest = placeRepository.getById(placeId)
                    if (latest == null) {
                        _writeEvents.tryEmit("点位已被删除")
                    } else {
                        // 保留用户草稿不重填；基线保持不动，重复点保存仍会被版本守卫拒绝，
                        // 需重新装载表单建立新基线后再修改保存。
                        _writeEvents.tryEmit("点位内容被其他操作修改，本次未保存，请返回后重新进入再修改")
                    }
                    return@launch
                } catch (e: DuplicatePlaceException) {
                    _writeEvents.tryEmit("已存在同名且同坐标点位，请修改名称或坐标后重试")
                    return@launch
                } catch (e: CategoryTemplateException) {
                    _writeEvents.tryEmit(e.message ?: "模板字段与点位自定义字段冲突，请更换分类")
                    return@launch
                } catch (e: IllegalArgumentException) {
                    _writeEvents.tryEmit("点位已被删除")
                    return@launch
                }
                // 清单关系同步：新增的加、取消的删（place_list）。
                // 点位本体已落库，关系同步失败时不得回调成功关闭页面，需提示用户返回重进后重试。
                try {
                    (selectedListIds - originalListIds).forEach { listId ->
                        listRepository.addPlace(placeId, listId)
                    }
                    (originalListIds - selectedListIds).forEach { listId ->
                        listRepository.removePlace(placeId, listId)
                    }
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (e: Exception) {
                    _writeEvents.tryEmit("点位已保存，但清单归属未同步，请返回后重新进入再修改")
                    return@launch
                }
                saved = true
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (e: Exception) {
                // 读取或写入的未预期失败：同样发出一次性提示，让屏层复位可提交状态。
                _writeEvents.tryEmit("保存失败，请重试")
            }
            if (saved) onSaved()
        }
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
