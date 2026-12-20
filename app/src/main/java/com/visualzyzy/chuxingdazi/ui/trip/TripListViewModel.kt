package com.visualzyzy.chuxingdazi.ui.trip

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.visualzyzy.chuxingdazi.data.db.entity.TripEntity
import com.visualzyzy.chuxingdazi.data.repo.PlaceRepository
import com.visualzyzy.chuxingdazi.data.repo.TripRepository
import com.visualzyzy.chuxingdazi.ui.common.RenameResult
import com.visualzyzy.chuxingdazi.ui.common.fullDateText
import com.visualzyzy.chuxingdazi.ui.common.renameFromBaseline
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.LocalDate

@HiltViewModel
class TripListViewModel @Inject constructor(
    private val tripRepository: TripRepository,
    private val scheduleRepository: com.visualzyzy.chuxingdazi.data.repo.ScheduleRepository,
    private val placeRepository: PlaceRepository,
) : ViewModel() {

    val trips: StateFlow<List<TripEntity>> =
        tripRepository.observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val scheduleCountByTrip: StateFlow<Map<String, Int>> =
        scheduleRepository.countByTrip()
            .map { list -> list.associate { it.tripId to it.cnt } }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    val placeCountByTrip: StateFlow<Map<String, Int>> =
        tripRepository.observePlaceCountByTrip()
            .map { list -> list.associate { it.tripId to it.cnt } }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    fun isOngoing(trip: TripEntity, today: LocalDate): Boolean {
        val s = TripTime.parse(trip.startDate) ?: return false
        val e = TripTime.parse(trip.endDate) ?: return false
        return !today.isBefore(s) && !today.isAfter(e)
    }

    fun dateRangeText(trip: TripEntity): String {
        val s = TripTime.parse(trip.startDate)
        val e = TripTime.parse(trip.endDate)
        return when {
            s == null -> "未定日期"
            e == null -> "${fullDateText(s)}起，结束日期未定"
            else -> "${fullDateText(s)}至${fullDateText(e)} · ${
                java.time.temporal.ChronoUnit.DAYS.between(s, e).toInt() + 1
            } 天"
        }
    }

    /** 进行中优先，其次是未来、未定日期、已结束的行程。 */
    fun sortTrips(trips: List<TripEntity>, today: LocalDate): List<TripEntity> = trips.sortedWith(
        compareBy(
            { trip ->
                val s = TripTime.parse(trip.startDate)
                val e = TripTime.parse(trip.endDate)
                when {
                    s != null && e != null && !today.isBefore(s) && !today.isAfter(e) -> 0 // 进行中
                    s != null && s.isAfter(today) -> 1 // 未来
                    s == null -> 2 // 未定日期
                    else -> 3 // 已结束
                }
            },
            { trip ->
                val s = TripTime.parse(trip.startDate)
                if (s != null && !s.isBefore(today)) {
                    java.time.temporal.ChronoUnit.DAYS.between(today, s)
                } else {
                    Long.MAX_VALUE / 2
                }
            },
            { trip ->
                val e = TripTime.parse(trip.endDate)
                e?.let { -java.time.temporal.ChronoUnit.DAYS.between(today, it) } ?: Long.MIN_VALUE
            },
        ),
    )

    internal suspend fun rename(baseline: TripEntity, newName: String): RenameResult =
        renameFromBaseline(
            originalName = baseline.name,
            originalUpdatedAt = baseline.updatedAt,
            readCurrent = { tripRepository.getById(baseline.id)?.let { it.name to it.updatedAt } },
        ) { expectedUpdatedAt ->
            tripRepository.updateTripVersioned(
                tripId = baseline.id,
                expectedUpdatedAt = expectedUpdatedAt,
                newName = newName,
                startDate = null,
                endDate = null,
            )
        }

    fun delete(id: String) {
        viewModelScope.launch { tripRepository.delete(id) }
    }
}

/** S05/S24/S23 共用的勾选列表数据。 */
data class SelectablePlace(val place: com.visualzyzy.chuxingdazi.data.db.entity.PlaceEntity, val selected: Boolean)

/** 简易时间日期存储（S24 临时选择）。 */
data class DateRange(val start: LocalDate?, val end: LocalDate?)
