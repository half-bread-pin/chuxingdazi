package com.visualzyzy.chuxingdazi.ui.navi

import androidx.compose.material3.TextButton
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.window.Dialog
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.visualzyzy.chuxingdazi.R
import com.visualzyzy.chuxingdazi.data.navi.BreakChoice
import com.visualzyzy.chuxingdazi.data.navi.BreakUi
import com.visualzyzy.chuxingdazi.data.navi.BusLegPhase
import com.visualzyzy.chuxingdazi.data.navi.OvershotChoice
import com.visualzyzy.chuxingdazi.data.navi.RidingUi
import com.visualzyzy.chuxingdazi.data.navi.ServiceNotice
import com.visualzyzy.chuxingdazi.data.tencent.RouteStepInfo
import com.visualzyzy.chuxingdazi.data.tencent.RouteStepKind
import com.visualzyzy.chuxingdazi.ui.route.distanceText
import com.visualzyzy.chuxingdazi.ui.route.durationText

/**
 * S31 乘车卡组件集（2026-11-26 应用内公交导航，方案 §3.2/§3.3c/§3.4）：
 * 等车卡（等车期）→ 乘车极简条（乘车期）两形态 + 站序弹窗/行程分段弹窗（临时层），
 * 附断链选择卡/坐过站卡/提前下车轻确认框/到达卡/段进度条。
 * 全视觉无 TTS（用户令）；深色卡片浮于引擎地图上（与 NavGuide 等待层同族配色）。
 */
private val CARD_BG = Color(0xF21B1F27)
private val CARD_FG = Color.White
private val CARD_SUB = Color(0xFFA6AFBC)
private val ACCENT = Color(0xFF37B3CE)
private val BANNER_YELLOW = Color(0xCCF0A624)
private val BANNER_RED = Color(0xCCE5484D)
private val BTN_BG = Color(0xFF147D78)

/** 等车卡（形态 1，等车期，~140dp）：坐哪路/朝哪方向 + 运营状态徽标 + 上车站与站数。 */
@Composable
fun BusWaitingCard(
    riding: RidingUi,
    notice: ServiceNotice? = null,
    onServiceReplan: () -> Unit = {},
    onServiceDismiss: () -> Unit = {},
) {
    BusCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(text = "🚌", fontSize = 17.sp)
            Spacer(modifier = Modifier.width(7.dp))
            Text(
                text = "${riding.lineTitle}" + riding.direction.takeIf { it.isNotBlank() }
                    ?.let { " · 开往 $it" }.orEmpty(),
                fontSize = 14.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = CARD_FG,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }
        RunningStatusBadge(riding.runningStatus)
        notice?.let {
            Spacer(modifier = Modifier.height(6.dp))
            ServiceNoticeBlock(it, onReplan = onServiceReplan, onDismiss = onServiceDismiss)
        }
        Spacer(modifier = Modifier.height(7.dp))
        val rideCount = waitingRideCount(riding)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .background(ACCENT, CircleShape),
            )
            Spacer(modifier = Modifier.width(7.dp))
            Text(
                text = "${riding.boardName.ifEmpty { "上车站" }} 上车 · 坐 $rideCount 站 · ${riding.alightName} 下车",
                fontSize = 12.5.sp,
                color = CARD_FG,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = "上车后自动追踪经停站",
            fontSize = 10.5.sp,
            color = CARD_SUB,
        )
    }
}

/** 等车卡「坐 N 站」的站数（纯函数）：地铁用真实乘坐站数，公交用总站数。 */
internal fun waitingRideCount(riding: RidingUi): Int = riding.rideCount ?: riding.totalCount

/** 运营状态徽标（300 正常/301 可能错过末班车/302 首班未发/303 停运；null=隐藏）。 */
@Composable
private fun RunningStatusBadge(status: Int?) {
    when (status) {
        300 -> BadgeRow("● 正常", Color(0xFF4CC38A))
        301 -> BadgeRow("⚠ 可能错过末班车", Color(0xFFF0A624))
        302 -> BadgeRow("首班未发", Color(0xFF8A93A3))
        303 -> BadgeRow("停运", Color(0xFFE5484D))
        else -> Unit
    }
}

@Composable
private fun BadgeRow(text: String, color: Color) {
    Spacer(modifier = Modifier.height(5.dp))
    Text(text = text, fontSize = 11.5.sp, color = color, fontWeight = FontWeight.Medium)
}

/** 乘车极简条（形态 2，乘车期，两行+按钮 ≈100dp，地图优先——用户令）：
 *  到站横幅（默认隐藏）+ 摘要行（只读）+ 并列「我已到站」主按钮与「线路详情」次按钮（点 → 站序弹窗）；
 *  [switching]=段切换中（审计 ⚠️5）——主按钮换「正在切换…」不可点，防重复触发。 */
@Composable
fun BusRideBar(
    riding: RidingUi,
    switching: Boolean,
    onAlight: () -> Unit,
    onOpenStations: () -> Unit,
) {
    BusCard {
        if (riding.bannerText != null && riding.bannerLevel > 0) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        if (riding.bannerLevel >= 2) BANNER_RED else BANNER_YELLOW,
                        RoundedCornerShape(9.dp),
                    )
                    .padding(horizontal = 10.dp, vertical = 6.dp),
            ) {
                Text(
                    text = riding.bannerText,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (riding.bannerLevel >= 2) Color.White else Color(0xFF2B2000),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(modifier = Modifier.height(7.dp))
        }
        // 摘要行只读：下划线取消，字号加大到与下方按钮行等大平等；弹窗入口改为「线路详情」按钮
        Text(
            text = buildString {
                append("${riding.lineTitle} ")
                if (riding.passedCount > 0) append("已过${riding.passedCount}站·")
                riding.nextStation?.let { append("下一站 $it·") }
                append("还剩${riding.remainingCount}站")
                append(" · ${riding.alightName} ↓下车")
            },
            fontSize = 14.sp,
            lineHeight = 18.sp,
            fontWeight = FontWeight.Medium,
            color = CARD_FG,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 2.dp),
        )
        Spacer(modifier = Modifier.height(7.dp))
        AlightActionRow(switching = switching, onAlight = onAlight, onOpenStations = onOpenStations)
    }
}

