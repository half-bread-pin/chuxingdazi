package com.visualzyzy.chuxingdazi.data.appfunctions.route

import com.tencent.tencentmap.mapsdk.maps.model.LatLng
import com.visualzyzy.chuxingdazi.data.appfunctions.common.AppFunctionFailure
import com.visualzyzy.chuxingdazi.data.appfunctions.common.AppFunctionWriteGate
import com.visualzyzy.chuxingdazi.data.appfunctions.domain.ReverseGeocodeGateway
import com.visualzyzy.chuxingdazi.data.appfunctions.model.PlaceRef
import com.visualzyzy.chuxingdazi.data.appfunctions.model.PlanRouteParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.RoutePlanResult
import com.visualzyzy.chuxingdazi.data.repo.PlaceRepository
import com.visualzyzy.chuxingdazi.data.tencent.RoutePlanException
import com.visualzyzy.chuxingdazi.data.tencent.RouteScheme
import com.visualzyzy.chuxingdazi.data.tencent.TravelMode
import java.time.Instant
import java.util.Locale
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 路线域的应用服务：把 `planRoute` 的入参规范化为一次真实算路，并把完整方案落进
 * 应用私有存储，只把摘要与句柄返回给智能体。
 *
 * 约定与其它域一致：不引用 `androidx.appfunctions`，只抛内部 [AppFunctionFailure]；
 * 算路与逆地理都走可替换网关（生产腾讯实现），因此单测不会连真实网络。
 *
 * 关键口径：
 * - `mode` 只接受 DRIVING/WALKING/BIKING/TRANSIT（大小写不敏感），`RIDING` 一律拒绝；
 * - 途经点超过 15 个在解析点位之前立即失败，不依赖 SDK 的 `take(15)`；
 * - `PlaceRef` 给 `placeId` 时现场读取坐标与名称，且拒绝同时给坐标；否则必须成对给坐标；
 * - 公交城市固定按「显式 city → 起点已存点位 city → 上次使用城市 → 起点逆地理 → 报错索取」
 *   解析，绝不默认「全国」；非公交按 UI 的「全国」口径；
 * - `departureAt` 只在公交边界转成秒级时间戳，非公交忽略；
 * - 返回 1~3 个不含几何的方案摘要；完整方案（含坐标）只留在 [RoutePlanStore]。
 */
