package com.visualzyzy.chuxingdazi.data.navi

import android.content.Context
import android.os.Build
import android.speech.tts.TextToSpeech
import com.tencent.navix.api.NavigatorZygote
import com.tencent.navix.api.NavigatorConfig
import com.tencent.navix.api.model.NavSearchPoint
import com.tencent.navix.api.model.NavTTSInfo
import com.tencent.navix.api.navigator.NavigatorDrive
import com.tencent.navix.api.navigator.NavigatorRide
import com.tencent.navix.api.navigator.NavigatorWalk
import com.tencent.navix.api.plan.RoutePlanRequester
import com.tencent.navix.api.plan.RoutePlanRequestCallback
import com.tencent.navix.api.model.NavRoutePlan
import com.tencent.navix.api.model.NavDriveRoute
import com.tencent.navix.api.model.NavNonMotorRoute
import com.tencent.navix.api.model.NavError
import com.tencent.navix.api.model.NavRouteReqParam
import com.tencent.navix.api.plan.DriveRoutePlanOptions
import com.tencent.navix.api.tts.NavigatorTTSPlayer
import com.visualzyzy.chuxingdazi.data.tencent.TravelMode
import com.visualzyzy.chuxingdazi.data.tencent.TencentSdk
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * 导航 SDK 门面（腾讯 navix 版，含系统语音桥接）：
 * - 默认系统 TTS：实现 NavigatorTTSPlayer 把播报文本桥接到 android.speech.tts；
 * - SDK 内置 TTS（tencent-map-nav-sdk-tts）为可选升级，v1 不启用。
 *
 * 实现要点：
 * - init = NavigatorZygote.with(ctx).init(config).start()（6.11.0 起需显式 start）；
 * - 算路走 navigator.searchRoute（RoutePlanRequester），成功后记录 routeId，
 *   NavGuideActivity bindView 后 startNavigation(routeId)；
 * - 「引导开始」有真回调 onDidStartNavigation（NavGuideActivity 的「等待定位」层挂该回调）。
 */
object NaviSdk {

    private const val NAVI_INIT_TIMEOUT_MS = 15_000L

    enum class State { NOT_INIT, INITING, READY, FAILED }

    /**
     * 应用内导航引擎的出行方式：
     * navix 7.10.0 原生提供 NavigatorWalk / NavigatorRide（官方文档 AndroidNavigationX
     * 步行导航/骑行导航专页 + AAR 双重印证）；公交无对应导航器 → TRANSIT 不映射。
     */
    enum class NaviTravelMode { DRIVING, WALKING, BIKING }

    /** S10 的 TravelMode → 导航引擎方式；公交返回 null（无导航器，S16 置灰口径）。 */
    fun naviTravelModeOf(mode: TravelMode): NaviTravelMode? = when (mode) {
        TravelMode.DRIVING -> NaviTravelMode.DRIVING
        TravelMode.WALKING -> NaviTravelMode.WALKING
        TravelMode.BIKING -> NaviTravelMode.BIKING
        TravelMode.TRANSIT -> null
    }

    val state = MutableStateFlow(State.NOT_INIT)
    @Volatile
    var initMessage: String? = null
        private set

    /**
     * 最近一次导航页销毁时刻（elapsedRealtime）：退出导航后定位管线卡死时，
     * RouteScreen 据此重启定位客户端。
     */
    @Volatile
    var lastGuideDestroyAt: Long = 0

    /** 到达信号：onWillArriveDestination（SDK 判达终点，不依赖播报探测）。 */
    var onGuidanceEnd: (() -> Unit)? = null

    /**
     * 算路成功后待启动的路线 id（NavGuideActivity onCreate 里 startNavigation 用）。
     * 只由 [routePlanToNavi] 与导航交接启动前写入；[planRoute] 不写。
     */
    @Volatile
    var pendingRouteId: String? = null

