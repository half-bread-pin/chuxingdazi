package com.visualzyzy.chuxingdazi.ui.trip

import androidx.test.core.app.ApplicationProvider
import com.visualzyzy.chuxingdazi.data.db.ChuxingdaziDatabase
import com.visualzyzy.chuxingdazi.data.db.TestDb
import com.visualzyzy.chuxingdazi.data.repo.CategoryRepositoryImpl
import com.visualzyzy.chuxingdazi.data.repo.PackingRepositoryImpl
import com.visualzyzy.chuxingdazi.data.repo.PlaceRepository
import com.visualzyzy.chuxingdazi.data.repo.PlaceRepositoryImpl
import com.visualzyzy.chuxingdazi.data.repo.TripRepositoryImpl
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

/**
 * UI 写入路径回归：时间轴的保存/改时间/改日期/移出都经 *Versioned 入库。
 *
 * 选 ViewModel 级而非只做 Repository 级断言的原因：这条链路的风险点正是“ViewModel 是否还绕过
 * 版本方法直接写”，只有把真实 VM 接上真实 Repository 才能证明迁移生效；同时断言用户可见结果
 * （段出现/消失、行程版本推进、冲突回调失败）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class TripTimelineWritePathTest {

    private lateinit var db: ChuxingdaziDatabase
    private lateinit var tripRepository: TripRepositoryImpl
    private lateinit var placeRepository: PlaceRepositoryImpl
    private lateinit var viewModel: TripTimelineViewModel
    private lateinit var tripId: String

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        db = TestDb.create()
        tripRepository = TripRepositoryImpl(
            db, db.tripDao(), db.tripPlaceDao(), db.scheduleDao(), db.placeDao(),
        )
        placeRepository = PlaceRepositoryImpl(
            db, db.placeDao(), db.placeListDao(), db.tripPlaceDao(), db.scheduleDao(), db.trafficLegDao(),
        )
        viewModel = timelineViewModel(placeRepository)
        runBlocking {
            db.placeDao().insert(TestDb.place("p1", "西湖"))
            tripId = tripRepository.create("杭州行", "2026-10-01", "2026-10-05", listOf("p1")).id
        }
    }

    private fun timelineViewModel(places: PlaceRepository): TripTimelineViewModel =
        TripTimelineViewModel(
            tripRepository,
            places,
            db.trafficLegDao(),
            CategoryRepositoryImpl(db, db.categoryDao(), db.placeDao()),
            PackingRepositoryImpl(db, db.packingDao()),
            ApplicationProvider.getApplicationContext(),
        )

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        TestDb.closeDb(db)
    }

    /** 等真实线程上的写入/刷新完成（Room 查询执行器是独立线程，虚拟时间无法推进）。 */
    private fun awaitUntil(timeoutMs: Long = 5_000, block: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (block()) return
            Thread.sleep(10)
        }
        fail("等待条件超时")
    }

    private fun loadTrip() {
        viewModel.load(tripId)
        awaitUntil { viewModel.trip.value != null }
    }

    private fun saveNewSchedule(id: String, planDate: String, startMin: Int, endMin: Int): Boolean {
        var result: Boolean? = null
        viewModel.saveSchedule(TestDb.schedule(id, tripId, "p1", planDate, startMin, endMin), null) { ok, _ ->
            result = ok
        }
        awaitUntil { result != null }
        return result == true
    }

    @Test
    fun `新建安排经视图模型推进行程聚合版本`() = runBlocking {
        loadTrip()
        val before = viewModel.trip.value!!.updatedAt

        assertTrue(saveNewSchedule("s1", "2026-10-01", 540, 600))
        awaitUntil { viewModel.schedules.value.any { it.schedule.id == "s1" } }

        assertTrue(viewModel.trip.value!!.updatedAt > before)
        assertEquals(1, viewModel.schedules.value.size)
    }

    @Test
    fun `改日期把区间外安排移回待安排并回报段数`() = runBlocking {
        loadTrip()
        assertTrue(saveNewSchedule("s1", "2026-10-01", 540, 600))
        assertTrue(saveNewSchedule("s2", "2026-10-05", 600, 660))
        awaitUntil { viewModel.schedules.value.size == 2 }

        var removed: Int? = null
        viewModel.setTripDates("2026-10-02", "2026-10-03") { removed = it }
        awaitUntil { removed != null }

        assertEquals(2, removed)
        awaitUntil { viewModel.schedules.value.isEmpty() }
        assertEquals("2026-10-02", viewModel.trip.value!!.startDate)
        assertEquals("2026-10-03", viewModel.trip.value!!.endDate)
    }

    @Test
    fun `段被其他写入抢先修改时视图模型回调失败且不覆盖`() = runBlocking {
        loadTrip()
        assertTrue(saveNewSchedule("s1", "2026-10-01", 540, 600))
        awaitUntil { viewModel.schedules.value.size == 1 }
        val loaded = viewModel.schedules.value.first().schedule

        // 模拟 AppFunctions 抢先改同一段：版本推进
        val fresh = db.scheduleDao().getById("s1")!!
        tripRepository.updateScheduleVersioned(fresh.copy(endMin = 700), fresh.updatedAt)

        var ok: Boolean? = null
        var message: String? = null
        viewModel.saveSchedule(loaded.copy(endMin = 800), loaded.updatedAt) { good, err ->
            ok = good
            message = err
        }
        awaitUntil { ok != null }

        assertEquals(false, ok)
        assertTrue(message!!.contains("修改"))
        // 抢先写入的值保留
        assertEquals(700, db.scheduleDao().getById("s1")!!.endMin)
    }

    @Test
    fun `移出时间轴经视图模型推进行程聚合版本且只删该段`() = runBlocking {
        loadTrip()
        assertTrue(saveNewSchedule("s1", "2026-10-01", 540, 600))
        assertTrue(saveNewSchedule("s2", "2026-10-02", 540, 600))
        awaitUntil { viewModel.schedules.value.size == 2 }
        val before = viewModel.trip.value!!.updatedAt

        val loaded = viewModel.schedules.value.first { it.schedule.id == "s1" }.schedule
        viewModel.removeSchedule(loaded.id, loaded.updatedAt)
        awaitUntil { viewModel.schedules.value.none { it.schedule.id == "s1" } }

        assertTrue(viewModel.trip.value!!.updatedAt > before)
        assertEquals(listOf("s2"), viewModel.schedules.value.map { it.schedule.id })
        // 点位与行程关系不受影响
        assertEquals(listOf("p1"), viewModel.tripPlaces.value.map { it.id })
    }

    @Test
    fun `上移交换同一天相邻段的开始时间并保持各自时长`() = runBlocking {
        loadTrip()
        assertTrue(saveNewSchedule("s1", "2026-10-01", 540, 600))
        assertTrue(saveNewSchedule("s2", "2026-10-01", 660, 720))
        awaitUntil { viewModel.schedules.value.size == 2 }

        viewModel.moveSchedule("s2", -1)
        awaitUntil {
            val rows = viewModel.schedules.value.associateBy { it.schedule.id }
            rows["s1"]?.schedule?.startMin == 660 && rows["s2"]?.schedule?.startMin == 540
        }

        assertEquals(660, db.scheduleDao().getById("s1")!!.startMin)
        assertEquals(720, db.scheduleDao().getById("s1")!!.endMin)
        assertEquals(540, db.scheduleDao().getById("s2")!!.startMin)
        assertEquals(600, db.scheduleDao().getById("s2")!!.endMin)
    }

    @Test
    fun `上移遇到另一天的相邻段时不交换且不推进版本`() = runBlocking {
        loadTrip()
        assertTrue(saveNewSchedule("s1", "2026-10-01", 540, 600))
        assertTrue(saveNewSchedule("s2", "2026-10-02", 540, 600))
        awaitUntil { viewModel.schedules.value.size == 2 }
        val tripBefore = viewModel.trip.value!!.updatedAt

        viewModel.moveSchedule("s2", -1)

        assertEquals(540, db.scheduleDao().getById("s1")!!.startMin)
        assertEquals(540, db.scheduleDao().getById("s2")!!.startMin)
        assertEquals(tripBefore, db.tripDao().getById(tripId)!!.updatedAt)
    }

    @Test
    fun `改期后旧面板两次保存均失败 重新打开后可保存`() = runBlocking {
        loadTrip()
        assertTrue(saveNewSchedule("s1", "2026-10-01", 540, 600))
        awaitUntil { viewModel.schedules.value.size == 1 }
        val loaded = viewModel.schedules.value.first().schedule

        val (rescheduled, tripVersion) =
            tripRepository.updateScheduleVersioned(loaded.copy(planDate = "2026-10-02", endMin = 700), loaded.updatedAt)
        val draft = loaded.copy(endMin = 800)
        repeat(2) {
            val result = CompletableDeferred<Pair<Boolean, String?>>()
            viewModel.saveSchedule(draft, loaded.updatedAt) { ok, err -> result.complete(ok to err) }
            val (ok, message) = withTimeout(5_000) { result.await() }
            assertEquals(false, ok)
            assertTrue(message!!.contains("重新打开"))
            assertEquals(rescheduled, db.scheduleDao().getById("s1"))
            assertEquals(rescheduled, viewModel.schedules.value.single().schedule)
            assertEquals(tripVersion, db.tripDao().getById(tripId)!!.updatedAt)
        }

        val reopened = viewModel.schedules.value.single().schedule
        val result = CompletableDeferred<Boolean>()
        viewModel.saveSchedule(reopened.copy(endMin = 800), reopened.updatedAt) { ok, _ -> result.complete(ok) }
        assertTrue(withTimeout(5_000) { result.await() })
        assertEquals(800, db.scheduleDao().getById("s1")!!.endMin)
        assertEquals("2026-10-02", db.scheduleDao().getById("s1")!!.planDate)
    }

    @Test
    fun `取消后旧面板两次保存均失败且保留待安排点位`() = runBlocking {
        loadTrip()
        assertTrue(saveNewSchedule("s1", "2026-10-01", 540, 600))
        val loaded = viewModel.schedules.value.single().schedule
        val (_, tripVersion) = tripRepository.deleteScheduleVersioned(loaded.id, loaded.updatedAt)

        repeat(2) {
            val result = CompletableDeferred<Pair<Boolean, String?>>()
            viewModel.saveSchedule(loaded.copy(endMin = 800), loaded.updatedAt) { ok, err ->
                result.complete(ok to err)
            }
            val (ok, message) = withTimeout(5_000) { result.await() }
            assertEquals(false, ok)
            assertTrue(message!!.contains("取消"))
            assertNull(db.scheduleDao().getById(loaded.id))
            assertEquals(tripVersion, db.tripDao().getById(tripId)!!.updatedAt)
            assertEquals(listOf(loaded.placeId), viewModel.pendingPlaces.value.map { it.id })
        }
    }

    @Test
    fun `旧面板保存冲突刷新后移出仍以打开时的版本为准`() = runBlocking {
        loadTrip()
        assertTrue(saveNewSchedule("s1", "2026-10-01", 540, 600))
        val loaded = viewModel.schedules.value.single().schedule
        val (rescheduled, tripVersion) =
            tripRepository.updateScheduleVersioned(loaded.copy(endMin = 700), loaded.updatedAt)
        val saveResult = CompletableDeferred<Boolean>()
        viewModel.saveSchedule(loaded.copy(endMin = 800), loaded.updatedAt) { ok, _ -> saveResult.complete(ok) }
        assertEquals(false, withTimeout(5_000) { saveResult.await() })
        assertEquals(rescheduled, viewModel.schedules.value.single().schedule)

        viewModel.removeSchedule(loaded.id, loaded.updatedAt)

        val message = withTimeout(5_000) { viewModel.writeEvents.first() }
        assertTrue(message.contains("修改"))
        assertEquals(rescheduled, db.scheduleDao().getById(loaded.id))
        assertEquals(tripVersion, db.tripDao().getById(tripId)!!.updatedAt)
    }

    @Test
    fun `无订阅者时改日期冲突提示保留到之后订阅`() = runBlocking {
        loadTrip()
        val before = viewModel.trip.value!!.updatedAt
        // 另一处写入口先改行程并推进行程聚合版本，界面尚未刷新
        tripRepository.updateTripVersioned(tripId, before, "外部改名", null, null)

        viewModel.setTripDates("2026-10-02", "2026-10-04")
        awaitUntil { viewModel.trip.value!!.updatedAt > before }
        assertEquals("冲突不得写入新日期", "2026-10-01", db.tripDao().getById(tripId)!!.startDate)

        // 冲突提示在没有任何订阅者时发出，之后订阅仍应收到
        val message = withTimeout(5_000) { viewModel.writeEvents.first() }
        assertTrue("应提示被其他操作修改：$message", message.contains("修改"))
    }

    @Test
    fun `新增安排冲突后刷新最新行程版本 同一面板重试成功`() = runBlocking {
        loadTrip()
        val before = viewModel.trip.value!!.updatedAt
        tripRepository.updateTripVersioned(tripId, before, "外部改名", null, null)

        var firstOk: Boolean? = null
        var firstMsg: String? = null
        viewModel.saveSchedule(TestDb.schedule("s1", tripId, "p1", "2026-10-01", 540, 600), null) { ok, err ->
            firstOk = ok
            firstMsg = err
        }
        awaitUntil { firstOk != null }
        assertEquals(false, firstOk)
        assertTrue(firstMsg!!.contains("修改"))
        assertEquals(0, db.scheduleDao().forTrip(tripId).size)
        awaitUntil { viewModel.trip.value!!.updatedAt > before }
        val afterConflict = viewModel.trip.value!!.updatedAt

        // 面板未关闭，用户再次点保存：基于刷新后的最新行程版本写入成功
        var secondOk: Boolean? = null
        viewModel.saveSchedule(TestDb.schedule("s1", tripId, "p1", "2026-10-01", 540, 600), null) { ok, _ ->
            secondOk = ok
        }
        awaitUntil { secondOk != null }
        assertEquals(true, secondOk)
        val saved = db.scheduleDao().getById("s1")!!
        assertEquals(540, saved.startMin)
        assertEquals(600, saved.endMin)
        assertTrue(db.tripDao().getById(tripId)!!.updatedAt > afterConflict)
        assertEquals(db.tripDao().getById(tripId)!!.updatedAt, viewModel.trip.value!!.updatedAt)
    }

    @Test
    fun `无订阅者时连续超过缓冲容量的写提示丢弃最旧事件且不阻塞后续写入`() = runBlocking {
        loadTrip()
        assertTrue(saveNewSchedule("s1", "2026-10-01", 540, 600))
        assertTrue(saveNewSchedule("s2", "2026-10-02", 540, 600))
        awaitUntil { viewModel.schedules.value.size == 2 }

        // 跨天相邻段交换每次都只发提示不写库，用它连续产生超过缓冲容量的提示
        val total = 100
        repeat(total) { viewModel.moveSchedule("s2", -1) }

        // 缓冲满时丢弃最旧事件而不是挂起持锁：随后写操作仍能成功执行
        viewModel.shiftSchedule("s1", 15)
        awaitUntil {
            viewModel.schedules.value.firstOrNull { it.schedule.id == "s1" }?.schedule?.startMin == 555
        }

        // 最后产生一条不同文案的提示，用于区分丢弃最旧事件还是丢弃最新事件
        viewModel.toggleVisited(TestDb.place("missing", "已删除点位"))
        viewModel.toggleVisited(db.placeDao().getById("p1")!!)
        withTimeout(5_000) {
            db.placeDao().observeById("p1").first { it?.visited == true }
        }

        val events = CopyOnWriteArrayList<String>()
        val collector = CoroutineScope(Dispatchers.Unconfined).launch {
            viewModel.writeEvents.collect { events += it }
        }
        awaitUntil(timeoutMs = 10_000) { events.isNotEmpty() }
        Thread.sleep(100)
        collector.cancel()

        assertTrue("应保留最近提示：实际 ${events.size}", events.size <= 64 && events.isNotEmpty())
        assertTrue(
            "除最新提示外的保留事件都应来自跨天交换：$events",
            events.dropLast(1).all { it.contains("跨天") },
        )
        assertEquals(
            "缓冲满时应保留最新提示而不是丢弃新事件",
            "点位已被删除，到访状态没有保存",
            events.last(),
        )
    }

    @Test
    fun `连续两次拖动色块在首次刷新完成前发出也都能成功且时间累加正确`() = runBlocking {
        loadTrip()
        assertTrue(saveNewSchedule("s1", "2026-10-01", 540, 600))
        awaitUntil { viewModel.schedules.value.size == 1 }
        val events = CopyOnWriteArrayList<String>()
        val collector = CoroutineScope(Dispatchers.Unconfined).launch {
            viewModel.writeEvents.collect { events += it }
        }

        viewModel.shiftSchedule("s1", 15)
        viewModel.shiftSchedule("s1", 15)

        awaitUntil { viewModel.schedules.value.firstOrNull()?.schedule?.startMin == 570 }
        collector.cancel()
        val row = db.scheduleDao().getById("s1")!!
        assertEquals(570, row.startMin)
        assertEquals(630, row.endMin)
        assertTrue("连续拖动不应误报冲突：$events", events.isEmpty())
    }

    @Test
    fun `连续两次拖动边缘在首次刷新完成前发出也都能成功且时长累加正确`() = runBlocking {
        loadTrip()
        assertTrue(saveNewSchedule("s1", "2026-10-01", 540, 600))
        awaitUntil { viewModel.schedules.value.size == 1 }
        val events = CopyOnWriteArrayList<String>()
        val collector = CoroutineScope(Dispatchers.Unconfined).launch {
            viewModel.writeEvents.collect { events += it }
        }

        viewModel.resizeSchedule("s1", edge = 1, deltaMin = 15)
        viewModel.resizeSchedule("s1", edge = 1, deltaMin = 15)

        awaitUntil { viewModel.schedules.value.firstOrNull()?.schedule?.endMin == 630 }
        collector.cancel()
        val row = db.scheduleDao().getById("s1")!!
        assertEquals(540, row.startMin)
        assertEquals(630, row.endMin)
        assertTrue("连续拖动不应误报冲突：$events", events.isEmpty())
    }

    @Test
    fun `连续两次改日期都能成功且第二次基于最新行程版本`() = runBlocking {
        loadTrip()
        val events = CopyOnWriteArrayList<String>()
        val collector = CoroutineScope(Dispatchers.Unconfined).launch {
            viewModel.writeEvents.collect { events += it }
        }

        viewModel.setTripDates("2026-10-02", "2026-10-04")
        viewModel.setTripDates("2026-10-03", "2026-10-05")

        awaitUntil {
            val t = viewModel.trip.value
            t?.startDate == "2026-10-03" && t?.endDate == "2026-10-05"
        }
        collector.cancel()
        val row = db.tripDao().getById(tripId)!!
        assertEquals("2026-10-03", row.startDate)
        assertEquals("2026-10-05", row.endDate)
        assertTrue("连续操作不应误报冲突：$events", events.isEmpty())
    }

    @Test
    fun `时间轴到访切换时点位已删除提示且不崩溃`() = runBlocking {
        loadTrip()
        val p2 = TestDb.place("p2", "灵隐寺")
        db.placeDao().insert(p2)
        db.placeDao().deleteById("p2")
        val events = CopyOnWriteArrayList<String>()
        val collector = CoroutineScope(Dispatchers.Unconfined).launch {
            viewModel.writeEvents.collect { events += it }
        }

        viewModel.toggleVisited(p2)

        awaitUntil { events.isNotEmpty() }
        collector.cancel()
        assertTrue(events.first().contains("删除"))
    }

    @Test
    fun `时间轴到访切换写入时点位被并发删除提示且不崩溃`() = runBlocking {
        loadTrip()
        val vm = timelineViewModel(DeletedDuringWritePlaceRepository(placeRepository))
        val p1 = db.placeDao().getById("p1")!!
        val events = CopyOnWriteArrayList<String>()
        val collector = CoroutineScope(Dispatchers.Unconfined).launch {
            vm.writeEvents.collect { events += it }
        }

        vm.toggleVisited(p1)

        awaitUntil { events.isNotEmpty() }
        collector.cancel()
        assertTrue(events.first().contains("删除"))
    }
}

private class DeletedDuringWritePlaceRepository(private val delegate: PlaceRepository) : PlaceRepository by delegate {
    override suspend fun updateVersioned(
        placeId: String,
        expectedUpdatedAt: Long,
        mutate: (com.visualzyzy.chuxingdazi.data.db.entity.PlaceEntity) -> com.visualzyzy.chuxingdazi.data.db.entity.PlaceEntity,
    ): com.visualzyzy.chuxingdazi.data.db.entity.PlaceEntity =
        throw IllegalArgumentException("点位不存在")
}
