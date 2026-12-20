package com.visualzyzy.chuxingdazi.a11y.nodes

import org.junit.Test

class T07CategoryColorNodeTest : StandardNodeTest() {
    @Test
    fun createsCategoryWithSelectedIconAndRgbColorAndReopensIt() {
        requireIsolatedPlaceEnvironment()
        requireFictionalFixtures()
        val name = fixtureArg("t07Category")
        val flow = PlaceFlowNodes(nodes)
        val title = NodeSelector(text = "分类管理")
        val add = NodeSelector(text = "＋ 新建自定义分类")
        val createTitle = NodeSelector(text = "新建自定义分类")
        val field = NodeSelector(editable = true)
        val icon = NodeSelector(label = "游乐园")
        val adjustColor = NodeSelector(text = "调整颜色")
        val color = NodeSelector(text = "#3A84C2")

        launchApp()
        LocalPlaceNodes(nodes).openSettings()
        nodes.click("进入分类管理", NodeSelector(label = "分类管理"))
        nodes.awaitVisible("识别分类管理页", title)
        flow.scrollAndClick("打开新建自定义分类草稿", add)
        nodes.awaitVisible("识别新建分类对话框", createTitle)
        nodes.awaitAbsent("核对管理页的新建入口未穿透分类对话框", add)
        nodes.awaitVisible("核对分类名称字段标签", NodeSelector(label = "分类名称"))
        flow.input("填写新分类名称", field, name)
        nodes.scrollTo("找到有名称的游乐园图标", icon, placeFlowVerticalScroll)
        nodes.checked("核对游乐园图标尚未选中", "游乐园", expected = false)
        nodes.click("选择游乐园图标", icon)
        nodes.checked("核对草稿选中游乐园图标", "游乐园", expected = true)
        flow.scrollAndClick("为新分类草稿打开选色页", adjustColor)
        nodes.awaitVisible("识别选色页", NodeSelector(text = "选择颜色"))
        nodes.awaitVisible("核对选色仅回传新分类草稿", NodeSelector(text = "颜色先应用到分类草稿，创建或保存分类后生效。"))
        nodes.awaitVisible("核对新分类的默认色值", NodeSelector(text = "当前色值 #94A3B8"))

        val components = listOf(
            Triple("R 红", "148", "58"),
            Triple("G 绿", "163", "132"),
            Triple("B 蓝", "184", "194"),
        )
        components.forEach { (label, old, value) ->
            val component = NodeSelector(text = old, editable = true)
            nodes.scrollTo("找到 $label 分量输入框", component, placeFlowVerticalScroll)
            nodes.awaitVisible("核对 $label 分量标签", NodeSelector(label = label))
            flow.input("填写 $label 分量", component, value)
        }
        nodes.scrollTo("找到 RGB 合成后的十六进制色值", NodeSelector(text = "当前色值 #3A84C2"), placeFlowVerticalScroll, backward = true)
        nodes.click("将 RGB 颜色应用到新分类草稿", NodeSelector(text = "应用到草稿"))

        nodes.scrollTo("核对选色后返回分类草稿", createTitle, placeFlowVerticalScroll, backward = true)
        nodes.awaitVisible("核对分类草稿名称仍在", NodeSelector(text = name, editable = true))
        nodes.scrollTo("核对新颜色已回填分类草稿", color, placeFlowVerticalScroll)
        flow.scrollAndClick("保存新自定义分类", NodeSelector(text = "保存分类"))
        nodes.awaitVisible("核对回到分类管理页", title)
        nodes.awaitVisible("核对分类保存结果", NodeSelector(text = "已保存分类「$name」"))

        flow.scrollAndClick("重新打开刚创建的自定义分类", NodeSelector(text = name))
        nodes.awaitVisible("重开后核对分类编辑页对象", NodeSelector(text = "编辑分类「$name」"))
        nodes.awaitVisible("重开后核对分类名称", NodeSelector(text = name, editable = true))
        nodes.scrollTo("重开后找到游乐园图标", icon, placeFlowVerticalScroll)
        nodes.checked("重开后核对保存的图标仍选中", "游乐园", expected = true)
        nodes.scrollTo("重开后核对保存的十六进制色值", color, placeFlowVerticalScroll)
    }
}
