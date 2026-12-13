package com.visualzyzy.chuxingdazi.data.navi

import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** 导航引擎初始化的可观察状态（纯 Kotlin，供协调器与单测共享）。 */
internal enum class NaviInitState { NOT_INIT, INITING, READY, FAILED }

/** 单次初始化结果：message 写入 NaviSdk.initMessage，userMessage 传给 onFail。 */
internal sealed interface NaviInitOutcome {
    data class Success(val message: String) : NaviInitOutcome

    data class Failure(val message: String, val userMessage: String) : NaviInitOutcome
}

/**
 * 导航引擎初始化的协调器。
 *
 * 机制约束：
 * - [init]（如 NavigatorZygote.init/start、native 加载）只在专用后台执行器执行，
 *   不在调用线程上运行；同一时刻只允许一次初始化尝试；
 * - 单次尝试受 [timeoutMs] 约束：超时后发布 FAILED 并通知等待者并取消当前尝试的 Future，
 *   失败不固化，后续调用可重新发起尝试；被放弃尝试的晚到结果不会覆盖当前状态；
 * - 默认执行器允许在旧尝试仍卡住时为新尝试开新线程，重试不会被卡死的单线程队列永久阻塞，
 *   但在途尝试数受 [MAX_CONCURRENT_ATTEMPTS] 限制；已达上限时新尝试被拒绝并立即按失败收口，
 *   槽位释放后仍可重试；
 * - 初始化进行中到达的其它调用方只登记成功/失败回调并立即返回，初始化完成后按 [deliver]
 *   投递到约定线程，不在调用线程上等待；
 * - 状态与 [onStateChanged] 在同一临界区发布，外部状态观察者不会读到旧的 READY/FAILED；
 * - 单个等待者回调异常不影响其它等待者通知与状态机，每个等待者只收到一次结果；
 * - 已就绪时直接投递成功回调；失败或超时后允许后续调用重新初始化（失败不固化）。
 */
