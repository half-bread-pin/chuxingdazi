package com.visualzyzy.chuxingdazi.data.appfunctions.route

import java.net.InetAddress
import java.net.Socket
import java.net.SocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 阶段网络预算与可取消探测：
 * - 网络等待计入阶段总超时并扣减剩余预算；
 * - 探测成功结果在缓存窗口内共享给后续阶段；
 * - 阻塞 DNS/connect 不拖住协程超时与外部取消。
 */
class NavigationGatewaysBudgetTest {

    private class FakeClock {
        var now = 0L

        fun read(): Long = now
    }

    @Test
    fun `网络等待计入阶段总预算并返回扣减后的剩余预算`() = runBlocking {
        val clock = FakeClock()
        var waited: Long? = null
        val budget = NetworkReadinessBudget(
            waitUsable = { timeoutMs ->
                waited = timeoutMs
                clock.now += 600
                true
            },
            clock = clock::read,
            cacheMs = 10_000,
            maxWaitMs = 2_500,
        )

        val remaining = budget.ensureWithin(5_000)

        assertEquals("等待上限取阶段预算与单次上限的较小值", 2_500L, waited ?: -1L)
        assertEquals(4_400L, remaining)
    }

    @Test
    fun `探测成功后缓存窗口内后续阶段不再重复探测`() = runBlocking {
        val clock = FakeClock()
        var calls = 0
        val budget = NetworkReadinessBudget(
            waitUsable = { clock.now += 100; calls++; true },
            clock = clock::read,
            cacheMs = 10_000,
            maxWaitMs = 2_500,
        )

        assertEquals(900L, budget.ensureWithin(1_000))
        assertEquals(1, calls)

        // 缓存窗口内：不再等待、不扣减预算
        clock.now += 5_000
        assertEquals(2_000L, budget.ensureWithin(2_000))
        assertEquals(1, calls)

        // 超过缓存窗口：重新探测并扣减耗时
        clock.now += 10_001
        assertEquals(1_400L, budget.ensureWithin(1_500))
        assertEquals(2, calls)
    }

    @Test
    fun `等待失败不缓存且预算不足时只等剩余预算`() = runBlocking {
        val clock = FakeClock()
        var calls = 0
        var lastWait = 0L
        val budget = NetworkReadinessBudget(
            waitUsable = { timeoutMs ->
                calls++
                lastWait = timeoutMs
                clock.now += timeoutMs
                false
            },
            clock = clock::read,
            cacheMs = 10_000,
            maxWaitMs = 2_500,
        )

        assertEquals(1_000L, budget.ensureWithin(3_500))
        assertEquals(2_500L, lastWait)
        assertEquals(1, calls)

        // 失败不缓存：下一阶段仍会尝试，但只等剩余预算
        assertEquals(0L, budget.ensureWithin(1_000))
        assertEquals(1_000L, lastWait)
        assertEquals(2, calls)
    }

    @Test
    fun `预算为零时不触发网络等待并返回零`() = runBlocking {
        var calls = 0
        val budget = NetworkReadinessBudget(
            waitUsable = { calls++; true },
            clock = { 42L },
            cacheMs = 10_000,
            maxWaitMs = 2_500,
        )

        assertEquals(0L, budget.ensureWithin(0L))
        assertEquals(0, calls)
    }

    @Test
    fun `网络等待取消原样传播且不缓存`() = runBlocking {
        var calls = 0
        val budget = NetworkReadinessBudget(
            waitUsable = {
                calls++
                if (calls == 1) throw CancellationException("cancelled")
                true
            },
            clock = { 0L },
            cacheMs = 10_000,
            maxWaitMs = 2_500,
        )

        val result = runCatching { budget.ensureWithin(1_000) }
        assertTrue(result.exceptionOrNull() is CancellationException)

        assertEquals(1_000L, budget.ensureWithin(1_000))
        assertEquals(2, calls)
    }

    @Test
    fun `解析结果为空时探测返回失败而不等待`() = runBlocking {
        var now = 0L
        val probe = TcpNetworkIoProbe(
            host = "unused.invalid",
            port = 443,
            clock = { now },
            resolve = { emptyArray<InetAddress>() },
        )

        val result = probe.probe(200)

        assertTrue(result is NetworkIoProbeResult.Failed)
        assertEquals("no address resolved", (result as NetworkIoProbeResult.Failed).reason)
    }

