package com.visualzyzy.chuxingdazi.data.tencent

import com.tencent.lbssearch.`object`.result.TransitResultObject
import com.tencent.tencentmap.mapsdk.maps.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 缺坐标的站不进站序（审查 #6）：坐标缺失或落在 (0,0) 附近（|lat|<1 或 |lng|<1）的站
 * 解析期直接剔除，避免 (0,0) 被当成导航起终点/钳到折线端点；服务端真实站数不受影响。
 */
class TransitStationFilterTest {

    private fun station(title: String?, latLng: LatLng?): TransitResultObject.Station =
        TransitResultObject.Station().apply {
            this.title = title
            this.latLng = latLng
        }

    private fun entry(title: String?): TransitResultObject.GetOnOrOff =
        TransitResultObject.GetOnOrOff().apply { this.title = title }

    private fun transitStep(vararg stations: TransitResultObject.Station): TransitResultObject.Transit {
        val line = TransitResultObject.Line().apply {
            title = "地铁5号线"
            vehicle = "SUBWAY"
            station_count = 5
            distance = 2100f
            duration = 6f
            geton = entry("成林道")
            getoff = entry("金钟河大街")
            polyline = listOf(LatLng(10.0, 10.0), LatLng(10.1, 10.1))
            running_status = 300
            this.stations = stations.toList()
        }
        return TransitResultObject.Transit().apply {
            mode = "TRANSIT"
            lines = listOf(line)
        }
    }

    private fun route(vararg segments: TransitResultObject.Segment) = TransitResultObject.Route().apply {
        duration = 30
        distance = 5000f
        steps = segments.toList()
    }

    @Test
    fun stationsWithoutUsableCoordinatesAreDropped() {
        val scheme = RoutePlanner.buildTransitScheme(
            route(
                transitStep(
                    station("成林道", LatLng(39.10, 117.10)),
                    station("无坐标", null),
                    station("零点站", LatLng(0.0, 0.0)),
                    station("半零站", LatLng(0.5, 117.10)),
                    station("金钟河大街", LatLng(39.20, 117.20)),
                ),
            ),
        )
        val step = scheme.steps.first()
        assertEquals(listOf("成林道", "金钟河大街"), step.stations.map { it.name })
        // 服务端真实站数原样保留（等车卡/地铁卡「坐 N 站」不缩水）
        assertEquals(5, step.stationCount)
    }

    @Test
    fun blankTitleStationIsDroppedEvenWithCoordinates() {
        val scheme = RoutePlanner.buildTransitScheme(
            route(
                transitStep(
                    station(" ", LatLng(39.10, 117.10)),
                    station("成林道", LatLng(39.20, 117.20)),
                ),
            ),
        )
        assertEquals(listOf("成林道"), scheme.steps.first().stations.map { it.name })
    }

    @Test
    fun allStationsInvalidLeavesEmptySequence() {
        val scheme = RoutePlanner.buildTransitScheme(
            route(
                transitStep(
                    station("无坐标", null),
                    station("零点站", LatLng(0.0, 0.0)),
                ),
            ),
        )
        assertEquals(0, scheme.steps.first().stations.size)
        assertEquals(5, scheme.steps.first().stationCount)
    }
}
