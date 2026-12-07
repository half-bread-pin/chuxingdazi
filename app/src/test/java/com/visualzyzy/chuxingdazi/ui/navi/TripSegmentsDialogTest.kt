package com.visualzyzy.chuxingdazi.ui.navi

import com.visualzyzy.chuxingdazi.data.tencent.RouteStepInfo
import com.visualzyzy.chuxingdazi.data.tencent.RouteStepKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 行程分段弹窗行构建纯函数单测（不起 Android/Compose）：
 * 三态切分口径 = currentIndex 之前已走完、当前行=当前段、之后未走；越界 [currentIndex] 收敛到末段。
 * 文本格式与 RouteScreen 的 distanceText/durationText（450 米 / 6 分钟）保持同一口径。
 */
class TripSegmentsDialogTest {

    private fun step(
        kind: RouteStepKind,
        line: String? = null,
        merged: List<String> = emptyList(),
        board: String? = null,
        alight: String? = null,
        stationCount: Int? = null,
        degraded: Boolean = false,
        boardExit: String? = null,
        alightExit: String? = null,
    ) = RouteStepInfo(
        kind = kind,
        lineTitle = line,
        directionText = null,
        stationCount = stationCount,
        boardName = board,
        alightName = alight,
        boardLoc = null,
        alightLoc = null,
        instruction = null,
        roadName = null,
        fareYuan = null,
        distanceM = 450,
        durationSec = 360,
        points = emptyList(),
        mergedTitles = merged,
        degraded = degraded,
        boardExit = boardExit,
        alightExit = alightExit,
    )

    // ---- 三态切分 ----

    @Test
    fun statuses_splitAroundCurrent() {
        val rows = buildTripSegmentRows(
            listOf(
                step(RouteStepKind.WALK),
                step(RouteStepKind.BUS, line = "685路"),
                step(RouteStepKind.WALK),
                step(RouteStepKind.SUBWAY, line = "3号线"),
                step(RouteStepKind.WALK),
            ),
            currentIndex = 2,
        )
        assertEquals(
            listOf(
                TripSegmentStatus.DONE,
                TripSegmentStatus.DONE,
                TripSegmentStatus.CURRENT,
                TripSegmentStatus.TODO,
                TripSegmentStatus.TODO,
            ),
            rows.map { it.status },
        )
        // 段序号与进度条胶囊同序
        assertEquals(listOf(0, 1, 2, 3, 4), rows.map { it.index })
    }

    @Test
    fun currentIndexOutOfRange_clampsToLast() {
        val rows = buildTripSegmentRows(
            listOf(step(RouteStepKind.WALK), step(RouteStepKind.WALK)),
            currentIndex = 99,
        )
        assertEquals(TripSegmentStatus.DONE, rows[0].status)
        assertEquals(TripSegmentStatus.CURRENT, rows[1].status)
    }

    @Test
    fun currentIndexNegative_clampsToFirst() {
        val rows = buildTripSegmentRows(
            listOf(step(RouteStepKind.WALK), step(RouteStepKind.WALK)),
            currentIndex = -1,
        )
        assertEquals(TripSegmentStatus.CURRENT, rows[0].status)
        assertEquals(TripSegmentStatus.TODO, rows[1].status)
    }

    @Test
    fun emptySteps_returnsEmptyRows() {
        assertTrue(buildTripSegmentRows(emptyList(), 0).isEmpty())
    }

    // ---- 行文案 ----

    @Test
    fun busRow_mergedTitlesAndSubtitle() {
        val rows = buildTripSegmentRows(
            listOf(
                step(
                    RouteStepKind.BUS,
                    line = "685路",
                    merged = listOf("685路", "8路"),
                    board = "营口道",
                    alight = "天津站",
                    stationCount = 3,
                ),
            ),
            currentIndex = 0,
        )
        assertEquals("685路/8路", rows[0].title)
        assertEquals("营口道 → 天津站 · 坐 3 站 · 6 分钟", rows[0].subtitle)
    }

    @Test
    fun busRow_withoutNamesAndStations_subtitleHasTimeOnly() {
        val rows = buildTripSegmentRows(listOf(step(RouteStepKind.SUBWAY)), currentIndex = 0)
        assertEquals("地铁", rows[0].title)
        assertEquals("6 分钟", rows[0].subtitle)
    }

    @Test
    fun walkRow_distanceAndDegradedPrefix() {
        val rows = buildTripSegmentRows(listOf(step(RouteStepKind.WALK)), currentIndex = 0)
        assertEquals("步行", rows[0].title)
        assertEquals("450 米 · 6 分钟", rows[0].subtitle)

        val degraded = buildTripSegmentRows(
            listOf(step(RouteStepKind.WALK, degraded = true)),
            currentIndex = 0,
        )
        assertEquals("步行", degraded[0].title)
        assertEquals("无公交 · 步行替代 · 450 米 · 6 分钟", degraded[0].subtitle)
    }

    @Test
    fun bikeRow_kindLabel() {
        val rows = buildTripSegmentRows(listOf(step(RouteStepKind.BIKE)), currentIndex = 0)
        assertEquals("骑行", rows[0].title)
        assertEquals("450 米 · 6 分钟", rows[0].subtitle)
    }

    @Test
    fun subwayRow_withExits() {
        val rows = buildTripSegmentRows(
            listOf(
                step(
                    RouteStepKind.SUBWAY,
                    line = "地铁5号线",
                    board = "成林道",
                    alight = "金钟河大街",
                    stationCount = 4,
                    boardExit = "G口",
                    alightExit = "F口",
                ),
            ),
            currentIndex = 0,
        )
        assertEquals("成林道G口 → 金钟河大街F口 · 坐 4 站 · 6 分钟", rows[0].subtitle)
    }

    @Test
    fun inStationTransferSide_tagged() {
        val rows = buildTripSegmentRows(
            listOf(
                step(
                    RouteStepKind.SUBWAY,
                    line = "地铁5号线",
                    board = "金钟河大街",
                    alight = "成林道",
                    stationCount = 4,
                    boardExit = "I口",
                ),
                step(
                    RouteStepKind.SUBWAY,
                    line = "地铁4号线",
                    board = "成林道",
                    alight = "万东路",
                    stationCount = 2,
                    alightExit = "D1口",
                ),
            ),
            currentIndex = 1,
        )
        assertEquals("成林道（站内换乘） → 万东路D1口 · 坐 2 站 · 6 分钟", rows[1].subtitle)
        // 上一段下车侧同样按站内换乘标注
        assertEquals("金钟河大街I口 → 成林道（站内换乘） · 坐 4 站 · 6 分钟", rows[0].subtitle)
    }
}
