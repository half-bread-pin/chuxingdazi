package com.visualzyzy.chuxingdazi.a11y.nodes

import org.junit.Test

class T01LocalPlaceNodeTest : StandardNodeTest() {
    @Test
    fun selectsSameNamePlaceByAddressAndReturnsWithoutEditing() {
        requireFictionalFixtures()
        val name = fixtureArg("t01Name")
        val address = fixtureArg("t01TargetAddress")
        val otherAddress = fixtureArg("t01OtherAddress")
        val category = fixtureArg("t01Category")
        val listName = fixtureArg("t01List")
        val visited = fixtureArg("t01Visited").toBooleanStrictOrNull()
            ?: throw AssertionError("样本到访状态须为布尔值")
        check(!otherAddress.contains(address, ignoreCase = true)) { "样本地址须可通过地址检索区分" }

        val place = LocalPlaceNodes(nodes)
        launchApp()
        place.openSettings()
        place.openMarkerManagement()
        nodes.readSameNamePlace(name, address, otherAddress, category, listName, visited)
    }
}

internal fun StandardNodes.readSameNamePlace(
    name: String, address: String, otherAddress: String,
    category: String, listName: String, visited: Boolean,
) {
    val nodes = this
    val place = LocalPlaceNodes(nodes)
    place.query(name, resultCount = 2)

    val placeName = NodeSelector(text = name, editable = false)
    val targetAddress = NodeSelector(text = address)
    nodes.awaitRow("核对另一处同名地点", placeName, NodeSelector(text = otherAddress))
    nodes.clickRow("按名称和地址打开目标地点", placeName, targetAddress)

    val detailTitle = NodeSelector(text = "编辑点位")
    nodes.awaitVisible("识别点位详情", detailTitle)
    nodes.awaitVisible("核对详情名称标签", NodeSelector(label = "地点名称"))
    nodes.awaitVisible("核对详情名称", NodeSelector(text = name, editable = true))
    nodes.awaitVisible("核对详情地址", targetAddress)
    check(nodes.checked("核对详情分类", category)) { "分类未选中" }
    val detailScroll = NodeSelector(className = "android.widget.ScrollView", scrollable = true)
    check(nodes.checked("核对清单归属", listName, scrollIn = detailScroll)) { "目标地点未加入样本清单" }
    check(nodes.checked("核对到访状态", "已到访", scrollIn = detailScroll) == visited) { "到访状态与样本不符" }

    nodes.click("只读返回标记管理", NodeSelector(label = "返回"))
    place.awaitMarkerManagement()
    nodes.awaitAbsent("核对详情已关闭", detailTitle)
    nodes.awaitAbsent("核对无放弃修改确认", NodeSelector(text = "放弃修改？"))
    place.query(address, resultCount = 1)
    nodes.awaitRow("核对按地址返回同一地点", placeName, targetAddress)
}
