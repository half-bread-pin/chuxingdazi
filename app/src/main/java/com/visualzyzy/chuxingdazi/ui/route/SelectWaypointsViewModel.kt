package com.visualzyzy.chuxingdazi.ui.route

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.visualzyzy.chuxingdazi.data.db.entity.CategoryEntity
import com.visualzyzy.chuxingdazi.data.db.entity.PlaceEntity
import com.visualzyzy.chuxingdazi.data.repo.CategoryRepository
import com.visualzyzy.chuxingdazi.data.repo.PlaceRepository
import com.visualzyzy.chuxingdazi.ui.trip.DayRoute
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn

/**
 * S11 选择途经点（§6 S11）：勾选追加到末尾、长按拖拽调序、
 * 「少绕路」= 以当前顺序为初始解的 2-opt 局部改进（不重排用户顺序，只局部优化）。
 */
@HiltViewModel
class SelectWaypointsViewModel @Inject constructor(
    placeRepository: PlaceRepository,
    categoryRepository: CategoryRepository,
    private val routeTransfer: RouteTransfer,
) : ViewModel() {

    val places: StateFlow<List<PlaceEntity>> =
        placeRepository.observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** 第十七轮：选择段搜索区换 ui/common 多模式点位搜索（与清单添加点位同款），需要分类列表。 */
    val categories: StateFlow<List<CategoryEntity>> = categoryRepository.observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** 已选（按顺序）。 */
    val selected = MutableStateFlow<List<PlaceEntity>>(emptyList())
    val toast = MutableStateFlow<String?>(null)
    val selectionIssue = MutableStateFlow<String?>(null)

    /** 完成：写入单例回传给 S10。 */
    fun commitTransfer() {
        val stops = selected.value
        if (stops.isEmpty() || stops.size > DayRoute.MAX_WAYPOINTS) return
        routeTransfer.pendingWayStops = stops.map {
            StopPayload(name = it.name, lat = it.lat, lng = it.lng, placeId = it.id)
        }
    }

    fun toggle(place: PlaceEntity, checked: Boolean? = null) {
        val list = selected.value
        if (checked != null && checked == list.any { it.id == place.id }) return
        when {
            list.any { it.id == place.id } -> {
                selected.value = list.filterNot { it.id == place.id }
                selectionIssue.value = null
            }
            list.size < DayRoute.MAX_WAYPOINTS -> {
                selected.value = list + place
                selectionIssue.value = null
            }
            else -> selectionIssue.value = "本轮最多选择 ${DayRoute.MAX_WAYPOINTS} 个途经点"
        }
    }

    fun move(from: Int, to: Int, expectedId: String? = null) {
        if (expectedId != null && selected.value.getOrNull(from)?.id != expectedId) return
        val list = selected.value.toMutableList()
        if (from == to || from !in list.indices || to !in list.indices) return
        val item = list.removeAt(from)
        list.add(to, item)
        selected.value = list
    }

    fun removeAt(index: Int, expectedId: String? = null) {
        val list = selected.value
        if (index !in list.indices || (expectedId != null && list[index].id != expectedId)) return
        selected.value = list.toMutableList().apply { removeAt(index) }
        selectionIssue.value = null
    }

    fun consumeToast() {
        toast.value = null
    }

    /** 根据直线距离局部优化当前点位顺序，首尾也可移动。 */
    fun twoOpt() {
        val list = selected.value
        if (list.size < 3) {
            toast.value = "至少选 3 个点才需要优化"
            return
        }
        fun distance(places: List<PlaceEntity>) = pathLength(places.map { it.lat to it.lng })
        val before = distance(list)
        var improved = true
        val cur = list.toMutableList()
        var currentDistance = before
        var guard = 0
        while (improved && guard < 64) {
            improved = false
            guard++
            for (i in 0 until cur.size - 1) {
                for (j in i + 1 until cur.size) {
                    val candidate = cur.subList(0, i) + cur.subList(i, j + 1).reversed() + cur.subList(j + 1, cur.size)
                    val candidateDistance = distance(candidate)
                    if (candidateDistance < currentDistance - 1e-6) {
                        cur.clear()
                        cur.addAll(candidate)
                        currentDistance = candidateDistance
                        improved = true
                    }
                }
            }
        }
        if (currentDistance < before - 1.0) {
            selected.value = cur.toList()
            toast.value = "已按直线距离调整顺序"
        } else {
            toast.value = "当前顺序已经比较顺了"
        }
    }

    companion object {
        fun pathLength(pts: List<Pair<Double, Double>>): Double {
            var total = 0.0
            for (i in 0 until pts.size - 1) total += haversineMeters(pts[i], pts[i + 1])
            return total
        }

        fun haversineMeters(a: Pair<Double, Double>, b: Pair<Double, Double>): Double {
            val r = 6371000.0
            val dLat = Math.toRadians(b.first - a.first)
            val dLng = Math.toRadians(b.second - a.second)
            val la = Math.toRadians(a.first)
            val lb = Math.toRadians(b.first)
            val h = sin(dLat / 2) * sin(dLat / 2) + cos(la) * cos(lb) * sin(dLng / 2) * sin(dLng / 2)
            return 2 * r * atan2(sqrt(h), sqrt(1 - h))
        }
    }
}
