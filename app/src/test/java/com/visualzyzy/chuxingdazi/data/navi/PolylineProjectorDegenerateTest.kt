package com.visualzyzy.chuxingdazi.data.navi

import com.tencent.tencentmap.mapsdk.maps.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 空/单点折线构造不崩（审查 #3）：
 * 服务端偶发不回乘车段折线，n=0 时不能取 cum 末位；退化分支保持 along/remaining=off=0。
 */
class PolylineProjectorDegenerateTest {

    @Test
    fun emptyPolylineKeepsZeroTotalsAndDegenerateProjection() {
        val pj = PolylineProjector(emptyList())
        assertEquals(0f, pj.totalMeters, 0f)

        val proj = pj.project(39.0, 117.0)
        assertEquals(0f, proj.alongM, 0f)
        assertEquals(0f, proj.remainingM, 0f)
        assertEquals(0f, proj.offRouteM, 0f)

        val (done, rest) = pj.splitAt(0f)
        assertEquals(0, done.size)
        assertEquals(0, rest.size)

        val p = pj.pointAt(0f)
        assertEquals(0.0, p.latitude, 0.0)
        assertEquals(0.0, p.longitude, 0.0)
    }

    @Test
    fun singlePointPolylineIsDegenerateButStable() {
        val only = LatLng(39.0, 117.0)
        val pj = PolylineProjector(listOf(only))
        assertEquals(0f, pj.totalMeters, 0f)

        // 单点：along/remaining=0，off=到首点直线距离
        val proj = pj.project(39.0, 117.0)
        assertEquals(0f, proj.alongM, 0f)
        assertEquals(0f, proj.remainingM, 0f)
        assertEquals(0f, proj.offRouteM, 0.5f)

        val (done, rest) = pj.splitAt(10f)
        assertEquals(0, done.size)
        assertEquals(1, rest.size)
        assertEquals(only, rest.first())

        assertEquals(only, pj.pointAt(5f))
    }
}
