package com.visualzyzy.chuxingdazi.a11y.nodes

import android.accessibilityservice.AccessibilityServiceInfo
import android.annotation.TargetApi
import android.app.Instrumentation
import android.app.UiAutomation
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.text.TextUtils
import android.util.Log
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assume.assumeTrue
import org.junit.Test

@TargetApi(34)
class AssistiveServiceProbeTest {
    @Test
    fun observe() {
        val arguments = InstrumentationRegistry.getArguments()
        val scenario = arguments.getString("serviceProbe") ?: run {
            assumeTrue("辅助服务观察须显式指定 serviceProbe", false)
            return
        }
        require(scenario == "talkback" || scenario == "switch-access") {
            "serviceProbe 须为 talkback 或 switch-access"
        }
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val testClass = AssistiveServiceProbeTest::class.java.name
        val selectedTest = arguments.getString("class")
        require(
            instrumentation.targetContext.packageName == PROBE_PACKAGE &&
                (selectedTest == testClass || selectedTest == "$testClass#observe"),
        ) {
            "辅助服务观察须在独立黑盒包中单独指定本测试类运行"
        }
        assumeTrue("辅助服务观察需要 Android 14 或更高版本", Build.VERSION.SDK_INT >= 34)
        val rawDuration = arguments.getString("observeMs")
        val duration = if (rawDuration == null) 60_000L else rawDuration.toLongOrNull()
        require(duration != null && duration in 1_000L..300_000L) {
            "observeMs 须为 1000 至 300000 毫秒"
        }

        val automation = checkNotNull(
            instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES),
        ) { "无法建立保留现有辅助服务的观察连接" }
        val info = checkNotNull(automation.serviceInfo) { "无法读取观察连接配置" }
        info.packageNames = arrayOf(APP_PACKAGE)
        info.eventTypes = OBSERVED_EVENTS
        info.notificationTimeout = 0L
        info.flags = info.flags and AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS.inv()
        automation.serviceInfo = info

