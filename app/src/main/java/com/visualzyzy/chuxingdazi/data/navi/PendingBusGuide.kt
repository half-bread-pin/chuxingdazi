package com.visualzyzy.chuxingdazi.data.navi

import com.visualzyzy.chuxingdazi.data.tencent.RouteScheme

/**
 * S31 入参载体：RouteScheme 含数百折线点走不了 Intent，进页前由 RouteScreen 装载到
 * BusGuideActivity.pending；进页读入后立即落盘快照并置空静态字段。
 */
data class PendingBusGuide(
    val scheme: RouteScheme,
    val originName: String,
    val dest: NodeLite,
    val waypoints: List<NodeLite>,
)

/**
 * 编排器会话态：只含需要随快照落盘的运行时进度。
 * [waypointCursor] 单调只增；[degradedLegContinues] 决定断链替代段走完后是否继续重算；
 * [overshotWindowEndEpochMs] = 坐过站检测窗关闭的墙钟时刻（null=无窗口，手动切段不进窗口）。
 */
data class BusSessionState(
    val waypointCursor: Int,
    val degradedLegContinues: Boolean,
    val overshotWindowEndEpochMs: Long? = null,
)
