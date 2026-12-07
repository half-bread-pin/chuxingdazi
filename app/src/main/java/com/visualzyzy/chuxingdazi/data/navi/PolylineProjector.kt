package com.visualzyzy.chuxingdazi.data.navi

import com.tencent.tencentmap.mapsdk.maps.model.LatLng
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sqrt

/**
 * 公交乘车段沿线投影（2026-11-26 S31 应用内公交导航，方案 §一 到站判据 / §四）：
 * 乘车段 polyline 按里程参数化（每顶点累计弧长），定位点投影到最近线段 →
 * 沿线已走/剩余里程。比「裸直线距离到下车站」稳：线路绕弯时直线距离仍很大，
 * 沿线剩余才真实反映到站进度（防路网绕行误判）。
 *
 * 距离口径：等距圆柱近似（equirectangular，段内取中纬度缩放经度），
 * 城市尺度（公交段数十公里内）误差 <0.5%，足够 50/150/300/500m 阈值判据。
 *
 * 单调约束不在此处（§四「新投影里程比上次倒退 >50m 视为漂移丢点」由编排器
 * 持上次值裁决——投影器保持纯函数）。
 */
class PolylineProjector(points: List<LatLng>) {

    /** 单点投影结果。 */
    data class Projection(
        val alongM: Float,     // 沿线已走里程（投影点弧长，0=段起点）
        val remainingM: Float, // 沿线剩余里程（总长 - 弧长）
        val offRouteM: Float,  // 到最近线段的垂直距离（漂移观察用）
    )

    /** 折线总里程（米；<2 点 = 0）。 */
    val totalMeters: Float

    private val n: Int = points.size
    private val lats: DoubleArray
    private val lngs: DoubleArray
    private val cum: FloatArray // 每顶点累计弧长 cum[0]=0

    init {
        lats = DoubleArray(n)
        lngs = DoubleArray(n)
        cum = FloatArray(n)
        for (i in 0 until n) {
            lats[i] = points[i].latitude
            lngs[i] = points[i].longitude
        }
        var acc = 0.0
        for (i in 1 until n) {
            acc += segmentDistance(i - 1, i)
            cum[i] = acc.toFloat()
        }
        // 0 点无几何：cum 为空数组，不能取末位（服务端偶发不回折线）
        totalMeters = if (n == 0) 0f else cum[n - 1]
    }

    /** 顶点 a→b 段长（米，等距圆柱近似）。 */
    private fun segmentDistance(a: Int, b: Int): Double {
        val midLat = Math.toRadians((lats[a] + lats[b]) / 2.0)
        val dx = Math.toRadians(lngs[b] - lngs[a]) * cos(midLat) * EARTH_R
        val dy = Math.toRadians(lats[b] - lats[a]) * EARTH_R
        return sqrt(dx * dx + dy * dy)
    }

    /** 自由点到 (a,b) 段的投影（t 钳到 [0,1]）。 */
    private fun projectToSegment(lat: Double, lng: Double, a: Int, b: Int): Pair<Double, Double> {
        val midLat = Math.toRadians((lats[a] + lats[b]) / 2.0)
        val ax = Math.toRadians(lngs[a]) * cos(midLat) * EARTH_R
        val ay = Math.toRadians(lats[a]) * EARTH_R
        val bx = Math.toRadians(lngs[b]) * cos(midLat) * EARTH_R
        val by = Math.toRadians(lats[b]) * EARTH_R
        val px = Math.toRadians(lng) * cos(midLat) * EARTH_R
        val py = Math.toRadians(lat) * EARTH_R
        val dx = bx - ax
        val dy = by - ay
        val len2 = dx * dx + dy * dy
        val t = if (len2 <= 0.0) 0.0 else (((px - ax) * dx + (py - ay) * dy) / len2).coerceIn(0.0, 1.0)
        val cx = ax + t * dx
        val cy = ay + t * dy
        val off = sqrt((px - cx) * (px - cx) + (py - cy) * (py - cy))
        return Pair(cum[a] + t * sqrt(len2), off)
    }

