package com.visualzyzy.chuxingdazi.ui.packing

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.visualzyzy.chuxingdazi.data.db.entity.PackingItemEntity
import com.visualzyzy.chuxingdazi.data.db.entity.TripEntity
import com.visualzyzy.chuxingdazi.data.repo.PackingRepository
import com.visualzyzy.chuxingdazi.data.repo.TripRepository
import com.visualzyzy.chuxingdazi.data.repo.VersionConflictException
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** 物资清单筛选（只影响可见列表，数量恒为全量统计）。 */
enum class PackingFilter { ALL, PENDING, DONE }

/**
 * S32 物资清单（路由 travel_supplies_list?tripId={tripId}）。
 * 唯一事实源 = Room Flow（按 tripId 隔离）；入口计数、筛选数量、进度全部由它派生。
 * 删除撤销只保留最近一次，token 递增防旧计时器误清新撤销。
 */
@HiltViewModel
class PackingListViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val packingRepository: PackingRepository,
    private val tripRepository: TripRepository,
) : ViewModel() {

    val tripId: String = savedStateHandle.get<String>("tripId").orEmpty()

    val trip = MutableStateFlow<TripEntity?>(null)

    val items: StateFlow<List<PackingItemEntity>> =
        if (tripId.isBlank()) {
            MutableStateFlow(emptyList<PackingItemEntity>()).asStateFlow()
        } else {
            packingRepository.observeItems(tripId)
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
        }

    data class PendingUndo(val item: PackingItemEntity, val token: Int)

    private val _undo = MutableStateFlow<PendingUndo?>(null)
    val undo: StateFlow<PendingUndo?> = _undo.asStateFlow()

    private var undoToken = 0

    /** 一次性提示（写库失败）。 */
    private val _events = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val events = _events.asSharedFlow()

    /** 新增成功后的行 id：屏层据此滚到新项。 */
    private val _addedIds = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val addedIds = _addedIds.asSharedFlow()

    init {
        if (tripId.isNotBlank()) {
            viewModelScope.launch { trip.value = tripRepository.getById(tripId) }
        }
    }

    fun addItem(rawName: String) {
        if (tripId.isBlank()) {
            // 不要静默丢弃输入：屏层通常已拦截，这里兜底提示
            _events.tryEmit("行程信息缺失")
            return
        }
        if (rawName.isBlank()) return
        // 连续添加：先作废当前撤销条，再发起写库
        _undo.value = null
        viewModelScope.launch {
            try {
                val item = packingRepository.addItem(tripId, rawName)
                if (item != null) _addedIds.tryEmit(item.id)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (e: Exception) {
                _events.tryEmit("添加失败：${e.message ?: "未知错误"}")
            }
        }
    }

    fun setDone(item: PackingItemEntity, done: Boolean) {
        clearUndo()
        viewModelScope.launch {
            try {
                // 逐条读当前版本后立即写入：连续快速勾选多条时每条各用自己的版本，
                // 不会因为别的条目推进了版本而互相冲突；同一条目被抢先改过则报冲突、不覆盖。
                val current = packingRepository.getById(item.id) ?: return@launch
                packingRepository.setDoneVersioned(item.id, current.updatedAt, done)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (e: Exception) {
                _events.tryEmit(
                    if (e is VersionConflictException) {
                        "物资刚被其他操作修改，这次勾选没有保存，请重试"
                    } else {
                        "操作失败：${e.message ?: "未知错误"}"
                    },
                )
            }
        }
    }

    fun deleteItem(item: PackingItemEntity) {
        // token 在点击时同步分配：快速连删两项时，只有最后点击的那次删除能写入撤销条，
        // 避免写库完成顺序与点击顺序相反导致撤销对象错位。
        val token = ++undoToken
        viewModelScope.launch {
            try {
                packingRepository.deleteItem(item.id)
                if (token == undoToken) _undo.value = PendingUndo(item, token)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (e: Exception) {
                _events.tryEmit("删除失败：${e.message ?: "未知错误"}")
            }
        }
    }

    fun undoDelete() {
        val pending = _undo.value ?: return
        _undo.value = null
        viewModelScope.launch {
            try {
                packingRepository.restoreItem(pending.item)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (e: Exception) {
                _events.tryEmit("撤销失败：${e.message ?: "未知错误"}")
            }
        }
    }

    /** 关闭撤销条；带 token 时只在仍是同一次删除时关闭（旧计时器不误清新撤销）。 */
    fun clearUndo(token: Int? = null) {
        val current = _undo.value ?: return
        if (token != null && current.token != token) return
        _undo.value = null
    }
}
