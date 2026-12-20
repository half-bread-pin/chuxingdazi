package com.visualzyzy.chuxingdazi.a11y.nodes

import org.junit.Test

class T05SearchPointNodeTest : StandardNodeTest() {
    @Test
    fun savesSearchResultToSpecifiedListAndVerifiesMembership() {
        requireIsolatedPlaceEnvironment()
        requireFictionalFixtures()
        val query = fixtureArg("t05Query")
        val savedName = fixtureArg("t05SavedName")
        val list = fixtureArg("t05List")

        val flow = PlaceFlowNodes(nodes)
        val search = NodeSelector(editable = true)
        val add = NodeSelector(text = "为该位置添加标记")
        val listOption = NodeSelector(text = list)

        launchApp()
        nodes.awaitVisible("识别主地图搜索入口", NodeSelector(text = "搜索地点、商户", editable = false))
        nodes.click("打开联网地点搜索", NodeSelector(text = "搜索地点、商户", editable = false))
        nodes.awaitVisible("识别联网搜索输入框", search)
        flow.input("输入公开地点的检索词", search, query)
        nodes.awaitVisible("识别当前检索的结果页", NodeSelector(text = "搜索结果"))
        val resultName: String
        val resultRegion: String
        val address: String
        val addContext: String
        val context: NodeSelector
        if (sampleSet == "T05") {
            val library = NodeSelector(labelPattern = Regex("^上海图书馆[（(]?东馆[）)]?$"), editable = false)
            val district = NodeSelector(labelPattern = Regex("^上海市? · 浦东新区 · .+"))
            val line = nodes.readRowText("唯一匹配指定展馆和浦东新区地址", library, district, 30_000)
            context = NodeSelector(text = line)
            resultName = nodes.readRowText("读取所选结果的名称", context, library)
            val parts = line.split(" · ")
            check(parts.size in 3..4 && parts[2].isNotBlank()) { "搜索结果缺少可核对的完整地址" }
            resultRegion = (parts.drop(3) + listOf(parts[1], parts[0])).joinToString(" · ")
            address = parts[2]
            check(Regex("(?:迎春路|合欢路)\\s*300\\s*号").containsMatchIn(address)) {
                "搜索结果与东馆公布的入口地址不符"
            }
            addContext = parts.take(3).joinToString(" · ")
        } else {
            resultName = fixtureArg("t05ResultName")
            context = NodeSelector(text = fixtureArg("t05ResultContext"))
            resultRegion = fixtureArg("t05ResultRegion")
            address = fixtureArg("t05Address")
            addContext = fixtureArg("t05AddContext")
        }
        nodes.awaitVisible("等待出现地址及城市均匹配的结果", context, timeoutMs = 30_000)
        nodes.clickRow("按名称、城市和地址打开搜索结果", NodeSelector(text = resultName, editable = false), context)

        nodes.awaitVisible("识别搜索地点信息卡", NodeSelector(text = "地点信息"))
        nodes.awaitVisible("核对预览地址", NodeSelector(text = address))
        nodes.awaitVisible("核对预览城市及区域", NodeSelector(text = resultRegion))
        nodes.awaitVisible("核对该位置可新增标记", add, timeoutMs = 30_000)
        nodes.awaitAbsent("核对预览没有同名或附近的已存地点警告", NodeSelector(text = "点位库内有同名或附近点位，请核对。"))
        nodes.click("为已核对的位置添加标记", add)
        nodes.awaitVisible("识别添加点位页", NodeSelector(text = "添加点位"))
        nodes.awaitVisible("核对表单中地点的城市和地址", NodeSelector(text = addContext))
        flow.input("用预填地点名称定位并填写虚构名称", NodeSelector(text = resultName, editable = true), savedName)
        nodes.scrollTo("找到指定清单选项", listOption, placeFlowVerticalScroll)
        nodes.checked("核对新点位尚未选择该清单", list, expected = false)
        nodes.click("为新点位选择指定清单", listOption)
        nodes.checked("核对指定清单已选", list, expected = true)
        flow.scrollAndClick("确认添加新点位", NodeSelector(text = "确认添加"))

        nodes.awaitVisible("核对点位已保存的反馈", NodeSelector(text = "点位已保存 · $savedName"))
        nodes.awaitVisible("核对清单已加入的反馈", NodeSelector(text = "$list · 已加入"))
        nodes.click("返回地图核对持久化点位", NodeSelector(text = "返回地图核对"))
        flow.openMarkerManagement()
        flow.openPlace(savedName, address)
        nodes.checked("重开点位核对指定清单归属", list, scrollIn = placeFlowVerticalScroll, expected = true)
    }
}
