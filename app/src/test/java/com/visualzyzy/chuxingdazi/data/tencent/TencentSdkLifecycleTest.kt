package com.visualzyzy.chuxingdazi.data.tencent

import com.visualzyzy.chuxingdazi.data.navi.NaviEngineState
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 腾讯 SDK 初始化生命周期与建图前 navicore 准备：
 * - 慢预载在锁外执行，并发调用不阻塞且只初始化一次；
 * - 建图前置条件要求 SDK 已初始化且 key 非空；
 * - 建图门禁只取决于 libnavicore 加载成功：navix 初始化仅异步触发预热，
 *   其状态（未初始化/进行中/失败/永不回调）都不阻塞也不影响建图结果。
 */
class TencentSdkLifecycleTest {

    @Test
    fun `预载在锁外执行且并发初始化只执行一次`() {
        val initCalls = AtomicInteger()
        val preloadCalls = AtomicInteger()
        val preloadEntered = CountDownLatch(1)
        val releasePreload = CountDownLatch(1)
        val locationKeys = CopyOnWriteArrayList<String?>()
        val lifecycle = TencentSdkLifecycle<String>(
            initializeMapSdk = { initCalls.incrementAndGet() },
            applyLocationKey = { locationKeys.add(it) },
            preloadNavigation = {
                preloadCalls.incrementAndGet()
                preloadEntered.countDown()
                releasePreload.await(5, TimeUnit.SECONDS)
            },
        )

        val first = Thread {
            lifecycle.ensureInitialized("ctx", "key1", preload = true)
        }.apply { start() }
        try {
            assertTrue(preloadEntered.await(2, TimeUnit.SECONDS))

            // 预载阻塞期间对象监视器已释放：其它线程可立即获取
            val lockAcquired = CountDownLatch(1)
            val locker = Thread {
                synchronized(lifecycle) { lockAcquired.countDown() }
            }.apply { start() }
            assertTrue("慢预载不得持有生命周期锁", lockAcquired.await(1, TimeUnit.SECONDS))
            locker.join(5_000)

            // 并发初始化快速返回且不重复初始化/预载
            val secondReturned = CountDownLatch(1)
            val second = Thread {
                lifecycle.ensureInitialized("ctx", "key2", preload = true)
                secondReturned.countDown()
            }.apply { start() }
            assertTrue("并发初始化不应被慢预载阻塞", secondReturned.await(1, TimeUnit.SECONDS))
            second.join(5_000)

            releasePreload.countDown()
            first.join(5_000)
            assertTrue(lifecycle.isInitialized)
            assertEquals("key1", lifecycle.currentKey)
            assertEquals(1, initCalls.get())
            assertEquals(1, preloadCalls.get())
            assertEquals(listOf("key1"), locationKeys)
        } finally {
            releasePreload.countDown()
            first.join(5_000)
        }
    }

