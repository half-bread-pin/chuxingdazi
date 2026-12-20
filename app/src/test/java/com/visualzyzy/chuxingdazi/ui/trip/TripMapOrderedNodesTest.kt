package com.visualzyzy.chuxingdazi.ui.trip

import org.junit.Assert.assertEquals
import org.junit.Test

class TripMapOrderedNodesTest {
    @Test
    fun `按天保留地图全程编号和两天共用的过夜节点`() {
        val station = node("station", listOf(0))
        val hotel = node("hotel", listOf(0, 1))
        val museum = node("museum", listOf(1))
        val nodes = listOf(station, hotel, museum)

        assertEquals(nodes.withIndex().toList(), tripMapOrderedNodes(nodes, null))
        assertEquals(listOf(IndexedValue(0, station), IndexedValue(1, hotel)), tripMapOrderedNodes(nodes, 0))
        assertEquals(listOf(IndexedValue(1, hotel), IndexedValue(2, museum)), tripMapOrderedNodes(nodes, 1))
        assertEquals(emptyList<IndexedValue<TripMapNode>>(), tripMapOrderedNodes(nodes, 2))
    }

    private fun node(name: String, days: List<Int>) = TripMapNode(
        scheduleId = name,
        placeId = name,
        name = name,
        lat = 30.0,
        lng = 120.0,
        dayOffsets = days,
        startMin = 600,
        colorHex = null,
        startAbs = days.first() * 1440 + 600,
    )
}
