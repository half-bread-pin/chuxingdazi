package com.visualzyzy.chuxingdazi.a11y.nodes

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assume.assumeTrue

internal fun requireIsolatedPlaceEnvironment() {
    val arguments = InstrumentationRegistry.getArguments()
    assumeTrue("地点流程需要明确指定独立测试环境", arguments.getString("placeEnvironment") == "isolated")
}

internal val placeFlowVerticalScroll = NodeSelector(className = "android.widget.ScrollView", scrollable = true)

internal class PlaceFlowNodes(private val nodes: StandardNodes) {
    private val management = LocalPlaceNodes(nodes)
    private val title = NodeSelector(text = "编辑点位")
    private val listTitle = NodeSelector(text = "清单")

    fun openMarkerManagement() {
        management.openSettings()
        management.openMarkerManagement()
    }

    fun openPlace(name: String, address: String) {
        management.query(address, resultCount = 1)
        val targetAddress = NodeSelector(text = address)
        nodes.clickRow("按名称和地址打开目标点位", NodeSelector(text = name, editable = false), targetAddress)
        nodes.awaitVisible("识别编辑点位页", title)
        nodes.awaitVisible("核对打开的点位名称", NodeSelector(text = name, editable = true))
        nodes.awaitVisible("核对打开的点位地址", targetAddress)
    }

    fun awaitMarkerManagement() {
        management.awaitMarkerManagement()
        nodes.awaitAbsent("核对编辑点位页已关闭", title)
    }

    fun openListManagement() {
        management.openSettings()
        nodes.click("进入清单管理", NodeSelector(label = "清单管理"))
        awaitListManagement()
    }

    fun awaitListManagement() {
        nodes.awaitVisible("识别清单管理页", listTitle)
        nodes.awaitVisible("识别新建清单入口", NodeSelector(text = "＋ 新建清单"))
    }

    fun openList(name: String) {
        val list = NodeSelector(text = name)
        nodes.scrollTo("找到指定清单", list, placeFlowVerticalScroll)
        nodes.click("打开指定清单", list)
        nodes.awaitVisible("核对清单名称", list)
        nodes.awaitVisible("识别清单成员页", NodeSelector(label = "返回清单列表"))
    }

    fun input(step: String, field: NodeSelector, value: String) {
        nodes.setText(step, field, value)
        nodes.awaitVisible("${step}后核对输入值", NodeSelector(text = value, editable = true))
    }

    fun scrollAndClick(step: String, target: NodeSelector) {
        nodes.scrollTo("${step}前找到控件", target, placeFlowVerticalScroll)
        nodes.click(step, target)
    }
}
