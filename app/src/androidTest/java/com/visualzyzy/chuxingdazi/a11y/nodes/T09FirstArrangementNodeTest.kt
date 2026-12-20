package com.visualzyzy.chuxingdazi.a11y.nodes

import org.junit.Test

class T09FirstArrangementNodeTest : StandardNodeTest() {
    @Test
    fun addsLibraryPlaceAndReadsBackFirstArrangement() {
        requireIsolatedTripEnvironment()
        requireFictionalFixtures()
        val trip = fictionalTripValue(fixtureArg("t09Trip"), "t09Trip")
        val place = fictionalTripValue(fixtureArg("t09Place"), "t09Place")
        val address = fictionalTripValue(fixtureArg("t09Address"), "t09Address")
        val dates = TripDates(
            TripDay.parse(fixtureArg("t09Start"), "t09Start"),
            TripDay.parse(fixtureArg("t09End"), "t09End"),
        )
        check(dates.days == 2) { "首段安排用例需要两天的虚构行程" }
        val first = TripSegment(dates.end, "09:15", "10:20")
        val flow = TripFlowNodes(nodes)
        val pendingAdd = NodeSelector(text = "＋ 添加")

        launchApp()
        flow.openTripList()
        flow.openTrip(trip, dates, points = 0, segments = 0)
        nodes.awaitVisible("核对目标行程待安排池为空", NodeSelector(text = "待安排 · 0"))
        nodes.click("从待安排池打开点位库", pendingAdd)
        nodes.awaitVisible("识别从点位库添加对话框", NodeSelector(text = "从点位库添加"))
        nodes.awaitAbsent("核对点位选择器隔离底层添加入口", pendingAdd)
        flow.setField("按完整地址筛选可加入点位", "搜索点位名称或地址", address)
        nodes.clickRow("按名称和地址选中指定点位", NodeSelector(text = place), NodeSelector(text = address))
        nodes.awaitVisible("核对只选了一个点位", NodeSelector(text = "已选 1 个点位"))
        nodes.checked("核对目标点位已勾选", place, expected = true)
        nodes.click("提交所选点位一次", NodeSelector(text = "添加所选点位"))
        flow.awaitTimeline(trip, dates)
        nodes.awaitVisible("核对目标行程新增一个待安排点位", NodeSelector(text = "待安排 · 1"))
        nodes.click("为指定待安排点位打开首段编辑面板", NodeSelector(text = place))
        flow.awaitEditor("安排「$place」", trip, dates.start)
        flow.chooseScheduleDate(trip, first.day)
        flow.fillTime("开始", first.start)
        flow.fillTime("结束", first.end)
        flow.awaitSegmentValues(first)
        flow.saveSegment()
        nodes.awaitVisible("核对已安排点位从待安排池移出", NodeSelector(text = "待安排 · 0"))
        flow.awaitSegmentCount(1)
        flow.openSegment(trip, place, first)
    }
}
