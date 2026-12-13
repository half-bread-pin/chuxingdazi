package com.visualzyzy.chuxingdazi.data.navi

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay

/** 引擎初始化的可观察状态（与 [NaviSdk.State] 同构，纯 Kotlin 便于 JVM 单测）。 */
enum class NaviEngineState { NOT_INIT, INITING, READY, FAILED }

/** 等待引擎就绪的结果。 */
sealed interface NaviReadyOutcome {
    /** 已就绪，可以发起算路。 */
    data object Ready : NaviReadyOutcome

    /** 初始化失败（无 Key、SDK 异常等），[message] 是给调用方的简短原因。 */
    data class Failed(val message: String) : NaviReadyOutcome

    /** 在超时窗口内没有就绪；调用方必须放弃本次流程，不能永久挂起。 */
    data object Timeout : NaviReadyOutcome
}

/**
 * 可取消、带超时、一次性完成的导航引擎就绪等待。
 *
 * 机制：
 * 1. 触发初始化并挂一次性回调（[CompletableDeferred] 只完成一次，重复回调被忽略）；
 * 2. 状态轮询覆盖回调尚未送达或其它调用方已推进 INITING 的窗口；
 * 3. 初始化耗时（含同步触发阶段）计入等待预算；循环内先比较 deadline，超预算后即使
 *    回调或状态已经变为 READY/FAILED，也统一以 [NaviReadyOutcome.Timeout] 收口；
 * 4. 到点返回 Timeout，不留下永久挂起的协程。
 *
 * 纯 Kotlin：不引用 Android / 腾讯 SDK，状态与初始化动作由调用方注入。
 *
 * [clock] 只用于计算超时 deadline，默认使用单调时钟（纳秒换算毫秒），不受墙钟校时影响；
 * 单测可注入固定或可控时钟。
 */
class NaviReadyGate(
    private val state: () -> NaviEngineState,
    private val failureMessage: () -> String? = { null },
    private val init: (onReady: () -> Unit, onFail: (String) -> Unit) -> Unit,
    private val pollMs: Long = DEFAULT_POLL_MS,
    private val clock: () -> Long = DEFAULT_MONOTONIC_CLOCK,
    private val sleep: suspend (Long) -> Unit = { delay(it) },
) {

    suspend fun awaitReady(timeoutMs: Long): NaviReadyOutcome {
        if (state() == NaviEngineState.READY) return NaviReadyOutcome.Ready

        // deadline 在触发 init 之前计算：初始化触发耗时同样计入等待预算。
        val deadline = clock() + timeoutMs.coerceAtLeast(0L)
        val done = CompletableDeferred<NaviReadyOutcome>()
        try {
            init(
                { done.complete(NaviReadyOutcome.Ready) },
                { message -> done.complete(NaviReadyOutcome.Failed(message)) },
            )
        } catch (error: Exception) {
            done.complete(
                NaviReadyOutcome.Failed(error.message?.takeIf { it.isNotBlank() } ?: "导航引擎初始化失败"),
            )
        }

        while (true) {
            // 预算耗尽优先于晚到的完成结果：超预算统一 Timeout 收口。
            if (clock() >= deadline) return NaviReadyOutcome.Timeout
            // 回调可能先到；状态也可能被别的调用方推进，两条路都认。
            if (done.isCompleted) return done.await()
            when (state()) {
                NaviEngineState.READY -> return NaviReadyOutcome.Ready
                NaviEngineState.FAILED -> {
                    val message = failureMessage()?.takeIf { it.isNotBlank() } ?: "导航引擎初始化失败"
                    return NaviReadyOutcome.Failed(message)
                }
                else -> Unit
            }
            sleep(pollMs)
        }
    }

    companion object {
        /** 默认轮询间隔：足够小以获得及时反馈，又不至于把主线程打满。 */
        const val DEFAULT_POLL_MS: Long = 50L

        /** 单调时钟（与墙钟无关，系统改时间不会拉长或提前超时）。 */
        private val DEFAULT_MONOTONIC_CLOCK: () -> Long = { System.nanoTime() / 1_000_000L }
    }
}
