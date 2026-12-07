package com.visualzyzy.chuxingdazi.data.navi

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 途经点游标单调推进（审查 #1 配套）：
 * 只看下一个未消费途经点，80m 内即消费；离开后不回头（多途经点重算目标不退回第一个）。
 */
class WaypointCursorTest {

    private val wp0 = NodeLite("途经1", 39.0000, 117.0000)
    private val wp1 = NodeLite("途经2", 39.0100, 117.0000)
    private val all = listOf(wp0, wp1)

    // 纬度 0.0002° ≈ 22.3m；0.01° ≈ 1113m
    private val near0Lat = 39.0002
    private val near1Lat = 39.0102

    @Test
    fun standingOnNextWaypointConsumesIt() {
        assertEquals(
            1,
            advancedWaypointCursor(all, 0, near0Lat, 117.0, 80.0),
        )
    }

    @Test
    fun doesNotSkipAheadToLaterWaypoint() {
        // 站在第 2 个途经点旁，但第 1 个还没消费 → 游标不动（不跳号）
        assertEquals(
            0,
            advancedWaypointCursor(all, 0, near1Lat, 117.0, 80.0),
        )
    }

    @Test
    fun cursorAdvancesFromAlreadyConsumedPosition() {
        assertEquals(
            2,
            advancedWaypointCursor(all, 1, near1Lat, 117.0, 80.0),
        )
    }

    @Test
    fun farFromAllKeepsCursor() {
        assertEquals(
            1,
            advancedWaypointCursor(all, 1, 39.5, 117.0, 80.0),
        )
    }

    @Test
    fun cursorAtEndStaysAtEnd() {
        assertEquals(
            2,
            advancedWaypointCursor(all, 2, near0Lat, 117.0, 80.0),
        )
    }

    @Test
    fun emptyWaypointsReturnsZero() {
        assertEquals(0, advancedWaypointCursor(emptyList(), 0, near0Lat, 117.0, 80.0))
    }
}