/** 「我已到站」主按钮 +「线路详情」次按钮（等车/乘车/地铁静态卡共用；切换中仅主按钮禁用）。 */
@Composable
private fun AlightActionRow(switching: Boolean, onAlight: () -> Unit, onOpenStations: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .weight(2f)
                .heightIn(min = 48.dp)
                .background(
                    if (switching) Color(0x1FFFFFFF) else BTN_BG,
                    RoundedCornerShape(11.dp),
                )
                .clickable(enabled = !switching, role = Role.Button, onClick = onAlight),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = if (switching) "正在切换…" else "我已到站",
                color = if (switching) CARD_SUB else Color.White,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
        Box(
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 48.dp)
                .background(Color(0x2EFFFFFF), RoundedCornerShape(9.dp))
                .clickable(role = Role.Button, onClick = onOpenStations),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = "线路详情",
                color = CARD_FG,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
            )
        }
    }
}

/**
 * 地铁静态卡摘要行（纯函数，可单测）：
 * `地铁5号线 开往 X · 成林道 G口 上车 坐4站 · 金钟河大街 F口 ↓下车`。
 * 缺方向省略「开往 X」；缺站数省略「坐N站」；站内换乘替换出入口文案。
 */
internal fun subwaySummaryText(
    lineTitle: String,
    direction: String?,
    boardName: String,
    boardExit: String?,
    boardInStation: Boolean,
    rideCount: Int?,
    alightName: String,
    alightExit: String?,
    alightInStation: Boolean,
): String {
    val lineDir = lineTitle + direction?.takeIf { it.isNotBlank() }?.let { " 开往 $it" }.orEmpty()
    val boardSeg = boardName + when {
        boardInStation -> " 站内换乘上车"
        !boardExit.isNullOrBlank() -> " $boardExit 上车"
        else -> " 上车"
    }
    val alightSeg = alightName + when {
        !alightExit.isNullOrBlank() -> " $alightExit"
        alightInStation -> " 站内换乘"
        else -> ""
    } + if (alightInStation) "↓下车" else " ↓下车"
    val rideSeg = rideCount?.let { " 坐${it}站" }.orEmpty()
    return "$lineDir · $boardSeg$rideSeg · $alightSeg"
}

/** 摘要行富文本：出入口名加粗（纯展示，文本本体由 [subwaySummaryText] 生成）。 */
private fun subwaySummaryAnnotated(riding: RidingUi): AnnotatedString {
    val text = subwaySummaryText(
        lineTitle = riding.lineTitle,
        direction = riding.direction,
        boardName = riding.boardName.ifEmpty { "上车站" },
        boardExit = riding.boardExit,
        boardInStation = riding.boardInStation,
        rideCount = riding.rideCount,
        alightName = riding.alightName,
        alightExit = riding.alightExit,
        alightInStation = riding.alightInStation,
    )
    val tags = listOfNotNull(riding.boardExit, riding.alightExit)
        .filter { it.isNotBlank() }
        .sortedByDescending { it.length }
    if (tags.isEmpty()) return AnnotatedString(text)
    return buildAnnotatedString {
        var i = 0
        while (i < text.length) {
            val hit = tags.firstOrNull { text.startsWith(it, i) }
            if (hit != null) {
                withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(hit) }
                i += hit.length
            } else {
                append(text[i])
                i++
            }
        }
    }
}

/**
 * 地铁静态卡（单一形态）：常驻提示行 + 静态摘要（线路/方向/上下车口/站数）+ 运营状态徽标
 * + 停运检查提示 + 「我已到站」/「线路详情」。无动态站序、无横幅、不震动。
 */