class RouteAppOperations @Inject constructor(
    private val placeRepository: PlaceRepository,
    private val routeGateway: RoutePlanningGateway,
    private val reverseGeocodeGateway: ReverseGeocodeGateway,
    private val lastCitySource: RouteLastCitySource,
    private val store: RoutePlanStore,
) {

    /**
     * 按出行方式算路。
     *
     * 详细边界见入口 KDoc；这里负责参数归一、城市解析、摘要映射与落盘。算路失败不在内部
     * 压成空方案——空结果与异常都映射为 `INTERNAL`，只有真正拿到方案才返回成功。
     */
    suspend fun planRoute(params: PlanRouteParams): RoutePlanResult {
        val mode = resolveMode(params.mode)

        // 途经点数量在解析点位之前就拒绝：不读库、不发起任何请求。
        val rawWayPoints = params.wayPoints.orEmpty()
        if (rawWayPoints.size > MAX_WAYPOINTS) {
            throw AppFunctionFailure.limitExceeded("途经点最多 $MAX_WAYPOINTS 个；请把途经点减到 $MAX_WAYPOINTS 个以内重试")
        }
        // 在读取点位/算路前记录清空代次，落盘前复核：算路期间发生过清空则拒写旧世代方案。
        val generation = store.generation

        val origin = resolveNode(params.origin, "起点")
        val destination = resolveNode(params.destination, "终点")
        val wayPoints = rawWayPoints.mapIndexed { index, ref ->
            resolveNode(ref, "途经点 ${index + 1}")
        }

        val city: String?
        val departureEpochSec: Long?
        if (mode == TravelMode.TRANSIT) {
            city = resolveTransitCity(params.city, origin)
            departureEpochSec = params.departureAt?.epochSecond
        } else {
            city = optionalText(params.city) ?: NATIONWIDE
            departureEpochSec = null
        }

        val schemes = try {
            withTimeout(ROUTE_PLAN_TIMEOUT_MS) {
                routeGateway.plan(
                    mode = mode,
                    origin = LatLng(origin.lat, origin.lng),
                    destination = LatLng(destination.lat, destination.lng),
                    wayPoints = wayPoints.map { LatLng(it.lat, it.lng) },
                    city = city.orEmpty(),
                    departureEpochSec = departureEpochSec,
                )
            }
        } catch (timeout: TimeoutCancellationException) {
            throw AppFunctionFailure.internal("路线规划超时，请稍后重试", timeout)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: RoutePlanException) {
            throw AppFunctionFailure.internal(
                error.sdkMsg?.takeIf { it.isNotBlank() }
                    ?: error.message?.takeIf { it.isNotBlank() }
                    ?: "路线规划失败",
                error,
            )
        } catch (error: Exception) {
            throw AppFunctionFailure.internal("路线规划失败，请检查网络后重试", error)
        }

        if (schemes.isEmpty()) {
            throw AppFunctionFailure.internal("未能规划出路线，可能是距离过远或该方式不支持此路线")
        }
        val selected = schemes.take(if (mode == TravelMode.TRANSIT) MAX_TRANSIT_SCHEMES else 1)
        val warnings = buildWarnings(mode, selected)

        val request = StoredRouteRequest(
            mode = mode.name,
            origin = origin.toStored(),
            destination = destination.toStored(),
            wayPoints = wayPoints.map { it.toStored() },
            city = city,
            departureEpochSec = departureEpochSec,
        )
        val saved = try {
            AppFunctionWriteGate.withWriteAccess {
                if (store.generation != generation) {
                    throw AppFunctionFailure.elementNotFound("数据已清空，请重新规划")
                }
                store.save(request, selected, warnings, expectedGeneration = generation)
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (failure: AppFunctionFailure) {
            throw failure
        } catch (_: RoutePlanGenerationChangedException) {
            throw AppFunctionFailure.elementNotFound("数据已清空，请重新规划")
        } catch (error: Exception) {
            throw AppFunctionFailure.internal("算路结果保存失败", error)
        }

        return RoutePlanResult(
            routePlanId = saved.routePlanId,
            expiresAt = Instant.ofEpochMilli(saved.expiresAtEpochMs),
            mode = mode.name,
            schemes = selected.mapIndexed { index, scheme -> scheme.toRouteSchemeSummary(index) },
            warnings = warnings,
        )
    }

    // ---------------- 参数归一 ----------------

    private fun resolveMode(raw: String?): TravelMode {
        val value = raw?.trim()?.uppercase(Locale.US).orEmpty()
        if (value.isEmpty()) {
            throw AppFunctionFailure.invalidArgument(
                "mode 必填：DRIVING/WALKING/BIKING/TRANSIT",
            )
        }
        return when (value) {
            "DRIVING" -> TravelMode.DRIVING
            "WALKING" -> TravelMode.WALKING
            "BIKING" -> TravelMode.BIKING
            "TRANSIT" -> TravelMode.TRANSIT
            else -> throw AppFunctionFailure.invalidArgument(
                "mode 只接受 DRIVING/WALKING/BIKING/TRANSIT，收到 $value；请传大写标准值之一",
            )
        }
    }

    /**
     * 端点解析：`placeId` 与坐标互斥；`placeId` 走库读取，坐标必须成对且合法。
     *
     * `name` 只用于落盘后的请求快照与准备导航展示（不会回传给算路），点位名称来自数据库，
     * 坐标型端点使用坐标文本。
     */
    private suspend fun resolveNode(ref: PlaceRef?, field: String): ResolvedNode {
        if (ref == null) {
            throw AppFunctionFailure.invalidArgument("$field 必填；请提供 placeId 或成对 lat/lng")
        }
        val placeId = ref.placeId?.trim().orEmpty()
        val hasLat = ref.lat != null
        val hasLng = ref.lng != null

        if (placeId.isNotEmpty()) {
            if (hasLat || hasLng) {
                throw AppFunctionFailure.invalidArgument("$field 的 placeId 与坐标不能同时提供；二选一：只给 placeId，或只给成对 lat/lng")
            }
            val place = placeRepository.getById(placeId)
                ?: throw AppFunctionFailure.elementNotFound("$field 点位不存在；请先调用 getPlaceDetails 确认 placeId 是否最新（可能已被删除）")
            return ResolvedNode(
                name = place.name,
                lat = requireLatitude(place.lat, field),
                lng = requireLongitude(place.lng, field),
                storedCity = optionalText(place.city),
            )
        }

        if (hasLat != hasLng) {
            throw AppFunctionFailure.invalidArgument("$field 坐标必须成对提供；请同时提供 lat 与 lng，或只给 placeId")
        }
        if (!hasLat) {
            throw AppFunctionFailure.invalidArgument("$field 必须提供 placeId 或成对坐标；二选一")
        }
        val lat = requireLatitude(ref.lat, field)
        val lng = requireLongitude(ref.lng, field)
        return ResolvedNode(
            name = String.format(Locale.US, "%.5f,%.5f", lat, lng),
            lat = lat,
            lng = lng,
            storedCity = null,
        )
    }

    private fun requireLatitude(value: Double?, field: String): Double {
        val latitude = value ?: throw AppFunctionFailure.invalidArgument("$field 坐标必须成对提供；请同时提供 lat 与 lng，或只给 placeId")
        if (!latitude.isFinite() || latitude < -90.0 || latitude > 90.0) {
            throw AppFunctionFailure.invalidArgument("$field 纬度必须是 -90 到 90 之间的有限数")
        }
        return latitude
    }

    private fun requireLongitude(value: Double?, field: String): Double {
        val longitude = value ?: throw AppFunctionFailure.invalidArgument("$field 坐标必须成对提供；请同时提供 lat 与 lng，或只给 placeId")
        if (!longitude.isFinite() || longitude < -180.0 || longitude > 180.0) {
            throw AppFunctionFailure.invalidArgument("$field 经度必须是 -180 到 180 之间的有限数")
        }
        return longitude
    }

    /**
     * 公交城市解析（固定顺序，缺一不可跳过后续）：
     * 显式 city → 起点已存点位 city → 上次使用城市 → 起点逆地理 city → 报错索取 city。
     *
     * 逆地理失败（含网络异常、超时）按「拿不到」处理，继续走到最后的索取 city；协程取消原样上抛。
     */
    private suspend fun resolveTransitCity(explicit: String?, origin: ResolvedNode): String {
        optionalText(explicit)?.let { return it }
        origin.storedCity?.let { return it }

        val lastCity = try {
            lastCitySource.lastCity()
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            null
        }
        optionalText(lastCity)?.let { return it }

        val info = try {
            withTimeoutOrNull(TRANSIT_CITY_GEOCODE_TIMEOUT_MS) {
                reverseGeocodeGateway.reverse(origin.lat, origin.lng)
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            null
        }
        optionalText(info?.city)?.let { return it }

        throw AppFunctionFailure.invalidArgument(
            "公交算路需要城市：请提供 city（起点所在城市）",
        )
    }

    private fun optionalText(value: String?): String? =
        value?.trim()?.takeIf { it.isNotEmpty() }

    // ---------------- 警示 ----------------

    /**
     * 只读警示：断链段号（1 基）与运营状态。多方案时加「方案 N：」前缀，避免歧义。
     * 非公交永远没有警示。
     */
    private fun buildWarnings(mode: TravelMode, schemes: List<RouteScheme>): List<String> {
        if (mode != TravelMode.TRANSIT) return emptyList()
        val warnings = LinkedHashSet<String>()
        schemes.forEachIndexed { index, scheme ->
            val prefix = if (schemes.size > 1) "方案 ${index + 1}：" else ""
            if (scheme.transitLegFailures.isNotEmpty()) {
                val legs = scheme.transitLegFailures
                    .map { it + 1 }
                    .distinct()
                    .sorted()
                    .joinToString("、")
                warnings += "${prefix}第 $legs 段无公交，已用步行替代（断链）"
            }
            val statuses = scheme.steps.mapNotNull { it.runningStatus }.toSet()
            if (301 in statuses) warnings += "${prefix}部分公交线路可能错过末班车"
            if (302 in statuses) warnings += "${prefix}部分公交线路首班未发"
            if (303 in statuses) warnings += "${prefix}部分公交线路停运"
        }
        return warnings.toList()
    }

    private data class ResolvedNode(
        val name: String,
        val lat: Double,
        val lng: Double,
        val storedCity: String?,
    ) {
        fun toStored() = StoredRouteNode(name = name, lat = lat, lng = lng)
    }

    private companion object {
        const val MAX_WAYPOINTS = 15
        const val MAX_TRANSIT_SCHEMES = 3
        const val NATIONWIDE = "全国"
        const val ROUTE_PLAN_TIMEOUT_MS = 30_000L
        const val TRANSIT_CITY_GEOCODE_TIMEOUT_MS = 8_000L
    }
}
