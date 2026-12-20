package com.visualzyzy.chuxingdazi.ui.trip

import com.visualzyzy.chuxingdazi.data.db.ChuxingdaziDatabase
import com.visualzyzy.chuxingdazi.data.db.TestDb
import com.visualzyzy.chuxingdazi.data.db.dao.ScheduleDao
import com.visualzyzy.chuxingdazi.data.db.entity.ScheduleEntity
import com.visualzyzy.chuxingdazi.data.repo.CategoryRepositoryImpl
import com.visualzyzy.chuxingdazi.data.repo.PlaceRepositoryImpl
import com.visualzyzy.chuxingdazi.data.repo.TripRepository
import com.visualzyzy.chuxingdazi.data.repo.TripRepositoryImpl
import java.time.LocalDate
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class NewTripCreateTest {
    private lateinit var db: ChuxingdaziDatabase
    private val startDate = LocalDate.of(2026, 10, 1)
    private val placeIds = setOf("p1", "p2", "p3", "p4")
    private val times = mapOf("p1" to (523 to 600), "p2" to (720 to 720), "p3" to (1370 to 1500))

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        db = TestDb.create()
        runBlocking {
            placeIds.forEach { id -> db.placeDao().insert(TestDb.place(id, "点位 $id")) }
        }
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        TestDb.closeDb(db)
    }

    private fun repository(scheduleDao: ScheduleDao) =
        TripRepositoryImpl(db, db.tripDao(), db.tripPlaceDao(), scheduleDao, db.placeDao())

    private fun viewModel(repo: TripRepository) = NewTripViewModel(
        repo,
        PlaceRepositoryImpl(
            db, db.placeDao(), db.placeListDao(), db.tripPlaceDao(), db.scheduleDao(), db.trafficLegDao(),
        ),
        CategoryRepositoryImpl(db, db.categoryDao(), db.placeDao()),
    )

    @Test
    fun `预填只提交已选点位的完整时段`() {
        val hotel = PlaceTimeInput(startMin = 1400, endMin = 1510, hasEnd = true)
        val draft = mapOf(
            "p1" to hotel,
            "p2" to PlaceTimeInput(startMin = 720),
            "p3" to PlaceTimeInput(startMin = 540, endMin = 600, hasEnd = true),
        )
        val selected = listOf("p1", "p2", "p4")

        assertEquals(mapOf("p1" to (1400 to 1510)), initialTripTimes(startDate, selected, draft))
        assertTrue(initialTripTimes(null, selected, draft).isEmpty())
    }

    @Test
    fun `移除已删除的点位后可继续提交其余草稿`() {
        val selected = listOf("p1", "p2")
        val available = mapOf("p2" to TestDb.place("p2", "车站"))
        val inputs = mapOf(
            "p1" to PlaceTimeInput(startMin = 540, endMin = 600, hasEnd = true),
            "p2" to PlaceTimeInput(startMin = 660, endMin = 720, hasEnd = true),
        )

        assertEquals("有已删除的点位，请移除后再创建", newTripFormError(selected, available, inputs))
        assertNull(newTripFormError(selected - "p1", available, inputs - "p1"))
    }

    @Test
    fun `调整开始或结束时间都不能提交超过三十天的安排`() {
        val selected = listOf("p1")
        val available = mapOf("p1" to TestDb.place("p1", "酒店"))
        val valid = PlaceTimeInput(startMin = 540, endMin = 540 + 30 * 1440, hasEnd = true)
        val tooLong = "「酒店」的安排不能超过 30 天，请调整时间"

        assertNull(newTripFormError(selected, available, mapOf("p1" to valid)))
        assertEquals(
            tooLong,
            newTripFormError(selected, available, mapOf("p1" to valid.copy(endMin = valid.endMin + 1))),
        )
        assertEquals(
            tooLong,
            newTripFormError(selected, available, mapOf("p1" to valid.copy(startMin = 539))),
        )
    }

    @Test
    fun `初始安排全部提交后另一端可以改名且期间重复提交只建一次`() = runBlocking {
        val firstInsert = CompletableDeferred<String>()
        val continueCreation = CompletableDeferred<Unit>()
        val dao = db.scheduleDao()
        val repo = repository(object : ScheduleDao by dao {
            override suspend fun insert(schedule: ScheduleEntity) {
                dao.insert(schedule)
                if (schedule.placeId == "p1") {
                    firstInsert.complete(schedule.tripId)
                    continueCreation.await()
                }
            }
        })
        val vm = viewModel(repo)
        val created = CompletableDeferred<String>()
        val duplicate = CompletableDeferred<String>()
        vm.create("新行程", startDate, null, placeIds, times) { created.complete(it) }
        val tripId = withTimeout(5_000) { firstInsert.await() }
        val rename = async(start = CoroutineStart.UNDISPATCHED) {
            val visibleTrip = requireNotNull(repo.getById(tripId))
            assertEquals(times.keys, repo.schedulesForTrip(tripId).map { it.schedule.placeId }.toSet())
            repo.updateTripVersioned(tripId, visibleTrip.updatedAt, "外部改名", null, null)
        }
        try {
            assertTrue(vm.isCreating.value)
            vm.create("重复点击", startDate, null, placeIds, times) { duplicate.complete(it) }
        } finally {
            continueCreation.complete(Unit)
        }

        assertEquals(tripId, withTimeout(5_000) { created.await() })
        assertEquals("外部改名", withTimeout(5_000) { rename.await() }.trip.name)
        assertFalse(duplicate.isCompleted)
        assertEquals(listOf(tripId), db.tripDao().getAll().map { it.id })
        val saved = repo.schedulesForTrip(tripId).map { it.schedule }
        assertEquals(times, saved.associate { it.placeId to (it.startMin to it.endMin) })
        assertTrue(saved.all { it.planDate == startDate.toString() })
        assertEquals(listOf("p4"), repo.unscheduledPlaces(tripId).map { it.id })
    }

    @Test
    fun `第二段写入失败时成员和第一段一起回滚且原草稿可重试`() = runBlocking {
        val attempted = mutableListOf<ScheduleEntity>()
        var failSecondInsert = true
        val dao = db.scheduleDao()
        val repo = repository(object : ScheduleDao by dao {
            override suspend fun insert(schedule: ScheduleEntity) {
                dao.insert(schedule)
                attempted += schedule
                if (failSecondInsert && schedule.placeId == "p2") error("写入失败")
            }
        })
        val vm = viewModel(repo)
        val created = CompletableDeferred<String>()

        vm.create("新行程", startDate, null, placeIds, times) { created.complete(it) }
        withTimeout(5_000) { vm.isCreating.first { !it } }

        assertEquals(listOf("p1", "p2"), attempted.map { it.placeId })
        assertFalse(created.isCompleted)
        assertTrue(vm.creationError.value!!.contains("输入已保留"))
        assertTrue(db.tripDao().getAll().isEmpty())
        assertTrue(repo.membersForTrip(attempted.first().tripId).isEmpty())
        assertTrue(dao.allForBackup().isEmpty())

        failSecondInsert = false
        vm.create("新行程", startDate, null, placeIds, times) { created.complete(it) }
        val tripId = withTimeout(5_000) { created.await() }
        assertEquals(listOf(tripId), db.tripDao().getAll().map { it.id })
        assertEquals(placeIds, repo.membersForTrip(tripId).map { it.placeId }.toSet())
        assertEquals(3, repo.schedulesForTrip(tripId).size)
        assertNull(vm.creationError.value)
    }
}
