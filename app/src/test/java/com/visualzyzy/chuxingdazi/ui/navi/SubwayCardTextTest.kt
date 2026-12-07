package com.visualzyzy.chuxingdazi.ui.navi

import com.visualzyzy.chuxingdazi.data.navi.RidingUi
import com.visualzyzy.chuxingdazi.data.tencent.RouteStepKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 地铁静态卡文案纯函数单测：
 * - [subwaySummaryText] 三种表格文字逐字相等（含出口加粗前的纯文本）、缺方向/缺站数省略；
 * - [buildSubwayStationRows] 起点站 / 中间站 / 终点站结构与标签、站内换乘两侧标签、空站序两行；
 * - [waitingRideCount] 等车卡「坐 N 站」取真实站数。
 */
class SubwayCardTextTest {

    // ---- subwaySummaryText ----

    @Test
    fun groundInAndOut() {
        val text = subwaySummaryText(
            lineTitle = "地铁5号线",
            direction = "北辰科技园北",
            boardName = "成林道",
            boardExit = "G口",
            boardInStation = false,
            rideCount = 4,
            alightName = "金钟河大街",
            alightExit = "F口",
            alightInStation = false,
        )
        assertEquals(
            "地铁5号线 开往 北辰科技园北 · 成林道 G口 上车 坐4站 · 金钟河大街 F口 ↓下车",
            text,
        )
    }

    @Test
    fun boardInStation() {
        val text = subwaySummaryText(
            lineTitle = "地铁4号线",
            direction = "新兴村",
            boardName = "成林道",
            boardExit = null,
            boardInStation = true,
            rideCount = 2,
            alightName = "万东路",
            alightExit = "D1口",
            alightInStation = false,
        )
        assertEquals(
            "地铁4号线 开往 新兴村 · 成林道 站内换乘上车 坐2站 · 万东路 D1口 ↓下车",
            text,
        )
    }

    @Test
    fun alightInStation() {
        val text = subwaySummaryText(
            lineTitle = "地铁5号线",
            direction = "东南道",
            boardName = "金钟河大街",
            boardExit = "I口",
            boardInStation = false,
            rideCount = 4,
            alightName = "成林道",
            alightExit = null,
            alightInStation = true,
        )
        assertEquals(
            "地铁5号线 开往 东南道 · 金钟河大街 I口 上车 坐4站 · 成林道 站内换乘↓下车",
            text,
        )
    }

    @Test
    fun missingDirectionOmitsSegment() {
        val text = subwaySummaryText(
            lineTitle = "地铁5号线",
            direction = null,
            boardName = "成林道",
            boardExit = "G口",
            boardInStation = false,
            rideCount = 4,
            alightName = "金钟河大街",
            alightExit = "F口",
            alightInStation = false,
        )
        assertEquals("地铁5号线 · 成林道 G口 上车 坐4站 · 金钟河大街 F口 ↓下车", text)
    }

    @Test
    fun missingRideCountOmitsSegment() {
        val text = subwaySummaryText(
            lineTitle = "地铁5号线",
            direction = "北辰科技园北",
            boardName = "成林道",
            boardExit = "G口",
            boardInStation = false,
            rideCount = null,
            alightName = "金钟河大街",
            alightExit = "F口",
            alightInStation = false,
        )
        assertEquals("地铁5号线 开往 北辰科技园北 · 成林道 G口 上车 · 金钟河大街 F口 ↓下车", text)
    }

    // ---- buildSubwayStationRows ----

    @Test
    fun rowsHaveStartMiddleAndEnd() {
        val rows = buildSubwayStationRows(
            boardName = "成林道",
            boardExit = "G口",
            boardInStation = false,
            stationNames = listOf("甲站", "乙站", "丙站"),
            alightName = "丙站",
            alightExit = "F口",
            alightInStation = false,
        )
        assertEquals(4, rows.size)
        assertEquals("成林道", rows[0].name)
        assertEquals("起点站", rows[0].sideTag)
        assertEquals("G口进站", rows[0].exitTag)
        assertEquals("甲站", rows[1].name)
        assertNull(rows[1].sideTag)
        assertNull(rows[1].exitTag)
        assertEquals("乙站", rows[2].name)
        assertNull(rows[2].sideTag)
        assertEquals("丙站↓下车", rows[3].name)
        assertEquals("终点站", rows[3].sideTag)
        assertEquals("F口出站", rows[3].exitTag)
        assertEquals(true, rows[3].isAlight)
    }

    @Test
    fun inStationTagsOnBothSides() {
        val rows = buildSubwayStationRows(
            boardName = "成林道",
            boardExit = null,
            boardInStation = true,
            stationNames = listOf("甲站", "乙站"),
            alightName = "乙站",
            alightExit = null,
            alightInStation = true,
        )
        assertEquals("站内换乘", rows[0].exitTag)
        assertEquals("站内换乘", rows.last().exitTag)
        assertEquals(3, rows.size)
    }

    @Test
    fun emptyStationNamesOnlyTwoRows() {
        val rows = buildSubwayStationRows(
            boardName = "成林道",
            boardExit = "G口",
            boardInStation = false,
            stationNames = emptyList(),
            alightName = "金钟河大街",
            alightExit = "F口",
            alightInStation = false,
        )
        assertEquals(2, rows.size)
        assertEquals("成林道", rows[0].name)
        assertEquals("金钟河大街↓下车", rows[1].name)
    }

    // ---- 等车卡站数 ----

    private fun riding(totalCount: Int, rideCount: Int?) = RidingUi(
        kind = RouteStepKind.SUBWAY,
        lineTitle = "地铁5号线",
        direction = "",
        runningStatus = null,
        boardName = "成林道",
        alightName = "金钟河大街",
        stationNames = emptyList(),
        passedCount = 0,
        totalCount = totalCount,
        nextStation = null,
        remainingCount = 0,
        bannerLevel = 0,
        bannerText = null,
        hasNextAfterAlight = false,
        rideCount = rideCount,
    )

    @Test
    fun waitingRideCountUsesRealCountWithoutMinusOne() {
        assertEquals(4, waitingRideCount(riding(totalCount = 4, rideCount = 4)))
        assertEquals(4, waitingRideCount(riding(totalCount = 4, rideCount = null)))
        assertEquals(5, waitingRideCount(riding(totalCount = 5, rideCount = null)))
    }
}
