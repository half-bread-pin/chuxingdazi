package com.visualzyzy.chuxingdazi.ui.trip

import com.visualzyzy.chuxingdazi.data.db.ChuxingdaziDatabase
import com.visualzyzy.chuxingdazi.data.db.TestDb
import com.visualzyzy.chuxingdazi.data.db.entity.TripEntity
import com.visualzyzy.chuxingdazi.data.repo.PlaceRepositoryImpl
import com.visualzyzy.chuxingdazi.data.repo.ScheduleRepository
import com.visualzyzy.chuxingdazi.data.repo.TripRepository
import com.visualzyzy.chuxingdazi.data.repo.TripRepositoryImpl
import com.visualzyzy.chuxingdazi.ui.common.RenameResult
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

/** 行程改名读取阶段 IO 异常走失败结果而非从协程逃逸，协程取消照常上抛。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class TripListRenameFailureTest {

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
    fun `读取阶段 IO 异常返回失败结果不逃逸`() = runBlocking {
        val trip = staleTrip()
        val vm = viewModel(ThrowingGetByIdTripRepository(tripRepository, IOException("disk")))

        assertEquals(RenameResult.Failed, vm.rename(trip, "新名字"))
    }

    @Test
    fun `打开改名后被删除时返回不存在`() = runBlocking {
        val trip = tripRepository.create("旧名字", null, null, emptyList())
        tripRepository.delete(trip.id)

        assertEquals(RenameResult.NotFound, viewModel(tripRepository).rename(trip, "新名字"))
    }

    @Test
    fun `读取阶段取消异常照常上抛`() = runBlocking {
        val trip = staleTrip()
        val vm = viewModel(
            ThrowingGetByIdTripRepository(tripRepository, CancellationException("cancelled")),
        )
        try {
            vm.rename(trip, "新名字")
            fail("取消异常应上抛")
        } catch (expected: CancellationException) {
            // expected
        }
    }

    private suspend fun staleTrip(): TripEntity {
        val trip = tripRepository.create("旧名字", null, null, emptyList())
        tripRepository.updateTripVersioned(trip.id, trip.updatedAt, "外部名称", null, null)
        return trip
    }
}

private class ThrowingGetByIdTripRepository(
    private val delegate: TripRepository,
    private val error: Throwable,
) : TripRepository by delegate {
    override suspend fun getById(id: String): TripEntity? = throw error
}