    @Test
    fun `等待初始化超时抛错且初始化完成后其它调用者正常可用`() {
        val initCalls = AtomicInteger()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val lifecycle = TencentSdkLifecycle<String>(
            initializeMapSdk = {
                initCalls.incrementAndGet()
                entered.countDown()
                release.await(5, TimeUnit.SECONDS)
            },
            applyLocationKey = {},
            preloadNavigation = {},
            initWaitTimeoutMs = 100L,
        )
        val leader = Thread {
            lifecycle.ensureInitialized("ctx", "key1", preload = false)
        }.apply { start() }
        try {
            assertTrue(entered.await(2, TimeUnit.SECONDS))

            val startedAt = System.nanoTime()
            val error = runCatching {
                lifecycle.ensureInitialized("ctx", "key2", preload = false)
            }.exceptionOrNull()
            val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt)
            assertTrue("等待者超时必须抛 IllegalStateException: $error", error is IllegalStateException)
            assertTrue(
                "超时异常消息应说明原因: ${error?.message}",
                error?.message?.contains("超时") == true,
            )
            assertTrue("等待者不得永久阻塞: ${elapsedMs}ms", elapsedMs < 3_000)

            // 等待者超时不得破坏共享状态或触发第二次初始化
            assertFalse("等待者超时不得置 initialized", lifecycle.isInitialized)
            assertEquals("等待者超时不得启动第二次初始化", 1, initCalls.get())

            // 后台初始化随后完成：状态正常落地，后续调用者直接可用
            release.countDown()
            leader.join(5_000)
            assertTrue(lifecycle.isInitialized)
            assertEquals("key1", lifecycle.currentKey)

            val laterDone = CountDownLatch(1)
            val later = Thread {
                lifecycle.ensureInitialized("ctx", "key3", preload = false)
                laterDone.countDown()
            }.apply { start() }
            assertTrue("初始化完成后后续调用者应正常返回", laterDone.await(2, TimeUnit.SECONDS))
            later.join(5_000)
            assertEquals(1, initCalls.get())
        } finally {
            release.countDown()
            leader.join(5_000)
        }
    }

    @Test
    fun `初始化失败后等待者重试仍保持原语义`() {
        val initCalls = AtomicInteger()
        val entered = CountDownLatch(1)
        val releaseFailure = CountDownLatch(1)
        val lifecycle = TencentSdkLifecycle<String>(
            initializeMapSdk = {
                if (initCalls.incrementAndGet() == 1) {
                    entered.countDown()
                    releaseFailure.await(5, TimeUnit.SECONDS)
                    throw IllegalStateException("init failed")
                }
            },
            applyLocationKey = {},
            preloadNavigation = {},
            initWaitTimeoutMs = 2_000L,
        )
        val leaderError = AtomicReference<Throwable?>()
        val leader = Thread {
            try {
                lifecycle.ensureInitialized("ctx", "key1", preload = false)
            } catch (error: Throwable) {
                leaderError.set(error)
            }
        }.apply { start() }
        try {
            assertTrue(entered.await(2, TimeUnit.SECONDS))

            val waiterDone = CountDownLatch(1)
            val waiterError = AtomicReference<Throwable?>()
            val waiter = Thread {
                try {
                    lifecycle.ensureInitialized("ctx", "key1", preload = false)
                } catch (error: Throwable) {
                    waiterError.set(error)
                } finally {
                    waiterDone.countDown()
                }
            }.apply { start() }
            assertFalse("等待者应等待首轮初始化结束", waiterDone.await(100, TimeUnit.MILLISECONDS))

            releaseFailure.countDown()
            leader.join(5_000)
            waiter.join(5_000)
            assertTrue(waiterDone.await(2, TimeUnit.SECONDS))

            // 初始化线程的异常原样上抛，不被吞掉
            assertTrue(leaderError.get() is IllegalStateException)
            assertEquals("init failed", leaderError.get()?.message)
            // 等待者唤醒后接管重试并成功，不因首轮失败而误报超时
            assertNull("重试成功不应抛错: ${waiterError.get()}", waiterError.get())
            assertEquals(2, initCalls.get())
            assertTrue(lifecycle.isInitialized)
            assertEquals("key1", lifecycle.currentKey)
        } finally {
            releaseFailure.countDown()
            leader.join(5_000)
        }
    }

    @Test
    fun `地图SDK初始化在锁外执行且并发只执行一次`() {
        val initCalls = AtomicInteger()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val lifecycle = TencentSdkLifecycle<String>(
            initializeMapSdk = {
                initCalls.incrementAndGet()
                entered.countDown()
                release.await(5, TimeUnit.SECONDS)
            },
            applyLocationKey = {},
            preloadNavigation = {},
        )
        val first = Thread {
            lifecycle.ensureInitialized("ctx", "key1", preload = false)
        }.apply { start() }
        try {
            assertTrue(entered.await(2, TimeUnit.SECONDS))

            val lockAcquired = CountDownLatch(1)
            val locker = Thread {
                synchronized(lifecycle) { lockAcquired.countDown() }
            }.apply { start() }
            assertTrue("地图 SDK 初始化不得持有生命周期锁", lockAcquired.await(1, TimeUnit.SECONDS))
            locker.join(5_000)

            val secondReturned = CountDownLatch(1)
            val second = Thread {
                lifecycle.ensureInitialized("ctx", "key2", preload = false)
                secondReturned.countDown()
            }.apply { start() }
            assertFalse(
                "并发初始化应等待首轮完成而不重复执行",
                secondReturned.await(100, TimeUnit.MILLISECONDS),
            )

            release.countDown()
            first.join(5_000)
            second.join(5_000)
            assertTrue(secondReturned.await(2, TimeUnit.SECONDS))
            assertEquals(1, initCalls.get())
            assertTrue(lifecycle.isInitialized)
            assertEquals("key1", lifecycle.currentKey)
        } finally {
            release.countDown()
            first.join(5_000)
        }
    }

    @Test
    fun `非阻塞调用在慢初始化期间立即返回且不破坏初始化完成路径`() {
        val initCalls = AtomicInteger()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val lifecycle = TencentSdkLifecycle<String>(
            initializeMapSdk = {
                initCalls.incrementAndGet()
                entered.countDown()
                release.await(5, TimeUnit.SECONDS)
            },
            applyLocationKey = {},
            preloadNavigation = {},
            initWaitTimeoutMs = 5_000L,
        )
        val leader = Thread {
            lifecycle.ensureInitialized("ctx", "key1", preload = false)
        }.apply { start() }
        try {
            assertTrue(entered.await(2, TimeUnit.SECONDS))

            val startedAt = System.nanoTime()
            val error = runCatching {
                lifecycle.ensureInitialized("ctx", "key2", preload = false, waitForInit = false)
            }.exceptionOrNull()
            val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt)
            assertNull("非阻塞调用不应抛错: $error", error)
            assertTrue("非阻塞调用不得等待初始化完成: ${elapsedMs}ms", elapsedMs < 1_000)
            assertFalse("非阻塞调用不得修改 initialized", lifecycle.isInitialized)
            assertEquals("非阻塞调用不得启动第二次初始化", 1, initCalls.get())

            release.countDown()
            leader.join(5_000)
            assertTrue("后台初始化应继续完成", lifecycle.isInitialized)
            assertEquals("key1", lifecycle.currentKey)
            assertEquals(1, initCalls.get())

            // 初始化完成后非阻塞调用正常直接返回。
            lifecycle.ensureInitialized("ctx", "key3", preload = false, waitForInit = false)
            assertTrue(lifecycle.isInitialized)
            assertEquals("key1", lifecycle.currentKey)
            assertEquals(1, initCalls.get())
        } finally {
            release.countDown()
            leader.join(5_000)
        }
    }

    @Test
    fun `非阻塞调用请求的预载由初始化完成路径补触发`() {
        val initCalls = AtomicInteger()
        val preloadCalls = AtomicInteger()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val lifecycle = TencentSdkLifecycle<String>(
            initializeMapSdk = {
                initCalls.incrementAndGet()
                entered.countDown()
                release.await(5, TimeUnit.SECONDS)
            },
            applyLocationKey = {},
            preloadNavigation = { preloadCalls.incrementAndGet() },
        )
        val leader = Thread {
            lifecycle.ensureInitialized("ctx", "key1", preload = false)
        }.apply { start() }
        try {
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            lifecycle.ensureInitialized("ctx", "key1", preload = true, waitForInit = false)
            lifecycle.ensureInitialized("ctx", "key1", preload = true, waitForInit = false)
            assertEquals("非阻塞返回不应在调用线程执行预载", 0, preloadCalls.get())
            assertFalse(lifecycle.isInitialized)

            release.countDown()
            leader.join(5_000)
            assertTrue(lifecycle.isInitialized)
            assertEquals(1, initCalls.get())
            assertEquals("初始化完成后应补触发等待方请求的预载", 1, preloadCalls.get())

            // 同一 key 代次已完成预载：再次非阻塞请求不得重复触发。
            lifecycle.ensureInitialized("ctx", "key1", preload = true, waitForInit = false)
            assertEquals("同一 key 代次不得重复预载", 1, preloadCalls.get())
        } finally {
            release.countDown()
            leader.join(5_000)
        }
    }

    @Test
    fun `初始化完成后非阻塞预载请求会补触发一次且不重复`() {
        val initCalls = AtomicInteger()
        val preloadCalls = AtomicInteger()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val lifecycle = TencentSdkLifecycle<String>(
            initializeMapSdk = {
                initCalls.incrementAndGet()
                entered.countDown()
                release.await(5, TimeUnit.SECONDS)
            },
            applyLocationKey = {},
            preloadNavigation = { preloadCalls.incrementAndGet() },
        )
        val leader = Thread {
            lifecycle.ensureInitialized("ctx", "key1", preload = false)
        }.apply { start() }
        try {
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            release.countDown()
            leader.join(5_000)
            assertTrue(lifecycle.isInitialized)
            assertEquals(1, initCalls.get())
            assertEquals("leader 以 preload=false 初始化不应预载", 0, preloadCalls.get())

            lifecycle.ensureInitialized("ctx", "key1", preload = true, waitForInit = false)
            assertEquals("初始化完成后非阻塞预载请求应补触发一次", 1, preloadCalls.get())
            assertEquals("同代次请求不应启动二次初始化", 1, initCalls.get())

            lifecycle.ensureInitialized("ctx", "key1", preload = true, waitForInit = false)
            assertEquals("同一 key 代次不得重复预载", 1, preloadCalls.get())
        } finally {
            release.countDown()
            leader.join(5_000)
        }
    }

    @Test
    fun `applyKey 更新 key 并仅在非空时触发预载`() {
        var preloadCalls = 0
        val locationKeys = CopyOnWriteArrayList<String?>()
        val lifecycle = TencentSdkLifecycle<String>(
            initializeMapSdk = {},
            applyLocationKey = { locationKeys.add(it) },
            preloadNavigation = { preloadCalls++ },
        )

        lifecycle.applyKey("new-key")
        assertEquals("new-key", lifecycle.currentKey)
        assertEquals(1, preloadCalls)

        lifecycle.applyKey(null)
        assertNull(lifecycle.currentKey)
        assertEquals(1, preloadCalls)

        lifecycle.applyKey("another")
        assertEquals("another", lifecycle.currentKey)
        assertEquals(2, preloadCalls)
        assertEquals(listOf("new-key", null, "another"), locationKeys)
    }

    @Test
    fun `慢初始化期间的 applyKey 不会被旧初始化 key 覆盖`() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val locationKeys = CopyOnWriteArrayList<String?>()
        val preloadCalls = AtomicInteger()
        val lifecycle = TencentSdkLifecycle<String>(
            initializeMapSdk = {
                entered.countDown()
                release.await(5, TimeUnit.SECONDS)
            },
            applyLocationKey = { locationKeys.add(it) },
            preloadNavigation = { preloadCalls.incrementAndGet() },
        )
        val initThread = Thread {
            lifecycle.ensureInitialized("ctx", "old-key", preload = false)
        }.apply { start() }
        try {
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            lifecycle.applyKey("new-key")
            release.countDown()
            initThread.join(5_000)

            assertEquals("new-key", lifecycle.currentKey)
            assertTrue(
                "旧初始化 key 不得在更新后注入定位槽：$locationKeys",
                locationKeys.isNotEmpty() && locationKeys.all { it == "new-key" },
            )
            assertTrue("更新后的 key 应在初始化完成后补触发预载", preloadCalls.get() >= 2)
        } finally {
            release.countDown()
            initThread.join(5_000)
        }
    }

    @Test
    fun `并发 applyKey 以最新代次的定位 key 最后落地`() {
        val firstEntered = CountDownLatch(1)
        val releaseFirst = CountDownLatch(1)
        val applied = CopyOnWriteArrayList<String?>()
        val lifecycle = TencentSdkLifecycle<String>(
            initializeMapSdk = {},
            applyLocationKey = { key ->
                if (key == "k1") {
                    firstEntered.countDown()
                    releaseFirst.await(5, TimeUnit.SECONDS)
                }
                applied.add(key)
            },
            preloadNavigation = {},
        )
        val first = Thread { lifecycle.applyKey("k1") }.apply { start() }
        try {
            assertTrue(firstEntered.await(2, TimeUnit.SECONDS))
            val second = Thread { lifecycle.applyKey("k2") }.apply { start() }
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
            while (lifecycle.currentKey != "k2" && System.nanoTime() < deadline) {
                Thread.sleep(5)
            }
            assertEquals("k2", lifecycle.currentKey)
            releaseFirst.countDown()
            first.join(5_000)
            second.join(5_000)

            assertEquals("最新代次的 key 必须最后落地", "k2", applied.lastOrNull())
        } finally {
            releaseFirst.countDown()
            first.join(5_000)
        }
    }

    @Test
    fun `等待初始化完成的调用者会补执行自己请求的预载`() {
        val initCalls = AtomicInteger()
        val preloadCalls = AtomicInteger()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val lifecycle = TencentSdkLifecycle<String>(
            initializeMapSdk = {
                initCalls.incrementAndGet()
                entered.countDown()
                release.await(5, TimeUnit.SECONDS)
            },
            applyLocationKey = {},
            preloadNavigation = { preloadCalls.incrementAndGet() },
        )
        val leader = Thread {
            lifecycle.ensureInitialized("ctx", "key1", preload = false)
        }.apply { start() }
        try {
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            val waiterDone = CountDownLatch(1)
            val waiter = Thread {
                lifecycle.ensureInitialized("ctx", "key1", preload = true)
                waiterDone.countDown()
            }.apply { start() }
            assertFalse(
                "等待者应等待首轮初始化完成",
                waiterDone.await(100, TimeUnit.MILLISECONDS),
            )
            release.countDown()
            leader.join(5_000)
            waiter.join(5_000)
            assertTrue(waiterDone.await(2, TimeUnit.SECONDS))
            assertEquals(1, initCalls.get())
            assertEquals("首轮未预载时等待者应补执行自己的预载", 1, preloadCalls.get())
        } finally {
            release.countDown()
            leader.join(5_000)
        }
    }

    @Test
    fun `建图前置条件要求已初始化且 key 非空`() {
        assertTrue(canCreateTencentMap(initialized = true, key = "key"))
        assertFalse(canCreateTencentMap(initialized = false, key = "key"))
        assertFalse(canCreateTencentMap(initialized = true, key = null))
        assertFalse(canCreateTencentMap(initialized = true, key = " "))
        assertFalse(canCreateTencentMap(initialized = false, key = null))
    }

    @Test
    fun `navicore 加载成功即放行建图并异步触发一次 navix 初始化`() {
        var loadCalls = 0
        var preloadCalls = 0
        val ready = prepareNavicoreForMapGate(
            canCreateMap = true,
            onMainThread = false,
            loadNavicore = {
                loadCalls++
                true
            },
            requestNavixPreload = { preloadCalls++ },
        )

        assertTrue(ready)
        assertEquals(1, loadCalls)
        assertEquals("建图放行后应触发一次 navix 初始化预热", 1, preloadCalls)
    }

    @Test
    fun `navix 未初始化、进行中或失败且永不回调都不阻塞建图前置`() {
        val states = listOf(
            NaviEngineState.NOT_INIT,
            NaviEngineState.INITING,
            NaviEngineState.FAILED,
        )
        states.forEach { naviState ->
            var observeState = NaviEngineState.NOT_INIT
            var ensureInitCalls = 0
            val pendingCallbacks = mutableListOf<Pair<() -> Unit, (String) -> Unit>>()
            val noopReady: () -> Unit = {}
            val noopFail: (String) -> Unit = {}
            val ready = prepareNavicoreForMapGate(
                canCreateMap = true,
                onMainThread = false,
                loadNavicore = { true },
                requestNavixPreload = {
                    ensureInitCalls++
                    observeState = naviState
                    // 模拟 ensureInit 只登记回调且永不回调
                    pendingCallbacks += noopReady to noopFail
                },
            )

            assertTrue("navix 状态 $naviState 不得阻塞建图", ready)
            assertEquals("每个入口应触发一次 navix 初始化", 1, ensureInitCalls)
            assertEquals(naviState, observeState)
            assertEquals("未回调不改变建图结果", 1, pendingCallbacks.size)
        }
    }

    @Test
    fun `navicore 加载失败返回 false 且不触发 navix 初始化`() {
        var preloadCalls = 0
        val ready = prepareNavicoreForMapGate(
            canCreateMap = true,
            onMainThread = false,
            loadNavicore = { false },
            requestNavixPreload = { preloadCalls++ },
        )

        assertFalse(ready)
        assertEquals(0, preloadCalls)
    }

    @Test
    fun `建图前置条件不满足时不加载 navicore 也不触发 navix 初始化`() {
        var loadCalls = 0
        var preloadCalls = 0
        val ready = prepareNavicoreForMapGate(
            canCreateMap = false,
            onMainThread = false,
            loadNavicore = {
                loadCalls++
                true
            },
            requestNavixPreload = { preloadCalls++ },
        )

        assertFalse(ready)
        assertEquals(0, loadCalls)
        assertEquals(0, preloadCalls)
    }

    @Test
    fun `主线程调用不执行 navicore 加载且只异步触发 navix 预热`() {
        var loadCalls = 0
        var preloadCalls = 0
        val ready = prepareNavicoreForMapGate(
            canCreateMap = true,
            onMainThread = true,
            loadNavicore = {
                loadCalls++
                true
            },
            requestNavixPreload = { preloadCalls++ },
        )

        assertFalse("主线程不得执行 native 加载", ready)
        assertEquals(0, loadCalls)
        assertEquals(1, preloadCalls)
    }

    @Test
    fun `navicore 加载异常按失败处理且失败不固化可重试`() {
        var attempts = 0
        var preloadCalls = 0
        val first = prepareNavicoreForMapGate(
            canCreateMap = true,
            onMainThread = false,
            loadNavicore = {
                attempts++
                throw IllegalStateException("load failed")
            },
            requestNavixPreload = { preloadCalls++ },
        )
        assertFalse(first)
        assertEquals(0, preloadCalls)

        val retry = prepareNavicoreForMapGate(
            canCreateMap = true,
            onMainThread = false,
            loadNavicore = {
                attempts++
                true
            },
            requestNavixPreload = { preloadCalls++ },
        )
        assertTrue("失败后重试加载成功应放行", retry)
        assertEquals(2, attempts)
        assertEquals(1, preloadCalls)
    }
}
