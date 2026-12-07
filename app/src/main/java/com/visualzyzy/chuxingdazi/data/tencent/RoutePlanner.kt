package com.visualzyzy.chuxingdazi.data.tencent

import android.content.Context
import com.tencent.lbssearch.TencentSearch
import com.tencent.lbssearch.httpresponse.BaseObject
import com.tencent.lbssearch.httpresponse.HttpResponseListener
// ⚠️ 包段 `object` 是 Kotlin 关键字，import 必须反引号转义
import com.tencent.lbssearch.`object`.param.BicyclingParam
import com.tencent.lbssearch.`object`.param.DrivingParam
import com.tencent.lbssearch.`object`.param.RoutePlanningParam
import com.tencent.lbssearch.`object`.param.TransitParam
import com.tencent.lbssearch.`object`.param.WalkingParam
import com.tencent.lbssearch.`object`.result.BicyclingResultObject
import com.tencent.lbssearch.`object`.result.DrivingResultObject
import com.tencent.lbssearch.`object`.result.RoutePlanningObject
import com.tencent.lbssearch.`object`.result.TransitResultObject
import com.tencent.lbssearch.`object`.result.WalkingResultObject
import com.tencent.tencentmap.mapsdk.maps.model.LatLng
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

/** 交通方式（§6 S10 悬浮胶囊四项）。 */
enum class TravelMode { DRIVING, WALKING, BIKING, TRANSIT }

/**
 * 行程链一步的类型（S30 路线预览，决策 #96–#99）。
 * 驾车/步行/骑行的每步 kind = 本方式；公交步细分 WALK/BUS/SUBWAY。
 */
enum class RouteStepKind { WALK, DRIVE, BIKE, BUS, SUBWAY }

/**
 * 公交经停站轻量结构（S31 乘车卡站序/坐过站顺延用；Line.stations 逐站解析产物）。
 * 站序为该线路本次乘坐方向的顺序（上车站在首、下车站在尾不保证——以服务端回包为准）。
 */
data class StationLite(val name: String, val lat: Double, val lng: Double)

/**
 * 一段的文字/几何信息（四方式通用；docs/路线规划优化方案.md §5）。
 * 非车段 lineTitle/directionText/stationCount/boardName/alightName 恒 null；
 * 非公交 kind（WALK/DRIVE/BIKE）带 instruction/roadName。
 * 2026-11-26 S31 公交导航：公交段补经停站序列 + 线路运营状态（javap 实证
 * TransitResultObject$Line.stations/running_status 字段在，segment 反序列化
 * 走 parseToModel 全字段映射不丢）。
 */
data class RouteStepInfo(
    val kind: RouteStepKind,
    val lineTitle: String?,      // 线路名（Line.title，如「685路」）
    val directionText: String?,  // 行进方向（Line.destination.title，如「王顶堤公交站方向」）
    val stationCount: Int?,      // 乘坐站数（Line.station_count）
    val boardName: String?,      // 上车站（Line.geton.title）
    val alightName: String?,     // 下车站（Line.getoff.title）
    val boardLoc: LatLng?,       // 上车站坐标（geton.latLng，站点标记用）
    val alightLoc: LatLng?,      // 下车站坐标（getoff.latLng）
    val instruction: String?,    // 逐段指令文字（驾车/步行/骑行 step.instruction）
    val roadName: String?,       // 路名（驾车 step.road_name）
    val fareYuan: Double?,       // 该段票价（Line.price 分→元换算，2026-12-01 P-B；汇总行拼「· N 元」）
    val distanceM: Int,
    val durationSec: Int,
    val points: List<LatLng>,    // 该段几何（分段画线用；可能为空 = SDK 未给几何）
    /** 经停站序列（站名+坐标；仅 BUS/SUBWAY 段非空，其余段恒空）。 */
    val stations: List<StationLite> = emptyList(),
    /** 线路运营状态（Line.running_status：300 正常/301 可能错过末班车/302 首班未发/303 停运；null=未回传）。 */
    val runningStatus: Int? = null,
    /**
     * 同段同上下车候选线名（服务端顺序，含 [lineTitle] 本身；2026-12-01 下午拍板：
     * 多条候选线在同站点上下客时合并展示为「公交A/公交B/...」，S30 行程链与 S31
     * 顶部进度条用 [displayLineTitle] 渲染；单候选线时为空/单元素，展示退回 [lineTitle]）。
     */
    val mergedTitles: List<String> = emptyList(),
    /**
     * 降级标记（2026-11-26 审计修复轮，方案 §五/§3.4）：公交链中「该段无公交 · 步行替代」
     * 的警示段。S30/S10 画警示样式（深灰疏虚线+起点断点标记）、S30 行程链降级标注、
     * S31 编排器按普通步行段消费（引擎引导天然可用）。
     */
    val degraded: Boolean = false,
    /** 地铁进站口名（Line.geton.exit.title，如「G口」）；null=公交段或站内换乘上车。 */
    val boardExit: String? = null,
    /** 地铁出站口名（Line.getoff.exit.title，如「F口」）；null=公交段或站内换乘下车。 */
    val alightExit: String? = null,
) {
    /**
     * 展示用线路名（2026-12-01 下午拍板）：合并候选 ≥2 条时拼「A/B/C」（服务端顺序），
     * 否则退回 [lineTitle]（可能为空串，由调用方给「公交/乘车」兜底）。S31 坐过站等
     * **匹配逻辑仍用 [lineTitle]**（落地线），本属性只供展示。
     */
    val displayLineTitle: String
        get() = if (mergedTitles.size > 1) mergedTitles.joinToString("/") else lineTitle.orEmpty()
}

