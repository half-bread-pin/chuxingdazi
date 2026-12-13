package com.visualzyzy.chuxingdazi.ui.route

import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.visualzyzy.chuxingdazi.data.db.ChuxingdaziDatabase
import com.visualzyzy.chuxingdazi.data.db.TestDb
import com.visualzyzy.chuxingdazi.data.repo.CategoryRepositoryImpl
import com.visualzyzy.chuxingdazi.data.repo.PlaceRepositoryImpl
import com.visualzyzy.chuxingdazi.data.repo.TripRepositoryImpl
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 2026-11-27 #29 UI 途经点上限 8→15（实施方案 §七/§十）：用户明令免真机，
 * 本用例是唯一功能验证通道——15 个通过、第 16 个拒绝且 errorMsg 文案锁定。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaypointLimitTest {

    private lateinit var db: ChuxingdaziDatabase

    @Before
    fun setUp() {
        db = TestDb.create()
    }

    @After
    fun tearDown() {
        TestDb.closeDb(db)
    }

    private fun viewModel(): RouteViewModel = RouteViewModel(
        SavedStateHandle(),
        PlaceRepositoryImpl(db, db.placeDao(), db.placeListDao(), db.tripPlaceDao(), db.scheduleDao(), db.trafficLegDao()),
        TripRepositoryImpl(db, db.tripDao(), db.tripPlaceDao(), db.scheduleDao(), db.placeDao()),
        RouteTransfer(),
        CategoryRepositoryImpl(db, db.categoryDao(), db.placeDao()),
        ApplicationProvider.getApplicationContext(),
    )

    private fun stop(i: Int) = RouteViewModel.Stop(
        placeId = "waypoint-$i",
        name = "途经点$i",
        lat = 39.0 + i * 0.0001,
        lng = 117.0 + i * 0.0001,
    )

    @Test
    fun addWayStops_acceptsFifteenAndRejectsSixteenth() {
        val vm = viewModel()
        vm.addWayStops((1..15).map(::stop))
        assertEquals(15, vm.wayStops.value.size)
        assertNull("15 个途经点不得报错", vm.errorMsg.value)

        vm.addWayStops(listOf(stop(16)))
        assertEquals("第 16 个必须拒绝", 15, vm.wayStops.value.size)
        assertEquals("途经点最多 15 个", vm.errorMsg.value)
        assertEquals("waypoint-15", vm.wayStops.value.last().placeId)
    }
}
