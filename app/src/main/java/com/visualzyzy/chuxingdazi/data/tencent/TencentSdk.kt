package com.visualzyzy.chuxingdazi.data.tencent

import android.content.Context
import android.os.Looper
import java.util.concurrent.TimeUnit
import com.tencent.gaya.framework.SDKOptions
import com.tencent.map.geolocation.TencentLocationManagerOptions
import com.tencent.tencentmap.mapsdk.maps.TencentMapInitializer
import com.visualzyzy.chuxingdazi.ChuxingdaziApp
import com.visualzyzy.chuxingdazi.data.navi.NaviSdk

/**
 * 腾讯 SDK 生命周期状态机（纯 Kotlin，便于并发单测）：
 * - 地图 SDK 配置初始化与 navix/navicore 预载都在锁外执行，锁只保护状态读写；
 * - 并发调用只允许一个线程执行初始化，其它调用默认带超时等待首轮完成；等待超时抛
 *   [IllegalStateException]，失败后可重新尝试；
 * - 等待方可用 `waitForInit = false` 选择不阻塞：发现已有初始化在进行时立即返回，
 *   不修改 initialized/initializing/latch，后台初始化继续完成；尚未完成时请求的预载记为待补触发，
 *   由初始化完成路径执行；若重新检查时后台已完成，则按 key 代次在锁外补触发一次预载；
 * - key 更新后非空才触发预载，预载动作自身负责后台执行。
 */
internal class TencentSdkLifecycle<C>(
    private val initializeMapSdk: (C) -> Unit,
    private val applyLocationKey: (String?) -> Unit,
    private val preloadNavigation: () -> Unit,
    private val initWaitTimeoutMs: Long = DEFAULT_INIT_WAIT_TIMEOUT_MS,
) {
    companion object {
        /** 并发等待首轮初始化完成的默认上限，超时抛出明确异常而非永久阻塞。 */
        const val DEFAULT_INIT_WAIT_TIMEOUT_MS = 15_000L
    }

    @Volatile
    private var initialized = false

    @Volatile
    var currentKey: String? = null
        private set

    private var initializing = false
    private var initLatch: java.util.concurrent.CountDownLatch? = null

    /** key 变更代次：初始化完成只在期间没有 applyKey 时才写入调用方传入的 key。 */
    private var keyGeneration: Long = 0L

    /** 最近一次已触发预载的 key 代次，同一代次的并发等待者不重复触发。 */
    private var preloadGeneration: Long = -1L

    /** 初始化完成前有 key 更新需要预载：完成时补触发一次，避免初始化前的预载空转。 */
    private var preloadOnInit = false

    /** 定位 Key 注入串行化，保证后发起的代次最后落地、旧代次不会覆盖新 key。 */
    private val keyApplyLock = Any()

    val isInitialized: Boolean
        get() = initialized

    fun ensureInitialized(
        context: C,
        key: String?,
        preload: Boolean,
        waitForInit: Boolean = true,
    ) {
        while (true) {
            var runInit = false
            var waitLatch: java.util.concurrent.CountDownLatch? = null
            var initGeneration = 0L
            synchronized(this) {
                if (!initialized) {
                    if (initializing) {
                        waitLatch = initLatch
                    } else {
                        initializing = true
                        initLatch = java.util.concurrent.CountDownLatch(1)
                        runInit = true
                        initGeneration = keyGeneration
                    }
                }
            }
            if (waitLatch != null) {
                if (!waitForInit) {
                    // 不阻塞调用线程：不改 initialized/initializing/latch，后台初始化继续完成。
                    // 重新检查时若后台尚未完成，把预载记为待补触发；若恰好已完成，则按代次
                    // 在锁外补触发一次，避免请求在两次持锁之间被丢弃。
                    var claimNow = false
                    if (preload) {
                        synchronized(this) {
                            if (!initialized) {
                                preloadOnInit = true
                            } else {
                                claimNow = true
                            }
                        }
                    }
                    if (claimNow && claimPreload(true)) preloadNavigation()
                    return
                }
                val completed = waitLatch.await(initWaitTimeoutMs, TimeUnit.MILLISECONDS)
                if (!completed) {
                    // 恰在超时边界已完成时继续走正常路径；否则仅本等待者失败返回，
                    // 不修改 initialized/initializing、不触达他人共享的 latch，后台初始化仍可继续完成。
                    val nowInitialized = synchronized(this) { initialized }
                    if (!nowInitialized) {
                        throw IllegalStateException("腾讯 SDK 初始化超时")
                    }
                }
                continue
            }
            if (!runInit) {
                if (claimPreload(preload)) preloadNavigation()
                return
            }
            try {
                // 隐私同意之后才允许初始化地图 SDK；慢初始化在锁外执行。
                initializeMapSdk(context)
                var keyToApply: String?
                var generationToApply: Long
                synchronized(this) {
                    if (keyGeneration == initGeneration) {
                        currentKey = key
                        keyGeneration = initGeneration + 1
                    }
                    keyToApply = currentKey
                    generationToApply = keyGeneration
                }
                applyLocationKeyIfCurrent(keyToApply, generationToApply)
                var triggerPreload = false
                synchronized(this) {
                    initialized = true
                    val wantsPreload = preload || preloadOnInit
                    preloadOnInit = false
                    if (wantsPreload && !currentKey.isNullOrBlank() && preloadGeneration != keyGeneration) {
                        preloadGeneration = keyGeneration
                        triggerPreload = true
                    }
                    initializing = false
                    initLatch?.countDown()
                    initLatch = null
                }
                if (triggerPreload) preloadNavigation()
                return
            } catch (error: Throwable) {
                synchronized(this) {
                    initializing = false
                    initLatch?.countDown()
                    initLatch = null
                }
                throw error
            }
        }
    }

    fun applyKey(key: String?) {
        var generation: Long
        val hasKey = !key.isNullOrBlank()
        synchronized(this) {
            keyGeneration += 1
            generation = keyGeneration
            currentKey = key
            // 已初始化时本次 applyKey 负责预载，标记该代次避免并发 ensure 重复触发；
            // 尚未初始化时预载无法真正生效，记录待初始化完成后补触发。
            if (hasKey) {
                if (initialized) {
                    preloadGeneration = generation
                } else {
                    preloadOnInit = true
                }
            }
        }
        applyLocationKeyIfCurrent(key, generation)
        if (hasKey) preloadNavigation()
    }

    /** 在锁外触发预载；同一 key 代次只由一个调用方触发，等待者可补足自己请求的预载。 */
    private fun claimPreload(preload: Boolean): Boolean {
        if (!preload) return false
        synchronized(this) {
            if (!initialized || currentKey.isNullOrBlank()) return false
            if (preloadGeneration == keyGeneration) return false
            preloadGeneration = keyGeneration
            return true
        }
    }

    private fun applyLocationKeyIfCurrent(key: String?, expectedGeneration: Long) {
        synchronized(keyApplyLock) {
            val isCurrent = synchronized(this) { keyGeneration == expectedGeneration }
            if (!isCurrent) return
            applyLocationKey(key)
        }
    }
}

