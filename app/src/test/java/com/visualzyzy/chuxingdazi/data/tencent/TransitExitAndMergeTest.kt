package com.visualzyzy.chuxingdazi.data.tencent

import com.tencent.lbssearch.`object`.result.TransitResultObject
import com.tencent.tencentmap.mapsdk.maps.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 地铁出入口解析 + 站内换乘步行段合并单测：
 * - [RoutePlanner.buildTransitScheme] 解析 geton.exit.title / getoff.exit.title（空串 → null）；
 * - [mergeInStationTransferWalks] 只删除「两侧均无出入口的 地铁→短步行→地铁」；
 * - 合并后 RouteScheme.points 不含被删步行段的几何。
 */
class TransitExitAndMergeTest {

    private fun entry(title: String?, exit: String?): TransitResultObject.GetOnOrOff =
        TransitResultObject.GetOnOrOff().apply {
            this.title = title
            this.exit = exit?.let { e -> TransitResultObject.Exit().apply { this.title = e } }
        }

    private fun line(
        title: String,
        vehicle: String = "SUBWAY",
        board: String = "成林道",
        alight: String = "金钟河大街",
        boardExit: String? = null,
        alightExit: String? = null,
        durationMin: Float = 6f,
        polyline: List<LatLng> = listOf(LatLng(10.0, 10.0), LatLng(10.1, 10.1)),
        stationCount: Int = 4,
    ): TransitResultObject.Line = TransitResultObject.Line().apply {
        this.title = title
        this.vehicle = vehicle
        station_count = stationCount
        distance = 2100f
        duration = durationMin
        geton = entry(board, boardExit)
        getoff = entry(alight, alightExit)
        this.polyline = polyline
        running_status = 300
    }

    private fun walk(
        distanceM: Float = 100f,
        polyline: List<LatLng> = listOf(LatLng(0.5, 0.5), LatLng(0.6, 0.6)),
    ): TransitResultObject.Walking = TransitResultObject.Walking().apply {
        mode = "WALKING"
        distance = distanceM
        duration = 2f
        this.polyline = polyline
    }

    private fun transitStep(vararg lines: TransitResultObject.Line): TransitResultObject.Transit =
        TransitResultObject.Transit().apply {
            mode = "TRANSIT"
            this.lines = lines.toList()
        }

    private fun route(vararg segments: TransitResultObject.Segment) = TransitResultObject.Route().apply {
        duration = 30
        distance = 5000f
        steps = segments.toList()
    }

    // ---- 出入口解析 ----

    @Test
    fun exitsParsedFromServerResponse() {
        val scheme = RoutePlanner.buildTransitScheme(
            route(transitStep(line("地铁5号线", boardExit = "G口", alightExit = "F口"))),
        )
        val step = scheme.steps.first()
        assertEquals("G口", step.boardExit)
        assertEquals("F口", step.alightExit)
    }

    @Test
    fun blankExitBecomesNull() {
        val scheme = RoutePlanner.buildTransitScheme(
            route(transitStep(line("地铁5号线", boardExit = "", alightExit = "  "))),
        )
        val step = scheme.steps.first()
        assertNull(step.boardExit)
        assertNull(step.alightExit)
    }

    @Test
    fun busStepHasNoExit() {
        val scheme = RoutePlanner.buildTransitScheme(
            route(transitStep(line("685路", vehicle = "BUS"))),
        )
        val step = scheme.steps.first()
        assertEquals(RouteStepKind.BUS, step.kind)
        assertNull(step.boardExit)
        assertNull(step.alightExit)
    }

    // ---- 站内换乘合并 ----

    private fun subwayStep(alightExit: String? = null, boardExit: String? = null) = RouteStepInfo(
        kind = RouteStepKind.SUBWAY,
        lineTitle = "地铁",
        directionText = null,
        stationCount = 2,
        boardName = "上车站",
        alightName = "下车站",
        boardLoc = null,
        alightLoc = null,
        instruction = null,
        roadName = null,
        fareYuan = null,
        distanceM = 1000,
        durationSec = 300,
        points = emptyList(),
        boardExit = boardExit,
        alightExit = alightExit,
    )