    /**
     * 投影一点到折线。顶点数 <2 时退化为「到首点直线距离」：
     * along=0、remaining=0、offRoute=该距离。永不返回 null。
     */
    fun project(lat: Double, lng: Double): Projection {
        val n = lats.size
        if (n < 2) {
            val off = if (n == 1) {
                val midLat = Math.toRadians(lats[0])
                val dx = Math.toRadians(lng - lngs[0]) * cos(midLat) * EARTH_R
                val dy = Math.toRadians(lat - lats[0]) * EARTH_R
                sqrt(dx * dx + dy * dy).toFloat()
            } else {
                0f
            }
            return Projection(alongM = 0f, remainingM = 0f, offRouteM = off)
        }
        var bestAlong = 0.0
        var bestOff = Double.MAX_VALUE
        for (i in 1 until n) {
            val (along, off) = projectToSegment(lat, lng, i - 1, i)
            if (off < bestOff) {
                bestOff = off
                bestAlong = along
            }
        }
        return Projection(
            alongM = bestAlong.toFloat(),
            remainingM = (totalMeters - bestAlong).toFloat().coerceAtLeast(0f),
            offRouteM = bestOff.toFloat(),
        )
    }

    /** 折线上一点到另一点的沿线里程（同一段内站间距离/顺延站估算用；坐标越界钳到边界）。 */
    fun alongBetween(fromAlongM: Float, toAlongM: Float): Float = abs(toAlongM - fromAlongM)

    /** 折线上距起点 [alongM] 米处的插值点（越界钳到首/末点）。 */
    fun pointAt(alongM: Float): LatLng {
        if (n < 1) return LatLng(0.0, 0.0)
        if (n == 1 || alongM <= 0f) return LatLng(lats[0], lngs[0])
        if (alongM >= totalMeters) return LatLng(lats[n - 1], lngs[n - 1])
        var i = 1
        while (i < n && cum[i] < alongM) i++
        val seg = (cum[i] - cum[i - 1]).toDouble()
        val t = if (seg <= 0.0) 0.0 else (alongM - cum[i - 1]) / seg
        return LatLng(
            lats[i - 1] + (lats[i] - lats[i - 1]) * t,
            lngs[i - 1] + (lngs[i] - lngs[i - 1]) * t,
        )
    }

    /**
     * 按沿线里程切两段（S31 乘车段灰线/未走线双线；纯函数）：
     * first = 起点→沿线顶点（累计弧长递增）→切点收尾，second = 切点→末点。
     * 无几何（<2 点）时整段归 second。
     *
     * 2026-11-30 P2 根因修复：旧实现把插值切点 mid 插在 done 第二位
     * （[p0, mid, p1…pk]），画线先从段起点直线甩到当前位置再折返重描——真机 9926
     * 「绿针直连蓝点 + 三角折返灰线」即此乱序。改成切点收尾后 done 严格沿线递增；
     * 切点恰落顶点（cum[k]==a）时该顶点与 mid 重合，去重避免零长尾段。
     */
    fun splitAt(alongM: Float): Pair<List<LatLng>, List<LatLng>> {
        if (n < 2) return emptyList<LatLng>() to pointsAsLatLng()
        val a = alongM.coerceIn(0f, totalMeters)
        if (a <= 0f) return emptyList<LatLng>() to pointsAsLatLng()
        if (a >= totalMeters) return pointsAsLatLng() to emptyList()
        val mid = pointAt(a)
        val done = mutableListOf(LatLng(lats[0], lngs[0]))
        val rest = mutableListOf(mid)
        var midAtVertex = false
        for (i in 1 until n) {
            val v = LatLng(lats[i], lngs[i])
            if (cum[i] <= a) {
                done.add(v)
                if (cum[i] == a) midAtVertex = true
            } else {
                rest.add(v)
            }
        }
        if (!midAtVertex) done.add(mid)
        return done to rest
    }

    private fun pointsAsLatLng(): List<LatLng> = (0 until n).map { LatLng(lats[it], lngs[it]) }

    companion object {
        private const val EARTH_R = 6371000.0
    }
}
