package com.visualzyzy.chuxingdazi.ui.navi

import android.Manifest
import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.tencent.tencentmap.mapsdk.maps.model.LatLng
import com.visualzyzy.chuxingdazi.data.appfunctions.route.AtomicRoutePlanFileWriter
import com.visualzyzy.chuxingdazi.data.appfunctions.route.RoutePlanFileWriter
import com.visualzyzy.chuxingdazi.data.appfunctions.route.RoutePlanStore
import com.visualzyzy.chuxingdazi.data.appfunctions.route.StoredRouteNode
import com.visualzyzy.chuxingdazi.data.appfunctions.route.StoredRouteRequest
import com.visualzyzy.chuxingdazi.data.navi.AtomicHandoffFileWriter
import com.visualzyzy.chuxingdazi.data.navi.HandoffFileWriter
import com.visualzyzy.chuxingdazi.data.navi.HandoffInUseException
import com.visualzyzy.chuxingdazi.data.navi.HandoffLookup
import com.visualzyzy.chuxingdazi.data.navi.NavigationHandoff
import com.visualzyzy.chuxingdazi.data.navi.NaviSdk
import com.visualzyzy.chuxingdazi.data.navi.NavigationHandoffRepository
import com.visualzyzy.chuxingdazi.data.navi.NavigationHandoffStore
import com.visualzyzy.chuxingdazi.data.tencent.RouteScheme
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