    private fun walkStep(distanceM: Int = 100, degraded: Boolean = false) = RouteStepInfo(
        kind = RouteStepKind.WALK,
        lineTitle = null,
        directionText = null,
        stationCount = null,
        boardName = null,
        alightName = null,
        boardLoc = null,
        alightLoc = null,
        instruction = null,
        roadName = null,
        fareYuan = null,
        distanceM = distanceM,
        durationSec = 60,
        points = emptyList(),
        degraded = degraded,
    )

    private fun busStep() = RouteStepInfo(
        kind = RouteStepKind.BUS,
        lineTitle = "685路",
        directionText = null,
        stationCount = 2,
        boardName = null,
        alightName = null,
        boardLoc = null,
        alightLoc = null,
        instruction = null,
        roadName = null,
        fareYuan = null,
        distanceM = 1000,
        durationSec = 300,
        points = emptyList(),
    )

    @Test
    fun bothExitsEmpty_removesMiddleWalk() {
        val merged = mergeInStationTransferWalks(
            listOf(subwayStep(alightExit = null), walkStep(), subwayStep(boardExit = null)),
        )
        assertEquals(2, merged.size)
        assertTrue(merged.all { it.kind == RouteStepKind.SUBWAY })
    }

    @Test
    fun bothExitsPresent_keepsMiddleWalk() {
        val merged = mergeInStationTransferWalks(
            listOf(subwayStep(alightExit = "F口"), walkStep(), subwayStep(boardExit = "G口")),
        )
        assertEquals(3, merged.size)
    }

    @Test
    fun oneSideHasExit_keepsMiddleWalk() {
        val alightOnly = mergeInStationTransferWalks(
            listOf(subwayStep(alightExit = "F口"), walkStep(), subwayStep(boardExit = null)),
        )
        assertEquals(3, alightOnly.size)
        val boardOnly = mergeInStationTransferWalks(
            listOf(subwayStep(alightExit = null), walkStep(), subwayStep(boardExit = "G口")),
        )
        assertEquals(3, boardOnly.size)
    }

    @Test
    fun degradedWalk_isKept() {
        val merged = mergeInStationTransferWalks(
            listOf(subwayStep(), walkStep(degraded = true), subwayStep()),
        )
        assertEquals(3, merged.size)
        assertTrue(merged[1].degraded)
    }

    @Test
    fun longWalkOver800m_isKept() {
        val merged = mergeInStationTransferWalks(
            listOf(subwayStep(), walkStep(distanceM = 801), subwayStep()),
        )
        assertEquals(3, merged.size)
        assertEquals(801, merged[1].distanceM)
    }

    @Test
    fun walkBeforeBus_isKept() {
        val merged = mergeInStationTransferWalks(
            listOf(subwayStep(), walkStep(), busStep()),
        )
        assertEquals(3, merged.size)
        assertEquals(RouteStepKind.BUS, merged[2].kind)
    }

    @Test
    fun consecutiveTransfers_eachWalkRemoved() {
        val merged = mergeInStationTransferWalks(
            listOf(subwayStep(), walkStep(), subwayStep(), walkStep(), subwayStep()),
        )
        assertEquals(3, merged.size)
        assertTrue(merged.all { it.kind == RouteStepKind.SUBWAY })
    }

    @Test
    fun mergedSchemePointsExcludeRemovedWalkGeometry() {
        val scheme = RoutePlanner.buildTransitScheme(
            route(
                transitStep(
                    line(
                        "地铁5号线",
                        board = "A",
                        alight = "B",
                        polyline = listOf(LatLng(10.0, 10.0), LatLng(10.1, 10.1)),
                    ),
                ),
                walk(distanceM = 80f),
                transitStep(
                    line(
                        "地铁4号线",
                        board = "B",
                        alight = "C",
                        polyline = listOf(LatLng(20.0, 20.0), LatLng(20.1, 20.1)),
                    ),
                ),
            ),
        )
        assertEquals("站内换乘步行段被删除", 2, scheme.steps.size)
        assertFalse(
            "合并后 points 不含被删步行段几何",
            scheme.points.any { it.latitude == 0.5 && it.longitude == 0.5 },
        )
        assertEquals(4, scheme.points.size)
    }
}
