package com.visualzyzy.chuxingdazi.data.navi

import com.tencent.tencentmap.mapsdk.maps.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2026-11-27 灰线双线切分（实施方案 §3.2）纯函数单测。 */
class PolylineProjectorSplitTest {

    @Test
    fun splitAtInterpolatesAndJoinsBothHalves() {
        val points = listOf(
            LatLng(39.0, 117.0),
            LatLng(39.0, 117.01),
            LatLng(39.01, 117.01),
        )
        val pj = PolylineProjector(points)
        val firstLeg = pj.project(points[1].latitude, points[1].longitude).alongM
        val (done, rest) = pj.splitAt(firstLeg / 2f)
        // 第一段（东西向）中点落在 half 上；done = 起点+插值点，rest = 插值点 + 后两顶点
        assertEquals(2, done.size)
        assertEquals(3, rest.size)
        assertEquals(done.last().latitude, rest.first().latitude, 1e-6)
        assertEquals(done.last().longitude, rest.first().longitude, 1e-6)
        assertEquals(39.0, done.last().latitude, 1e-6)
        assertEquals(117.005, done.last().longitude, 1e-6)
        // 边界钳制
        assertEquals(points, pj.splitAt(0f).second)
        assertEquals(points, pj.splitAt(pj.totalMeters + 100f).first)
    }

    @Test
    fun splitAtCrossesIntermediateVertices_keepsAlongOrderAndCutLast() {
        // 2026-11-30 P2：旧实现把切点插在 done 第二位 → 「上车站→当前点」横跨地图的灰直线。
        // 用例必须跨过至少一个中间顶点才暴露乱序（旧用例只切首段，恰好掩盖 bug）。
        val points = listOf(
            LatLng(39.00, 117.000),
            LatLng(39.00, 117.010),
            LatLng(39.01, 117.010),
            LatLng(39.01, 117.020),
            LatLng(39.02, 117.020),
        )
        val pj = PolylineProjector(points)
        val alongAt = { i: Int -> pj.project(points[i].latitude, points[i].longitude).alongM }
        val cutAlong = (alongAt(2) + alongAt(3)) / 2f // 跨过 p1/p2 两个顶点
        val cut = pj.pointAt(cutAlong)
        val (done, rest) = pj.splitAt(cutAlong)

        assertEquals(4, done.size) // p0, p1, p2, 切点（收尾）
        assertEquals(cut.latitude, done.last().latitude, 1e-6)
        assertEquals(cut.longitude, done.last().longitude, 1e-6)
        assertEquals(cut.latitude, rest.first().latitude, 1e-6)
        assertEquals(cut.longitude, rest.first().longitude, 1e-6)
        // done 各点沿线弧长单调递增（按 cum 序排列，不再直线的「甩出去又折回」）
        val alongs = done.map { pj.project(it.latitude, it.longitude).alongM }
        assertTrue(alongs.zipWithNext().all { (a, b) -> b >= a - 1f })
        assertEquals(0f, alongs.first(), 1f)
        assertEquals(cutAlong, alongs.last(), 5f)
        assertTrue(rest.drop(1).map { pj.project(it.latitude, it.longitude).alongM }
            .zipWithNext().all { (a, b) -> b >= a - 1f })

        // 切点恰落顶点 → 去重（不再有零长尾段）
        val atVertex = pj.splitAt(alongAt(2))
        assertEquals(3, atVertex.first.size) // p0, p1, p2
        assertEquals(points[2].latitude, atVertex.first.last().latitude, 1e-6)
    }

    @Test
    fun projectOfInterpolatedPointRoundTrips() {
        val points = listOf(
            LatLng(39.0, 117.0),
            LatLng(39.0, 117.01),
            LatLng(39.01, 117.01),
            LatLng(39.01, 117.02),
        )
        val pj = PolylineProjector(points)
        val half = pj.pointAt(pj.totalMeters / 2f)
        val projected = pj.project(half.latitude, half.longitude)
        assertEquals(pj.totalMeters / 2f, projected.alongM, 5f)
    }

    @Test
    fun noGeometryReturnsEmptyDoneHalf() {
        val pj = PolylineProjector(listOf(LatLng(39.0, 117.0)))
        val (done, rest) = pj.splitAt(10f)
        assertTrue(done.isEmpty())
        assertEquals(1, rest.size)
    }
}
