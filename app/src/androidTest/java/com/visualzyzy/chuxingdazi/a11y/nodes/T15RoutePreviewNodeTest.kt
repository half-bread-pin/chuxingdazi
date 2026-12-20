package com.visualzyzy.chuxingdazi.a11y.nodes

import org.junit.Test

class T15RoutePreviewNodeTest : StandardNodeTest() {
    @Test
    fun expandsPreviewReadsSegmentAndKeepsRouteSelectionSeparate() {
        requireFictionalFixtures()
        requireIsolatedRouteEnvironment()
        val start = RouteFixturePoint(fixtureArg("t15Start"), fixtureArg("t15StartContext"))
        val end = RouteFixturePoint(fixtureArg("t15End"), fixtureArg("t15EndContext"))
        val segment = if (sampleSet == "T15") NodeSelector(text = "1") else NodeSelector(text = fixtureArg("t15SegmentInstruction"))
        require(start.name != end.name) { "T15 起终点样本需要不同的可读名称" }

        launchApp()
        val route = RouteFlowNodes(nodes)
        route.openRoute()
        route.chooseFixedEnds(start, end)
        route.chooseDriving()
        route.calculate("确认用于比较方案的路线")
        val alternative = RouteFlowNodes.scheme(2)
        val hasAlternative = sampleSet == "T15" || nodes.visibleNow("读取路线页是否提供第二个方案", alternative)
        val duration = NodeSelector(labelPattern = Regex("^约 ${RouteFlowNodes.DURATION}$"))
        val originalDuration = nodes.readOptionText("读取规划页首个方案的时长", RouteFlowNodes.scheme(1), duration, checked = true)
        val secondDuration = if (hasAlternative) {
            nodes.readOptionText("读取规划页第二个方案的时长", alternative, duration, checked = false)
        } else {
            null
        }

        route.openPreview()
        nodes.checked("核对预览继承路线页选中的方案", "方案 1", expected = true)
        nodes.awaitVisible("核对首个方案的预览时长", NodeSelector(text = originalDuration.replaceFirst("约 ", "全程 ")))
        nodes.click("展开路线分段详情", NodeSelector(label = "展开分段详情"))
        nodes.awaitVisible("核对分段面板已展开", NodeSelector(label = "收起分段详情"))
        nodes.awaitVisible("核对分段详情起点", NodeSelector(text = "起点（${start.name}）"))
        nodes.scrollTo("找到该路线中可核对的分段指示", segment, RouteFlowNodes.verticalScroll)
        if (sampleSet == "T15") {
            nodes.readRowText(
                "核对第一段有行驶指示",
                segment, NodeSelector(labelPattern = Regex("^(?![0-9]).*[\\u4e00-\\u9fff].*$")),
            )
        }
        nodes.awaitRow(
            "读取同一分段中的行驶指示、距离与时长",
            segment,
            NodeSelector(labelPattern = Regex("^\\d+(?:[.,]\\d+)? (?:米|km) · ${RouteFlowNodes.DURATION}$")),
        )
        if (secondDuration != null) {
            nodes.click("仅在预览中切换到另一方案", alternative)
            nodes.checked("核对预览中的另一方案已选中", "方案 2", expected = true)
            nodes.checked("核对预览中的原方案已取消选中", "方案 1", expected = false)
            nodes.awaitVisible("核对切换后的预览时长", NodeSelector(text = secondDuration.replaceFirst("约 ", "全程 ")))
        }

        nodes.click("从路线预览返回规划页", NodeSelector(label = "返回"))
        route.awaitRoute()
        route.awaitPlannedDriving()
        route.awaitStops(start.name, end.name)
        nodes.awaitGroup(
            "核对返回后的首个方案仍选中且时长未变",
            NodeSelector(checkable = true, checked = true), RouteFlowNodes.scheme(1), NodeSelector(text = originalDuration),
        )
        if (hasAlternative) {
            nodes.checked("核对路线页保留原方案且另一方案未选中", "方案 2", expected = false)
        }
    }
}
