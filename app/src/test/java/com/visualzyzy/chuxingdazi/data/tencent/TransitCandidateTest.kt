package com.visualzyzy.chuxingdazi.data.tencent

import com.tencent.lbssearch.`object`.result.TransitResultObject
import com.tencent.tencentmap.mapsdk.maps.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 公交「方案级候选」+「合并展示」+「票价单位」修复轮（2026-12-01 上午实施 + 下午拍板修订）：
 * - [RoutePlanner.buildTransitScheme]：每个 TRANSIT 段只落 1 条线（拍平根治），落地数据取
 *   **用时最短**的公共交通候选线（[RoutePlanner.pickLine]，打车等非公共交通排除），
 *   同段全部候选线名进 [RouteStepInfo.mergedTitles]，经 [RouteStepInfo.displayLineTitle]
 *   合并展示「公交A/公交B/...」（下午拍板「方案 ≠ 路线」）；
 * - [RoutePlanner.buildTransitRouteSchemes]：无途经点候选池 = 服务端**方案**各一个
 *   RouteScheme（多段换乘方案同样进池），最多 3 个；打车组合方案（steps 含非步行/乘车）
 *   经 [RoutePlanner.isPureTransitRoute] 排除；
 * - 票价分→元换算（[RoutePlanner.fareYuanFromCents]，探针+官方文档双证）。
 * 模型可构造性经 javap 核对（public 无参构造 + public 字段；Segment 抽象类可匿名子类构造）。
 * 探针一手回包（2026-12-01）：正向方案1 lines=6 同「东局子→儿童村」；反向方案1 仅 916路 1 条，
 * 方案2 带 639路东线/827/847/866 同「成林道地铁站→东局子」。
 */
class TransitCandidateTest {

    // ---- 模型构造 helpers（字段与 javap 实测一致）----

    private fun line(
        title: String,
        vehicle: String = "BUS",
        priceCents: Double = 200.0,
        durationMin: Float = 17f,
        stationNames: List<String> = listOf("东局子", "儿童村"),
    ): TransitResultObject.Line = TransitResultObject.Line().apply {
        this.title = title
        this.vehicle = vehicle
        this.price = priceCents
        station_count = stationNames.size
        distance = 1339f
        duration = durationMin
        geton = TransitResultObject.GetOnOrOff().apply { this.title = "东局子" }
        getoff = TransitResultObject.GetOnOrOff().apply { this.title = "儿童村" }
        polyline = listOf(LatLng(39.10, 117.20), LatLng(39.11, 117.21))
        stations = stationNames.map { name ->
            TransitResultObject.Station().apply { this.title = name }
        }
        running_status = 300
    }

    private fun walkStep(): TransitResultObject.Walking = TransitResultObject.Walking().apply {
        mode = "WALKING"
        distance = 313f
        duration = 5f
        polyline = listOf(LatLng(39.08, 117.19), LatLng(39.09, 117.20))
    }

    private fun transitStep(lines: List<TransitResultObject.Line>): TransitResultObject.Transit =
        TransitResultObject.Transit().apply {
            mode = "TRANSIT"
            this.lines = lines
        }

    /** 非步行/非乘车形态（打车组合方案的拼段；Segment 抽象类匿名子类构造）。 */
    private fun taxiStep(): TransitResultObject.Segment = object : TransitResultObject.Segment() {}.apply {
        mode = "TAXI"
    }

    private fun route(durationMin: Long, distanceM: Int, segments: List<TransitResultObject.Segment>) =
        TransitResultObject.Route().apply {
            duration = durationMin
            this.distance = distanceM.toFloat()
            steps = segments
        }

    private fun busSteps(scheme: RouteScheme) =
        scheme.steps.filter { it.kind == RouteStepKind.BUS || it.kind == RouteStepKind.SUBWAY }

    // ---- pickLine：用时最短 + 公共交通白名单 ----

    @Test
    fun pickLineTakesShortestDuration() {
        val picked = RoutePlanner.pickLine(
            listOf(line("639路东线", durationMin = 17f), line("827路", durationMin = 15f), line("847路", durationMin = 16f)),
        )
        assertEquals("同段候选取用时最短（下午拍板修订）", "827路", picked?.title)
    }

    @Test
    fun pickLineTieFallsBackToServerOrder() {
        val picked = RoutePlanner.pickLine(listOf(line("639路东线"), line("827路")))
        assertEquals("用时并列取服务端顺序第一条", "639路东线", picked?.title)
    }

