package com.visualzyzy.chuxingdazi.ui.route

import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.tencent.tencentmap.mapsdk.maps.model.LatLng
import com.visualzyzy.chuxingdazi.data.appfunctions.route.RoutePlanningGateway
import com.visualzyzy.chuxingdazi.data.db.ChuxingdaziDatabase
import com.visualzyzy.chuxingdazi.data.db.TestDb
import com.visualzyzy.chuxingdazi.data.repo.CategoryRepositoryImpl
import com.visualzyzy.chuxingdazi.data.repo.PlaceRepositoryImpl
import com.visualzyzy.chuxingdazi.data.repo.TripRepositoryImpl
import com.visualzyzy.chuxingdazi.data.tencent.RoutePlanException
import com.visualzyzy.chuxingdazi.data.tencent.RouteScheme
import com.visualzyzy.chuxingdazi.data.tencent.TravelMode
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.coroutines.suspendCoroutine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@OptIn(ExperimentalCoroutinesApi::class)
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

    private fun viewModel(planner: RoutePlanningGateway = DeferredPlanner()): RouteViewModel = RouteViewModel(
        SavedStateHandle(),
        PlaceRepositoryImpl(db, db.placeDao(), db.placeListDao(), db.tripPlaceDao(), db.scheduleDao(), db.trafficLegDao()),
        TripRepositoryImpl(db, db.tripDao(), db.tripPlaceDao(), db.scheduleDao(), db.placeDao()),
        RouteTransfer(),
        CategoryRepositoryImpl(db, db.categoryDao(), db.placeDao()),
        ApplicationProvider.getApplicationContext(),
        planner,
    )

    private fun stop(i: Int) = RouteViewModel.Stop(
        placeId = "waypoint-$i",
        name = "途经点$i",
        lat = 39.0 + i * 0.0001,
        lng = 117.0 + i * 0.0001,
    )

    @Test
    fun manualLocationDoesNotReplaceANewerFixedOriginOrRequest() {
        val vm = viewModel()
        val first = vm.requestOriginLocation()
        val fixed = stop(2)
        vm.setOrigin(fixed)
        vm.finishOriginLocation(first, 30.0, 120.0)
        assertEquals(fixed, vm.origin.value)
        val old = vm.requestOriginLocation()
        val current = vm.requestOriginLocation()
        vm.finishOriginLocation(old, null, null)
        assertNull(vm.errorMsg.value)
        vm.finishOriginLocation(current, 30.2, 120.1)
        assertEquals(30.2, vm.origin.value!!.lat, 0.00001)
        vm.finishOriginLocation(current, 31.0, 120.1)
        assertEquals(30.2, vm.origin.value!!.lat, 0.00001)
    }

    @Test
    fun oldActionsCannotMoveOrRemoveADifferentWaypoint() {
        val vm = viewModel()
        val a = stop(1)
        val b = stop(2)
        vm.addWayStops(listOf(a, b))
        vm.moveWay(1, 0, b.key)
        vm.moveWay(1, 0, b.key)
        vm.removeWay(1, b.key)
        assertEquals(listOf(b, a), vm.wayStops.value)
        vm.removeWay(0, b.key)
        assertEquals(listOf(a), vm.wayStops.value)
    }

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

    @Test
    fun addWayStops_preservesScheduleRevisitsAndDeduplicatesNewStops() {
        val vm = viewModel()
        val first = stop(1)
        val middle = stop(2)
        val revisit = stop(1)
        val added = stop(3)
        vm.wayStops.value = listOf(first, middle, revisit)

        vm.addWayStops(listOf(stop(1), added, stop(3)))

        assertEquals(listOf(first, middle, revisit, added), vm.wayStops.value)
    }

    @Test
    fun lateFailureDoesNotClearLoadingOrOpenDialogForNewRequest() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val planner = DeferredPlanner()
            val vm = viewModel(planner)
            vm.setOrigin(stop(1))
            vm.setDestination(stop(5))
            vm.addWayStops(listOf(stop(2), stop(3)))
            vm.confirmRoute()
            runCurrent()

            vm.setMode(TravelMode.TRANSIT)
            vm.moveWay(0, 1)
            vm.confirmRoute()
            runCurrent()
            assertEquals(TravelMode.TRANSIT, planner.requests[1].mode)
            assertEquals(listOf(stop(3).lat, stop(2).lat), planner.requests[1].vias.map { it.latitude })

            planner.requests[0].result.resumeWithException(RoutePlanException("旧请求失败", "旧提示"))
            runCurrent()
            assertTrue(vm.loading.value)
            assertNull(vm.planFailDialogMsg.value)
            assertNull(vm.confirmedPlan())
            assertFalse(vm.openPreview { null })

            planner.requests[1].result.resume(listOf(scheme(120)))
            runCurrent()
            assertFalse(vm.loading.value)
            assertEquals(120, vm.confirmedPlan()?.scheme?.durationSec)
            assertTrue(vm.openPreview { null })
            assertTrue(vm.openPreview { null })
            vm.moveWay(1, 0)
            assertNull(RoutePreviewStore.snapshot.value)
            assertNull(vm.confirmedPlan())
            assertTrue(vm.staleLine.value)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun lateSuccessFromSameInputsCannotReplaceNewerPlan() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val planner = DeferredPlanner()
            val vm = viewModel(planner)
            vm.setOrigin(stop(1))
            vm.setDestination(stop(5))
            vm.setMode(TravelMode.TRANSIT)
            vm.confirmRoute()
            runCurrent()
            vm.confirmRoute()
            runCurrent()

            planner.requests[1].result.resume(listOf(scheme(120)))
            runCurrent()
            val selected = vm.confirmedPlan()
            assertEquals(120, selected?.scheme?.durationSec)
            planner.requests[0].result.resume(listOf(scheme(300)))
            runCurrent()
            assertEquals(selected, vm.confirmedPlan())
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun guideExitRefreshMovesMyLocationOriginToNewPositionAndInvalidatesPlan() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val planner = DeferredPlanner()
            val vm = viewModel(planner)
            vm.setMyLocation(30.0, 120.0)
            vm.setDestination(stop(5))
            vm.confirmRoute()
            runCurrent()
            assertEquals(30.0, planner.requests[0].origin.latitude, 0.00001)
            planner.requests[0].result.resume(listOf(scheme(120)))
            runCurrent()
            assertNotNull(vm.confirmedPlan())
            assertTrue(vm.openPreview { null })
            assertNotNull(RoutePreviewStore.snapshot.value)

            val request = vm.requestOriginRefreshAfterGuide(100L)
            assertTrue(request > 0L)
            assertTrue(vm.originRefreshing.value)
            assertNull(vm.confirmedPlan())
            assertFalse(vm.openPreview { null })

            vm.finishOriginRefresh(request, 31.2, 121.3)

            assertFalse(vm.originRefreshing.value)
            val moved = vm.origin.value!!
            assertEquals(31.2, moved.lat, 0.00001)
            assertEquals(121.3, moved.lng, 0.00001)
            assertTrue(moved.isMyLocation)
            assertNull(vm.confirmedPlan())
            assertEquals(RouteViewModel.Phase.PENDING, vm.phase.value)
            assertNull(RoutePreviewStore.snapshot.value)

            vm.confirmRoute()
            runCurrent()
            assertEquals(2, planner.requests.size)
            assertEquals(31.2, planner.requests[1].origin.latitude, 0.00001)
            assertEquals(121.3, planner.requests[1].origin.longitude, 0.00001)
            planner.requests[1].result.resume(listOf(scheme(180)))
            runCurrent()
            assertEquals(180, vm.confirmedPlan()?.scheme?.durationSec)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun lateRefreshCallbackIsDiscardedAfterFixedOriginOrSwap() {
        val vm = viewModel()
        vm.setMyLocation(30.0, 120.0)
        val request = vm.requestOriginRefreshAfterGuide(110L)
        assertTrue(request > 0L)
        assertTrue(vm.originRefreshing.value)

        val fixed = stop(2)
        vm.setOrigin(fixed)
        assertFalse(vm.originRefreshing.value)
        vm.finishOriginRefresh(request, 31.0, 121.0)

        assertEquals(fixed, vm.origin.value)
        assertFalse(vm.origin.value!!.isMyLocation)
        assertFalse(vm.originRefreshing.value)

        val swapped = viewModel()
        swapped.setMyLocation(30.0, 120.0)
        swapped.setDestination(stop(5))
        val swapRequest = swapped.requestOriginRefreshAfterGuide(111L)
        assertTrue(swapRequest > 0L)
        swapped.swapEnds()
        swapped.finishOriginRefresh(swapRequest, 31.0, 121.0)
        assertEquals(stop(5).placeId, swapped.origin.value!!.placeId)
        assertEquals(stop(5).lat, swapped.origin.value!!.lat, 0.00001)
        assertFalse(swapped.originRefreshing.value)
    }

    @Test
    fun consecutiveRefreshesOnlyApplyTheLatestRequest() {
        val vm = viewModel()
        vm.setMyLocation(30.0, 120.0)
        val first = vm.requestOriginRefreshAfterGuide(120L)
        val second = vm.requestOriginRefreshAfterGuide(121L)
        assertTrue(first > 0L)
        assertTrue(second > 0L)
        assertTrue(first != second)

        vm.finishOriginRefresh(first, 31.0, 121.0)
        assertEquals(30.0, vm.origin.value!!.lat, 0.00001)
        assertTrue(vm.originRefreshing.value)

        vm.finishOriginRefresh(second, 32.0, 122.0)
        assertEquals(32.0, vm.origin.value!!.lat, 0.00001)
        assertTrue(vm.origin.value!!.isMyLocation)
        assertFalse(vm.originRefreshing.value)
    }

    @Test
    fun refreshWithSameCoordinatesKeepsConfirmedPlanAndPreview() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val planner = DeferredPlanner()
            val vm = viewModel(planner)
            vm.setMyLocation(30.0, 120.0)
            vm.setDestination(stop(5))
            vm.confirmRoute()
            runCurrent()
            planner.requests[0].result.resume(listOf(scheme(120)))
            runCurrent()
            assertTrue(vm.openPreview { null })

            val request = vm.requestOriginRefreshAfterGuide(130L)
            vm.finishOriginRefresh(request, 30.0, 120.0)

            assertFalse(vm.originRefreshing.value)
            assertEquals(120, vm.confirmedPlan()?.scheme?.durationSec)
            assertEquals(RouteViewModel.Phase.PLANNED, vm.phase.value)
            assertTrue(vm.openPreview { null })
            assertNotNull(RoutePreviewStore.snapshot.value)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun refreshWithinTenMetersKeepsPlanButBeyondTenMetersInvalidates() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val planner = DeferredPlanner()
            val vm = viewModel(planner)
            vm.setMyLocation(30.0, 120.0)
            vm.setDestination(stop(5))
            vm.confirmRoute()
            runCurrent()
            planner.requests[0].result.resume(listOf(scheme(120)))
            runCurrent()
            assertTrue(vm.openPreview { null })

            // 约 5.6 米抖动视为原地未动，保留已确认方案。
            val jitter = vm.requestOriginRefreshAfterGuide(131L)
            vm.finishOriginRefresh(jitter, 30.00005, 120.0)
            assertEquals(120, vm.confirmedPlan()?.scheme?.durationSec)
            assertTrue(vm.openPreview { null })
            assertEquals(30.0, vm.origin.value!!.lat, 0.0)

            // 约 22 米移动视为位置变化，旧方案失效并清除预览。
            val moved = vm.requestOriginRefreshAfterGuide(132L)
            vm.finishOriginRefresh(moved, 30.0002, 120.0)
            assertNull(vm.confirmedPlan())
            assertNull(RoutePreviewStore.snapshot.value)
            assertEquals(RouteViewModel.Phase.PENDING, vm.phase.value)
            assertEquals(30.0002, vm.origin.value!!.lat, 0.0)
            assertTrue(vm.origin.value!!.isMyLocation)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun refreshTenMeterBoundaryKeepsOriginWithinThresholdAndReplacesBeyond() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val planner = DeferredPlanner()
            val vm = viewModel(planner)
            vm.setMyLocation(0.0, 0.0)
            vm.setDestination(stop(5))
            vm.confirmRoute()
            runCurrent()
            planner.requests[0].result.resume(listOf(scheme(120)))
            runCurrent()
            val originalOrigin = vm.origin.value!!
            assertTrue(vm.openPreview { null })

            // 9.99 米仍在阈值内：起点实例与方案保留。
            val withinLat = Math.toDegrees(9.99 / 6371000.0)
            val within = vm.requestOriginRefreshAfterGuide(310L)
            assertTrue(within > 0L)
            vm.finishOriginRefresh(within, withinLat, 0.0)

            assertFalse(vm.originRefreshing.value)
            assertNull(vm.errorMsg.value)
            assertSame(originalOrigin, vm.origin.value)
            assertEquals(originalOrigin.key, vm.origin.value!!.key)
            assertTrue(vm.origin.value!!.isMyLocation)
            assertEquals(0.0, vm.origin.value!!.lat, 0.0)
            assertEquals(120, vm.confirmedPlan()?.scheme?.durationSec)
            assertTrue(vm.openPreview { null })
            assertNotNull(RoutePreviewStore.snapshot.value)
            assertEquals(withinLat, vm.myLocation.value!![0], 0.0)

            // 10.01 米越过阈值：setOrigin 生效并让旧方案失效。
            val beyondLat = Math.toDegrees(10.01 / 6371000.0)
            val beyond = vm.requestOriginRefreshAfterGuide(311L)
            assertTrue(beyond > 0L)
            vm.finishOriginRefresh(beyond, beyondLat, 0.0)

            assertFalse(vm.originRefreshing.value)
            assertNull(vm.errorMsg.value)
            assertNotSame(originalOrigin, vm.origin.value)
            assertEquals(beyondLat, vm.origin.value!!.lat, 0.0)
            assertEquals(0.0, vm.origin.value!!.lng, 0.0)
            assertTrue(vm.origin.value!!.isMyLocation)
            assertNull(vm.confirmedPlan())
            assertNull(RoutePreviewStore.snapshot.value)
            assertEquals(RouteViewModel.Phase.PENDING, vm.phase.value)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun nonFiniteRefreshCoordinatesAreRejectedAsFailure() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val planner = DeferredPlanner()
            val vm = viewModel(planner)
            vm.setMyLocation(30.0, 120.0)
            vm.setDestination(stop(5))
            vm.confirmRoute()
            runCurrent()
            planner.requests[0].result.resume(listOf(scheme(120)))
            runCurrent()
            assertTrue(vm.openPreview { null })
            val originalOrigin = vm.origin.value!!
            val originalMyLocation = vm.myLocation.value!!.copyOf()

            val invalidCallbacks = listOf(
                Double.NaN to 120.0,
                30.0 to Double.NaN,
                Double.POSITIVE_INFINITY to 120.0,
                30.0 to Double.NEGATIVE_INFINITY,
            )
            invalidCallbacks.forEachIndexed { index, (lat, lng) ->
                val request = vm.requestOriginRefreshAfterGuide(400L + index)
                assertTrue(request > 0L)
                assertTrue(vm.originRefreshing.value)
                vm.finishOriginRefresh(request, lat, lng)

                assertFalse(vm.originRefreshing.value)
                assertSame(originalOrigin, vm.origin.value)
                assertTrue(vm.origin.value!!.isMyLocation)
                assertArrayEquals(originalMyLocation, vm.myLocation.value, 0.0)
                assertTrue(vm.errorMsg.value.orEmpty().contains("未能更新当前位置"))
                assertEquals(120, vm.confirmedPlan()?.scheme?.durationSec)
                assertTrue(vm.openPreview { null })
            }
            assertNotNull(RoutePreviewStore.snapshot.value)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun nonFiniteManualLocationCallbacksAreRejectedAsFailure() {
        val vm = viewModel()
        vm.setMyLocation(30.0, 120.0)
        val fixed = stop(4)
        vm.setOrigin(fixed)
        val originalMyLocation = vm.myLocation.value!!.copyOf()

        listOf(
            Double.NaN to 120.0,
            30.0 to Double.NaN,
            Double.POSITIVE_INFINITY to 120.0,
            30.0 to Double.NEGATIVE_INFINITY,
        ).forEach { (lat, lng) ->
            val request = vm.requestOriginLocation()
            vm.finishOriginLocation(request, lat, lng)

            assertEquals(fixed, vm.origin.value)
            assertArrayEquals(originalMyLocation, vm.myLocation.value, 0.0)
            assertTrue(vm.errorMsg.value.orEmpty().contains("未获取到定位"))
            assertFalse(vm.originRefreshing.value)
        }

        // 刷新途中改用定位图标重试时，无效坐标同样结束刷新态并保留原起点。
        val retryVm = viewModel()
        retryVm.setMyLocation(30.0, 120.0)
        val refresh = retryVm.requestOriginRefreshAfterGuide(320L)
        assertTrue(refresh > 0L)
        assertTrue(retryVm.originRefreshing.value)
        val manual = retryVm.requestOriginLocation()
        assertFalse(retryVm.originRefreshing.value)
        retryVm.finishOriginLocation(manual, Double.NaN, 120.0)

        assertFalse(retryVm.originRefreshing.value)
        assertEquals(30.0, retryVm.origin.value!!.lat, 0.0)
        assertEquals(120.0, retryVm.origin.value!!.lng, 0.0)
        assertTrue(retryVm.origin.value!!.isMyLocation)
        assertArrayEquals(doubleArrayOf(30.0, 120.0), retryVm.myLocation.value, 0.0)
        assertTrue(retryVm.errorMsg.value.orEmpty().contains("未获取到定位"))
    }

    @Test
    fun nonFiniteSetMyLocationIsRejectedAsFailure() {
        val vm = viewModel()
        vm.setMyLocation(Double.NaN, 120.0)
        assertNull(vm.myLocation.value)
        assertNull(vm.origin.value)
        assertTrue(vm.myLocationFailed.value)

        vm.setDestination(stop(5))
        vm.setMyLocation(30.0, Double.POSITIVE_INFINITY)
        assertNull(vm.myLocation.value)
        assertNull(vm.origin.value)
        assertTrue(vm.myLocationFailed.value)

        vm.setMyLocation(30.0, 120.0)
        val validOrigin = vm.origin.value!!
        val validMyLocation = vm.myLocation.value!!.copyOf()
        assertFalse(vm.myLocationFailed.value)

        vm.setMyLocation(Double.NEGATIVE_INFINITY, 121.0)
        assertSame(validOrigin, vm.origin.value)
        assertArrayEquals(validMyLocation, vm.myLocation.value, 0.0)
        assertTrue(vm.myLocationFailed.value)
    }

    @Test
    fun refreshFailureShowsClearMessageKeepsOriginAndAllowsRetry() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val planner = DeferredPlanner()
            val vm = viewModel(planner)
            vm.setMyLocation(30.0, 120.0)
            vm.setDestination(stop(5))
            vm.confirmRoute()
            runCurrent()
            planner.requests[0].result.resume(listOf(scheme(120)))
            runCurrent()

            val request = vm.requestOriginRefreshAfterGuide(140L)
            vm.finishOriginRefresh(request, null, null, denied = true)

            assertFalse(vm.originRefreshing.value)
            val kept = vm.origin.value!!
            assertEquals(30.0, kept.lat, 0.00001)
            assertEquals(120.0, kept.lng, 0.00001)
            assertTrue(kept.isMyLocation)
            assertTrue(vm.errorMsg.value.orEmpty().contains("未能更新当前位置"))
            assertEquals(30.0, vm.confirmedPlan()?.input?.origin?.lat ?: Double.NaN, 0.00001)

            assertFalse(vm.originRefreshing.value)
            val retry = vm.requestOriginLocation()
            assertTrue(retry > 0L)
            assertFalse(vm.originRefreshing.value)
            assertNull(vm.errorMsg.value)
            vm.finishOriginLocation(retry, 31.5, 121.5)
            assertFalse(vm.originRefreshing.value)
            assertNull(vm.errorMsg.value)
            assertTrue(vm.origin.value!!.isMyLocation)
            assertEquals(31.5, vm.origin.value!!.lat, 0.00001)
            assertNull(vm.confirmedPlan())

            val fixedVm = viewModel()
            val fixed = stop(3)
            fixedVm.setOrigin(fixed)
            assertEquals(0L, fixedVm.requestOriginRefreshAfterGuide(141L))
            assertFalse(fixedVm.originRefreshing.value)
            assertEquals(fixed, fixedVm.origin.value)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun initialLocationOnlyFillsEmptyOriginAndGuideTimestampRunsOnce() {
        val fixedVm = viewModel()
        val fixed = stop(4)
        fixedVm.setOrigin(fixed)
        fixedVm.setMyLocation(30.0, 120.0)
        assertEquals(fixed, fixedVm.origin.value)

        val vm = viewModel()
        vm.setMyLocation(30.0, 120.0)
        assertTrue(vm.origin.value!!.isMyLocation)
        assertEquals(0L, vm.requestOriginRefreshAfterGuide(0L))
        assertEquals(0L, vm.requestOriginRefreshAfterGuide(-5L))

        val first = vm.requestOriginRefreshAfterGuide(500L)
        assertTrue(first > 0L)
        assertEquals(0L, vm.requestOriginRefreshAfterGuide(500L))
        assertTrue(vm.originRefreshing.value)
        vm.finishOriginRefresh(first, 31.0, 121.0)
        assertEquals(31.0, vm.origin.value!!.lat, 0.00001)
        assertEquals(0L, vm.requestOriginRefreshAfterGuide(500L))

        val second = vm.requestOriginRefreshAfterGuide(501L)
        assertTrue(second > 0L)
        assertEquals(0L, vm.requestOriginRefreshAfterGuide(501L))
        vm.finishOriginRefresh(second, 32.0, 122.0)
        assertEquals(32.0, vm.origin.value!!.lat, 0.00001)
        assertFalse(vm.originRefreshing.value)
    }

    @Test
    fun refreshBlocksStartingNavigationWithOldPlan() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val planner = DeferredPlanner()
            val vm = viewModel(planner)
            vm.setMyLocation(30.0, 120.0)
            vm.setDestination(stop(5))
            vm.confirmRoute()
            runCurrent()
            planner.requests[0].result.resume(listOf(scheme(120)))
            runCurrent()
            assertNotNull(vm.confirmedPlan())

            val request = vm.requestOriginRefreshAfterGuide(150L)
            assertTrue(request > 0L)
            assertTrue(vm.originRefreshing.value)
            assertNull(vm.confirmedPlan())
            assertFalse(vm.openPreview { null })
        } finally {
            Dispatchers.resetMain()
        }
    }

    private fun scheme(durationSec: Int) = RouteScheme(durationSec, 2000, null, emptyList())

    private class DeferredPlanner : RoutePlanningGateway {
        data class Pending(
            val mode: TravelMode,
            val origin: LatLng,
            val destination: LatLng,
            val vias: List<LatLng>,
            val result: Continuation<List<RouteScheme>>,
        )

        val requests = mutableListOf<Pending>()

        override suspend fun plan(
            mode: TravelMode,
            origin: LatLng,
            destination: LatLng,
            wayPoints: List<LatLng>,
            city: String,
            departureEpochSec: Long?,
        ): List<RouteScheme> = suspendCoroutine {
            requests += Pending(mode, origin, destination, wayPoints, it)
        }
    }
}
