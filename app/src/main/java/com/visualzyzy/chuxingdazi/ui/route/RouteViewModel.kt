package com.visualzyzy.chuxingdazi.ui.route

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.tencent.tencentmap.mapsdk.maps.model.LatLng
import com.visualzyzy.chuxingdazi.data.appfunctions.route.RoutePlanningGateway
import com.visualzyzy.chuxingdazi.data.tencent.RoutePlanException
import com.visualzyzy.chuxingdazi.data.tencent.RoutePlanner
import com.visualzyzy.chuxingdazi.data.tencent.RouteScheme
import com.visualzyzy.chuxingdazi.data.tencent.TravelMode
import com.visualzyzy.chuxingdazi.data.db.entity.CategoryEntity
import com.visualzyzy.chuxingdazi.data.repo.CategoryRepository
import com.visualzyzy.chuxingdazi.data.repo.PlaceRepository
import com.visualzyzy.chuxingdazi.data.repo.TripRepository
import com.visualzyzy.chuxingdazi.ui.trip.DayRoute
import com.visualzyzy.chuxingdazi.ui.trip.TripTime
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.LocalDate
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/** S11 回传的途经点载荷（经 savedStateHandle JSON 传递）。 */
@kotlinx.serialization.Serializable
data class StopPayload(
    val name: String,
    val lat: Double,
    val lng: Double,
    val placeId: String? = null,
)