    /** 算路成功后的引擎方式（NavGuideActivity 据此选择视图根/导航器/observer）。 */
    @Volatile
    var pendingTravelMode: NaviTravelMode = NaviTravelMode.DRIVING

    /** 室内调试用：沿路线模拟定位（SimulateConfig.SIMULATE_LOCATIONS_ALONG_ROUTE）。 */
    @Volatile
    var simulateEnabled: Boolean = false

    @Volatile
    private var inited = false

    /** 首次初始化导航引擎时使用的 Key；引擎不随运行时 Key 变更重新初始化。 */
    @Volatile
    private var initedKey: String? = null

    /** 记录 NavigatorZygote 的 init/start 阶段进度，重试时只补做未完成的阶段。 */
    private val zygoteStage = NaviZygoteStage()

    private var driveNavigator: NavigatorDrive? = null
    private var walkNavigator: NavigatorWalk? = null
    private var rideNavigator: NavigatorRide? = null

    private val initCoordinator = NaviInitCoordinator<Context>(
        init = ::performInit,
        deliver = ::deliverOnMain,
        onStateChanged = { initState, message ->
            if (message != null) initMessage = message
            state.value = when (initState) {
                NaviInitState.NOT_INIT -> State.NOT_INIT
                NaviInitState.INITING -> State.INITING
                NaviInitState.READY -> State.READY
                NaviInitState.FAILED -> State.FAILED
            }
        },
        timeoutMs = NAVI_INIT_TIMEOUT_MS,
    )

    /**
     * 登记导航初始化请求，立即返回；不阻塞调用线程（含主线程）。
     *
     * 首次或失败后调用会把 `NavigatorZygote` 初始化与 navicore 加载派发到后台执行器，
     * 单次尝试超时后通知失败并允许重试；完成后经主线程回调 [onReady]/[onFail]；
     * 已就绪时直接投递成功回调；初始化进行中的其它调用只登记回调并立即返回。就绪回调前
     * 会再次确保地图 Key 注入与 navicore 已加载，失败则走 [onFail]。
     */
    fun ensureInit(context: Context, onReady: () -> Unit = {}, onFail: (String) -> Unit = {}) {
        initCoordinator.ensureInit(
            context = context,
            onReady = {
                // 就绪路径的幂等兜底：地图选项注入与 navicore 加载必须在建图/创建导航视图前完成。
                val preflight = runCatching {
                    NavixMapKeyInjector.inject(initedKey)
                    TencentSdk.loadNavicoreLibrary()
                }.getOrDefault(false)
                if (preflight) {
                    onReady()
                } else {
                    onFail("导航引擎初始化失败(libnavicore 加载失败)")
                }
            },
            onFail = onFail,
        )
    }

    /** 当前初始化状态（纯 Kotlin 视图，供等待门与导航网关轮询）。 */
    internal fun engineState(): NaviEngineState = when (state.value) {
        State.NOT_INIT -> NaviEngineState.NOT_INIT
        State.INITING -> NaviEngineState.INITING
        State.READY -> NaviEngineState.READY
        State.FAILED -> NaviEngineState.FAILED
    }

    /**
     * 等待引擎就绪（超时或失败明确返回），触发初始化本身非阻塞。
     * 供后台/协程调用方等待初始化的最终结果。
     */
    internal suspend fun awaitReady(context: Context, timeoutMs: Long): NaviReadyOutcome =
        NaviReadyGate(
            state = ::engineState,
            failureMessage = { initMessage },
            init = { onReady, onFail -> ensureInit(context, onReady, onFail) },
        ).awaitReady(timeoutMs)

