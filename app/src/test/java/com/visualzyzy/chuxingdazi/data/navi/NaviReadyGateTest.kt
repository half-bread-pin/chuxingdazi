package com.visualzyzy.chuxingdazi.data.navi

import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 引擎就绪等待：重复回调只完成一次、INITING 早退后靠状态轮询、超时明确返回。
 * 纯 JVM，不加载腾讯 SDK。
 */
class NaviReadyGateTest {

    @Test
    fun `已就绪时不触发初始化`() = runBlocking {
        var initCalls = 0
        val gate = NaviReadyGate(
            state = { NaviEngineState.READY },
            init = { _, _ -> initCalls++ },
            pollMs = 1,
        )

        assertTrue(gate.awaitReady(50) === NaviReadyOutcome.Ready)
        assertEquals(0, initCalls)
    }

    @Test
    fun `重复 onReady 回调只完成一次`() = runBlocking {
        val gate = NaviReadyGate(
            state = { NaviEngineState.NOT_INIT },
            init = { onReady, _ ->
                onReady()
                onReady()
            },
            pollMs = 1,
        )

        assertEquals(NaviReadyOutcome.Ready, gate.awaitReady(100))
    }

    @Test
    fun `INITING 早退不回调时靠状态轮询最终就绪`() = runBlocking {
        var state = NaviEngineState.INITING
        val gate = NaviReadyGate(
            state = { state },
            init = { _, _ -> /* 模拟 ensureInit 在 INITING 直接 return，不回调 */ },
            pollMs = 2,
        )

        launch {
            delay(10)
            state = NaviEngineState.READY
        }

        assertEquals(NaviReadyOutcome.Ready, gate.awaitReady(500))
    }

    @Test
    fun `超时返回 Timeout 而不是永久挂起`() = runBlocking {
        val gate = NaviReadyGate(
            state = { NaviEngineState.NOT_INIT },
            init = { _, _ -> },
            pollMs = 1,
            sleep = { delay(it) },
        )

        assertEquals(NaviReadyOutcome.Timeout, gate.awaitReady(20))
    }

    @Test
    fun `超时按注入时钟计算且只依赖该时钟`() = runBlocking {
        var now = 0L
        var sleeps = 0
        val gate = NaviReadyGate(
            state = { NaviEngineState.INITING },
            init = { _, _ -> },
            pollMs = 10,
            clock = { now },
            sleep = { sleeps++; now += it },
        )

        assertEquals(NaviReadyOutcome.Timeout, gate.awaitReady(25))
        assertEquals(3, sleeps)
        assertEquals(30L, now)
    }

    @Test
    fun `同步初始化耗时计入超时预算`() = runBlocking {
        var now = 0L
        var sleeps = 0
        val gate = NaviReadyGate(
            state = { NaviEngineState.INITING },
            init = { _, _ -> now += 200 },
            pollMs = 10,
            clock = { now },
            sleep = { sleeps++; now += it },
        )

        assertEquals(NaviReadyOutcome.Timeout, gate.awaitReady(50))
        assertEquals("init 已耗尽预算，不再额外轮询等待", 0, sleeps)
    }

    @Test
    fun `同步初始化后只等待剩余预算`() = runBlocking {
        var now = 0L
        var sleeps = 0
        val gate = NaviReadyGate(
            state = { NaviEngineState.INITING },
            init = { _, _ -> now += 30 },
            pollMs = 10,
            clock = { now },
            sleep = { sleeps++; now += it },
        )

        assertEquals(NaviReadyOutcome.Timeout, gate.awaitReady(50))
        assertEquals(2, sleeps)
        assertEquals(50L, now)
    }

    @Test
    fun `初始化失败走 onFail`() = runBlocking {
        val gate = NaviReadyGate(
            state = { NaviEngineState.NOT_INIT },
            init = { _, onFail -> onFail("no key") },
            pollMs = 1,
        )

        val outcome = gate.awaitReady(100)
        assertTrue(outcome is NaviReadyOutcome.Failed)
        assertEquals("no key", (outcome as NaviReadyOutcome.Failed).message)
    }

    @Test
    fun `超预算后才回调 onReady 返回 Timeout`() = runBlocking {
        var now = 0L
        val gate = NaviReadyGate(
            state = { NaviEngineState.INITING },
            init = { onReady, _ ->
                now += 200
                onReady()
            },
            pollMs = 10,
            clock = { now },
            sleep = { sleeps -> now += sleeps },
        )

        assertEquals(NaviReadyOutcome.Timeout, gate.awaitReady(50))
    }

    @Test
    fun `超预算后才回调 onFail 返回 Timeout`() = runBlocking {
        var now = 0L
        val gate = NaviReadyGate(
            state = { NaviEngineState.INITING },
            init = { _, onFail ->
                now += 200
                onFail("boom")
            },
            pollMs = 10,
            clock = { now },
            sleep = { sleeps -> now += sleeps },
        )

        assertEquals(NaviReadyOutcome.Timeout, gate.awaitReady(50))
    }

    @Test
    fun `状态已 FAILED 时给出失败原因`() = runBlocking {
        val gate = NaviReadyGate(
            state = { NaviEngineState.FAILED },
            failureMessage = { "initFailed=boom" },
            init = { _, _ -> },
            pollMs = 1,
        )

        val outcome = gate.awaitReady(50)
        assertTrue(outcome is NaviReadyOutcome.Failed)
        assertEquals("initFailed=boom", (outcome as NaviReadyOutcome.Failed).message)
        assertFalse(outcome is NaviReadyOutcome.Ready)
    }
}
