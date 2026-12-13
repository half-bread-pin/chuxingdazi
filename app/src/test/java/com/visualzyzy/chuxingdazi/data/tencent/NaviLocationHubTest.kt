package com.visualzyzy.chuxingdazi.data.tencent

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 定位订阅/引擎启停协调器：
 * - 慢初始化在锁外串行执行，并发订阅/注销立即返回不被阻塞；
 * - 启动期间订阅清零则启动完成后立即停止；
 * - 启动失败后下次订阅可重试；分发先取订阅快照且回调异常隔离。
 */
class NaviLocationHubTest {

    private fun newExecutor() = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "test-navi-location").apply { isDaemon = true }
    }

    private fun awaitBarrier(executor: ExecutorService) {
        executor.submit {}.get(5, TimeUnit.SECONDS)
    }

    @Test
    fun `订阅注销不被慢初始化阻塞且分发与停止正确`() {
        val startEntered = CountDownLatch(1)
        val releaseStart = CountDownLatch(1)
        val startCount = AtomicInteger()
        val stopCount = AtomicInteger()
        val executor = newExecutor()
        try {
            val hub = NaviLocationHub<String>(
                executor = executor,
                startEngine = { _, emit ->
                    startCount.incrementAndGet()
                    startEntered.countDown()
                    releaseStart.await(5, TimeUnit.SECONDS)
                    emit("loc")
                    true
                },
                stopEngine = { stopCount.incrementAndGet() },
            )
            val received1 = CopyOnWriteArrayList<String>()
            val received2 = CopyOnWriteArrayList<String>()
            val unsub1 = hub.addObserver(1000) { received1 += it }
            assertTrue(startEntered.await(2, TimeUnit.SECONDS))

            val added = CountDownLatch(1)
            val unsub2 = AtomicReference<(() -> Unit)?>()
            val adder = Thread {
                unsub2.set(hub.addObserver(2000) { received2 += it })
                added.countDown()
            }.apply { start() }
            assertTrue("并发订阅不应被引擎初始化阻塞", added.await(1, TimeUnit.SECONDS))

            val removed = CountDownLatch(1)
            val remover = Thread {
                unsub1()
                removed.countDown()
            }.apply { start() }
            assertTrue("并发注销不应被引擎初始化阻塞", removed.await(1, TimeUnit.SECONDS))

            releaseStart.countDown()
            adder.join(5_000)
            remover.join(5_000)
            awaitBarrier(executor)

            assertEquals(1, startCount.get())
            assertTrue("已注销的订阅者不再收到回调", received1.isEmpty())
            assertEquals(listOf("loc"), received2)

            // 已启动期间新增/减少但未清零：不重复启动、不停止
            val unsub3 = hub.addObserver(3000) { }
            awaitBarrier(executor)
            assertEquals(1, startCount.get())
            unsub3()
            awaitBarrier(executor)
            assertEquals(0, stopCount.get())

            val second = unsub2.get()!!
            second()
            awaitBarrier(executor)
            assertEquals("订阅清零停止引擎一次", 1, stopCount.get())
            second()
            awaitBarrier(executor)
            assertEquals(1, stopCount.get())
        } finally {
            releaseStart.countDown()
            executor.shutdownNow()
        }
    }

    @Test
    fun `启动期间订阅清零则启动完成后立即停止不残留`() {
        val startEntered = CountDownLatch(1)
        val releaseStart = CountDownLatch(1)
        val startCount = AtomicInteger()
        val stopCount = AtomicInteger()
        val executor = newExecutor()
        try {
            val hub = NaviLocationHub<String>(
                executor = executor,
                startEngine = { _, _ ->
                    startCount.incrementAndGet()
                    startEntered.countDown()
                    releaseStart.await(5, TimeUnit.SECONDS)
                    true
                },
                stopEngine = { stopCount.incrementAndGet() },
            )
            val unsub = hub.addObserver(1000) { }
            assertTrue(startEntered.await(2, TimeUnit.SECONDS))

            val removed = CountDownLatch(1)
            val remover = Thread {
                unsub()
                removed.countDown()
            }.apply { start() }
            assertTrue("启动阻塞期间注销应立即返回", removed.await(1, TimeUnit.SECONDS))
            remover.join(5_000)

            releaseStart.countDown()
            awaitBarrier(executor)
            assertEquals(1, startCount.get())
            assertEquals("启动完成后发现无订阅者应立即停止", 1, stopCount.get())
        } finally {
            releaseStart.countDown()
            executor.shutdownNow()
        }
    }

    @Test
    fun `启动失败后下次订阅可重试且分发回调异常隔离`() {
        val attempts = AtomicInteger()
        val received = CopyOnWriteArrayList<String>()
        val executor = newExecutor()
        try {
            val hub = NaviLocationHub<String>(
                executor = executor,
                startEngine = { _, emit ->
                    if (attempts.incrementAndGet() == 1) {
                        false
                    } else {
                        emit("ok")
                        true
                    }
                },
                stopEngine = {},
            )
            val unsub1 = hub.addObserver(1000) { received += it }
            awaitBarrier(executor)
            assertEquals(1, attempts.get())
            assertTrue(received.isEmpty())

            val unsub2 = hub.addObserver(2000) { throw IllegalStateException("bad subscriber") }
            awaitBarrier(executor)
            assertEquals(2, attempts.get())
            assertEquals(listOf("ok"), received)

            unsub1()
            unsub2()
            awaitBarrier(executor)
        } finally {
            executor.shutdownNow()
        }
    }
}
