package com.visualzyzy.chuxingdazi.ui.trip

import com.visualzyzy.chuxingdazi.data.db.ChuxingdaziDatabase
import com.visualzyzy.chuxingdazi.data.db.TestDb
import com.visualzyzy.chuxingdazi.data.repo.PlaceRepositoryImpl
import com.visualzyzy.chuxingdazi.data.repo.ScheduleRepository
import com.visualzyzy.chuxingdazi.data.repo.TripRepository
import com.visualzyzy.chuxingdazi.data.repo.TripRepositoryImpl
import com.visualzyzy.chuxingdazi.data.repo.VersionedTripWrite
import com.visualzyzy.chuxingdazi.ui.common.RenameResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class TripListRenameConcurrencyTest {

    private lateinit var db: ChuxingdaziDatabase
    private lateinit var tripRepository: TripRepositoryImpl
    private lateinit var placeRepository: PlaceRepositoryImpl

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
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        TestDb.closeDb(db)
    }

    private fun viewModel(repo: TripRepository): TripListViewModel = TripListViewModel(
        repo,
        ScheduleRepository(db.scheduleDao()),
        placeRepository,
    )

    @Test
    fun `并发改名只接受一个草稿且旧对话框重复提交仍冲突`() = runBlocking {
        val trip = tripRepository.create("旧名字", null, null, emptyList())
        val allowDraftWrite = CompletableDeferred<Unit>()
        val repo = object : TripRepository by tripRepository {
            override suspend fun updateTripVersioned(
                tripId: String,
                expectedUpdatedAt: Long,
                newName: String?,
                startDate: String?,
                endDate: String?,
            ): VersionedTripWrite {
                if (newName == "草稿") allowDraftWrite.await()
                return tripRepository.updateTripVersioned(tripId, expectedUpdatedAt, newName, startDate, endDate)
            }
        }
        val vm = viewModel(repo)
        val pending = async(start = CoroutineStart.UNDISPATCHED) { vm.rename(trip, "草稿") }
        val renamed = tripRepository.updateTripVersioned(trip.id, trip.updatedAt, "外部名称", null, null).trip

        allowDraftWrite.complete(Unit)
        assertEquals(RenameResult.NameChanged("外部名称"), pending.await())
        assertEquals(RenameResult.NameChanged("外部名称"), vm.rename(trip, "草稿"))
        assertEquals(renamed, tripRepository.getById(trip.id))
        assertEquals(RenameResult.Success, vm.rename(renamed, "草稿"))
        assertEquals("草稿", tripRepository.getById(trip.id)?.name)
    }

    @Test
    fun `只更新行程日期后可改名且保留新日期`() = runBlocking {
        val trip = tripRepository.create("旧名字", null, null, emptyList())
        val updated = tripRepository.updateTripVersioned(
            trip.id, trip.updatedAt, null, "2026-06-01", "2026-06-03",
        ).trip

        assertEquals(RenameResult.Success, viewModel(tripRepository).rename(trip, "新名字"))

        val renamed = tripRepository.getById(trip.id)!!
        assertEquals(updated.copy(name = "新名字", updatedAt = renamed.updatedAt), renamed)
        assertTrue(renamed.updatedAt > updated.updatedAt)
    }

    @Test
    fun `取消异常照常上抛且不阻塞后续改名`() = runBlocking {
        val trip = tripRepository.create("旧名字", null, null, emptyList())
        val onceCancel = CancelOnceTripRepository(tripRepository)
        val vm = viewModel(onceCancel)

        try {
            vm.rename(trip, "名字甲")
            throw AssertionError("取消异常应上抛")
        } catch (_: CancellationException) {
        }

        assertEquals(RenameResult.Success, vm.rename(trip, "名字乙"))
        assertEquals("名字乙", db.tripDao().getById(trip.id)!!.name)
    }
}

private class CancelOnceTripRepository(
    private val delegate: TripRepository,
) : TripRepository by delegate {
    private var cancelled = false

    override suspend fun updateTripVersioned(
        tripId: String,
        expectedUpdatedAt: Long,
        newName: String?,
        startDate: String?,
        endDate: String?,
    ): VersionedTripWrite {
        if (!cancelled) {
            cancelled = true
            throw CancellationException("cancelled")
        }
        return delegate.updateTripVersioned(tripId, expectedUpdatedAt, newName, startDate, endDate)
    }
}
