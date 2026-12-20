package com.visualzyzy.chuxingdazi.a11y.nodes

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assume.assumeTrue
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

internal fun requireIsolatedTripEnvironment() {
    assumeTrue(
        "行程流程需要明确指定独立测试环境",
        InstrumentationRegistry.getArguments().getString("tripEnvironment") == "isolated",
    )
}

internal fun fictionalTripValue(value: String, key: String): String {
    check(value.startsWith("虚构") && value.length > 2 && value == value.trim()) {
        "$key 须使用以「虚构」开头的样本值"
    }
    return value
}

internal class TripDay private constructor(calendar: Calendar, val iso: String) {
    val millis = calendar.timeInMillis
    val monthIndex = calendar.get(Calendar.YEAR) * 12 + calendar.get(Calendar.MONTH)
    val monthTitle = "${calendar.get(Calendar.YEAR)}年${calendar.get(Calendar.MONTH) + 1}月"
    val fullText = "$monthTitle${calendar.get(Calendar.DAY_OF_MONTH)}日"
    val shortText = "${calendar.get(Calendar.MONTH) + 1}/${calendar.get(Calendar.DAY_OF_MONTH)}"
    val weekday = listOf("周日", "周一", "周二", "周三", "周四", "周五", "周六")[calendar.get(Calendar.DAY_OF_WEEK) - 1]
    val choice = "$iso $weekday"

    companion object {
        fun parse(value: String, key: String): TripDay {
            val utc = TimeZone.getTimeZone("UTC")
            val format = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).apply {
                isLenient = false
                timeZone = utc
            }
            val date = runCatching { format.parse(value) }.getOrNull()
            check(date != null && format.format(date) == value) { "$key 须使用有效的 yyyy-MM-dd 日期" }
            return TripDay(Calendar.getInstance(utc, Locale.ROOT).apply { time = date }, value)
        }

        fun today(): TripDay {
            val time = Calendar.getInstance(Locale.ROOT)
            return TripDay(time, SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(time.time))
        }
    }
}

internal class TripDates(val start: TripDay, val end: TripDay) {
    val days: Int = run {
        val duration = end.millis - start.millis
        check(duration in 0 until 365 * DAY_MILLIS) { "行程样本日期范围无效" }
        (duration / DAY_MILLIS).toInt() + 1
    }
    val listText = "${start.fullText}至${end.fullText} · $days 天"
    val packingText = "${start.shortText} ${start.weekday} – ${end.shortText} ${end.weekday}"
    val timelineText = "$packingText · 点此修改"
    val mapText = "${start.fullText} 至 ${end.fullText}"

    private companion object {
        const val DAY_MILLIS = 86_400_000L
    }
}

internal data class TripSegment(val day: TripDay, val start: String, val end: String) {
    val range = "${day.iso} $start 至 $end"
}

internal class TripFlowNodes(private val nodes: StandardNodes) {
    private val tripList = NodeSelector(text = "我的行程")
    private val newTrip = NodeSelector(text = "＋ 新建行程")
    private val back = NodeSelector(label = "返回")
    private val verticalScroll = NodeSelector(className = "android.widget.ScrollView", scrollable = true)
    val horizontalScroll = NodeSelector(className = "android.widget.HorizontalScrollView", scrollable = true)

    fun openTripList() {
        nodes.click("从主地图打开行程列表", NodeSelector(label = "行程"))
        awaitTripList()
    }

    fun awaitTripList() {
        nodes.awaitVisible("识别我的行程列表", tripList)
        nodes.awaitVisible("识别新建行程入口", newTrip)
    }

    fun createTrip(name: String, dates: TripDates) {
        nodes.awaitAbsent("确认待创建行程未在列表中", NodeSelector(text = name))
        nodes.click("打开新建行程表单", newTrip)
        nodes.awaitVisible("识别新建行程表单", NodeSelector(text = "新建行程"))
        setField("填写虚构行程名称", "行程名称", name)
        pickDate("开始", TripDay.today(), dates.start)
        pickDate("结束", dates.start, dates.end)
        nodes.awaitVisible("核对表单日期统计", NodeSelector(text = "共 ${dates.days} 天"))
        nodes.click("提交新行程一次", NodeSelector(text = "创建并开始排布"))
        awaitTimeline(name, dates)
    }