/**
 * 跳板与真实交接/方案存储协作：启动成功提交消费；不可恢复失败作废；加载途中页面销毁
 * 释放占用，有效期内同一交接可重试。
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AppFunctionHandoffClaimRetryTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val mainDispatcher = StandardTestDispatcher()
    private var now = 1_000_000L

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
        shadowOf(context as Application).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun handoffDir(): File = tmp.newFolder()

    private fun store(dir: File, id: String): NavigationHandoffStore = NavigationHandoffStore(
        dir = dir,
        clock = { now },
        idFactory = { id },
        nonceFactory = { "proc-1" },
        onCorrupt = {},
    )

    private fun intent(id: String): Intent =
        Intent(context, AppFunctionHandoffActivity::class.java)
            .setAction(AppFunctionHandoffActivity.ACTION_HANDOFF)
            .putExtra(AppFunctionHandoffActivity.EXTRA_HANDOFF_ID, id)

    private fun startedBy(activity: AppFunctionHandoffActivity): List<Intent> =
        generateSequence { shadowOf(activity).nextStartedActivity }
            .takeWhile { it != null }
            .take(8)
            .toList()

    private fun awaitUntil(timeoutMs: Long = 5_000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            mainDispatcher.scheduler.advanceUntilIdle()
            if (condition()) return
            Thread.sleep(10)
        }
        mainDispatcher.scheduler.advanceUntilIdle()
        if (!condition()) fail("等待条件超时")
    }

    private fun request(): StoredRouteRequest = StoredRouteRequest(
        mode = "TRANSIT",
        origin = StoredRouteNode("起点", 30.25, 120.14),
        destination = StoredRouteNode("终点", 30.27, 120.16),
        wayPoints = emptyList(),
        city = null,
        departureEpochSec = null,
    )

    private fun scheme(): RouteScheme = RouteScheme(
        durationSec = 600,
        distanceM = 1_000,
        lightNum = null,
        points = listOf(LatLng(30.25, 120.14), LatLng(30.27, 120.16)),
    )

    @Test
    fun `引擎导航启动成功后真实存储写入已使用墓碑`() = runBlocking {
        val handoffs = store(handoffDir(), "success-1")
        val handoff = handoffs.create("plan-1", 0, "DRIVING", "route-a")

        val controller = Robolectric.buildActivity(
            AppFunctionHandoffActivity::class.java,
            intent(handoff.handoffId),
        ).setup()
        controller.get().handoffRepository = handoffs
        awaitUntil { controller.get().isFinishing }

        assertEquals(
            "应启动一次导航页",
            1,
            startedBy(controller.get()).count { it.component?.className == NavGuideActivity::class.java.name },
        )
        assertEquals("启动成功后真实存储应写入已使用墓碑", HandoffLookup.Consumed, handoffs.peek(handoff.handoffId))
    }

    @Test
    fun `公交方案缺失时真实存储作废已占用交接且再次点击被拒绝`() = runBlocking {
        val handoffs = store(handoffDir(), "bus-missing-1")
        val handoff = handoffs.create("missing-plan", 0, "TRANSIT", null)
        val plans = RoutePlanStore(tmp.newFolder(), clock = { now }, idFactory = { "plan-1" }, onCorrupt = {})

        val first = Robolectric.buildActivity(
            AppFunctionHandoffActivity::class.java,
            intent(handoff.handoffId),
        ).setup()
        first.get().handoffRepository = handoffs
        first.get().routePlanStore = plans
        awaitUntil { first.get().isFinishing }

        assertEquals("路线方案已过期，请重新规划", ShadowToast.getTextOfLatestToast())
        assertEquals(0, startedBy(first.get()).size)
        assertEquals("不可恢复失败应作废已占用交接", HandoffLookup.Consumed, handoffs.peek(handoff.handoffId))

        val second = Robolectric.buildActivity(
            AppFunctionHandoffActivity::class.java,
            intent(handoff.handoffId),
        ).setup()
        second.get().handoffRepository = handoffs
        second.get().routePlanStore = plans
        awaitUntil { second.get().isFinishing }

        assertEquals("该导航请求已使用，请重新发起", ShadowToast.getTextOfLatestToast())
        assertEquals(0, startedBy(second.get()).size)
    }

    @Test
    fun `公交加载途中页面销毁释放占用且有效期内可重试启动`() = runBlocking {
        val handoffs = store(handoffDir(), "bus-cancel-1")
        val handoff = handoffs.create("plan-1", 0, "TRANSIT", null)
        val tracking = TrackingHandoffRepository(handoffs)

        val entered = CompletableDeferred<Unit>()
        val releaseSave = CompletableDeferred<Unit>()
        val blockingWriter = object : RoutePlanFileWriter {
            override fun write(target: File, text: String) {
                runBlocking {
                    entered.complete(Unit)
                    releaseSave.await()
                }
                AtomicRoutePlanFileWriter.write(target, text)
            }
        }
        val plans = RoutePlanStore(
            dir = tmp.newFolder(),
            clock = { now },
            idFactory = { "plan-1" },
            onCorrupt = {},
            fileWriter = blockingWriter,
        )
        val saveJob = CoroutineScope(Dispatchers.IO).launch {
            plans.save(request(), listOf(scheme()), emptyList())
        }
        entered.await()

        val first = Robolectric.buildActivity(
            AppFunctionHandoffActivity::class.java,
            intent(handoff.handoffId),
        ).setup()
        first.get().handoffRepository = tracking
        first.get().routePlanStore = plans
        awaitUntil { tracking.claimCompleted }
        assertFalse("方案加载被互斥阻塞时尚未启动", first.get().isFinishing)

        // 页面销毁取消加载协程：占用必须释放回有效，不能被永久消费。
        first.pause().stop().destroy()
        awaitUntil { tracking.releaseCalls == 1 }

        assertEquals("销毁只释放占用，不提交消费", 0, tracking.commitCalls)
        assertEquals("销毁不应误作废交接", 0, tracking.invalidateCalls)
        assertEquals("释放后交接仍在有效期内", HandoffLookup.Valid(handoff), handoffs.peek(handoff.handoffId))

        releaseSave.complete(Unit)
        saveJob.join()

        val second = Robolectric.buildActivity(
            AppFunctionHandoffActivity::class.java,
            intent(handoff.handoffId),
        ).setup()
        second.get().handoffRepository = tracking
        second.get().routePlanStore = plans
        awaitUntil { second.get().isFinishing }

        assertEquals(
            "重试应成功启动一次公交导航页",
            1,
            startedBy(second.get()).count { it.component?.className == BusGuideActivity::class.java.name },
        )
        assertEquals("重试成功后应提交消费", 1, tracking.commitCalls)
        assertEquals("重试应重新占用同一交接", 2, tracking.claimCalls)
        assertEquals(HandoffLookup.Consumed, handoffs.peek(handoff.handoffId))
    }

    @Test
    fun `占用中的旧交接不被新创建替换且旧流程仍只启动一次`() = runBlocking {
        val ids = ArrayDeque(listOf("old-1", "new-2"))
        val handoffs = NavigationHandoffStore(
            dir = handoffDir(),
            clock = { now },
            idFactory = { ids.removeFirst() },
            nonceFactory = { "proc-1" },
            onCorrupt = {},
        )
        val handoff = handoffs.create("plan-1", 0, "DRIVING", "route-a")
        val claimDone = CompletableDeferred<Unit>()
        val continueClaim = CompletableDeferred<Unit>()
        val gated = object : NavigationHandoffRepository by handoffs {
            override suspend fun claim(handoffId: String): HandoffLookup {
                val result = handoffs.claim(handoffId)
                claimDone.complete(Unit)
                continueClaim.await()
                return result
            }
        }

        val controller = Robolectric.buildActivity(
            AppFunctionHandoffActivity::class.java,
            intent(handoff.handoffId),
        ).setup()
        controller.get().handoffRepository = gated
        awaitUntil { claimDone.isCompleted }

        try {
            handoffs.create("plan-1", 0, "WALKING", "route-b")
            fail("旧交接被占用时新创建应被拒绝")
        } catch (expected: HandoffInUseException) {
            // expected
        }
        assertEquals("旧交接应保持有效", HandoffLookup.Valid(handoff), handoffs.peek(handoff.handoffId))

        continueClaim.complete(Unit)
        awaitUntil { controller.get().isFinishing }

        assertEquals(
            "旧流程应正常启动一次导航页",
            1,
            startedBy(controller.get()).count { it.component?.className == NavGuideActivity::class.java.name },
        )
        assertEquals("启动成功后旧交接被消费", HandoffLookup.Consumed, handoffs.peek(handoff.handoffId))
    }

    @Test
    fun `公交加载挂起期间新建交接不淘汰占用中的旧交接`() = runBlocking {
        val ids = ArrayDeque((1..12).map { "bus-$it" })
        val handoffs = NavigationHandoffStore(
            dir = handoffDir(),
            clock = { now },
            idFactory = { ids.removeFirst() },
            nonceFactory = { "proc-1" },
            onCorrupt = {},
        )
        val entries = (1..NavigationHandoffRepository.MAX_VALID).map {
            handoffs.create("plan-1", it % 2, "TRANSIT", null)
        }
        val claimed = entries.first()
        val tracking = TrackingHandoffRepository(handoffs)

        val entered = CompletableDeferred<Unit>()
        val releaseSave = CompletableDeferred<Unit>()
        val blockingWriter = object : RoutePlanFileWriter {
            override fun write(target: File, text: String) {
                runBlocking {
                    entered.complete(Unit)
                    releaseSave.await()
                }
                AtomicRoutePlanFileWriter.write(target, text)
            }
        }
        val plans = RoutePlanStore(
            dir = tmp.newFolder(),
            clock = { now },
            idFactory = { "plan-1" },
            onCorrupt = {},
            fileWriter = blockingWriter,
        )
        val saveJob = CoroutineScope(Dispatchers.IO).launch {
            plans.save(request(), listOf(scheme(), scheme()), emptyList())
        }
        entered.await()

        val controller = Robolectric.buildActivity(
            AppFunctionHandoffActivity::class.java,
            intent(claimed.handoffId),
        ).setup()
        controller.get().handoffRepository = tracking
        controller.get().routePlanStore = plans
        awaitUntil { tracking.claimCompleted }

        val extra = handoffs.create("plan-1", 0, "TRANSIT", null)

        assertEquals("占用中的旧公交交接不能被新创建淘汰", HandoffLookup.Valid(claimed), handoffs.peek(claimed.handoffId))
        assertEquals("应淘汰未占用的次旧公交交接", HandoffLookup.Superseded, handoffs.peek(entries[1].handoffId))
        assertEquals(HandoffLookup.Valid(extra), handoffs.peek(extra.handoffId))

        releaseSave.complete(Unit)
        saveJob.join()
        awaitUntil { controller.get().isFinishing }

        assertEquals(
            "加载完成后旧公交流程应正常启动一次",
            1,
            startedBy(controller.get()).count { it.component?.className == BusGuideActivity::class.java.name },
        )
        assertEquals(HandoffLookup.Consumed, handoffs.peek(claimed.handoffId))
    }

    @Test
    fun `startActivity 抛异常时释放占用后有效期内可重试启动`() = runBlocking {
        val handoffs = store(handoffDir(), "start-throw-1")
        val handoff = handoffs.create("plan-1", 0, "DRIVING", "route-a")
        NaviSdk.pendingRouteId = "stale-route"
        NaviSdk.pendingTravelMode = NaviSdk.NaviTravelMode.WALKING

        val pm = shadowOf(context.packageManager)
        pm.removeActivity(ComponentName(context, NavGuideActivity::class.java))
        setCheckActivities(true)

        val first = Robolectric.buildActivity(
            AppFunctionHandoffActivity::class.java,
            intent(handoff.handoffId),
        ).setup()
        first.get().handoffRepository = handoffs
        awaitUntil { first.get().isFinishing }

        assertEquals("导航启动失败，请重新发起", ShadowToast.getTextOfLatestToast())
        assertEquals("启动失败不应留下已启动页面", 0, startedBy(first.get()).size)
        assertNull("启动失败应清除 pendingRouteId 残留", NaviSdk.pendingRouteId)
        assertEquals("启动失败应复位 pendingTravelMode", NaviSdk.NaviTravelMode.DRIVING, NaviSdk.pendingTravelMode)
        assertEquals("启动失败只释放占用，交接仍有效", HandoffLookup.Valid(handoff), handoffs.peek(handoff.handoffId))

        setCheckActivities(false)
        val second = Robolectric.buildActivity(
            AppFunctionHandoffActivity::class.java,
            intent(handoff.handoffId),
        ).setup()
        second.get().handoffRepository = handoffs
        awaitUntil { second.get().isFinishing }

        assertEquals(
            "重试应成功启动一次导航页",
            1,
            startedBy(second.get()).count { it.component?.className == NavGuideActivity::class.java.name },
        )
        assertEquals("重试成功后应提交消费", HandoffLookup.Consumed, handoffs.peek(handoff.handoffId))
    }

    @Test
    fun `公交 startActivity 抛异常时清除 pending 残留且有效期内可重试启动`() = runBlocking {
        val handoffs = store(handoffDir(), "bus-start-throw-1")
        val handoff = handoffs.create("plan-1", 0, "TRANSIT", null)
        val plans = RoutePlanStore(tmp.newFolder(), clock = { now }, idFactory = { "plan-1" }, onCorrupt = {})
        plans.save(request(), listOf(scheme()), emptyList())

        val pm = shadowOf(context.packageManager)
        pm.removeActivity(ComponentName(context, BusGuideActivity::class.java))
        setCheckActivities(true)

        val first = Robolectric.buildActivity(
            AppFunctionHandoffActivity::class.java,
            intent(handoff.handoffId),
        ).setup()
        first.get().handoffRepository = handoffs
        first.get().routePlanStore = plans
        awaitUntil { first.get().isFinishing }

        assertEquals("导航启动失败，请重新发起", ShadowToast.getTextOfLatestToast())
        assertNull("启动失败应清除公交 pending 残留", BusGuideActivity.pending)
        assertEquals("启动失败只释放占用，交接仍有效", HandoffLookup.Valid(handoff), handoffs.peek(handoff.handoffId))

        setCheckActivities(false)
        val second = Robolectric.buildActivity(
            AppFunctionHandoffActivity::class.java,
            intent(handoff.handoffId),
        ).setup()
        second.get().handoffRepository = handoffs
        second.get().routePlanStore = plans
        awaitUntil { second.get().isFinishing }

        assertEquals(
            "重试应成功启动一次公交导航页",
            1,
            startedBy(second.get()).count { it.component?.className == BusGuideActivity::class.java.name },
        )
        assertEquals("重试成功后应提交消费", HandoffLookup.Consumed, handoffs.peek(handoff.handoffId))
    }

    @Test
    fun `作废写盘失败时按可重试失败释放占用且恢复后可重试作废`() = runBlocking {
        var failWrites = false
        val handoffs = NavigationHandoffStore(
            dir = handoffDir(),
            clock = { now },
            idFactory = { "invalidate-fail-1" },
            nonceFactory = { "proc-1" },
            onCorrupt = {},
            fileWriter = object : HandoffFileWriter {
                override fun write(target: File, text: String) {
                    if (failWrites) throw IOException("disk full")
                    AtomicHandoffFileWriter.write(target, text)
                }
            },
        )
        val handoff = handoffs.create("missing-plan", 0, "TRANSIT", null)
        val plans = RoutePlanStore(tmp.newFolder(), clock = { now }, idFactory = { "plan-1" }, onCorrupt = {})

        failWrites = true
        val first = Robolectric.buildActivity(
            AppFunctionHandoffActivity::class.java,
            intent(handoff.handoffId),
        ).setup()
        first.get().handoffRepository = handoffs
        first.get().routePlanStore = plans
        awaitUntil { first.get().isFinishing }

        assertEquals("作废写盘失败应提示可重试失败", "导航启动失败，请重新发起", ShadowToast.getTextOfLatestToast())
        assertEquals(0, startedBy(first.get()).size)
        assertEquals("写盘失败不应留下永久占用", HandoffLookup.Valid(handoff), handoffs.peek(handoff.handoffId))

        failWrites = false
        val second = Robolectric.buildActivity(
            AppFunctionHandoffActivity::class.java,
            intent(handoff.handoffId),
        ).setup()
        second.get().handoffRepository = handoffs
        second.get().routePlanStore = plans
        awaitUntil { second.get().isFinishing }

        assertEquals("路线方案已过期，请重新规划", ShadowToast.getTextOfLatestToast())
        assertEquals(0, startedBy(second.get()).size)
        assertEquals("重试作废成功后才进入已使用", HandoffLookup.Consumed, handoffs.peek(handoff.handoffId))
    }

    @Test
    fun `重复进入启动段不释放已有流程的占用`() = runBlocking {
        val handoff = NavigationHandoff(
            handoffId = "inflight-duplicate-${System.nanoTime()}",
            requestCode = 7,
            routePlanId = "plan-1",
            schemeIndex = 0,
            mode = "TRANSIT",
            engineRouteId = null,
            createdAtEpochMs = now,
            expiresAtEpochMs = now + NavigationHandoffRepository.TTL_MS,
        )
        val repo = AlwaysValidHandoffRepository(handoff)
        val entered = CompletableDeferred<Unit>()
        val releaseSave = CompletableDeferred<Unit>()
        val blockingWriter = object : RoutePlanFileWriter {
            override fun write(target: File, text: String) {
                runBlocking {
                    entered.complete(Unit)
                    releaseSave.await()
                }
                AtomicRoutePlanFileWriter.write(target, text)
            }
        }
        val plans = RoutePlanStore(
            dir = tmp.newFolder(),
            clock = { now },
            idFactory = { "plan-1" },
            onCorrupt = {},
            fileWriter = blockingWriter,
        )
        val saveJob = CoroutineScope(Dispatchers.IO).launch {
            plans.save(request(), listOf(scheme()), emptyList())
        }
        entered.await()
        try {
            val first = Robolectric.buildActivity(
                AppFunctionHandoffActivity::class.java,
                intent(handoff.handoffId),
            ).setup()
            first.get().handoffRepository = repo
            first.get().routePlanStore = plans
            awaitUntil { repo.claimCalls == 1 }

            val second = Robolectric.buildActivity(
                AppFunctionHandoffActivity::class.java,
                intent(handoff.handoffId),
            ).setup()
            second.get().handoffRepository = repo
            second.get().routePlanStore = plans
            awaitUntil { second.get().isFinishing }

            assertEquals("正在打开导航…", ShadowToast.getTextOfLatestToast())
            assertTrue("已有流程启动中的重复进入不得释放其占用", repo.releaseCalls.isEmpty())

            releaseSave.complete(Unit)
            saveJob.join()
            awaitUntil { first.get().isFinishing }
            assertEquals(
                "首个流程应正常启动一次公交导航页",
                1,
                startedBy(first.get()).count { it.component?.className == BusGuideActivity::class.java.name },
            )
            assertTrue("已启动流程也不得被重复进入释放占用", repo.releaseCalls.isEmpty())
        } finally {
            releaseSave.complete(Unit)
            saveJob.join()
        }
    }

    @Test
    fun `复核占用后命中已启动记录时释放本次占用`() = runBlocking {
        val handoffId = "launch-recorded-after-claim-${System.nanoTime()}"
        val handoffs = NavigationHandoffStore(
            dir = handoffDir(),
            clock = { now },
            idFactory = { handoffId },
            nonceFactory = { "proc-1" },
            onCorrupt = {},
        )
        val handoff = handoffs.create("plan-1", 0, "DRIVING", "route-a")

        val claimHolding = CompletableDeferred<Unit>()
        val continueClaim = CompletableDeferred<Unit>()
        var releaseCalls = 0
        val gated = object : NavigationHandoffRepository by handoffs {
            override suspend fun claim(id: String): HandoffLookup {
                val result = handoffs.claim(id)
                claimHolding.complete(Unit)
                continueClaim.await()
                return result
            }

            override suspend fun release(id: String): Boolean {
                releaseCalls += 1
                return handoffs.release(id)
            }
        }

        val activity = Robolectric.buildActivity(
            AppFunctionHandoffActivity::class.java,
            intent(handoff.handoffId),
        ).setup()
        activity.get().handoffRepository = gated
        awaitUntil { claimHolding.isCompleted }
        assertFalse("复核占用后应停在启动前", activity.get().isFinishing)

        val launcher = Robolectric.buildActivity(
            AppFunctionHandoffActivity::class.java,
            intent(handoff.handoffId),
        ).setup()
        launcher.get().handoffRepository = AlwaysValidHandoffRepository(handoff)
        awaitUntil { launcher.get().isFinishing }
        assertEquals(
            "另一流程应启动一次导航页",
            1,
            startedBy(launcher.get()).count { it.component?.className == NavGuideActivity::class.java.name },
        )

        continueClaim.complete(Unit)
        awaitUntil { activity.get().isFinishing }

        assertEquals("该导航请求已使用，请重新发起", ShadowToast.getTextOfLatestToast())
        assertEquals("早退不得启动导航页", 0, startedBy(activity.get()).size)
        assertEquals("早退分支应释放本次取得的占用", 1, releaseCalls)
        assertEquals("释放后交接仍可重新占用", HandoffLookup.Valid(handoff), handoffs.claim(handoff.handoffId))
    }

    @Test
    fun `复核占用后启动段槽位被占用时释放本次占用`() = runBlocking {
        val handoffId = "inflight-after-claim-${System.nanoTime()}"
        val handoffs = NavigationHandoffStore(
            dir = handoffDir(),
            clock = { now },
            idFactory = { handoffId },
            nonceFactory = { "proc-1" },
            onCorrupt = {},
        )
        val handoff = handoffs.create("plan-1", 0, "DRIVING", "route-a")

        val claimHolding = CompletableDeferred<Unit>()
        val continueClaim = CompletableDeferred<Unit>()
        var releaseCalls = 0
        val gated = object : NavigationHandoffRepository by handoffs {
            override suspend fun claim(id: String): HandoffLookup {
                val result = handoffs.claim(id)
                claimHolding.complete(Unit)
                continueClaim.await()
                return result
            }

            override suspend fun release(id: String): Boolean {
                releaseCalls += 1
                return handoffs.release(id)
            }
        }

        val slots = inFlightSlots()
        val activity = Robolectric.buildActivity(
            AppFunctionHandoffActivity::class.java,
            intent(handoff.handoffId),
        ).setup()
        activity.get().handoffRepository = gated
        awaitUntil { claimHolding.isCompleted }
        assertFalse("复核占用后应停在启动前", activity.get().isFinishing)

        try {
            // 复核检查通过后、进入启动段前，另一流程已持有该交接的 inFlight 槽位。
            slots[handoff.handoffId] = true
            continueClaim.complete(Unit)
            awaitUntil { activity.get().isFinishing }
        } finally {
            slots.remove(handoff.handoffId)
        }

        assertEquals("正在打开导航…", ShadowToast.getTextOfLatestToast())
        assertEquals("早退不得启动导航页", 0, startedBy(activity.get()).size)
        assertEquals("早退分支应释放本次取得的占用", 1, releaseCalls)
        assertEquals("释放后交接仍可重新占用", HandoffLookup.Valid(handoff), handoffs.claim(handoff.handoffId))
    }

    @Suppress("UNCHECKED_CAST")
    private fun inFlightSlots(): MutableMap<String, Boolean> {
        val field = AppFunctionHandoffActivity::class.java.getDeclaredField("inFlight")
        field.isAccessible = true
        return field.get(null) as MutableMap<String, Boolean>
    }

    private fun setCheckActivities(enabled: Boolean) {
        val shadowInstrumentation = Shadows.shadowOf(org.robolectric.shadows.ShadowInstrumentation.getInstrumentation())
        val method = Class.forName("org.robolectric.shadows.ShadowInstrumentation")
            .getDeclaredMethod("checkActivities", Boolean::class.javaPrimitiveType)
        method.isAccessible = true
        method.invoke(shadowInstrumentation, enabled)
    }

    /** 故意允许同一 id 重复取得 Valid，用来复现重复进入启动段的并发窗口。 */
    private class AlwaysValidHandoffRepository(
        private val handoff: NavigationHandoff,
    ) : NavigationHandoffRepository {
        @Volatile
        var claimCalls = 0

        val releaseCalls = java.util.concurrent.CopyOnWriteArrayList<String>()

        override suspend fun create(
            routePlanId: String,
            schemeIndex: Int,
            mode: String,
            engineRouteId: String?,
            maxExpiresAtEpochMs: Long?,
        ): NavigationHandoff = throw UnsupportedOperationException()

        override suspend fun peek(handoffId: String): HandoffLookup =
            if (handoffId == handoff.handoffId) HandoffLookup.Valid(handoff) else HandoffLookup.NotFound

        override suspend fun claim(handoffId: String): HandoffLookup {
            claimCalls += 1
            return if (handoffId == handoff.handoffId) HandoffLookup.Valid(handoff) else HandoffLookup.NotFound
        }

        override suspend fun release(handoffId: String): Boolean {
            releaseCalls += handoffId
            return true
        }

        override suspend fun commit(handoffId: String): Boolean = handoffId == handoff.handoffId

        override suspend fun invalidate(handoffId: String): Boolean = handoffId == handoff.handoffId

        override suspend fun clear() = Unit
    }

    private class TrackingHandoffRepository(
        private val delegate: NavigationHandoffRepository,
    ) : NavigationHandoffRepository by delegate {
        @Volatile
        var claimCalls = 0

        @Volatile
        var claimCompleted = false

        @Volatile
        var releaseCalls = 0

        @Volatile
        var commitCalls = 0

        @Volatile
        var invalidateCalls = 0

        override suspend fun claim(handoffId: String): HandoffLookup {
            claimCalls += 1
            val result = delegate.claim(handoffId)
            if (result is HandoffLookup.Valid) claimCompleted = true
            return result
        }

        override suspend fun release(handoffId: String): Boolean {
            releaseCalls += 1
            return delegate.release(handoffId)
        }

        override suspend fun commit(handoffId: String): Boolean {
            commitCalls += 1
            return delegate.commit(handoffId)
        }

        override suspend fun invalidate(handoffId: String): Boolean {
            invalidateCalls += 1
            return delegate.invalidate(handoffId)
        }
    }
}
