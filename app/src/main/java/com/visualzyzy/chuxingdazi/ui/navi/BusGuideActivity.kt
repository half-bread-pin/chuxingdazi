package com.visualzyzy.chuxingdazi.ui.navi

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.graphics.Paint
import android.graphics.Path
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.LinearLayout
import android.widget.TextView
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.ComposeView
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tencent.navix.api.NavigatorZygote
import com.tencent.navix.api.config.SimulatorConfig
import com.tencent.navix.api.layer.NavigatorLayerRoot
import com.tencent.navix.api.layer.NavigatorLayerRootWalk
import com.tencent.navix.api.model.NavGpsStatusInfo
import com.tencent.navix.api.model.NavNavigationStartFail
import com.tencent.navix.api.model.NavNonMotorRoute
import com.tencent.navix.api.model.NavRoutePlan
import com.tencent.navix.api.model.NavRouteReqParam
import com.tencent.navix.api.model.NavSearchPoint
import com.tencent.navix.api.navigator.NavigatorWalk
import com.tencent.navix.api.observer.BaseNavigatorObserver
import com.tencent.navix.api.observer.SimpleNavigatorWalkObserver
import com.tencent.navix.api.plan.RoutePlanRequestCallback
import com.tencent.navix.api.plan.RoutePlanRequester
import com.tencent.tencentmap.mapsdk.maps.CameraUpdateFactory
import com.tencent.tencentmap.mapsdk.maps.model.BitmapDescriptor
import com.tencent.tencentmap.mapsdk.maps.model.BitmapDescriptorFactory
import com.tencent.tencentmap.mapsdk.maps.model.LatLng
import com.tencent.tencentmap.mapsdk.maps.model.LatLngBounds
import com.tencent.tencentmap.mapsdk.maps.model.Marker
import com.tencent.tencentmap.mapsdk.maps.model.MarkerOptions
import com.tencent.tencentmap.mapsdk.maps.model.Polyline
import com.tencent.tencentmap.mapsdk.maps.model.PolylineOptions
import com.visualzyzy.chuxingdazi.data.navi.BusGuidePersistence
import com.visualzyzy.chuxingdazi.data.navi.BusGuidePendingStore
import com.visualzyzy.chuxingdazi.data.navi.BusLegPhase
import com.visualzyzy.chuxingdazi.data.navi.BusSegmentOrchestrator
import com.visualzyzy.chuxingdazi.data.navi.BusSessionState
import com.visualzyzy.chuxingdazi.data.navi.NaviSdk
import com.visualzyzy.chuxingdazi.data.navi.NavixSystemTtsPlayer
import com.visualzyzy.chuxingdazi.data.navi.PendingBusGuide
import com.visualzyzy.chuxingdazi.data.navi.PolylineProjector
import com.visualzyzy.chuxingdazi.data.tencent.RouteMapController
import com.visualzyzy.chuxingdazi.data.tencent.RouteStepInfo
import com.visualzyzy.chuxingdazi.data.tencent.RouteStepKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 站名字宽 / 超长滚动帧参数（纯函数，单测锚死，不起 Android）：
 * 汉字=1 宽、半角=0.5 宽，最多显示 6 汉字宽；超长按 2px/帧左移，头尾各停 5 帧
 * （150ms/帧 ≈0.8s），回卷循环。位图渲染在 Activity 侧，帧参数在此可测。
 */
internal object StationNameTicker {
    const val MAX_CJK_WIDTH = 6f
    const val STEP_PX = 2
    const val HOLD_FRAMES = 5
    const val FRAME_MS = 150L

    fun charWidth(c: Char): Float = if (c.code in 32..126) 0.5f else 1f

    fun displayWidth(text: String): Float = text.sumOf { charWidth(it).toDouble() }.toFloat()

    fun needsScroll(text: String): Boolean = displayWidth(text) > MAX_CJK_WIDTH

    /** 头停 → 逐帧左移(STEP_PX) → 尾停；不超宽时只有一帧。 */
    fun frameOffsets(textWidthPx: Float, windowWidthPx: Float): List<Int> {
        val maxShift = (textWidthPx - windowWidthPx).toInt().coerceAtLeast(0)
        if (maxShift == 0) return listOf(0)
        val out = mutableListOf<Int>()
        repeat(HOLD_FRAMES) { out.add(0) }
        var shift = STEP_PX
        while (shift < maxShift) {
            out.add(shift)
            shift += STEP_PX
        }
        out.add(maxShift)
        repeat(HOLD_FRAMES) { out.add(maxShift) }
        return out
    }
}

/**
 * S31 公交导航中（方案 §三）：
 * 全屏承载导航引擎视图（步行段真引导）+ Compose 浮层（段进度条/乘车卡两形态/站序弹窗/
 * 行程分段弹窗/断链卡/坐过站卡）。初始化与生命周期照抄 NavGuideActivity 姿势（preloadNavicore 时序、
 * 系统 TTS 桥、图层绑定）；公交无导航引擎（官方无 NavigatorBus），段数据来自
 * RoutePlanner 公交方案（[pending] 直传，同 RoutePreviewStore 先例——折线数百点走不了 Intent）。
 *
 * 定位分工：全程 navix LocationApi 单一链路（步行段引擎自动消费；乘车段 App 侧 observer
 * 盯同一源做沿线投影）。站级信息全视觉+震动（无 TTS）。
 */
class BusGuideActivity : FragmentActivity() {

    companion object {
        /**
         * S31 入参载体（RouteScheme 含数百折线点走不了 Intent；进页前由 RouteScreen 装载）。
         * 本页读入后立即落盘快照并置空——同进程重建与进程死亡恢复统一走快照。
         */
        var pending: PendingBusGuide? = null

        // P4 针色：取 defaultMarker(140/0) 视觉绿/红的固定近似值（对齐 qidian.png/zhongdian.png）
        private const val PIN_GREEN = 0xFF4CAF50.toInt()
        private const val PIN_RED = 0xFFE53935.toInt()
        private const val ZOOM_NEAR = 15.0f // P5：≥15 近距档（显站名），否则远距档（只圆点）
    }

    private var layerRoot: NavigatorLayerRoot<*>? = null
    private var naviView: View? = null
    private var navigator: NavigatorWalk? = null
    private var observer: BaseNavigatorObserver<*, *>? = null
    private var geoObserver: com.tencent.navix.api.location.GeoLocationObserver? = null
    private var ttsPlayer: NavixSystemTtsPlayer? = null
    private var orchestrator: BusSegmentOrchestrator? = null
    private var guideData: PendingBusGuide? = null

    // 进程死亡恢复：快照落 noBackupFilesDir（不参与系统备份），读写经同一控制器串行
    private lateinit var store: BusGuidePendingStore
    private lateinit var persistence: BusGuidePersistence
    private var restoreIndex = 0
    private var restoreDegradedContinues = false
    private var restoreOvershotWindowEndEpochMs: Long? = null
    private var restored = false
    private var lastPersistKey: PersistKey? = null

    /** 写盘去重键：段结构/段号/到达态/会话态任一变化才落盘，日常定位刷新不触发。 */
    private data class PersistKey(
        val steps: List<RouteStepInfo>,
        val index: Int,
        val arrived: Boolean,
        val session: BusSessionState,
    )