    /** 实际初始化流程；只由 [initCoordinator] 的后台执行器执行。 */
    private fun performInit(context: Context): NaviInitOutcome {
        val appContext = context.applicationContext
        val key = TencentSdk.currentKey
        if (key.isNullOrBlank()) {
            return NaviInitOutcome.Failure(
                message = "no key",
                userMessage = "未配置地图密钥，无法启动导航",
            )
        }
        return try {
            val zygote = NavigatorZygote.with(appContext)
            // zygote.init/start 已成功的阶段在重试时跳过：SDK 对重复 init/start 的行为未验证，
            // 后续 navicore 加载或注入失败只重做后半段。
            val activeKey = zygoteStage.ensureStarted(
                key = key,
                init = { initialKey ->
                    zygote.init(
                        NavigatorConfig.builder()
                            .setUserAgreedPrivacy(true) // 6.11.0 起必须
                            .setDeveloperKey(initialKey)
                            .setDeviceModel(Build.MODEL)
                            // 对齐官方 demo NavApplication 配置——
                            // demo 全局 experiment().setUseSharedMap(false)。本 App 是 vector 地图 +
                            // 导航共存宿主（demo 是纯导航工程无 vector），共享地图分支在双 SDK 进程
                            // 内的行为是步行/骑行崩溃嫌疑面（驾车引擎不走该分支）。
                            .experiment().setUseSharedMap(false)
                            .build(),
                    )
                },
                start = { zygote.start() },
            )
            // 所有导航入口都经过 ensureInit：在 onReady 创建任何 NavigatorMapView 之前加载
            // libnavicore，后台 bound-service 冷启动直接进入导航页也不会漏掉 JNI_OnLoad。
            if (!TencentSdk.loadNavicoreLibrary()) {
                throw IllegalStateException("libnavicore 加载失败")
            }
            // 必须在调用方 onReady 之后的 NavigatorZygote.view() 创建 NavigatorMapView 之前：
            // Navix 内置地图的 MapView 只从 NavigatorMapView.sOptions 读取地图选项（含 mapKey），
            // 注入后 mapsdk 才能把 Key 写进该地图的 SDKInfo（否则鉴权请求 key 为空，服务端 -201）。
            NavixMapKeyInjector.inject(activeKey)
            initedKey = activeKey
            inited = true
            NaviInitOutcome.Success("initSuccess")
        } catch (e: Throwable) {
            NaviInitOutcome.Failure(
                message = "initFailed=${e.message}",
                userMessage = "导航引擎初始化失败(${e.message ?: "未知错误"})",
            )
        }
    }

    /** 回调统一投递到主线程；已在主线程时同步执行以保持主线程回调语义。 */
    private fun deliverOnMain(block: () -> Unit) {
        val mainLooper = android.os.Looper.getMainLooper()
        if (mainLooper == null || android.os.Looper.myLooper() == mainLooper) {
            block()
        } else {
            android.os.Handler(mainLooper).post(block)
        }
    }

    /** 已初始化后的方式化导航器单例（导航页 bindView / 算路共用同一实例；按方式各缓存一份）。 */
    fun navigator(context: Context, mode: NaviTravelMode = NaviTravelMode.DRIVING): com.tencent.navix.api.Navigator? {
        ensureInit(context)
        if (!inited) return null
        return runCatching {
            when (mode) {
                NaviTravelMode.DRIVING -> driveNavigator ?: NavigatorZygote.with(context.applicationContext)
                    .navigator(NavigatorDrive::class.java)!!.also { driveNavigator = it }
                NaviTravelMode.WALKING -> walkNavigator ?: NavigatorZygote.with(context.applicationContext)
                    .navigator(NavigatorWalk::class.java)!!.also { walkNavigator = it }
                NaviTravelMode.BIKING -> rideNavigator ?: NavigatorZygote.with(context.applicationContext)
                    .navigator(NavigatorRide::class.java)!!.also { rideNavigator = it }
            }
        }.getOrNull()
    }

