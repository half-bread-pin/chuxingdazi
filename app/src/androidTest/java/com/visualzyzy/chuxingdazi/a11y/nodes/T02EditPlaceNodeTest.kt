package com.visualzyzy.chuxingdazi.a11y.nodes

import org.junit.Test

class T02EditPlaceNodeTest : StandardNodeTest() {
    @Test
    fun savesNoteAndVisitStateAndReadsThemOnReopen() {
        requireIsolatedPlaceEnvironment()
        requireFictionalFixtures()
        val name = fixtureArg("t02Name")
        val address = fixtureArg("t02Address")
        val list = fixtureArg("t02List")
        val oldNote = fixtureArg("t02OldNote")
        val newNote = fixtureArg("t02NewNote")
        check(setOf(name, oldNote, newNote).size == 3) { "地点名称和新旧备注须互异" }

        launchApp()
        PlaceFlowNodes(nodes).openMarkerManagement()
        nodes.changeAndCheckPlace(name, address, list, oldNote, newNote)
    }
}

internal fun StandardNodes.changeAndCheckPlace(
    name: String, address: String, list: String, oldNote: String, newNote: String,
) {
    val nodes = this
    val flow = PlaceFlowNodes(nodes)
    val oldValue = NodeSelector(text = oldNote, editable = true)
    val newValue = NodeSelector(text = newNote, editable = true)
    val visited = NodeSelector(text = "已到访")

    flow.openPlace(name, address)
    nodes.checked("核对编辑前清单归属", list, scrollIn = placeFlowVerticalScroll, expected = true)
    nodes.scrollTo("找到编辑前的到访状态", visited, placeFlowVerticalScroll)
    nodes.checked("核对点位原为未到访", "已到访", expected = false)
    nodes.click("把点位标记为已到访", visited)
    nodes.checked("核对草稿到访状态", "已到访", expected = true)
    nodes.scrollTo("按原有备注值找到备注输入框", oldValue, placeFlowVerticalScroll)
    nodes.awaitVisible("核对备注字段标签", NodeSelector(label = "备注"))
    flow.input("替换备注", oldValue, newNote)
    nodes.click("保存备注和到访状态", NodeSelector(text = "保存点位"))
    flow.awaitMarkerManagement()

    flow.openPlace(name, address)
    nodes.checked("重开后核对原清单归属", list, scrollIn = placeFlowVerticalScroll, expected = true)
    nodes.scrollTo("重开后找到到访状态", visited, placeFlowVerticalScroll)
    nodes.checked("重开后核对已到访", "已到访", expected = true)
    nodes.scrollTo("重开后核对新备注", newValue, placeFlowVerticalScroll)
}