@Composable
fun SubwayCard(
    riding: RidingUi,
    switching: Boolean,
    notice: ServiceNotice?,
    onAlight: () -> Unit,
    onOpenStations: () -> Unit,
    onServiceReplan: () -> Unit,
    onServiceDismiss: () -> Unit,
) {
    BusCard {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color(0x1FFFFFFF), RoundedCornerShape(9.dp))
                .padding(horizontal = 10.dp, vertical = 6.dp),
        ) {
            Text(
                text = "乘坐地铁期间定位信息不可靠，需手动选择已到站",
                fontSize = 12.sp,
                color = CARD_SUB,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(modifier = Modifier.height(7.dp))
        Text(
            text = subwaySummaryAnnotated(riding),
            fontSize = 14.sp,
            lineHeight = 19.sp,
            fontWeight = FontWeight.Medium,
            color = CARD_FG,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        // 运营状态徽标：正常（300）不显示，只提示异常态
        riding.runningStatus?.takeIf { it != 300 }?.let { RunningStatusBadge(it) }
        notice?.let {
            Spacer(modifier = Modifier.height(6.dp))
            ServiceNoticeBlock(it, onReplan = onServiceReplan, onDismiss = onServiceDismiss)
        }
        Spacer(modifier = Modifier.height(7.dp))
        AlightActionRow(switching = switching, onAlight = onAlight, onOpenStations = onOpenStations)
    }
}

/** 停运检查提示块（只提醒不改方案；两个小按钮「重新规划」/「继续原方案」）。 */
@Composable
private fun ServiceNoticeBlock(notice: ServiceNotice, onReplan: () -> Unit, onDismiss: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color(0x26F0A624), RoundedCornerShape(10.dp))
            .padding(horizontal = 10.dp, vertical = 9.dp),
    ) {
        Text(
            text = notice.reason,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.Medium,
            color = Color(0xFFF0C064),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        notice.detail?.takeIf { it.isNotBlank() }?.let {
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = it,
                fontSize = 10.5.sp,
                color = CARD_SUB,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(modifier = Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            NoticeButton("重新规划", Modifier.weight(1f), onReplan)
            NoticeButton("继续原方案", Modifier.weight(1f), onDismiss)
        }
    }
}

@Composable
private fun NoticeButton(text: String, modifier: Modifier, onClick: () -> Unit) {
    Box(
        modifier = modifier
            .heightIn(min = 48.dp)
            .background(Color(0x2EFFFFFF), RoundedCornerShape(9.dp))
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(text = text, fontSize = 12.sp, fontWeight = FontWeight.Medium, color = CARD_FG)
    }
}

/** 站序弹窗（点「线路详情」按钮弹出；全屏 scrim + 居中卡片；BACK/点外部关闭，不占地图常驻空间）。 */
@Composable
fun StationListDialog(
    riding: RidingUi,
    onDismiss: () -> Unit,
) {
    Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier.fillMaxWidth().heightIn(max = 520.dp)
                .background(CARD_BG, RoundedCornerShape(16.dp))
                .semantics { paneTitle = "线路详情" }
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.End)) {
                Text("关闭线路详情", color = CARD_FG)
            }
            Text(
                text = "${riding.lineTitle} · ${riding.boardName.ifEmpty { "上车站" }} → ${riding.alightName}",
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = CARD_FG,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(modifier = Modifier.height(10.dp))
            if (riding.kind == RouteStepKind.SUBWAY) {
                SubwayStationRows(riding)
            } else if (riding.stationNames.isEmpty()) {
                Text(text = "暂无经停站数据", fontSize = 12.sp, color = CARD_SUB)
            } else {
                Column(
                    modifier = Modifier
                        .heightIn(max = 320.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    riding.stationNames.forEachIndexed { i, name ->
                        val passed = i < riding.passedCount
                        val isNext = i == riding.passedCount
                        val isAlight = i == riding.stationNames.lastIndex
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = when {
                                    isNext -> "▶"
                                    passed -> "✦"
                                    isAlight -> "★"
                                    else -> "·"
                                },
                                fontSize = 12.sp,
                                color = when {
                                    isNext -> ACCENT
                                    passed -> Color(0xFF6B7482)
                                    isAlight -> Color(0xFFF0A624)
                                    else -> CARD_SUB
                                },
                                modifier = Modifier.width(20.dp).clearAndSetSemantics {
                                    when {
                                        isNext -> contentDescription = "下一站"
                                        passed -> contentDescription = "已过站"
                                    }
                                },
                            )
                            Text(
                                text = name + if (isAlight) " ↓下车" else "",
                                fontSize = 13.sp,
                                fontWeight = when {
                                    isNext || isAlight -> FontWeight.SemiBold
                                    else -> FontWeight.Normal
                                },
                                color = when {
                                    isNext -> ACCENT
                                    passed -> Color(0xFF6B7482)
                                    isAlight -> Color(0xFFF0C064)
                                    else -> CARD_FG
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            if (isNext) {
                                Text(text = "下一站", fontSize = 10.sp, color = ACCENT)
                            } else if (passed) {
                                Text(text = "已过站", fontSize = 10.sp, color = Color(0xFF6B7482))
                            }
                        }
                        Spacer(modifier = Modifier.height(9.dp))
                    }
                }
            }
        }
    }
}

/** 地铁静态站序行（[buildSubwayStationRows] 产物；纯数据可单测）。 */
internal data class StationRowUi(
    val name: String,
    val sideTag: String?,   // 起点站 / 终点站
    val exitTag: String?,   // G口进站 / F口出站 / 站内换乘
    val isAlight: Boolean,
)

/**
 * 地铁静态站序（纯函数）：起点站、中间站、终点站三段式；下车站名后缀「↓下车」。
 * [stationNames] 为服务端乘坐区间站序（上车后第一站起、下车站止），末项即下车站，
 * 中间行取除末项外的站名；为空时只有起、终两行。右侧不出现「已过站 / 下一站」。
 */
internal fun buildSubwayStationRows(
    boardName: String,
    boardExit: String?,
    boardInStation: Boolean,
    stationNames: List<String>,
    alightName: String,
    alightExit: String?,
    alightInStation: Boolean,
): List<StationRowUi> {
    val rows = ArrayList<StationRowUi>()
    rows.add(
        StationRowUi(
            name = boardName,
            sideTag = "起点站",
            exitTag = when {
                !boardExit.isNullOrBlank() -> "${boardExit}进站"
                boardInStation -> "站内换乘"
                else -> null
            },
            isAlight = false,
        ),
    )
    stationNames.dropLast(1).forEach { name ->
        rows.add(StationRowUi(name = name, sideTag = null, exitTag = null, isAlight = false))
    }
    rows.add(
        StationRowUi(
            name = "$alightName↓下车",
            sideTag = "终点站",
            exitTag = when {
                !alightExit.isNullOrBlank() -> "${alightExit}出站"
                alightInStation -> "站内换乘"
                else -> null
            },
            isAlight = true,
        ),
    )
    return rows
}