/** 一条可选路线方案（已把 step 几何拼成完整 polyline）。 */
data class RouteScheme(
    val durationSec: Int,
    val distanceM: Int,
    val lightNum: Int?, // 仅驾车有红绿灯数
    val points: List<LatLng>,
    /** 逐段行程链（四方式全部生成；S30 路线预览消费）。 */
    val steps: List<RouteStepInfo> = emptyList(),
    /**
     * 仅驾车：全线逐小段路况级（0=无路况 1=畅通 2=缓行 3=拥堵 4=严重拥堵，
     * 腾讯 trafficSpeeds.level 直传），与 [points] 拼接后逐段对齐；
     * 空列表 = 无路况数据（退回纯色线）。
     */
    val trafficLevels: List<Int> = emptyList(),
    /**
     * 仅公交：分段算路中算不出公交的段号（0 基于节点对 [origin]+wayPoints+[destination]；
     * 空 = 全部段有公交）。S31 进页前场景 A 弹窗与编排断点定位用（§3.4/§五 段级成败）。
     */
    val transitLegFailures: List<Int> = emptyList(),
)

/** 2026-11-23 起 sdkMsg 带回 SDK onFailure 的原因原文（如 373「起终点距离超长」），供 S10 简短弹窗。 */
class RoutePlanException(message: String, val sdkMsg: String? = null) : Exception(message)

/**
 * 腾讯路线规划封装（§6 S10「多点路线实现策略」，2026-11-17 腾讯版重写）：
 * - 驾车且途经点 ≤3 → 一次请求带 addWayPoints（腾讯 Web 服务原生支持，最准）；
 * - 驾车途经 >3、步行/骑行/公交 → **按用户给定顺序分段请求**（不重排），逐段拼接 polyline、累加时长距离；
 * - 顺序永远以调用方传入为准，分段不是排序。
 *
 * 腾讯步结构（与百度不同）：路线级 duration 单位=分钟（百度=秒，入库前 *60）；step 无独立 duration，几何以 polyline_idx（索引对）指向
 * 路线级 polyline——逐步时长按距离占比估算（仅 S30 行程链展示用）；
 * trafficSpeeds 用 polyline_idx 直接铺到逐点路况级。
 */
object RoutePlanner {

    /** 驾车一次请求可携带的途经点上限（2026-11-23 起 3→15：lbssearch AAR 字节码实锤客户端上限 30，
     *  官方文档页 10/30 两行以 30 为准；15 与 S16 外部跳转「途经点截前 15 个」口径对齐，超出走分段）。 */
    private const val MAX_PASS_BY = 15

    /** 公交无途经点候选**方案**上限（2026-12-01 下午拍板修订：选择单位=方案，最多 3 选 1；
     *  服务端顺序截断，不做「更多」入口）。 */
    internal const val MAX_TRANSIT_CANDIDATES = 3

    suspend fun plan(
        context: Context,
        mode: TravelMode,
        origin: LatLng,
        destination: LatLng,
        wayPoints: List<LatLng>,
        city: String,
    ): List<RouteScheme> {
        if (mode == TravelMode.DRIVING && wayPoints.size <= MAX_PASS_BY) {
            return planOneLeg(
                context = context,
                mode = mode,
                from = origin,
                to = destination,
                via = wayPoints,
                city = city,
            ).schemes
        }
        // 公交：走 planTransit（双算制级联 + 段级成败，2026-11-26 S31 起；含无途经点单段）
        if (mode == TravelMode.TRANSIT) {
            return planTransit(context, origin, destination, wayPoints, city)
        }
        // 分段拼接：[origin] + wayPoints + [destination] 两两请求
        val nodes = buildList {
            add(origin)
            addAll(wayPoints)
            add(destination)
        }
        var points = mutableListOf<LatLng>()
        var duration = 0
        var distance = 0
        val allSteps = mutableListOf<RouteStepInfo>()
        val allTraffic = mutableListOf<Int>()
        var trafficComplete = true
        for (i in 0 until nodes.size - 1) {
            val leg = planOneLeg(
                context = context,
                mode = mode,
                from = nodes[i],
                to = nodes[i + 1],
                via = emptyList(),
                city = city,
            )
            val legScheme = leg.schemes.firstOrNull()
                ?: throw RoutePlanException("第 ${i + 1} 段未能规划出路线", leg.failMsg)
            legScheme.points.forEach { p ->
                if (points.isEmpty() || points.last() != p) points.add(p)
            }
            allSteps.addAll(legScheme.steps)
            // 各段内部 points/trafficLevels 已对齐（同一次拼接生成）；段边界去重不产生新段 → 直接拼接仍对齐
            if (legScheme.trafficLevels.isEmpty()) trafficComplete = false else allTraffic.addAll(legScheme.trafficLevels)
            duration += legScheme.durationSec
            distance += legScheme.distanceM
        }
        return listOf(
            RouteScheme(
                durationSec = duration,
                distanceM = distance,
                lightNum = null,
                points = points,
                steps = allSteps,
                trafficLevels = if (trafficComplete) allTraffic else emptyList(),
            ),
        )
    }

