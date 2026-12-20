package com.visualzyzy.chuxingdazi.ui.trip

import androidx.test.core.app.ApplicationProvider
import com.visualzyzy.chuxingdazi.data.db.ChuxingdaziDatabase
import com.visualzyzy.chuxingdazi.data.db.TestDb
import com.visualzyzy.chuxingdazi.data.repo.CategoryRepositoryImpl
import com.visualzyzy.chuxingdazi.data.repo.InvalidScheduleException
import com.visualzyzy.chuxingdazi.data.repo.PackingRepositoryImpl
import com.visualzyzy.chuxingdazi.data.repo.PlaceRepository
import com.visualzyzy.chuxingdazi.data.repo.PlaceRepositoryImpl
import com.visualzyzy.chuxingdazi.data.repo.TripRepositoryImpl
import com.visualzyzy.chuxingdazi.data.repo.VersionConflictException
import java.time.LocalDate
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

    private fun saveNewSchedule(
        id: String,
        planDate: String,
        startMin: Int,
        endMin: Int,
        forTripId: String = tripId,
    ): Boolean {
        var result: Boolean? = null
        viewModel.saveSchedule(TestDb.schedule(id, forTripId, "p1", planDate, startMin, endMin), null) { ok, _ ->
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
    fun `缩短日期预览跨午夜安排 预览后有变更时必须重新核对`() = runBlocking {
        loadTrip()
        assertTrue(saveNewSchedule("day", "2026-10-03", 600, 660))
        assertTrue(saveNewSchedule("night", "2026-10-03", 1410, 1500))

        suspend fun preview(): TripDateChange {
            val result = CompletableDeferred<Result<TripDateChange>>()
            viewModel.previewTripDates(LocalDate.parse("2026-10-01"), LocalDate.parse("2026-10-03")) {
                result.complete(it)
            }
            return withTimeout(5_000) { result.await().getOrThrow() }
        }

        suspend fun confirm(preview: TripDateChange): Result<Int> {
            val result = CompletableDeferred<Result<Int>>()
            viewModel.confirmTripDates(preview) { result.complete(it) }
            return withTimeout(5_000) { result.await() }
        }

        val first = preview()
        assertEquals(listOf("night"), first.affected.map { it.schedule.id })
        assertEquals("2026-10-03 23:30 至 2026-10-04 01:00", scheduleRangeText(first.affected.single().schedule))
        assertEquals("2026-10-05", tripRepository.getById(tripId)!!.endDate)

        val day = db.scheduleDao().getById("day")!!
        tripRepository.updateScheduleVersioned(day.copy(planDate = "2026-10-04"), day.updatedAt)

        val rejected = confirm(first)
        assertTrue(rejected.exceptionOrNull()?.message.orEmpty().contains("重新选择日期"))
        assertEquals("2026-10-05", tripRepository.getById(tripId)!!.endDate)
        assertEquals(2, tripRepository.schedulesForTrip(tripId).size)

        val refreshed = preview()
        assertEquals(setOf("day", "night"), refreshed.affected.map { it.schedule.id }.toSet())
        assertEquals(2, confirm(refreshed).getOrThrow())
        assertEquals("2026-10-03", tripRepository.getById(tripId)!!.endDate)
        assertTrue(tripRepository.schedulesForTrip(tripId).isEmpty())
        assertEquals(listOf("p1"), tripRepository.unscheduledPlaces(tripId).map { it.id })
    }

    @Test
    fun `整段后移保留跨日时长 旧版本和超出日期都拒绝`() = runBlocking {
        loadTrip()
        assertTrue(saveNewSchedule("night", "2026-10-03", 1410, 1500))
        assertTrue(saveNewSchedule("day", "2026-10-03", 600, 660))
        val night = db.scheduleDao().getById("night")!!
        val day = db.scheduleDao().getById("day")!!

        viewModel.shiftSchedule(night.id, TripTime.MIN_PER_DAY, night.updatedAt)
        assertTrue(withTimeout(5_000) { viewModel.writeEvents.first() }.contains("已移动"))
        val shifted = db.scheduleDao().getById(night.id)!!
        assertEquals(night.copy(planDate = "2026-10-04", updatedAt = shifted.updatedAt), shifted)

        viewModel.shiftSchedule(night.id, -TripTime.MIN_PER_DAY, night.updatedAt)
        val conflictMessage = withTimeout(5_000) { viewModel.writeEvents.first() }
        assertTrue(conflictMessage.contains("修改"))
        assertTrue("显式旧版本冲突不应发出移动成功反馈", !conflictMessage.contains("已移动"))
        viewModel.shiftSchedule(night.id, TripTime.MIN_PER_DAY, shifted.updatedAt)
        assertTrue(withTimeout(5_000) { viewModel.writeEvents.first() }.contains("须在行程日期内"))
        assertEquals(shifted, db.scheduleDao().getById(night.id))
        assertEquals(day, db.scheduleDao().getById(day.id))
    }

    @Test
    fun `拖拽入口无版本参数时首日前移被拒绝且原日期时长版本不变`() = runBlocking {
        val trip = tripRepository.create("仅开始日期行程拖拽", "2026-12-20", null, listOf("p1"))
        viewModel.load(trip.id)
        awaitUntil { viewModel.trip.value?.id == trip.id }
        assertTrue(saveNewSchedule("startDay", "2026-12-20", 540, 600, trip.id))
        awaitUntil { viewModel.schedules.value.any { it.schedule.id == "startDay" } }
        val before = db.scheduleDao().getById("startDay")!!
        val tripBefore = db.tripDao().getById(trip.id)!!

        viewModel.shiftSchedule("startDay", -TripTime.MIN_PER_DAY)
        val rejected = withTimeout(5_000) { viewModel.writeEvents.first() }
        assertTrue(rejected.contains("开始日之前"))
        assertEquals(before, db.scheduleDao().getById("startDay"))
        assertEquals(tripBefore.updatedAt, db.tripDao().getById(trip.id)!!.updatedAt)
    }

    @Test
    fun `拖拽入口无版本参数时移到结束日之后被拒绝`() = runBlocking {
        loadTrip()
        assertTrue(saveNewSchedule("lastDay", "2026-10-05", 540, 600))
        awaitUntil { viewModel.schedules.value.any { it.schedule.id == "lastDay" } }
        val before = db.scheduleDao().getById("lastDay")!!
        val tripBefore = db.tripDao().getById(tripId)!!

        viewModel.shiftSchedule("lastDay", TripTime.MIN_PER_DAY)
        val rejected = withTimeout(5_000) { viewModel.writeEvents.first() }
        assertTrue(rejected.contains("结束日之后"))
        assertEquals(before, db.scheduleDao().getById("lastDay"))
        assertEquals(tripBefore.updatedAt, db.tripDao().getById(tripId)!!.updatedAt)
    }

    @Test
    fun `存量非法安排日期前移不发未捕获异常并给出提示`() = runBlocking {
        loadTrip()
        assertTrue(saveNewSchedule("s1", "2026-10-01", 540, 600))
        awaitUntil { viewModel.schedules.value.any { it.schedule.id == "s1" } }
        val before = db.scheduleDao().getById("s1")!!
        val corrupted = before.copy(planDate = "bad-date")
        db.scheduleDao().update(corrupted)
        viewModel.refresh()
        awaitUntil {
            viewModel.schedules.value.firstOrNull { it.schedule.id == "s1" }?.schedule?.planDate == "bad-date"
        }
        val tripBefore = db.tripDao().getById(tripId)!!

        val events = CopyOnWriteArrayList<String>()
        val collector = CoroutineScope(Dispatchers.Unconfined).launch {
            viewModel.writeEvents.collect { events += it }
        }
        viewModel.shiftSchedule("s1", -TripTime.MIN_PER_DAY)
        awaitUntil { events.isNotEmpty() }
        collector.cancel()

        assertTrue(events.first().contains("无法解析"))
        assertEquals(corrupted, db.scheduleDao().getById("s1"))
        assertEquals(tripBefore.updatedAt, db.tripDao().getById(tripId)!!.updatedAt)
    }

    @Test
    fun `拖边缘遇到非法安排日期时给出提示且不写入`() = runBlocking {
        loadTrip()
        assertTrue(saveNewSchedule("s1", "2026-10-01", 540, 600))
        awaitUntil { viewModel.schedules.value.any { it.schedule.id == "s1" } }
        val before = db.scheduleDao().getById("s1")!!
        val corrupted = before.copy(planDate = "bad-date")
        db.scheduleDao().update(corrupted)
        viewModel.refresh()
        awaitUntil {
            viewModel.schedules.value.firstOrNull { it.schedule.id == "s1" }?.schedule?.planDate == "bad-date"
        }
        val tripBefore = db.tripDao().getById(tripId)!!

        val events = CopyOnWriteArrayList<String>()
        val collector = CoroutineScope(Dispatchers.Unconfined).launch {
            viewModel.writeEvents.collect { events += it }
        }
        viewModel.resizeSchedule("s1", edge = 1, deltaMin = 15)
        awaitUntil { events.isNotEmpty() }
        collector.cancel()

        assertTrue(events.first().contains("无法解析"))
        assertEquals(corrupted, db.scheduleDao().getById("s1"))
        assertEquals(tripBefore.updatedAt, db.tripDao().getById(tripId)!!.updatedAt)
    }

    @Test
    fun `拖下边缘把跨天尾日推到结束日之后被拒绝`() = runBlocking {
        loadTrip()
        assertTrue(saveNewSchedule("lastDay", "2026-10-05", 1380, 1440))
        awaitUntil { viewModel.schedules.value.any { it.schedule.id == "lastDay" } }
        val before = db.scheduleDao().getById("lastDay")!!
        val tripBefore = db.tripDao().getById(tripId)!!

        viewModel.resizeSchedule("lastDay", edge = 1, deltaMin = 15)
        val rejected = withTimeout(5_000) { viewModel.writeEvents.first() }
        assertTrue(rejected.contains("结束日之后"))
        assertEquals(before, db.scheduleDao().getById("lastDay"))
        assertEquals(tripBefore.updatedAt, db.tripDao().getById(tripId)!!.updatedAt)
    }

    @Test
    fun `仅有开始日期时首日前移被拒绝 次日前移回首日成功`() = runBlocking {
        val trip = tripRepository.create("仅开始日期行程", "2026-12-20", null, listOf("p1"))
        viewModel.load(trip.id)
        awaitUntil { viewModel.trip.value?.id == trip.id }
        assertTrue(saveNewSchedule("startDay", "2026-12-20", 540, 600, trip.id))
        assertTrue(saveNewSchedule("nextDay", "2026-12-21", 540, 660, trip.id))
        awaitUntil { viewModel.schedules.value.size == 2 }

        val first = db.scheduleDao().getById("startDay")!!
        val tripBefore = db.tripDao().getById(trip.id)!!
        viewModel.shiftSchedule("startDay", -TripTime.MIN_PER_DAY, first.updatedAt)
        val rejected = withTimeout(5_000) { viewModel.writeEvents.first() }
        assertTrue(rejected.contains("开始日之前"))
        assertEquals(first, db.scheduleDao().getById("startDay"))
        assertEquals(tripBefore.updatedAt, db.tripDao().getById(trip.id)!!.updatedAt)

        val next = db.scheduleDao().getById("nextDay")!!
        viewModel.shiftSchedule("nextDay", -TripTime.MIN_PER_DAY, next.updatedAt)
        val movedMessage = withTimeout(5_000) { viewModel.writeEvents.first() }
        assertTrue(movedMessage.contains("已移动"))
        val moved = db.scheduleDao().getById("nextDay")!!
        assertEquals("2026-12-20", moved.planDate)
        assertEquals(next.id, moved.id)
        assertEquals(next.placeId, moved.placeId)
        assertEquals(next.startMin, moved.startMin)
        assertEquals(next.endMin - next.startMin, moved.endMin - moved.startMin)
        assertEquals(540, moved.startMin)
        assertEquals(660, moved.endMin)
    }

    @Test
    fun `仅有结束日期时 24 点结束允许而延长到次日 00 点 01 被拒绝`() = runBlocking {
        val trip = tripRepository.create("仅结束日期行程", null, "2026-12-20", listOf("p1"))
        viewModel.load(trip.id)
        awaitUntil { viewModel.trip.value?.id == trip.id }
        assertTrue(saveNewSchedule("midnight", "2026-12-19", 540, 1440, trip.id))
        assertTrue(saveNewSchedule("pastMidnight", "2026-12-19", 540, 1441, trip.id))
        awaitUntil { viewModel.schedules.value.size == 2 }

        val midnight = db.scheduleDao().getById("midnight")!!
        viewModel.shiftSchedule("midnight", TripTime.MIN_PER_DAY, midnight.updatedAt)
        val movedMessage = withTimeout(5_000) { viewModel.writeEvents.first() }
        assertTrue(movedMessage.contains("已移动"))
        val moved = db.scheduleDao().getById("midnight")!!
        assertEquals("2026-12-20", moved.planDate)
        assertEquals(midnight.id, moved.id)
        assertEquals(midnight.placeId, moved.placeId)
        assertEquals(midnight.endMin - midnight.startMin, moved.endMin - moved.startMin)
        assertEquals(1440, moved.endMin)

        val past = db.scheduleDao().getById("pastMidnight")!!
        val tripBeforeReject = db.tripDao().getById(trip.id)!!
        viewModel.shiftSchedule("pastMidnight", TripTime.MIN_PER_DAY, past.updatedAt)
        val rejected = withTimeout(5_000) { viewModel.writeEvents.first() }
        assertTrue(rejected.contains("结束日之后"))
        assertEquals(past, db.scheduleDao().getById("pastMidnight"))
        assertEquals(tripBeforeReject.updatedAt, db.tripDao().getById(trip.id)!!.updatedAt)
    }

    @Test
    fun `未填写日期的行程仍可整段移动`() = runBlocking {
        val trip = tripRepository.create("无日期行程", null, null, listOf("p1"))
        viewModel.load(trip.id)
        awaitUntil { viewModel.trip.value?.id == trip.id }
        assertTrue(saveNewSchedule("s1", "2026-12-20", 540, 600, trip.id))
        awaitUntil { viewModel.schedules.value.size == 1 }
        val before = db.scheduleDao().getById("s1")!!

        viewModel.shiftSchedule("s1", -TripTime.MIN_PER_DAY, before.updatedAt)
        val movedMessage = withTimeout(5_000) { viewModel.writeEvents.first() }
        assertTrue(movedMessage.contains("已移动"))
        val moved = db.scheduleDao().getById("s1")!!
        assertEquals("2026-12-19", moved.planDate)
        assertEquals(before.id, moved.id)
        assertEquals(before.placeId, moved.placeId)
        assertEquals(before.endMin - before.startMin, moved.endMin - moved.startMin)
    }

    @Test
    fun `旧版本移动请求仍被拒绝且成功移动保留归属与时长`() = runBlocking {
        loadTrip()
        assertTrue(saveNewSchedule("s1", "2026-10-01", 540, 600))
        val before = db.scheduleDao().getById("s1")!!
        val tripBefore = db.tripDao().getById(tripId)!!

        val target = before.copy(planDate = "2026-10-02", startMin = 570, endMin = 630)
        val (moved, newTripVersion) = tripRepository.shiftScheduleWithinTripVersioned(target, before.updatedAt)
        assertEquals(before.id, moved.id)
        assertEquals(before.placeId, moved.placeId)
        assertEquals(before.endMin - before.startMin, moved.endMin - moved.startMin)
        assertEquals("2026-10-02", moved.planDate)
        assertTrue(moved.updatedAt > before.updatedAt)
        assertTrue(newTripVersion > tripBefore.updatedAt)
        assertEquals(moved, db.scheduleDao().getById("s1"))

        val conflict = try {
            tripRepository.shiftScheduleWithinTripVersioned(target.copy(planDate = "2026-10-03"), before.updatedAt)
            null
        } catch (e: VersionConflictException) {
            e
        }
        assertTrue(conflict != null)
        assertEquals(moved, db.scheduleDao().getById("s1"))
        assertEquals(newTripVersion, db.tripDao().getById(tripId)!!.updatedAt)
    }

    @Test
    fun `日程已填写但无法解析的日期阻止移动并给出提示`() = runBlocking {
        val trip = tripRepository.create("坏日期行程", "bad-date", null, listOf("p1"))
        viewModel.load(trip.id)
        awaitUntil { viewModel.trip.value?.id == trip.id }
        assertTrue(saveNewSchedule("s1", "2026-12-20", 540, 600, trip.id))
        awaitUntil { viewModel.schedules.value.size == 1 }
        val before = db.scheduleDao().getById("s1")!!
        val tripBefore = db.tripDao().getById(trip.id)!!

        viewModel.shiftSchedule("s1", TripTime.MIN_PER_DAY, before.updatedAt)
        val rejected = withTimeout(5_000) { viewModel.writeEvents.first() }
        assertTrue(rejected.contains("无法解析"))
        assertEquals(before, db.scheduleDao().getById("s1"))
        assertEquals(tripBefore.updatedAt, db.tripDao().getById(trip.id)!!.updatedAt)
    }

    @Test
    fun `结束日日期无法解析时移动写入抛出明确异常`() = runBlocking {
        val trip = tripRepository.create("坏结束日期行程", null, "bad-date", listOf("p1"))
        val (row, tripVersion) = tripRepository.addScheduleVersioned(
            TestDb.schedule("s1", trip.id, "p1", "2026-12-20", 540, 600),
            trip.updatedAt,
        )
        val rejected = try {
            tripRepository.shiftScheduleWithinTripVersioned(row.copy(planDate = "2026-12-21"), row.updatedAt)
            null
        } catch (e: InvalidScheduleException) {
            e
        }
        assertTrue(rejected != null)
        assertTrue(rejected!!.message.orEmpty().contains("结束日期无法解析"))
        assertEquals(row, db.scheduleDao().getById("s1"))
        assertEquals(tripVersion, db.tripDao().getById(trip.id)!!.updatedAt)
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
            "除最新提示外的保留事件都应来自跨天交换或移动成功：$events",
            events.dropLast(1).all { it.contains("跨天") || it.contains("已移动至") },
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
        awaitUntil { events.size >= 2 }
        collector.cancel()
        val row = db.scheduleDao().getById("s1")!!
        assertEquals(570, row.startMin)
        assertEquals(630, row.endMin)
        assertEquals("每次成功拖动都应发出移动反馈：$events", 2, events.size)
        assertTrue("每次成功拖动都应发出移动反馈：$events", events.all { it.contains("已移动至") })
        assertTrue("连续拖动不应误报冲突：$events", events.none { it.contains("修改") || it.contains("失败") })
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
