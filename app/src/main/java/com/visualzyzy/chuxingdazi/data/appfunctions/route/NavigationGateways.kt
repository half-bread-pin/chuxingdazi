package com.visualzyzy.chuxingdazi.data.appfunctions.route

import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import com.visualzyzy.chuxingdazi.data.navi.NavPermissionPreflight
import com.visualzyzy.chuxingdazi.data.navi.NaviEngineState
import com.visualzyzy.chuxingdazi.data.navi.NaviReadyOutcome
import com.visualzyzy.chuxingdazi.data.navi.NaviSdk
import com.visualzyzy.chuxingdazi.data.tencent.TravelMode
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ExecutorService
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

private const val TAG_NETWORK_WAIT = "NaviNetWait"
private const val TAG_PLAN_RETRY = "NaviRetry"

/** 引擎算路最大尝试次数（含首次）：冷启动瞬态网络失败（如 网络异常[0]）重试一两次即恢复。 */
private const val PLAN_MAX_ATTEMPTS = 3

/** 网络失败后重试前的等待；计入总预算。 */
private const val PLAN_RETRY_DELAY_MS = 700L

/** 冷进程后台态等待真实网络就绪的上限；超时后仍放行执行，离线失败语义不变。 */
private const val NETWORK_READY_TIMEOUT_MS = 2_500L

/** 一次真实探测成功后，在该窗口内把网络就绪结果共享给后续阶段，避免重复 DNS/TCP 探测。 */
private const val NETWORK_READY_CACHE_MS = 10_000L

/** 真实探测失败后的重试间隔（总预算内轮询）。 */
private const val NETWORK_READY_POLL_MS = 150L

/** 算路实际域名与端口：冷启动驾车成功请求走 `https://sdkgw.map.qq.com/nav/route`。 */
private const val NETWORK_PROBE_HOST = "sdkgw.map.qq.com"
private const val NETWORK_PROBE_PORT = 443

/** 单次探测 DNS + TCP connect 的超时预算；连接成功即放行。 */
private const val NETWORK_PROBE_TIMEOUT_MS = 800

/** 单次真实网络探测结果。 */
internal sealed interface NetworkIoProbeResult {
    data class Reachable(
        val durationMs: Long,
        val addressCount: Int,
    ) : NetworkIoProbeResult

    data class Failed(
        val durationMs: Long,
        val reason: String,
    ) : NetworkIoProbeResult
}

/** 可注入的真实 I/O 探测（单测用假实现，不触碰真实 DNS/socket）。 */
internal fun interface NetworkIoProbe {
    suspend fun probe(timeoutMs: Int): NetworkIoProbeResult
}

/** 后台阻塞探测任务的结果（与协程超时区分：任务正常返回但网络失败）。 */
private sealed interface ProbeOutcome {
    data class Reachable(val addressCount: Int) : ProbeOutcome

    data class Failed(val reason: String) : ProbeOutcome
}

/**
 * 探测用有界线程池：固定线程数 + 有界等待队列，超出直接拒绝（不无限建线程）。
 * 守护线程且允许核心线程空闲回收，阻塞 DNS/connect 未返回时也不会随探测次数累积线程；
 * 取消的排队任务会显式从队列移除，不占用后续探测的队列槽位。
 */
internal const val PROBE_EXECUTOR_MAX_THREADS = 2
internal const val PROBE_EXECUTOR_MAX_QUEUED = 4

internal fun newProbeExecutor(
    maxThreads: Int = PROBE_EXECUTOR_MAX_THREADS,
    queueCapacity: Int = PROBE_EXECUTOR_MAX_QUEUED,
): ThreadPoolExecutor = ThreadPoolExecutor(
    maxThreads,
    maxThreads,
    30L,
    TimeUnit.SECONDS,
    ArrayBlockingQueue(queueCapacity),
    { runnable ->
        val index = PROBE_THREAD_INDEX.getAndIncrement()
        Thread(runnable, "navi-net-probe-$index").apply { isDaemon = true }
    },
    ThreadPoolExecutor.AbortPolicy(),
).apply {
    allowCoreThreadTimeOut(true)
}