    /**
     * 公交专用算路（2026-11-26 S31 应用内公交导航，方案 §五 双算制）：
     * - TransitParam 无途经点参数 → 带途经点 = 分段拼接（[origin]+wayPoints+[destination] 两两请求）；
     * - **计划态级联**：第 1 段按 [departureEpochSec]（缺省=当前时刻），第 N 段 = 基准 + Σ(前段
     *   durationSec)——提前暴露末班车断链（停运线路被服务端过滤 → 空段即断链位置）；
     * - **段级成败**：失败段记录进 [RouteScheme.transitLegFailures] 不再整条抛异常（§五），
     *   「全链无公交」（steps 全空）仍抛 [RoutePlanException]（#37 弹窗口径保留给全链失败）。
     * S31 执行态每段切前的实时重算也走本函数（departureEpochSec=null 即真实时刻）。
     */
    suspend fun planTransit(
        context: Context,
        origin: LatLng,
        destination: LatLng,
        wayPoints: List<LatLng>,
        city: String,
        departureEpochSec: Long? = null,
    ): List<RouteScheme> {
        val nodes = buildList {
            add(origin)
            addAll(wayPoints)
            add(destination)
        }
        val base = departureEpochSec ?: (System.currentTimeMillis() / 1000)
        // 2026-12-01 下午拍板（修订）：无途经点 = 候选**方案**可选——服务端返回的方案各生成
        // 一个 RouteScheme（多段换乘方案同样进池），最多 3 个（1 个方案 = 1 选 1）；
        // 同段同上下车候选线在方案内合并展示。失败降级链路维持原行为。
        // 有途经点走下方级联循环（每段取用时最短候选线）。
        if (nodes.size == 2) {
            val leg = planOneLeg(
                context = context,
                mode = TravelMode.TRANSIT,
                from = nodes[0],
                to = nodes[1],
                city = city,
                departureEpochSec = base,
            )
            val schemes = buildTransitRouteSchemes(leg.rawTransitRoutes, MAX_TRANSIT_CANDIDATES)
            if (schemes.isNotEmpty()) return schemes
            // 段级失败：步行替代降级插回（照 11-26 审计轮口径；failures 记 0 供场景 A 预检）
            planOneLeg(context, TravelMode.WALKING, nodes[0], nodes[1], city = city)
                .schemes.firstOrNull()?.let { ws ->
                    val step = degradedWalkStep(ws, 1)
                    if (step.points.size >= 2) {
                        return listOf(
                            RouteScheme(
                                durationSec = step.durationSec,
                                distanceM = step.distanceM,
                                lightNum = null,
                                points = step.points,
                                steps = listOf(step),
                                transitLegFailures = listOf(0),
                            ),
                        )
                    }
                }
            throw RoutePlanException("未能规划出公交路线（第 1 段起无公交）", leg.failMsg)
        }
        val points = mutableListOf<LatLng>()
        var duration = 0
        var distance = 0
        val allSteps = mutableListOf<RouteStepInfo>()
        val failures = mutableListOf<Int>()
        var firstFailMsg: String? = null
        for (i in 0 until nodes.size - 1) {
            // 级联：第 N 段出发时刻 = 基准 + 已累计时长（秒）
            val leg = planOneLeg(
                context = context,
                mode = TravelMode.TRANSIT,
                from = nodes[i],
                to = nodes[i + 1],
                city = city,
                departureEpochSec = base + duration,
            )
            val legScheme = leg.schemes.firstOrNull()
            if (legScheme == null) {
                failures.add(i)
                if (firstFailMsg == null) firstFailMsg = leg.failMsg
                // §五 计划态自动降级（2026-11-26 审计修复轮落地）：失败段单独算步行替代插回
                // steps 链（步行无运营时间概念照常可算），不再整段留白；步行替代也算不出才
                // 真正留白（transitLegFailures 照记）。S31 场景 A 预检弹窗照常按 failures 弹。
                planOneLeg(context, TravelMode.WALKING, nodes[i], nodes[i + 1], city = city)
                    .schemes.firstOrNull()?.let { ws ->
                        val step = degradedWalkStep(ws, i + 1)
                        if (step.points.size >= 2) {
                            step.points.forEach { p ->
                                if (points.isEmpty() || points.last() != p) points.add(p)
                            }
                            allSteps.add(step)
                            duration += step.durationSec
                            distance += step.distanceM
                        }
                    }
                continue
            }
            legScheme.points.forEach { p ->
                if (points.isEmpty() || points.last() != p) points.add(p)
            }
            allSteps.addAll(legScheme.steps)
            duration += legScheme.durationSec
            distance += legScheme.distanceM
        }
        if (allSteps.isEmpty()) {
            throw RoutePlanException(
                "未能规划出公交路线（第 ${(failures.firstOrNull() ?: 0) + 1} 段起无公交）",
                firstFailMsg,
            )
        }
        // 站内换乘合并（跨途经点边界同样适用）；几何按合并后的步骤重算
        val mergedSteps = mergeInStationTransferWalks(allSteps)
        points.clear()
        mergedSteps.forEach { st ->
            st.points.forEach { p -> if (points.isEmpty() || points.last() != p) points.add(p) }
        }
        return listOf(
            RouteScheme(
                durationSec = duration,
                distanceM = distance,
                lightNum = null,
                points = points,
                steps = mergedSteps,
                transitLegFailures = failures,
            ),
        )
    }

