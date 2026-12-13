package com.visualzyzy.chuxingdazi.data.tencent

import android.content.Context
import android.os.Looper
import android.util.Pair
import com.tencent.map.geolocation.TencentLocation
import com.tencent.map.geolocation.TencentLocationListener
import com.tencent.map.geolocation.TencentLocationManager
import com.tencent.map.geolocation.TencentLocationManagerOptions
import com.tencent.map.geolocation.TencentLocationRequest
import com.visualzyzy.chuxingdazi.ChuxingdaziApp
import com.visualzyzy.chuxingdazi.data.navi.NaviSdk
import java.util.concurrent.Executor
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 定位订阅与引擎启停协调器（纯 Kotlin，便于并发单测）。
 *
 * 机制约束：
 * - 只用 [lock] 保护订阅集合与状态读写，慢初始化/原生调用/停止动作都在锁外执行；
 * - 引擎启停任务提交到串行执行器，订阅与注销立即返回，不被初始化阻塞；
 * - 启动期间订阅清零则启动完成后立即停止，避免留下无人接收的定位引擎；
 * - 回调分发先取订阅快照再锁外调用，单个回调异常不影响其它订阅者。
 */
internal class NaviLocationHub<T>(
    private val executor: Executor,
    private val startEngine: (intervalMs: Int, emit: (T) -> Unit) -> Boolean,
    private val stopEngine: () -> Unit,
) {
    private val lock = Any()
    private val subscribers = LinkedHashMap<Int, (T) -> Unit>()
    private var nextSubId = 1
    private var lastIntervalMs = 3000
    private var started = false

    fun addObserver(intervalMs: Int, onLocation: (T) -> Unit): () -> Unit {
        val subId: Int
        synchronized(lock) {
            subId = nextSubId++
            subscribers[subId] = onLocation
            lastIntervalMs = intervalMs
        }
        executor.execute { reconcileStart() }
        val removed = AtomicBoolean(false)
        return {
            if (removed.compareAndSet(false, true)) {
                val empty: Boolean
                synchronized(lock) {
                    subscribers.remove(subId)
                    empty = subscribers.isEmpty()
                }
                if (empty) executor.execute { reconcileStopIfIdle() }
            }
        }
    }

    internal fun dispatch(location: T) {
        val snapshot = synchronized(lock) { subscribers.values.toList() }
        snapshot.forEach { callback -> runCatching { callback(location) } }
    }

    private fun reconcileStart() {
        val intervalMs: Int
        synchronized(lock) {
            if (started || subscribers.isEmpty()) return
            intervalMs = lastIntervalMs
        }
        val success = runCatching {
            startEngine(intervalMs) { location -> dispatch(location) }
        }.getOrDefault(false)
        if (!success) return
        val stopImmediately = synchronized(lock) {
            if (subscribers.isEmpty()) {
                true
            } else {
                started = true
                false
            }
        }
        if (stopImmediately) {
            runCatching { stopEngine() }
        }
    }

    private fun reconcileStopIfIdle() {
        val shouldStop = synchronized(lock) {
            if (subscribers.isNotEmpty()) return
            if (!started) return
            started = false
            true
        }
        if (shouldStop) runCatching { stopEngine() }
    }
}

/**
 * 定位统一入口：
 * - 平时链路（地图蓝点 / 起点「我的位置」/ 退出导航后的重定位）直连
 *   `TencentLocationManager`，经本类进程级多播分发给订阅者；
 * - 导航期间由 navix LocationApi 提供定位，不走本类。
 *
 * 机制约束：
 * 1. 单 listener 槽模型：定位 SDK 只支持一个 listener，第二个 `requestLocationUpdates`
 *    会顶掉常驻 listener 且新 listener 拿不到回调。因此引擎只挂一个 core listener，
 *    app 层订阅者由 [NaviLocationHub] 多播；订阅清零自动停引擎（省电要求）。
 * 2. libnavicore 的 JNI_OnLoad 注册定位栈 native 方法，必须在定位栈构造前加载；同时
 *    libnavicore 在地图渲染后加载会重置地图数据层，因此只能在地图创建之前加载（见
 *    [TencentSdk.prepareNavicoreForMap]）。
 * 3. key 注入 `TencentLocationManagerOptions.setKey` 是静态槽，必须在定位栈单例构造前
 *    完成。
 * 4. 隐私同意已由 `TencentSdk` 在 key 可用前统一落地，定位栈启动不依赖 navix 初始化
 *    完成；navix 初始化仅作非阻塞触发，不等待其结果。
 */