    /**
     * 发起应用内导航算路，结果只经 [onResult] 回传：成功时 `routeId` 与 `naviMode` 非空，
     * 失败时 `message` 给原因。
     *
     * 本入口不写 [pendingRouteId]/[pendingTravelMode]。不启动导航页、只要路线 id 的调用方
     * （AppFunctions 的 `prepareNavigation`）必须用它：那样它超时放弃后晚到的结果只到达
     * 它自己的回调，不会顶掉用户自己算好、正要启动的路线。随即启动导航页的调用方用
     * [routePlanToNavi]。
     *
     * 驾车/步行/骑行均可带途经点（wayPoints 全模式透传）；途经点上限 15 个——引擎实测 16、
     * 17 起服务端整单拒算 err=2999。
     */
    fun planRoute(
        context: Context,
        start: Pair<Double, Double>,
        via: List<Pair<Double, Double>>,
        end: Pair<Double, Double>,
        travelMode: TravelMode,
        onResult: (routeId: String?, naviMode: NaviTravelMode?, message: String?) -> Unit,
    ) {
        val naviMode = naviTravelModeOf(travelMode)
        if (naviMode == null) {
            onResult(null, null, "应用内导航暂不支持公交")
            return
        }
        // 途经点上限 15（引擎实测 16，留 1 余量；与驾车跳转线口径一致）
        val via = via.take(15)
        val navigator = navigator(context, naviMode)
        if (navigator == null) {
            onResult(null, null, "导航引擎未就绪")
            return
        }
        fun point(lat: Double, lng: Double) = NavSearchPoint(lat, lng)
        val requester = when (naviMode) {
            NaviTravelMode.DRIVING -> RoutePlanRequester.Companion.newBuilder(NavRouteReqParam.TravelMode.TravelModeDriving)
                .start(point(start.first, start.second))
                .wayPoints(via.map { point(it.first, it.second) })
                .end(point(end.first, end.second))
                .options(DriveRoutePlanOptions.Companion.newBuilder().build())
                .build()
            // 步行/骑行不传 options——规避 7.10.0 的 Walk/RideRoutePlanOptions 在真机
            // startNavigation 上的崩溃风险；途经点仅在非空时带上
            // （wayPoints 全模式透传，空途经点保持裸线形态）
            NaviTravelMode.WALKING -> RoutePlanRequester.Companion.newBuilder(NavRouteReqParam.TravelMode.TravelModeWalking)
                .start(point(start.first, start.second))
                .apply { if (via.isNotEmpty()) wayPoints(via.map { point(it.first, it.second) }) }
                .end(point(end.first, end.second))
                .build()
            NaviTravelMode.BIKING -> RoutePlanRequester.Companion.newBuilder(NavRouteReqParam.TravelMode.TravelModeRiding)
                .start(point(start.first, start.second))
                .apply { if (via.isNotEmpty()) wayPoints(via.map { point(it.first, it.second) }) }
                .end(point(end.first, end.second))
                .build()
        }
        if (naviMode == NaviTravelMode.DRIVING) {
            val callback = object : RoutePlanRequestCallback<com.tencent.navix.api.model.NavRoute> {
                override fun onResultCallback(plan: NavRoutePlan<com.tencent.navix.api.model.NavRoute>?, error: NavError?) {
                    val route = plan?.routes?.firstOrNull() as? NavDriveRoute
                    val routeId = route?.routeId
                    if (!routeId.isNullOrEmpty()) {
                        onResult(routeId, naviMode, null)
                    } else {
                        onResult(
                            null,
                            null,
                            error?.message?.takeIf { it.isNotBlank() } ?: "未能算出导航路线",
                        )
                    }
                }
            }
            val ok = runCatching { navigator.searchRoute(requester, callback) }.isSuccess
            if (!ok) onResult(null, null, "发起算路失败")
        } else {
            // 步行/骑行：算路结果 = NavRoutePlan<NavNonMotorRoute>（官方 walk/ride_route_plan 页）
            val callback = object : RoutePlanRequestCallback<NavNonMotorRoute> {
                override fun onResultCallback(plan: NavRoutePlan<NavNonMotorRoute>?, error: NavError?) {
                    val routeId = (plan?.routes?.firstOrNull() as? NavNonMotorRoute)?.routeId
                    if (!routeId.isNullOrEmpty()) {
                        onResult(routeId, naviMode, null)
                    } else {
                        onResult(
                            null,
                            null,
                            error?.message?.takeIf { it.isNotBlank() } ?: "未能算出导航路线",
                        )
                    }
                }
            }
            val ok = runCatching { navigator.searchRoute(requester, callback) }.isSuccess
            if (!ok) onResult(null, null, "发起算路失败")
        }
    }