    /**
     * 断链场景 B 诊断（§3.4，2026-11-26 S31）：全链无公交时按「预计到达时刻」（近似 +2 小时）
     * 二查——二查有 = 停运性（该时段已停运，末班车已过/首班未发）；二查也无 = 覆盖性。
     * 返回给用户的话术；诊断请求本身失败返回 null（调用方退回通用文案）。
     */
    suspend fun diagnoseTransitFailure(
        context: Context,
        origin: LatLng,
        destination: LatLng,
        city: String,
    ): String? {
        val later = System.currentTimeMillis() / 1000 + 2 * 3600
        val laterLeg = planOneLeg(
            context = context,
            mode = TravelMode.TRANSIT,
            from = origin,
            to = destination,
            city = city,
            departureEpochSec = later,
        )
        return diagnoseTransitText(laterLeg.statusCode, laterLeg.schemes.isNotEmpty())
    }

    /**
     * 失败段步行降级合成（§五，2026-11-26 审计修复轮）：整段步行方案 → 单个带 [RouteStepInfo.degraded]
     * 标记的警示段（kind=WALK，S30/S10 画线与行程链按标记出警示样式，S31 编排器按普通步行段
     * 引导）。段号 1 基进标注文案；internal 纯函数，供 planTransit 与单测共用。
     */
    internal fun degradedWalkStep(walk: RouteScheme, legNo: Int): RouteStepInfo =
        RouteStepInfo(
            kind = RouteStepKind.WALK,
            lineTitle = null,
            directionText = null,
            stationCount = null,
            boardName = null,
            alightName = null,
            boardLoc = null,
            alightLoc = null,
            instruction = "第 $legNo 段该时段无公交 · 步行替代",
            roadName = null,
            fareYuan = null,
            distanceM = walk.distanceM,
            durationSec = walk.durationSec,
            points = walk.points,
            degraded = true,
        )

    /**
     * 从公交方案中取与 [lineTitle] 同名线路段的「上车后第一站」（坐过站顺延站补查用，
     * 2026-11-27 审计修复轮真机定案：服务端 Line.stations 为**乘坐区间站序**（上车后第一站
     * 起、下车站止），区间末站无后续站数据——坐过站「在下一站下车」的顺延站需以原下车站
     * 为起点现场补算一条链取同名段的区间首站。internal 纯函数供单测锚死。
     */
    internal fun firstStationAfterBoardOnSameLine(
        scheme: RouteScheme,
        lineTitle: String?,
    ): StationLite? {
        val seg = scheme.steps.firstOrNull { step ->
            (step.kind == RouteStepKind.BUS || step.kind == RouteStepKind.SUBWAY) &&
                (lineTitle == null || step.lineTitle == lineTitle)
        } ?: return null
        return seg.stations.firstOrNull()
    }

    /**
     * 坐过站顺延站补查（2026-11-27）：以 [from]（原下车站）为起点、[departureEpochSec]
     * （调用方传明日 05:00 防深夜停运查空）查一条公交链，返回与 [lineTitle] 同名线路段
     * 的「上车后第一站」。查不到返回 null（调用方退「我已下车」路径）。
     */
    suspend fun probeNextStationOnSameLine(
        context: Context,
        from: LatLng,
        destination: LatLng,
        lineTitle: String?,
        city: String,
        departureEpochSec: Long,
    ): StationLite? {
        val leg = planOneLeg(
            context = context,
            mode = TravelMode.TRANSIT,
            from = from,
            to = destination,
            city = city,
            departureEpochSec = departureEpochSec,
        )
        val scheme = leg.schemes.firstOrNull() ?: return null
        return firstStationAfterBoardOnSameLine(scheme, lineTitle)
    }

    /**
     * 单段路线查询（P7 交通腿：时间轴相邻安排间一次查询，取第一条方案）。
     * 结果按当前时刻/当前路况（与百度版「按当前时刻查 + 手填兜底」口径一致，§5.3）。
     * 无可用路线返回 null。
     */
    suspend fun planLeg(
        context: Context,
        mode: TravelMode,
        from: LatLng,
        to: LatLng,
        city: String,
    ): RouteScheme? =
        planOneLeg(context = context, mode = mode, from = from, to = to, city = city).schemes.firstOrNull()

    /** 单段请求结果体：schemes = 解析出的方案；failMsg = SDK onFailure 的原因原文（成功/发起失败为 null）；
     *  rawTransitRoutes = 公交原始回包方案（2026-12-01 P-A：无途经点候选线展开在 planTransit 用，
     *  其余方式恒空）；statusCode = 回调状态码（onSuccess/onFailure 的 statusCode，请求未发出为 null）。 */
    private data class LegOutcome(
        val schemes: List<RouteScheme>,
        val failMsg: String?,
        val rawTransitRoutes: List<TransitResultObject.Route> = emptyList(),
        val statusCode: Int? = null,
    )

