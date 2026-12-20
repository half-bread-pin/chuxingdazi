package com.visualzyzy.chuxingdazi.ui.trip

import androidx.test.core.app.ApplicationProvider
import com.visualzyzy.chuxingdazi.data.db.ChuxingdaziDatabase
import com.visualzyzy.chuxingdazi.data.db.TestDb
import com.visualzyzy.chuxingdazi.data.db.entity.ScheduleEntity
import com.visualzyzy.chuxingdazi.data.repo.CategoryRepositoryImpl
import com.visualzyzy.chuxingdazi.data.repo.PackingRepositoryImpl
import com.visualzyzy.chuxingdazi.data.repo.PlaceRepository
import com.visualzyzy.chuxingdazi.data.repo.PlaceRepositoryImpl
import com.visualzyzy.chuxingdazi.data.repo.TripRepository
import com.visualzyzy.chuxingdazi.data.repo.TripRepositoryImpl
import com.visualzyzy.chuxingdazi.data.repo.VersionedTripWrite
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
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

/** 时间轴跨零点平移/拖上边缘换算与写入取消不被当成保存失败。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class TripTimelineCrossDayTest {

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
        viewModel = timelineViewModel(tripRepository, placeRepository)
        runBlocking {
            db.placeDao().insert(TestDb.place("p1", "西湖"))
            tripId = tripRepository.create("杭州行", "2026-10-01", "2026-10-05", listOf("p1")).id
        }
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        TestDb.closeDb(db)
    }

    private fun timelineViewModel(
        trips: TripRepository,
        places: PlaceRepository,
    ): TripTimelineViewModel = TripTimelineViewModel(
        trips,
        places,
        db.trafficLegDao(),
        CategoryRepositoryImpl(db, db.categoryDao(), db.placeDao()),
        PackingRepositoryImpl(db, db.packingDao()),
        ApplicationProvider.getApplicationContext(),
    )

    private suspend fun awaitUntil(timeoutMs: Long = 5_000, block: suspend () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (block()) return
            Thread.sleep(10)
        }
        fail("等待条件超时")
    }

    private suspend fun loadTrip() {
        viewModel.load(tripId)
        awaitUntil { viewModel.trip.value != null }
    }

    private suspend fun saveNewSchedule(id: String, planDate: String, startMin: Int, endMin: Int): Boolean {
        var result: Boolean? = null
        viewModel.saveSchedule(TestDb.schedule(id, tripId, "p1", planDate, startMin, endMin), null) { ok, _ ->
            result = ok
        }
        awaitUntil { result != null }
        return result == true
    }

    @Test
    fun `整段平移跨零点按绝对时刻换算 endMin 保持时长`() = runBlocking {
        loadTrip()
        assertTrue(saveNewSchedule("s1", "2026-10-01", 1380, 1500))
        awaitUntil { viewModel.schedules.value.size == 1 }

        viewModel.shiftSchedule("s1", 60)
        awaitUntil { db.scheduleDao().getById("s1")!!.planDate == "2026-10-02" }

        val row = db.scheduleDao().getById("s1")!!
        assertEquals("2026-10-02", row.planDate)
        assertEquals(0, row.startMin)
        assertEquals("结束仍在 02:00，时长保持 2 小时", 120, row.endMin)
    }

    @Test
    fun `整段平移跨零点向前移回保持结束时刻与时长`() = runBlocking {
        loadTrip()
        assertTrue(saveNewSchedule("s1", "2026-10-02", 0, 120))
        awaitUntil { viewModel.schedules.value.size == 1 }

        viewModel.shiftSchedule("s1", -60)
        awaitUntil { db.scheduleDao().getById("s1")!!.planDate == "2026-10-01" }

        val row = db.scheduleDao().getById("s1")!!
        assertEquals("2026-10-01", row.planDate)
        assertEquals(1380, row.startMin)
        assertEquals("结束仍在次日 01:00", 1500, row.endMin)
    }

    @Test
    fun `拖上边缘跨零点结束时刻不变并换算 endMin`() = runBlocking {
        loadTrip()
        assertTrue(saveNewSchedule("s1", "2026-10-01", 1410, 1530))
        awaitUntil { viewModel.schedules.value.size == 1 }

        viewModel.resizeSchedule("s1", edge = 0, deltaMin = 60)
        awaitUntil { db.scheduleDao().getById("s1")!!.planDate == "2026-10-02" }

        val row = db.scheduleDao().getById("s1")!!
        assertEquals("2026-10-02", row.planDate)
        assertEquals(30, row.startMin)
        assertEquals("结束仍在 01:30", 90, row.endMin)
    }

    @Test
    fun `拖上边缘向前跨到前一天结束时刻不变且不触发非法区间`() = runBlocking {
        loadTrip()
        assertTrue(saveNewSchedule("s1", "2026-10-02", 30, 90))
        awaitUntil { viewModel.schedules.value.size == 1 }

        viewModel.resizeSchedule("s1", edge = 0, deltaMin = -60)
        awaitUntil { db.scheduleDao().getById("s1")!!.planDate == "2026-10-01" }

        val row = db.scheduleDao().getById("s1")!!
        assertEquals("2026-10-01", row.planDate)
        assertEquals(1410, row.startMin)
        assertEquals("结束仍在次日 01:30", 1530, row.endMin)
    }

    @Test
    fun `写入协程被取消时不把取消当保存失败也不回调完成`() = runBlocking {
        tripRepository.addScheduleVersioned(
            TestDb.schedule("s1", tripId, "p1", "2026-10-01", 540, 600),
            tripRepository.getById(tripId)!!.updatedAt,
        )
        val initial = db.scheduleDao().getById("s1")!!
        val cancelling = CancellingTripRepository(tripRepository)
        val vm = timelineViewModel(cancelling, placeRepository)
        vm.load(tripId)
        awaitUntil { vm.trip.value != null && vm.schedules.value.isNotEmpty() }

        val events = CopyOnWriteArrayList<String>()
        val collector = CoroutineScope(Dispatchers.Unconfined).launch {
            vm.writeEvents.collect { events += it }
        }
        var done: Boolean? = null
        val loaded = vm.schedules.value.first().schedule
        vm.saveSchedule(loaded.copy(endMin = 660), loaded.updatedAt) { ok, _ ->
            done = ok
        }
        vm.shiftSchedule("s1", 15)
        vm.resizeSchedule("s1", edge = 1, deltaMin = 15)
        vm.setTripDates("2026-10-02", "2026-10-04")
        Thread.sleep(200)
        collector.cancel()

        assertNull("取消不应回调保存完成", done)
        assertTrue("取消不应发出写失败提示：$events", events.isEmpty())
        assertTrue("写操作都应进入取消拦截，不能绕过到真实仓库", cancelling.writeAttempts.get() >= 4)
        assertEquals("取消后不应发生真实写入", initial, db.scheduleDao().getById("s1"))
    }

    @Test
    fun `恢复协程被取消时从写操作上抛而不回调`() = runBlocking {
        val vm = timelineViewModel(CancellingTripRepository(tripRepository), placeRepository)
        vm.load(tripId)
        awaitUntil { vm.trip.value != null }

        var invoked = false
        vm.setTripDates("2026-10-02", "2026-10-04") { invoked = true }
        Thread.sleep(150)

        assertTrue("取消后不应触发移除回调", !invoked)
    }
}

/** 写操作一律抛 CancellationException，模拟协程取消。 */
private class CancellingTripRepository(
    private val delegate: TripRepository,
) : TripRepository by delegate {
    val writeAttempts = AtomicInteger(0)

    override suspend fun updateScheduleVersioned(
        schedule: ScheduleEntity,
        expectedUpdatedAt: Long,
    ): Pair<ScheduleEntity, Long> {
        writeAttempts.incrementAndGet()
        throw CancellationException("cancelled")
    }

    override suspend fun shiftScheduleWithinTripVersioned(
        schedule: ScheduleEntity,
        expectedUpdatedAt: Long,
    ): Pair<ScheduleEntity, Long> {
        writeAttempts.incrementAndGet()
        throw CancellationException("cancelled")
    }

    override suspend fun updateTripVersioned(
        tripId: String,
        expectedUpdatedAt: Long,
        newName: String?,
        startDate: String?,
        endDate: String?,
    ): VersionedTripWrite {
        writeAttempts.incrementAndGet()
        throw CancellationException("cancelled")
    }
}
