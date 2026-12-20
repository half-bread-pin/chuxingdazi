package com.visualzyzy.chuxingdazi.a11y.nodes

import org.junit.Test

class T14RouteWaypointsNodeTest : StandardNodeTest() {
    @Test
    fun addsTwoWaypointsThenReordersAndReplans() {
        requireFictionalFixtures()
        requireIsolatedRouteEnvironment()
        val start = RouteFixturePoint(fixtureArg("t14Start"), fixtureArg("t14StartContext"))
        val end = RouteFixturePoint(fixtureArg("t14End"), fixtureArg("t14EndContext"))
        val first = RouteFixturePoint(fixtureArg("t14First"), fixtureArg("t14FirstContext"))
        val second = RouteFixturePoint(fixtureArg("t14Second"), fixtureArg("t14SecondContext"))
        require(setOf(start.name, end.name, first.name, second.name).size == 4) {
            "T14 四个点位样本需要不同的可读名称"
        }

        launchApp()
        val route = RouteFlowNodes(nodes)
        route.openRoute()
        route.chooseFixedEnds(start, end)
        route.chooseDriving()

        nodes.click("打开途经点选择页", NodeSelector(label = "＋ 添加途径点"))
        nodes.awaitVisible("识别途经点选择页", NodeSelector(text = "选择途径点"))
        selectWaypoint(first, "首个")
        selectWaypoint(second, "第二个")
        nodes.awaitVisible("核对本轮选择及其顺序", NodeSelector(text = "已选 2 个点位 · ${first.name}、${second.name}"))
        nodes.click("完成本轮途经点选择", NodeSelector(label = "完成"))
        route.awaitRoute()
        route.awaitStops(start.name, end.name, first.name, second.name)
        route.calculate("确认含两站的初始路线")

        nodes.click("把原第二站上移一位", NodeSelector(label = "上移第 2 个途经点 ${second.name}"))
        route.awaitStops(start.name, end.name, second.name, first.name)
        nodes.awaitVisible("核对上移站点的序号已更新", RouteFlowNodes.removeWaypoint(1, second.name))
        nodes.awaitVisible("核对另一站点的序号已更新", RouteFlowNodes.removeWaypoint(2, first.name))
        nodes.awaitAbsent("核对排序变更后旧方案已不可选", RouteFlowNodes.scheme(1))
        route.calculate("确认交换站序后重新算路")
        route.awaitStops(start.name, end.name, second.name, first.name)
    }

    private fun selectWaypoint(point: RouteFixturePoint, position: String) {
        nodes.checked("核对${position}途经点尚未选中", point.name, expected = false)
        nodes.clickRow("勾选${position}途经点", NodeSelector(text = point.name), NodeSelector(text = point.context))
        nodes.checked("核对${position}途经点已选中", point.name, expected = true)
    }
}