/** 地铁站序弹窗正文：静态三段式列表（无「已过站 / 下一站」动态态）。 */
@Composable
private fun SubwayStationRows(riding: RidingUi) {
    val rows = buildSubwayStationRows(
        boardName = riding.boardName.ifEmpty { "上车站" },
        boardExit = riding.boardExit,
        boardInStation = riding.boardInStation,
        stationNames = riding.stationNames,
        alightName = riding.alightName,
        alightExit = riding.alightExit,
        alightInStation = riding.alightInStation,
    )
    Column(
        modifier = Modifier
            .heightIn(max = 320.dp)
            .verticalScroll(rememberScrollState()),
    ) {
        rows.forEach { row ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = if (row.sideTag != null) "●" else "·",
                    fontSize = 12.sp,
                    color = when {
                        row.isAlight -> Color(0xFFF0A624)
                        row.sideTag != null -> ACCENT
                        else -> CARD_SUB
                    },
                    modifier = Modifier.width(20.dp),
                )
                Text(
                    text = row.name,
                    fontSize = 13.sp,
                    fontWeight = if (row.sideTag != null) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (row.isAlight) Color(0xFFF0C064) else CARD_FG,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                row.exitTag?.let {
                    Text(text = it, fontSize = 10.sp, color = ACCENT)
                    Spacer(modifier = Modifier.width(8.dp))
                }
                row.sideTag?.let {
                    Text(text = it, fontSize = 10.sp, color = CARD_SUB)
                }
            }
            Spacer(modifier = Modifier.height(9.dp))
        }
    }
}

/** 行程分段弹窗单行的三态。 */
enum class TripSegmentStatus { DONE, CURRENT, TODO }

/** 行程分段弹窗单行快照（[buildTripSegmentRows] 产物；纯数据可单测）。 */
data class TripSegmentRow(
    val index: Int,             // 段序号（0 基，与进度条胶囊同序）
    val status: TripSegmentStatus,
    val title: String,          // 主行：线路名（合并候选「A/B」）/ 步行 / 骑行 / 驾车
    val subtitle: String?,      // 副行：上车站 → 下车站 · 坐 N 站 · 时长 / 距离 · 时长
)

/**
 * 行程分段弹窗行构建（纯函数，可单测）：三态按 [currentIndex] 切——之前的段=已走完、
 * 当前行=当前段、之后的段=未走；越界 [currentIndex] 收敛到末段（段切换瞬间不闪越界态）。
 * 空步骤返回空行（弹窗入口已挡空段，双保险）。
 */
fun buildTripSegmentRows(steps: List<RouteStepInfo>, currentIndex: Int): List<TripSegmentRow> {
    if (steps.isEmpty()) return emptyList()
    val idx = currentIndex.coerceIn(0, steps.lastIndex)
    return steps.mapIndexed { i, step ->
        val status = when {
            i < idx -> TripSegmentStatus.DONE
            i == idx -> TripSegmentStatus.CURRENT
            else -> TripSegmentStatus.TODO
        }
        val kindLabel = when (step.kind) {
            RouteStepKind.WALK -> "步行"
            RouteStepKind.DRIVE -> "驾车"
            RouteStepKind.BIKE -> "骑行"
            RouteStepKind.BUS -> "公交"
            RouteStepKind.SUBWAY -> "地铁"
        }
        when (step.kind) {
            RouteStepKind.BUS, RouteStepKind.SUBWAY -> {
                val parts = ArrayList<String>()
                val board = step.boardName?.takeIf { it.isNotBlank() }
                val alight = step.alightName?.takeIf { it.isNotBlank() }
                if (board != null || alight != null) {
                    // 地铁出入口/站内换乘随上下车站显示（无出入口的公交段文字保持原样）
                    val prevSubway = i > 0 && steps[i - 1].kind == RouteStepKind.SUBWAY
                    val nextSubway = i < steps.lastIndex && steps[i + 1].kind == RouteStepKind.SUBWAY
                    val boardInStation = step.kind == RouteStepKind.SUBWAY &&
                        step.boardExit == null && prevSubway
                    val alightInStation = step.kind == RouteStepKind.SUBWAY &&
                        step.alightExit == null && nextSubway
                    val boardText = (board ?: "上车点") + when {
                        !step.boardExit.isNullOrBlank() -> step.boardExit
                        boardInStation -> "（站内换乘）"
                        else -> ""
                    }
                    val alightText = (alight ?: "下车点") + when {
                        !step.alightExit.isNullOrBlank() -> step.alightExit
                        alightInStation -> "（站内换乘）"
                        else -> ""
                    }
                    parts.add("$boardText → $alightText")
                }
                if ((step.stationCount ?: 0) > 0) parts.add("坐 ${step.stationCount} 站")
                parts.add(durationText(step.durationSec))
                TripSegmentRow(
                    index = i,
                    status = status,
                    title = step.displayLineTitle.ifBlank { kindLabel },
                    subtitle = parts.joinToString(" · "),
                )
            }
            else -> {
                val parts = ArrayList<String>()
                if (step.degraded) parts.add("无公交 · 步行替代")
                parts.add(distanceText(step.distanceM))
                parts.add(durationText(step.durationSec))
                TripSegmentRow(
                    index = i,
                    status = status,
                    title = kindLabel,
                    subtitle = parts.joinToString(" · "),
                )
            }
        }
    }
}

