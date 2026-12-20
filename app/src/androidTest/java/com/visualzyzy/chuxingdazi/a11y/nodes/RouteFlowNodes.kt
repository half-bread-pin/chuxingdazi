package com.visualzyzy.chuxingdazi.a11y.nodes

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assume.assumeTrue

internal fun requireIsolatedRouteEnvironment() {
    val arguments = InstrumentationRegistry.getArguments()
    assumeTrue("路线流程需要明确指定独立测试环境", arguments.getString("routeEnvironment") == "isolated")
}

internal data class RouteFixturePoint(val name: String, val context: String)

internal class RouteFlowNodes(private val nodes: StandardNodes) {
    private val startSearch = NodeSelector(label = "起点地图搜点")
    private val endSearch = NodeSelector(label = "终点地图搜点")
    private val driving = NodeSelector(label = "驾车")
    private val drivingSelected = driving.copy(checkable = true, checked = true)
    private val confirm = NodeSelector(label = "确认路线", enabled = true)
    private val preview = NodeSelector(label = "预览", enabled = true)
    private val routeDuration = NodeSelector(labelPattern = Regex("^约 $DURATION$"))

    fun openRoute() {
        nodes.awaitVisible("识别主地图设置入口", NodeSelector(label = "设置"))
        nodes.click("从主地图打开路线规划", NodeSelector(label = "路线"))
        awaitRoute()
    }

    private var opening = true

    fun awaitRoute() {
        if (opening && InstrumentationRegistry.getArguments().getString("sampleSet") != null) {
            val notice = NodeSelector(text = "（重要）开始规划前注意事项")
            nodes.awaitVisible("核对规划注意事项", notice)
            nodes.click("关闭说明并保留下次提示", NodeSelector(text = "知道了"))
            nodes.awaitAbsent("核对说明已经关闭", notice)
        }
        opening = false
        nodes.awaitVisible("识别起点地图搜点入口", startSearch)
        nodes.awaitVisible("识别终点地图搜点入口", endSearch)
    }

    fun chooseFixedEnds(start: RouteFixturePoint, end: RouteFixturePoint) {
        chooseLibraryPoint("起点", start, startSearch)
        awaitRoute()
        nodes.awaitOrder("核对起点已回填", NodeSelector(text = "起点"), NodeSelector(text = start.name), NodeSelector(text = "终点"))

        chooseLibraryPoint("终点", end, endSearch)
        awaitRoute()
        awaitStops(start.name, end.name)
    }

    fun awaitStops(start: String, end: String, vararg waypoints: String) {
        nodes.awaitOrder(
            "核对路线起点、途经和终点顺序",
            NodeSelector(text = "起点"), NodeSelector(text = start),
            *waypoints.map { NodeSelector(text = it) }.toTypedArray(),
            NodeSelector(text = "终点"), NodeSelector(text = end),
        )
    }

    fun chooseDriving() {
        if (!nodes.visibleNow("读取驾车方式当前状态", drivingSelected)) {
            nodes.click("选择驾车方式", driving)
        }
        awaitDriving()
    }

    fun awaitDriving() {
        nodes.awaitVisible("核对驾车方式已选中", drivingSelected)
    }

    fun calculate(step: String) {
        nodes.awaitVisible("核对路线处于待确认状态", confirm)
        nodes.click(step, confirm)
        awaitPlannedDriving()
    }

    fun awaitPlannedDriving() {
        nodes.awaitGroup(
            "等待算路完成并读取选中驾车方案的时长",
            NodeSelector(checkable = true, checked = true),
            scheme(1), routeDuration,
            timeoutMs = 30_000,
        )
        nodes.awaitVisible("核对规划后预览入口已启用", preview)
        nodes.awaitAbsent("核对已选方案的视觉角标不参与朗读", NodeSelector(text = "✓"))
        awaitDriving()
    }

    fun openPreview() {
        nodes.click("打开当前方案的路线预览", preview)
        nodes.awaitVisible("识别路线预览页", NodeSelector(text = "路线预览"))
    }

    private fun chooseLibraryPoint(side: String, point: RouteFixturePoint, backgroundSearch: NodeSelector) {
        nodes.click("打开${side}的库内点位选择", NodeSelector(label = "从点位选择$side"))
        nodes.awaitVisible("核对选择对象为$side", NodeSelector(text = "${side}改为…"))
        nodes.awaitAbsent("核对${side}选择期间背景搜点入口不可达", backgroundSearch)
        nodes.clickRow("以名称和副标题选中${side}样本", NodeSelector(text = point.name), NodeSelector(text = point.context))
    }

    companion object {
        const val DURATION = "(?:\\d+ 小时 )?\\d+ 分钟"
        val verticalScroll = NodeSelector(className = "android.widget.ScrollView", scrollable = true)

        fun scheme(number: Int) = NodeSelector(label = "方案 $number")

        fun removeWaypoint(number: Int, name: String) =
            NodeSelector(label = "移除第 $number 个途经点 $name")
    }
}