internal class NaviInitCoordinator<C>(
    private val init: (C) -> NaviInitOutcome,
    private val deliver: (() -> Unit) -> Unit = { it() },
    private val onStateChanged: (NaviInitState, String?) -> Unit = { _, _ -> },
    private val executor: ExecutorService = defaultExecutor(),
    private val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
) {

    private val lock = Any()
    private val waiters = ArrayDeque<Pair<() -> Unit, (String) -> Unit>>()

    @Volatile
    private var state: NaviInitState = NaviInitState.NOT_INIT

    @Volatile
    private var message: String? = null

    /** 当前有效尝试编号：只有编号匹配的 init 结果/超时才能推进状态机。 */
    private var attemptId: Long = 0L

    /** 当前 INITING 尝试对应的 Future：仅用于超时时取消该次尝试，只在互斥内读写。 */
    private var attemptFuture: Future<*>? = null

    val currentState: NaviInitState
        get() = state

    val currentMessage: String?
        get() = message

    fun ensureInit(context: C, onReady: () -> Unit = {}, onFail: (String) -> Unit = {}) {
        var readyNow = false
        var startedAttempt = -1L
        synchronized(lock) {
            when (state) {
                NaviInitState.READY -> readyNow = true
                NaviInitState.INITING -> waiters.addLast(onReady to onFail)
                NaviInitState.NOT_INIT, NaviInitState.FAILED -> {
                    waiters.addLast(onReady to onFail)
                    attemptId += 1
                    startedAttempt = attemptId
                    publishStateLocked(NaviInitState.INITING, null)
                }
            }
        }
        if (readyNow) {
            deliverSafely(onReady)
            return
        }
        if (startedAttempt < 0) return
        val attempt = startedAttempt
        val future = try {
            executor.submit { runInit(attempt, context) }
        } catch (error: Throwable) {
            // 执行器拒绝（如并发尝试已达上限）时把本次尝试按失败收口并通知等待者。
            completeInit(attempt, failureOf(error))
            return
        }
        synchronized(lock) {
            if (attempt == attemptId && state == NaviInitState.INITING) {
                attemptFuture = future
            }
        }
        try {
            timeoutScheduler.schedule({ onTimeout(attempt) }, timeoutMs, TimeUnit.MILLISECONDS)
        } catch (_: Throwable) {
            // 调度器不可用时仍由初始化完成路径收口，不向调用方抛异常。
        }
    }

    private fun runInit(attempt: Long, context: C) {
        val outcome = try {
            init(context)
        } catch (error: Throwable) {
            failureOf(error)
        }
        completeInit(attempt, outcome)
    }

    private fun onTimeout(attempt: Long) {
        val callbacks: List<Pair<() -> Unit, (String) -> Unit>>
        val staleFuture: Future<*>?
        synchronized(lock) {
            if (attempt != attemptId || state != NaviInitState.INITING) return
            callbacks = waiters.toList()
            waiters.clear()
            staleFuture = attemptFuture
            attemptFuture = null
            publishStateLocked(NaviInitState.FAILED, "initTimeout=${timeoutMs}ms")
        }
        // 只取消超时的当前尝试：可中断的 init 被中断以释放执行器槽位，不可中断的 native init 不受影响。
        staleFuture?.cancel(true)
        val userMessage = "导航引擎初始化超时"
        callbacks.forEach { (_, onFail) ->
            deliverSafely { onFail(userMessage) }
        }
    }

    private fun completeInit(attempt: Long, outcome: NaviInitOutcome) {
        val callbacks: List<Pair<() -> Unit, (String) -> Unit>>
        synchronized(lock) {
            if (attempt != attemptId || state != NaviInitState.INITING) return
            callbacks = waiters.toList()
            waiters.clear()
            attemptFuture = null
            when (outcome) {
                is NaviInitOutcome.Success ->
                    publishStateLocked(NaviInitState.READY, outcome.message)
                is NaviInitOutcome.Failure ->
                    publishStateLocked(NaviInitState.FAILED, outcome.message)
            }
        }
        when (outcome) {
            is NaviInitOutcome.Success -> callbacks.forEach { (onReady, _) ->
                deliverSafely(onReady)
            }
            is NaviInitOutcome.Failure -> callbacks.forEach { (_, onFail) ->
                deliverSafely { onFail(outcome.userMessage) }
            }
        }
    }

    private fun failureOf(error: Throwable) = NaviInitOutcome.Failure(
        message = "initFailed=${error.message}",
        userMessage = "导航引擎初始化失败(${error.message ?: "未知错误"})",
    )

    /** 状态设置与外部发布在同一临界区完成，避免并发观察者读到旧状态。 */
    private fun publishStateLocked(next: NaviInitState, nextMessage: String?) {
        state = next
        message = nextMessage
        runCatching { onStateChanged(next, nextMessage) }
    }

    /** 回调隔离：deliver 自身或单个等待者回调抛异常不影响其它等待者。 */
    private fun deliverSafely(block: () -> Unit) {
        runCatching {
            deliver { runCatching(block) }
        }
    }

    companion object {
        const val DEFAULT_TIMEOUT_MS: Long = 15_000L

        /** 默认执行器允许的在途初始化尝试上限：卡死的 native init 线程不会无限累积。 */
        internal const val MAX_CONCURRENT_ATTEMPTS: Int = 4

        private val timeoutScheduler: ScheduledExecutorService =
            Executors.newSingleThreadScheduledExecutor { runnable ->
                Thread(runnable, "navi-init-timeout").apply { isDaemon = true }
            }

        private fun defaultExecutor(): ExecutorService =
            ThreadPoolExecutor(
                0,
                MAX_CONCURRENT_ATTEMPTS,
                60L,
                TimeUnit.SECONDS,
                SynchronousQueue<Runnable>(),
            ) { runnable ->
                Thread(runnable, "navi-init").apply { isDaemon = true }
            }
    }
}