    @Test
    fun `阻塞DNS超过预算时probe按时返回失败`() = runBlocking {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val probe = TcpNetworkIoProbe(
            host = "blocked.invalid",
            port = 443,
            clock = { System.nanoTime() / 1_000_000L },
            resolve = {
                entered.countDown()
                release.await(5, TimeUnit.SECONDS)
                emptyArray<InetAddress>()
            },
        )

        val startedAt = System.nanoTime()
        val result = probe.probe(60)
        val elapsedMs = (System.nanoTime() - startedAt) / 1_000_000L

        assertTrue(result is NetworkIoProbeResult.Failed)
        assertTrue("探测应按预算快速返回，实际 ${elapsedMs}ms", elapsedMs < 1_000L)
        assertTrue(entered.await(1, TimeUnit.SECONDS))
        release.countDown()
    }

    @Test
    fun `外部取消时probe快速向上传播取消`() = runBlocking {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val probe = TcpNetworkIoProbe(
            host = "blocked.invalid",
            port = 443,
            clock = { System.nanoTime() / 1_000_000L },
            resolve = {
                entered.countDown()
                release.await(5, TimeUnit.SECONDS)
                emptyArray<InetAddress>()
            },
        )

        val deferred = async(Dispatchers.Default) { probe.probe(10_000) }
        assertTrue("应已进入阻塞解析", entered.await(2, TimeUnit.SECONDS))
        val cancelAt = System.nanoTime()
        deferred.cancel()
        val result = runCatching { deferred.await() }
        val elapsedMs = (System.nanoTime() - cancelAt) / 1_000_000L

        assertTrue(result.exceptionOrNull() is CancellationException)
        assertTrue("取消应按传播延迟返回，实际 ${elapsedMs}ms", elapsedMs < 1_000L)
        release.countDown()
        // 让被中断的守护线程收尾
        delay(10)
    }

    @Test
    fun `DNS阻塞期间取消后DNS返回也不再创建socket`() = runBlocking {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val socketsCreated = AtomicInteger()
        val executor = newProbeExecutor(maxThreads = 1, queueCapacity = 1)
        try {
            val probe = TcpNetworkIoProbe(
                host = "blocked.invalid",
                port = 443,
                clock = { System.nanoTime() / 1_000_000L },
                resolve = {
                    entered.countDown()
                    var released = false
                    while (!released) {
                        try {
                            released = release.await(5, TimeUnit.SECONDS)
                        } catch (_: InterruptedException) {
                            // 模拟不受中断影响的阻塞 DNS，验证取消标记在 DNS 返回后被检查
                        }
                    }
                    arrayOf(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)))
                },
                executor = executor,
                openSocket = {
                    socketsCreated.incrementAndGet()
                    Socket()
                },
            )

            val deferred = async(Dispatchers.Default) { probe.probe(10_000) }
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            deferred.cancel()
            assertTrue(runCatching { deferred.await() }.exceptionOrNull() is CancellationException)
            release.countDown()

            // 等待阻塞任务真正退出：单线程执行器上的栅栏任务排在它之后
            executor.submit {}.get(2, TimeUnit.SECONDS)
            assertEquals("取消后 DNS 晚返回不得再创建 socket", 0, socketsCreated.get())
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun `socket创建前已取消时立即关闭且不connect`() = runBlocking {
        val socketOpened = CountDownLatch(1)
        val releaseOpen = CountDownLatch(1)
        val connectCalls = AtomicInteger()
        val closed = java.util.concurrent.atomic.AtomicBoolean(false)
        val socketsCreated = AtomicInteger()
        val executor = newProbeExecutor(maxThreads = 1, queueCapacity = 1)
        try {
            val probe = TcpNetworkIoProbe(
                host = "timeout.invalid",
                port = 443,
                clock = { System.nanoTime() / 1_000_000L },
                resolve = { arrayOf(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))) },
                executor = executor,
                openSocket = {
                    socketsCreated.incrementAndGet()
                    socketOpened.countDown()
                    var released = false
                    while (!released) {
                        try {
                            released = releaseOpen.await(5, TimeUnit.SECONDS)
                        } catch (_: InterruptedException) {
                        }
                    }
                    object : Socket() {
                        override fun connect(endpoint: SocketAddress?, timeout: Int) {
                            connectCalls.incrementAndGet()
                        }

                        override fun close() {
                            closed.set(true)
                            super.close()
                        }
                    }
                },
            )