    @Test
    fun pickLineExcludesNonTransitVehicles() {
        val picked = RoutePlanner.pickLine(
            listOf(line("打车", vehicle = "TAXI", durationMin = 5f), line("827路", durationMin = 20f)),
        )
        assertEquals("更快的非公共交通（打车）不参选", "827路", picked?.title)
        assertNull("全部候选均为非公共交通 → null", RoutePlanner.pickLine(listOf(line("打车", vehicle = "TAXI"))))
    }

    // ---- buildTransitScheme：按段 1 条线 + 合并展示 ----

    @Test
    fun buildSchemeMergesSameStationCandidates() {
        val route = route(
            durationMin = 30,
            distanceM = 2509,
            segments = listOf(
                walkStep(),
                transitStep(listOf(line("639路东线"), line("827路"), line("847路"), line("866路", durationMin = 16f))),
                walkStep(),
            ),
        )
        val scheme = RoutePlanner.buildTransitScheme(route)
        val buses = busSteps(scheme)
        assertTrue("候选线不再拍平：4 条候选只落 1 个车段", buses.size == 1)
        val bus = buses.first()
        assertEquals("合并展示名 = 服务端顺序全量「A/B/C/D」", "639路东线/827路/847路/866路", bus.displayLineTitle)
        assertEquals("mergedTitles 服务端顺序", listOf("639路东线", "827路", "847路", "866路"), bus.mergedTitles)
        assertEquals("落地线 = 用时最短（866路 16 分钟）", "866路", bus.lineTitle)
        assertEquals("站序随落地线", 2, bus.stationCount)
        assertEquals("步行两段保留", 2, scheme.steps.count { it.kind == RouteStepKind.WALK })
    }

    @Test
    fun buildSchemeSingleCandidateKeepsPlainTitle() {
        val route = route(30, 2101, listOf(transitStep(listOf(line("916路")))))
        val scheme = RoutePlanner.buildTransitScheme(route)
        val bus = busSteps(scheme).first()
        assertEquals("单候选 = 展示名即线路名（1 选 1）", "916路", bus.displayLineTitle)
        assertEquals("200 分 → 2 元", 2.0, bus.fareYuan!!, 0.0001)
    }

    @Test
    fun buildSchemeSkipsSegmentWithoutTransitLines() {
        val taxiOnly = route(30, 2101, listOf(transitStep(listOf(line("打车", vehicle = "TAXI")))))
        assertTrue("全打车段不落车 step", busSteps(RoutePlanner.buildTransitScheme(taxiOnly)).isEmpty())
        val emptyLines = route(30, 2101, listOf(transitStep(emptyList())))
        assertTrue("lines 空 = 该段不落 step（与旧行为一致）", busSteps(RoutePlanner.buildTransitScheme(emptyLines)).isEmpty())
    }

    @Test
    fun buildSchemeMultiSegmentsEachTakesOwnShortest() {
        val route = route(
            40, 4433,
            listOf(
                walkStep(),
                transitStep(listOf(line("28路", durationMin = 19f), line("827路", durationMin = 18f))),
                walkStep(),
                transitStep(listOf(line("地铁4号线", vehicle = "SUBWAY", durationMin = 5f))),
                walkStep(),
            ),
        )
        val scheme = RoutePlanner.buildTransitScheme(route)
        val buses = busSteps(scheme)
        assertEquals("两段各落 1 条", 2, buses.size)
        assertEquals("第 1 段取本段用时最短", "827路", buses[0].lineTitle)
        assertEquals("第 2 段地铁", "地铁4号线", buses[1].lineTitle)
        assertEquals("vehicle=SUBWAY 落 SUBWAY kind", RouteStepKind.SUBWAY, buses[1].kind)
    }

    // ---- 方案池：routes ≤3 + 打车组合排除 ----

    @Test
    fun poolTakesRoutesInServerOrderUpToLimit() {
        val routes = (1..5).map { i ->
            route(30, 2100 + i, listOf(transitStep(listOf(line("第${i}路")))))
        }
        val schemes = RoutePlanner.buildTransitRouteSchemes(routes, RoutePlanner.MAX_TRANSIT_CANDIDATES)
        assertEquals("5 个方案截断在前 3（服务端顺序）", 3, schemes.size)
        assertEquals("第1路", busSteps(schemes[0]).first().lineTitle)
        assertEquals("第2路", busSteps(schemes[1]).first().lineTitle)
        assertEquals("第3路", busSteps(schemes[2]).first().lineTitle)
        assertEquals("1 个方案 = 1 选 1", 1, RoutePlanner.buildTransitRouteSchemes(routes.take(1), 3).size)
    }

