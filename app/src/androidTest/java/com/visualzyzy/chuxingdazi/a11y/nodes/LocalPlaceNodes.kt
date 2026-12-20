package com.visualzyzy.chuxingdazi.a11y.nodes

internal class LocalPlaceNodes(private val nodes: StandardNodes) {
    val search = NodeSelector(editable = true)

    fun openSettings() {
        nodes.click("打开设置", NodeSelector(label = "设置"))
        awaitSettings()
    }

    fun awaitSettings() {
        nodes.awaitVisible("识别设置页", NodeSelector(text = "设置"))
    }

    fun openMarkerManagement() {
        nodes.click("打开标记管理", NodeSelector(label = "标记管理"))
        awaitMarkerManagement()
    }

    fun awaitMarkerManagement() {
        nodes.awaitVisible("识别标记管理页", NodeSelector(text = "标记管理"))
        nodes.awaitVisible("核对地点搜索标签", NodeSelector(label = "按名称或地址搜索"))
        nodes.awaitVisible("识别地点搜索输入框", search)
    }

    fun query(value: String, resultCount: Int) {
        nodes.setText("输入检索条件", search, value)
        nodes.awaitVisible("核对检索输入值", search.copy(text = value))
        nodes.awaitVisible("核对检索结果数", NodeSelector(text = "找到 $resultCount 个标记"))
    }
}