    private fun pickDate(kind: String, initial: TripDay, target: TripDay) {
        val monthSteps = target.monthIndex - initial.monthIndex
        check(monthSteps in -1..1) { "$kind 日期须在日期面板初始月或相邻月" }
        val dialog = NodeSelector(text = "选择${kind}日期")
        nodes.click("打开${kind}日期日历", NodeSelector(text = "${kind}日期"))
        nodes.awaitVisible("识别${kind}日期日历", dialog)
        nodes.awaitAbsent("核对日期日历遮挡行程保存入口", NodeSelector(text = "创建并开始排布"))
        nodes.awaitVisible("核对${kind}日期日历初始月份", NodeSelector(text = initial.monthTitle))
        if (monthSteps != 0) {
            val direction = if (monthSteps > 0) "下个月" else "上个月"
            nodes.click("翻到${kind}日期所在月份", NodeSelector(text = direction))
            nodes.awaitVisible("核对${kind}日期日历新月份", NodeSelector(text = target.monthTitle))
        }
        val day = if (TripDay.today().iso == target.iso) "${target.fullText}，今天" else target.fullText
        nodes.clickRow(
            "选择行程${kind}日期",
            NodeSelector(label = day),
            NodeSelector(enabled = true, checkable = true, checked = false),
        )
        nodes.checked("核对行程${kind}日期已选中", day, expected = true)
        nodes.click("确认行程${kind}日期", NodeSelector(text = "确定"))
        nodes.awaitVisible("核对表单已回填${kind}日期", NodeSelector(text = "$kind ${target.fullText}"))
    }

    fun backFromTimeline() {
        nodes.click("返回行程列表", back)
        awaitTripList()
    }

    fun backToTimeline(name: String, dates: TripDates) {
        nodes.click("返回行程时间轴", back)
        awaitTimeline(name, dates)
    }

    fun openTrip(name: String, dates: TripDates, points: Int, segments: Int) {
        nodes.clickRow(
            "按名称、日期和点位安排计数打开行程",
            NodeSelector(text = name),
            NodeSelector(text = dates.listText),
            NodeSelector(text = "$points 个点位 · $segments 个已安排"),
        )
        awaitTimeline(name, dates)
    }

    fun awaitTimeline(name: String, dates: TripDates) {
        nodes.awaitVisible("识别行程时间轴的日期", NodeSelector(text = dates.timelineText))
        nodes.awaitVisible("核对正在查看指定行程", NodeSelector(text = name))
    }

    fun awaitSegmentCount(count: Int) {
        nodes.awaitVisible("核对行程已安排段数", NodeSelector(text = "已安排 · $count 段"))
    }

    fun openSegment(trip: String, place: String, segment: TripSegment) {
        nodes.clickRow("按点位和完整原时段打开已安排卡", NodeSelector(text = place), NodeSelector(text = segment.range))
        awaitEditor("修改「$place」的安排", trip, segment.day)
        awaitSegmentValues(segment)
    }

    fun awaitEditor(title: String, trip: String, day: TripDay) {
        nodes.awaitVisible("识别安排编辑面板及点位", NodeSelector(text = title))
        nodes.awaitAbsent("核对安排编辑面板隔离时间轴", NodeSelector(text = "在地图上显示"))
        awaitEditorTripDate(trip, day)
    }

    fun awaitEditorTripDate(trip: String, day: TripDay) {
        nodes.awaitVisible("核对安排的所属行程和开始日期", NodeSelector(text = "$trip · 开始日期 ${day.choice}"))
    }

    fun chooseScheduleDate(trip: String, day: TripDay) {
        nodes.scrollTo("找到指定安排日期", NodeSelector(text = day.choice), horizontalScroll)
        nodes.click("选择安排开始日期", NodeSelector(text = day.choice, checked = false))
        nodes.checked("核对安排日期已选中", day.choice, expected = true)
        awaitEditorTripDate(trip, day)
    }

    fun awaitSegmentValues(segment: TripSegment) {
        nodes.awaitVisible("核对该段开始时间", NodeSelector(text = "开始时间 ${segment.start}"))
        nodes.awaitVisible("核对该段结束时间", NodeSelector(text = "结束时间 ${segment.end}"))
        nodes.awaitVisible("核对该段同日结束", NodeSelector(text = "结束日期 ${segment.day.iso}"))
    }

    fun fillTime(kind: String, clock: String) {
        val control = NodeSelector(labelPattern = Regex("^${kind}时间 (?:待填写|[0-9]{2}:[0-9]{2})$"))
        val dialog = NodeSelector(text = "输入${kind}时间（24 小时制）")
        nodes.click("打开${kind}时间输入框", control)
        nodes.awaitVisible("识别${kind}时间对话框", dialog)
        nodes.awaitAbsent("核对时分对话框隔离安排面板", control)
        setField("填写${kind}小时", "小时（00–23）", clock.substringBefore(':'))
        setField("填写${kind}分钟", "分钟（00–59）", clock.substringAfter(':'))
        nodes.click("确认${kind}时间", NodeSelector(text = "确定"))
        nodes.awaitVisible("核对安排面板回填${kind}时间", NodeSelector(text = "${kind}时间 $clock"))
    }

    fun saveSegment() {
        val save = NodeSelector(text = "保存安排")
        nodes.scrollTo("找到安排保存按钮", save, verticalScroll)
        nodes.click("提交安排一次", save)
        nodes.awaitVisible("核对保存后返回行程时间轴", NodeSelector(text = "在地图上显示"))
    }

    fun setField(step: String, label: String, value: String) {
        nodes.setTextForLabel(step, label, value)
        nodes.awaitTextForLabel("${step}后核对实际输入", label, value)
    }
}
