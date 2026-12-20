package com.visualzyzy.chuxingdazi.a11y.nodes

import org.junit.Test

class T04ListMembersNodeTest : StandardNodeTest() {
    @Test
    fun addsAndRemovesMemberWhileKeepingPlaceInLibrary() {
        requireIsolatedPlaceEnvironment()
        requireFictionalFixtures()
        val list = fixtureArg("t04List")
        val name = fixtureArg("t04Name")
        val address = fixtureArg("t04Address")
        val category = fixtureArg("t04Category")

        val flow = PlaceFlowNodes(nodes)
        val search = LocalPlaceNodes(nodes).search
        val member = NodeSelector(text = name, editable = false)
        val memberDetails = NodeSelector(text = "$address · $category")
        val remove = NodeSelector(label = "移出 $name")
        val initialCount = if (androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("sampleSet") == "T04") 2 else 1
        val countBefore = NodeSelector(text = "$initialCount 个点位")

        launchApp()
        flow.openListManagement()
        flow.openList(list)
        nodes.awaitVisible("核对添加前清单已有成员数", countBefore)
        nodes.click("打开添加清单成员面板", NodeSelector(text = "＋ 添加点位"))
        nodes.awaitVisible("核对添加面板的目标清单", NodeSelector(text = "添加点位到「$list」"))
        nodes.awaitAbsent("核对清单底页操作未穿透添加面板", NodeSelector(label = "返回清单列表"))
        flow.input("按地址缩小点位候选范围", search, address)
        nodes.clickRow("选中名称和地址均匹配的点位", member, memberDetails)
        nodes.awaitVisible("核对只选中一个点位", NodeSelector(text = "已选 1 个点位"))
        nodes.click("确认添加一个测试成员", NodeSelector(text = "确认添加 · 1 个"))
        nodes.awaitVisible("核对点位添加结果", NodeSelector(text = "已添加 1 个，已在清单 0 个，失败 0 个，待核对 0 个"))
        nodes.click("从添加结果返回清单", NodeSelector(text = "返回清单"))
        nodes.awaitVisible("核对添加后清单成员数", NodeSelector(text = "${initialCount + 1} 个点位"))

        flow.input("在清单中查找刚添加的点位地址", search, address)
        nodes.awaitVisible("核对刚添加的点位名称", member)
        nodes.awaitVisible("核对刚添加的点位地址和分类", memberDetails)
        nodes.click("打开指定测试成员的移出确认", remove)
        nodes.awaitVisible("核对待移出点位名称", NodeSelector(text = "移出「$name」？"))
        nodes.awaitVisible("核对待移出点位所属清单与地址", NodeSelector(text = "从「$list」移出该点位。点位仍保留。\n$address"))
        nodes.click("确认仅移出指定测试成员", NodeSelector(text = "确认移出"))
        nodes.awaitVisible("核对移出后成员数恢复", countBefore)
        nodes.awaitAbsent("核对目标成员已经移出", remove)
        nodes.awaitVisible("核对移出完成反馈", NodeSelector(text = "已从「$list」移出「$name」，点位仍保留"))

        nodes.click("返回清单列表", NodeSelector(label = "返回清单列表"))
        flow.awaitListManagement()
        nodes.click("从清单管理返回设置", NodeSelector(label = "返回"))
        LocalPlaceNodes(nodes).awaitSettings()
        LocalPlaceNodes(nodes).openMarkerManagement()
        flow.openPlace(name, address)
        nodes.checked("重开点位核对已取消原清单归属", list, scrollIn = placeFlowVerticalScroll, expected = false)
    }
}