        val start = SystemClock.uptimeMillis()
        val end = start + duration
        val output = ObservationLog(start, end)
        automation.setOnAccessibilityEventListener { event ->
            if (event.eventTime in start until end && SystemClock.uptimeMillis() < end) {
                observationFor(event)?.let { (eventType, label) -> output.record(event.eventTime, eventType, label) }
            }
        }
        try {
            report(instrumentation, "ready scenario=$scenario observeMs=$duration evidence=diagnostic")
            var lastSnapshot: String? = null
            while (SystemClock.uptimeMillis() < end) {
                val focus = automation.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY)
                val snapshot = focus?.takeIf { it.isObservable() && it.isAccessibilityFocused }
                    ?.let { it.safeLabel() ?: UNLABELED }
                if (snapshot != null && snapshot != lastSnapshot) {
                    output.record(SystemClock.uptimeMillis(), "accessibility_focus_snapshot", snapshot)
                }
                lastSnapshot = snapshot
                SystemClock.sleep((end - SystemClock.uptimeMillis()).coerceIn(0L, SAMPLE_INTERVAL_MS))
            }
        } finally {
            automation.setOnAccessibilityEventListener(null)
            val (written, dropped) = output.close()
            report(instrumentation, "finished recorded=$written dropped=$dropped evidence=diagnostic")
        }
    }

    @Suppress("DEPRECATION")
    private fun observationFor(event: AccessibilityEvent): Pair<String, String>? {
        if (event.packageName?.toString() != APP_PACKAGE || event.isPassword || event.isAccessibilityDataSensitive) {
            return null
        }
        val source = event.getSource(0)
        if (source != null &&
            (source.packageName?.toString() != APP_PACKAGE || source.isPassword || source.isAccessibilityDataSensitive)
        ) return null

        val eventType = when (event.eventType) {
            AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED -> "accessibility_focus"
            AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED -> "accessibility_focus_cleared"
            AccessibilityEvent.TYPE_VIEW_FOCUSED -> "input_focus"
            AccessibilityEvent.TYPE_VIEW_CLICKED -> "click"
            AccessibilityEvent.TYPE_VIEW_SELECTED -> "selected"
            AccessibilityEvent.TYPE_VIEW_SCROLLED -> "scroll"
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> "window_state"
            AccessibilityEvent.TYPE_ANNOUNCEMENT -> "announcement_event"
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> when {
                event.contentChangeTypes and PANE_CHANGES != 0 -> "pane_change"
                source != null && !source.isEditable && source.liveRegion != View.ACCESSIBILITY_LIVE_REGION_NONE ->
                    "live_region_change"
                else -> return null
            }
            else -> return null
        }
        val label = source?.takeIf { it.isObservable() }?.safeLabel()
            ?: if (eventType in WINDOW_EVENTS) event.text.firstNotNullOfOrNull(::fixedLabel) else null
        return eventType to (label ?: UNLABELED)
    }

    private fun AccessibilityNodeInfo.isObservable() = packageName?.toString() == APP_PACKAGE &&
        isVisibleToUser && !isPassword && !isAccessibilityDataSensitive

    private fun AccessibilityNodeInfo.hasOwnAction() =
        isScreenReaderFocusable || isFocusable || isClickable || isLongClickable || isCheckable || isEditable || isScrollable

    private fun AccessibilityNodeInfo.labelValues() =
        listOf(contentDescription, hintText, if (isEditable) null else text, paneTitle)

    private fun CharSequence?.allowedLabel(): String? {
        if (this == null) return null
        if (startsWith("虚构")) return "fictional_item"
        return fixedLabel(this)
    }

    private fun fixedLabel(value: CharSequence?) = ALLOWED_LABELS.firstOrNull { TextUtils.equals(it, value) }

    private fun AccessibilityNodeInfo.safeLabel(): String? {
        val values = labelValues()
        values.firstNotNullOfOrNull { it.allowedLabel() }?.let { return it }
        if (isEditable || values.any { !it.isNullOrBlank() }) return null

        // 可读名称缺失时，只核对相邻合并语义，避免读到独立控件的文字。
        if (!hasOwnAction()) {
            val parent = getParent(0)?.takeIf { it.isObservable() && it.isScreenReaderFocusable }
            return parent?.labelValues()?.firstNotNullOfOrNull { it.allowedLabel() }
        }
        if (!isScreenReaderFocusable || childCount > MAX_LABEL_CHILDREN) return null
        val labels = (0 until childCount).mapNotNull { index ->
            val child = getChild(index, 0)?.takeIf { it.isObservable() && !it.hasOwnAction() }
            child?.labelValues()?.firstNotNullOfOrNull { it.allowedLabel() }
        }
        return labels.distinct().singleOrNull()
    }

    private fun report(instrumentation: Instrumentation, message: String) {
        Log.i(TAG, message)
        instrumentation.sendStatus(2, Bundle().apply { putString("stream", "$TAG $message\n") })
    }

    private class ObservationLog(private val start: Long, private val end: Long) {
        private var closed = false
        private var written = 0
        private var dropped = 0

        @Synchronized
        fun record(observedAt: Long, eventType: String, label: String) {
            if (closed || observedAt !in start until end) return
            if (written == MAX_RECORDED_EVENTS) {
                dropped++
                return
            }
            written++
            Log.i(TAG, "observation=$written elapsedMs=${observedAt - start} event=$eventType label=$label")
        }

        @Synchronized
        fun close(): Pair<Int, Int> {
            closed = true
            return written to dropped
        }
    }

    private companion object {
        const val APP_PACKAGE = "com.visualzyzy.chuxingdazi"
        const val PROBE_PACKAGE = "com.visualzyzy.chuxingdazi.accessibilitytest"
        const val TAG = "AssistiveServiceProbe"
        const val UNLABELED = "unlabeled"
        const val SAMPLE_INTERVAL_MS = 750L
        const val MAX_LABEL_CHILDREN = 4
        const val MAX_RECORDED_EVENTS = 512

        val PANE_CHANGES = AccessibilityEvent.CONTENT_CHANGE_TYPE_PANE_APPEARED or
            AccessibilityEvent.CONTENT_CHANGE_TYPE_PANE_DISAPPEARED or AccessibilityEvent.CONTENT_CHANGE_TYPE_PANE_TITLE
        val WINDOW_EVENTS = setOf("window_state", "pane_change")

        @Suppress("DEPRECATION")
        val OBSERVED_EVENTS = AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED or
            AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED or AccessibilityEvent.TYPE_VIEW_FOCUSED or
            AccessibilityEvent.TYPE_VIEW_CLICKED or AccessibilityEvent.TYPE_VIEW_SELECTED or
            AccessibilityEvent.TYPE_VIEW_SCROLLED or AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED or AccessibilityEvent.TYPE_ANNOUNCEMENT

        val ALLOWED_LABELS = setOf(
            "《腾讯位置服务开放API服务协议》", "《腾讯地图导航sdk隐私协议》", "同意并继续", "不同意，退出",
            "设置", "添加点位", "筛选", "行程", "路线", "返回", "返回地图", "取消", "确定", "关闭",
            "标记管理", "按名称或地址搜索", "返回设置", "没有匹配当前搜索条件的标记", "标记筛选", "关闭筛选",
            "点位详情", "关闭点位详情", "点位更多操作", "更多操作", "编辑", "删除点位", "点位已保存",
            "清单管理", "返回清单列表", "关闭添加点位", "分类管理", "新建分类", "关闭分类编辑", "选择图标",
            "我的行程", "＋ 新建行程", "新建行程", "行程名称", "开始日期", "结束日期", "创建并开始排布",
            "保存安排", "在地图上显示", "物资名称", "已保存行程日期", "正在读取行程点位…", "这趟还没排点位",
            "从点位选择起点", "起点地图搜点", "从点位选择终点", "终点地图搜点", "驾车", "确认路线", "预览",
            "方案 1", "方案 2", "方案 3", "路线预览", "开始导航", "正在规划导航路线",
        )
    }
}
