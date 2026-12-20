package com.visualzyzy.chuxingdazi.ui.trip

import com.visualzyzy.chuxingdazi.data.db.dao.ScheduleWithPlaceRow
import com.visualzyzy.chuxingdazi.data.db.entity.ScheduleEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class DayRouteTest {
    private fun row(name: String, start: Int, day: String = "2027-01-02") = ScheduleWithPlaceRow(
        ScheduleEntity(
            id = "$name-$start", tripId = "trip", placeId = name, planDate = day,
            startMin = start, endMin = start + 90, createdAt = 1, updatedAt = 1,
        ),
        placeName = name, categoryId = "category",
    )

    @Test fun overnightStopComesBeforeMorningStop() {
        val route = DayRoute(listOf(row("乙", 120), row("甲", 1410, "2027-01-01")))
        assertEquals(listOf("甲", "乙"), route.rows.map { it.placeName })
        assertNull(route.blockedReason(true))
    }

    @Test fun repeatVisitsStayInOrderAndAmbiguityIsReported() {
        val route = DayRoute(listOf(row("甲", 60), row("乙", 200), row("甲", 300)))
        assertEquals(listOf("甲", "乙", "甲"), route.rows.map { it.placeName })
        assertNull(route.blockedReason(false))
        assertNotNull(route.blockedReason(true))
        assertNotNull(DayRoute(listOf(row("甲", 60), row("乙", 60))).blockedReason(false))
        assertNotNull(DayRoute(listOf(row("甲", 60), row("甲", 200))).blockedReason(true))
    }

    @Test fun originChangesWaypointCountWithoutTruncation() {
        val many = (1..18).map { row(it.toString(), it * 30) }
        assertNotNull(DayRoute(emptyList()).blockedReason(false))
        assertNull(DayRoute(many.take(1)).blockedReason(true))
        assertNull(DayRoute(many.take(16)).blockedReason(false))
        assertNotNull(DayRoute(many.take(17)).blockedReason(false))
        assertNull(DayRoute(many.take(17)).blockedReason(true))
        assertNotNull(DayRoute(many).blockedReason(true))
        assertEquals(18, DayRoute(many).rows.size)
    }
}
