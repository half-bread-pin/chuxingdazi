package com.visualzyzy.chuxingdazi.data.navi

import android.content.Context
import android.util.Log
import com.tencent.tencentmap.mapsdk.maps.model.LatLng
import com.visualzyzy.chuxingdazi.data.tencent.LbsStatus
import com.visualzyzy.chuxingdazi.data.tencent.LbsStatusCategory
import com.visualzyzy.chuxingdazi.data.tencent.RoutePlanException
import com.visualzyzy.chuxingdazi.data.tencent.RoutePlanner
import com.visualzyzy.chuxingdazi.data.tencent.RouteScheme
import com.visualzyzy.chuxingdazi.data.tencent.RouteStepInfo
import com.visualzyzy.chuxingdazi.data.tencent.RouteStepKind
import com.visualzyzy.chuxingdazi.data.tencent.StationLite
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 行程链上的一个命名点（途经点/终点；S31 执行态重算推「剩余途经点」用）。 */
data class NodeLite(val name: String, val lat: Double, val lng: Double) {
    val latLng: LatLng get() = LatLng(lat, lng)
}

/** 断链选择卡选项（§3.4 场景 A 导航版）。 */
enum class BreakChoice { WALK, BIKE, WAIT_FIRST_BUS, RETRY, EXIT }

/** 坐过站卡选项（§3.3c）。 */
enum class OvershotChoice { NEXT_STATION, ALREADY_OFF, EXIT }

/** 当前段形态（§3.1 底部卡片两态 + 替代追踪态）。 */
enum class BusLegPhase { IDLE, WALK, WAITING, RIDING, TRACKED, ARRIVED }

/** 乘车卡 UI 快照（编排器刷新；BusRideCard/站序弹窗按此渲染）。 */
data class RidingUi(
    val kind: RouteStepKind,
    val lineTitle: String,
    val direction: String,
    val runningStatus: Int?,          // 300/301/302/303；null=未回传不显示徽标
    val boardName: String,
    val alightName: String,
    val stationNames: List<String>,   // 上车→下车经停序列（站序弹窗；空=服务端未给站序）
    val passedCount: Int,             // 已过站数（不含下一站）
    val totalCount: Int,              // 本次乘坐总站数（board→alight 子集；空数据兜底 stationCount 再兜 1，审计 ⚠️6）
    val nextStation: String?,         // 下一站名
    val remainingCount: Int,          // 还剩几站（含下一站到下车站）
    val bannerLevel: Int,             // 0 无 / 1 黄「准备下车」/ 2 红「马上到站」
    val bannerText: String?,
    val hasNextAfterAlight: Boolean,  // 坐过站卡「在下一站下车」可选项
    val boardExit: String? = null,    // 地铁进站口名（null=公交或站内换乘上车）
    val alightExit: String? = null,   // 地铁出站口名（null=公交或站内换乘下车）
    val rideCount: Int? = null,       // 地铁真实乘坐站数（等车卡「坐 N 站」用；公交为 null 走 totalCount）
    val boardInStation: Boolean = false, // 上车为站内换乘（无进站口且上一步是地铁）
    val alightInStation: Boolean = false, // 下车为站内换乘（无出站口且下一步是地铁）
)

/** 停运检查提示（只提醒不改方案；见 [BusSegmentOrchestrator] 服务检查）。 */
data class ServiceNotice(
    val lineTitle: String?,   // 本段线路名（展示用）
    val reason: String,       // 主文案
    val detail: String?,      // 官方说明原文（NoTransit 时第二行小字）
)

/** 断链卡 UI 快照（§3.4）。 */
data class BreakUi(
    val fromName: String,
    val toName: String,
    val canWaitFirstBus: Boolean,
    val retryWalk: Boolean,   // 引擎步行段启动失败的重试形态（只给 重试/结束）
    val reason: String?,
)

/** S31 公交导航编排 UI 总状态。 */
data class BusUiState(
    val steps: List<RouteStepInfo> = emptyList(),
    val currentIndex: Int = 0,
    val phase: BusLegPhase = BusLegPhase.IDLE,
    val waitingFix: Boolean = false,           // 步行段引擎尚未开始引导（等待定位）
    val riding: RidingUi? = null,              // WAITING/RIDING 两形态共用数据源
    val stationDialogOpen: Boolean = false,
    val tripDialogOpen: Boolean = false,       // 行程分段弹窗（点段进度条弹出）
    val earlyAlightConfirm: Boolean = false,   // §3.3b >300m 轻确认框
    val breakInfo: BreakUi? = null,
    val overshotFrom: String? = null,          // 坐过站卡：疑似坐过的站名
    val overshotHasNext: Boolean = false,      // 坐过站卡「在下一站下车」可选（随 overshotFrom 一并发布；
    // 2026-11-26 审计修复：旧实现读 state.riding——坐过站触发时 phase=WALK riding=null 恒 false）
    val switching: Boolean = false,            // 段切换中（alight→切段窗）：主按钮换「正在切换…」禁用防重复触发（审计 ⚠️5；详情按钮仍可点）
    val arrived: Boolean = false,
    val enterStationVisible: Boolean = false,  // 步行段右下角「我已进站」按钮可见
    val serviceNotice: ServiceNotice? = null,  // 停运检查提示（只提醒不改方案）
)

/**
 * S31 公交导航段编排状态机（2026-11-26 实装，方案 §三/§四 定稿）：
 * - 步行段 = 引擎真引导（Activity 侧 searchRoute+startNavigation；到达态 App 侧切段）；
 * - 乘车段 = 沿线投影追踪（[PolylineProjector]）+ 乘车卡两形态 + 到站自动切段
 *   （距下车站 <50m 且速度 ≤2.5m/s，宁早勿晚，无累计位移类保守条件——用户明令）；
 * - 横幅视觉阈值 500m 黄 / 150m 红（只升不降，触发即震动；与「我已到站」按钮 300m 分流、
 *   自动切段 50m 组合三套阈值互不干扰，方案 §3.2/§3.3/§3.3b）；
 * - 双算制：异常流程（坐过站/断链/替代追踪）按真实时刻+真实位置重算（[RoutePlanner.planTransit]），
 *   失败 → 断链卡；正常切段不重算，直接走用户选定的下一段；
 * - 坐过站检测窗 = 自动切段后 3 分钟内 >3m/s 且远离下车站 >100m（§3.3c，时序=切段后才检测）；
 * - 地铁段 = 单一静态卡（无动态站序/横幅/震动），到站靠「我已到站」；进站切换 = 步行段距上车站
 *   120m 内，或定位变地下（连续 6s 不可信）且距站 400m 内，或用户点「我已进站」。
 * 引擎交互全部经 [Listener] 由 Activity 执行，本类只做纯编排（审计可复核）。
 */