    @Test
    fun poolDropsEmptySchemesWithoutConsumingSlots() {
        val noTransit = route(30, 2100, listOf(transitStep(emptyList())))
        val valid1 = route(30, 2101, listOf(transitStep(listOf(line("916路")))))
        val valid2 = route(30, 2102, listOf(transitStep(listOf(line("827路")))))
        val valid3 = route(30, 2103, listOf(transitStep(listOf(line("639路")))))

        val schemes = RoutePlanner.buildTransitRouteSchemes(
            listOf(noTransit, valid1, valid2, valid3),
            RoutePlanner.MAX_TRANSIT_CANDIDATES,
        )
        assertEquals("无公共交通候选的方案不算成功方案、不占 3 个名额", 3, schemes.size)
        assertEquals(
            listOf("916路", "827路", "639路"),
            schemes.map { busSteps(it).first().lineTitle },
        )
    }

    @Test
    fun poolDropsWhenAllRoutesHaveNoTransit() {
        val noTransit = route(30, 2100, listOf(transitStep(emptyList())))
        assertTrue(
            "全空方案 → 空池（调用方走步行替代降级）",
            RoutePlanner.buildTransitRouteSchemes(listOf(noTransit), RoutePlanner.MAX_TRANSIT_CANDIDATES).isEmpty(),
        )
    }

    @Test
    fun poolExcludesTaxiComboRoutes() {        val taxiCombo = route(20, 1800, listOf(walkStep(), taxiStep())) // 地铁打车组合形态
        val pureA = route(30, 2100, listOf(transitStep(listOf(line("916路")))))
        val pureB = route(30, 2500, listOf(transitStep(listOf(line("639路东线"), line("827路")))))
        val schemes = RoutePlanner.buildTransitRouteSchemes(
            listOf(taxiCombo, pureA, pureB),
            RoutePlanner.MAX_TRANSIT_CANDIDATES,
        )
        assertEquals("打车组合方案不占坑，纯公交方案补位", 2, schemes.size)
        assertEquals("916路", busSteps(schemes[0]).first().lineTitle)
        assertEquals("639路东线/827路", busSteps(schemes[1]).first().displayLineTitle)
    }

    @Test
    fun pureRouteCheckOnlyWalkAndTransit() {
        assertTrue(RoutePlanner.isPureTransitRoute(route(30, 2100, listOf(walkStep(), transitStep(listOf(line("916路")))))))
        assertTrue("空 steps 视为纯（后续无段可画）", RoutePlanner.isPureTransitRoute(route(30, 0, emptyList())))
        assertTrue(!RoutePlanner.isPureTransitRoute(route(30, 2100, listOf(walkStep(), taxiStep()))))
    }

    // ---- P-B：票价分→元 ----

    @Test
    fun fareConvertedFromCentsToYuan() {
        val route = route(30, 2101, listOf(transitStep(listOf(line("639路东线", priceCents = 200.0)))))
        val scheme = RoutePlanner.buildTransitScheme(route)
        assertEquals("200 分 → 2 元", 2.0, busSteps(scheme).first().fareYuan!!, 0.0001)
    }

    @Test
    fun fareKeepsOneDecimal() {
        assertEquals("250 分 → 2.5 元", 2.5, RoutePlanner.fareYuanFromCents(250.0)!!, 0.0001)
        assertEquals("199.6 分 → 2.0 元（至多 1 位小数）", 2.0, RoutePlanner.fareYuanFromCents(199.6)!!, 0.0001)
        assertEquals("126 分 → 1.3 元（至多 1 位小数）", 1.3, RoutePlanner.fareYuanFromCents(126.0)!!, 0.0001)
    }

    @Test
    fun fareMissingOrNegativeIsNull() {
        assertNull("0 = 无票价信息", RoutePlanner.fareYuanFromCents(0.0))
        assertNull("-1 = 缺票价信息（官方文档语义）", RoutePlanner.fareYuanFromCents(-1.0))
        val route = route(30, 2101, listOf(transitStep(listOf(line("无票价线", priceCents = -1.0)))))
        assertNull("缺票价段 fareYuan 为 null（汇总行不计入）", RoutePlanner.buildTransitScheme(route).steps.first().fareYuan)
    }
}
