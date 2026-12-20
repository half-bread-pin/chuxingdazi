package com.visualzyzy.chuxingdazi.a11y.nodes

import android.util.Log
import java.util.UUID
import org.junit.Test

class ReadOnlyNodeSmokeTest : StandardNodeTest() {
    @Test
    fun emptySearchCanBeClearedAndAiControlStateCanBeRead() {
        val place = LocalPlaceNodes(nodes)
        val empty = NodeSelector(text = "没有匹配当前搜索条件的标记")
        val query = "虚构节点${UUID.randomUUID().toString().take(12)}"
        launchApp()
        place.openSettings()
        place.openMarkerManagement()
        place.query(query, resultCount = 0)
        nodes.awaitVisible("核对无匹配结果提示", empty)

        nodes.setText("清空检索条件", place.search, "")
        nodes.awaitAbsent("核对检索条件已清空", place.search.copy(text = query))
        nodes.awaitAbsent("核对搜索空态已清除", empty)
        nodes.awaitAbsent("核对筛选结果数已清除", NodeSelector(text = "找到 0 个标记"))
        nodes.click("返回设置页", NodeSelector(label = "返回设置"))
        place.awaitSettings()

        val settingsScroll = NodeSelector(className = "android.widget.ScrollView", scrollable = true)
        val enabled = nodes.checked("读取 AI 控制开关", "启用 AI 控制", scrollIn = settingsScroll)
        Log.i("AccessibilitySmoke", "aiControlEnabled=$enabled")
        nodes.click("返回主地图", NodeSelector(label = "返回地图"))
        nodes.awaitVisible("核对主地图入口", NodeSelector(label = "设置"))
    }
}
