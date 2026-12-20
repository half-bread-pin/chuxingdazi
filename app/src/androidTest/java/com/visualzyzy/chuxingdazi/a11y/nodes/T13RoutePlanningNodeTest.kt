package com.visualzyzy.chuxingdazi.a11y.nodes

import org.junit.Test

class T13RoutePlanningNodeTest : StandardNodeTest() {
    @Test
    fun plansBetweenFixedEndpointsAndReadsDuration() {
        requireFictionalFixtures()
        requireIsolatedRouteEnvironment()
        val start = RouteFixturePoint(fixtureArg("t13Start"), fixtureArg("t13StartContext"))
        val end = RouteFixturePoint(fixtureArg("t13End"), fixtureArg("t13EndContext"))
        require(start.name != end.name) { "T13 起终点样本需要不同的可读名称" }

        launchApp()
        val route = RouteFlowNodes(nodes)
        route.openRoute()
        route.chooseFixedEnds(start, end)
        route.chooseDriving()
        route.calculate("确认固定起终点的驾车路线")
        route.awaitStops(start.name, end.name)
    }
}
