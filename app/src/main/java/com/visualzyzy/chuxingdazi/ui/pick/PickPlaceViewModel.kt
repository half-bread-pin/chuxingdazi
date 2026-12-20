package com.visualzyzy.chuxingdazi.ui.pick

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.visualzyzy.chuxingdazi.data.tencent.MapController
import com.visualzyzy.chuxingdazi.data.db.entity.CategoryEntity
import com.visualzyzy.chuxingdazi.data.db.entity.PlaceEntity
import com.visualzyzy.chuxingdazi.data.repo.CategoryRepository
import com.visualzyzy.chuxingdazi.data.repo.CategoryTemplateException
import com.visualzyzy.chuxingdazi.data.repo.DuplicatePlaceException
import com.visualzyzy.chuxingdazi.data.repo.PlaceRepository
import com.visualzyzy.chuxingdazi.data.repo.VersionConflictException
import dagger.hilt.android.lifecycle.HiltViewModel
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** S06 地图选点添加（§6 S06）。editPlaceId 非空 = S08「调整」模式（只更新坐标/地址）。 */
@HiltViewModel
class PickPlaceViewModel @Inject constructor(
    private val placeRepository: PlaceRepository,
    private val categoryRepository: CategoryRepository,
    private val listRepository: com.visualzyzy.chuxingdazi.data.repo.ListRepository,
    private val regionHealer: com.visualzyzy.chuxingdazi.data.repo.RegionHealer,
) : ViewModel() {

    val categories: StateFlow<List<CategoryEntity>> =
        categoryRepository.observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    // 第六轮（2026-11-06）：S06 地图上也要能看到已有点位标记（显示规则由 S04 筛选设置决定）
    val places: StateFlow<List<PlaceEntity>> =
        placeRepository.observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** 坐标调整失败的一次性提示（版本冲突等），屏层收 Toast。 */
    private val _writeEvents = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val writeEvents = _writeEvents.asSharedFlow()

    /** 调整坐标提交中：屏层禁用重复提交并显示保存中。 */
    private val _adjustSaving = MutableStateFlow(false)
    val adjustSaving: StateFlow<Boolean> = _adjustSaving.asStateFlow()
    private val _newSaving = MutableStateFlow(false)
    val newSaving: StateFlow<Boolean> = _newSaving.asStateFlow()

    /** 调整坐标已保存：由当前屏层消费并走 onSaved，跨配置重建后仍能接续完成回调。 */
    private val _adjustSaved = MutableStateFlow(false)
    val adjustSaved: StateFlow<Boolean> = _adjustSaved.asStateFlow()

    fun consumeAdjustSaved() {
        _adjustSaved.value = false
    }

    /**
     * 调整模式保存入口：写入在 viewModelScope 内执行，旋转屏幕/重组不会取消进行中的写事务。
     * 提交期间忽略重复调用；成功才回调 [onSaved] 并置 [adjustSaved] 供屏层接续，失败由
     * [writeEvents] 提示并恢复可提交状态。
     */
    fun saveAdjustedCoords(
        placeId: String,
        lat: Double,
        lng: Double,
        address: String?,
        province: String? = null,
        city: String? = null,
        onSaved: (() -> Unit)? = null,
    ) {
        if (!_adjustSaving.compareAndSet(false, true)) return
        viewModelScope.launch {
            try {
                val ok = try {
                    updateCoords(placeId, lat, lng, address, province, city)
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (e: Exception) {
                    // 未预期的写入失败也必须发出提示，并保持未保存状态且复位可提交。
                    _writeEvents.tryEmit("位置没有保存，请重试")
                    false
                }
                if (ok) {
                    _adjustSaved.value = true
                    onSaved?.invoke()
                }
            } finally {
                _adjustSaving.value = false
            }
        }
    }

    suspend fun getPlace(placeId: String): PlaceEntity? = placeRepository.getById(placeId)

    /** 第十六轮：新坐标 5 米内已有点位（调整模式排除自身）——保存前软确认用。 */
    suspend fun nearDuplicateOf(lat: Double, lng: Double, excludePlaceId: String? = null): PlaceEntity? =
        placeRepository.findVeryClosePlace(lat, lng, excludePlaceId)

    /** 第十三轮：S04「按清单筛选」——所选清单的点位 id 集（S06 地图标记渲染过滤用）。 */
    suspend fun placeIdsInList(listId: String): Set<String> =
        listRepository.observePlaceIdsInList(listId).first()

    /** 2026-11-24 多选：所选清单点位 id 并集（S06 地图标记渲染过滤用）。 */
    suspend fun placeIdsInLists(listIds: Set<String>): Set<String> =
        listRepository.placeIdsInLists(listIds)

    /** 第七轮：S06 地图就绪 → 触发区域自愈（与 S03/S05b 同节奏）。 */
    fun kickRegionHeal() {
        regionHealer.kick()
    }

    /** 新建入库（§6 S06：名称留空回退逆地理简短名称；模板字段值由调用方编码好传入）。
     *  第七轮：province/city 随保存一并落库（只信百度逆地理；空则留空，由 RegionHealer 自愈补齐）。 */
    fun saveNew(
        lat: Double,
        lng: Double,
        name: String,
        address: String?,
        nameCandidate: String,
        categoryId: String,
        note: String?,
        fieldValuesJson: String,
        customSchemaJson: String = "[]", // 字段模板升级 §3.1：点位自定义字段定义随保存落库
        province: String? = null,
        city: String? = null,
        iconKey: String? = null, // 第十一轮：点位自定义图标（null = 跟随分类图标）
        onSaved: (PlaceEntity) -> Unit,
        onDuplicate: () -> Unit,
    ) {
        if (!_newSaving.compareAndSet(false, true)) return
        viewModelScope.launch {
            val now = System.currentTimeMillis()
            val place = PlaceEntity(
                id = UUID.randomUUID().toString(),
                name = name.trim().ifBlank { nameCandidate.take(16).ifBlank { "已标注地点" } },
                address = address?.takeIf { it.isNotBlank() },
                lat = lat,
                lng = lng,
                categoryId = categoryId,
                iconKey = iconKey?.takeIf { it.isNotBlank() },
                color = null,
                note = note?.takeIf { it.isNotBlank() },
                fieldValues = fieldValuesJson,
                customSchema = customSchemaJson,
                source = PlaceEntity.SOURCE_MAP_PICK,
                poiUid = null,
                province = province,
                city = city,
                visited = false,
                createdAt = now,
                updatedAt = now,
            )
            try {
                placeRepository.add(place)
                viewModelScope.launch {
                    try {
                        regionHealer.markDirty()
                        regionHealer.kick()
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // 地区补全独立于点位保存。
                    }
                }
                onSaved(place)
            } catch (e: com.visualzyzy.chuxingdazi.data.repo.DuplicatePlaceException) {
                onDuplicate()
            } catch (e: CategoryTemplateException) {
                _writeEvents.tryEmit(e.message ?: "模板字段与点位自定义字段冲突，请更换分类")
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                _writeEvents.tryEmit("未能保存点位，请重试")
            } finally {
                _newSaving.value = false
            }
        }
    }

    /** S06 内新建自定义分类（§6 用户反馈 2026-10-31：分类行末「＋」）。@return null = 名称冲突 */
    suspend fun createCategory(name: String, iconKey: String, color: String): CategoryEntity? =
        try {
            categoryRepository.create(name, iconKey, color)
        } catch (e: com.visualzyzy.chuxingdazi.data.repo.NameConflictException) {
            null
        }

    /**
     * 调整模式：只更新坐标与地址（其余字段归 S08 管）。第七轮：坐标变了区域可能也变，一并刷新。
     * 等待写入完成并以返回值告知结果：调用方只在成功时关闭页面，失败留在页面收提示。
     * @return true = 已写入；false = 未写入（点位已删除、版本冲突或同名同坐标冲突，已发提示）
     */
    suspend fun updateCoords(
        placeId: String,
        lat: Double,
        lng: Double,
        address: String?,
        province: String? = null,
        city: String? = null,
    ): Boolean {
        val current = placeRepository.getById(placeId)
        if (current == null) {
            _writeEvents.tryEmit("点位已被删除，位置没有保存")
            return false
        }
        try {
            // 读当前版本后立即带版本写入（同进程串行交互，读与写之间没有第二次写入）；
            // 被抢先时仓储在事务内拒绝，这里提示并按最新数据刷新，不覆盖。
            placeRepository.updateVersioned(placeId, current.updatedAt) {
                it.copy(
                    lat = lat,
                    lng = lng,
                    address = address?.takeIf { text -> text.isNotBlank() } ?: it.address,
                    province = province ?: it.province,
                    city = city ?: it.city,
                )
            }
        } catch (e: VersionConflictException) {
            _writeEvents.tryEmit("点位刚被其他操作修改，位置没有保存，请重试")
            return false
        } catch (e: IllegalArgumentException) {
            _writeEvents.tryEmit("点位已被删除，位置没有保存")
            return false
        } catch (e: DuplicatePlaceException) {
            _writeEvents.tryEmit("已存在同名且坐标相同的点位，位置没有保存")
            return false
        }
        // 坐标写入已提交；区域刷新只是后置的 best-effort 动作，失败不能回传成「位置没有保存」。
        try {
            regionHealer.markDirty() // 点位数据变了 → healthy 标志置 false（区域可能缺失）
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            // 标志写入失败不影响已落库的坐标。
        }
        try {
            regionHealer.kick()
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            // 后台自愈触发失败不影响已落库的坐标。
        }
        return true
    }
}
