package com.visualzyzy.chuxingdazi.a11y.nodes

import org.junit.Test

class T06FilterPlacesNodeTest : StandardNodeTest() {
    @Test
    fun filtersByListAndVisitStateAndOpensFullScreenResult() {
        requireIsolatedPlaceEnvironment()
        requireFictionalFixtures()
        val list = fixtureArg("t06List")
        val name = fixtureArg("t06Name")
        val address = fixtureArg("t06Address")

        val initialCount = if (androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("sampleSet") == "T06") 6 else 3
        val listFilter = "按清单筛选"
        val unvisited = "只看未到访"
        val listFilterControl = NodeSelector(text = listFilter)
        val unvisitedControl = NodeSelector(text = unvisited)
        val listOption = NodeSelector(text = list)
        val detailClose = NodeSelector(label = "关闭点位详情")

        fun openFilter() {
            nodes.click("从主地图打开标记筛选", NodeSelector(label = "筛选"))
            nodes.awaitVisible("识别标记筛选面板", NodeSelector(text = "标记筛选"))
        }

        launchApp()
        openFilter()
        nodes.checked("确认已显示标记", "显示标记", expected = true)
        nodes.awaitVisible("核对全部样本标记均显示", NodeSelector(text = "$initialCount 个标记符合筛选条件"))
        nodes.click("展开标记筛选为全屏", NodeSelector(text = "展开至全屏"))
        nodes.awaitVisible("识别全屏筛选状态", NodeSelector(text = "收起"))
        nodes.awaitAbsent("核对全屏筛选隐藏被覆盖的设置入口", NodeSelector(label = "设置"))
        nodes.scrollTo("找到未到访筛选开关", unvisitedControl, placeFlowVerticalScroll)
        nodes.checked("核对原未到访筛选关闭", unvisited, expected = false)
        nodes.scrollTo("找到清单筛选开关", listFilterControl, placeFlowVerticalScroll)
        nodes.checked("核对原清单筛选关闭", listFilter, expected = false)
        nodes.click("启用按清单筛选", listFilterControl)
        nodes.checked("核对清单筛选已启用", listFilter, expected = true)
        nodes.scrollTo("找到指定清单", listOption, placeFlowVerticalScroll)
        nodes.checked("核对没有保留先前的清单选择", "全部", expected = true)
        nodes.click("仅选择指定清单", listOption)
        nodes.checked("核对指定清单已选中", list, expected = true)
        nodes.awaitVisible("核对按清单仅保留两个标记", NodeSelector(text = "2 个标记符合筛选条件"))
        nodes.scrollTo("返回未到访筛选开关", unvisitedControl, placeFlowVerticalScroll, backward = true)
        nodes.click("开启只看未到访", unvisitedControl)
        nodes.checked("核对只看未到访已开启", unvisited, expected = true)
        val resultHeading = NodeSelector(text = "当前显示 · 1 个标记")
        nodes.scrollTo("找到全屏筛选结果区", resultHeading, placeFlowVerticalScroll)
        val targetAddress = NodeSelector(text = address)
        nodes.scrollTo("找到地址匹配的全屏结果", targetAddress, placeFlowVerticalScroll)
        nodes.clickRow("按名称和地址打开目标点位卡", NodeSelector(text = name), targetAddress)
        nodes.awaitVisible("核对目标点位卡已打开", detailClose)
        nodes.awaitVisible("核对详情卡名称", NodeSelector(text = name))
        nodes.awaitVisible("核对详情卡地址", targetAddress)
        nodes.awaitVisible("核对详情卡的未到访状态", NodeSelector(text = "未到访"))

        nodes.click("关闭目标点位卡", detailClose)
        openFilter()
        nodes.click("全屏打开筛选以恢复初始值", NodeSelector(text = "展开至全屏"))
        nodes.awaitVisible("确认已展开待恢复的筛选面板", NodeSelector(text = "收起"))
        nodes.scrollTo("找到清单筛选用于恢复初始值", listOption, placeFlowVerticalScroll)
        nodes.checked("核对待恢复的清单选项仍选中", list, expected = true)
        nodes.click("取消指定清单选择", listOption)
        nodes.checked("核对指定清单不再选中", list, expected = false)
        nodes.scrollTo("找到清单筛选开关用于恢复", listFilterControl, placeFlowVerticalScroll, backward = true)
        nodes.click("关闭按清单筛选", listFilterControl)
        nodes.checked("核对按清单筛选已恢复", listFilter, expected = false)
        nodes.scrollTo("找到未到访开关用于恢复", unvisitedControl, placeFlowVerticalScroll, backward = true)
        nodes.click("恢复显示已到访点位", unvisitedControl)
        nodes.checked("核对只看未到访已恢复", unvisited, expected = false)
        nodes.awaitVisible("核对标记全部恢复显示", NodeSelector(text = "$initialCount 个标记符合筛选条件"))
        nodes.click("关闭已恢复的筛选面板", NodeSelector(label = "关闭筛选"))
    }
}