    /** 停运检查单次探测结果：requestOk = 请求成功（statusCode==0）；schemes = 返回方案。 */
    data class TransitProbe(
        val statusCode: Int?,
        val requestOk: Boolean,
        val schemes: List<RouteScheme>,
    )

    /**
     * 停运检查探测（2026-12-05）：以当前时刻查一条公交方案，只回报状态码与方案，
     * 不做步行降级兜底（降级会把「无公交」包装成一条步行方案、掩盖真实状态码）。
     */
    suspend fun probeTransit(context: Context, from: LatLng, to: LatLng): TransitProbe {
        val leg = planOneLeg(
            context = context,
            mode = TravelMode.TRANSIT,
            from = from,
            to = to,
            city = "",
            departureEpochSec = System.currentTimeMillis() / 1000,
        )
        return TransitProbe(
            statusCode = leg.statusCode,
            requestOk = leg.statusCode == 0,
            schemes = leg.schemes,
        )
    }

    /** 单段请求（一次 search → 最多 N 条方案）。失败返回空方案 + SDK 原因（若有）。
     *  2026-11-26 S31：[departureEpochSec] 仅公交生效——TransitParam.departureTime(long)
     *  秒级 Unix 时间戳，官方语义「过滤非运营时段线路」（方案 §五 双算制；免费 key 可用性
     *  由 V4 真机保底验证）。 */
    private suspend fun planOneLeg(
        context: Context,
        mode: TravelMode,
        from: LatLng,
        to: LatLng,
        via: List<LatLng> = emptyList(),
        city: String = "",
        departureEpochSec: Long? = null,
    ): LegOutcome {
        val key = TencentSdk.currentKey
        if (key.isNullOrBlank()) return LegOutcome(emptyList(), null)
        // 决策 #114：3 参构造器，key 必须落 apiKey 位（2 参构造器 key 进 secretKey 位不进请求）
        val searcher = TencentSearch(context.applicationContext, key, null)
        return suspendCancellableCoroutine { cont ->
            val reply: (LegOutcome) -> Unit = { outcome ->
                if (!cont.isCompleted) cont.resume(outcome)
            }
            val listener = object : HttpResponseListener<BaseObject> {
                override fun onSuccess(statusCode: Int, obj: BaseObject?) {
                    // 2026-12-01 P-A：公交请求额外保留原始回包方案（候选线展开用；
                    // 打车组合方案在 parseResult 同口径过滤，池与级联一致）
                    val rawTransit = if (mode == TravelMode.TRANSIT) {
                        (obj as? TransitResultObject)?.result?.routes.orEmpty()
                            .filter { isPureTransitRoute(it) }
                    } else {
                        emptyList()
                    }
                    reply(
                        LegOutcome(
                            runCatching { parseResult(mode, obj) }.getOrDefault(emptyList()),
                            null,
                            rawTransit,
                            statusCode,
                        ),
                    )
                }

                override fun onFailure(statusCode: Int, msg: String?, throwable: Throwable?) {
                    reply(LegOutcome(emptyList(), msg?.takeIf { it.isNotBlank() }, statusCode = statusCode))
                }
            }
            val launched = runCatching {
                when (mode) {
                    TravelMode.DRIVING -> {
                        val param = DrivingParam(from, to)
                            .policy(RoutePlanningParam.DrivingPolicy.REAL_TRAFFIC)
                            .setMultRoute(1)
                        via.forEach { param.addWayPoint(it) }
                        searcher.getRoutePlan(param, listener)
                    }
                    TravelMode.WALKING -> searcher.getRoutePlan(WalkingParam(from, to), listener)
                    TravelMode.BIKING -> searcher.getRoutePlan(BicyclingParam(from, to), listener)
                    TravelMode.TRANSIT -> {
                        val param = TransitParam(from, to)
                            .policy(RoutePlanningParam.TransitPolicy.LEAST_TIME)
                        departureEpochSec?.let { param.departureTime(it) }
                        searcher.getRoutePlan(param, listener)
                    }
                }
            }.isSuccess
            if (!launched && !cont.isCompleted) {
                cont.resume(LegOutcome(emptyList(), null))
            }
            cont.invokeOnCancellation { runCatching { searcher.cancelAll() } }
        }
    }

    /** 按方式解析结果对象 → 方案列表（类型不符/无数据 = 空列表）。 */
    private fun parseResult(mode: TravelMode, obj: BaseObject?): List<RouteScheme> = when (mode) {
        TravelMode.DRIVING ->
            (obj as? DrivingResultObject)?.result?.routes.orEmpty().map { buildDrivingScheme(it) }
        TravelMode.WALKING ->
            (obj as? WalkingResultObject)?.result?.routes.orEmpty().map {
                buildUniformScheme(it.distance, it.duration, it.polyline, it.steps, TravelMode.WALKING)
            }
        TravelMode.BIKING ->
            (obj as? BicyclingResultObject)?.result?.routes.orEmpty().map {
                buildUniformScheme(it.distance, it.duration, it.polyline, it.steps, TravelMode.BIKING)
            }
        TravelMode.TRANSIT ->
            (obj as? TransitResultObject)?.result?.routes.orEmpty()
                .filter { isPureTransitRoute(it) }
                // 无公共交通候选的段被 buildTransitScheme 丢弃后 steps 可能为空：
                // 这种方案不是可用结果（有途经点的级联按 firstOrNull 判成败，必须视为失败）
                .mapNotNull { buildTransitScheme(it).takeIf { s -> s.steps.isNotEmpty() } }
    }

