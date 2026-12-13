package com.visualzyzy.chuxingdazi.data.appfunctions.route

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 真实网络就绪门控：能力位 + 真实探测同时满足才放行；探测失败在总预算内重试；
 * 超时照旧放行返回 false；异常/取消失败语义不崩溃、取消不被吞。
 */
class UsableNetworkWaiterTest {

    private class FakeClock {
        var now = 0L

        fun read(): Long = now

        suspend fun sleep(ms: Long) {
            now += ms
        }
    }

    @Test
    fun `能力位就绪且探测成功时立即放行`() = runBlocking {
        val clock = FakeClock()
        val logs = mutableListOf<String>()
        var probeCalls = 0
        val waiter = UsableNetworkWaiter(
            hasInternetCapability = { true },
            probe = { _ ->
                probeCalls++
                NetworkIoProbeResult.Reachable(durationMs = 5L, addressCount = 2)
            },
            timeoutMs = 1_000L,
            pollMs = 10L,
            clock = clock::read,
            sleep = { clock.sleep(it) },
            log = { logs += it },
        )

        assertTrue(waiter.awaitUsable())
        assertEquals(1, probeCalls)
        assertEquals(0L, clock.now)
        assertEquals(1, logs.size)
        assertTrue(logs.single().contains("network ready after 0ms"))
        assertTrue(logs.single().contains("probe #1 ok"))
    }

    @Test
    fun `能力位未就绪时轮询等待且不触发探测`() = runBlocking {
        val clock = FakeClock()
        val logs = mutableListOf<String>()
        var capabilityChecks = 0
        var probeCalls = 0
        val waiter = UsableNetworkWaiter(
            hasInternetCapability = {
                capabilityChecks++
                capabilityChecks > 2
            },
            probe = { _ ->
                probeCalls++
                NetworkIoProbeResult.Reachable(durationMs = 1L, addressCount = 1)
            },
            timeoutMs = 1_000L,
            pollMs = 10L,
            clock = clock::read,
            sleep = { clock.sleep(it) },
            log = { logs += it },
        )

        assertTrue(waiter.awaitUsable())
        assertEquals(1, probeCalls)
        assertEquals(20L, clock.now)
        assertTrue(logs.single().contains("network ready after 20ms"))
    }

    @Test
    fun `探测失败在预算内重试直到成功`() = runBlocking {
        val clock = FakeClock()
        val logs = mutableListOf<String>()
        var probeCalls = 0
        val waiter = UsableNetworkWaiter(
            hasInternetCapability = { true },
            probe = { _ ->
                probeCalls++
                if (probeCalls < 3) {
                    NetworkIoProbeResult.Failed(durationMs = 3L, reason = "ConnectException: refused")
                } else {
                    NetworkIoProbeResult.Reachable(durationMs = 4L, addressCount = 2)
                }
            },
            timeoutMs = 1_000L,
            pollMs = 10L,
            clock = clock::read,
            sleep = { clock.sleep(it) },
            log = { logs += it },
        )

        assertTrue(waiter.awaitUsable())
        assertEquals(3, probeCalls)
        assertEquals(20L, clock.now)
        assertEquals(3, logs.size)
        assertTrue(logs[0].contains("probe attempt #1 failed"))
        assertTrue(logs[0].contains("ConnectException"))
        assertTrue(logs[1].contains("probe attempt #2 failed"))
        assertTrue(logs[2].contains("network ready after 20ms"))
        assertTrue(logs[2].contains("probe #3 ok"))
    }

    @Test
    fun `探测持续失败时在总预算后超时放行`() = runBlocking {
        val clock = FakeClock()
        val logs = mutableListOf<String>()
        var probeCalls = 0
        val waiter = UsableNetworkWaiter(
            hasInternetCapability = { true },
            probe = { _ ->
                probeCalls++
                NetworkIoProbeResult.Failed(durationMs = 2L, reason = "SocketTimeoutException")
            },
            timeoutMs = 100L,
            pollMs = 10L,
            clock = clock::read,
            sleep = { clock.sleep(it) },
            log = { logs += it },
        )

        assertFalse(waiter.awaitUsable())
        assertEquals(10, probeCalls)
        assertEquals(100L, clock.now)
        assertEquals("network wait timeout after 100ms, continue", logs.last())
        assertTrue(logs.take(10).all { it.contains("failed") })
    }

    @Test
    fun `能力位始终未就绪时超时且不探测`() = runBlocking {
        val clock = FakeClock()
        val logs = mutableListOf<String>()
        var probeCalls = 0
        val waiter = UsableNetworkWaiter(
            hasInternetCapability = { false },
            probe = { _ ->
                probeCalls++
                NetworkIoProbeResult.Reachable(durationMs = 1L, addressCount = 1)
            },
            timeoutMs = 50L,
            pollMs = 10L,
            clock = clock::read,
            sleep = { clock.sleep(it) },
            log = { logs += it },
        )

        assertFalse(waiter.awaitUsable())
        assertEquals(0, probeCalls)
        assertEquals(50L, clock.now)
        assertEquals(listOf("network wait timeout after 50ms, continue"), logs)
    }

    @Test
    fun `探测抛普通异常时收敛为失败并继续等待`() = runBlocking {
        val clock = FakeClock()
        val logs = mutableListOf<String>()
        var probeCalls = 0
        val waiter = UsableNetworkWaiter(
            hasInternetCapability = { true },
            probe = { _ ->
                probeCalls++
                throw IllegalStateException("boom")
            },
            timeoutMs = 40L,
            pollMs = 10L,
            clock = clock::read,
            sleep = { clock.sleep(it) },
            log = { logs += it },
        )

        assertFalse(waiter.awaitUsable())
        assertEquals(4, probeCalls)
        assertTrue(logs.any { it.contains("IllegalStateException") })
        assertEquals("network wait timeout after 40ms, continue", logs.last())
    }

    @Test
    fun `探测抛出取消时向上传播不吞掉`() = runBlocking {
        val clock = FakeClock()
        val waiter = UsableNetworkWaiter(
            hasInternetCapability = { true },
            probe = { throw CancellationException("cancelled") },
            timeoutMs = 100L,
            pollMs = 10L,
            clock = clock::read,
            sleep = { clock.sleep(it) },
            log = {},
        )

        val result = runCatching { waiter.awaitUsable() }
        assertTrue(result.exceptionOrNull() is CancellationException)
    }

    @Test
    fun `单次探测超时预算取总剩余与单次上限的较小值`() = runBlocking {
        val clock = FakeClock()
        val budgets = mutableListOf<Int>()
        val waiter = UsableNetworkWaiter(
            hasInternetCapability = { true },
            probe = { budget ->
                budgets += budget
                NetworkIoProbeResult.Failed(durationMs = 1L, reason = "refused")
            },
            timeoutMs = 100L,
            pollMs = 50L,
            probeTimeoutMs = 30,
            clock = clock::read,
            sleep = { clock.sleep(it) },
            log = {},
        )

        assertFalse(waiter.awaitUsable())
        assertEquals(listOf(30, 30), budgets)
        assertEquals(100L, clock.now)
    }
}