/** 行程分段弹窗（点段进度条整条弹出；全屏 scrim + 居中卡片；BACK/点外部关闭，口径同站序弹窗）。
 *  行数据随 [currentIndex] 实时刷新：弹窗开着切段也能看到进度推进。 */
@Composable
fun TripSegmentsDialog(
    steps: List<RouteStepInfo>,
    currentIndex: Int,
    onDismiss: () -> Unit,
) {
    val rows = remember(steps, currentIndex) { buildTripSegmentRows(steps, currentIndex) }
    Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier.fillMaxWidth().heightIn(max = 520.dp)
                .background(CARD_BG, RoundedCornerShape(16.dp))
                .semantics { paneTitle = "行程分段" }
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.End)) {
                Text("关闭行程分段", color = CARD_FG)
            }
            val doneCount = rows.count { it.status == TripSegmentStatus.DONE }
            val remainingCount = rows.count { it.status == TripSegmentStatus.TODO }
            Text(
                text = "全程 ${rows.size} 段 · 已走完 $doneCount 段 · 还剩 $remainingCount 段",
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = CARD_FG,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(modifier = Modifier.height(10.dp))
            Column(
                modifier = Modifier
                    .heightIn(max = 320.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                rows.forEach { row ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = when (row.status) {
                                TripSegmentStatus.CURRENT -> "▶"
                                TripSegmentStatus.DONE -> "✦"
                                TripSegmentStatus.TODO -> "·"
                            },
                            fontSize = 12.sp,
                            color = when (row.status) {
                                TripSegmentStatus.CURRENT -> ACCENT
                                TripSegmentStatus.DONE -> Color(0xFF6B7482)
                                TripSegmentStatus.TODO -> CARD_SUB
                            },
                            modifier = Modifier.width(20.dp).clearAndSetSemantics {
                                contentDescription = when (row.status) {
                                    TripSegmentStatus.CURRENT -> "当前段"
                                    TripSegmentStatus.DONE -> "已走完"
                                    TripSegmentStatus.TODO -> "未开始"
                                }
                            },
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = row.title,
                                fontSize = 13.sp,
                                fontWeight = when (row.status) {
                                    TripSegmentStatus.CURRENT -> FontWeight.SemiBold
                                    else -> FontWeight.Normal
                                },
                                color = when (row.status) {
                                    TripSegmentStatus.CURRENT -> ACCENT
                                    TripSegmentStatus.DONE -> Color(0xFF6B7482)
                                    TripSegmentStatus.TODO -> CARD_FG
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            row.subtitle?.let { sub ->
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = sub,
                                    fontSize = 11.sp,
                                    lineHeight = 14.sp,
                                    color = CARD_SUB,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        Text(
                            text = when (row.status) {
                                TripSegmentStatus.CURRENT -> "当前段"
                                TripSegmentStatus.DONE -> "已走完"
                                TripSegmentStatus.TODO -> "未走"
                            },
                            fontSize = 10.sp,
                            color = when (row.status) {
                                TripSegmentStatus.CURRENT -> ACCENT
                                TripSegmentStatus.DONE -> Color(0xFF6B7482)
                                TripSegmentStatus.TODO -> CARD_SUB
                            },
                        )
                    }
                    Spacer(modifier = Modifier.height(9.dp))
                }
            }
        }
    }
}

/** 断链选择卡（§3.4 场景 A 导航版 + 引擎启动失败重试形态）。 */
@Composable
fun BreakChoiceCard(breakInfo: BreakUi, onChoice: (BreakChoice) -> Unit) {
    BusCard {
        Text(
            text = if (breakInfo.retryWalk) "步行引导启动失败" else "${breakInfo.fromName} 后无公交",
            fontSize = 14.5.sp,
            fontWeight = FontWeight.SemiBold,
            color = CARD_FG,
        )
        if (!breakInfo.retryWalk) {
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "前往「${breakInfo.toName}」该时段无可乘线路",
                fontSize = 12.sp,
                color = CARD_SUB,
            )
        }
        breakInfo.reason?.takeIf { it.isNotBlank() }?.let {
            Spacer(modifier = Modifier.height(3.dp))
            Text(text = it, fontSize = 11.sp, color = CARD_SUB, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Spacer(modifier = Modifier.height(10.dp))
        if (breakInfo.retryWalk) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CardButton(text = "重试", fill = true, modifier = Modifier.weight(1f)) { onChoice(BreakChoice.RETRY) }
                CardButton(text = "结束导航", modifier = Modifier.weight(1f)) { onChoice(BreakChoice.EXIT) }
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (breakInfo.canWaitFirstBus) {
                    CardButton(text = "等首班（明日 05:00 重算）", fill = true) { onChoice(BreakChoice.WAIT_FIRST_BUS) }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CardButton(text = "换步行前往", fill = true, modifier = Modifier.weight(1f)) { onChoice(BreakChoice.WALK) }
                    CardButton(text = "换骑行前往", modifier = Modifier.weight(1f)) { onChoice(BreakChoice.BIKE) }
                }
                CardButton(text = "结束导航") { onChoice(BreakChoice.EXIT) }
            }
        }
    }
}

/** 坐过站卡（§3.3c，切段后回环检测触发）。 */
@Composable
fun OvershotCard(
    fromStation: String,
    hasNextAfterAlight: Boolean,
    onChoice: (OvershotChoice) -> Unit,
) {
    BusCard {
        Text(
            text = "您可能已坐过 $fromStation 站",
            fontSize = 14.5.sp,
            fontWeight = FontWeight.SemiBold,
            color = CARD_FG,
        )
        Spacer(modifier = Modifier.height(10.dp))
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (hasNextAfterAlight) {
                CardButton(text = "在下一站下车", fill = true) { onChoice(OvershotChoice.NEXT_STATION) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CardButton(text = "我已下车", fill = true, modifier = Modifier.weight(1f)) { onChoice(OvershotChoice.ALREADY_OFF) }
                CardButton(text = "结束导航", modifier = Modifier.weight(1f)) { onChoice(OvershotChoice.EXIT) }
            }
        }
    }
}

