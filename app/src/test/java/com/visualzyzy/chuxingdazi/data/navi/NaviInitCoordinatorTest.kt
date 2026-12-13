package com.visualzyzy.chuxingdazi.data.navi

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 初始化协调器：专用后台单线程执行初始化、调用方立即返回、并发等待者完成后收到一次回调、
 * 单个回调异常隔离、状态与外部发布同临界区、失败可重试、异常收敛为失败结果。
 */
class NaviInitCoordinatorTest {

    private fun newExecutor() = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "test-navi-init").apply { isDaemon = true }
    }

    @Test
    fun `并发调用只执行一次初始化且等待者不阻塞`() {
        val initCalls = AtomicInteger()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val readyCallbacks = CountDownLatch(2)
        val initThreads = CopyOnWriteArrayList<Thread>()
        val deliverThreads = CopyOnWriteArrayList<Thread>()
        val executor = newExecutor()
        try {
            val coordinator = NaviInitCoordinator<String>(
                init = {
                    initThreads.add(Thread.currentThread())
                    initCalls.incrementAndGet()
                    entered.countDown()
                    release.await(5, TimeUnit.SECONDS)
                    NaviInitOutcome.Success("initSuccess")
                },
                deliver = { block ->
                    deliverThreads.add(Thread.currentThread())
                    block()
                },
                executor = executor,
            )

            val callerThread = Thread.currentThread()
            coordinator.ensureInit("ctx", onReady = { readyCallbacks.countDown() })
            assertTrue("初始化应已进入后台线程", entered.await(2, TimeUnit.SECONDS))
            assertEquals("初始化未完成前不应触发就绪回调", 2L, readyCallbacks.count)

            // 第二个调用方：初始化进行中立即返回，不等待 init 完成（不被初始化阻塞）
            val waiterReturned = CountDownLatch(1)
            val waiterThread = Thread {
                coordinator.ensureInit("ctx", onReady = { readyCallbacks.countDown() })
                waiterReturned.countDown()
            }.apply { start() }
            assertTrue("INITING 期间其它调用方应立即返回", waiterReturned.await(2, TimeUnit.SECONDS))
            assertEquals("初始化未完成前不应触发就绪回调", 2L, readyCallbacks.count)

            release.countDown()
            waiterThread.join(5_000)
            assertTrue("两个等待者都应收到一次就绪回调", readyCallbacks.await(2, TimeUnit.SECONDS))
            assertEquals(1, initCalls.get())
            assertEquals(1, initThreads.size)
            assertNotSame("初始化必须在专用执行器线程执行", callerThread, initThreads.single())
            assertNotSame("初始化必须在专用执行器线程执行", waiterThread, initThreads.single())
            assertEquals(2, deliverThreads.size)
            assertEquals(NaviInitState.READY, coordinator.currentState)
            assertEquals("initSuccess", coordinator.currentMessage)

            // 已就绪后的调用直接回调，不再触发初始化
            val afterReady = AtomicInteger()
            coordinator.ensureInit("ctx", onReady = { afterReady.incrementAndGet() })
            assertEquals(1, afterReady.get())
            assertEquals(1, initCalls.get())
        } finally {
            release.countDown()
            executor.shutdownNow()
        }
    }

    @Test
    fun `初始化失败通知等待者且后续调用可重试成功`() {
        val attempts = AtomicInteger()
        val failures = CopyOnWriteArrayList<String>()
        val failed = CountDownLatch(1)
        val ready = CountDownLatch(1)
        val executor = newExecutor()
        try {
            val coordinator = NaviInitCoordinator<String>(
                init = {
                    if (attempts.incrementAndGet() == 1) {
                        NaviInitOutcome.Failure("initFailed=boom", "导航引擎初始化失败(boom)")
                    } else {
                        NaviInitOutcome.Success("initSuccess")
                    }
                },
                executor = executor,
            )

            coordinator.ensureInit("ctx", onFail = {
                failures.add(it)
                failed.countDown()
            })
            assertTrue(failed.await(2, TimeUnit.SECONDS))
            assertEquals(listOf("导航引擎初始化失败(boom)"), failures)
            assertEquals(NaviInitState.FAILED, coordinator.currentState)
            assertEquals("initFailed=boom", coordinator.currentMessage)

            coordinator.ensureInit("ctx", onReady = { ready.countDown() })
            assertTrue(ready.await(2, TimeUnit.SECONDS))
            assertEquals(2, attempts.get())
            assertEquals(NaviInitState.READY, coordinator.currentState)
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun `初始化抛出异常收敛为失败结果不向外抛`() {
        val failures = CopyOnWriteArrayList<String>()
        val failed = CountDownLatch(1)
        val executor = newExecutor()
        try {
            val coordinator = NaviInitCoordinator<String>(
                init = { throw IllegalStateException("native failed") },
                executor = executor,
            )

            coordinator.ensureInit("ctx", onFail = {
                failures.add(it)
                failed.countDown()
            })
            assertTrue(failed.await(2, TimeUnit.SECONDS))

            assertEquals(1, failures.size)
            assertTrue(failures.single().contains("native failed"))
            assertEquals(NaviInitState.FAILED, coordinator.currentState)
            assertEquals("initFailed=native failed", coordinator.currentMessage)
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun `第一个就绪回调抛异常不影响后续等待者与状态`() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val firstCalled = CountDownLatch(1)
        val secondReady = CountDownLatch(1)
        val executor = newExecutor()
        try {
            val coordinator = NaviInitCoordinator<String>(
                init = {
                    entered.countDown()
                    release.await(5, TimeUnit.SECONDS)
                    NaviInitOutcome.Success("initSuccess")
                },
                executor = executor,
            )

            coordinator.ensureInit("ctx", onReady = {
                firstCalled.countDown()
                throw IllegalStateException("first callback failed")
            })
            coordinator.ensureInit("ctx", onReady = { secondReady.countDown() })
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            release.countDown()

            assertTrue("第一个等待者回调应被调用", firstCalled.await(2, TimeUnit.SECONDS))
            assertTrue("首个回调异常不得中止后续通知", secondReady.await(2, TimeUnit.SECONDS))
            assertEquals(NaviInitState.READY, coordinator.currentState)
            assertEquals("initSuccess", coordinator.currentMessage)
        } finally {
            release.countDown()
            executor.shutdownNow()
        }
    }

    @Test
    fun `初始化超时通知全部等待者且旧尝试卡住时重试仍能执行`() {
        val firstEntered = CountDownLatch(1)
        val releaseFirst = CountDownLatch(1)
        val firstReturned = AtomicBoolean(false)
        val attempts = AtomicInteger()
        val failures = CopyOnWriteArrayList<String>()
        val failed = CountDownLatch(2)
        val ready = CountDownLatch(1)
        try {
            val coordinator = NaviInitCoordinator<String>(
                init = {
                    if (attempts.incrementAndGet() == 1) {
                        firstEntered.countDown()
                        awaitUninterruptibly(releaseFirst)
                        firstReturned.set(true)
                        NaviInitOutcome.Failure("late", "late")
                    } else {
                        NaviInitOutcome.Success("initSuccess")
                    }
                },
                timeoutMs = 200L,
            )

            coordinator.ensureInit("ctx", onFail = {
                failures.add(it)
                failed.countDown()
            })
            coordinator.ensureInit("ctx", onFail = {
                failures.add(it)
                failed.countDown()
            })
            assertTrue("初始化应已进入后台线程", firstEntered.await(2, TimeUnit.SECONDS))
            assertTrue("超时应通知全部等待者", failed.await(2, TimeUnit.SECONDS))
            assertEquals(2, failures.size)
            assertTrue(failures.all { it.contains("超时") })
            assertEquals(NaviInitState.FAILED, coordinator.currentState)
            assertFalse("首次尝试不可中断，超时后仍应卡住", firstReturned.get())

            // 首个尝试仍卡在 releaseFirst，重试必须由新线程真正执行而不是排在其后。
            coordinator.ensureInit("ctx", onReady = { ready.countDown() })
            assertTrue("旧尝试未返回时重试也应真正执行", ready.await(2, TimeUnit.SECONDS))
            assertEquals(2, attempts.get())
            assertEquals(NaviInitState.READY, coordinator.currentState)
            assertEquals("initSuccess", coordinator.currentMessage)
            assertFalse("重试成功时旧尝试仍未返回", firstReturned.get())
        } finally {
            releaseFirst.countDown()
        }
    }

    @Test
    fun `超时后晚到的初始化结果不覆盖已发布的失败态`() {
        val firstEntered = CountDownLatch(1)
        val releaseFirst = CountDownLatch(1)
        val attempts = AtomicInteger()
        val failed = CountDownLatch(1)
        val executor = newExecutor()
        try {
            val coordinator = NaviInitCoordinator<String>(
                init = {
                    if (attempts.incrementAndGet() == 1) {
                        firstEntered.countDown()
                        releaseFirst.await(5, TimeUnit.SECONDS)
                        NaviInitOutcome.Success("late")
                    } else {
                        NaviInitOutcome.Success("initSuccess")
                    }
                },
                executor = executor,
                timeoutMs = 150L,
            )

            coordinator.ensureInit("ctx", onFail = { failed.countDown() })
            assertTrue(firstEntered.await(2, TimeUnit.SECONDS))
            assertTrue("超时应通知等待者失败", failed.await(2, TimeUnit.SECONDS))
            assertEquals(NaviInitState.FAILED, coordinator.currentState)

            releaseFirst.countDown()
            // 同一单线程队列上的屏障任务完成后，被放弃尝试的 completeInit 已执行。
            executor.submit {}.get(5, TimeUnit.SECONDS)
            assertEquals("被放弃尝试的晚到结果不得覆盖失败态", NaviInitState.FAILED, coordinator.currentState)
            assertEquals("initTimeout=150ms", coordinator.currentMessage)

            val ready = CountDownLatch(1)
            coordinator.ensureInit("ctx", onReady = { ready.countDown() })
            assertTrue(ready.await(2, TimeUnit.SECONDS))
            assertEquals(2, attempts.get())
            assertEquals(NaviInitState.READY, coordinator.currentState)
        } finally {
            releaseFirst.countDown()
            executor.shutdownNow()
        }
    }

    @Test
    fun `并发尝试达到上限时被拒绝并按失败收口且槽位释放后可重试`() {
        val attempts = AtomicInteger()
        val failures = CopyOnWriteArrayList<String>()
        val entered = Array(NaviInitCoordinator.MAX_CONCURRENT_ATTEMPTS) { CountDownLatch(1) }
        val release = CountDownLatch(1)
        val ready = CountDownLatch(1)
        val coordinator = NaviInitCoordinator<String>(
            init = {
                val attempt = attempts.incrementAndGet()
                if (attempt <= NaviInitCoordinator.MAX_CONCURRENT_ATTEMPTS) {
                    entered[attempt - 1].countDown()
                    awaitUninterruptibly(release)
                    NaviInitOutcome.Success("late")
                } else {
                    NaviInitOutcome.Success("retrySuccess")
                }
            },
            timeoutMs = 200L,
        )
        try {
            repeat(NaviInitCoordinator.MAX_CONCURRENT_ATTEMPTS) { index ->
                val failed = CountDownLatch(1)
                coordinator.ensureInit("ctx", onFail = {
                    failures.add(it)
                    failed.countDown()
                })
                assertTrue("第 ${index + 1} 次尝试应进入后台线程", entered[index].await(2, TimeUnit.SECONDS))
                assertTrue("第 ${index + 1} 次尝试应超时通知等待者", failed.await(2, TimeUnit.SECONDS))
                assertEquals(NaviInitState.FAILED, coordinator.currentState)
            }
            assertEquals(NaviInitCoordinator.MAX_CONCURRENT_ATTEMPTS, attempts.get())

            // 在途尝试已达上限（旧尝试不可中断仍占着执行器槽位）：新尝试应被拒绝并按失败收口。
            val rejected = CountDownLatch(1)
            coordinator.ensureInit("ctx", onFail = {
                failures.add(it)
                rejected.countDown()
            })
            assertTrue("被拒绝的尝试也应通知等待者失败", rejected.await(2, TimeUnit.SECONDS))
            assertEquals(NaviInitState.FAILED, coordinator.currentState)
            assertTrue(
                "失败消息应包含执行器拒绝原因: ${coordinator.currentMessage}",
                coordinator.currentMessage.orEmpty().contains("initFailed="),
            )
            assertEquals(NaviInitCoordinator.MAX_CONCURRENT_ATTEMPTS + 1, failures.size)

            // 释放卡住的旧尝试后，槽位恢复，重试可成功。
            release.countDown()
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
            while (ready.count > 0 && System.nanoTime() < deadline) {
                coordinator.ensureInit("ctx", onReady = { ready.countDown() })
                if (ready.count > 0) Thread.sleep(10)
            }
            assertTrue("槽位释放后重试应成功", ready.await(1, TimeUnit.SECONDS))
            assertEquals(NaviInitState.READY, coordinator.currentState)
            assertEquals("retrySuccess", coordinator.currentMessage)
        } finally {
            release.countDown()
        }
    }

    @Test
    fun `超时取消当前尝试使可中断的初始化尽快退出`() {
        val attempts = AtomicInteger()
        val entered = CountDownLatch(1)
        val interrupted = CountDownLatch(1)
        val failed = CountDownLatch(1)
        val ready = CountDownLatch(1)
        val executor = newExecutor()
        try {
            val coordinator = NaviInitCoordinator<String>(
                init = {
                    if (attempts.incrementAndGet() == 1) {
                        entered.countDown()
                        try {
                            Thread.sleep(10_000)
                        } catch (error: InterruptedException) {
                            interrupted.countDown()
                            throw error
                        }
                        NaviInitOutcome.Success("late")
                    } else {
                        NaviInitOutcome.Success("initSuccess")
                    }
                },
                executor = executor,
                timeoutMs = 150L,
            )

            coordinator.ensureInit("ctx", onFail = { failed.countDown() })
            assertTrue("初始化应已进入后台线程", entered.await(2, TimeUnit.SECONDS))
            assertTrue("超时应通知等待者失败", failed.await(2, TimeUnit.SECONDS))
            assertTrue("超时应取消当前尝试", interrupted.await(2, TimeUnit.SECONDS))
            assertEquals(NaviInitState.FAILED, coordinator.currentState)

            // 单线程执行器已被取消释放，新尝试可立即执行成功。
            coordinator.ensureInit("ctx", onReady = { ready.countDown() })
            assertTrue("取消旧尝试后重试应成功", ready.await(2, TimeUnit.SECONDS))
            assertEquals(2, attempts.get())
            assertEquals(NaviInitState.READY, coordinator.currentState)
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun `状态同步与外部发布在同一临界区完成`() {
        val publishedReady = CountDownLatch(1)
        val releasePublish = CountDownLatch(1)
        val callbackDuringPublish = CountDownLatch(1)
        val callerDone = CountDownLatch(1)
        val executor = newExecutor()
        try {
            val coordinator = NaviInitCoordinator<String>(
                init = { NaviInitOutcome.Success("ok") },
                onStateChanged = { state, _ ->
                    if (state == NaviInitState.READY) {
                        publishedReady.countDown()
                        releasePublish.await(5, TimeUnit.SECONDS)
                    }
                },
                executor = executor,
            )

            coordinator.ensureInit("ctx")
            assertTrue(publishedReady.await(2, TimeUnit.SECONDS))

            // 外部发布回调阻塞期间，另一调用方不得读到 READY 并提前拿到就绪回调
            val lateCaller = Thread {
                coordinator.ensureInit("ctx", onReady = { callbackDuringPublish.countDown() })
                callerDone.countDown()
            }.apply { start() }
            assertFalse(
                "状态发布回调完成前不应对外可见 READY",
                callbackDuringPublish.await(150, TimeUnit.MILLISECONDS),
            )

            releasePublish.countDown()
            assertTrue(callbackDuringPublish.await(2, TimeUnit.SECONDS))
            assertTrue(callerDone.await(2, TimeUnit.SECONDS))
            lateCaller.join(5_000)
            assertEquals(NaviInitState.READY, coordinator.currentState)
        } finally {
            releasePublish.countDown()
            executor.shutdownNow()
        }
    }

    /** 模拟不可中断的 native 初始化：忽略中断并继续等待。 */
    private fun awaitUninterruptibly(latch: CountDownLatch) {
        while (true) {
            try {
                latch.await()
                return
            } catch (_: InterruptedException) {
                // 继续等待，直到测试释放。
            }
        }
    }
}