/** S10 路线规划（§6 S10）：待确认/已规划两态，路线只在用户点「确认路线」时计算一次。 */
@HiltViewModel
class RouteViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val placeRepository: PlaceRepository,
    private val tripRepository: TripRepository,
    private val routeTransfer: RouteTransfer,
    categoryRepository: CategoryRepository,
    @dagger.hilt.android.qualifiers.ApplicationContext private val appContext: android.content.Context,
    private val planner: RoutePlanningGateway,
) : ViewModel() {

    enum class Phase { PENDING, PLANNED }

    /** 路线上的一个点（点位库里来的带 placeId；我的位置/搜点无）。 */
    data class Stop(
        val key: String = UUID.randomUUID().toString(),
        val placeId: String?,
        val name: String,
        val lat: Double,
        val lng: Double,
        val isMyLocation: Boolean = false,
    )

    internal data class RouteInput(
        val origin: Stop,
        val destination: Stop,
        val waypoints: List<Stop>,
        val mode: TravelMode,
    )

    private data class Request(val id: Long, val input: RouteInput)

    /** 导航返回刷新起点时记录本次请求与发起时的起点，迟到回调据此核对后丢弃。 */
    private data class OriginRefresh(
        val request: Long,
        val originKey: String,
        val originLat: Double,
        val originLng: Double,
    )

    internal data class ConfirmedPlan(
        val requestId: Long,
        val input: RouteInput,
        val schemes: List<RouteScheme>,
        val selectedIndex: Int,
    ) {
        val scheme: RouteScheme get() = schemes[selectedIndex]
    }

    private var requestId = 0L
    private var planJob: Job? = null
    private var plannedRequest: Request? = null
    private var previewSnapshot: RoutePreviewStore.Snapshot? = null
    private var reorderChanged = false
    private var initialLocationRequested = false
    private var originLocationRequest = 0L
    private var pendingOriginRefresh: OriginRefresh? = null
    private var lastGuideExitAt = 0L
    private val _originRefreshing = MutableStateFlow(false)
    /** 导航返回后正在刷新“我的位置”起点：期间旧方案不可用于预览/导航。 */
    val originRefreshing: StateFlow<Boolean> = _originRefreshing
    val loadingTimeline = MutableStateFlow(false)
    val timelineIssue = MutableStateFlow<String?>(null)

    val origin = MutableStateFlow<Stop?>(null)
    val destination = MutableStateFlow<Stop?>(null)
    val wayStops = MutableStateFlow<List<Stop>>(emptyList())
    val mode = MutableStateFlow(TravelMode.DRIVING)
    val phase = MutableStateFlow(Phase.PENDING)
    val schemes = MutableStateFlow<List<RouteScheme>>(emptyList())
    val selectedScheme = MutableStateFlow(0)
    /** 已规划后改了端点/顺序：旧线保留但 32% 透明（§6 S10 状态机）。 */
    val staleLine = MutableStateFlow(false)
    val loading = MutableStateFlow(false)
    val errorMsg = MutableStateFlow<String?>(null)

    /** 2026-11-23：SDK 明说原因（如 373「起终点距离超长」）→ 一次性简短弹窗态；null = 无弹窗。 */
    val planFailDialogMsg = MutableStateFlow<String?>(null)
    /** 「来自时间轴 · 10/31 周五」标注。 */
    val timelineBadge = MutableStateFlow<String?>(null)
    /** 从时间轴进来后手动改过顺序。 */
    val orderEdited = MutableStateFlow(false)
    /** 我的位置状态：null=获取中，Double=失败占位 NaN。 */
    val myLocation = MutableStateFlow<DoubleArray?>(null)
    val myLocationFailed = MutableStateFlow(false)

    var city: String = "全国"

    // ---- P50（2026-11-03）问题5：路线页相机恢复 ----
    // 进入路线页：新建 MapView 先恢复「本页上次相机」（子页返回时保留用户拖动位置）；
    // 没有则恢复主界面快照（进入路线页时地图不变化）。路线页的相机改动只写 lastCamera，
    // 不写主界面的 Prefs 相机快照 → 退出路线页时主界面地图不变化。
    var lastCamera: com.visualzyzy.chuxingdazi.data.prefs.Prefs.CameraSnapshot? = null

    /** 首次拿到终点时做一次「起点+终点」视野适配（点位详情入口可见终点）；只做一次。 */
    var mapInitDone = false

    /** 首个算路方案到达时做一次全览适配；只做一次。 */
    var schemeFitted = false

    /**
     * P68（2026-11-04）第四轮：S20 导航说明在本条路线页生命周期内只弹一次。
     * ViewModel 与 s10_route 返回栈条目同生命周期——从 S11/S21 子页返回时不会重弹；
     * 重新从主界面进入路线页（新条目、新实例）才会再弹。
     */
    var s20NoticeShown = false

    val categoriesById: StateFlow<Map<String, CategoryEntity>> = categoryRepository.observeAll()
        .map { list -> list.associateBy { it.id } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    /** S30：路线页返回栈条目销毁（popBackStack）时清预览快照——route_preview 生命周期内 S10 条目仍在栈上（VM 存活）。 */
    override fun onCleared() {
        originLocationRequest++
        clearOriginRefresh()
        clearPreview()
        super.onCleared()
    }

    /** 第十七轮：起点/终点「从点位选」浮层换 ui/common 多模式点位搜索（与清单添加点位同款），需要分类列表。 */
    val categories: StateFlow<List<CategoryEntity>> = categoryRepository.observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** 起点/终点「从点位选」用的全量点位。 */
    val places: StateFlow<List<com.visualzyzy.chuxingdazi.data.db.entity.PlaceEntity>> =
        placeRepository.observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private var fromTimeline = false

    /** 时间轴进入：等定位回来再自动算一次（「按这天走」本身即确认，§7.4）。 */
    private var pendingAutoConfirm = false

    init {
        val tripId = savedStateHandle.get<String>("fromTripId")
        val date = savedStateHandle.get<String>("date")
        // 第九轮（2026-11-08）：「从第一个安排的点位出发」——起点 = 当天时间最早的安排，不用我的位置
        val originFromSchedule = savedStateHandle.get<String>("originFromSchedule") == "true"
        if (tripId != null && date != null) {
            initFromTimeline(tripId, date, originFromSchedule, savedStateHandle.get<Long>("tripVersion") ?: 0L)
        }
        // 从点位详情「导航前往」进：预置终点，起点仍为我的位置（待确认态，不请求）
        savedStateHandle.get<String>("destPlaceId")?.takeIf { it.isNotBlank() }?.let { destId ->
            viewModelScope.launch {
                placeRepository.getById(destId)?.let { place ->
                    if (destination.value == null) setDestination(place.toStop())
                }
            }
        }
        // 独立进入：起点等屏幕定位后 setMyLocation
    }

    fun requestInitialLocation(): Boolean {
        if (initialLocationRequested || origin.value != null) return false
        initialLocationRequested = true
        return true
    }

    /** S11/S21 回传（RouteScreen 重组时调用；单例直传，绕开 savedStateHandle）。 */
    fun consumeTransfers() {
        routeTransfer.consumeWayStops()?.let { payloads ->
            addWayStops(payloads.map { Stop(placeId = it.placeId, name = it.name, lat = it.lat, lng = it.lng) })
        }
        routeTransfer.consumeOrigin()?.let { setOrigin(Stop(placeId = it.placeId, name = it.name, lat = it.lat, lng = it.lng)) }
        routeTransfer.consumeDestination()?.let {
            setDestination(Stop(placeId = it.placeId, name = it.name, lat = it.lat, lng = it.lng))
        }
    }

    /** 独立进入（S03「路线」/详情「导航前往」）：只设我的位置，不请求。 */
    fun setMyLocation(lat: Double, lng: Double) {
        if (!lat.isFinite() || !lng.isFinite()) {
            markMyLocationFailed()
            return
        }
        myLocation.value = doubleArrayOf(lat, lng)
        myLocationFailed.value = false
        if (origin.value == null) origin.value = myLocationStop(lat, lng)
        if (errorMsg.value == "正在定位我的位置…") errorMsg.value = null
        if (pendingAutoConfirm) {
            pendingAutoConfirm = false
            confirmRoute()
        }
    }

    fun markMyLocationFailed() {
        myLocationFailed.value = true
        if (errorMsg.value == "正在定位我的位置…") errorMsg.value = null
        if (pendingAutoConfirm) {
            pendingAutoConfirm = false
            errorMsg.value = "未获取到我的位置，点起点行「改为点位」后再确认路线"
        }
    }

    /** 只有最新的主动定位可以替换起点，换站、重算或退出后忽略迟到结果。 */
    fun requestOriginLocation(): Long {
        clearOriginRefresh()
        if (errorMsg.value?.startsWith("未能更新当前位置") == true) errorMsg.value = null
        return ++originLocationRequest
    }

    fun finishOriginLocation(request: Long, lat: Double?, lng: Double?, denied: Boolean = false) {
        if (request != originLocationRequest) return
        originLocationRequest++
        if (pendingOriginRefresh?.request == request) clearOriginRefresh()
        val location = finiteLocation(lat, lng)
        if (location == null) {
            errorMsg.value = if (denied) "未授予定位权限，起点保持不变，可从点位选择起点"
            else "未获取到定位，起点保持不变，请检查系统定位或选择点位"
            return
        }
        val (newLat, newLng) = location
        setOrigin(myLocationStop(newLat, newLng))
        myLocation.value = doubleArrayOf(newLat, newLng)
        myLocationFailed.value = false
        if (errorMsg.value == "正在定位我的位置…") errorMsg.value = null
    }

    /** 导航退出回到路线页后的起点刷新入口；同一退出时间戳只处理一次，非“我的位置”起点不刷新。 */
    fun requestOriginRefreshAfterGuide(guideExitAt: Long): Long {
        if (guideExitAt <= 0L || guideExitAt == lastGuideExitAt) return 0L
        lastGuideExitAt = guideExitAt
        return beginOriginRefresh()
    }

    private fun beginOriginRefresh(): Long {
        val current = origin.value?.takeIf { it.isMyLocation } ?: return 0L
        val request = requestOriginLocation()
        pendingOriginRefresh = OriginRefresh(request, current.key, current.lat, current.lng)
        _originRefreshing.value = true
        if (errorMsg.value == "正在定位我的位置…" || errorMsg.value?.startsWith("未能更新当前位置") == true) {
            errorMsg.value = null
        }
        return request
    }

    /** 导航返回后的定位回调：校验请求序号与发起时的起点，按新坐标更新或保留当前方案。 */
    fun finishOriginRefresh(request: Long, lat: Double?, lng: Double?, denied: Boolean = false) {
        val pending = pendingOriginRefresh
        if (pending == null || pending.request != request || request != originLocationRequest) return
        pendingOriginRefresh = null
        originLocationRequest++
        _originRefreshing.value = false
        val current = origin.value
        if (current == null || !current.isMyLocation || current.key != pending.originKey ||
            current.lat != pending.originLat || current.lng != pending.originLng
        ) {
            return
        }
        val location = finiteLocation(lat, lng)
        if (location == null) {
            errorMsg.value = if (denied) {
                "未能更新当前位置：未授予定位权限，可点定位图标重试或改为点位"
            } else {
                "未能更新当前位置，可点定位图标重试或改为点位"
            }
            return
        }
        val (newLat, newLng) = location
        myLocation.value = doubleArrayOf(newLat, newLng)
        myLocationFailed.value = false
        if (errorMsg.value == "正在定位我的位置…" || errorMsg.value?.startsWith("未能更新当前位置") == true) {
            errorMsg.value = null
        }
        if (originMovedMeters(current.lat, current.lng, newLat, newLng) > ORIGIN_REFRESH_SAME_POSITION_METERS) {
            setOrigin(myLocationStop(newLat, newLng))
        }
    }

    /** null、NaN 与 Infinity 均视为无效定位坐标。 */
    private fun finiteLocation(lat: Double?, lng: Double?): Pair<Double, Double>? {
        val latValue = lat ?: return null
        val lngValue = lng ?: return null
        if (!latValue.isFinite() || !lngValue.isFinite()) return null
        return latValue to lngValue
    }

    /** 导航返回刷新时，10 米内视为原地未动，避免定位抖动使旧方案失效。 */
    private fun originMovedMeters(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
        val dx = Math.toRadians(lng2 - lng1) * kotlin.math.cos(Math.toRadians((lat1 + lat2) / 2.0)) * 6371000.0
        val dy = Math.toRadians(lat2 - lat1) * 6371000.0
        return kotlin.math.hypot(dx, dy)
    }

    private fun clearOriginRefresh() {
        pendingOriginRefresh = null
        _originRefreshing.value = false
    }

    private fun myLocationStop(lat: Double, lng: Double) =
        Stop(placeId = null, name = "我的位置", lat = lat, lng = lng, isMyLocation = true)

    /** 按出发面板展示的站序填充路线，确认起终点齐备后自动算一次。 */
    private fun initFromTimeline(tripId: String, date: String, originFromSchedule: Boolean, tripVersion: Long) {
        fromTimeline = true
        val inputVersion = requestId
        loadingTimeline.value = true
        viewModelScope.launch {
            fun reject(message: String) {
                if (inputVersion != requestId) return
                loadingTimeline.value = false
                timelineIssue.value = message
            }
            val d = runCatching { LocalDate.parse(date) }.getOrNull()
            if (d == null) return@launch reject("日期无效，请返回时间轴重新选择")
            timelineBadge.value = "来自时间轴 · ${TripTime.dateText(d)} ${TripTime.weekdayText(d)}"
            val changed = "当天安排已变化，请返回时间轴重新核对站序"
            val version: Long
            val stops: List<Stop>
            try {
                version = tripRepository.getById(tripId)?.updatedAt ?: return@launch reject(changed)
                if (tripVersion != 0L && version != tripVersion) return@launch reject(changed)
                val dayRoute = DayRoute(tripRepository.schedulesForDay(tripId, date))
                dayRoute.blockedReason(originFromSchedule)?.let { return@launch reject(it) }
                stops = dayRoute.rows.map { row ->
                    placeRepository.getById(row.schedule.placeId)?.toStop()
                        ?: return@launch reject("安排的点位已不存在，请返回时间轴重新核对站序")
                }
                if (tripRepository.getById(tripId)?.updatedAt != version) return@launch reject(changed)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                return@launch reject("无法读取当天安排，请返回时间轴重试")
            }
            if (inputVersion != requestId) return@launch
            if (originFromSchedule) {
                origin.value = stops.first()
                destination.value = stops.lastOrNull()?.takeIf { stops.size > 1 }
                wayStops.value = stops.drop(1).dropLast(1)
            } else {
                destination.value = stops.last()
                wayStops.value = stops.dropLast(1)
            }
            loadingTimeline.value = false
            if (destination.value != null) {
                when {
                    origin.value != null -> confirmRoute()
                    myLocationFailed.value -> errorMsg.value = "未获取到我的位置，请设置起点后再确认路线"
                    else -> pendingAutoConfirm = true
                }
            }
            tripRepository.observeAll()
                .map { trips -> trips.firstOrNull { it.id == tripId }?.updatedAt }
                .distinctUntilChanged()
                .collect { currentVersion ->
                    if (currentVersion != version && timelineIssue.value == null) {
                        markStale()
                        timelineIssue.value = changed
                    }
                }
        }
    }

    private fun com.visualzyzy.chuxingdazi.data.db.entity.PlaceEntity.toStop() =
        Stop(placeId = id, name = name, lat = lat, lng = lng)

    private fun currentInput(): RouteInput? {
        val start = origin.value ?: return null
        val end = destination.value ?: return null
        return RouteInput(start, end, wayStops.value, mode.value)
    }

    private fun isCurrent(request: Request): Boolean = request.id == requestId && request.input == currentInput()

    internal fun confirmedPlan(): ConfirmedPlan? {
        if (_originRefreshing.value) return null
        val ready = plannedRequest?.takeIf(::isCurrent) ?: return null
        val available = schemes.value
        val selected = selectedScheme.value
        if (phase.value != Phase.PLANNED || loading.value || selected !in available.indices) return null
        return ConfirmedPlan(ready.id, ready.input, available, selected)
    }

    internal fun openPreview(waypointColor: (Stop) -> Int?): Boolean {
        val plan = confirmedPlan() ?: return false
        val input = plan.input
        fun Stop.snapshot(color: Int? = null) = RoutePreviewStore.StopSnapshot(name, lat, lng, color)
        val snapshot = RoutePreviewStore.Snapshot(
            mode = input.mode,
            schemes = plan.schemes,
            selectedIndex = plan.selectedIndex,
            origin = input.origin.snapshot(),
            destination = input.destination.snapshot(),
            waypoints = input.waypoints.map { it.snapshot(waypointColor(it)) },
        )
        previewSnapshot = snapshot
        RoutePreviewStore.snapshot.value = snapshot
        return true
    }

    private fun clearPreview() {
        if (RoutePreviewStore.snapshot.value === previewSnapshot) {
            RoutePreviewStore.snapshot.value = null
        }
        previewSnapshot = null
    }

    private fun invalidateRequest() {
        requestId++
        originLocationRequest++
        clearOriginRefresh()
        planJob?.cancel()
        planJob = null
        loading.value = false
        loadingTimeline.value = false
        pendingAutoConfirm = false
        plannedRequest = null
        planFailDialogMsg.value = null
        clearPreview()
    }

    /** 任何输入变更使请求过期，已规划的线仅保留为地图参考。 */
    private fun markStale() {
        invalidateRequest()
        if (schemes.value.isNotEmpty()) {
            staleLine.value = true
        }
        phase.value = Phase.PENDING
        errorMsg.value = null
    }

    fun setMode(m: TravelMode) {
        if (loadingTimeline.value || mode.value == m) return
        mode.value = m
        markStale()
        schemes.value = emptyList()
        staleLine.value = false
    }

    fun swapEnds() {
        val o = origin.value ?: return
        val d = destination.value ?: return
        origin.value = d
        destination.value = o
        if (fromTimeline) orderEdited.value = true
        markStale()
    }

    fun setOrigin(stop: Stop) {
        origin.value = stop
        markStale()
    }

    fun setDestination(stop: Stop) {
        destination.value = stop
        markStale()
    }

    fun addWayStops(stops: List<Stop>) {
        if (stops.isEmpty()) return
        val existing = wayStops.value
        val seen = existing.mapTo(mutableSetOf()) { it.placeId ?: it.key }
        val merged = existing + stops.filter { seen.add(it.placeId ?: it.key) }
        if (merged.size > DayRoute.MAX_WAYPOINTS) {
            errorMsg.value = "途经点最多 ${DayRoute.MAX_WAYPOINTS} 个"
            return
        }
        if (merged == existing) return
        wayStops.value = merged
        if (fromTimeline) orderEdited.value = true
        markStale()
    }

    fun removeWay(index: Int, expectedKey: String? = null) {
        val current = wayStops.value
        if (index !in current.indices || (expectedKey != null && current[index].key != expectedKey)) return
        wayStops.value = current.toMutableList().apply { removeAt(index) }
        if (fromTimeline) orderEdited.value = true
        markStale()
    }

    /** 拖动越过相邻行时换位，立即使旧请求失效。 */
    fun reorderWay(from: Int, to: Int) {
        val current = wayStops.value
        if (from == to || from !in current.indices || to !in current.indices) return
        wayStops.value = current.toMutableList().apply { add(to, removeAt(from)) }
        reorderChanged = true
        markStale()
    }

    fun moveWay(from: Int, to: Int, expectedKey: String? = null) {
        if (expectedKey != null && wayStops.value.getOrNull(from)?.key != expectedKey) return
        reorderWay(from, to)
        onReorderFinished()
    }

    fun onReorderFinished() {
        if (!reorderChanged) return
        reorderChanged = false
        if (fromTimeline) orderEdited.value = true
        markStale()
    }

    fun selectScheme(index: Int) {
        if (confirmedPlan() != null && index in schemes.value.indices && selectedScheme.value != index) {
            selectedScheme.value = index
            clearPreview()
        }
    }

    fun clearPlanFailDialog() {
        planFailDialogMsg.value = null
    }

    fun confirmRoute() {
        if (loadingTimeline.value || timelineIssue.value != null || _originRefreshing.value) return
        val input = currentInput()
        if (input == null) {
            errorMsg.value = when {
                origin.value != null -> "请先设置终点"
                myLocationFailed.value -> "未获取到我的位置，点起点行改为点位或地图搜点"
                else -> "正在定位我的位置…"
            }
            return
        }
        val o = input.origin
        val d = input.destination
        if (o.lat == d.lat && o.lng == d.lng) {
            errorMsg.value = "起点和终点相同"
            return
        }
        markStale()
        val request = Request(requestId, input)
        val requestCity = city
        loading.value = true
        planJob = viewModelScope.launch {
            val from = LatLng(o.lat, o.lng)
            val to = LatLng(d.lat, d.lng)
            try {
                val result = planner.plan(
                    mode = input.mode,
                    origin = from,
                    destination = to,
                    wayPoints = input.waypoints.map { LatLng(it.lat, it.lng) },
                    city = requestCity,
                    departureEpochSec = null,
                )
                if (!isCurrent(request)) return@launch
                if (result.isEmpty()) {
                    errorMsg.value = NO_ROUTE
                } else {
                    schemes.value = result
                    selectedScheme.value = 0
                    plannedRequest = request
                    phase.value = Phase.PLANNED
                    staleLine.value = false
                    if (input.mode != TravelMode.TRANSIT) {
                        com.visualzyzy.chuxingdazi.data.navi.SystemTtsBridge.preheat(appContext)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: RoutePlanException) {
                if (!isCurrent(request)) return@launch
                if (e.sdkMsg != null) {
                    planFailDialogMsg.value = when {
                        "距离" in e.sdkMsg && ("远" in e.sdkMsg || "长" in e.sdkMsg) -> "路线距离超出限制，请分段规划"
                        "网络" in e.sdkMsg -> "无法连接路线服务，请检查网络后重试"
                        else -> NO_ROUTE
                    }
                } else if (input.mode == TravelMode.TRANSIT && input.waypoints.isEmpty()) {
                    val diagnosis = try {
                        RoutePlanner.diagnoseTransitFailure(appContext, from, to, requestCity)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        null
                    }
                    if (isCurrent(request)) errorMsg.value = diagnosis ?: e.message ?: NO_ROUTE
                } else {
                    errorMsg.value = e.message ?: NO_ROUTE
                }
            } catch (e: Exception) {
                if (isCurrent(request)) errorMsg.value = "规划失败，请检查网络和起终点后重试"
            } finally {
                if (isCurrent(request)) loading.value = false
            }
        }
    }

    private companion object {
        const val NO_ROUTE = "未能规划出路线，可能是距离过远或该方式不支持此路线"
        const val ORIGIN_REFRESH_SAME_POSITION_METERS = 10.0
    }
}