/** §3.3b 提前下车轻确认框（>300m 误触保护；文案短句——「提示一律简短」令）。 */
@Composable
fun EarlyAlightConfirmDialog(
    remainingCount: Int,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text("还没到下车站", fontSize = 15.sp, fontWeight = FontWeight.SemiBold) },
        text = { Text("还剩 $remainingCount 站。确定在此站下车？", fontSize = 13.sp) },
        confirmButton = {
            Text(
                text = "在此下车",
                color = ACCENT,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .clickable(role = Role.Button, onClick = onConfirm)
                    .padding(horizontal = 12.dp, vertical = 15.dp),
            )
        },
        dismissButton = {
            Text(
                text = "继续追踪",
                color = Color(0xFF8A93A3),
                modifier = Modifier
                    .clickable(role = Role.Button, onClick = onCancel)
                    .padding(horizontal = 12.dp, vertical = 15.dp),
            )
        },
    )
}

/** 到达收口卡（1.5s 自动退出，对齐 S12 口径）。 */
@Composable
fun ArrivedCard(destinationName: String) {
    Box(
        modifier = Modifier
            .background(CARD_BG, RoundedCornerShape(16.dp))
            .padding(horizontal = 26.dp, vertical = 18.dp),
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(text = "✓", fontSize = 22.sp, color = Color(0xFF4CC38A), fontWeight = FontWeight.Bold)
            Spacer(modifier = Modifier.height(6.dp))
            Text(text = "已到达 $destinationName", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = CARD_FG)
        }
    }
}

/** 长时间无定位提示卡（2026-12-02）：定位回调持续为空 ≥5s 时显示；仅文字指引、不阻塞地图操作，
 *  有效定位到达后由 Activity 的 locationLost 状态自动撤下（非阻塞居中卡，同 ArrivedCard 写法）。 */
