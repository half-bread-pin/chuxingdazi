package com.visualzyzy.chuxingdazi.a11y.nodes

import org.junit.Test

class T10MultipleArrangementsNodeTest : StandardNodeTest() {
    @Test
    fun addsAndEditsSecondArrangementAndPreservesFirst() {
        requireIsolatedTripEnvironment()
        requireFictionalFixtures()
        val trip = fictionalTripValue(fixtureArg("t10Trip"), "t10Trip")
        val place = fictionalTripValue(fixtureArg("t10Place"), "t10Place")
        val day = TripDay.parse(fixtureArg("t10Date"), "t10Date")
        val dates = TripDates(day, day)
        val first = TripSegment(day, "09:15", "10:20")
        val second = TripSegment(day, "13:25", "14:35")
        val revised = second.copy(end = "15:45")
        val flow = TripFlowNodes(nodes)
        val editTitle = "修改「$place」的安排"

        fun selectSecond(segment: TripSegment) {
            val choice = NodeSelector(text = segment.range)
            nodes.scrollTo("找到按原日期和时间标明的第二段", choice, flow.horizontalScroll)
            nodes.click("切换到指定第二段", choice.copy(checked = false))
            flow.awaitEditor(editTitle, trip, day)
            nodes.checked("核对第二段已选中", segment.range, expected = true)
            flow.awaitSegmentValues(segment)
        }

        launchApp()
        flow.openTripList()
        flow.openTrip(trip, dates, points = 1, segments = 1)
        flow.awaitSegmentCount(1)
        flow.openSegment(trip, place, first)
        nodes.click("为同一行程点位新增另一段", NodeSelector(text = "＋添加安排"))
        flow.awaitEditor("再安排一段「$place」", trip, day)
        flow.fillTime("开始", second.start)
        flow.fillTime("结束", second.end)
        flow.awaitSegmentValues(second)
        flow.saveSegment()
        flow.awaitSegmentCount(2)

        flow.openSegment(trip, place, first)
        selectSecond(second)
        flow.fillTime("结束", revised.end)
        flow.awaitSegmentValues(revised)
        flow.saveSegment()
        flow.awaitSegmentCount(2)

        flow.openSegment(trip, place, first)
        nodes.checked("核对第一段仍可按原日期和原时段读取", first.range, expected = true)
        selectSecond(revised)
    }
}