    /**
     * 发起应用内导航算路并记下待启动的路线（§6 S12）。
     * 成功 = [pendingRouteId] + [pendingTravelMode] 已记录 + onResult(true)，调用方随即启动
     * NavGuideActivity；失败给原因。
     */
    fun routePlanToNavi(
        context: Context,
        start: Pair<Double, Double>,
        via: List<Pair<Double, Double>>,
        end: Pair<Double, Double>,
        travelMode: TravelMode,
        onResult: (Boolean, String?) -> Unit,
    ) {
        planRoute(context, start, via, end, travelMode) { routeId, naviMode, message ->
            if (routeId.isNullOrEmpty() || naviMode == null) {
                onResult(false, message ?: "未能算出导航路线")
            } else {
                pendingRouteId = routeId
                pendingTravelMode = naviMode
                onResult(true, null)
            }
        }
    }
}

/**
 * NavigatorZygote 初始化阶段记录器（纯 Kotlin，便于单测）。
 *
 * 机制约束：
 * - init 成功一次后不再重复调用；start 成功一次后不再重复调用；
 * - 先 init 再 start，任一阶段抛异常时该阶段保持未完成，下次调用从该阶段重试；
 * - 首次 init 使用的 Key 绑定在阶段记录中，后续重试沿用该 Key 完成注入。
 */
internal class NaviZygoteStage {
    private val lock = Any()
    private var inited = false
    private var started = false
    private var boundKey: String? = null

    fun ensureStarted(key: String, init: (String) -> Unit, start: () -> Unit): String {
        synchronized(lock) {
            if (!inited) {
                init(key)
                boundKey = key
                inited = true
            }
            if (!started) {
                start()
                started = true
            }
            return boundKey ?: key
        }
    }
}

/**
 * android.speech.tts 桥（系统默认 TTS 引擎）。
 * 机制：
 * 1. **进程级共享单例**——整进程只建一份 TextToSpeech、保持温热，导航页反复进出
 *    不重复冷启引擎、不泄漏旧实例。
 * 2. **预热**——[preheat] 在算路成功/选「应用内导航」时提前拉起引擎（避开 ~9s
 *    引擎冷启窗，否则首条播报「准备出发，全程 N 公里」会被 skip）。
 * 3. **未就绪缓存补播**——引擎未 ready 时到达的播报先进待播队列（上限 4 条，溢出丢最旧），
 *    onInit 成功即按序补播，首条播报不会丢。
 */
class SystemTtsBridge private constructor(context: Context) {

    companion object {
        /** 引擎未就绪期间的待播队列容量（导航播报时序敏感，溢出丢最旧）。 */
        private const val PENDING_MAX = 4

        @Volatile
        private var sharedInstance: SystemTtsBridge? = null

        /** 进程级共享实例（导航页/预热共用同一份引擎）。 */
        fun shared(context: Context): SystemTtsBridge =
            sharedInstance ?: synchronized(this) {
                sharedInstance ?: SystemTtsBridge(context.applicationContext).also { sharedInstance = it }
            }

        /** 预热：提前创建引擎开始异步 init（幂等；算路成功/选应用内导航时调用）。 */
        fun preheat(context: Context) {
            shared(context).ensure()
        }
    }

    private val appContext = context.applicationContext
    private var tts: TextToSpeech? = null
    private var triedEngine: String? = null