@Composable
fun LocationLostCard() {
    Box(
        modifier = Modifier
            .widthIn(max = 320.dp)
            .background(CARD_BG, RoundedCornerShape(16.dp))
            .padding(horizontal = 22.dp, vertical = 18.dp),
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = "长时间未获取到定位",
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
                color = Color(0xFFF0A624),
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "请确认手机定位已开启，并到室外或窗边再试。\n定位恢复后此提示会自动消失。",
                fontSize = 13.sp,
                lineHeight = 20.sp,
                color = CARD_SUB,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/** 丢段窗口决策结果：连续窗口 start..end（含两端）；shrinkCapPx 非空 = 当前段文本帽需极限收缩。 */
data class PillWindowDecision(val start: Int, val end: Int, val shrinkCapPx: Float?)

/**
 * 行分配（纯函数，可单测）：贪心按序填行，返回各行胶囊下标。
 * 行内相邻胶囊间的 › 成本 = [separatorWidth]（两侧 5dp gap + › 实测宽）；
 * 行间断裂处的 › 不渲染（› 恒在同行相邻胶囊之间，不落行首/行尾）。
 * [leadWidth]/[trailWidth] = 窗口边界 › 的成本（› 实测宽 + 单侧 5dp gap；0 = 该侧无边界），
 * 与首/末胶囊绑定：放不进同一空行即整体无解。
 * 超出 [maxRows] 行、或某颗胶囊（含绑定边界 ›）放不进空行 → null。宽度单位 px，与 dp 解耦。
 */
fun assignPillRows(
    pillWidths: List<Float>,
    maxWidth: Float,
    separatorWidth: Float,
    maxRows: Int,
    leadWidth: Float = 0f,
    trailWidth: Float = 0f,
): List<List<Int>>? {
    if (pillWidths.isEmpty() || maxWidth <= 0f) return null
    val rows = ArrayList<List<Int>>()
    var cur = ArrayList<Int>()
    var curWidth = 0f
    val last = pillWidths.lastIndex
    for (k in pillWidths.indices) {
        val endCost = if (k == last) trailWidth else 0f
        var startCost = if (cur.isEmpty()) (if (k == 0) leadWidth else 0f) else separatorWidth
        if (cur.isNotEmpty() && curWidth + startCost + pillWidths[k] + endCost > maxWidth) {
            rows.add(cur)
            cur = ArrayList()
            curWidth = 0f
            startCost = 0f // 换行重起：行首不摆 ›（边界 › 只跟随第 0 颗）
        }
        if (startCost + pillWidths[k] + endCost > maxWidth) return null
        cur.add(k)
        curWidth += startCost + pillWidths[k] + endCost
    }
    rows.add(cur)
    return if (rows.size <= maxRows) rows else null
}

/**
 * 丢段窗口决策（纯函数，可单测）：全量单行 → 全量摆放；否则丢段收缩——
 * 先丢当前段左侧（已走段信息价值最低，从最老/最左开始），左侧丢光仍装不进单行再丢右侧
 * （从最远/最右，保住即将换乘的下一段），每丢一颗重跑行分配，收进单行即停；
 * 当前段恒在窗内、窗口连续。窗口外侧仍有段时该侧边界加一个 ›（成本 [edgeArrowWidth]）提示存量。
 * 仅剩当前段（含绑定边界 ›）仍放不下 → 极限收缩帽 = 可用宽 − 边界 › 成本 − 胶囊水平内边距
 * （「当前段不压缩」的唯一例外，帽内文本 ellipsis 截断）。
 */
fun decidePillWindow(
    pillWidths: List<Float>,
    currentIndex: Int,
    availWidth: Float,
    separatorWidth: Float,
    edgeArrowWidth: Float,
    pillHorizontalPadding: Float,
): PillWindowDecision {
    if (pillWidths.isEmpty() || availWidth <= 0f) {
        val safe = currentIndex.coerceIn(0, (pillWidths.size - 1).coerceAtLeast(0))
        return PillWindowDecision(safe, safe, null)
    }
    val idx = currentIndex.coerceIn(0, pillWidths.lastIndex)
    val last = pillWidths.lastIndex
    if (assignPillRows(pillWidths, availWidth, separatorWidth, 1) != null) {
        return PillWindowDecision(0, last, null)
    }
    var start = 0
    var end = last
    while (true) {
        val lead = if (start > 0) edgeArrowWidth else 0f
        val trail = if (end < last) edgeArrowWidth else 0f
        if (assignPillRows(pillWidths.subList(start, end + 1), availWidth, separatorWidth, 1, lead, trail) != null) {
            return PillWindowDecision(start, end, null)
        }
        if (start < idx) {
            start++
        } else if (end > idx) {
            end--
        } else {
            return PillWindowDecision(idx, idx, (availWidth - lead - trail - pillHorizontalPadding).coerceAtLeast(0f))
        }
    }
}

/** 段进度条：SubcomposeLayout 两阶段真实测量——第一趟以无限宽约束实测每颗胶囊与 › 分隔符真实宽，
 *  按 constraints.maxWidth（真实可用宽，不按屏宽减常数估算）决策「全量单行」或「丢段窗口」，
 *  第二趟按行手摆（› 只在同行相邻胶囊之间，行间断裂处不摆 → 不落行首/行尾）。
 *  恒单行：放不下靠丢段收缩（先丢已走段），不做两行全显；
 *  无写死高度帽，行高由测量自控；丢段窗口保证当前段胶囊恒可见。 */
@Composable
fun SegmentProgressPills(
    steps: List<RouteStepInfo>,
    currentIndex: Int,
    modifier: Modifier = Modifier,
) {
    if (steps.isEmpty()) return
    val idx = currentIndex.coerceIn(0, steps.lastIndex)
    SubcomposeLayout(modifier = modifier) { constraints ->
        val gapPx = 5.dp.roundToPx()
        val rowGapPx = 4.dp.roundToPx()
        val pillHPadPx = (8.dp.roundToPx() * 2).toFloat()
        val loose = Constraints()

        // —— 测量阶段：全量候选胶囊（文本帽 220dp：合并候选线名完整可读）+ 足量 › 分隔符 ——
        val measured = subcompose("pillMeasure") {
            steps.forEachIndexed { i, step ->
                ProgressPill(step, isCurrent = i == idx, isDone = i < idx, textCap = 220.dp)
            }
            repeat(steps.size + 1) {
                Text(
                    text = "›", // 行进方向=右
                    fontSize = 14.sp,
                    color = CARD_SUB,
                )
            }
        }.map { it.measure(loose) }
        val pillPlaceables = measured.take(steps.size)
        val arrows = measured.drop(steps.size)
        val arrow = arrows.first()
        val sepCost = (gapPx * 2 + arrow.width).toFloat()
        val edgeCost = (arrow.width + gapPx).toFloat()

        val decision = decidePillWindow(
            pillWidths = pillPlaceables.map { it.width.toFloat() },
            currentIndex = idx,
            availWidth = constraints.maxWidth.toFloat(),
            separatorWidth = sepCost,
            edgeArrowWidth = edgeCost,
            pillHorizontalPadding = pillHPadPx,
        )
        val winStart = decision.start
        val winEnd = decision.end
        val leadEdge = winStart > 0
        val trailEdge = winEnd < steps.lastIndex

        if (decision.shrinkCapPx != null) {
            // —— 极限收缩：窗口只剩当前段（含边界 ›）仍放不下 → 文本帽收缩为剩余可用宽，单行原子摆放 ——
            val shrunk = subcompose("pillShrunk") {
                ProgressPill(steps[idx], isCurrent = true, isDone = false, textCap = decision.shrinkCapPx.toDp())
            }.map { it.measure(loose) }.first()
            val rowH = shrunk.height
            var contentRight = 0
            if (leadEdge) contentRight += arrow.width + gapPx
            contentRight += shrunk.width
            if (trailEdge) contentRight += gapPx + arrow.width
            layout(contentRight.coerceIn(constraints.minWidth, constraints.maxWidth), rowH) {
                var x = 0
                if (leadEdge) {
                    arrows[0].placeRelative(x, (rowH - arrows[0].height) / 2)
                    x += arrow.width + gapPx
                }
                shrunk.placeRelative(x, 0)
                x += shrunk.width
                if (trailEdge) {
                    x += gapPx
                    arrows[1].placeRelative(x, (rowH - arrows[1].height) / 2)
                }
            }
        } else {
            // —— 摆放阶段：决策层已用同输入跑通行分配，此处重跑取行内容直接摆放（恒单行口径） ——
            val rows = assignPillRows(
                pillWidths = pillPlaceables.map { it.width.toFloat() }.subList(winStart, winEnd + 1),
                maxWidth = constraints.maxWidth.toFloat(),
                separatorWidth = sepCost,
                maxRows = 1,
                leadWidth = if (leadEdge) edgeCost else 0f,
                trailWidth = if (trailEdge) edgeCost else 0f,
            ) ?: return@SubcomposeLayout layout(constraints.maxWidth, 0) {}
            val rowHeights = rows.map { row -> row.maxOf { pillPlaceables[winStart + it].height } }
            val totalH = rowHeights.foldIndexed(0) { i, acc, h ->
                acc + h + if (i < rows.lastIndex) rowGapPx else 0
            }
            var contentRight = 0
            rows.forEachIndexed { r, row ->
                var x = if (r == 0 && leadEdge) arrow.width + gapPx else 0
                row.forEach { localK -> x += pillPlaceables[winStart + localK].width }
                x += (row.size - 1) * (gapPx * 2 + arrow.width)
                if (r == rows.lastIndex && trailEdge) x += gapPx + arrow.width
                contentRight = maxOf(contentRight, x)
            }
            layout(contentRight.coerceIn(constraints.minWidth, constraints.maxWidth), totalH) {
                var y = 0
                var ai = 0
                rows.forEachIndexed { r, row ->
                    var x = 0
                    val rowH = rowHeights[r]
                    if (r == 0 && leadEdge) {
                        arrows[ai].placeRelative(x, y + (rowH - arrows[ai].height) / 2)
                        ai++
                        x += arrow.width + gapPx
                    }
                    row.forEachIndexed { pos, localK ->
                        val p = pillPlaceables[winStart + localK]
                        if (pos > 0) {
                            x += gapPx
                            arrows[ai].placeRelative(x, y + (rowH - arrows[ai].height) / 2)
                            ai++
                            x += arrow.width + gapPx
                        }
                        p.placeRelative(x, y + (rowH - p.height) / 2)
                        x += p.width
                    }
                    if (r == rows.lastIndex && trailEdge) {
                        x += gapPx
                        arrows[ai].placeRelative(x, y + (rowH - arrows[ai].height) / 2)
                    }
                    y += rowH + if (r < rows.lastIndex) rowGapPx else 0
                }
            }
        }
    }
}

/** 进度条单颗胶囊（配色三态：当前实心亮青 / 已走 38% / 未走暗底；步行骑行 16dp 白图标，公交 16sp 线路名）。
 *  [textCap] = 线路名文本最大宽（常规 220dp；极限收缩时收缩为剩余可用宽，ellipsis 截断）。 */
@Composable
private fun ProgressPill(step: RouteStepInfo, isCurrent: Boolean, isDone: Boolean, textCap: Dp) {
    val fg = if (isCurrent) Color.White else CARD_FG.copy(alpha = if (isDone) 0.75f else 0.9f)
    Box(
        modifier = Modifier
            .background(
                when {
                    isCurrent -> ACCENT
                    isDone -> ACCENT.copy(alpha = 0.38f)
                    else -> Color(0x66000000)
                },
                RoundedCornerShape(13.dp),
            )
            .padding(horizontal = 8.dp, vertical = 4.dp),
    ) {
        when (step.kind) {
            // 步行/骑行只留图标（读屏仍报名称），16dp
            RouteStepKind.WALK -> Image(
                painter = painterResource(R.drawable.ic_navi_walk),
                contentDescription = "步行",
                modifier = Modifier.size(16.dp),
            )
            RouteStepKind.BIKE -> Image(
                painter = painterResource(R.drawable.ic_navi_bike),
                contentDescription = "骑行",
                modifier = Modifier.size(16.dp),
            )
            RouteStepKind.BUS, RouteStepKind.SUBWAY -> Text(
                text = step.displayLineTitle, // 纯线路名；同段候选线合并展示「A/B/C」
                fontSize = 16.sp,
                color = fg,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = textCap),
            )
            else -> Text(
                text = "·",
                fontSize = 16.sp,
                color = fg,
                maxLines = 1,
            )
        }
    }
}

/** 深色卡片容器（浮于引擎地图上）。 */
@Composable
private fun BusCard(content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(CARD_BG, RoundedCornerShape(15.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp),
        content = content,
    )
}

@Composable
private fun CardButton(
    text: String,
    fill: Boolean = false,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(11.dp)
    val bg = if (fill) BTN_BG else Color(0x2EFFFFFF)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .background(bg, shape)
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.Medium,
            color = Color.White,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** 当前段底部卡片区（WAITING=等车卡 / RIDING=公交极简条或地铁静态卡；WALK 态引擎面板原生接管）。
 *  地铁段 WAITING/RIDING 两态都走 [SubwayCard]（实际只会是 RIDING）。 */
@Composable
fun BusBottomCardArea(
    phase: BusLegPhase,
    riding: RidingUi?,
    switching: Boolean,
    notice: ServiceNotice?,
    onAlight: () -> Unit,
    onOpenStations: () -> Unit,
    onServiceReplan: () -> Unit,
    onServiceDismiss: () -> Unit,
) {
    when (phase) {
        BusLegPhase.WAITING ->
            riding?.let { BusWaitingCard(it, notice, onServiceReplan, onServiceDismiss) }
        BusLegPhase.RIDING -> riding?.let {
            if (it.kind == RouteStepKind.SUBWAY) {
                SubwayCard(
                    riding = it,
                    switching = switching,
                    notice = notice,
                    onAlight = onAlight,
                    onOpenStations = onOpenStations,
                    onServiceReplan = onServiceReplan,
                    onServiceDismiss = onServiceDismiss,
                )
            } else {
                BusRideBar(it, switching, onAlight, onOpenStations)
            }
        }
        else -> Unit
    }
}
