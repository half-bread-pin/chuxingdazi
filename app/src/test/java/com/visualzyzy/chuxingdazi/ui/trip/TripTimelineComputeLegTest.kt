package com.visualzyzy.chuxingdazi.ui.trip

import androidx.test.core.app.ApplicationProvider
import com.visualzyzy.chuxingdazi.data.db.ChuxingdaziDatabase
import com.visualzyzy.chuxingdazi.data.db.TestDb
import com.visualzyzy.chuxingdazi.data.repo.CategoryRepositoryImpl
import com.visualzyzy.chuxingdazi.data.repo.PackingRepositoryImpl
import com.visualzyzy.chuxingdazi.data.repo.PlaceRepositoryImpl
import com.visualzyzy.chuxingdazi.data.repo.TripRepositoryImpl
import com.visualzyzy.chuxingdazi.data.tencent.TravelMode
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

/** 交通腿计算：协程取消原样上抛并清理计算中状态，普通失败仍给出降级提示。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class TripTimelineComputeLegTest {

    private lateinit var db: ChuxingdaziDatabase
    private lateinit var viewModel: TripTimelineViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        db = TestDb.create()
        val tripRepository = TripRepositoryImpl(
            db, db.tripDao(), db.tripPlaceDao(), db.scheduleDao(), db.placeDao(),
        )
        val placeRepository = PlaceRepositoryImpl(
            db, db.placeDao(), db.placeListDao(), db.tripPlaceDao(), db.scheduleDao(), db.trafficLegDao(),
        )
        viewModel = TripTimelineViewModel(
            tripRepository,
            placeRepository,
            db.trafficLegDao(),
            CategoryRepositoryImpl(db, db.categoryDao(), db.placeDao()),
            PackingRepositoryImpl(db, db.packingDao()),
            ApplicationProvider.getApplicationContext(),
        )
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        TestDb.closeDb(db)
    }

    @Test
    fun `算路取消异常照常上抛且不报普通失败提示`() = runBlocking {
        val from = TestDb.place("p1", "西湖")
        val to = TestDb.place("p2", "灵隐寺")
        val events = CopyOnWriteArrayList<String>()
        val collector = CoroutineScope(Dispatchers.Unconfined).launch {
            viewModel.legEvents.collect { events += it }
        }

        viewModel.planLeg = { _, _, _ -> throw CancellationException("cancelled") }
        viewModel.computeLeg(from, to, TravelMode.DRIVING)
        Thread.sleep(50)
        collector.cancel()

        assertTrue("取消不得被当作普通算路失败提示：$events", events.isEmpty())
        assertTrue("取消后应清理计算中状态", viewModel.computingLegs.value.isEmpty())
        assertTrue("取消不得写入交通腿缓存", db.trafficLegDao().observeAll().first().isEmpty())
    }

    @Test
    fun `无订阅者时算路失败提示仍保留到之后订阅`() = runBlocking {
        val from = TestDb.place("p1", "西湖")
        val to = TestDb.place("p2", "灵隐寺")
        viewModel.planLeg = { _, _, _ -> throw IOException("network down") }

        viewModel.computeLeg(from, to, TravelMode.DRIVING)
        val deadline = System.currentTimeMillis() + 2_000
        while (viewModel.computingLegs.value.isNotEmpty() && System.currentTimeMillis() < deadline) {
            Thread.sleep(10)
        }

        val message = withTimeout(5_000) { viewModel.legEvents.first() }
        assertTrue("无订阅者时发出的提示不应丢弃：$message", message.contains("未能计算路线"))
        assertTrue("失败后应清理计算中状态", viewModel.computingLegs.value.isEmpty())
    }

    @Test
    fun `无订阅者时连续超过缓冲容量的算路失败不挂起且保留最新提示`() = runBlocking {
        val to = TestDb.place("p_to", "灵隐寺")
        val planCalls = AtomicInteger()
        viewModel.planLeg = { _, _, _ ->
            planCalls.incrementAndGet()
            throw IOException("network down")
        }

        // 每次使用不同点位 id，避免被计算中去重守卫吞掉，确保真实发起 80 次算路。
        repeat(80) { index ->
            val from = TestDb.place("p${index + 1}", "点${index + 1}")
            viewModel.computeLeg(from, to, TravelMode.DRIVING)
        }

        val deadline = System.currentTimeMillis() + 2_000
        while (viewModel.computingLegs.value.isNotEmpty() && System.currentTimeMillis() < deadline) {
            Thread.sleep(10)
        }
        assertEquals("应确实发起 80 次算路", 80, planCalls.get())
        assertTrue(
            "缓冲满不得卡住计算中状态：${viewModel.computingLegs.value}",
            viewModel.computingLegs.value.isEmpty(),
        )

        val message = withTimeout(5_000) { viewModel.legEvents.first() }
        assertTrue("缓冲满后仍应保留最近提示：$message", message.contains("未能计算路线"))
    }

    @Test
    fun `普通算路异常仍按失败降级提示并清理计算中状态`() = runBlocking {
        val from = TestDb.place("p1", "西湖")
        val to = TestDb.place("p2", "灵隐寺")
        val events = CopyOnWriteArrayList<String>()
        val collector = CoroutineScope(Dispatchers.Unconfined).launch {
            viewModel.legEvents.collect { events += it }
        }

        viewModel.planLeg = { _, _, _ -> throw IOException("network down") }
        viewModel.computeLeg(from, to, TravelMode.DRIVING)
        val deadline = System.currentTimeMillis() + 2_000
        while (events.isEmpty() && System.currentTimeMillis() < deadline) {
            Thread.sleep(10)
        }
        collector.cancel()

        assertTrue("普通失败应给出降级提示", events.single().contains("未能计算路线"))
        assertTrue("失败后应清理计算中状态", viewModel.computingLegs.value.isEmpty())
    }
}
