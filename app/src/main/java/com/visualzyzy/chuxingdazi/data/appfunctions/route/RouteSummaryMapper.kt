package com.visualzyzy.chuxingdazi.data.appfunctions.route

import com.visualzyzy.chuxingdazi.data.appfunctions.model.RouteSchemeSummary
import com.visualzyzy.chuxingdazi.data.appfunctions.model.RouteStepSummary
import com.visualzyzy.chuxingdazi.data.tencent.RouteScheme
import com.visualzyzy.chuxingdazi.data.tencent.RouteStepInfo
import kotlin.math.round

/**
 * `RouteScheme` → 对外摘要的纯映射。
 *
 * `planRoute` 返回摘要、`prepareNavigation` 回显所选方案摘要共用同一份映射，避免两条路径
 * 对同一方案给出不同的时长/距离/票价/段链。不含任何坐标几何。
 */
internal fun RouteScheme.toRouteSchemeSummary(index: Int): RouteSchemeSummary =
    RouteSchemeSummary(
        schemeIndex = index,
        durationSec = durationSec,
        distanceM = distanceM,
        fareYuan = totalFareYuan(steps),
        lightNum = lightNum,
        steps = steps.map { it.toRouteStepSummary() },
    )

internal fun RouteStepInfo.toRouteStepSummary(): RouteStepSummary =
    RouteStepSummary(
        kind = kind.name,
        lineTitle = mergedDisplayTitle(),
        directionText = directionText,
        stationCount = stationCount,
        boardName = boardName,
        alightName = alightName,
        boardExit = boardExit,
        alightExit = alightExit,
        distanceM = distanceM,
        durationSec = durationSec,
        fareYuan = fareYuan,
        degraded = degraded,
        runningStatus = runningStatusName(runningStatus),
    )

/** 同段多候选线合并展示为 "A/B/C"（服务端顺序），单线退回线路名。 */
private fun RouteStepInfo.mergedDisplayTitle(): String? {
    val merged = if (mergedTitles.size > 1) {
        mergedTitles.joinToString("/")
    } else {
        lineTitle
    }
    return merged?.takeIf { it.isNotBlank() }
}

private fun totalFareYuan(steps: List<RouteStepInfo>): Double? {
    val fares = steps.mapNotNull { it.fareYuan }
    if (fares.isEmpty()) return null
    return round(fares.sum() * 10.0) / 10.0
}

private fun runningStatusName(status: Int?): String? = when (status) {
    300 -> "NORMAL"
    301 -> "MAY_MISS_LAST"
    302 -> "NOT_STARTED"
    303 -> "STOPPED"
    else -> null
}
