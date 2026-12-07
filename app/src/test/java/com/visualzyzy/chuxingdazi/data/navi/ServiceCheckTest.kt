package com.visualzyzy.chuxingdazi.data.navi

import com.visualzyzy.chuxingdazi.data.tencent.RouteScheme
import com.visualzyzy.chuxingdazi.data.tencent.RouteStepInfo
import com.visualzyzy.chuxingdazi.data.tencent.RouteStepKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 停运检查判定纯函数单测（[evaluateServiceCheck]）：
 * 请求失败按状态码分类（328 → NoTransit，其余 Inconclusive）；
 * 请求成功在返回方案里找本段线路——找到（状态非 303）→ LinePresent，找到但 303 → LineMissing，
 * 没找到但有公交方案 → LineMissing，没有任何公交方案 → Inconclusive。
 */
class ServiceCheckTest {

    private fun ride(
        kind: RouteStepKind = RouteStepKind.BUS,
        line: String? = null,
        merged: List<String> = emptyList(),
        runningStatus: Int? = null,
    ) = RouteStepInfo(
        kind = kind,
        lineTitle = line,
        directionText = null,
        stationCount = 2,
        boardName = "上车站",
        alightName = "下车站",
        boardLoc = null,
        alightLoc = null,
        instruction = null,
        roadName = null,
        fareYuan = null,
        distanceM = 1000,
        durationSec = 300,
        points = emptyList(),
        runningStatus = runningStatus,
        mergedTitles = merged,
    )

    private fun scheme(vararg steps: RouteStepInfo) = RouteScheme(
        durationSec = 600,
        distanceM = 5000,
        lightNum = null,
        points = emptyList(),
        steps = steps.toList(),
    )

    @Test
    fun requestFailedNoTransit() {
        val outcome = evaluateServiceCheck(328, false, listOf("916路"), emptyList())
        assertEquals(ServiceCheckOutcome.NoTransit(328), outcome)
    }

    @Test
    fun requestFailedOtherCodesAreInconclusive() {
        listOf(120, 373, 500, -1, -2, -3, 10000).forEach { code ->
            assertEquals("$code 不应下结论", ServiceCheckOutcome.Inconclusive, evaluateServiceCheck(code, false, listOf("916路"), emptyList()))
        }
        assertEquals(ServiceCheckOutcome.Inconclusive, evaluateServiceCheck(null, false, listOf("916路"), emptyList()))
    }

    @Test
    fun lineFoundAndRunning_returnsPresent() {
        val outcome = evaluateServiceCheck(
            0, true, listOf("916路"),
            listOf(scheme(ride(line = "916路", runningStatus = 300))),
        )
        assertEquals(ServiceCheckOutcome.LinePresent(300), outcome)
    }

    @Test
    fun lineFoundWithoutStatus_returnsPresentWithNull() {
        val outcome = evaluateServiceCheck(
            0, true, listOf("916路"),
            listOf(scheme(ride(line = "916路", runningStatus = null))),
        )
        assertEquals(ServiceCheckOutcome.LinePresent(null), outcome)
    }

    @Test
    fun lineFoundWithStoppedStatus_returnsMissing303() {
        val outcome = evaluateServiceCheck(
            0, true, listOf("916路"),
            listOf(scheme(ride(line = "916路", runningStatus = 303))),
        )
        assertEquals(ServiceCheckOutcome.LineMissing(303), outcome)
    }

    @Test
    fun lineNotFoundButTransitExists_returnsMissing() {
        val outcome = evaluateServiceCheck(
            0, true, listOf("916路"),
            listOf(scheme(ride(line = "827路", runningStatus = 300))),
        )
        assertEquals(ServiceCheckOutcome.LineMissing(null), outcome)
    }

    @Test
    fun lineNotFoundAndNoTransit_returnsInconclusive() {
        val outcome = evaluateServiceCheck(
            0, true, listOf("916路"),
            listOf(scheme()),
        )
        assertEquals(ServiceCheckOutcome.Inconclusive, outcome)
    }

    @Test
    fun mergedTitleHitCountsAsFound() {
        val outcome = evaluateServiceCheck(
            0, true, listOf("916路"),
            listOf(scheme(ride(line = "827路", merged = listOf("827路", "916路"), runningStatus = 301))),
        )
        assertEquals(ServiceCheckOutcome.LinePresent(301), outcome)
    }

    @Test
    fun subwayStepIsAlsoMatched() {
        val outcome = evaluateServiceCheck(
            0, true, listOf("地铁5号线"),
            listOf(scheme(ride(kind = RouteStepKind.SUBWAY, line = "地铁5号线", runningStatus = 303))),
        )
        assertTrue(outcome is ServiceCheckOutcome.LineMissing)
        assertEquals(ServiceCheckOutcome.LineMissing(303), outcome)
    }
}