/** 地图建图前置条件：SDK 已初始化且运行时 Key 非空。 */
internal fun canCreateTencentMap(initialized: Boolean, key: String?): Boolean =
    initialized && !key.isNullOrBlank()

/**
 * 建图前的 navicore 准备（纯 Kotlin 便于单测）：
 * - 只在建图前置条件满足且处于后台线程时加载 libnavicore；
 * - 加载成功即放行建图，随后非阻塞触发 navix 初始化；navix 初始化成败与耗时都不影响返回值；
 * - 加载失败返回 false（失败不固化，后续入口可重试）；
 * - 主线程调用不执行 native 加载：仅非阻塞触发 navix 预热并返回 false。
 */
internal fun prepareNavicoreForMapGate(
    canCreateMap: Boolean,
    onMainThread: Boolean,
    loadNavicore: () -> Boolean,
    requestNavixPreload: () -> Unit,
): Boolean {
    if (!canCreateMap) return false
    if (onMainThread) {
        runCatching { requestNavixPreload() }
        return false
    }
    val loaded = runCatching { loadNavicore() }.getOrDefault(false)
    if (!loaded) return false
    // 建图门禁已放行；navix 初始化只做异步预热，不等待其结果、不影响建图返回值。
    runCatching { requestNavixPreload() }
    return true
}

/**
 * 腾讯 SDK 初始化的统一入口。
 *
 * 机制约束：
 * - 隐私合规必须先行：`TencentMapInitializer.setAgreePrivacy(context, true)` +
 *   `start(context)`、`TencentLocationManager.setUserAgreePrivacy(true)`、导航
 *   `NavigatorConfig.setUserAgreedPrivacy(true)` 都必须在用户同意隐私之后才允许调用；
 *   未同意前任何代码路径都不得初始化 SDK、不得申请定位权限。
 * - key 注入口径：地图 `TencentMapOptions.setMapKey`（MapView 创建时传入），导航
 *   `NavigatorConfig.Builder.setDeveloperKey`（NaviSdk 初始化），检索（lbssearch）运行时
 *   用 3 参构造器 `TencentSearch(context, apiKey, secretKey)`（2 参构造器会把 key 放进
 *   secretKey 位）；manifest 不携带任何 key。
 */
object TencentSdk {

    private val lifecycle = TencentSdkLifecycle<Context>(
        initializeMapSdk = { context ->
            TencentMapInitializer.setAgreePrivacy(context, true)
            TencentMapInitializer.start(context)
            // 定位栈隐私开关统一由 NavigatorConfig.setUserAgreedPrivacy(true) 承担；
            // lbssearch 走 gaya 框架全局隐私开关，随地图一起显式同意。
            SDKOptions.create().privacyPolicy(true)
        },
        applyLocationKey = ::applyLocationKey,
        preloadNavigation = ::requestNavicorePreload,
    )

    /** 当前生效的 key（S02 保存后由 applyKey 更新；导航初始化读取）。 */
    val currentKey: String? get() = lifecycle.currentKey