    // ---- 驾车：一条 Route → RouteScheme（总 polyline + steps + trafficLevels 同源生成）----

    internal fun buildDrivingScheme(route: DrivingResultObject.Route): RouteScheme {
        val pts = route.polyline.orEmpty()
        // route.duration 单位=分钟；parseUniformSteps 按秒摊步长，入账前统一换算
        val steps = parseUniformSteps(route.steps.orEmpty(), pts, RouteStepKind.DRIVE, route.duration * 60)
        // trafficSpeeds.level（1 畅通 / 2 缓行 / 3 拥堵 / 4 严重拥堵；0 段位 = 无路况）
        val levels = IntArray((pts.size - 1).coerceAtLeast(0))
        var trafficComplete = pts.size >= 2
        if (trafficComplete) {
            route.trafficSpeeds.orEmpty().forEach { speed ->
                val idx = speed.polyline_idx.orEmpty()
                if (idx.size < 2) {
                    trafficComplete = false
                    return@forEach
                }
                var i = 0
                while (i + 1 < idx.size) {
                    val s = idx[i].coerceIn(0, levels.size)
                    val e = idx[i + 1].coerceIn(0, levels.size)
                    for (k in s until e) levels[k] = speed.level
                    i += 2
                }
            }
        }
        return RouteScheme(
            durationSec = (route.duration * 60).toInt(), // 腾讯 duration 单位=分钟（百度=秒），统一转秒（决策 #110）
            distanceM = route.distance.toInt(),
            lightNum = route.traffic_light_count.takeIf { it > 0 },
            points = pts,
            steps = steps,
            trafficLevels = if (trafficComplete && pts.size >= 2) levels.toList() else emptyList(),
        )
    }

    // ---- 步行 / 骑行：一条 Route → RouteScheme（step 几何从 polyline_idx 展开）----

    internal fun buildUniformScheme(
        totalDistance: Float,
        totalDuration: Float,
        routePolyline: List<LatLng>?,
        rawSteps: List<RoutePlanningObject.Step>?,
        mode: TravelMode,
    ): RouteScheme {
        val kind = when (mode) {
            TravelMode.WALKING -> RouteStepKind.WALK
            TravelMode.BIKING -> RouteStepKind.BIKE
            else -> RouteStepKind.DRIVE
        }
        val pts = routePolyline.orEmpty()
        // totalDuration 单位=分钟；parseUniformSteps 按秒摊步长，入账前统一换算
        val steps = parseUniformSteps(rawSteps.orEmpty(), pts, kind, totalDuration * 60)
        return RouteScheme(
            durationSec = (totalDuration * 60).toInt(), // 同上：分钟→秒（决策 #110）
            distanceM = totalDistance.toInt(),
            lightNum = null,
            points = pts,
            steps = steps,
        )
    }

    /** polyline_idx（索引对，[s0,e0,s1,e1…] 指向路线级 polyline）→ 该步几何点。 */
    private fun stepPoints(idx: List<Int>?, routePolyline: List<LatLng>): List<LatLng> {
        if (idx.isNullOrEmpty() || routePolyline.isEmpty()) return emptyList()
        val out = mutableListOf<LatLng>()
        var i = 0
        while (i + 1 < idx.size) {
            val s = idx[i].coerceIn(0, routePolyline.size)
            val e = idx[i + 1].coerceIn(0, routePolyline.size)
            if (e > s) out.addAll(routePolyline.subList(s, e))
            i += 2
        }
        return out
    }

    /** 驾车/步行/骑行：每步 kind = 本方式，带指令文字；驾车另带路名；时长按距离占比估算。 */
    private fun parseUniformSteps(
        rawSteps: List<RoutePlanningObject.Step>,
        routePolyline: List<LatLng>,
        kind: RouteStepKind,
        totalDurationSec: Float,
    ): List<RouteStepInfo> {
        val totalDistanceM = rawSteps.sumOf { it.distance.toDouble() }.coerceAtLeast(1.0)
        return rawSteps.mapNotNull { raw ->
            val points = stepPoints(raw.polyline_idx, routePolyline)
            // 腾讯 step 无独立时长：按该步距离占总距离比例摊（展示用，误差可接受）
            val durationSec = if (totalDurationSec > 0f) {
                (totalDurationSec * (raw.distance / totalDistanceM).toFloat()).toInt().coerceAtLeast(0)
            } else {
                0
            }
            RouteStepInfo(
                kind = kind,
                lineTitle = null,
                directionText = null,
                stationCount = null,
                boardName = null,
                alightName = null,
                boardLoc = null,
                alightLoc = null,
                instruction = raw.instruction?.takeIf { it.isNotBlank() },
                roadName = raw.road_name?.takeIf { it.isNotBlank() },
                fareYuan = null,
                distanceM = raw.distance.toInt(),
                durationSec = durationSec,
                points = points,
            )
        }
    }

    // ---- 公交：一条 Route → RouteScheme（WALK 段 + 每个 TRANSIT 段只取 1 条线）----

