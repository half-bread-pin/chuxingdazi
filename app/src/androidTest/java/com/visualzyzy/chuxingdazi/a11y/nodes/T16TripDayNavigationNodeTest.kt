package com.visualzyzy.chuxingdazi.a11y.nodes

import org.junit.Test

class T16TripDayNavigationNodeTest : StandardNodeTest() {
    @Test
    fun plansSelectedTripDayThenCancelsNavigationMethods() {
        requireFictionalFixtures()
        requireIsolatedRouteEnvironment()
        val trip = fixtureArg("t16Trip")
        val range = fixtureArg("t16TripRange")
        val date = fixtureArg("t16Date")
        require(date.matches(Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}"))) { "T16 样本日期需要使用 yyyy-MM-dd" }
        val dayLabel = "${date.substring(5, 7).toInt()}/${date.substring(8).toInt()}"
        val weekday = fixtureArg("t16Weekday")
        val start = fixtureArg("t16Start")
        val end = fixtureArg("t16End")
        val startTime = fixtureArg("t16StartTime")
        val endTime = fixtureArg("t16EndTime")
        require(start != end) { "T16 两个安排点需要不同的可读名称" }

        launchApp()
        nodes.awaitVisible("识别主地图设置入口", NodeSelector(label = "设置"))
        nodes.click("打开行程列表", NodeSelector(label = "行程"))
        nodes.awaitVisible("识别我的行程列表", NodeSelector(text = "我的行程"))
        nodes.clickRow("打开对应名称及日期区间的行程", NodeSelector(text = trip), NodeSelector(text = range))
        nodes.awaitVisible("核对时间轴行程名称", NodeSelector(text = trip))
        nodes.clickRow("选择目标日期胶囊", NodeSelector(text = dayLabel), NodeSelector(text = weekday))
        nodes.checked("核对目标日期已选中", dayLabel, expected = true)
        nodes.click("日期滚动结束后打开按天走出发选项", NodeSelector(label = "按这天走 →", enabled = true))

        val departureTitle = NodeSelector(text = "按这天走 · $date")
        nodes.awaitVisible("核对弹窗已显示目标日期", departureTitle)
        nodes.awaitOrder(
            "按名称和时间核对当日两个安排的站序",
            NodeSelector(text = "1. $start · $startTime"), NodeSelector(text = "2. $end · $endTime"),
        )
        nodes.click("从第一个安排的点位出发", NodeSelector(label = "从第一个安排的点位出发"))
        val route = RouteFlowNodes(nodes)
        route.awaitRoute()
        nodes.awaitVisible("核对路线来自目标日期", NodeSelector(text = "来自时间轴 · $dayLabel $weekday"))
        route.awaitStops(start, end)
        route.awaitPlannedDriving()

        val navigation = NodeSelector(label = "开始导航", enabled = true)
        nodes.click("仅打开导航方式面板", navigation)
        val title = NodeSelector(text = "怎么走？")
        nodes.awaitVisible("识别导航方式面板", title)
        nodes.awaitVisible(
            "核对导航等待选择且方式为驾车、无途经点",
            NodeSelector(labelPattern = Regex("^等待选择导航方式 · 驾车 · 全程 .+ · 途经 0 个点$")),
        )
        nodes.awaitVisible("读取应用内导航选项", NodeSelector(label = "应用内导航"))
        nodes.awaitAbsent("核对面板打开时背景导航按钮不可达", navigation)
        nodes.click("取消导航方式选择", NodeSelector(label = "取消"))
        route.awaitRoute()
        nodes.awaitAbsent("核对导航方式面板已关闭", title)
        route.awaitPlannedDriving()
        route.awaitStops(start, end)
    }
}
