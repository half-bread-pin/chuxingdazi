package com.visualzyzy.chuxingdazi.data.navi

import com.visualzyzy.chuxingdazi.data.tencent.StationLite
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * S31 审计 🔴1 修复单测锚点（2026-11-26）：坐过站「在下一站下车」选项查找——
 * [BusSegmentOrchestrator.nextStationInFullSequence] 查 step.stations **全序列**。
 * 旧实现查 rideStations（上车→下车沿线里程过滤子集），真「下一站」必在下车站
 * 沿线里程 +30m 之外被滤掉 → hasNext 恒 false、三选项缺一（审计定案的结构性缺陷）。
 */
class BusOvershotNextStationTest {

    private fun st(name: String) = StationLite(name, 0.0, 0.0)

    /** 复刻审计场景：8 站全序列，乘车子集只含上车→下车 3 站（rideStations 过滤产物）。 */
    private val fullSeq = listOf(
        st("东局子"), st("唐口地道"), st("天津站海河广场"), // rideStations 子集 = 这 3 站
        st("新开路"), st("李地大街"), st("民主道"), st("金纬路"), st("天津青旅公交站"),
    )

    @Test
    fun nextFoundInFullSequenceBeyondFilteredSubset() {
        // 下车站=子集末站「天津站海河广场」，真下一站「新开路」在子集之外——旧实现恒 null
        val next = nextStationInFullSequence(
            stations = fullSeq,
            alightName = "天津站海河广场",
            alightAlongM = null,
            stationAlongM = null,
        )
        assertEquals("新开路", next?.name)
    }

    @Test
    fun nextFoundByAlongAnchorWhenNameMissing() {
        // 站名锚不上（如顺延后 alightName 缺省）→ 退沿线里程锚：下车站里程 1000，取其后最近站
        val along = listOf(0f, 400f, 1000f, 1600f, 2200f, 2700f, 3200f, 3800f)
        val next = nextStationInFullSequence(
            stations = fullSeq,
            alightName = null,
            alightAlongM = 1000f,
            stationAlongM = along,
        )
        assertEquals("新开路", next?.name)
    }

    @Test
    fun alongAnchorStrictlyAfterStationNotWithinTolerance() {
        // 里程锚且各站距离压着 +30m 容差内 → 不算「后一站」（宁缺勿误顺延到同站/前站）
        val along = listOf(0f, 400f, 1000f, 1020f, 1030f, 2000f, 2600f, 3200f)
        val next = nextStationInFullSequence(
            stations = fullSeq,
            alightName = null,
            alightAlongM = 1000f,
            stationAlongM = along,
        )
        // 1600f 才越过 1030 容差线（1020/1030 两站被容差滤掉）
        assertEquals("民主道", next?.name)
    }

    @Test
    fun alightAtLastStationReturnsNull() {
        val next = nextStationInFullSequence(
            stations = fullSeq,
            alightName = "天津青旅公交站",
            alightAlongM = null,
            stationAlongM = null,
        )
        assertNull("末站之后无下一站 → 三选项只出「我已下车/结束导航」", next)
    }

    @Test
    fun emptyStationsReturnsNull() {
        assertNull(nextStationInFullSequence(emptyList(), "任意站", null, null))
    }
}
