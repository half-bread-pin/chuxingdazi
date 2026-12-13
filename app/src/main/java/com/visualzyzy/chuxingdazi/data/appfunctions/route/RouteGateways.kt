package com.visualzyzy.chuxingdazi.data.appfunctions.route

import android.content.Context
import com.tencent.tencentmap.mapsdk.maps.model.LatLng
import com.visualzyzy.chuxingdazi.data.appfunctions.common.readOrDefault
import com.visualzyzy.chuxingdazi.data.prefs.Prefs
import com.visualzyzy.chuxingdazi.data.tencent.RoutePlanner
import com.visualzyzy.chuxingdazi.data.tencent.RouteScheme
import com.visualzyzy.chuxingdazi.data.tencent.TravelMode
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.first

/**
 * 算路引擎的可替换边界。
 *
 * 生产实现委托 [RoutePlanner]；单测注入假实现即可覆盖各模式、失败与城市/出发时刻传递，
 * 不需要真实网络。接口不引用 `androidx.appfunctions`。
 */
interface RoutePlanningGateway {

    /**
     * 规划路线。`departureEpochSec` 只对公交生效（秒级时间戳），其它方式传 null。
     * 失败时抛 [com.visualzyzy.chuxingdazi.data.tencent.RoutePlanException] 或其它异常。
     */
    suspend fun plan(
        mode: TravelMode,
        origin: LatLng,
        destination: LatLng,
        wayPoints: List<LatLng>,
        city: String,
        departureEpochSec: Long?,
    ): List<RouteScheme>
}

/** 「上次使用的城市」来源；生产实现读 [Prefs.lastCity] 的首值。 */
fun interface RouteLastCitySource {
    suspend fun lastCity(): String?
}

/** 生产实现：腾讯路线规划（公交走 `planTransit`，其余走 `plan`）。 */
@Singleton
class TencentRoutePlanningGateway @Inject constructor(
    @ApplicationContext private val context: Context,
) : RoutePlanningGateway {

    override suspend fun plan(
        mode: TravelMode,
        origin: LatLng,
        destination: LatLng,
        wayPoints: List<LatLng>,
        city: String,
        departureEpochSec: Long?,
    ): List<RouteScheme> = if (mode == TravelMode.TRANSIT) {
        RoutePlanner.planTransit(
            context = context,
            origin = origin,
            destination = destination,
            wayPoints = wayPoints,
            city = city,
            departureEpochSec = departureEpochSec,
        )
    } else {
        RoutePlanner.plan(
            context = context,
            mode = mode,
            origin = origin,
            destination = destination,
            wayPoints = wayPoints,
            city = city,
        )
    }
}

/** 生产实现：取 DataStore 里最近一次搜索/定位所在城市的首值；读取失败按「没有」处理，取消照常上抛。 */
@Singleton
class PrefsRouteLastCitySource @Inject constructor(
    @ApplicationContext private val context: Context,
) : RouteLastCitySource {

    override suspend fun lastCity(): String? =
        readOrDefault(null) { Prefs.lastCity(context).first() }
}
