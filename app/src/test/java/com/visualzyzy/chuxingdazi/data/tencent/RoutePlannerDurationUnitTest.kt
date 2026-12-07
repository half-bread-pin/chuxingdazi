package com.visualzyzy.chuxingdazi.data.tencent

import com.tencent.lbssearch.`object`.result.DrivingResultObject
import com.tencent.lbssearch.`object`.result.RoutePlanningObject
import com.tencent.tencentmap.mapsdk.maps.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 逐步时长单位：腾讯 route/step 的 duration 单位是分钟，入账 [RouteStepInfo.durationSec] 前
 * 必须换算成秒（否则逐步时长比全程小 60 倍）。方案总时长与逐步分摊均按秒对齐。
 */
class RoutePlannerDurationUnitTest {

    private fun step(distance: Float): RoutePlanningObject.Step = RoutePlanningObject.Step().apply {
        this.distance = distance
        instruction = "前进"
    }

    @Test
    fun `步行逐步时长按秒摊分`() {
        val scheme = RoutePlanner.buildUniformScheme(
            totalDistance = 1000f,
            totalDuration = 10f, // 分钟
            routePolyline = listOf(LatLng(30.0, 120.0), LatLng(30.1, 120.1)),
            rawSteps = listOf(step(600f), step(400f)),
            mode = TravelMode.WALKING,
        )

        assertEquals(600, scheme.durationSec)
        assertEquals(2, scheme.steps.size)
        assertEquals(360, scheme.steps[0].durationSec)
        assertEquals(240, scheme.steps[1].durationSec)
        assertEquals(600, scheme.steps.sumOf { it.durationSec })
    }

    @Test
    fun `骑行逐步时长按秒摊分且总时长一致`() {
        val scheme = RoutePlanner.buildUniformScheme(
            totalDistance = 2000f,
            totalDuration = 7f,
            routePolyline = emptyList(),
            rawSteps = listOf(step(500f), step(1500f)),
            mode = TravelMode.BIKING,
        )

        assertEquals(420, scheme.durationSec)
        assertEquals(105, scheme.steps[0].durationSec)
        assertEquals(315, scheme.steps[1].durationSec)
        assertEquals(420, scheme.steps.sumOf { it.durationSec })
    }

    @Test
    fun `驾车逐步时长按秒摊分且无路况时为空`() {
        val route = DrivingResultObject.Route().apply {
            duration = 146f // 分钟
            distance = 5000f
            traffic_light_count = 0
            polyline = listOf(LatLng(30.0, 120.0), LatLng(30.1, 120.1))
            steps = listOf(step(1000f), step(2000f))
            trafficSpeeds = null
        }

        val scheme = RoutePlanner.buildDrivingScheme(route)

        assertEquals(8760, scheme.durationSec)
        assertEquals(2920, scheme.steps[0].durationSec)
        assertEquals(5840, scheme.steps[1].durationSec)
        assertEquals(8760, scheme.steps.sumOf { it.durationSec })
        // 无路况数据：逐段等级全 0（纯色线的既有判定口径，消费侧按 level 0 处理）
        assertTrue(scheme.trafficLevels.isNotEmpty())
        assertTrue(scheme.trafficLevels.all { it == 0 })
    }
}