class BusSegmentOrchestrator(
    private val context: Context,
    private val scope: CoroutineScope,
    private val listener: Listener,
) {
    interface Listener {
        /** 引擎引导一段步行（from→to；isFinal=最后一段步行）。 */
        fun startWalkLeg(from: LatLng, to: LatLng, isFinal: Boolean)

        /** 显式结束当前引擎引导（切段/坐过站回乘车时调；Activity 侧按 isNavigating 守卫）。 */
        fun stopEngine()

        /** 乘车段/替代段地图叠加：本段折线高亮 + 上/下车站标记 + 相机适配。 */
        fun showRideOverlays(step: RouteStepInfo)

        fun clearRideOverlays()

        /** UI 状态发布（主线程）。 */
        fun onUiStateChanged(state: BusUiState)

        fun toast(msg: String)

        /** 站级纯视觉+震动（用户令：无 TTS）。double=true 双震动。 */
        fun vibrate(double: Boolean)

        /** 到达收口（Activity 出到达卡 1.5s 后退出）。 */
        fun onArrived()

        /** 结束导航（断链/坐过站卡「结束」）。 */
        fun exitAll()
    }

    // ---- 阈值（方案定稿值，勿混用）----
    private companion object {
        const val TAG = "BusOrch"
        const val RIDE_FORM_COMPRESS_M = 20f           // 等车卡→极简条：投影推进 >20m
        const val BANNER_YELLOW_M = 500f               // 黄横幅（视觉）
        const val BANNER_RED_M = 150f                  // 红横幅（视觉）
        const val BUTTON_SPLIT_M = 300f                // 「我已到站」分流（≤300m 正常切段）
        const val AUTO_ALIGHT_M = 50f                  // 自动切段距离（配 ≤2.5m/s）
        const val AUTO_ALIGHT_SPEED = 2.5f             // 自动切段速度上限 m/s
        const val OVERSHOT_SPEED = 3.0f                // 坐过站速度下限 m/s
        const val OVERSHOT_DIST_M = 100f               // 坐过站远离下车站距离
        const val OVERSHOT_WINDOW_MS = 3 * 60 * 1000L  // 坐过站检测窗 3 分钟
        const val DRIFT_HOLD_M = 50f                   // 投影倒退 >50m 视为漂移丢点
        const val WALK_REANCHOR_DIST_M = 40.0           // 出站/进程恢复重锚：首个可信定位距起点 ≥ 此值
        const val NO_FIX_HIDE_MS = 10_000L             // 连续无 fix >10s 横幅暂隐
        const val TRANSFER_MARK_M = 80.0               // 途经点消费判定（切段点 80m 内）
        const val GAP_ENTER_M = 15.0                   // 步行段起终点过近跳过引擎
        const val DEST_NEAR_M = 100.0                  // 重算起点已近终点 → 直接收口
        // 近终点步行兜底：transit 全链重算对「终点本身是公交枢纽」永远返回带车链（真机 19:32
        // 实锤 827→地铁→827 循环），链不收敛永不到达 §四「最后一段步行」——距终点 <1km 改
        // 直接步行接力（=方案 §3.3b「重算步行段变为当前位置→最终终点」语义）
        const val REPLAN_WALK_FALLBACK_M = 1000.0
        // 2026-11-26 审计裁决 #2：兜底补 toast，但紧随自动切段 toast（2s 内）不重复——
        // 原则=手动/静默路径必可感知、自动路径不轰炸
        const val TOAST_DEDUPE_MS = 2000L
    }

    private val _state = kotlinx.coroutines.flow.MutableStateFlow(BusUiState())
    val state: kotlinx.coroutines.flow.StateFlow<BusUiState> = _state

    private var steps: MutableList<RouteStepInfo> = mutableListOf()
    private var index = 0
    private var waypoints: List<NodeLite> = emptyList()
    private var dest: NodeLite? = null
    private var finalDestName: String = ""

    // 乘车段运行时
    private var projector: PolylineProjector? = null
    private var rideStations: List<Pair<StationNameLoc, Float>> = emptyList() // 站名位置 → 沿线里程
    private var alightLoc: LatLng? = null
    private var alightAlongM = 0f
    private var lastAlongM = 0f
    private var bannerLatch = 0              // 横幅只升不降
    private var lastFixAt = 0L
    private var alightTriggered = false      // 本段切段只发一次
    private var currentStep: RouteStepInfo? = null

    // 定位可信度与进站切换（provider==gps 为可信；地下占位帧 provider==network）
    private var lastFixTrusted = false
    private var walkSeenTrusted = false       // 本步行段内是否收到过可信定位
    private var untrustedSinceMs: Long? = null // 连续不可信定位起点（null=当前帧可信）
    private var walkOrigin: LatLng? = null    // 本步行段算路起点（重锚距离基准）
    private var walkTarget: LatLng? = null    // 本步行段终点
    private var walkIsFinal = false
    private var reanchorPending = false       // 出站后等 GPS 恢复重算一次
    private var walkTrustedStreak = 0         // 步行段内连续可信帧数

    // 停运检查（每段最多查一次；用户「继续原方案」后不再提示本段）
    private var serviceCheckJob: Job? = null
    private var serviceCheckedForStep = false
    private var serviceDismissedForStep = false

    // 坐过站检测窗（§3.3c）
    private var windowUntil = 0L
    private var windowBase: LatLng? = null
    private var windowStep: RouteStepInfo? = null
    private var windowStepIndex = -1           // 被顺延乘车段的真实下标（切段前记录）
    private var overshotFired = false
    // 窗口关闭的墙钟时刻（随快照落盘；进程恢复时按剩余时间决定是否重建窗口）
    private var windowEndEpochMs: Long? = null
    private var restoredWindowEndEpochMs: Long? = null
    private var lastAutoAlightToastAt = 0L     // 自动切段 toast 时刻（兜底 toast 去重，裁决 #2）

    // 断链/重算
    private var replanJob: Job? = null
    // 断链替代段的目标是中途途经点（不是最终终点）：走完要执行态重算接续
    private var degradedLegContinues = false
    // 已发起接续重算/收口：引擎重复到达回调的守卫
    private var degradedHandoffStarted = false
    // 已消费途经点数（单调，只增不减）
    private var waypointCursor = 0
    private var breakShown = false

    private var lastFixLat: Double? = null
    private var lastFixLng: Double? = null

    private data class StationNameLoc(val name: String, val lat: Double, val lng: Double)

    // ---- 生命周期 ----

    fun begin(
        scheme: RouteScheme,
        wayPoints: List<NodeLite>,
        destination: NodeLite,
        startIndex: Int = 0,
        restored: Boolean = false,
        restoredDegradedContinues: Boolean = false,
        restoredOvershotWindowEndEpochMs: Long? = null,
    ) {
        steps = scheme.steps.toMutableList()
        waypoints = wayPoints
        dest = destination
        finalDestName = destination.name
        // 替代段接续意图只存在内存里，恢复时必须从快照回填，否则替代段走完会被当末段收口
        degradedLegContinues = restored && restoredDegradedContinues
        degradedHandoffStarted = false
        // 坐过站窗也是纯内存态：快照记录窗口关闭的墙钟时刻，恢复时按剩余时间重建
        restoredWindowEndEpochMs = if (restored) restoredOvershotWindowEndEpochMs else null
        waypointCursor = 0
        // 空步骤兜底：coerceIn(0, -1) 会抛 IllegalArgumentException
        index = if (steps.isEmpty()) 0 else startIndex.coerceIn(0, steps.lastIndex)
        enterStep()
        if (restored && steps.isNotEmpty()) restoreInStep()
    }

    /**
     * 恢复进入当前段：公交/地铁直接乘车态（不走等车卡）；步行段先按折线首点起跑，
     * 等首个可信定位后用真实位置重算一次；被杀时若坐过站窗仍在有效期内，
     * 按快照记录的窗口结束时刻重建（手动切段/窗口已过期不重建）。
     */
    private fun restoreInStep() {
        when (currentStep?.kind) {
            RouteStepKind.WALK -> {
                reanchorPending = true
                val remaining = restoredOvershotWindowRemainingMs(
                    restoredWindowEndEpochMs,
                    System.currentTimeMillis(),
                )
                if (remaining != null) {
                    val prev = steps.getOrNull(index - 1)
                    val base = restoredOvershotWindowBase(
                        prevKind = prev?.kind,
                        prevAlightLoc = prev?.alightLoc,
                        prevPolylineEnd = prev?.points?.lastOrNull(),
                    )
                    if (base != null) {
                        windowUntil = android.os.SystemClock.elapsedRealtime() + remaining
                        windowEndEpochMs = restoredWindowEndEpochMs
                        windowBase = base
                        windowStep = prev
                        windowStepIndex = index - 1
                        overshotFired = false
                    }
                }
            }
            RouteStepKind.BUS, RouteStepKind.SUBWAY -> compressToRiding()
            else -> Unit // BIKE/TRACKED 靠 onLocation 沿线追踪，无需额外动作
        }
    }

    /** 全量重置（复用实例时）。 */
    fun reset() {
        steps = mutableListOf()
        index = 0
        waypoints = emptyList()
        dest = null
        projector = null
        rideStations = emptyList()
        bannerLatch = 0
        alightTriggered = false
        overshotFired = false
        degradedLegContinues = false
        degradedHandoffStarted = false
        waypointCursor = 0
        breakShown = false
        windowUntil = 0
        windowStep = null
        windowBase = null
        windowStepIndex = -1
        windowEndEpochMs = null
        restoredWindowEndEpochMs = null
        serviceCheckJob?.cancel()
        serviceCheckedForStep = false
        serviceDismissedForStep = false
        walkSeenTrusted = false
        untrustedSinceMs = null
        reanchorPending = false
        walkTrustedStreak = 0
        _state.value = BusUiState()
    }

    fun cancelPending() {
        replanJob?.cancel()
        serviceCheckJob?.cancel()
    }

    // ---- 步进 ----

    private fun enterStep() {
        degradedHandoffStarted = false // 进入新段：允许该段重新发起接续/收口
        val step = steps.getOrNull(index)
        currentStep = step
        if (step == null) {
            arriveFinal()
            return
        }
        breakShown = false
        alightTriggered = false
        bannerLatch = 0
        serviceCheckedForStep = false
        serviceDismissedForStep = false
        serviceCheckJob?.cancel()
        when (step.kind) {
            RouteStepKind.WALK -> enterWalk(step)
            RouteStepKind.BIKE -> enterTracked(step) // 断链换骑行的替代追踪段
            RouteStepKind.BUS, RouteStepKind.SUBWAY -> enterRide(step)
            else -> { // DRIVE 等不出现在公交链；防御性跳过
                index++
                enterStep()
            }
        }
    }

    private fun enterWalk(step: RouteStepInfo) {
        walkSeenTrusted = false
        untrustedSinceMs = null
        walkTrustedStreak = 0
        reanchorPending = false
        val prev = steps.getOrNull(index - 1)
        val lastFix = lastFixLat?.let { lat -> lastFixLng?.let { lng -> LatLng(lat, lng) } }
        val choice = chooseWalkOrigin(
            lastFix = lastFix,
            lastFixTrusted = lastFixTrusted,
            prevStepKind = prev?.kind,
            prevAlightLoc = prev?.alightLoc,
            prevPolylineEnd = prev?.points?.lastOrNull(),
            polylineFirst = step.points.firstOrNull(),
        )
        val from = choice.origin ?: dest?.latLng ?: return
        val to = walkEndOf(step) ?: return
        walkOrigin = from
        walkTarget = to
        walkIsFinal = index == steps.lastIndex
        reanchorPending = choice.waitForGps
        if (distanceM(from.latitude, from.longitude, to.latitude, to.longitude) < GAP_ENTER_M) {
            // 衔接点就在目标旁（重算起点≈下一上车站）：跳过引擎直接推进
            listener.clearRideOverlays()
            if (walkIsFinal) {
                arriveFinal()
            } else {
                index++
                enterStep()
            }
            return
        }
        val next = steps.getOrNull(index + 1)
        val board = boardPointOf(next)
        publish(
            BusUiState(
                steps = steps.toList(),
                currentIndex = index,
                phase = BusLegPhase.WALK,
                waitingFix = true,
                enterStationVisible = shouldShowEnterStationButton(
                    isWalk = true,
                    nextIsSubway = next?.kind == RouteStepKind.SUBWAY,
                    prevIsSubway = prev?.kind == RouteStepKind.SUBWAY,
                    boardLat = board?.latitude,
                    boardLng = board?.longitude,
                    lat = lastFix?.latitude,
                    lng = lastFix?.longitude,
                ),
            ),
        )
        listener.clearRideOverlays()
        listener.startWalkLeg(from, to, isFinal = walkIsFinal)
    }

    /** 断链换骑行的替代追踪段：画线 + 沿线追踪，到目标 50m 内衔接重算（无引擎引导）。 */
    private fun enterTracked(step: RouteStepInfo) {
        projector = PolylineProjector(step.points)
        lastAlongM = 0f
        publish(
            BusUiState(
                steps = steps.toList(),
                currentIndex = index,
                phase = BusLegPhase.TRACKED,
            ),
        )
        listener.clearRideOverlays()
        listener.showRideOverlays(step)
    }

    /** 步行段终点：下一乘车段的上车站；无则本段折线末点；再无则最终终点。 */
    private fun walkEndOf(step: RouteStepInfo): LatLng? {
        val next = steps.getOrNull(index + 1)
        if (next != null && (next.kind == RouteStepKind.BUS || next.kind == RouteStepKind.SUBWAY)) {
            next.boardLoc?.let { return it }
            next.stations.firstOrNull()?.let { return LatLng(it.lat, it.lng) }
        }
        step.points.lastOrNull()?.let { return it }
        return dest?.latLng
    }

    // ---- 乘车段 ----

    private fun enterRide(step: RouteStepInfo) {
        listener.clearRideOverlays()
        listener.showRideOverlays(step)
        val pts = step.points
        projector = PolylineProjector(pts)
        lastAlongM = 0f
        lastFixAt = 0L
        alightTriggered = false
        bannerLatch = 0
        overshotFired = false

        // 下车站锚点（缺几何时退化为站坐标直线判据）
        alightLoc = step.alightLoc
            ?: pts.lastOrNull()
            ?: step.stations.lastOrNull()?.let { LatLng(it.lat, it.lng) }
        alightAlongM = if (pts.size >= 2) {
            alightLoc?.let { projector!!.project(it.latitude, it.longitude).alongM } ?: 0f
        } else {
            0f
        }

        // 经停站序列（上车→下车子集，按沿线里程排序）
        val boardAnchor = step.boardLoc ?: pts.firstOrNull()
        val boardAlong = if (pts.size >= 2) {
            boardAnchor?.let { projector!!.project(it.latitude, it.longitude).alongM } ?: 0f
        } else {
            0f
        }
        rideStations = step.stations
            .map { StationNameLoc(it.name, it.lat, it.lng) }
            .map { st -> st to (if (pts.size >= 2) projector!!.project(st.lat, st.lng).alongM else 0f) }
            .filter { (_, along) -> along >= boardAlong - 30f && along <= alightAlongM + 30f }
            .sortedBy { (_, along) -> along }
        if (rideStations.isEmpty() && (step.stationCount ?: 0) > 0) {
            // 服务端未给站序 → 只按站数估算推进（站名缺省，站序弹窗给通用行）
            val cnt = step.stationCount!!
            val span = alightAlongM.coerceAtLeast(1f)
            rideStations = (0 until cnt).map { i ->
                StationNameLoc("", 0.0, 0.0) to (span * i / cnt)
            }
        }

        val phase = if (step.kind == RouteStepKind.SUBWAY) BusLegPhase.RIDING else BusLegPhase.WAITING
        publish(
            BusUiState(
                steps = steps.toList(),
                currentIndex = index,
                phase = phase,
                riding = ridingUi(step, 0),
            ),
        )
        if (step.kind == RouteStepKind.SUBWAY) {
            // 地铁段：单一静态卡，进入即乘车态；无等车停留、无时间估算、无横幅
        } else {
            // 公交：起点即站台（上一步衔接点就在上车站旁）→ 直接乘车态
            val atStation = (lastFixLat?.let {
                distanceM(it, lastFixLng ?: 0.0, boardAnchor?.latitude ?: 0.0, boardAnchor?.longitude ?: 0.0)
            } ?: Double.MAX_VALUE) < AUTO_ALIGHT_M
            if (atStation) compressToRiding()
        }
        startServiceCheck(step)
    }

    /** 等车卡 → 乘车极简条（GPS 推进 >20m / 起点即站台）。 */
    private fun compressToRiding() {
        if (_state.value.phase != BusLegPhase.WAITING) return
        // 已进入乘车态：停运检查提示不再显示（只服务等车期的决策）
        publish(
            _state.value.copy(
                phase = BusLegPhase.RIDING,
                riding = ridingUi(currentStep ?: return, passedCountNow()),
                serviceNotice = null,
            ),
        )
    }

    private fun passedCountNow(): Int {
        val total = rideStations.size
        if (total == 0) return 0
        val pj = projector ?: return 0
        if (pj.totalMeters < 30f) return 0
        return rideStations.count { (_, along) -> along < lastAlongM - 30f }
    }

    private fun bannerLevelNow(): Int {
        val pj = projector ?: return 0
        if (pj.totalMeters < 30f) return 0
        val remainingToAlight = (alightAlongM - lastAlongM).coerceAtLeast(0f)
        return when {
            remainingToAlight < BANNER_RED_M -> 2
            remainingToAlight < BANNER_YELLOW_M -> 1
            else -> 0
        }
    }

    /** 横幅文案（GPS 段按沿线剩余；地铁段无横幅，不进本函数）。 */
    private fun bannerTextNow(): String? {
        val step = currentStep ?: return null
        val level = bannerLevelNow()
        return when (level) {
            2 -> "马上到站，请准备下车"
            1 -> "即将到达 ${step.alightName ?: "下车站"}，请准备下车"
            else -> null
        }
    }

    // ---- 引擎回调（Activity 喂入；主线程）----

    fun onEngineStartOk() {
        if (_state.value.phase == BusLegPhase.WALK) {
            publish(_state.value.copy(waitingFix = false))
        }
    }

    fun onEngineStartFail() {
        val step = currentStep ?: return
        if (_state.value.phase != BusLegPhase.WALK) return
        publish(
            _state.value.copy(
                waitingFix = false,
                breakInfo = BreakUi(
                    fromName = "当前位置",
                    toName = nextNodeName(),
                    canWaitFirstBus = false,
                    retryWalk = true,
                    reason = null,
                ),
            ),
        )
    }

    fun onEngineArrive() {
        val step = currentStep ?: return
        if (_state.value.phase != BusLegPhase.WALK || step.kind != RouteStepKind.WALK) return
        if (degradedHandoffStarted) return // 引擎重复回调：接续/收口已经发起
        // 先接续、后收口：替代段目标为途经点时，走完要重算剩余路网（段本身通常是链末段）
        if (degradedLegContinues) {
            degradedLegContinues = false
            degradedHandoffStarted = true
            listener.stopEngine()
            replanAndContinue()
            return
        }
        if (index == steps.lastIndex) {
            arriveFinal()
            return
        }
        // 切段：停引擎 → 下一段（§3.3 表；引擎到达态不自动停——App 侧显式 stop）
        listener.stopEngine()
        index++
        enterStep()
    }

    // ---- 定位回调（Activity 主线程喂入）----

    fun onLocation(lat: Double, lng: Double, speedMps: Float, trusted: Boolean) {
        lastFixLat = lat
        lastFixLng = lng
        lastFixAt = android.os.SystemClock.elapsedRealtime()
        lastFixTrusted = trusted
        val step = currentStep ?: return
        when (_state.value.phase) {
            BusLegPhase.WALK -> handleWalkLocation(lat, lng, speedMps, trusted)
            BusLegPhase.WAITING, BusLegPhase.RIDING ->
                // 地铁段单一静态卡：定位只记录（lastFix* 已更新，供「我已到站」后步行起点用），
                // 不发布界面状态、不做站序/横幅估算
                if (step.kind != RouteStepKind.SUBWAY) refreshGpsRide(lat, lng, speedMps, step)
            BusLegPhase.TRACKED -> {
                // 替代追踪段：到目标 50m 内 → 目标为途经点则重算接续，为最终终点则收口
                if (degradedHandoffStarted) return
                val target = walkEndOf(step)
                if (target != null && distanceM(lat, lng, target.latitude, target.longitude) < AUTO_ALIGHT_M) {
                    listener.clearRideOverlays()
                    degradedHandoffStarted = true
                    if (degradedLegContinues) {
                        degradedLegContinues = false
                        replanAndContinue()
                    } else {
                        arriveFinal()
                    }
                }
            }
            else -> Unit
        }
    }

    /** 步行段定位：维护可信度跟踪 → 进站判断 → 出站重锚 → 坐过站检测 → 按钮可见性。 */
    private fun handleWalkLocation(lat: Double, lng: Double, speed: Float, trusted: Boolean) {
        if (trusted) {
            walkSeenTrusted = true
            untrustedSinceMs = null
            walkTrustedStreak++
        } else {
            if (untrustedSinceMs == null) untrustedSinceMs = android.os.SystemClock.elapsedRealtime()
            walkTrustedStreak = 0
        }
        val next = steps.getOrNull(index + 1)
        val board = boardPointOf(next)
        if (shouldEnterSubwayStation(
                boardLat = board?.latitude,
                boardLng = board?.longitude,
                lat = lat,
                lng = lng,
                trusted = trusted,
                untrustedSinceMs = untrustedSinceMs,
                nowMs = android.os.SystemClock.elapsedRealtime(),
                seenTrustedInWalk = walkSeenTrusted,
            )
        ) {
            enterSubwayStation(manual = false)
            return
        }
        maybeReanchorWalk(lat, lng, trusted)
        maybeFireOvershot(lat, lng, speed)
        val prev = steps.getOrNull(index - 1)
        val visible = shouldShowEnterStationButton(
            isWalk = true,
            nextIsSubway = next?.kind == RouteStepKind.SUBWAY,
            prevIsSubway = prev?.kind == RouteStepKind.SUBWAY,
            boardLat = board?.latitude,
            boardLng = board?.longitude,
            lat = lat,
            lng = lng,
        )
        if (_state.value.enterStationVisible != visible) {
            publish(_state.value.copy(enterStationVisible = visible))
        }
    }

    /** 出站后 GPS 恢复重锚：连续 2 帧可信且距起算点 ≥40m，用真实位置重算一次本段步行。 */
    private fun maybeReanchorWalk(lat: Double, lng: Double, trusted: Boolean) {
        if (!reanchorPending || !trusted || walkTrustedStreak < 2) return
        val origin = walkOrigin ?: return
        if (distanceM(lat, lng, origin.latitude, origin.longitude) < WALK_REANCHOR_DIST_M) return
        val target = walkTarget ?: return
        listener.stopEngine()
        listener.startWalkLeg(LatLng(lat, lng), target, walkIsFinal)
        walkOrigin = LatLng(lat, lng)
        reanchorPending = false
    }

    private fun refreshGpsRide(lat: Double, lng: Double, speed: Float, step: RouteStepInfo) {
        val pj = projector ?: return
        if (pj.totalMeters < 30f) {
            // 无几何兜底：直线判据
            val al = alightLoc
            if (!alightTriggered && al != null &&
                distanceM(lat, lng, al.latitude, al.longitude) < AUTO_ALIGHT_M &&
                speed <= AUTO_ALIGHT_SPEED
            ) {
                alight(true)
            }
            return
        }
        val proj = pj.project(lat, lng)
        // §四 容错：新投影比上次倒退 >50m = 漂移丢点，保持上次值
        if (proj.alongM >= lastAlongM - DRIFT_HOLD_M) lastAlongM = proj.alongM
        // 等车卡 → 极简条：投影推进 >20m（§3.2）
        if (_state.value.phase == BusLegPhase.WAITING && lastAlongM > RIDE_FORM_COMPRESS_M) {
            compressToRiding()
        }
        // 横幅（只升不降；触发即震动）
        val level = bannerLevelNow()
        if (level > bannerLatch) {
            bannerLatch = level
            listener.vibrate(double = level >= 2)
        }
        // 到站自动切段（§3.3）：距下车站 <50m 且速度 ≤2.5m/s；宁早勿晚
        val al = alightLoc
        if (!alightTriggered && al != null &&
            distanceM(lat, lng, al.latitude, al.longitude) < AUTO_ALIGHT_M &&
            speed <= AUTO_ALIGHT_SPEED
        ) {
            alight(auto = true)
            return
        }
        publish(_state.value.copy(riding = ridingUi(step, passedCountNow())))
    }

    /** 到站切段出口（自动判据 / 按钮 ≤300m / 地铁按钮 / 提前下车确认共用）。 */
    private fun alight(auto: Boolean) {
        if (_state.value.switching) return // 审计 ⚠️5：切换中重复触发一律忽略（防二次 toast/重置坐过站窗/cancel 重算）
        val step = currentStep ?: return
        alightTriggered = true
        // 审计 ⚠️5：立即发布「切换中」——主按钮换「正在切换…」并禁用，详情按钮仍可点（UI 按 state.switching 渲染），
        // 下一段 enterStep 的新 BusUiState 自带 switching=false
        publish(_state.value.copy(switching = true))
        listener.clearRideOverlays()
        if (auto) {
            listener.toast("到站了，继续步行前往")
            lastAutoAlightToastAt = android.os.SystemClock.elapsedRealtime()
            // 进入坐过站检测窗（切段后 3 分钟；base=刚驶离的下车站）
            alightLoc?.let { base ->
                windowUntil = android.os.SystemClock.elapsedRealtime() + OVERSHOT_WINDOW_MS
                windowEndEpochMs = System.currentTimeMillis() + OVERSHOT_WINDOW_MS
                windowBase = base
                windowStep = step
                windowStepIndex = index // advanceStep 之前：index 仍指向本乘车段
                overshotFired = false
            }
        } else {
            windowUntil = 0 // 手动切段不进坐过站检测（§3.3c 只管「切段后被车带走」）
            windowEndEpochMs = null
        }
        listener.stopEngine() // 乘车态引擎本无会话，安全守卫式空操作
        // 方案定死：正常到站直接进入用户选定方案的下一段，不再整体重算
        advanceStep()
    }

    /** 顺序推进到下一段（正常到站/引擎到达共用；不重算方案）。 */
    private fun advanceStep() {
        index++
        enterStep()
    }

    /** 步行段右下角「我已进站」按钮：手动切到下一段地铁（仅步行段且下一步是地铁时有效）。 */
    fun onEnterStationButton() {
        if (_state.value.phase != BusLegPhase.WALK) return
        if (steps.getOrNull(index + 1)?.kind != RouteStepKind.SUBWAY) return
        enterSubwayStation(manual = true)
    }

    /** 进站切换（自动/手动共用）：停步行引擎 → 进入下一段地铁。 */
    private fun enterSubwayStation(manual: Boolean) {
        if (_state.value.phase != BusLegPhase.WALK) return
        val next = steps.getOrNull(index + 1) ?: return
        if (next.kind != RouteStepKind.SUBWAY) return
        listener.stopEngine()
        index++
        enterStep()
        if (!manual) listener.toast("已到达地铁站，步行引导结束")
    }

    /** 「我已到站」按钮（§3.3b 300m 分流）。 */
    fun onAlightButton() {
        val phase = _state.value.phase
        if (phase != BusLegPhase.RIDING && phase != BusLegPhase.WAITING) return
        val step = currentStep ?: return
        val pj = projector
        if (step.kind == RouteStepKind.SUBWAY || pj == null || pj.totalMeters < 30f) {
            // 地铁段 / 无几何：直接信任点击（按钮语义=用户自证到站，靠车厢报站把关）
            alight(auto = false)
            return
        }
        val lat = lastFixLat
        val lng = lastFixLng
        if (lat == null || lng == null) {
            alight(auto = false)
            return
        }
        val remainingToAlight = (alightAlongM - pj.project(lat, lng).alongM).coerceAtLeast(0f)
        if (remainingToAlight <= BUTTON_SPLIT_M) {
            alight(auto = false) // 横幅已提示，点击=意图明确，直接切段不弹确认
        } else {
            publish(_state.value.copy(earlyAlightConfirm = true)) // 轻确认框（误触保护）
        }
    }

    /** 轻确认框「确定在此站下车」。 */
    fun onEarlyAlightConfirmed() {
        publish(_state.value.copy(earlyAlightConfirm = false))
        alight(auto = false)
    }

    fun onEarlyAlightCancelled() {
        publish(_state.value.copy(earlyAlightConfirm = false))
    }

    private fun maybeFireOvershot(lat: Double, lng: Double, speed: Float) {
        if (overshotFired) return
        if (_state.value.breakInfo != null || _state.value.overshotFrom != null || _state.value.earlyAlightConfirm) return
        if (android.os.SystemClock.elapsedRealtime() > windowUntil) return
        val base = windowBase ?: return
        if (speed > OVERSHOT_SPEED && distanceM(lat, lng, base.latitude, base.longitude) > OVERSHOT_DIST_M) {
            overshotFired = true
            val step = windowStep
            listener.stopEngine() // 停当前步行引导（选「在下一站下车」时回乘车卡）
            // 审计 🔴1 修复②：hasNext 随 overshotFrom 一并发布——坐过站触发时 phase=WALK、
            // state.riding=null，旧实现读 riding.hasNextAfterAlight 恒 false，三选项缺一。
            // 2026-11-27 真机定案：服务端 Line.stations 为**乘坐区间站序**（末站=下车站，
            // 无后续站数据）——数据预判恒 false，改三选项恒显（方案 §3.3c 固定形态），
            // 顺延站在点击时由 [onOvershotChoice] 快/慢双路径现场解析，查不到走「我已下车」
            publish(
                _state.value.copy(
                    overshotFrom = step?.alightName ?: "下车站",
                    overshotHasNext = true,
                ),
            )
        }
    }

    /** 坐过站卡选择（§3.3c）。 */
    fun onOvershotChoice(choice: OvershotChoice) {
        when (choice) {
            OvershotChoice.NEXT_STATION -> {
                // 下车目标顺延至经停站序列的下一站（50m+速度自动切段对顺延站照常工作）。
                // 快路径：本地全序列查找（数据含下车站之后的站时立即顺延）；
                // 慢路径：以原下车站为起点补算一条链取同名线路「上车后第一站」（2026-11-27
                // 真机定案：服务端站序为乘坐区间、末站无后续数据；departureTime=明日 05:00
                // 防深夜停运查空）。全失败 → 「我已下车」同路径。
                replanJob?.cancel()
                if (_state.value.switching) return
                publish(_state.value.copy(overshotFrom = null, overshotHasNext = false, switching = true))
                val step = windowStep
                if (step == null) {
                    publish(_state.value.copy(switching = false))
                    replanAndContinue()
                    return
                }
                val fast = nextStationAfterAlight(step)
                if (fast != null) {
                    applyResumedRide(step, fast)
                    return
                }
                val anchor = step.alightLoc ?: windowBase
                val d = dest
                if (anchor == null || d == null) {
                    publish(_state.value.copy(switching = false))
                    replanAndContinue()
                    return
                }
                listener.toast("正在查询下一站…")
                replanJob = scope.launch {
                    val next = withContext(Dispatchers.IO) {
                        runCancellableCatching {
                            RoutePlanner.probeNextStationOnSameLine(
                                context = context,
                                from = anchor,
                                destination = d.latLng,
                                lineTitle = step.lineTitle,
                                city = "",
                                departureEpochSec = java.time.LocalDate.now().plusDays(1)
                                    .atTime(5, 0).atZone(java.time.ZoneId.systemDefault()).toEpochSecond(),
                            )
                        }
                    }
                    if (!isActive) return@launch
                    val n = next.getOrNull()
                    if (n == null) {
                        listener.toast("暂无下一站数据")
                        publish(_state.value.copy(switching = false))
                        replanAndContinue()
                    } else {
                        applyResumedRide(step, n)
                    }
                }
            }
            OvershotChoice.ALREADY_OFF -> {
                publish(_state.value.copy(overshotFrom = null, overshotHasNext = false))
                replanAndContinue() // 当前位置执行态重算（双算制天然支持）
            }
            OvershotChoice.EXIT -> listener.exitAll()
        }
    }

    /**
     * 顺延落位（快/慢路径共用）：改写下车站 → 回到**乘车段原位**乘车态。
     * 只改写下车站、不覆盖后续步行/换乘段；下一次到站 advanceStep 正好进入后续段。
     * [BusSegmentOrchestrator.enterRide] 不更新 currentStep，此处必须显式赋值（横幅/到站读段）。
     * 不经过 enterStep：避免 serviceCheckedForStep 被重置后又查一次停运（本段已查过）。
     */
    private fun applyResumedRide(step: RouteStepInfo, next: StationLite) {
        val resumed = step.copy(
            alightName = next.name.ifBlank { step.alightName },
            alightLoc = LatLng(next.lat, next.lng),
        )
        val rideIndex = windowStepIndex
        if (rideIndex !in steps.indices) {
            publish(_state.value.copy(switching = false))
            replanAndContinue()
            return
        }
        steps[rideIndex] = resumed
        index = rideIndex
        currentStep = resumed
        windowUntil = 0
        windowStep = null
        windowBase = null
        windowStepIndex = -1
        windowEndEpochMs = null
        enterRide(resumed)
        compressToRiding() // 人在车上，直接乘车态
    }

    /**
     * 坐过站「下一站」查找（审计 🔴1 修复①，方案 §3.3c①「stations 数据现成」）：
     * 查 [RouteStepInfo.stations] **全序列**——旧实现查 rideStations（进乘车段时按
     * 上车→下车里程过滤的子集），坐过站场景真「下一站」必在下车站沿线里程 +30m 之外
     * 被滤掉，hasNext 恒 false。现全序列定位下车站（有几何用里程锚，无几何退名字序），
     * 返回其经停序列后一站。纯逻辑见文件顶层 [nextStationInFullSequence]。
     */
    private fun nextStationAfterAlight(step: RouteStepInfo?): StationLite? {
        if (step == null) return null
        // 用本段自己的几何：index 可能已跳走（坐过站顺延/切段），共享 projector 未必属于该段
        val pj = if (step.points.size >= 2) PolylineProjector(step.points) else null
        val hasGeom = pj != null && pj.totalMeters >= 30f && step.stations.isNotEmpty()
        val alongList = if (hasGeom) {
            step.stations.map { pj!!.project(it.lat, it.lng).alongM }
        } else {
            null
        }
        return nextStationInFullSequence(
            stations = step.stations,
            alightName = step.alightName,
            alightAlongM = alightAlongM.takeIf { hasGeom },
            stationAlongM = alongList,
        )
    }

    // ---- 停运检查（只提醒不改方案）----

    /** 下一段地铁/公交上车站坐标：优先服务端上车站点，缺失退站序列首站。 */
    private fun boardPointOf(step: RouteStepInfo?): LatLng? {
        if (step == null) return null
        step.boardLoc?.let { return it }
        step.stations.firstOrNull()?.let { return LatLng(it.lat, it.lng) }
        return null
    }

    /** 下一节点（剩余途经点优先，无则最终终点）：停运检查只查「当前位置 → 下一站」。 */
    private fun nextNodeLatLng(): LatLng? =
        waypoints.getOrNull(wayCursor())?.latLng ?: dest?.latLng

    /**
     * 进入公交/地铁段时后台查一次原线路运营状态（每段最多一次；用户「继续原方案」后不再查本段）。
     * 只提醒不改方案：LineMissing / NoTransit 发布 serviceNotice，Inconclusive 只写调试日志。
     */
    private fun startServiceCheck(step: RouteStepInfo) {
        if (serviceCheckedForStep || serviceDismissedForStep) return
        if (step.kind != RouteStepKind.BUS && step.kind != RouteStepKind.SUBWAY) return
        val titles = buildList {
            step.lineTitle?.takeIf { it.isNotBlank() }?.let { add(it) }
            step.mergedTitles.filter { it.isNotBlank() }.forEach { add(it) }
        }.distinct()
        if (titles.isEmpty()) return
        val from = if (lastFixTrusted && lastFixLat != null && lastFixLng != null) {
            LatLng(lastFixLat!!, lastFixLng!!)
        } else {
            step.boardLoc ?: return
        }
        val to = nextNodeLatLng() ?: return
        serviceCheckedForStep = true
        serviceCheckJob?.cancel()
        serviceCheckJob = scope.launch {
            val probe = withContext(Dispatchers.IO) {
                runCatching { RoutePlanner.probeTransit(context, from, to) }.getOrNull()
            }
            if (!scope.isActive) return@launch
            if (currentStep !== step) return@launch // 段已切换，丢弃本次结果
            if (probe == null) {
                Log.d(TAG, "service check: probe failed")
                return@launch
            }
            when (val outcome = evaluateServiceCheck(probe.statusCode, probe.requestOk, titles, probe.schemes)) {
                is ServiceCheckOutcome.LinePresent -> {
                    val status = outcome.runningStatus
                    if (status != null && status != step.runningStatus) {
                        val updated = step.copy(runningStatus = status)
                        steps[index] = updated
                        currentStep = updated
                        publish(_state.value.copy(riding = _state.value.riding?.copy(runningStatus = status)))
                    }
                }
                is ServiceCheckOutcome.LineMissing -> {
                    if (serviceDismissedForStep) return@launch
                    publish(
                        _state.value.copy(
                            serviceNotice = ServiceNotice(
                                lineTitle = step.lineTitle,
                                reason = "原方案的「${step.displayLineTitle.ifBlank { "本段线路" }}」当前时段可能已停运",
                                detail = null,
                            ),
                        ),
                    )
                }
                is ServiceCheckOutcome.NoTransit -> {
                    if (serviceDismissedForStep) return@launch
                    publish(
                        _state.value.copy(
                            serviceNotice = ServiceNotice(
                                lineTitle = step.lineTitle,
                                reason = "当前时段可能已无公交或地铁可乘",
                                detail = LbsStatus.describe(outcome.code),
                            ),
                        ),
                    )
                }
                ServiceCheckOutcome.Inconclusive ->
                    Log.d(TAG, "service check inconclusive: code=${probe.statusCode}")
            }
        }
    }

    /** 停运提示「重新规划」：用户明确要求重算（接受服务器返回的第一个方案）。 */
    fun onServiceReplan() {
        publish(_state.value.copy(serviceNotice = null))
        replanAndContinue()
    }

    /** 停运提示「继续原方案」：清提示，本段不再提示。 */
    fun onServiceDismiss() {
        serviceDismissedForStep = true
        publish(_state.value.copy(serviceNotice = null))
    }

    // ---- 执行态重算（双算制，§五）----

    private fun replanAndContinue(departureEpochSec: Long? = null) {
        // 没有可信定位时退回本段锚点（乘车段=上车站，步行段=本段终点）；不能 index++ 跳过
        // 当前段——停运提示在无定位时也会出现，点「重新规划」必须真的重算
        val from = lastFixLat?.let { LatLng(it, lastFixLng ?: 0.0) }
            ?: boardPointOf(currentStep)
            ?: currentStep
                ?.takeIf { it.kind == RouteStepKind.WALK || it.kind == RouteStepKind.BIKE }
                ?.points?.lastOrNull()
        if (from == null) {
            degradedHandoffStarted = false // 接续未发起，允许后续触发再次进入
            Log.w(TAG, "replan skipped: no origin (no fix / no anchor)")
            listener.toast("还没有定位，暂时无法重新规划")
            return
        }
        val d = dest ?: run {
            Log.w(TAG, "replan skipped: destination missing")
            return
        }
        if (distanceM(from.latitude, from.longitude, d.lat, d.lng) < DEST_NEAR_M) {
            // 衔接点已近终点（提前下车到最后一段尾/顺延到末站后）：直接收口
            arriveFinal()
            return
        }
        if (departureEpochSec == null &&
            distanceM(from.latitude, from.longitude, d.lat, d.lng) < REPLAN_WALK_FALLBACK_M
        ) {
            // 近终点步行兜底（V1 真机发现：transit 重算对公交枢纽终点不收敛）。
            // 2026-11-26 审计裁决 #2：保留行为 + 补短 toast；紧随自动切段 toast（2s 内）
            // 不重复发——手动/静默路径必可感知，自动路径不轰炸
            if (android.os.SystemClock.elapsedRealtime() - lastAutoAlightToastAt > TOAST_DEDUPE_MS) {
                listener.toast("距终点较近，改步行前往")
            }
            degradeToKind(RouteStepKind.WALK, fromOverride = from)
            return
        }
        publish(_state.value.copy(breakInfo = null))
        replanJob?.cancel()
        replanJob = scope.launch {
            val dep = departureEpochSec ?: System.currentTimeMillis() / 1000
            val remainingWays = waypoints.drop(wayCursor())
            val result = withContext(Dispatchers.IO) {
                // 取消必须继续上抛：runCatching 会把 CancellationException 吞成失败，
                // 被取消的重算随后仍会改写 steps / 启动引导
                runCancellableCatching {
                    RoutePlanner.planTransit(
                        context = context,
                        origin = from,
                        destination = d.latLng,
                        wayPoints = remainingWays.map { it.latLng },
                        city = "",
                        departureEpochSec = dep,
                    )
                }
            }
            if (!isActive) return@launch
            val scheme = result.getOrNull()?.firstOrNull()
            if (scheme == null || scheme.steps.isEmpty()) {
                val cause = result.exceptionOrNull() as? RoutePlanException
                Log.w(TAG, "replan fail: dep=$dep msg=${cause?.message} sdk=${cause?.sdkMsg}")
                showBreak(cause?.sdkMsg)
            } else {
                Log.d(TAG, "replan ok: dep=$dep legs=${scheme.transitLegFailures} steps=${scheme.steps.size}")
                steps = steps.take(index + 1).toMutableList()
                steps.addAll(scheme.steps)
                index++
                enterStep()
            }
        }
    }

    /** 会话态出口：随快照落盘（途经点游标单调推进 + 替代段接续标志 + 坐过站窗结束时刻）。 */
    internal fun sessionState(): BusSessionState = BusSessionState(
        waypointCursor = wayCursor(),
        degradedLegContinues = degradedLegContinues,
        overshotWindowEndEpochMs = windowEndEpochMs,
    )

    /** 已消费途经点数：只看「下一个未消费途经点」，进入 80m 内即消费，游标单调只增。 */
    private fun wayCursor(): Int {
        val lat = lastFixLat ?: return waypointCursor
        val lng = lastFixLng ?: return waypointCursor
        waypointCursor = advancedWaypointCursor(waypoints, waypointCursor, lat, lng, TRANSFER_MARK_M)
        return waypointCursor
    }

    private fun nextNodeName(): String {
        val w = waypoints.getOrNull(wayCursor())
        return w?.name ?: finalDestName.ifEmpty { "目的地" }
    }

    // ---- 断链卡（§3.4 场景 A 导航版）----

    private fun showBreak(reason: String?) {
        if (breakShown) return
        breakShown = true
        degradedHandoffStarted = false // 接续失败退回断链卡：允许用户选替代方案后重新发起
        publish(
            _state.value.copy(
                breakInfo = BreakUi(
                    fromName = currentStep?.alightName ?: "当前位置",
                    toName = nextNodeName(),
                    canWaitFirstBus = steps.drop(index + 1).any { it.runningStatus == 302 },
                    retryWalk = false,
                    reason = reason,
                ),
                switching = false, // 断链卡接管：清「切换中」闸（审计 ⚠️5）
            ),
        )
    }

    fun onBreakChoice(choice: BreakChoice) {
        breakShown = false
        when (choice) {
            BreakChoice.RETRY -> {
                publish(_state.value.copy(breakInfo = null))
                enterStep()
            }
            BreakChoice.WALK -> degradeToKind(RouteStepKind.WALK)
            BreakChoice.BIKE -> degradeToKind(RouteStepKind.BIKE)
            BreakChoice.WAIT_FIRST_BUS -> {
                // 等首班：以明日 05:00（首班普遍开行时段）执行态重算；失败退回断链卡
                val tomorrow5 = java.time.LocalDate.now().plusDays(1).atTime(5, 0)
                    .atZone(java.time.ZoneId.systemDefault()).toEpochSecond()
                publish(_state.value.copy(breakInfo = null))
                replanAndContinue(departureEpochSec = tomorrow5)
            }
            BreakChoice.EXIT -> listener.exitAll()
        }
    }

    /** 断链替代：当前位置 → 下一节点（剩余途经点或终点）的步行/骑行降级算路（§3.4）。 */
    private fun degradeToKind(kind: RouteStepKind, fromOverride: LatLng? = null) {
        val from = fromOverride ?: lastFixLat?.let { LatLng(it, lastFixLng ?: 0.0) } ?: return
        val wp = waypoints.getOrNull(wayCursor())
        val target = wp?.latLng ?: dest?.latLng ?: return
        publish(_state.value.copy(breakInfo = null, switching = false))
        replanJob?.cancel()
        replanJob = scope.launch {
            val mode = if (kind == RouteStepKind.WALK) {
                com.visualzyzy.chuxingdazi.data.tencent.TravelMode.WALKING
            } else {
                com.visualzyzy.chuxingdazi.data.tencent.TravelMode.BIKING
            }
            val result = withContext(Dispatchers.IO) {
                runCancellableCatching { RoutePlanner.planLeg(context, mode, from, target, city = "") }
            }
            if (!isActive) return@launch // 被新的重算/切段取消：结果作废
            val scheme = result.getOrNull()
            val pts = scheme?.points.orEmpty()
            if (pts.size < 2) {
                listener.toast("替代路线未能算出")
                showBreak(null)
                return@launch
            }
            val synth = RouteStepInfo(
                kind = kind,
                lineTitle = null,
                directionText = null,
                stationCount = null,
                boardName = null,
                alightName = null,
                boardLoc = null,
                alightLoc = null,
                instruction = if (kind == RouteStepKind.WALK) "公交断链 · 步行替代" else "公交断链 · 骑行替代",
                roadName = null,
                fareYuan = null,
                distanceM = scheme?.distanceM ?: 0,
                durationSec = scheme?.durationSec ?: 0,
                points = pts,
            )
            steps = steps.take(index + 1).toMutableList()
            steps.add(synth)
            index++
            // 目标是中途途经点才需要接续重算；目标为最终终点则走完收口
            degradedLegContinues = (wp != null)
            degradedHandoffStarted = false
            enterStep()
        }
    }

    // ---- 站序弹窗 ----

    fun openStationDialog() {
        publish(_state.value.copy(stationDialogOpen = true))
    }

    fun closeStationDialog() {
        publish(_state.value.copy(stationDialogOpen = false))
    }

    // ---- 行程分段弹窗 ----

    fun openTripDialog() {
        publish(_state.value.copy(tripDialogOpen = true))
    }

    fun closeTripDialog() {
        publish(_state.value.copy(tripDialogOpen = false))
    }

    // ---- 收口 ----

    private fun arriveFinal() {
        publish(
            _state.value.copy(
                phase = BusLegPhase.ARRIVED,
                arrived = true,
                riding = null,
                breakInfo = null,
                overshotFrom = null,
            ),
        )
        listener.onArrived()
    }

    // ---- 渲染快照 ----

    private fun ridingUi(step: RouteStepInfo, passed: Int): RidingUi {
        val isSubway = step.kind == RouteStepKind.SUBWAY
        val total = rideStations.size
        // 审计 ⚠️6：服务端未给站序且 stationCount 空/0 时 rideStations 空 → 等车卡「坐 0 站」；
        // 兜底退全线 stationCount，再兜 1 保底非 0
        val totalEff = if (total > 0) total else (step.stationCount?.takeIf { it > 0 } ?: 1)
        // 地铁段无动态站序：已过站/下一站恒 0/null，横幅不出现
        val p = if (isSubway) 0 else passed.coerceIn(0, (totalEff - 1).coerceAtLeast(0))
        val next = if (isSubway) null else rideStations.getOrNull(p)?.first?.name?.takeIf { it.isNotBlank() }
        val bannerActive = !isSubway && !noFixTimedOut()
        val boardExit = step.boardExit
        val alightExit = step.alightExit
        val prevSubway = steps.getOrNull(index - 1)?.kind == RouteStepKind.SUBWAY
        val nextSubway = steps.getOrNull(index + 1)?.kind == RouteStepKind.SUBWAY
        // 地铁真实乘坐站数：stationCount 优先，缺失退区间站序数量，仍为 0 → null
        val rideCount = if (isSubway) {
            step.stationCount?.takeIf { it > 0 } ?: step.stations.size.takeIf { it > 0 }
        } else {
            null
        }
        return RidingUi(
            kind = step.kind,
            // 2026-12-01 下午拍板：同段同上下车候选线合并展示「A/B/C」（乘车卡/站序弹窗同源）
            lineTitle = step.displayLineTitle.ifBlank { "公交" },
            direction = step.directionText ?: "",
            runningStatus = step.runningStatus,
            boardName = step.boardName ?: "",
            alightName = step.alightName ?: "下车站",
            stationNames = rideStations.mapNotNull { it.first.name.takeIf { n -> n.isNotBlank() } },
            passedCount = p,
            totalCount = totalEff,
            nextStation = next,
            remainingCount = (totalEff - p - 1).coerceAtLeast(0),
            bannerLevel = if (bannerActive) bannerLatch else 0,
            bannerText = if (bannerActive) bannerTextNow() else null,
            hasNextAfterAlight = nextStationAfterAlight(step) != null,
            boardExit = boardExit,
            alightExit = alightExit,
            rideCount = rideCount,
            boardInStation = isSubway && boardExit == null && prevSubway,
            alightInStation = isSubway && alightExit == null && nextSubway,
        )
    }

    private fun noFixTimedOut(): Boolean =
        lastFixAt > 0 && (android.os.SystemClock.elapsedRealtime() - lastFixAt) > NO_FIX_HIDE_MS

    private fun publish(s: BusUiState) {
        _state.value = s
        listener.onUiStateChanged(s)
    }

    private fun distanceM(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double =
        busGeoDistanceM(lat1, lng1, lat2, lng2)
}

/**
 * 坐过站「下一站」查找纯逻辑（审计 🔴1 修复①，2026-11-26；文件顶层供单测锚死回归）：
 * 在 stations **全序列**里定位下车站（名字优先，缺名用沿线里程锚）取其后一站。
 * [stationAlongM] 与 [stations] 等长的沿线里程表（null=无几何，退名字序索引+1）；
 * 里程判定带 30m 容差（与 rideStations 过滤口径一致），容差内的站不算「后一站」。
 */
internal fun nextStationInFullSequence(
    stations: List<StationLite>,
    alightName: String?,
    alightAlongM: Float?,
    stationAlongM: List<Float>?,
): StationLite? {
    if (stations.isEmpty()) return null
    val alightIdx = stations.indexOfFirst { !alightName.isNullOrBlank() && it.name == alightName }
    return when {
        stationAlongM != null && stationAlongM.size == stations.size -> {
            val anchor = if (alightIdx >= 0) stationAlongM[alightIdx] else alightAlongM ?: return null
            stations.indices
                .filter { stationAlongM[it] > anchor + 30f }
                .minByOrNull { stationAlongM[it] }
                ?.let { stations[it] }
        }
        else -> {
            // 无几何（地铁/服务端未给坐标）：退名字序（下车站索引+1）
            val at = if (alightIdx >= 0) alightIdx else stations.lastIndex
            stations.getOrNull(at + 1)
        }
    }
}

/**
 * 恢复进入步行段时重建坐过站窗的锚点：上一段是乘车段且能给出下车站
 * （缺坐标退折线末点）→ 非空；上一段不是乘车段或没有锚点 → null（不重建）。
 */
internal fun restoredOvershotWindowBase(
    prevKind: RouteStepKind?,
    prevAlightLoc: LatLng?,
    prevPolylineEnd: LatLng?,
): LatLng? {
    if (prevKind != RouteStepKind.BUS && prevKind != RouteStepKind.SUBWAY) return null
    return prevAlightLoc ?: prevPolylineEnd
}

/** 恢复坐过站窗：窗口结束时刻是墙钟，减去当前墙钟得到剩余时长；已过期返回 null。 */
internal fun restoredOvershotWindowRemainingMs(windowEndEpochMs: Long?, nowEpochMs: Long): Long? =
    windowEndEpochMs?.let { (it - nowEpochMs).takeIf { ms -> ms > 0 } }

/**
 * 取消安全的 runCatching：runCatching 会把 CancellationException 吞成 failure，
 * 被取消的重算协程随后仍会改写 steps / 启动引导；取消必须继续上抛。
 */
private suspend fun <T> runCancellableCatching(block: suspend () -> T): Result<T> =
    try {
        Result.success(block())
    } catch (ce: CancellationException) {
        throw ce
    } catch (t: Throwable) {
        Result.failure(t)
    }

// ---- 进站切换阈值（步行段）----
internal const val SUBWAY_ENTER_RADIUS_M = 120.0        // 距上车站中心不超过此距离即进站
internal const val SUBWAY_ENTER_UNTRUSTED_DIST_M = 400.0 // 地下定位时距站不超过此距离才进站
internal const val SUBWAY_ENTER_UNTRUSTED_MS = 6_000L     // 地下定位需持续的时长
internal const val ENTER_STATION_BUTTON_MAX_M = 500.0     // 「我已进站」按钮只在离站不超过此距离时显示

/** 球面近似距离（米；与编排器内部口径一致，文件顶层供纯函数与单测共用）。 */
internal fun busGeoDistanceM(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
    val r = Math.toRadians((lat1 + lat2) / 2.0)
    val dx = Math.toRadians(lng2 - lng1) * kotlin.math.cos(r) * 6371000.0
    val dy = Math.toRadians(lat2 - lat1) * 6371000.0
    return kotlin.math.sqrt(dx * dx + dy * dy)
}

/**
 * 途经点游标推进（纯函数）：只看「下一个未消费途经点」，位置进入 [thresholdM] 内即消费，
 * 游标单调只增不减（离开第 1 个途经点后不会退回 0，多途经点行程的重算目标不回头）。
 */
internal fun advancedWaypointCursor(
    waypoints: List<NodeLite>,
    cursor: Int,
    lat: Double,
    lng: Double,
    thresholdM: Double,
): Int {
    var c = cursor.coerceIn(0, waypoints.size)
    while (c < waypoints.size) {
        val w = waypoints[c]
        if (busGeoDistanceM(lat, lng, w.lat, w.lng) < thresholdM) c++ else break
    }
    return c
}

/** 步行段起点选择结果：[waitForGps]=先按下车站起算、等 GPS 恢复后重算一次。 */
internal data class WalkOriginChoice(val origin: LatLng?, val waitForGps: Boolean)

/**
 * 步行段起点选择（纯函数）：
 * 1. 最新一帧定位可信 → 用最新定位，不等待重算；
 * 2. 最新一帧不可信且上一步是公交/地铁（刚点「我已到站」）→ 用上一步下车站坐标
 *    （缺失退上一步折线末点），并等待 GPS 恢复后重算一次；
 * 3. 其他 → 本步行段折线首点（既有兜底）。
 */
internal fun chooseWalkOrigin(
    lastFix: LatLng?,
    lastFixTrusted: Boolean,
    prevStepKind: RouteStepKind?,
    prevAlightLoc: LatLng?,
    prevPolylineEnd: LatLng?,
    polylineFirst: LatLng?,
): WalkOriginChoice {
    if (lastFix != null && lastFixTrusted) return WalkOriginChoice(lastFix, false)
    val prevIsRide = prevStepKind == RouteStepKind.BUS || prevStepKind == RouteStepKind.SUBWAY
    if (lastFix != null && !lastFixTrusted && prevIsRide) {
        val origin = prevAlightLoc ?: prevPolylineEnd ?: polylineFirst
        if (origin != null) return WalkOriginChoice(origin, true)
    }
    return WalkOriginChoice(polylineFirst, false)
}

/**
 * 进站判断（纯函数）：上车站坐标缺失恒 false；否则
 * - 距上车站中心 ≤120m → 进站；
 * - 当前帧不可信、本步行段内收到过可信定位（即「变成」地下定位）、连续不可信 ≥6s、
 *   且距站 ≤400m → 进站。
 * 「本段收到过可信定位」避免刚进导航、GPS 尚未启动时在站附近被首帧 network 误判。
 */
internal fun shouldEnterSubwayStation(
    boardLat: Double?,
    boardLng: Double?,
    lat: Double,
    lng: Double,
    trusted: Boolean,
    untrustedSinceMs: Long?,
    nowMs: Long,
    seenTrustedInWalk: Boolean,
): Boolean {
    if (boardLat == null || boardLng == null) return false
    val d = busGeoDistanceM(lat, lng, boardLat, boardLng)
    if (d <= SUBWAY_ENTER_RADIUS_M) return true
    if (!trusted && seenTrustedInWalk && untrustedSinceMs != null &&
        nowMs - untrustedSinceMs >= SUBWAY_ENTER_UNTRUSTED_MS &&
        d <= SUBWAY_ENTER_UNTRUSTED_DIST_M
    ) {
        return true
    }
    return false
}

/**
 * 「我已进站」按钮可见性（纯函数）：前提 = 当前步行段、下一步是地铁；满足任一即显示：
 * 1. 上一步也是地铁（两个地铁段之间保留下来的出站换乘步行段）→ 恒显示，不看距离/定位；
 * 2. 其他 → 已有定位且距上车站 ≤500m。
 */
internal fun shouldShowEnterStationButton(
    isWalk: Boolean,
    nextIsSubway: Boolean,
    prevIsSubway: Boolean,
    boardLat: Double?,
    boardLng: Double?,
    lat: Double?,
    lng: Double?,
): Boolean {
    if (!isWalk || !nextIsSubway) return false
    if (prevIsSubway) return true
    if (lat == null || lng == null || boardLat == null || boardLng == null) return false
    return busGeoDistanceM(lat, lng, boardLat, boardLng) <= ENTER_STATION_BUTTON_MAX_M
}

/** 停运检查判定结果。 */
internal sealed class ServiceCheckOutcome {
    data class LinePresent(val runningStatus: Int?) : ServiceCheckOutcome()
    data class LineMissing(val runningStatus: Int?) : ServiceCheckOutcome()
    data class NoTransit(val code: Int) : ServiceCheckOutcome()
    object Inconclusive : ServiceCheckOutcome()
}

/**
 * 停运检查判定（纯函数）：
 * - 请求未成功：明确无公交（327/328/329/379）→ NoTransit；其余（含状态码 null）→ Inconclusive；
 * - 请求成功：在返回所有方案的所有乘车段里按线路名找本段（lineTitle 及 mergedTitles 任一命中）：
 *   找到且状态非 303 → LinePresent；找到但 303 → LineMissing；没找到且有公交方案 →
 *   LineMissing；没找到且无任何公交方案 → Inconclusive。
 */
internal fun evaluateServiceCheck(
    statusCode: Int?,
    requestOk: Boolean,
    plannedTitles: List<String>,
    schemes: List<RouteScheme>,
): ServiceCheckOutcome {
    if (!requestOk) {
        return if (statusCode != null && LbsStatus.category(statusCode) == LbsStatusCategory.NO_TRANSIT) {
            ServiceCheckOutcome.NoTransit(statusCode)
        } else {
            ServiceCheckOutcome.Inconclusive
        }
    }
    val titles = plannedTitles.filter { it.isNotBlank() }.toSet()
    var anyTransit = false
    var found: RouteStepInfo? = null
    for (scheme in schemes) {
        for (step in scheme.steps) {
            if (step.kind != RouteStepKind.BUS && step.kind != RouteStepKind.SUBWAY) continue
            anyTransit = true
            if (found != null) continue
            val names = buildList {
                step.lineTitle?.let { add(it) }
                addAll(step.mergedTitles)
            }
            if (names.any { it in titles }) found = step
        }
    }
    return when {
        found == null ->
            if (anyTransit) ServiceCheckOutcome.LineMissing(null) else ServiceCheckOutcome.Inconclusive
        found.runningStatus == 303 -> ServiceCheckOutcome.LineMissing(303)
        else -> ServiceCheckOutcome.LinePresent(found.runningStatus)
    }
}