private val PROBE_THREAD_INDEX = AtomicInteger(1)

internal val SHARED_PROBE_EXECUTOR: ThreadPoolExecutor = newProbeExecutor()

/**
 * 对实际算路域名做 DNS 解析 + 短超时 TCP connect。
 *
 * 阻塞调用（DNS 解析与 socket connect）提交到有界守护线程池执行，协程侧只等待带超时
 * 预算的结果：超时或外部取消时立即取消等待任务、标记取消、关闭在途 socket 并向上传播
 * 取消，避免被阻塞中的 DNS/connect 拖住调用方。阻塞任务在 DNS 返回后、创建 socket 前
 * 以及 connect 前都检查取消/中断状态：取消后不再创建新 socket，已创建但未连接的 socket
 * 立即关闭，阻塞调用返回后也不会继续占用线程池。逐个解析地址尝试，共享本次探测超时预算；
 * 其余异常收敛为失败结果不崩溃。
 */
internal class TcpNetworkIoProbe(
    private val host: String = NETWORK_PROBE_HOST,
    private val port: Int = NETWORK_PROBE_PORT,
    private val clock: () -> Long = { SystemClock.elapsedRealtime() },
    private val resolve: (String) -> Array<InetAddress> = { InetAddress.getAllByName(it) },
    private val executor: ExecutorService = SHARED_PROBE_EXECUTOR,
    private val openSocket: () -> Socket = { Socket() },
) : NetworkIoProbe {

    override suspend fun probe(timeoutMs: Int): NetworkIoProbeResult = withContext(Dispatchers.IO) {
        val startedAt = clock()
        val budgetMs = timeoutMs.coerceAtLeast(1).toLong()
        val deadline = startedAt + budgetMs
        currentCoroutineContext().ensureActive()
        val socketRef = AtomicReference<Socket?>()
        val cancelled = AtomicBoolean(false)
        val outcome: ProbeOutcome? = try {
            awaitBlocking(
                timeoutMs = budgetMs,
                onCancel = {
                    cancelled.set(true)
                    socketRef.getAndSet(null)?.let { socket -> runCatching { socket.close() } }
                },
            ) {
                probeBlocking(deadline, socketRef, cancelled)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return@withContext NetworkIoProbeResult.Failed(clock() - startedAt, describeException(e))
        }
        when (outcome) {
            null -> NetworkIoProbeResult.Failed(clock() - startedAt, "probe deadline")
            is ProbeOutcome.Reachable -> NetworkIoProbeResult.Reachable(
                durationMs = clock() - startedAt,
                addressCount = outcome.addressCount,
            )
            is ProbeOutcome.Failed -> NetworkIoProbeResult.Failed(
                durationMs = clock() - startedAt,
                reason = outcome.reason,
            )
        }
    }

    /** 在阻塞线程里执行：DNS 解析后逐个地址 connect，每个阻塞点都受本次 deadline 与取消约束。 */
    private fun probeBlocking(
        deadline: Long,
        socketRef: AtomicReference<Socket?>,
        cancelled: AtomicBoolean,
    ): ProbeOutcome {
        if (isCancelled(cancelled)) return ProbeOutcome.Failed("cancelled")
        val addresses = resolve(host)
        // DNS 可能不响应中断并在此后才返回：返回后立即检查取消，取消后不再创建 socket。
        if (isCancelled(cancelled)) return ProbeOutcome.Failed("cancelled")
        if (addresses.isEmpty()) return ProbeOutcome.Failed("no address resolved")
        var lastReason = "connect failed"
        for (address in addresses) {
            if (isCancelled(cancelled)) return ProbeOutcome.Failed("cancelled")
            val remaining = deadline - clock()
            if (remaining <= 0L) {
                lastReason = "probe budget exhausted"
                break
            }
            val socket = try {
                openSocket()
            } catch (e: Exception) {
                return ProbeOutcome.Failed(describeException(e))
            }
            socketRef.set(socket)
            // 创建 socket 后立即检查取消：若 onCancel 已先执行，此处关闭并退出，不再 connect。
            if (isCancelled(cancelled)) {
                socketRef.compareAndSet(socket, null)
                runCatching { socket.close() }
                return ProbeOutcome.Failed("cancelled")
            }
            try {
                socket.connect(
                    InetSocketAddress(address, port),
                    remaining.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
                )
                if (isCancelled(cancelled)) return ProbeOutcome.Failed("cancelled")
                return ProbeOutcome.Reachable(addresses.size)
            } catch (e: IOException) {
                if (isCancelled(cancelled)) return ProbeOutcome.Failed("cancelled")
                lastReason = describeException(e)
            } finally {
                socketRef.compareAndSet(socket, null)
                runCatching { socket.close() }
            }
        }
        return ProbeOutcome.Failed(lastReason)
    }

    private fun isCancelled(cancelled: AtomicBoolean): Boolean =
        cancelled.get() || Thread.currentThread().isInterrupted

    /**
     * 把阻塞任务提交到线程池并挂起等待；超时/取消时取消任务并触发 [onCancel]，
     * 不让阻塞调用拖住调用协程。
     */
    private suspend fun <T : Any> awaitBlocking(
        timeoutMs: Long,
        onCancel: () -> Unit = {},
        task: () -> T,
    ): T? = withTimeoutOrNull(timeoutMs.coerceAtLeast(1L)) {
        suspendCancellableCoroutine { cont ->
            val future = executor.submit {
                try {
                    val value = task()
                    if (cont.isActive) runCatching { cont.resume(value) }
                } catch (e: Throwable) {
                    if (cont.isActive) runCatching { cont.resumeWithException(e) }
                }
            }
            cont.invokeOnCancellation {
                future.cancel(true)
                // 取消后显式从有界队列移除任务，释放槽位；被不可中断 DNS 占住的 worker
                // 不会导致后续探测持续被 AbortPolicy 拒绝。
                (future as? Runnable)?.let { runnable ->
                    (executor as? ThreadPoolExecutor)?.remove(runnable)
                }
                runCatching { onCancel() }
            }
        }
    }

    private fun describeException(e: Exception): String {
        val message = e.message?.takeIf { it.isNotBlank() }
        return (e.javaClass.simpleName + (message?.let { ": $it" } ?: "")).take(160)
    }
}

/**
 * 等待系统具备 INTERNET 能力且真实 I/O 探测成功。
 *
 * 仅 `NET_CAPABILITY_INTERNET` 为 true 时 SDK 仍可能在 4–20ms 内以 `网络异常[0]` 失败，
 * 因此放行前必须完成一次真实探测（DNS + TCP connect）。探测失败在总预算内重试；
 * 超时返回 false 仍放行执行，离线失败语义不变。
 */
internal class UsableNetworkWaiter(
    private val hasInternetCapability: () -> Boolean,
    private val probe: NetworkIoProbe,
    private val timeoutMs: Long = NETWORK_READY_TIMEOUT_MS,
    private val pollMs: Long = NETWORK_READY_POLL_MS,
    private val probeTimeoutMs: Int = NETWORK_PROBE_TIMEOUT_MS,
    private val clock: () -> Long = { SystemClock.elapsedRealtime() },
    private val sleep: suspend (Long) -> Unit = { delay(it) },
    private val log: (String) -> Unit = { Log.i(TAG_NETWORK_WAIT, it) },
) {
    suspend fun awaitUsable(): Boolean {
        val startedAt = clock()
        val deadline = startedAt + timeoutMs
        var attempts = 0
        while (true) {
            val now = clock()
            val remaining = deadline - now
            if (remaining > 0L && hasInternetCapability()) {
                attempts++
                val budgetMs = minOf(remaining, probeTimeoutMs.toLong())
                    .coerceAtMost(Int.MAX_VALUE.toLong())
                    .toInt()
                    .coerceAtLeast(1)
                val result: NetworkIoProbeResult = try {
                    withTimeoutOrNull(budgetMs.toLong()) { probe.probe(budgetMs) }
                        ?: NetworkIoProbeResult.Failed(budgetMs.toLong(), "probe deadline")
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    NetworkIoProbeResult.Failed(0L, e.javaClass.simpleName)
                }
                when (result) {
                    is NetworkIoProbeResult.Reachable -> {
                        val elapsed = clock() - startedAt
                        log(
                            "network ready after ${elapsed}ms " +
                                "(probe #$attempts ok in ${result.durationMs}ms, " +
                                "addresses=${result.addressCount})",
                        )
                        return true
                    }
                    is NetworkIoProbeResult.Failed -> {
                        log(
                            "probe attempt #$attempts failed after ${result.durationMs}ms: " +
                                result.reason,
                        )
                    }
                }
            }
            if (clock() >= deadline) {
                log("network wait timeout after ${clock() - startedAt}ms, continue")
                return false
            }
            val wait = minOf(pollMs, (deadline - clock()).coerceAtLeast(1L))
            sleep(wait)
        }
    }
}

/**
 * 阶段网络就绪预算：把「等待可用网络」纳入当前阶段总超时，并在缓存窗口内把已探测成功
 * 的结果共享给后续阶段（一次准备流程里的引擎就绪与算路两个阶段只探测一次）。
 *
 * [waitUsable] 返回 true 表示本次真实探测成功；false/异常表示等待预算用尽或探测失败，
 * 剩余预算照常返回给调用方。取消异常原样向上传播。
 */
internal class NetworkReadinessBudget(
    private val waitUsable: suspend (timeoutMs: Long) -> Boolean,
    private val clock: () -> Long = { SystemClock.elapsedRealtime() },
    private val cacheMs: Long = NETWORK_READY_CACHE_MS,
    private val maxWaitMs: Long = NETWORK_READY_TIMEOUT_MS,
) {
    @Volatile
    private var verifiedAtMs: Long? = null

    /** 在 [budgetMs] 内完成（或跳过）网络等待，返回扣减网络等待后剩余可用的预算。 */
    suspend fun ensureWithin(budgetMs: Long): Long {
        val totalBudget = budgetMs.coerceAtLeast(0L)
        val startedAt = clock()
        if (isVerified(startedAt)) return totalBudget
        val waitBudget = minOf(totalBudget, maxWaitMs)
        if (waitBudget > 0L) {
            val ready = waitUsable(waitBudget)
            if (ready) verifiedAtMs = clock()
        }
        val elapsed = (clock() - startedAt).coerceAtLeast(0L)
        return (totalBudget - elapsed).coerceAtLeast(0L)
    }

    /** 清空已缓存的就绪结果。 */
    fun reset() {
        verifiedAtMs = null
    }

    private fun isVerified(now: Long): Boolean {
        val verifiedAt = verifiedAtMs ?: return false
        val age = now - verifiedAt
        return age in 0..cacheMs
    }
}

/**
 * 进程被 AI 以后台 bound-service 拉起时，系统最初几百毫秒会把本 UID 当后台应用挡网络
 * （`ConnectivityService` 对 UID 返回 BLOCKED，netd 处于 background-deny）。系统随后
 * 报告 `UNBLOCKED` 且 `NET_CAPABILITY_INTERNET` 为 true 时，socket/DNS 路径仍可能瞬态不可用，
 * 算路请求会在 4–20ms 内失败（`1001 [网络异常[0]]` 会计入 3000）。
 *
 * 这里在发起引擎工作前先等系统给出 INTERNET 能力，再以对算路域名的真实 DNS + TCP 探测
 * 作为放行条件；探测失败在总预算内循环重试，超时后仍放行执行。前台/热进程探测成功
 * 即返回。
 */
private suspend fun awaitUsableNetwork(context: Context, timeoutMs: Long): Boolean {
    if (timeoutMs <= 0L) return false
    val manager = context.getSystemService(ConnectivityManager::class.java) ?: return true
    val waiter = UsableNetworkWaiter(
        hasInternetCapability = {
            val capabilities = runCatching {
                manager.getNetworkCapabilities(manager.activeNetwork)
            }.getOrNull()
            capabilities != null &&
                capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        },
        probe = TcpNetworkIoProbe(),
        timeoutMs = timeoutMs,
    )
    return waiter.awaitUsable()
}

/** 只读方案句柄：生产读 `RoutePlanStore`，单测可返回受控方案。 */
fun interface RoutePlanReader {
    suspend fun load(routePlanId: String): StoredRoutePlan?
}

/** 导航引擎算路结果。 */
sealed interface EnginePlanResult {
    data class Success(val routeId: String) : EnginePlanResult

    data class Failure(val message: String) : EnginePlanResult

    data object Timeout : EnginePlanResult
}

/**
 * 导航引擎边界：只暴露「等待就绪」与「按原请求重算」两件事。
 *
 * 生产实现必须把超时当正常失败返回，不能永久挂起；单测注入假实现即可覆盖超时、
 * 重复回调与失败映射，不需要加载腾讯 SDK。
 */
interface NavigationEngineGateway {
    suspend fun awaitReady(timeoutMs: Long): NaviReadyOutcome

    /**
     * 按存储在方案里的原请求重算应用内导航路线，成功返回引擎路线 id。
     * 几何可能与 `planRoute` 展示的方案不同（引擎重新规划），这是允许且需要如实告知的。
     */
    suspend fun planRoute(request: StoredRouteRequest, timeoutMs: Long): EnginePlanResult
}

/**
 * `PendingIntent` 工厂：显式组件 + IMMUTABLE + 与 handoffId 一一对应的 requestCode。
 * 生产实现放在 UI 包（它必须引用跳板 Activity）；单测注入记录型假实现。
 */
interface NavigationIntentFactory {
    fun handoffIntent(handoffId: String, requestCode: Int): PendingIntent

    /** 仅申请定位权限的入口；由跳板 Activity 就地弹系统授权框。 */
    fun permissionIntent(): PendingIntent
}

/** 定位权限来源：AI 侧只读，不弹框。 */
fun interface NavPermissionSource {
    fun state(): NavPermissionPreflight.State
}

/**
 * 导航准备的可调参数与时钟。
 *
 * 与业务依赖分开，是为了让假引擎在单测里可以用 0 超时/固定时钟稳定复现超时路径。
 */
data class NavigationTuning(
    val readyTimeoutMs: Long = DEFAULT_READY_TIMEOUT_MS,
    val planTimeoutMs: Long = DEFAULT_PLAN_TIMEOUT_MS,
    val clock: () -> Long = System::currentTimeMillis,
) {
    companion object {
        /** 引擎初始化等待上限：超过即给明确失败，不允许永久挂起。 */
        const val DEFAULT_READY_TIMEOUT_MS: Long = 15_000L

        /** 按原请求重算的等待上限。 */
        const val DEFAULT_PLAN_TIMEOUT_MS: Long = 30_000L
    }
}

/** 生产实现：读 `RoutePlanStore`。 */
@Singleton
class StoreRoutePlanReader @Inject constructor(
    private val store: RoutePlanStore,
) : RoutePlanReader {
    override suspend fun load(routePlanId: String): StoredRoutePlan? = store.load(routePlanId)
}

/**
 * 生产实现：腾讯 navix。
 *
 * - 就绪等待走 [NaviSdk.awaitReady]：初始化由协调器后台单线程执行并登记回调，等待侧
 *   结合状态轮询与超时，超预算统一返回 Timeout；
 * - 算路结果通过一次性 [CompletableDeferred] 收口，重复回调只认第一次；超时返回
 *   [EnginePlanResult.Timeout]，调用方映射为明确错误；
 * - 结果只经回调交给发起它的这一次调用，不写 `NaviSdk` 的待导航路线：超时放弃后晚到的
 *   结果不会改写用户自己算好、正要启动的路线。
 */
@Singleton
class NaviSdkEngineGateway @Inject constructor(
    @ApplicationContext private val context: Context,
) : NavigationEngineGateway {

    private val networkBudget = NetworkReadinessBudget(
        waitUsable = { budgetMs -> awaitUsableNetwork(context, budgetMs) },
    )

    override suspend fun awaitReady(timeoutMs: Long): NaviReadyOutcome {
        val remaining = networkBudget.ensureWithin(timeoutMs)
        if (remaining <= 0L) {
            return if (NaviSdk.engineState() == NaviEngineState.READY) {
                NaviReadyOutcome.Ready
            } else {
                NaviReadyOutcome.Timeout
            }
        }
        return withContext(Dispatchers.Main.immediate) {
            NaviSdk.awaitReady(context, remaining)
        }
    }

    override suspend fun planRoute(
        request: StoredRouteRequest,
        timeoutMs: Long,
    ): EnginePlanResult {
        val remaining = networkBudget.ensureWithin(timeoutMs)
        return withContext(Dispatchers.Main.immediate) {
            planRouteOnMain(request, remaining)
        }
    }

    private suspend fun planRouteOnMain(
        request: StoredRouteRequest,
        timeoutMs: Long,
    ): EnginePlanResult {
        val mode = runCatching { TravelMode.valueOf(request.mode) }.getOrNull()
            ?: return EnginePlanResult.Failure("不支持的出行方式：${request.mode}")
        if (mode == TravelMode.TRANSIT) {
            return EnginePlanResult.Failure("公交方案不走引擎重算")
        }

        // 有界重试：最多 PLAN_MAX_ATTEMPTS 次，整体仍受 timeoutMs 预算约束；只在网络类
        // 失败时重试（冷进程刚被放行网络时 SDK 会瞬态报 `网络异常[...]`）。
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        var attempt = 0
        while (true) {
            val remaining = deadline - SystemClock.elapsedRealtime()
            if (remaining <= 0L) return EnginePlanResult.Timeout
            val result = planOnce(request, mode, remaining)
            attempt++
            val message = (result as? EnginePlanResult.Failure)?.message
            if (message == null || !message.contains("网络") || attempt >= PLAN_MAX_ATTEMPTS) {
                return result
            }
            Log.i(TAG_PLAN_RETRY, "engine plan retry #$attempt after network failure: $message")
            // 重试等待同样计入总预算：预算不足以等到下一次尝试时按超时收口。
            val wait = deadline - SystemClock.elapsedRealtime()
            if (wait <= 0L) return EnginePlanResult.Timeout
            withTimeoutOrNull(wait) { delay(PLAN_RETRY_DELAY_MS) }
                ?: return EnginePlanResult.Timeout
        }
    }

    /** 单次引擎算路：结果经一次性 deferred 收口，超时明确返回 Timeout。 */
    private suspend fun planOnce(
        request: StoredRouteRequest,
        mode: TravelMode,
        timeoutMs: Long,
    ): EnginePlanResult {
        val deferred = CompletableDeferred<EnginePlanResult>()
        val started = runCatching {
            NaviSdk.planRoute(
                context = context,
                start = Pair(request.origin.lat, request.origin.lng),
                via = request.wayPoints.map { Pair(it.lat, it.lng) },
                end = Pair(request.destination.lat, request.destination.lng),
                travelMode = mode,
            ) { routeId, _, message ->
                deferred.complete(
                    if (routeId.isNullOrBlank()) {
                        EnginePlanResult.Failure(message ?: "未能算出导航路线")
                    } else {
                        EnginePlanResult.Success(routeId)
                    },
                )
            }
        }
        if (started.isFailure) {
            return EnginePlanResult.Failure("发起导航算路失败")
        }
        // 一次性收口：回调晚到/重复到达都不会改变已完成的 deferred；超时则明确放弃。
        return withTimeoutOrNull(timeoutMs) { deferred.await() } ?: EnginePlanResult.Timeout
    }
}

/**
 * 生产实现：读设备当前授权状态。
 *
 * AI 路径不弹框、不发请求，因此 `shouldShowRationale=false`、`hasRequestedBefore=true`
 * 固定：只要没有精确位置，[NavPermissionPreflight] 必然给出 `requiresPermission=true`。
 */
@Singleton
class AndroidNavPermissionSource @Inject constructor(
    @ApplicationContext private val context: Context,
) : NavPermissionSource {

    override fun state(): NavPermissionPreflight.State {
        val fine = ContextCompat.checkSelfPermission(
            context,
            NavPermissionPreflight.PERMISSION_FINE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(
            context,
            NavPermissionPreflight.PERMISSION_COARSE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED
        return NavPermissionPreflight.State(
            fineGranted = fine,
            coarseGranted = coarse,
            shouldShowRationale = false,
            hasRequestedBefore = true,
        )
    }
}