    /** 引擎未就绪期间的待播队列：ready 判定与入队/出队同锁，杜绝「先判未就绪 → 就绪并倒空 → 才入队」的竞态。 */
    private val queue = TtsPendingQueue(PENDING_MAX)

    @Synchronized
    fun ensure() {
        if (tts != null) return
        tts = TextToSpeech(appContext) { status -> onInitResult(status, "default") }
    }

    private fun onInitResult(status: Int, engineLabel: String) {
        if (status == TextToSpeech.SUCCESS) {
            // setLanguage 返回码：0 可用 / -1 缺数据 / -2 不支持（无中文语音包时播报静音的直接证据）
            runCatching { tts?.setLanguage(Locale.CHINA) }
            queue.onReady().forEach { doSpeak(it) }
            return
        }
        // 部分 ROM 上系统默认 TTS 引擎 init 立即失败（status=-1）；
        // 枚举本机已装 TTS 引擎 + 读默认引擎设置取证，换一个非默认引擎显式重试一次。
        val engines = runCatching {
            appContext.packageManager.queryIntentServices(
                android.content.Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE),
                0,
            )
        }.getOrDefault(emptyList())
        val names = engines.mapNotNull { it.serviceInfo?.packageName }
        val defaultEngine = runCatching {
            android.provider.Settings.Secure.getString(appContext.contentResolver, "tts_default_synth")
        }.getOrNull()
        val next = names.firstOrNull { it != triedEngine && it != defaultEngine }
            ?: names.firstOrNull { it != triedEngine }
        if (next == null) {
            queue.clearAll()
            return
        }
        triedEngine = next
        runCatching { tts?.shutdown() }
        tts = TextToSpeech(appContext, { s -> onInitResult(s, next) }, next)
    }

    private fun doSpeak(text: String) {
        runCatching {
            tts?.speak(text, TextToSpeech.QUEUE_ADD, null, "navi_${System.currentTimeMillis()}")
        }
    }

    fun speak(text: String) {
        ensure()
        if (queue.offer(text)) doSpeak(text)
    }

    /**
     * 到达收口清队：导航到达目的地时，清掉尚未播报的积压语音
     * **（到达类播报除外——保留最后一条含「到达/目的地」的条目）**；正在播放的那条
     * 不受影响（不调 [TextToSpeech.stop]，TTS 引擎内部已接队列无法选择性清除，
     * 只精确清本桥的待播缓存）。
     */
    fun clearPendingKeepArrival() {
        queue.clearKeepArrival()
    }

    fun pause() = runCatching { tts?.stop() }.isSuccess
    fun resume() = Unit
    fun stop() = runCatching { tts?.stop() }
    fun release() {
        runCatching { tts?.shutdown() }
        tts = null
        queue.clearAll()
    }
}

/**
 * navix TTS 播放器实现（桥接系统语音）。挂到 navigator.setTTSPlayer(...)。
 * broadcast 返回 true = 已接播；导航结束不靠播报探测（onWillArriveDestination 真回调）。
 * 桥使用进程级共享实例——导航页反复进出不重复冷启引擎。
 */
class NavixSystemTtsPlayer(context: Context) : NavigatorTTSPlayer {

    private val bridge = SystemTtsBridge.shared(context)
    private val mutedListeners = mutableListOf<NavigatorTTSPlayer.MutedStatusChangeListener>()

    override fun broadcast(ttsInfo: NavTTSInfo?): Boolean {
        val text = ttsInfo?.content ?: return false
        if (isMuted()) return true
        bridge.speak(text)
        return true
    }

    override fun isMuted(): Boolean = false

    override fun setMuted(muted: Boolean) = Unit

    override fun addMutedStatusChangeListener(listener: NavigatorTTSPlayer.MutedStatusChangeListener?) {
        listener?.let { mutedListeners.add(it) }
    }

    override fun removeMutedStatusChangeListener(listener: NavigatorTTSPlayer.MutedStatusChangeListener?) {
        listener?.let { mutedListeners.remove(it) }
    }
}
