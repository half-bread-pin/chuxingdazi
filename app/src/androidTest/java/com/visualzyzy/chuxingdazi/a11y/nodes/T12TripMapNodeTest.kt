package com.visualzyzy.chuxingdazi.a11y.nodes

import android.accessibilityservice.AccessibilityServiceInfo.FLAG_REQUEST_TOUCH_EXPLORATION_MODE
import android.os.SystemClock
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Test

class T12TripMapNodeTest : StandardNodeTest() {
    @Test
    fun selectsDayAndOpensPointFromOrderedList() {
        val arguments = InstrumentationRegistry.getArguments()
        val verifyMapFocus = when (arguments.getString("verifyMapFocus")) {
            null, "false" -> false
            "true" -> true
            else -> error("verifyMapFocus 须为 true 或 false")
        }
        if (verifyMapFocus) {
            check(arguments.getString("tripEnvironment") == "isolated") { "地图焦点验证需要隔离测试环境" }
            requireSampleSet("T12")
        }
        requireIsolatedTripEnvironment()
        requireFictionalFixtures()

        if (verifyMapFocus) {
            withTouchExploration { verifyPointDetails(verifyMapFocus = true) }
        } else {
            verifyPointDetails(verifyMapFocus = false)
        }
    }

    private fun verifyPointDetails(verifyMapFocus: Boolean) {
        val trip = fictionalTripValue(fixtureArg("t12Trip"), "t12Trip")
        val firstPlace = fictionalTripValue(fixtureArg("t12FirstPlace"), "t12FirstPlace")
        val secondPlace = fictionalTripValue(fixtureArg("t12SecondPlace"), "t12SecondPlace")
        check(firstPlace != secondPlace) { "地图顺序用例需要两个不同的目标点位" }
        val dates = TripDates(
            TripDay.parse(fixtureArg("t12Start"), "t12Start"),
            TripDay.parse(fixtureArg("t12End"), "t12End"),
        )
        check(dates.days == 2) { "地图顺序用例需要两天的虚构行程" }
        val flow = TripFlowNodes(nodes)
        val dayTitle = "第 2 天 · ${dates.end.fullText}"
        val dayChoice = NodeSelector(text = dayTitle)
        val orderTitle = NodeSelector(text = "$dayTitle · 点位顺序（2 个）")
        val first = NodeSelector(text = "编号 2 · $firstPlace")
        val second = NodeSelector(text = "编号 3 · $secondPlace")
        val firstTime = NodeSelector(text = "$dayTitle 09:15 出发")
        val openLabel = "查看点位详情"
        val closeLabel = "关闭点位详情"
        val close = NodeSelector(text = closeLabel)

        launchApp()
        flow.openTripList()
        flow.openTrip(trip, dates, points = 4, segments = 3)
        flow.awaitSegmentCount(3)
        nodes.click("从时间轴打开指定行程地图", NodeSelector(text = "在地图上显示"))
        nodes.awaitVisible("识别地图中的目标行程名称", NodeSelector(text = "行程地图 · $trip"))
        nodes.awaitVisible("识别地图中的目标行程日期", NodeSelector(text = dates.mapText))
        nodes.awaitVisible("核对全部天的顺序列表含三个点位", NodeSelector(text = "全部 · 点位顺序（3 个）"))
        nodes.scrollTo("找到第二天的日期选项", dayChoice, flow.horizontalScroll)
        nodes.click("筛选指定行程的第二天", dayChoice)
        nodes.awaitVisible("核对所选日期和两个可见地图节点", orderTitle)
        nodes.awaitVisible("核对未安排的点位数", NodeSelector(text = "待安排 1 个点位"))
        nodes.awaitOrder("按全程编号和点位名称核对第二天的先后顺序", first, second)
        nodes.awaitRow("核对目标点位行可打开详情", first, firstTime, clickActionLabel = openLabel)
        if (verifyMapFocus) {
            nodes.focusRowForAccessibility("将无障碍焦点移到目标点位", first, firstTime)
            nodes.awaitAccessibilityFocusedRow("核对目标行已获无障碍焦点", first, firstTime)
        }
        nodes.clickRow("按编号、名称和出发时间打开顺序列表点位", first, firstTime)
        nodes.awaitVisible("识别地图点位详情", close)
        nodes.awaitAbsent("核对地图点位详情已接替顺序列表", orderTitle)
        nodes.awaitVisible("核对详情的点位编号和名称", first)
        nodes.awaitVisible("核对详情的日期和出发时间", firstTime)
        nodes.awaitRow("核对关闭详情仍是目标点位行的动作", first, firstTime, close, clickActionLabel = closeLabel)
        if (verifyMapFocus) {
            nodes.awaitAccessibilityFocusedRow("核对展开后焦点仍在目标点位详情", first, firstTime, close)
        }
        nodes.clickRow("关闭目标点位的详情", first, firstTime, close)
        nodes.awaitAbsent("核对点位详情已关闭", close)
        nodes.awaitVisible("核对返回所选日期的顺序列表", orderTitle)
        nodes.awaitOrder("核对关闭详情后点位顺序保留", first, second)
        nodes.awaitRow("核对返回列表后目标点位行仍可打开详情", first, firstTime, clickActionLabel = openLabel)
        if (verifyMapFocus) {
            nodes.awaitAccessibilityFocusedRow("核对关闭后焦点仍在目标点位", first, firstTime)
        }
    }

    private fun withTouchExploration(test: () -> Unit) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        check(Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).isNullOrBlank()) {
            "地图焦点验证须与 TalkBack 等真实辅助服务分开运行"
        }
        val manager = checkNotNull(context.getSystemService(AccessibilityManager::class.java)) { "无法取得无障碍管理器" }
        val automation = checkNotNull(instrumentation.uiAutomation) { "无法建立无障碍测试连接" }
        val info = checkNotNull(automation.serviceInfo) { "无法读取无障碍测试连接配置" }
        val previousFlags = info.flags
        val previousTouchExploration = manager.isTouchExplorationEnabled
        try {
            info.flags = previousFlags or FLAG_REQUEST_TOUCH_EXPLORATION_MODE
            automation.serviceInfo = info
            awaitTouchExploration(manager, enabled = true, "系统未启用测试连接请求的触摸探索")
            test()
        } finally {
            info.flags = previousFlags
            automation.serviceInfo = info
            awaitTouchExploration(manager, enabled = previousTouchExploration, "触摸探索未恢复到测试前状态")
        }
    }

    private fun awaitTouchExploration(manager: AccessibilityManager, enabled: Boolean, failure: String) {
        val deadline = SystemClock.uptimeMillis() + 5_000L
        while (manager.isTouchExplorationEnabled != enabled && SystemClock.uptimeMillis() < deadline) {
            SystemClock.sleep(50L)
        }
        check(manager.isTouchExplorationEnabled == enabled) { failure }
    }
}