    /** 是否已完成初始化（含隐私同意）。 */
    val isInitialized: Boolean get() = lifecycle.isInitialized

    /** 当前是否满足建图前置条件（SDK 已初始化且 Key 非空）。 */
    internal fun canCreateMap(key: String?): Boolean = canCreateTencentMap(isInitialized, key)

    /**
     * S02 校验成功/保存后即时更新 key，使 lbssearch 等无需重启即可用新 key
     * （检索封装按 key 缓存并重建实例）。
     * key 非空时在后台触发 navix/navicore 准备，不阻塞调用线程。
     */
    fun applyKey(key: String?) {
        lifecycle.applyKey(key)
    }

    /**
     * @param preloadNavigation 是否在初始化后立刻预载 navix/navicore。应用启动（尤其被
     *   AI 以后台 bound-service 拉起）时应传 false：进程最初几百毫秒会被系统按后台应用挡住
     *   网络，此时 navix 鉴权请求失败并会被 SDK 记住，导航页随后首建地图时报 -201。
     *   关闭后由第一个前台建图/导航入口按需初始化；S01/S02 这类前台用户动作用默认 true。
     *   预载在锁外后台触发，不阻塞调用线程。
     */
    fun ensureInitialized(context: Context, key: String?, preloadNavigation: Boolean = true) {
        // 主线程不在初始化并发时阻塞等待另一线程完成，后台初始化继续并由完成路径通知/预载。
        val onMainThread = Looper.myLooper() == Looper.getMainLooper()
        lifecycle.ensureInitialized(
            context = context,
            key = key,
            preload = preloadNavigation,
            waitForInit = !onMainThread,
        )
    }

    /**
     * 非阻塞触发 navix 初始化与 navicore 加载（可在主线程调用）：
     * 仅当 SDK 已初始化且 key 非空时提交初始化请求，实际初始化由协调器后台单线程执行。
     */
    internal fun requestNavicorePreload() {
        if (!isInitialized) return
        if (currentKey.isNullOrBlank()) return
        val app = ChuxingdaziApp.instance ?: return
        NaviSdk.ensureInit(app)
    }

    /**
     * 建图前的 navicore 准备（后台同步加载 + navix 异步预热）。
     *
     * 时序约束：libnavicore.so 的 JNI_OnLoad 会执行 MapJNI register_jni_opensdk
     * （全局地图数据层早期初始化）：
     * - 在地图引擎创建之前加载可与地图初始化合流；
     * - 在地图已渲染之后加载会重置运行中的数据层，导致地图冻结。
     * 因此 navicore 必须在每次建图之前加载；后台冷启动进程早期网络受限，由首个前台
     * 建图/导航入口触发，而不是 App 启动时机。
     *
     * 建图门禁只取决于「SDK 已初始化 + key 非空 + libnavicore 加载成功」：
     * - 只在后台线程调用的入口先同步加载 libnavicore，成功即返回 true；随后非阻塞派发
     *   navix 初始化用于前台预热，不等待其结果，navix 初始化失败或未回调也不影响建图；
     * - 加载失败返回 false，调用方进入失败态并允许重试；失败不固化；
     * - 主线程调用仅非阻塞触发 navix 预热并返回 false（不在主线程执行 native 加载）。
     */
    internal fun prepareNavicoreForMap(): Boolean {
        if (ChuxingdaziApp.instance == null) return false
        return prepareNavicoreForMapGate(
            canCreateMap = canCreateMap(currentKey),
            onMainThread = Looper.myLooper() == Looper.getMainLooper(),
            loadNavicore = ::loadNavicoreLibrary,
            requestNavixPreload = ::requestNavicorePreload,
        )
    }

    private val navicoreLoadLock = Any()

    @Volatile
    private var navicoreLoaded = false

    /**
     * 仅加载 libnavicore（幂等、线程安全）；返回是否已加载成功。失败不固化，
     * 后续入口可重试。顺序约束见 [prepareNavicoreForMap]：必须在任何地图引擎创建之前调用。
     */
    internal fun loadNavicoreLibrary(): Boolean {
        if (navicoreLoaded) return true
        synchronized(navicoreLoadLock) {
            if (navicoreLoaded) return true
            return runCatching {
                System.loadLibrary("navicore")
                navicoreLoaded = true
                true
            }.getOrDefault(false)
        }
    }

    /**
     * 定位引擎（libtencentloc）的 key 注入：
     * `TencentLocationManagerOptions.setKey` 是静态 key 槽，定位栈单例构造时只读一次——
     * 必须在任何定位栈初始化链（NaviSdk 初始化 / TencentLocationManager.getInstance）
     * 之前设好，晚了引擎拿不到 key 会导致 `requestLocationUpdates` 返回码 2。
     * 在 key 落地的两处（ensureInitialized / applyKey）都注入，幂等。
     */
    private fun applyLocationKey(key: String?) {
        if (key.isNullOrBlank()) return
        runCatching { TencentLocationManagerOptions.setKey(key) }
    }
}