    /**
     * 票价换算（2026-12-01 P-B，探针+官方文档双证）：Line.price 单位=**分**（-1/0 = 缺票价信息）。
     * 分→元，四舍五入至多 1 位小数（200→2.0、250→2.5）；无有效票价返回 null。
     * internal 纯函数供单测锚死。
     */
    internal fun fareYuanFromCents(priceCents: Double): Double? =
        priceCents.takeIf { it > 0.0 }?.let { kotlin.math.round(it / 100.0 * 10.0) / 10.0 }

    /** 公交车辆白名单（官方文档 vehicle 仅 BUS/SUBWAY/RAIL 三种；打车等非公共交通一律
     *  排除，2026-12-01 下午拍板「不能是打车方案、带打车的组合方案」）。 */
    internal fun isPublicTransitVehicle(vehicle: String?): Boolean =
        vehicle?.uppercase() in setOf("BUS", "SUBWAY", "RAIL")

    /** 纯公共交通方案：steps 仅含步行/乘车两种形态（含其他形态 = 打车组合方案，排除）。 */
    internal fun isPureTransitRoute(route: TransitResultObject.Route): Boolean =
        route.steps.orEmpty().all { it is TransitResultObject.Walking || it is TransitResultObject.Transit }

    /**
     * 乘车段选线（2026-12-01 下午拍板修订，覆盖上午「取第一条」）：同段候选线中取
     * **用时最短**的公共交通线（并列取服务端顺序第一条），作为该段落地数据
     * （几何/站序/票价随它）；候选里没有公共交通线（如全部为打车）→ null。
     */
    internal fun pickLine(lines: List<TransitResultObject.Line>): TransitResultObject.Line? =
        lines.filter { isPublicTransitVehicle(it.vehicle) }
            .minByOrNull { it.duration }

    /**
     * 一条 Route → RouteScheme。每个 TRANSIT 段只落 1 条线（拍平 bug 根治点：
     * 原 `segment.lines.forEach` 把同段候选线逐条拍成连续车段 → 折返环/站数票价求和虚高）。
     * 落地数据取 [pickLine] 选中的线；同段全部候选线名进 [RouteStepInfo.mergedTitles]
     * 合并展示（2026-12-01 下午拍板「方案 ≠ 路线」）。
     * internal 供单测直测（模型 public 无参构造，javap 核对过）。
     */
    internal fun buildTransitScheme(route: TransitResultObject.Route): RouteScheme {
        val merged = mutableListOf<RouteStepInfo>()
        route.steps.orEmpty().forEach { segment ->
            val isWalking = segment.mode.equals("WALKING", ignoreCase = true)
            if (isWalking) {
                val walk = segment as? TransitResultObject.Walking
                if (walk != null) {
                    merged.add(
                        RouteStepInfo(
                            kind = RouteStepKind.WALK,
                            lineTitle = null,
                            directionText = null,
                            stationCount = null,
                            boardName = null,
                            alightName = null,
                            boardLoc = null,
                            alightLoc = null,
                            instruction = walk.steps?.firstOrNull()?.instruction?.takeIf { it.isNotBlank() },
                            roadName = null,
                            fareYuan = null,
                            distanceM = walk.distance.toInt(),
                            durationSec = (walk.duration * 60).toInt(), // 分钟→秒（决策 #110）
                            points = walk.polyline.orEmpty(),
                        ),
                    )
                }
            } else if (segment is TransitResultObject.Transit) {
                // 2026-12-01 下午拍板：同段候选线只落 1 条（落地数据 = 用时最短的公共交通线），
                // 全部候选线名进 mergedTitles 合并展示（「方案 ≠ 路线」）；无公共交通候选则整段跳过
                val candidates = segment.lines.orEmpty().filter { isPublicTransitVehicle(it.vehicle) }
                val line = candidates.minByOrNull { it.duration } ?: return@forEach
                val kind = when (line.vehicle?.uppercase()) {
                    "SUBWAY" -> RouteStepKind.SUBWAY
                    else -> RouteStepKind.BUS
                }
                merged.add(
                    RouteStepInfo(
                        kind = kind,
                        lineTitle = line.title?.takeIf { it.isNotBlank() },
                        directionText = line.destination?.title?.takeIf { it.isNotBlank() },
                        stationCount = line.station_count.takeIf { it > 0 },
                        boardName = line.geton?.title?.takeIf { it.isNotBlank() },
                        alightName = line.getoff?.title?.takeIf { it.isNotBlank() },
                        boardLoc = line.geton?.latLng,
                        alightLoc = line.getoff?.latLng,
                        instruction = null,
                        roadName = null,
                        fareYuan = fareYuanFromCents(line.price),
                        distanceM = line.distance.toInt(),
                        durationSec = (line.duration * 60).toInt(), // 分钟→秒（决策 #110）
                        points = line.polyline.orEmpty(),
                        // 2026-11-26 S31：经停站序列 + 运营状态（javap 实证字段在；
                        // running_status 0=未回传 → 只收 300~303 已知四态）。
                        // 缺坐标/坐标落在 (0,0) 附近的站直接剔除（与绘制侧 |lat|<1 口径一致）：
                        // 否则站序里会出现一个「(0,0) 站」被当成导航起终点或钳到折线端点。
                        stations = line.stations.orEmpty().mapNotNull { st ->
                            val name = st.title?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                            val ll = st.latLng ?: return@mapNotNull null
                            if (kotlin.math.abs(ll.latitude) < 1.0 || kotlin.math.abs(ll.longitude) < 1.0) {
                                return@mapNotNull null
                            }
                            StationLite(name, ll.latitude, ll.longitude)
                        },
                        runningStatus = line.running_status.takeIf { it in 300..303 },
                        mergedTitles = candidates.mapNotNull { it.title?.takeIf { t -> t.isNotBlank() } },
                        boardExit = line.geton?.exit?.title?.takeIf { it.isNotBlank() },
                        alightExit = line.getoff?.exit?.title?.takeIf { it.isNotBlank() },
                    ),
                )
            }
        }
        // 相邻步行合并（距离/时长累加、几何衔接）
        val final = mutableListOf<RouteStepInfo>()
        for (info in merged) {
            val last = final.lastOrNull()
            if (info.kind == RouteStepKind.WALK && last?.kind == RouteStepKind.WALK) {
                final[final.size - 1] = last.copy(
                    distanceM = last.distanceM + info.distanceM,
                    durationSec = last.durationSec + info.durationSec,
                    points = last.points + info.points,
                )
            } else {
                final.add(info)
            }
        }
        // 站内换乘步行段合并（两侧均无出入口的「地铁 → 短步行 → 地铁」整段删除）
        val mergedFinal = mergeInStationTransferWalks(final)
        return RouteScheme(
            durationSec = (route.duration * 60).toInt(), // 腾讯 duration 单位=分钟（百度=秒），统一转秒（决策 #110）
            distanceM = route.distance.toInt(),
            lightNum = null,
            points = mergedFinal.flatMap { it.points },
            steps = mergedFinal,
        )
    }