object NaviLocation {

    private const val DEFAULT_INTERVAL_MS = 3000

    @Volatile
    private var appContext: Context? = null

    private val engineExecutor: ThreadPoolExecutor = ThreadPoolExecutor(
        1,
        1,
        30L,
        TimeUnit.SECONDS,
        LinkedBlockingQueue<Runnable>(),
    ) { runnable ->
        Thread(runnable, "navi-location-engine").apply { isDaemon = true }
    }.apply { allowCoreThreadTimeOut(true) }

    private val hub = NaviLocationHub<TencentLocation>(
        executor = engineExecutor,
        startEngine = { intervalMs, _ -> startEngine(intervalMs) },
        stopEngine = { stopEngine() },
    )

    private var manager: TencentLocationManager? = null

    private val coreListener = object : TencentLocationListener {
        override fun onLocationChanged(location: TencentLocation?, error: Int, reason: String?) {
            if (location == null || error != TencentLocation.ERROR_OK) return
            hub.dispatch(location)
        }

        override fun onStatusUpdate(name: String?, status: Int, desc: String?) = Unit

        override fun onGnssInfoChanged(info: Any?) = Unit

        override fun onNmeaMsgChanged(msg: String?) = Unit
    }

    /**
     * 注册定位订阅（平时链路）。首个订阅者拉起引擎（异步、幂等），之后全部走多播分发；
     * 订阅者清零时停引擎。
     * @return 注销函数（幂等可重复调用）
     */
    fun addObserver(
        context: Context,
        intervalMs: Int = DEFAULT_INTERVAL_MS,
        onLocation: (TencentLocation) -> Unit,
    ): () -> Unit {
        appContext = context.applicationContext
        return hub.addObserver(intervalMs.coerceAtLeast(1000), onLocation)
    }

    /** 引擎启动（在串行后台执行器上运行，不等待导航初始化；不持有订阅锁）。 */
    private fun startEngine(intervalMs: Int): Boolean {
        val app = appContext ?: ChuxingdaziApp.instance ?: return false
        val key = TencentSdk.currentKey
        if (key.isNullOrBlank()) return false
        // 隐私同意随 TencentSdk 初始化落地；未完成初始化前不构造定位栈。
        if (!TencentSdk.isInitialized) return false
        // setKey 必须先于 TencentLocationManager.getInstance（单例构造时只读一次）
        runCatching { TencentLocationManagerOptions.setKey(key) }
        // 非阻塞触发 navix 初始化（幂等）；定位引擎不等待其结果，避免占据引擎串行执行器。
        NaviSdk.ensureInit(app)
        // libnavicore 注册定位栈 native 方法；失败不固化，后续订阅可重试。
        TencentSdk.loadNavicoreLibrary()
        val mgr = TencentLocationManager.getInstance(
            app,
            Pair(com.tencent.map.fusionlocation.TencentLocationAdapter.TYPE_QIMEI, key),
        )
        val request = TencentLocationRequest.create()
            .setInterval(intervalMs.toLong())
            .setRequestLevel(TencentLocationRequest.REQUEST_LEVEL_ADMIN_AREA)
            .setAllowGPS(true)
            .setAllowCache(true)
        // 返回码：0 成功 / 1 缺硬件 / 2 key 不正确 / 3 libtencentloc 加载失败 / 4 隐私未同意
        val rc = runCatching {
            mgr.requestLocationUpdates(request, coreListener, Looper.getMainLooper(), 0)
        }.getOrDefault(-1)
        if (rc == 0) {
            manager = mgr
            return true
        }
        manager = null
        return false
    }

    /** 停止引擎（removeUpdates(null) 彻底停止）。 */
    private fun stopEngine() {
        val mgr = manager
        manager = null
        if (mgr != null) runCatching { mgr.removeUpdates(null) }
    }
}
