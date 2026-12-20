package com.visualzyzy.chuxingdazi.ui.map

import androidx.test.core.app.ApplicationProvider
import com.visualzyzy.chuxingdazi.data.db.ChuxingdaziDatabase
import com.visualzyzy.chuxingdazi.data.db.TestDb
import com.visualzyzy.chuxingdazi.data.db.entity.PlaceEntity
import com.visualzyzy.chuxingdazi.data.region.DistrictRepository
import com.visualzyzy.chuxingdazi.data.repo.CategoryRepositoryImpl
import com.visualzyzy.chuxingdazi.data.repo.ListRepositoryImpl
import com.visualzyzy.chuxingdazi.data.repo.PlaceRepository
import com.visualzyzy.chuxingdazi.data.repo.PlaceRepositoryImpl
import com.visualzyzy.chuxingdazi.data.repo.RegionHealer
import com.visualzyzy.chuxingdazi.data.repo.TripRepositoryImpl
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

/** S03 到访切换遇到并发删除（点位在读取/写入之间消失）只提示、不崩溃。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class MapConcurrentDeleteTest {

    private lateinit var db: ChuxingdaziDatabase
    private lateinit var places: PlaceRepositoryImpl

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        db = TestDb.create()
        places = PlaceRepositoryImpl(
            db, db.placeDao(), db.placeListDao(), db.tripPlaceDao(), db.scheduleDao(), db.trafficLegDao(),
        )
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        TestDb.closeDb(db)
    }

    private fun viewModel(repo: PlaceRepository = places): MapViewModel =
        MapViewModel(
            repo,
            CategoryRepositoryImpl(db, db.categoryDao(), db.placeDao()),
            ListRepositoryImpl(db, db.listDao(), db.placeListDao()),
            TripRepositoryImpl(db, db.tripDao(), db.tripPlaceDao(), db.scheduleDao(), db.placeDao()),
            RegionHealer(db.placeDao(), ApplicationProvider.getApplicationContext(), CoroutineScope(Dispatchers.Unconfined)),
            DistrictRepository(ApplicationProvider.getApplicationContext(), db.districtDao()),
            ApplicationProvider.getApplicationContext(),
        )

    private suspend fun awaitUntil(timeoutMs: Long = 5_000, block: suspend () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (block()) return
            kotlinx.coroutines.delay(10)
        }
        fail("等待条件超时")
    }

    @Test
    fun `到访切换时点位已被删除提示且不崩溃`() = runBlocking {
        val place = TestDb.place("p1", "西湖")
        db.placeDao().insert(place)
        val vm = viewModel()
        val events = CopyOnWriteArrayList<VisitedWriteFailure>()
        val job = CoroutineScope(Dispatchers.Unconfined).launch {
            vm.writeEvents.collect { events += it }
        }

        db.placeDao().deleteById("p1")
        vm.toggleVisited(place)

        awaitUntil { events.isNotEmpty() }
        job.cancel()
        assertEquals(place.id, events.first().placeId)
        assertTrue(events.first().message.contains("删除"))
    }

    @Test
    fun `到访切换写入时点位被并发删除提示且不崩溃`() = runBlocking {
        val place = TestDb.place("p1", "西湖")
        db.placeDao().insert(place)
        val vm = viewModel(DeletedDuringWritePlaceRepository(places))
        val events = CopyOnWriteArrayList<VisitedWriteFailure>()
        val job = CoroutineScope(Dispatchers.Unconfined).launch {
            vm.writeEvents.collect { events += it }
        }

        vm.toggleVisited(place)

        awaitUntil { events.isNotEmpty() }
        job.cancel()
        assertEquals(place.id, events.first().placeId)
        assertTrue(events.first().message.contains("删除"))
    }
}

private class DeletedDuringWritePlaceRepository(private val delegate: PlaceRepository) : PlaceRepository by delegate {
    override suspend fun updateVersioned(
        placeId: String,
        expectedUpdatedAt: Long,
        mutate: (PlaceEntity) -> PlaceEntity,
    ): PlaceEntity = throw IllegalArgumentException("点位不存在")
}
