package com.visualzyzy.chuxingdazi.data.navi

import com.tencent.tencentmap.mapsdk.maps.model.LatLng
import com.visualzyzy.chuxingdazi.data.tencent.RouteStepKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/**
 * 进程恢复进入步行段时的坐过站窗重建判定（修复方案 §五 5.1 第 9 项）：
 * 上一段是乘车段、且快照里的窗口尚未过期才重建；锚点优先下车站坐标，缺失退折线末点。
 */
class BusGuideRestoreTest {

    private val alight = LatLng(39.11, 117.21)
    private val polylineEnd = LatLng(39.1105, 117.2105)

    @Test
    fun rebuildsWindowAfterBusWithAlightLoc() {
        assertSame(alight, restoredOvershotWindowBase(RouteStepKind.BUS, alight, polylineEnd))
    }

    @Test
    fun rebuildsWindowAfterSubway() {
        assertSame(alight, restoredOvershotWindowBase(RouteStepKind.SUBWAY, alight, null))
    }

    @Test
    fun fallsBackToPolylineEndWhenAlightLocMissing() {
        assertSame(polylineEnd, restoredOvershotWindowBase(RouteStepKind.BUS, null, polylineEnd))
    }

    @Test
    fun noWindowWhenPreviousStepIsWalk() {
        assertNull(restoredOvershotWindowBase(RouteStepKind.WALK, alight, polylineEnd))
    }

    @Test
    fun noWindowWithoutAnyAnchor() {
        assertNull(restoredOvershotWindowBase(RouteStepKind.BUS, null, null))
    }

    @Test
    fun noWindowWithoutPreviousStep() {
        assertNull(restoredOvershotWindowBase(null, alight, polylineEnd))
    }

    // ---- 窗口剩余时长（墙钟；手动切段=null，过期不重建）----

    @Test
    fun remainingWindowCountsDownByWallClock() {
        assertEquals(90_000L, restoredOvershotWindowRemainingMs(1_000_000L, 910_000L))
    }

    @Test
    fun expiredWindowIsNotRebuilt() {
        assertNull(restoredOvershotWindowRemainingMs(1_000_000L, 1_000_000L))
        assertNull(restoredOvershotWindowRemainingMs(1_000_000L, 1_000_001L))
    }

    @Test
    fun manualAlightHasNoWindowToRestore() {
        assertNull(restoredOvershotWindowRemainingMs(null, 1_000_000L))
    }
}
