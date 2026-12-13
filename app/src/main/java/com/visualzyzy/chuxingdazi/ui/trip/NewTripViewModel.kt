package com.visualzyzy.chuxingdazi.ui.trip

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.visualzyzy.chuxingdazi.data.db.entity.CategoryEntity
import com.visualzyzy.chuxingdazi.data.db.entity.PlaceEntity
import com.visualzyzy.chuxingdazi.data.repo.CategoryRepository
import com.visualzyzy.chuxingdazi.data.repo.InitialTripSchedule
import com.visualzyzy.chuxingdazi.data.repo.PlaceRepository
import com.visualzyzy.chuxingdazi.data.repo.TripRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.LocalDate
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@HiltViewModel
class NewTripViewModel @Inject constructor(
    private val tripRepository: TripRepository,
    placeRepository: PlaceRepository,
    categoryRepository: CategoryRepository,
) : ViewModel() {

    val places: StateFlow<List<PlaceEntity>> =
        placeRepository.observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** 选点时支持按分类搜索。 */
    val categories: StateFlow<List<CategoryEntity>> =
        categoryRepository.observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _isCreating = MutableStateFlow(false)
    val isCreating = _isCreating.asStateFlow()
    private val _creationError = MutableStateFlow<String?>(null)
    val creationError = _creationError.asStateFlow()

    fun create(
        name: String,
        startDate: LocalDate?,
        endDate: LocalDate?,
        placeIds: Set<String>,
        placeTimes: Map<String, Pair<Int, Int>> = emptyMap(),
        onCreated: (String) -> Unit,
    ) {
        if (!_isCreating.compareAndSet(expect = false, update = true)) return
        _creationError.value = null
        viewModelScope.launch {
            try {
                val trip = try {
                    // 没有开始日期或没有填齐时间的点位进入待安排池。
                    val initialSchedules = if (startDate == null) emptyList() else placeTimes.map { (placeId, range) ->
                        InitialTripSchedule(placeId, range.first, range.second)
                    }
                    tripRepository.create(
                        name = name,
                        startDate = startDate?.toString(),
                        endDate = endDate?.toString(),
                        initialPlaceIds = placeIds.toList(),
                        initialSchedules = initialSchedules,
                    )
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (_: Exception) {
                    _creationError.value = "行程未创建，输入已保留，请重试"
                    return@launch
                }
                onCreated(trip.id)
            } finally {
                _isCreating.value = false
            }
        }
    }
}
