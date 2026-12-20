package com.visualzyzy.chuxingdazi.a11y.nodes

import org.junit.Test

class T03ManageListsNodeTest : StandardNodeTest() {
    @Test
    fun createsRenamesAndMovesListDownOnePosition() {
        requireIsolatedPlaceEnvironment()
        requireFictionalFixtures()
        val neighbor = fixtureArg("t03NeighborList")
        val initialName = fixtureArg("t03NewList")
        val renamed = fixtureArg("t03RenamedList")
        check(setOf(neighbor, initialName, renamed).size == 3) { "清单样本名称须互异" }

        launchApp()
        PlaceFlowNodes(nodes).openListManagement()
        nodes.createRenameAndMoveList(neighbor, initialName, renamed)
    }
}

internal fun StandardNodes.createRenameAndMoveList(
    neighbor: String, initialName: String, renamed: String,
) {
    val nodes = this
    val flow = PlaceFlowNodes(nodes)
    val field = NodeSelector(editable = true)
    val firstNeighbor = NodeSelector(text = neighbor)
    val newList = NodeSelector(text = initialName)
    val renamedList = NodeSelector(text = renamed)

    nodes.awaitRow("核对已有的相邻清单", firstNeighbor)
    nodes.awaitAbsent("核对待创建名称可用", newList)
    nodes.awaitAbsent("核对待改名称可用", renamedList)
    nodes.click("打开新建清单对话框", NodeSelector(text = "＋ 新建清单"))
    nodes.awaitVisible("识别新建清单对话框", NodeSelector(text = "新建清单"))
    nodes.awaitAbsent("核对清单列表未穿透新建对话框", firstNeighbor)
    nodes.awaitVisible("核对清单名称字段标签", NodeSelector(label = "清单名称"))
    flow.input("填写新清单名称", field, initialName)
    nodes.click("创建清单", NodeSelector(text = "创建"))
    flow.awaitListManagement()
    nodes.awaitVisible("确认新清单创建完成", NodeSelector(text = "已创建清单「$initialName」"))
    nodes.awaitOrder("核对新清单位于原清单之前", newList, firstNeighbor)

    fun openManagement(name: String) {
        nodes.click("打开指定清单的管理操作", NodeSelector(label = "管理清单 $name"))
        nodes.awaitVisible("核对管理对话框对应指定清单", NodeSelector(text = "管理清单「$name」"))
        nodes.awaitVisible("核对原清单名称输入值", NodeSelector(text = name, editable = true))
    }

    openManagement(initialName)
    flow.input("填写清单的新名称", field.copy(text = initialName), renamed)
    nodes.click("保存清单名称", NodeSelector(text = "保存名称"))
    flow.awaitListManagement()
    nodes.awaitAbsent("核对清单旧名称已消失", newList)
    nodes.awaitOrder("核对改名后顺序未改变", renamedList, firstNeighbor)
    openManagement(renamed)
    flow.scrollAndClick("将改名后的清单下移一位", NodeSelector(text = "↓ 下移"))
    flow.awaitListManagement()
    nodes.awaitOrder("核对下移后两条清单的相邻顺序", firstNeighbor, renamedList)
}
