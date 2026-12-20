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
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

/** 快速连续切换到访状态按顺序串行生效，不读同一旧版本互相撞冲突。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class MapToggleVisitedConcurrencyTest {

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
            RegionHealer(
                db.placeDao(),
                ApplicationProvider.getApplicationContext(),
                CoroutineScope(Dispatchers.Unconfined),
            ),
            DistrictRepository(ApplicationProvider.getApplicationContext(), db.districtDao()),
            ApplicationProvider.getApplicationContext(),
        )

    private fun awaitUntil(timeoutMs: Long = 5_000, block: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (block()) return
            Thread.sleep(10)
        }
        fail("等待条件超时")
    }

    @Test
    fun `快速连点两次按顺序切换且不报假冲突`() = runBlocking {
        db.placeDao().insert(TestDb.place("p1", "西湖"))
        val slow = SlowUpdatePlaceRepository(places)
        val vm = viewModel(slow)
        val events = CopyOnWriteArrayList<VisitedWriteFailure>()
        val collector = CoroutineScope(Dispatchers.Unconfined).launch {
            vm.writeEvents.collect { events += it }
        }
        val place = db.placeDao().getById("p1")!!

        vm.toggleVisited(place)
        vm.toggleVisited(place)

        awaitUntil { slow.successCount == 2 }
        Thread.sleep(50)
        collector.cancel()

        assertFalse("两次切换后回到未到访", db.placeDao().getById("p1")!!.visited)
        assertTrue("不应出现版本冲突提示：$events", events.isEmpty())
        assertEquals(2, slow.attempts)
    }
}

/** 写入前延迟，放大“两协程都读到同一旧版本”的并发窗口。 */
private class SlowUpdatePlaceRepository(
    private val delegate: PlaceRepository,
) : PlaceRepository by delegate {
    @Volatile
    var attempts = 0

    @Volatile
    var successCount = 0

    override suspend fun updateVersioned(
        placeId: String,
        expectedUpdatedAt: Long,
        mutate: (PlaceEntity) -> PlaceEntity,
    ): PlaceEntity {
        attempts += 1
        withContext(Dispatchers.Default) { Thread.sleep(150) }
        val result = delegate.updateVersioned(placeId, expectedUpdatedAt, mutate)
        successCount += 1
        return result
    }
}
