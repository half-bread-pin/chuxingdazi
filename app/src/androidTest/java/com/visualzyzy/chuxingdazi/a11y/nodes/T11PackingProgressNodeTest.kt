package com.visualzyzy.chuxingdazi.a11y.nodes

import org.junit.Test

class T11PackingProgressNodeTest : StandardNodeTest() {
    @Test
    fun addsAndConfirmsItemAndReadsProgressOnBothScreens() {
        requireIsolatedTripEnvironment()
        requireFictionalFixtures()
        val trip = fictionalTripValue(fixtureArg("t11Trip"), "t11Trip")
        val item = fictionalTripValue(fixtureArg("t11Item"), "t11Item")
        val day = TripDay.parse(fixtureArg("t11Date"), "t11Date")
        val dates = TripDates(day, day)
        val flow = TripFlowNodes(nodes)
        val packing = NodeSelector(text = "物资清单")
        val checkbox = "确认 $item"

        launchApp()
        flow.openTripList()
        flow.openTrip(trip, dates, points = 0, segments = 0)
        nodes.clickRow("从目标行程打开初始进度为零的物资清单", packing, NodeSelector(text = "0/0"))
        nodes.awaitVisible("识别物资清单页", packing)
        nodes.awaitVisible("核对物资清单所属行程和日期", NodeSelector(text = "$trip · ${dates.packingText} · 携带与购买"))
        nodes.awaitVisible("核对物资清单初始为空", NodeSelector(text = "还没有物资"))
        flow.setField("填写新的虚构物资名称", "物资名称", item)
        nodes.click("提交物资新增一次", NodeSelector(text = "＋ 添加"))
        nodes.awaitVisible("核对物资新增反馈", NodeSelector(text = "已添加“$item”"))
        nodes.awaitVisible("核对物资总数为一", NodeSelector(text = "全部 1"))
        nodes.awaitVisible("核对新增一个待确认条目", NodeSelector(text = "待确认 1"))
        nodes.checked("核对新物资处于未确认状态", checkbox, expected = false)

        nodes.click("将指定的新物资勾为已确认", NodeSelector(label = checkbox, checkable = true, checked = false))
        nodes.checked("核对物资勾选已写入", checkbox, expected = true)
        nodes.awaitVisible("核对物资清单页已确认数为一", NodeSelector(text = "已确认 1"))
        nodes.awaitVisible("核对勾选后物资总数仍为一", NodeSelector(text = "全部 1"))
        nodes.awaitVisible("核对清单进度说明全部已确认", NodeSelector(text = "全部物资已确认，旅途中也可随时补充和核对"))

        flow.backToTimeline(trip, dates)
        nodes.awaitRow("核对时间轴的同一物资入口显示一项已确认、共一项", packing, NodeSelector(text = "1/1"))
    }
}
