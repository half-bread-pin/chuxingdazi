package com.visualzyzy.chuxingdazi.data.navi

import com.tencent.tencentmap.mapsdk.maps.model.LatLng
import com.visualzyzy.chuxingdazi.data.tencent.RouteStepKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 地铁进站切换三件套纯函数单测：
 * - [shouldEnterSubwayStation]：120m 内直接进站；地下定位持续 6s 且 400m 内进站；
 * - [shouldShowEnterStationButton]：「我已进站」按钮可见性（两个地铁段之间的步行段恒显）；
 * - [chooseWalkOrigin]：出站后步行起点选择（不可信定位时按下车站起算并等待重算）。
 * 坐标取天津一带，纬度 0.001° ≈ 111m。
 */
class BusEnterStationTest {

    private val station = 39.1000 to 117.2000

    private fun near(degLat: Double): Pair<Double, Double> = station.first + degLat to station.second

    // ---- shouldEnterSubwayStation ----

    @Test
    fun within120m_entersRegardlessOfTrust() {
        val (lat, lng) = near(0.0005) // ≈55m
        assertTrue(shouldEnterSubwayStation(station.first, station.second, lat, lng, trusted = false, untrustedSinceMs = null, nowMs = 0, seenTrustedInWalk = false))
        assertTrue(shouldEnterSubwayStation(station.first, station.second, lat, lng, trusted = true, untrustedSinceMs = null, nowMs = 0, seenTrustedInWalk = true))
    }

    @Test
    fun missingBoardCoords_neverEnters() {
        assertFalse(shouldEnterSubwayStation(null, null, 39.1, 117.2, true, null, 0, true))
        assertFalse(shouldEnterSubwayStation(39.1, null, 39.1, 117.2, true, null, 0, true))
    }

    @Test
    fun undergroundFor6sWithin400m_enters() {
        val (lat, lng) = near(0.003) // ≈333m
        assertTrue(
            shouldEnterSubwayStation(
                station.first, station.second, lat, lng,
                trusted = false,
                untrustedSinceMs = 1_000L,
                nowMs = 7_000L,
                seenTrustedInWalk = true,
            ),
        )
    }

    @Test
    fun undergroundLessThan6s_doesNotEnter() {
        val (lat, lng) = near(0.003)
        assertFalse(
            shouldEnterSubwayStation(
                station.first, station.second, lat, lng,
                trusted = false,
                untrustedSinceMs = 2_000L,
                nowMs = 7_000L,
                seenTrustedInWalk = true,
            ),
        )
    }

    @Test
    fun undergroundBeyond400m_doesNotEnter() {
        val (lat, lng) = near(0.005) // ≈556m
        assertFalse(
            shouldEnterSubwayStation(
                station.first, station.second, lat, lng,
                trusted = false,
                untrustedSinceMs = 0L,
                nowMs = 10_000L,
                seenTrustedInWalk = true,
            ),
        )
    }

    @Test
    fun neverTrustedInWalk_doesNotEnter() {
        val (lat, lng) = near(0.003)
        assertFalse(
            shouldEnterSubwayStation(
                station.first, station.second, lat, lng,
                trusted = false,
                untrustedSinceMs = 0L,
                nowMs = 10_000L,
                seenTrustedInWalk = false,
            ),
        )
    }

    // ---- shouldShowEnterStationButton ----

    private fun visible(
        isWalk: Boolean = true,
        nextIsSubway: Boolean = true,
        prevIsSubway: Boolean = false,
        lat: Double? = station.first,
        lng: Double? = station.second,
    ) = shouldShowEnterStationButton(isWalk, nextIsSubway, prevIsSubway, station.first, station.second, lat, lng)

    @Test
    fun within500m_showsButton() {
        val (lat, lng) = near(0.004) // ≈444m
        assertTrue(visible(lat = lat, lng = lng))
    }

    @Test
    fun beyond500m_hidesButton() {
        val (lat, lng) = near(0.010) // ≈1112m
        assertFalse(visible(lat = lat, lng = lng))
    }

    @Test
    fun noFix_hidesButton() {
        assertFalse(visible(lat = null, lng = null))
    }

    @Test
    fun betweenTwoSubways_alwaysShows() {
        assertTrue(visible(prevIsSubway = true, lat = null, lng = null))
        val (lat, lng) = near(0.010)
        assertTrue(visible(prevIsSubway = true, lat = lat, lng = lng))
    }

    @Test
    fun notWalkOrNextNotSubway_hidesButton() {
        assertFalse(visible(isWalk = false))
        assertFalse(visible(nextIsSubway = false))
    }

    // ---- chooseWalkOrigin ----

    private val fix = LatLng(39.2, 117.3)
    private val alight = LatLng(39.11, 117.21)
    private val prevEnd = LatLng(39.12, 117.22)
    private val first = LatLng(39.13, 117.23)

    @Test
    fun trustedFix_usesFixWithoutWaiting() {
        val choice = chooseWalkOrigin(fix, true, RouteStepKind.SUBWAY, alight, prevEnd, first)
        assertEquals(fix, choice.origin)
        assertFalse(choice.waitForGps)
    }

    @Test
    fun untrustedAfterRide_usesAlightAndWaits() {
        val choice = chooseWalkOrigin(fix, false, RouteStepKind.SUBWAY, alight, prevEnd, first)
        assertEquals(alight, choice.origin)
        assertTrue(choice.waitForGps)
    }

    @Test
    fun untrustedAfterRideMissingAlight_fallsBackToPrevPolylineEnd() {
        val choice = chooseWalkOrigin(fix, false, RouteStepKind.BUS, null, prevEnd, first)
        assertEquals(prevEnd, choice.origin)
        assertTrue(choice.waitForGps)
    }

    @Test
    fun untrustedWithoutRide_usesPolylineFirst() {
        val choice = chooseWalkOrigin(fix, false, RouteStepKind.WALK, alight, prevEnd, first)
        assertEquals(first, choice.origin)
        assertFalse(choice.waitForGps)
    }

    @Test
    fun noFix_usesPolylineFirst() {
        val choice = chooseWalkOrigin(null, false, RouteStepKind.SUBWAY, alight, prevEnd, first)
        assertEquals(first, choice.origin)
        assertFalse(choice.waitForGps)
    }

    @Test
    fun noFixNoPolyline_isNull() {
        val choice = chooseWalkOrigin(null, false, RouteStepKind.WALK, alight, prevEnd, null)
        assertNull(choice.origin)
        assertFalse(choice.waitForGps)
    }
}