    /** 引擎 stopNavigation 的切段守卫：App 主动切段后 **3 秒窗内**的引擎停止回调一律消费
     *  （不用一次性布尔——引擎会补发第二次 onDidStopNavigation，一次性布尔被首回调
     *  消费后会把补发误判为用户退出 → 整页退出）。 */
    private var switchingLegUntil = 0L
    private var arrivedTimerFired = false

    /** 步行算路回调代际：进站切换/切段可能在引擎算完前发生，旧回调据此丢弃（防串线）。 */
    private var walkReqGen = 0

    // 无定位提示：SDK 定位缓冲在首帧到达前会按 interval 投 null；从「最后一次有效 fix」
    // 或「开始观察」起算持续 ≥5s，浮层弹居中提示卡（有效 fix 到达即自动消失）。
    private var geoObserveStartAt = 0L
    private var lastGeoFixAt = 0L
    private val locationLost = mutableStateOf(false)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())

    // 乘车段地图叠加（自管理引用，逐个 remove，不清全图——引擎自有路线元素不受影响）
    private val rideLines = mutableListOf<Polyline>()
    private val rideMarkers = mutableListOf<Marker>()
    private val chevronCache = mutableMapOf<Int, BitmapDescriptor>()
    private var rideProjector: PolylineProjector? = null
    private var rideTraveledLine: Polyline? = null
    private var rideRemainingLine: Polyline? = null
    private var rideMaxAlongM = 0f           // 灰线只进不退（GPS 抖动回退不缩短）
    private var rideLineColor = 0xFF1485EE.toInt()
    private var rideLocMarker: Marker? = null // App 侧用户标（引擎遗留自车标已用官方 API 隐藏）
    // 恢复进入乘车段：进页时的 moveCamera 可能早于地图首帧、被默认相机覆盖 → 首帧后按需重做一次整段适配
    private var restoredRideRefitDone = false
    private var restoredRefitCallback: com.tencent.tencentmap.mapsdk.maps.TencentMap.OnMapLoadedCallback? = null
    // P3：蓝色水滴针（与起/终针同款资产，defaultMarker(210)=HUE_BLUE）
    private val userBluePinIcon: BitmapDescriptor by lazy { BitmapDescriptorFactory.defaultMarker(210f) }

    // P4/P5 站名标记：近/远两套图标 + 超长名滚动帧，单协程 ticker 统一换帧
    private data class StationIconSet(val near: List<BitmapDescriptor>, val far: BitmapDescriptor)
    private data class TickerEntry(
        val marker: Marker,
        val frames: List<BitmapDescriptor>,
        val stationNearOnly: Boolean, // true=沿线站（近档才滚）；false=起/终针站名（恒显）
    )
    private val stationMarkers = mutableListOf<Marker>()
    private val stationIconSets = mutableListOf<StationIconSet>()
    private val tickerEntries = mutableListOf<TickerEntry>()
    private var nameTickerJob: Job? = null
    private var stationNearMode: Boolean? = null

    // §一 段进度条：WALK 态贴引擎导航信息条下缘。实测：
    // banner 底边绝对 y=339px、内容/浮层顶 y=91px、density=2.75 → (339-91)/2.75≈90dp。
    // 此值必须换算到浮层坐标系（减浮层屏幕顶），否则 9dp 间隙会被状态栏高度撑到约 42dp。
    private val bannerBottomDp = mutableStateOf(90f)
    // 引擎底部信息条（步行导航「325米 4分」白面板）顶边距浮层底部的 dp；「我已进站」按钮避让用
    private val infoBarTopDp = mutableStateOf(129f)
    private var bannerLayoutListener: ViewTreeObserver.OnGlobalLayoutListener? = null
    private var overlayView: View? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = BusGuidePendingStore(noBackupFilesDir)
        persistence = BusGuidePersistence(store)
        // 取值顺序：静态入参（新行程）→ 私有目录快照（进程被回收后重建）→ 都没有则提示退出
        val fresh = pending
        val snap = if (fresh != null) null else store.load()
        if (fresh == null && snap == null) {
            android.widget.Toast.makeText(this, "公交导航数据缺失", android.widget.Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        val data = fresh ?: snap!!.pending
        guideData = data
        // 先落盘段号 0 的初始快照、成功后再置空静态：覆盖「刚进页、首个定位还没到就被杀」的窗口；
        // 落盘失败则保留静态字段，同进程重建仍能取到
        if (fresh != null && store.save(fresh, index = 0, degradedLegContinues = false)) {
            pending = null
        }
        restoreIndex = snap?.index ?: 0
        restoreDegradedContinues = snap?.degradedLegContinues ?: false
        restoreOvershotWindowEndEpochMs = snap?.overshotWindowEndEpochMs
        restored = snap != null
        NaviSdk.ensureInit(
            this,
            onReady = { setupNavi() },
            onFail = { msg -> runOnUiThread { showDiagnostic(msg) } },
        )
    }

    private fun setupNavi() {
        val data = guideData ?: run { finish(); return }
        val nav = NaviSdk.navigator(this, NaviSdk.NaviTravelMode.WALKING) as? NavigatorWalk
        if (nav == null) {
            showDiagnostic("导航引擎未就绪（navigator=null）")
            return
        }
        navigator = nav
        // 图层：步行引擎视图（官方 quick start 第 3 步显式 addViewLayer 默认面板；AGP 钉 8.2.2 口径见 #20 档案）
        val root: NavigatorLayerRoot<*>? = try {
            NavigatorZygote.with(this).view(NavigatorLayerRootWalk::class.java)
                .also { it.addViewLayer(com.tencent.navix.ui.NavigatorLayerViewWalk(this)) }
        } catch (e: Throwable) {
            showDiagnostic("${e.javaClass.simpleName}: ${e.message}")
            return
        }
        if (root == null) {
            showDiagnostic("SDK 未给出导航视图")
            return
        }
        val view = root as? View ?: run { showDiagnostic("导航视图类型异常"); return }
        layerRoot = root
        naviView = view
        setContentView(view)
        installBannerMeasurer(view)
        // 系统 TTS 桥：步行段引擎播报照常（公交段站级信息不播报）
        ttsPlayer = NavixSystemTtsPlayer(this).also { nav.setTTSPlayer(it) }

        orchestrator = BusSegmentOrchestrator(
            context = applicationContext,
            scope = scope,
            listener = orchestratorListener(),
        )
        installOverlay()

        val obs = object : SimpleNavigatorWalkObserver() {
            override fun onDidStartNavigation() = runOnUiThread { orchestrator?.onEngineStartOk() }
            override fun onDidStartNavigationFail(routeId: String?, fail: NavNavigationStartFail?) =
                runOnUiThread { orchestrator?.onEngineStartFail() }
            override fun onWillArriveDestination() = runOnUiThread { orchestrator?.onEngineArrive() }
            override fun onDidStopNavigation() = onGuideStopped()
            override fun onGPSStatusChanged(info: NavGpsStatusInfo?) = Unit
        }
        observer = obs
        nav.registerObserver(obs)

        // 定位 observer（方案 §四：2000~3000ms；乘车段沿线投影 + 步行段坐过站窗共用）
        runCatching {
            val locApi = nav.locationApi()
            geoObserver = object : com.tencent.navix.api.location.GeoLocationObserver() {
                // 参数必须可空：SDK 的投递循环在注册后固定 1 秒首投，融合定位首帧到达前缓冲区
                // 为空，会直接回调 null（冷启动/退出导航后融合栈被停再进都会出现）；参数声明成
                // 非空会被 Kotlin 生成的 checkNotNullParameter 抛 NPE 崩进程。
                override fun onGeoLocationChanged(location: com.tencent.map.fusionlocation.model.TencentGeoLocation?) {
                    val loc = location?.location
                    val now = android.os.SystemClock.elapsedRealtime()
                    if (loc == null) {
                        // 空拍：首帧到达前 SDK 会按 interval 持续投 null。从「最后一次有效 fix」
                        // 或「开始观察」起算 ≥5s → 弹「长时间未获取到定位」提示卡（纯函数见文件尾）。
                        if (isLocationLost(now, lastGeoFixAt, geoObserveStartAt)) {
                            locationLost.value = true
                        }
                        return
                    }
                    lastGeoFixAt = now
                    locationLost.value = false
                    val trusted = loc.provider.equals("gps", ignoreCase = true)
                    runOnUiThread {
                        orchestrator?.onLocation(loc.latitude, loc.longitude, loc.speed, trusted)
                        // 地铁段只认可信定位：切换后当前段是地铁且本帧不可信 → 小蓝标/灰线原地不动
                        val inSubwayRide = orchestrator?.state?.value?.riding?.kind == RouteStepKind.SUBWAY
                        if (!(inSubwayRide && !trusted)) {
                            updateRideUserMarker(loc.latitude, loc.longitude) // 乘车/追踪态用户标跟随
                            updateRideProgress(loc.latitude, loc.longitude) // 灰线推进（只进不退）
                        }
                    }
                }
            }
            geoObserveStartAt = android.os.SystemClock.elapsedRealtime()
            locApi.addLocationObserver(geoObserver!!, 2000)
        }

        // 与 S12 同源的室内调试开关：步行段沿主路线模拟
        if (NaviSdk.simulateEnabled) {
            runCatching {
                nav.simulator().setEnable(true).setConfig(
                    SimulatorConfig.builder(SimulatorConfig.Type.SIMULATE_LOCATIONS_ALWAYS_ALONG_MAIN_ROUTE)
                        .setSimulateSpeed(8)
                        .build(),
                )
            }
        }

        runCatching {
            nav.bindView(root)
            orchestrator?.begin(
                data.scheme,
                data.waypoints,
                data.dest,
                startIndex = restoreIndex,
                restored = restored,
                restoredDegradedContinues = restoreDegradedContinues,
                restoredOvershotWindowEndEpochMs = restoreOvershotWindowEndEpochMs,
            )
        }
        installPersistenceCollector()
        if (restored) installRestoredRideRefit()
    }

    /**
     * 恢复进入乘车/替代追踪段时地图尚未出首帧，进页时的一次性视野适配会被默认相机覆盖；
     * 在地图加载完成回调里按「相机离本段 >20km」判一次并重做，只做一次，不抢后续手势。
     */
    private fun installRestoredRideRefit() {
        val st = orchestrator?.state?.value ?: return
        val step = st.steps.getOrNull(st.currentIndex) ?: return
        if (step.kind != RouteStepKind.BUS && step.kind != RouteStepKind.SUBWAY && step.kind != RouteStepKind.BIKE) return
        val pts = step.points
        if (pts.size < 2) return
        val cb = object : com.tencent.tencentmap.mapsdk.maps.TencentMap.OnMapLoadedCallback {
            override fun onMapLoaded() {
                refitRideCameraIfFar(pts)
                runCatching { layerRoot?.mapApi?.removeOnMapLoadedCallback(this) }
            }
        }
        restoredRefitCallback = cb
        runCatching { layerRoot?.mapApi?.addOnMapLoadedCallback(cb) }
        // 兜底：地图若在注册前就已加载完，延迟再按相机距离判一次
        naviView?.postDelayed({ refitRideCameraIfFar(pts) }, 1500)
    }

    private fun refitRideCameraIfFar(pts: List<LatLng>) {
        if (restoredRideRefitDone || isFinishing || isDestroyed) return
        val target = layerRoot?.mapApi?.cameraPosition?.target ?: return
        val centerLat = pts.sumOf { it.latitude } / pts.size
        val centerLng = pts.sumOf { it.longitude } / pts.size
        if (com.visualzyzy.chuxingdazi.data.navi.busGeoDistanceM(
                target.latitude, target.longitude, centerLat, centerLng,
            ) < 20_000
        ) {
            return
        }
        restoredRideRefitDone = true
        fitRideCamera(pts) // 恢复后用户点过「重新规划」等改段场景由 drawRideOverlays 自行适配
    }

    /** 整段视野适配（padding 32dp + 300ms 后压 zoom ≤16.5）。 */
    private fun fitRideCamera(pts: List<LatLng>) {
        val api = layerRoot?.mapApi ?: return
        if (pts.size < 2) return
        val d = resources.displayMetrics.density
        val builder = LatLngBounds.Builder()
        pts.forEach { builder.include(it) }
        runCatching { api.moveCamera(CameraUpdateFactory.newLatLngBounds(builder.build(), (32 * d).toInt())) }
        // moveCamera 立即读 cameraPosition 是旧值，延后一帧再压 zoom，避免把刚 fit 好的视野打歪
        naviView?.postDelayed({
            runCatching {
                val zoom = api.cameraPosition?.zoom ?: 0f
                if (zoom > 16.5f) api.moveCamera(CameraUpdateFactory.zoomTo(16.5f))
            }
        }, 300)
    }

    /** 段结构/段号/到达态/会话态变化时落盘一次（IO 线程，经控制器串行）。 */
    private fun installPersistenceCollector() {
        val o = orchestrator ?: return
        scope.launch {
            o.state.collect { st ->
                val session = o.sessionState()
                val key = PersistKey(st.steps, st.currentIndex, st.arrived, session)
                if (key == lastPersistKey) return@collect
                lastPersistKey = key
                val data = guideData ?: return@collect
                val finishing = isFinishing
                withContext(Dispatchers.IO) {
                    persistence.persist(data, st, session, finishing)
                }
            }
        }
    }

    private fun orchestratorListener() = object : BusSegmentOrchestrator.Listener {
        override fun startWalkLeg(from: LatLng, to: LatLng, isFinal: Boolean) {
            val nav = navigator ?: return
            val gen = ++walkReqGen
            layerRoot?.setRouteElementHidden(false)
            // 步行段引擎接管自车标（官方 MapApi.setMyLocationEnable）；
            // 同时撤掉 App 侧用户标，保证全程只有一个位置图标
            runCatching { layerRoot?.mapApi?.setMyLocationEnable(true) }
            rideLocMarker?.remove()
            rideLocMarker = null
            val requester = RoutePlanRequester.Companion.newBuilder(NavRouteReqParam.TravelMode.TravelModeWalking)
                .start(NavSearchPoint(from.latitude, from.longitude))
                .end(NavSearchPoint(to.latitude, to.longitude))
                .build()
            val callback = object : RoutePlanRequestCallback<NavNonMotorRoute> {
                override fun onResultCallback(plan: NavRoutePlan<NavNonMotorRoute>?, error: com.tencent.navix.api.model.NavError?) {
                    if (gen != walkReqGen) return // 段已切换/重锚：旧算路结果作废，不得启动步行引导
                    val routeId = (plan?.routes?.firstOrNull() as? NavNonMotorRoute)?.routeId
                    if (routeId.isNullOrEmpty()) {
                        runOnUiThread { orchestrator?.onEngineStartFail() }
                        return
                    }
                    // startNavigation 前关模拟器（非模拟路径标准动作）
                    if (!NaviSdk.simulateEnabled) {
                        runCatching { navigator?.simulator()?.setEnable(false) }
                    }
                    val ok = runCatching { navigator?.startNavigation(routeId) }.isSuccess
                    if (!ok) runOnUiThread { orchestrator?.onEngineStartFail() }
                }
            }
            val ok = runCatching { nav.searchRoute(requester, callback) }.isSuccess
            if (!ok && gen == walkReqGen) orchestrator?.onEngineStartFail()
        }

        override fun stopEngine() {
            walkReqGen++
            val nav = navigator ?: return
            runCatching {
                if (nav.isNavigating) {
                    switchingLegUntil = android.os.SystemClock.elapsedRealtime() + 3000
                    nav.stopNavigation()
                }
            }
        }

        override fun showRideOverlays(step: RouteStepInfo) {
            drawRideOverlays(step)
        }

        override fun clearRideOverlays() = clearRideMapOverlays()

        override fun onUiStateChanged(state: com.visualzyzy.chuxingdazi.data.navi.BusUiState) = Unit // StateFlow 直驱 Compose

        override fun toast(msg: String) {
            runOnUiThread {
                android.widget.Toast.makeText(this@BusGuideActivity, msg, android.widget.Toast.LENGTH_SHORT).show()
            }
        }

        override fun vibrate(double: Boolean) {
            runOnUiThread { vibrateOnce(double) }
        }

        override fun onArrived() {
            runOnUiThread {
                if (arrivedTimerFired) return@runOnUiThread
                arrivedTimerFired = true
                // 完成导航即删快照（不等 1.5s 退出定时器，防窗口内被杀留档）
                persistence.clear()
                // 到达时清未播报的积压语音（到达播报除外，正在播放不动）
                ttsPlayer?.let { com.visualzyzy.chuxingdazi.data.navi.SystemTtsBridge.shared(this@BusGuideActivity).clearPendingKeepArrival() }
                mainHandler.postDelayed({
                    if (!isFinishing && !isDestroyed) exitAll()
                }, 1500)
            }
        }

        override fun exitAll() {
            runOnUiThread { exitAllInternal() }
        }
    }

    // ---- 乘车段地图叠加 ----

    private fun drawRideOverlays(step: RouteStepInfo) {
        val api = layerRoot?.mapApi ?: return
        clearRideMapOverlays()
        val pts = step.points
        val d = resources.displayMetrics.density
        val lineColor = if (step.kind == RouteStepKind.SUBWAY) 0xFF5B5BD6.toInt() else 0xFF1485EE.toInt()
        rideLineColor = lineColor
        rideProjector = if (pts.size >= 2) PolylineProjector(pts) else null
        rideMaxAlongM = 0f
        runCatching {
            if (pts.size >= 2) {
                // 白描边底（整段共用）→ 已走灰线（动态）+ 未走线路色线（挂白 chevron）
                rideLines.add(
                    api.addPolyline(
                        PolylineOptions()
                            .latLngs(pts)
                            .width(11 * d)
                            .colorType(PolylineOptions.ColorType.LINE_COLOR_ARGB)
                            .color(AndroidColor.argb(70, 255, 255, 255))
                            .zIndex(1),
                    ),
                )
                val (_, remaining) = rideProjector!!.splitAt(0f)
                rideRemainingLine = api.addPolyline(
                    RouteMapController.attachChevron(
                        PolylineOptions()
                            .latLngs(remaining)
                            .width(8 * d)
                            .colorType(PolylineOptions.ColorType.LINE_COLOR_ARGB)
                            .color(lineColor)
                            .zIndex(3),
                        0xFFFFFFFF.toInt(),
                        d,
                        chevronCache,
                    ),
                ).also { it?.let { line -> rideLines.add(line) } }
                // §四 相机：仍框整段，padding 70→32dp；zoom 帽 16.5；此后全程不追焦
                fitRideCamera(pts)
            }
            // 沿线小站标（§五）： riding 区间内逐站，下车站不画（保留大红 pin）；(0,0) 假坐标跳过
            drawRideStationDots(api, step, d, lineColor)
            // P4 上/下车站：绿「起」/红「终」水滴针 + 针下站名（恒显、超 6 字滚动）
            step.boardLoc?.let { loc ->
                addNamedPin(api, loc, "起", PIN_GREEN, step.boardName.orEmpty())
            }
            (step.alightLoc ?: pts.lastOrNull())?.let { loc ->
                addNamedPin(api, loc, "终", PIN_RED, step.alightName.orEmpty())
            }
            refreshStationZoom(api) // P5：按当前 zoom 落近/远档
            startNameTicker()       // P4/P5：超长站名换帧（近档才滚沿线站）
            layerRoot?.setRouteElementHidden(true) // 乘车态隐引擎路线元素，突出本段折线
            // §三 前提：引擎遗留自车标必须消除（官方公开 API，非 hack）；消除后 App 才挂用户标
            runCatching { layerRoot?.mapApi?.setMyLocationEnable(false) }
        }
    }

    /** §五 沿线站标：复用编排器的区间过滤口径（上车±30m ~ 下车±30m），末站排除；
     *  每站预生成近距（圆点+站名）/远距（纯圆点）两套图标，换档只 setIcon。 */
    private fun drawRideStationDots(
        api: com.tencent.navix.api.map.MapApi,
        step: RouteStepInfo,
        d: Float,
        lineColor: Int,
    ) {
        val pj = rideProjector ?: return
        if (step.points.size < 2) return
        val boardAlong = (step.boardLoc ?: step.points.firstOrNull())
            ?.let { pj.project(it.latitude, it.longitude).alongM } ?: 0f
        val alightAlong = (step.alightLoc ?: step.points.lastOrNull())
            ?.let { pj.project(it.latitude, it.longitude).alongM } ?: pj.totalMeters
        val stations = step.stations
            .map { it to pj.project(it.lat, it.lng).alongM }
            .filter { (st, along) ->
                (kotlin.math.abs(st.lat) >= 1.0 && kotlin.math.abs(st.lng) >= 1.0) &&
                    along >= boardAlong - 30f && along <= alightAlong + 30f
            }
            .sortedBy { it.second }
            .dropLast(1) // 下车站 = 末站，只保留大「终」针
        stations.forEach { (st, _) ->
            val icons = stationDotIconSet(st.name, lineColor, d)
            val marker = api.addMarker(
                MarkerOptions(LatLng(st.lat, st.lng))
                    .icon(icons.near.first())
                    .anchor(0.5f, stationDotAnchorY(d))
                    .zIndex(10f),
            ) ?: return@forEach
            rideMarkers.add(marker)
            stationMarkers.add(marker)
            stationIconSets.add(icons)
            if (icons.near.size > 1) tickerEntries.add(TickerEntry(marker, icons.near, stationNearOnly = true))
        }
    }

    /** 沿线圆点位图高（12dp 圆 + 14dp 名字栏）；近/远版同高同锚，换图标不跳位。 */
    private fun stationDotHeightPx(d: Float): Int = (12f * d + 14f * d).toInt().coerceAtLeast(26)

    private fun stationDotAnchorY(d: Float): Float = (6f * d) / stationDotHeightPx(d)

    /** 圆点+站名位图（name=null = 远距纯圆点；超宽按帧偏移裁 6 字视窗）。 */
    private fun stationDotFrame(name: String?, colorArgb: Int, d: Float, offset: Int): BitmapDescriptor {
        val dotPx = (12f * d).toInt().coerceAtLeast(12)
        val fontPx = (10f * d).coerceAtLeast(10f)
        val windowPx = (StationNameTicker.MAX_CJK_WIDTH * fontPx).toInt()
        val h = stationDotHeightPx(d)
        val w = maxOf(dotPx, windowPx + (4f * d).toInt())
        val cx = w / 2f
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        drawStopDotBase(canvas, cx, dotPx / 2f, dotPx / 2f - 1f, colorArgb, d)
        if (name != null && name.isNotBlank()) {
            drawStationName(canvas, name, cx, dotPx + fontPx + d, windowPx, fontPx, offset, d)
        }
        return BitmapDescriptorFactory.fromBitmap(bmp)
    }

    private fun stationDotIconSet(name: String, colorArgb: Int, d: Float): StationIconSet {
        val fontPx = (10f * d).coerceAtLeast(10f)
        val windowPx = (StationNameTicker.MAX_CJK_WIDTH * fontPx).toInt()
        val textPx = nameTextPaint(fontPx).measureText(name)
        val offsets = if (StationNameTicker.needsScroll(name)) {
            StationNameTicker.frameOffsets(textPx, windowPx.toFloat())
        } else {
            listOf(0)
        }
        return StationIconSet(
            near = offsets.map { stationDotFrame(name, colorArgb, d, it) },
            far = stationDotFrame(null, colorArgb, d, 0),
        )
    }

    /** 线路色圆底 + 白芯（白芯来自 ic_stop_dot.xml vector）。 */
    private fun drawStopDotBase(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        radius: Float,
        colorArgb: Int,
        d: Float,
    ) {
        canvas.drawCircle(
            cx, cy, radius,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = colorArgb
                style = Paint.Style.FILL
            },
        )
        androidx.core.content.ContextCompat.getDrawable(this, com.visualzyzy.chuxingdazi.R.drawable.ic_stop_dot)
            ?.let { core ->
                val r = (radius - 3f * d).coerceAtLeast(0f)
                core.setBounds((cx - r).toInt(), (cy - r).toInt(), (cx + r).toInt(), (cy + r).toInt())
                core.draw(canvas)
            }
    }

    /** 白字+深色描边；6 字宽裁窗，offset 为滚动位移（px）。 */
    private fun drawStationName(
        canvas: Canvas,
        name: String,
        cx: Float,
        baselineY: Float,
        windowPx: Int,
        fontPx: Float,
        offset: Int,
        d: Float,
    ) {
        canvas.save()
        canvas.clipRect(cx - windowPx / 2f, baselineY - fontPx - 2f * d, cx + windowPx / 2f, baselineY + 3f * d)
        val x = cx - offset.toFloat()
        val stroke = nameTextPaint(fontPx).apply {
            color = 0xFF14181F.toInt()
            style = Paint.Style.STROKE
            strokeWidth = 3f * d
        }
        canvas.drawText(name, x, baselineY, stroke)
        canvas.drawText(name, x, baselineY, nameTextPaint(fontPx).apply { color = AndroidColor.WHITE })
        canvas.restore()
    }

    private fun nameTextPaint(fontPx: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = fontPx
        textAlign = Paint.Align.CENTER
    }

    /** P4 起/终针：水滴+白圆+同色汉字，下方恒显站名（超宽滚动）；底尖对准站点。 */
    private fun addNamedPin(
        api: com.tencent.navix.api.map.MapApi,
        loc: LatLng,
        glyph: String,
        colorArgb: Int,
        name: String,
    ) {
        val d = resources.displayMetrics.density
        val headR = 13f * d
        val headCy = 14f * d
        val tipY = 43f * d
        val fontPx = (11f * d).coerceAtLeast(11f)
        val windowPx = (StationNameTicker.MAX_CJK_WIDTH * fontPx).toInt()
        val hasName = name.isNotBlank()
        val h = (tipY + if (hasName) 15f * d else 0f).toInt()
        val w = maxOf((34f * d).toInt(), windowPx + (6f * d).toInt())
        val cx = w / 2f

        fun frame(showName: String?, offset: Int): BitmapDescriptor {
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = colorArgb
                style = Paint.Style.FILL
            }
            canvas.drawCircle(cx, headCy, headR, fill)
            val tri = Path().apply {
                moveTo(cx - headR * 0.72f, headCy + headR * 0.55f)
                lineTo(cx + headR * 0.72f, headCy + headR * 0.55f)
                lineTo(cx, tipY)
                close()
            }
            canvas.drawPath(tri, fill)
            canvas.drawCircle(cx, headCy, headR * 0.56f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = AndroidColor.WHITE
                style = Paint.Style.FILL
            })
            val glyphPaint = nameTextPaint(12f * d).apply { color = colorArgb }
            val fm = glyphPaint.fontMetrics
            canvas.drawText(glyph, cx, headCy - (fm.ascent + fm.descent) / 2f, glyphPaint)
            if (showName != null) {
                drawStationName(canvas, showName, cx, tipY + fontPx, windowPx, fontPx, offset, d)
            }
            return BitmapDescriptorFactory.fromBitmap(bmp)
        }

        val frames = if (!hasName) {
            listOf(frame(null, 0))
        } else {
            val offsets = if (StationNameTicker.needsScroll(name)) {
                StationNameTicker.frameOffsets(nameTextPaint(fontPx).measureText(name), windowPx.toFloat())
            } else {
                listOf(0)
            }
            offsets.map { frame(name, it) }
        }
        val marker = api.addMarker(
            MarkerOptions(loc)
                .icon(frames[0])
                .anchor(0.5f, tipY / h) // 底尖对准坐标（名字栏在针下方，锚按比例回算）
                .zIndex(15f),
        ) ?: return
        rideMarkers.add(marker)
        if (frames.size > 1) tickerEntries.add(TickerEntry(marker, frames, stationNearOnly = false))
    }

    /** P5 近/远档切换：每次定位回调读 zoom（≥15 近档），只换既有 marker 的 icon。 */
    private fun refreshStationZoom(api: com.tencent.navix.api.map.MapApi, active: Boolean = true) {
        val near = active && (api.cameraPosition?.zoom ?: 0f) >= ZOOM_NEAR
        if (near == stationNearMode) return
        stationNearMode = near
        runCatching {
            stationIconSets.forEachIndexed { i, set ->
                stationMarkers.getOrNull(i)?.setIcon(if (near) set.near.first() else set.far)
            }
        }
    }

    /** 单协程 ticker：超长名每 150ms 换一帧；沿线站仅近档滚，起/终针恒显。 */
    private fun startNameTicker() {
        if (nameTickerJob?.isActive == true) return
        nameTickerJob = scope.launch {
            var f = 0
            while (isActive) {
                tickerEntries.forEach { entry ->
                    if (!entry.stationNearOnly || stationNearMode == true) {
                        runCatching { entry.marker.setIcon(entry.frames[f % entry.frames.size]) }
                    }
                }
                f++
                delay(StationNameTicker.FRAME_MS)
            }
        }
    }

    private fun stopNameTicker() {
        nameTickerJob?.cancel()
        nameTickerJob = null
    }

    /** §三 用户位置标：乘车/追踪态每次定位回调更新 position（引擎标已隐藏，绝无双箭头）。 */
    private fun updateRideUserMarker(lat: Double, lng: Double) {
        val phase = orchestrator?.state?.value?.phase ?: return
        if (phase != BusLegPhase.WAITING && phase != BusLegPhase.RIDING && phase != BusLegPhase.TRACKED) return
        val api = layerRoot?.mapApi ?: return
        val pos = LatLng(lat, lng)
        runCatching {
            val existing = rideLocMarker
            if (existing != null) {
                existing.position = pos // 原对象移动，无闪烁
            } else {
                rideLocMarker = api.addMarker(
                    MarkerOptions(pos)
                        .icon(userBluePinIcon) // P3：蓝色水滴（原 14dp 小圆点废弃）
                        .anchor(0.5f, 1.0f)     // 底尖对准位置，与起/终针统一
                        .zIndex(12f), // 站标(10)之上、pin(15)之下
                )
            }
        }
    }

    /** 每 2s 定位回调：已走灰线推进 + 未走色线重排（chevron 随未走层）；maxAlongM 只进不退。 */
    private fun updateRideProgress(lat: Double, lng: Double) {
        val pj = rideProjector ?: return
        val phase = orchestrator?.state?.value?.phase ?: return
        if (phase != BusLegPhase.WAITING && phase != BusLegPhase.RIDING && phase != BusLegPhase.TRACKED) return
        val api = layerRoot?.mapApi ?: return
        val along = pj.project(lat, lng).alongM
        if (along > rideMaxAlongM) rideMaxAlongM = along
        refreshStationZoom(api) // P5：定位回调顺带读 zoom（2s 节奏），≥15 显站名/否则只圆点
        val (traveled, remaining) = pj.splitAt(rideMaxAlongM)
        runCatching {
            if (traveled.size >= 2) {
                val existing = rideTraveledLine
                if (existing != null) {
                    existing.setPoints(traveled) // 原对象更新，无 remove+add 闪烁
                } else {
                    rideTraveledLine = api.addPolyline(
                        PolylineOptions()
                            .latLngs(traveled)
                            .width(8 * resources.displayMetrics.density)
                            .colorType(PolylineOptions.ColorType.LINE_COLOR_ARGB)
                            .color(0xFF8A93A3.toInt())
                            .zIndex(2),
                    ).also { it?.let { line -> rideLines.add(line) } }
                }
            }
            if (remaining.size >= 2) rideRemainingLine?.setPoints(remaining)
        }
    }

    private fun clearRideMapOverlays() {
        stopNameTicker() // P5：切段/退页即停滚动，避免对着已删 marker 换帧
        runCatching {
            rideMarkers.forEach { it.remove() }
            rideLines.forEach { it.remove() }
            rideLocMarker?.remove()
        }
        rideLocMarker = null
        rideMarkers.clear()
        rideLines.clear()
        stationMarkers.clear()
        stationIconSets.clear()
        tickerEntries.clear()
        stationNearMode = null
        rideTraveledLine = null
        rideRemainingLine = null
        rideProjector = null
        rideMaxAlongM = 0f
    }

    // ---- 引擎导航信息条实测（§一：进度条贴其下缘；识别失败回落 168dp）----

    private fun installBannerMeasurer(view: View) {
        val listener = object : ViewTreeObserver.OnGlobalLayoutListener {
            override fun onGlobalLayout() = measureBannerBottom(view)
        }
        bannerLayoutListener = listener
        runCatching { view.viewTreeObserver.addOnGlobalLayoutListener(listener) }
        measureBannerBottom(view)
    }

    private fun measureBannerBottom(view: View) {
        view.post {
            if (isFinishing || isDestroyed) return@post
            val px = findBannerBottomPx(view)
            // findBannerBottomPx 给的是屏幕绝对 y，而 Compose 浮层从内容区顶（≈91px）
            // 起算；必须减去浮层顶偏移，再加 9dp 间隙才是真间距，否则间隙会被
            // 状态栏高度撑大。
            val originY = IntArray(2).also { (overlayView ?: view).getLocationOnScreen(it) }[1]
            val dp = if (px != null && px > originY) {
                (px - originY) / resources.displayMetrics.density
            } else {
                90f // 实测典型值兜底（339px 底 - 91px 顶 = 248px ÷ 2.75 ≈ 90dp）
            }
            if (kotlin.math.abs(bannerBottomDp.value - dp) > 0.5f) bannerBottomDp.value = dp

            val infoPx = findInfoBarTopPx(view)
            val overlayBottom = originY + (overlayView?.height ?: view.height)
            val infoDp = if (infoPx != null && overlayBottom > infoPx) {
                (overlayBottom - infoPx) / resources.displayMetrics.density
            } else {
                129f // 截图估算兜底（信息条顶边距屏幕底部 129dp；真机按实测校正）
            }
            if (kotlin.math.abs(infoBarTopDp.value - infoDp) > 0.5f) infoBarTopDp.value = infoDp
        }
    }

    /**
     * 取引擎底部信息条顶边（屏幕绝对 y）：遍历视图树，找宽度 ≥80% 屏宽、高度 40~130dp、
     * 顶边位于屏幕下半部的可见子视图，取顶边最小者（多条命中时最靠上的那条即信息条）。
     */
    private fun findInfoBarTopPx(root: View): Int? {
        val screenW = resources.displayMetrics.widthPixels
        val screenH = resources.displayMetrics.heightPixels
        val density = resources.displayMetrics.density
        val minH = (40 * density).toInt()
        val maxH = (130 * density).toInt()
        var best: Int? = null
        fun walk(v: View) {
            if (v !is ViewGroup) return
            for (i in 0 until v.childCount) {
                val child = v.getChildAt(i)
                if (child.visibility != View.VISIBLE || child.width <= 0 || child.height <= 0) continue
                val loc = IntArray(2)
                child.getLocationOnScreen(loc)
                val top = loc[1]
                val pass = child.width >= screenW * 0.8f &&
                    child.height in minH..maxH &&
                    top > screenH / 2
                if (pass && (best == null || top < best!!)) best = top
                if (child is ViewGroup) walk(child)
            }
        }
        walk(root)
        return best
    }

    /**
     * 取引擎导航条底边（屏幕绝对 y）：优先认 SDK 导航信息条 NavNonMotorInfoView
     * （实测 top=119/bottom=339，w=1024）；版本差异认不出时退回
     * 「贴内容区顶、横向≥半屏、高度≤40% 屏高」候选中最大底边（同批候选底边均为 339）。
     */
    private fun findBannerBottomPx(root: View): Int? {
        val screenW = resources.displayMetrics.widthPixels
        val screenH = resources.displayMetrics.heightPixels
        val density = resources.displayMetrics.density
        var best: Int? = null
        fun walk(v: View) {
            if (v !is ViewGroup) return
            for (i in 0 until v.childCount) {
                val child = v.getChildAt(i)
                if (child.visibility != View.VISIBLE || child.width <= 0 || child.height <= 0) continue
                val loc = IntArray(2)
                child.getLocationOnScreen(loc)
                val bottom = loc[1] + child.height
                val isBanner = child.javaClass.name.contains("NavNonMotorInfoView")
                val pass = loc[1] <= 48 * density && child.width >= screenW / 2 && child.height <= screenH * 0.4f
                if (isBanner) { // SDK 实测类名直接命中，最深嵌套不再影响判别
                    best = bottom
                    return
                }
                if (pass && (best == null || bottom > best!!)) best = bottom
                if (child is ViewGroup) walk(child)
            }
        }
        walk(root)
        return best
    }

    // ---- 震动（站级纯视觉+震动；无 TTS）----

    private fun vibrateOnce(double: Boolean) {
        val vibrator: Vibrator? = if (android.os.Build.VERSION.SDK_INT >= 31) {
            (getSystemService(VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            getSystemService(VIBRATOR_SERVICE) as? Vibrator
        }
        if (vibrator == null || !vibrator.hasVibrator()) return
        runCatching {
            if (android.os.Build.VERSION.SDK_INT >= 26) {
                val pattern = if (double) longArrayOf(0, 70, 130, 70) else longArrayOf(0, 90)
                vibrator.vibrate(VibrationEffect.createWaveform(pattern, -1))
            } else {
                @Suppress("DEPRECATION")
                if (double) vibrator.vibrate(longArrayOf(0, 70, 130, 70), -1) else vibrator.vibrate(90)
            }
        }
    }

    // ---- 引擎侧退出面板 ----

    private fun onGuideStopped() {
        runOnUiThread {
            if (android.os.SystemClock.elapsedRealtime() < switchingLegUntil) {
                return@runOnUiThread // 切段 3 秒窗内的引擎停止回调（含补发）不退页
            }
            exitAllInternal()
        }
    }

    private fun exitAllInternal() {
        if (isFinishing || isDestroyed) return
        // 先停写盘并删快照：系统随后的 onPause / 迟到的采集写入不会再建出文件
        persistence.clear()
        // 时间戳必须在 finish 之前记——RouteScreen 的重定位观察者靠它触发（同 S12 口径）
        NaviSdk.lastGuideDestroyAt = android.os.SystemClock.elapsedRealtime()
        orchestrator?.cancelPending()
        clearRideMapOverlays() // 退出清用户标/灰线/站标/chevron 层（切段干净度）
        switchingLegUntil = android.os.SystemClock.elapsedRealtime() + 3000
        runCatching { navigator?.stopNavigation() }
        finish()
    }

    // ---- Compose 浮层 ----

    private fun installOverlay() {
        val orch = orchestrator ?: return
        val overlay = ComposeView(this).apply {
            overlayView = this // P1：浮层屏幕顶偏移用于换算 bannerBottomDp（不能拿屏幕绝对坐标直接当 Compose padding）
            setContent {
                val state by orch.state.collectAsStateWithLifecycle()
                BusOverlayContent(
                    state = state,
                    locationLost = locationLost.value,
                    destName = guideData?.dest?.name ?: "目的地",
                    infoBarTopDp = infoBarTopDp.value,
                    onAlight = { orch.onAlightButton() },
                    onEnterStation = { orch.onEnterStationButton() },
                    onOpenStations = { orch.openStationDialog() },
                    onCloseStations = { orch.closeStationDialog() },
                    onOpenTrip = { orch.openTripDialog() },
                    onCloseTrip = { orch.closeTripDialog() },
                    onEarlyConfirm = { orch.onEarlyAlightConfirmed() },
                    onEarlyCancel = { orch.onEarlyAlightCancelled() },
                    onBreakChoice = { orch.onBreakChoice(it) },
                    onOvershotChoice = { orch.onOvershotChoice(it) },
                    onServiceReplan = { orch.onServiceReplan() },
                    onServiceDismiss = { orch.onServiceDismiss() },
                )
            }
        }
        addContentView(
            overlay,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )
    }

    @Composable
    private fun BusOverlayContent(
        state: com.visualzyzy.chuxingdazi.data.navi.BusUiState,
        locationLost: Boolean,
        destName: String,
        infoBarTopDp: Float,
        onAlight: () -> Unit,
        onEnterStation: () -> Unit,
        onOpenStations: () -> Unit,
        onCloseStations: () -> Unit,
        onOpenTrip: () -> Unit,
        onCloseTrip: () -> Unit,
        onEarlyConfirm: () -> Unit,
        onEarlyCancel: () -> Unit,
        onBreakChoice: (com.visualzyzy.chuxingdazi.data.navi.BreakChoice) -> Unit,
        onOvershotChoice: (com.visualzyzy.chuxingdazi.data.navi.OvershotChoice) -> Unit,
        onServiceReplan: () -> Unit,
        onServiceDismiss: () -> Unit,
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            // 段进度条（§一/§二）：WALK 态贴引擎导航条下缘（运行时实测 + 9dp 间隙≈原 1/4），
            // WAITING/RIDING/TRACKED 态直落屏顶（引擎已停、无导航条）；
            // bannerBottomDp 已换算到浮层坐标系（减浮层屏幕顶 91px），WALK 态不叠 statusBarsPadding，
            // 左右各留 10dp 与引擎导航条同宽，圆角比导航条略小（圆角长方形而非胶囊）
            val walkPhase = state.phase == BusLegPhase.WALK
            if (state.steps.isNotEmpty() || (walkPhase && state.waitingFix)) {
                val topDp = if (walkPhase) bannerBottomDp.value + 9f else 0f
                Column(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .then(if (walkPhase) Modifier else Modifier.statusBarsPadding())
                        .padding(top = topDp.dp)
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp)
                        // 点整条段进度条 → 行程分段弹窗；无段时无进度条语义，不挂点击
                        .then(if (state.steps.isNotEmpty()) Modifier.clickable(onClick = onOpenTrip) else Modifier)
                        .background(Color(0x66000000), RoundedCornerShape(12.dp))
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                ) {
                    if (state.steps.isNotEmpty()) {
                        SegmentProgressPills(
                            steps = state.steps,
                            currentIndex = state.currentIndex,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    if (state.waitingFix && walkPhase) {
                        Text(
                            text = "正在等待定位…",
                            fontSize = 12.sp,
                            color = Color.White,
                            modifier = Modifier
                                .padding(top = 8.dp)
                                .background(Color(0x99000000), RoundedCornerShape(10.dp))
                                .padding(horizontal = 12.dp, vertical = 5.dp),
                        )
                    }
                }
            }
            // 长时间无定位提示卡：非阻塞居中卡（同到达卡写法，不铺 scrim、不消费点击），
            // 放在模态卡（站序/断链/坐过站/到达）之前 → 真模态永远画在它上面；有效定位到达自动消失。
            if (locationLost) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    LocationLostCard()
                }
            }
            // 底部当前段卡片区（WALK 态引擎面板原生接管，不出卡片）
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 12.dp),
            ) {
                BusBottomCardArea(
                    phase = state.phase,
                    riding = state.riding,
                    switching = state.switching, // 切换中仅主按钮禁用（防重复触发），详情按钮仍可点
                    notice = state.serviceNotice,
                    onAlight = onAlight,
                    onOpenStations = onOpenStations,
                    onServiceReplan = onServiceReplan,
                    onServiceDismiss = onServiceDismiss,
                )
            }
            // 「我已进站」按钮（步行段右下角，避让引擎底部信息条 9dp；两个地铁段间保留步行段恒显）
            if (state.enterStationVisible) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(end = 16.dp, bottom = (infoBarTopDp + 9f).dp)
                        .height(36.dp)
                        .background(Color(0xCC1B1F27), RoundedCornerShape(10.dp))
                        .clickable(onClick = onEnterStation)
                        .padding(horizontal = 14.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "我已进站",
                        fontSize = 13.sp,
                        fontWeight = androidx.compose.ui.text.font.FontWeight.Medium,
                        color = Color.White,
                    )
                }
            }
            // 站序弹窗（临时层；BACK/点外部关闭）
            if (state.stationDialogOpen && state.riding != null) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color(0x52000000))
                        .clickable(onClick = onCloseStations),
                    contentAlignment = Alignment.Center,
                ) {
                    StationListDialog(riding = state.riding!!, onDismiss = onCloseStations)
                }
            }
            // 行程分段弹窗（点段进度条弹出；BACK/点外部关闭，口径同站序弹窗）
            if (state.tripDialogOpen && state.steps.isNotEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color(0x52000000))
                        .clickable(onClick = onCloseTrip),
                    contentAlignment = Alignment.Center,
                ) {
                    TripSegmentsDialog(
                        steps = state.steps,
                        currentIndex = state.currentIndex,
                        onDismiss = onCloseTrip,
                    )
                }
            }
            // 断链选择卡（§3.4；卡片必须显式选择，scrim 与卡片本体都不点透）
            state.breakInfo?.let { info ->
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color(0x6E000000))
                        .clickable(
                            interactionSource = androidx.compose.foundation.interaction.MutableInteractionSource(),
                            indication = null,
                        ) {},
                    contentAlignment = Alignment.Center,
                ) {
                    Box(Modifier.padding(horizontal = 18.dp)) {
                        BreakChoiceCard(breakInfo = info, onChoice = onBreakChoice)
                    }
                }
            }
            // 坐过站卡（§3.3c；同上不点透）
            state.overshotFrom?.let { fromStation ->
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color(0x6E000000))
                        .clickable(
                            interactionSource = androidx.compose.foundation.interaction.MutableInteractionSource(),
                            indication = null,
                        ) {},
                    contentAlignment = Alignment.Center,
                ) {
                    Box(Modifier.padding(horizontal = 18.dp)) {
                        OvershotCard(
                            fromStation = fromStation,
                            // 读编排器随 overshotFrom 发布的快照（坐过站时 phase=WALK、
                            // riding=null，不能读 state.riding）
                            hasNextAfterAlight = state.overshotHasNext,
                            onChoice = onOvershotChoice,
                        )
                    }
                }
            }
            // 提前下车轻确认框（§3.3b）
            if (state.earlyAlightConfirm) {
                EarlyAlightConfirmDialog(
                    remainingCount = state.riding?.remainingCount ?: 0,
                    onConfirm = onEarlyConfirm,
                    onCancel = onEarlyCancel,
                )
            }
            // 到达卡（1.5s 自动退出）
            if (state.arrived) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    ArrivedCard(destinationName = destName)
                }
            }
        }
    }

    // ---- 诊断层（引擎初始化失败兜底，同 S12 形态精简版）----
    private fun showDiagnostic(msg: String) {
        android.util.Log.e("NaviDiag", "bus guide setup failed. init=${NaviSdk.initMessage} detail=$msg")
        val info = TextView(this).apply {
            setTextColor(AndroidColor.WHITE)
            textSize = 13f
            setPadding(48, 140, 48, 40)
            setText(
                buildString {
                    appendLine("公交导航暂时不可用")
                    appendLine()
                    appendLine("导航引擎初始化失败，请返回后选择「腾讯地图 App」等跳转方式。")
                    appendLine()
                    appendLine("——诊断信息——")
                    appendLine("init=${NaviSdk.initMessage}")
                    appendLine(msg)
                },
            )
        }
        val back = TextView(this).apply {
            setTextColor(AndroidColor.WHITE)
            textSize = 15f
            setText("返 回")
            setPadding(48, 40, 48, 40)
            setOnClickListener { finish() }
        }
        setContentView(
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                addView(info)
                addView(back)
            },
        )
    }

    // ---- 生命周期（照抄 NavGuideActivity）----

    override fun onResume() {
        super.onResume()
        runCatching { layerRoot?.onResume() }
    }

    override fun onPause() {
        runCatching { layerRoot?.onPause() }
        super.onPause()
        // 退后台刷新 savedAt：有效期从「最后一次在前台」起算，长乘车段不会因 >1h 不换段被误判过期
        val o = orchestrator ?: return
        val data = guideData ?: return
        val st = o.state.value
        val session = o.sessionState()
        lastPersistKey = PersistKey(st.steps, st.currentIndex, st.arrived, session)
        val finishing = isFinishing
        scope.launch(Dispatchers.IO) { persistence.persist(data, st, session, finishing) }
    }

    override fun onStart() {
        super.onStart()
        runCatching { layerRoot?.onStart() }
    }

    override fun onStop() {
        runCatching { layerRoot?.onStop() }
        super.onStop()
    }

    override fun onDestroy() {
        runCatching {
            bannerLayoutListener?.let { listener -> naviView?.viewTreeObserver?.removeOnGlobalLayoutListener(listener) }
            restoredRefitCallback?.let { cb -> layerRoot?.mapApi?.removeOnMapLoadedCallback(cb) }
            orchestrator?.cancelPending()
            geoObserver?.let { navigator?.locationApi()?.removeLocationObserver(it) }
            observer?.let { navigator?.unregisterObserver(it) }
            runCatching { navigator?.stopNavigation() }
            layerRoot?.let { navigator?.unbindView(it) }
        }
        runCatching { layerRoot?.onDestroy() }
        // 用户主动收尾（BACK / 到达退出）兜底清快照；系统回收不回调 onDestroy，不会误删
        if (isFinishing) runCatching { persistence.clear() }
        locationLost.value = false
        scope.cancel()
        naviView = null
        overlayView = null
        layerRoot = null
        navigator = null
        observer = null
        geoObserver = null
        ttsPlayer = null
        orchestrator = null
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        // Compose 屏内弹层（站序弹窗 BackHandler / 轻确认框 AlertDialog）先消费 BACK；
        // 无弹窗时才退页（直接 override 而不问 dispatcher 会吞掉 Compose 的 BACK 拦截）
        if (onBackPressedDispatcher.hasEnabledCallbacks()) {
            onBackPressedDispatcher.onBackPressed()
        } else {
            exitAllInternal()
        }
    }
}

/** 无定位提示阈值：空定位持续 ≥5 秒 → 浮层显示指引卡。 */
internal const val LOCATION_LOST_THRESHOLD_MS = 5_000L

/**
 * 连续空定位判定（纯函数，单测锚定）：
 * 从最后一次有效 fix（[lastFixAt]，0=从未拿到）或开始观察时刻（[observeStartAt]）起算，
 * 距今 ≥ [LOCATION_LOST_THRESHOLD_MS] 即判定为「长时间无定位」。时钟回退不误判。
 */
internal fun isLocationLost(now: Long, lastFixAt: Long, observeStartAt: Long): Boolean {
    val base = if (lastFixAt > 0L) lastFixAt else observeStartAt
    return base > 0L && now - base >= LOCATION_LOST_THRESHOLD_MS
}
