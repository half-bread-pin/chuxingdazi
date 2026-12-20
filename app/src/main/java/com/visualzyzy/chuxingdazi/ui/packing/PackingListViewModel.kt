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
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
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

/** 物资数量和准备进度以当前行程的数据库记录为准。 */
@HiltViewModel
class PackingListViewModel @Inject constructor(
    private val savedStateHandle: SavedStateHandle,
    private val packingRepository: PackingRepository,
    private val tripRepository: TripRepository,
) : ViewModel() {

    val tripId: String = savedStateHandle.get<String>("tripId").orEmpty()

    val trip = MutableStateFlow<TripEntity?>(null)

    val items: StateFlow<List<PackingItemEntity>?> =
        if (tripId.isBlank()) {
            MutableStateFlow<List<PackingItemEntity>?>(emptyList()).asStateFlow()
        } else {
            packingRepository.observeItems(tripId)
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
        }

    val input = savedStateHandle.getStateFlow("packingInput", "")
    private val _adding = MutableStateFlow(false)
    val adding = _adding.asStateFlow()
    private val _pendingItemIds = MutableStateFlow<Set<String>>(emptySet())
    val pendingItemIds = _pendingItemIds.asStateFlow()

    data class PendingUndo(val item: PackingItemEntity, val token: Int, val timeoutMillis: Long)

    private val _undo = MutableStateFlow<PendingUndo?>(null)
    val undo: StateFlow<PendingUndo?> = _undo.asStateFlow()

    private var undoToken = 0
    private var undoTimer: Job? = null

    /** 一次性提示（写库失败）。 */
    private val _events = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val events = _events.asSharedFlow()

    private val _feedback = MutableStateFlow<String?>(null)
    val feedback = _feedback.asStateFlow()

    private val _addedId = MutableStateFlow<String?>(null)
    val addedId = _addedId.asStateFlow()

    init {
        if (tripId.isNotBlank()) {
            viewModelScope.launch { trip.value = tripRepository.getById(tripId) }
        }
    }

    fun updateInput(value: String) {
        if (!_adding.value) savedStateHandle["packingInput"] = value
    }

    fun addItem(rawName: String = input.value) {
        if (tripId.isBlank()) {
            showError("行程信息缺失")
            return
        }
        if (rawName.isBlank() || !_adding.compareAndSet(expect = false, update = true)) return
        _feedback.value = null
        viewModelScope.launch {
            try {
                val item = packingRepository.addItem(tripId, rawName)
                if (item == null) {
                    showError("添加失败，请检查物资名称")
                    return@launch
                }
                savedStateHandle["packingInput"] = ""
                _addedId.value = item.id
                _feedback.value = "已添加“${item.name}”"
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                showError("添加失败，输入已保留，请重试")
            } finally {
                _adding.value = false
            }
        }
    }

    fun consumeAddedId(id: String) {
        _addedId.compareAndSet(id, null)
    }

    fun setDone(item: PackingItemEntity, done: Boolean, onCommitted: () -> Unit = {}) {
        if (item.isDone == done) return
        writeItem(item, if (done) "确认" else "取消确认") {
            packingRepository.setDoneVersioned(item.id, item.updatedAt, done)
            onCommitted()
            _feedback.value = if (done) "已确认“${item.name}”" else "已取消确认“${item.name}”"
        }
    }

    fun deleteItem(item: PackingItemEntity, timeoutMillis: Long = 10_000) {
        writeItem(item, "删除") {
            val deleted = packingRepository.packingItemDeleteVersioned(tripId, item.id, item.updatedAt)
            val token = ++undoToken
            undoTimer?.cancel()
            val pending = PendingUndo(deleted, token, timeoutMillis)
            _undo.value = pending
            startUndoTimer(pending)
        }
    }

    fun undoDelete(token: Int? = null) {
        val pending = _undo.value ?: return
        if (token != null && token != pending.token) return
        if (pending.item.id in _pendingItemIds.value) return
        undoTimer?.cancel()
        writeItem(pending.item, "撤销") {
            try {
                packingRepository.restoreItem(pending.item)
                clearUndo(pending.token)
                _feedback.value = "已恢复“${pending.item.name}”"
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (conflict: VersionConflictException) {
                clearUndo(pending.token)
                showError("“${pending.item.name}”已恢复并有新修改，已保留当前内容")
            } catch (failure: Exception) {
                if (_undo.value?.token == pending.token) startUndoTimer(pending)
                throw failure
            }
        }
    }

    private fun startUndoTimer(pending: PendingUndo) {
        undoTimer = viewModelScope.launch {
            delay(pending.timeoutMillis)
            clearUndo(pending.token)
        }
    }

    private fun clearUndo(token: Int) {
        val current = _undo.value ?: return
        if (current.token != token) return
        _undo.value = null
        undoTimer?.cancel()
        undoTimer = null
    }

    private fun writeItem(item: PackingItemEntity, operation: String, write: suspend () -> Unit) {
        if (item.tripId != tripId || item.id in _pendingItemIds.value) return
        _pendingItemIds.value += item.id
        _feedback.value = null
        viewModelScope.launch {
            try {
                write()
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: VersionConflictException) {
                showError("“${item.name}”刚被其他操作修改，这次${operation}未保存，请核对后重试")
            } catch (_: Exception) {
                showError("“${item.name}”${operation}失败，请核对后重试")
            } finally {
                _pendingItemIds.value -= item.id
            }
        }
    }

    private fun showError(message: String) {
        _feedback.value = message
        _events.tryEmit(message)
    }
}
