package com.visualzyzy.chuxingdazi.data.tencent

import com.tencent.tencentmap.mapsdk.maps.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * S31 审计修复轮（2026-11-26）单测锚点：
 * - [RoutePlanner.degradedWalkStep]：planTransit 失败段步行降级合成（方案 §五「失败段单独
 *   降级算步行/骑行」落地）——警示段标记/字段映射锁死；
 * - [RouteStepInfo.degraded] 默认 false（既有段不受降级语义影响）。
 */
class TransitDegradeTest {

    private fun walkScheme(pointsMeters: Int): RouteScheme = RouteScheme(
        durationSec = 600,
        distanceM = pointsMeters,
        lightNum = null,
        points = listOf(LatLng(39.1000, 117.2000), LatLng(39.1100, 117.2100), LatLng(39.1200, 117.2200)),
        steps = emptyList(),
    )

    @Test
    fun degradedWalkStepCarriesMarkAndFields() {
        val step = RoutePlanner.degradedWalkStep(walkScheme(1500), legNo = 2)
        assertTrue("降级段必须带 degraded 标记", step.degraded)
        assertEquals(RouteStepKind.WALK, step.kind)
        assertEquals("第 2 段该时段无公交 · 步行替代", step.instruction)
        assertEquals(600, step.durationSec)
        assertEquals(1500, step.distanceM)
        assertEquals(3, step.points.size)
        assertNull("降级段无线路名", step.lineTitle)
        assertNull("降级段无票价", step.fareYuan)
    }

    @Test
    fun normalStepsDefaultNotDegraded() {
        val step = RouteStepInfo(
            kind = RouteStepKind.BUS,
            lineTitle = "827路",
            directionText = null,
            stationCount = 6,
            boardName = "东局子",
            alightName = "天津站海河广场",
            boardLoc = null,
            alightLoc = null,
            instruction = null,
            roadName = null,
            fareYuan = 2.0,
            distanceM = 4200,
            durationSec = 900,
            points = listOf(LatLng(39.1, 117.2), LatLng(39.2, 117.3)),
        )
        assertFalse("既有构造路径不携带降级标记（默认 false）", step.degraded)
    }

    /** 坐过站顺延站补查纯逻辑（2026-11-27 真机定案：服务端站序为乘坐区间——
     *  补算链的同名线路段「上车后第一站」即顺延站）。 */
    private fun busStep(line: String, stations: List<String>) = RouteStepInfo(
        kind = RouteStepKind.BUS,
        lineTitle = line,
        directionText = null,
        stationCount = stations.size,
        boardName = null,
        alightName = null,
        boardLoc = null,
        alightLoc = null,
        instruction = null,
        roadName = null,
        fareYuan = null,
        distanceM = 1000,
        durationSec = 300,
        points = listOf(LatLng(39.1, 117.2), LatLng(39.2, 117.3)),
        stations = stations.map { StationLite(it, 0.0, 0.0) },
    )

    @Test
    fun probeTakesFirstStationOfSameLineSegment() {
        val scheme = RouteScheme(
            durationSec = 900,
            distanceM = 5000,
            lightNum = null,
            points = listOf(LatLng(39.1, 117.2), LatLng(39.2, 117.3)),
            steps = listOf(
                busStep("827路", listOf("新开路", "李地大街", "民主道")),
                busStep("地铁3号线", listOf("天津站")),
            ),
        )
        assertEquals("新开路", RoutePlanner.firstStationAfterBoardOnSameLine(scheme, "827路")?.name)
    }

    @Test
    fun probeReturnsNullWhenLineMissingOrNoStations() {
        val noMatch = RouteScheme(0, 0, null, emptyList(), listOf(busStep("611路", listOf("A"))))
        assertNull(RoutePlanner.firstStationAfterBoardOnSameLine(noMatch, "827路"))
        val noStations = RouteScheme(0, 0, null, emptyList(), listOf(busStep("827路", emptyList())))
        assertNull(RoutePlanner.firstStationAfterBoardOnSameLine(noStations, "827路"))
    }
}