            val result = withTimeout(2_000) { probe.probe(50) }
            assertTrue(result is NetworkIoProbeResult.Failed)
            assertTrue(socketOpened.await(1, TimeUnit.SECONDS))
            releaseOpen.countDown()
            // 等待阻塞任务退出，确认新创建的 socket 被关闭且没有发起 connect
            executor.submit {}.get(2, TimeUnit.SECONDS)
            assertEquals(1, socketsCreated.get())
            assertTrue("取消后新建 socket 应立即关闭", closed.get())
            assertEquals("已取消后不得再 connect", 0, connectCalls.get())
        } finally {
            releaseOpen.countDown()
            executor.shutdownNow()
        }
    }

    @Test
    fun `探测线程池有界且饱和时拒绝新探测而不无限建线程`(): Unit = runBlocking {
        assertTrue(SHARED_PROBE_EXECUTOR.maximumPoolSize <= PROBE_EXECUTOR_MAX_THREADS)
        assertTrue(SHARED_PROBE_EXECUTOR.queue.remainingCapacity() <= PROBE_EXECUTOR_MAX_QUEUED)

        val executor = newProbeExecutor(maxThreads = 1, queueCapacity = 1)
        val release = CountDownLatch(1)
        val firstEntered = CountDownLatch(1)
        val probeCalls = AtomicInteger()
        try {
            val probe = TcpNetworkIoProbe(
                host = "saturated.invalid",
                port = 443,
                clock = { System.nanoTime() / 1_000_000L },
                resolve = {
                    if (probeCalls.incrementAndGet() == 1) {
                        firstEntered.countDown()
                        release.await(5, TimeUnit.SECONDS)
                    }
                    emptyArray<InetAddress>()
                },
                executor = executor,
            )

            val running = async(Dispatchers.Default) { probe.probe(10_000) }
            assertTrue(firstEntered.await(2, TimeUnit.SECONDS))
            val queued = async(Dispatchers.Default) { probe.probe(10_000) }
            // 等待第二个任务进入有界等待队列（工作线程已被第一个阻塞占用）
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
            while (executor.queue.isEmpty() && System.nanoTime() < deadline) {
                delay(5)
            }
            assertFalse("第二个探测应进入等待队列", executor.queue.isEmpty())

            // 第三个探测：队列已满直接拒绝并快速返回失败，不新增线程
            val rejected = withTimeout(2_000) { probe.probe(10_000) }
            assertTrue(rejected is NetworkIoProbeResult.Failed)
            assertTrue("线程池不应随探测请求增长", executor.poolSize <= 1)

            release.countDown()
            withTimeout(3_000) { running.await() }
            withTimeout(3_000) { queued.await() }
        } finally {
            release.countDown()
            executor.shutdownNow()
        }
    }

    @Test
    fun `取消排队中的探测任务释放有界队列容量`(): Unit = runBlocking {
        val executor = newProbeExecutor(maxThreads = 1, queueCapacity = 1)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val resolveCalls = AtomicInteger()
        try {
            val probe = TcpNetworkIoProbe(
                host = "cancel.invalid",
                port = 443,
                clock = { System.nanoTime() / 1_000_000L },
                resolve = {
                    if (resolveCalls.incrementAndGet() == 1) {
                        entered.countDown()
                        release.await(5, TimeUnit.SECONDS)
                    }
                    emptyArray<InetAddress>()
                },
                executor = executor,
            )

            val running = async(Dispatchers.Default) { probe.probe(10_000) }
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            val queued = async(Dispatchers.Default) { probe.probe(10_000) }
            withTimeout(2_000) {
                while (executor.queue.isEmpty()) delay(5)
            }
            assertEquals("排队任务应占满唯一队列槽位", 0, executor.queue.remainingCapacity())

            queued.cancel()
            assertTrue(runCatching { queued.await() }.exceptionOrNull() is CancellationException)
            withTimeout(2_000) {
                while (!executor.queue.isEmpty()) delay(5)
            }

            // 取消任务已释放队列槽位：后续探测应能进入队列而不是被 AbortPolicy 拒绝
            val third = async(Dispatchers.Default) { probe.probe(10_000) }
            withTimeout(2_000) {
                while (executor.queue.isEmpty()) delay(5)
            }
            assertFalse("取消释放槽位后新探测应能排队而不是立即失败", third.isCompleted)

            release.countDown()
            withTimeout(3_000) { running.await() }
            withTimeout(3_000) { third.await() }
            assertEquals(2, resolveCalls.get())
        } finally {
            release.countDown()
            executor.shutdownNow()
        }
    }
}