    /**
     * 无途经点候选方案池（2026-12-01 下午拍板修订，覆盖上午「单段候选线展开」）：服务端
     * 返回的**方案**各生成一个 RouteScheme（多段换乘方案同样进池，像驾车一样选方案），
     * 按服务端推荐顺序最多 [maxCount] 个（1 个方案 = 1 选 1，方块照常显示且预选）；
     * 打车方案/带打车组合方案（steps 含非步行/乘车形态）一律排除。
     * internal 纯函数供 planTransit 与单测共用。
     */
    internal fun buildTransitRouteSchemes(
        routes: List<TransitResultObject.Route>,
        maxCount: Int,
    ): List<RouteScheme> =
        routes.asSequence()
            .filter { isPureTransitRoute(it) }
            .map { buildTransitScheme(it) }
            // 方案里的乘车段全无公共交通候选 → steps 为空，不能当成功方案占用候选位
            // （先 map 再 take：空方案不占 3 个名额，后面的有效方案能补位）
            .filter { it.steps.isNotEmpty() }
            .take(maxCount.coerceAtLeast(1))
            .toList()
}

/**
 * 站内换乘步行段合并（纯函数，2026-12-05）：连续三步 `地铁 → 步行 → 地铁` 且
 * **前一段出站口为空、后一段进站口为空**（站内换乘，无实际进出站）时删除中间步行段；
 * 另加两条保险：降级警示段不合并、步行段超过 800 米不合并（防服务端数据异常误删
 * 一段真实室外步行）。一头有出入口（出站换乘）或两侧不是地铁的组合一律保留。
 * 删除后从同一位置继续扫描（连续两组换乘各删一段）。
 */
internal fun mergeInStationTransferWalks(steps: List<RouteStepInfo>): List<RouteStepInfo> {
    if (steps.size < 3) return steps
    val out = steps.toMutableList()
    var i = 0
    while (i + 2 < out.size) {
        val before = out[i]
        val mid = out[i + 1]
        val after = out[i + 2]
        val mergeable = before.kind == RouteStepKind.SUBWAY &&
            mid.kind == RouteStepKind.WALK &&
            after.kind == RouteStepKind.SUBWAY &&
            before.alightExit == null &&
            after.boardExit == null &&
            !mid.degraded &&
            mid.distanceM <= 800
        if (mergeable) {
            out.removeAt(i + 1)
        } else {
            i++
        }
    }
    return out
}

/**
 * 断链二查话术（纯函数）：仅当请求成功（statusCode==0）或服务端明确「无公交」时才给结论；
 * 网络/配额/key 等请求失败（含请求未发出 statusCode=null）返回 null，调用方退回通用失败文案。
 * - 请求成功且有方案 → 该时段停运（二查时刻有车，当前时刻无）；
 * - 请求成功但无方案 → 该路线无公交覆盖；
 * - 请求失败且状态码属「明确无公交」（327/328/329/379）→ 覆盖性结论；
 * - 其余请求失败 → null（不把网络问题说成无覆盖）。
 */
internal fun diagnoseTransitText(statusCode: Int?, hasSchemes: Boolean): String? = when {
    statusCode == null -> null
    statusCode == 0 ->
        if (hasSchemes) "该时段公交已停运（末班车已过/首班未发），建议步行/骑行/打车前往"
        else "该路线无公交覆盖，可切换步行/骑行/驾车方式"
    LbsStatus.category(statusCode) == LbsStatusCategory.NO_TRANSIT ->
        "该路线无公交覆盖，可切换步行/骑行/驾车方式"
    else -> null
}
