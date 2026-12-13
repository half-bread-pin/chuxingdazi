package com.visualzyzy.chuxingdazi.data.appfunctions.model

import androidx.appfunctions.AppFunctionInstruction
import androidx.appfunctions.AppFunctionSerializable
import androidx.appfunctions.AppFunctionStringValueConstraint
import java.time.Instant

/**
 * 算路起终点与途经点的统一端点表示；`RouteAppOperations.resolveNode` 将其解析为坐标与名称，
 * placeId 走点位库读取，坐标端点校验范围与成对性。
 */
@AppFunctionInstruction("路线端点；placeId 与 lat/lng 二选一，同给报 1001。")
@AppFunctionSerializable(isDescribedByKDoc = false)
data class PlaceRef(
    @property:AppFunctionInstruction("与 lat/lng 互斥")
    val placeId: String? = null,
    @property:AppFunctionInstruction("GCJ02 纬度 -90..90；须配对")
    val lat: Double? = null,
    @property:AppFunctionInstruction("GCJ02 经度 -180..180；须配对")
    val lng: Double? = null,
)

/**
 * `planRoute` 的入参；`RouteAppOperations.planRoute` 归一 mode、解析端点与公交城市后调用路线网关，
 * 并把完整方案与请求快照写入 `RoutePlanStore`。
 */
@AppFunctionInstruction("算路参数。")
@AppFunctionSerializable(isDescribedByKDoc = false)
data class PlanRouteParams(
    @property:AppFunctionInstruction("必填；仅大写标准值，见枚举")
    @property:AppFunctionStringValueConstraint(enumValues = ["DRIVING", "WALKING", "BIKING", "TRANSIT"])
    val mode: String?,
    @property:AppFunctionInstruction("必填；placeId 或坐标")
    val origin: PlaceRef?,
    @property:AppFunctionInstruction("必填；placeId 或坐标")
    val destination: PlaceRef?,
    @property:AppFunctionInstruction("最多 15 个，按顺序不重排")
    val wayPoints: List<PlaceRef>? = null,
    @property:AppFunctionInstruction("仅公交，缺失自动推断")
    val city: String? = null,
    @property:AppFunctionInstruction("仅公交生效，Instant 对象")
    val departureAt: Instant? = null,
)

/**
 * 路线段摘要；由 `RouteStepInfo.toRouteStepSummary()` 从 SDK 段数据映射，
 * 经 `RouteSchemeSummary.steps` 在算路与导航准备结果中复用。
 */
@AppFunctionInstruction("段摘要。")
@AppFunctionSerializable(isDescribedByKDoc = false)
data class RouteStepSummary(
    @property:AppFunctionInstruction("段类型；取值见枚举")
    @property:AppFunctionStringValueConstraint(enumValues = ["WALK", "DRIVE", "BIKE", "BUS", "SUBWAY"])
    val kind: String,
    @property:AppFunctionInstruction("线路名；多候选 A/B/C，非公交 null")
    val lineTitle: String?,
    @property:AppFunctionInstruction("行进方向；非公交 null")
    val directionText: String?,
    @property:AppFunctionInstruction("站数；非公交/缺失 null")
    val stationCount: Int?,
    @property:AppFunctionInstruction("上车站；非公交 null")
    val boardName: String?,
    @property:AppFunctionInstruction("下车站；非公交 null")
    val alightName: String?,
    @property:AppFunctionInstruction("地铁进站口；非地铁/换乘 null")
    val boardExit: String?,
    @property:AppFunctionInstruction("地铁出站口；非地铁/换乘 null")
    val alightExit: String?,
    @property:AppFunctionInstruction("该段距离，单位米")
    val distanceM: Int,
    @property:AppFunctionInstruction("该段耗时，单位秒")
    val durationSec: Int,
    @property:AppFunctionInstruction("票价，元（≤1 位小数）；可空")
    val fareYuan: Double?,
    @property:AppFunctionInstruction("true=无公交降级为步行")
    val degraded: Boolean,
    @property:AppFunctionInstruction("运行状态；可空，取值见枚举")
    @property:AppFunctionStringValueConstraint(enumValues = ["NORMAL", "MAY_MISS_LAST", "NOT_STARTED", "STOPPED"])
    val runningStatus: String?,
)

/**
 * 路线方案摘要；由 `RouteSummaryMapper` 从 SDK 的 `RouteScheme` 纯映射，
 * `planRoute` 与 `prepareNavigation` 共用同一份字段口径。
 */
@AppFunctionInstruction("方案摘要。")
@AppFunctionSerializable(isDescribedByKDoc = false)
data class RouteSchemeSummary(
    @property:AppFunctionInstruction("从 0 开始；选方案用")
    val schemeIndex: Int,
    @property:AppFunctionInstruction("总耗时，单位秒")
    val durationSec: Int,
    @property:AppFunctionInstruction("总距离，单位米")
    val distanceM: Int,
    @property:AppFunctionInstruction("票价和，元；全无票 null")
    val fareYuan: Double?,
    @property:AppFunctionInstruction("红绿灯数；仅驾车可空")
    val lightNum: Int?,
    @property:AppFunctionInstruction("按行进顺序的段链")
    val steps: List<RouteStepSummary>,
)

/**
 * `planRoute` 的返回体；完整方案与请求快照只留在 `RoutePlanStore`，
 * 本类型回传私有句柄、方案摘要与警示。
 */
@AppFunctionInstruction("算路结果。")
@AppFunctionSerializable(isDescribedByKDoc = false)
data class RoutePlanResult(
    @property:AppFunctionInstruction("私有句柄；30 分钟有效")
    val routePlanId: String,
    @property:AppFunctionInstruction("句柄失效时刻（Instant）")
    val expiresAt: Instant,
    @property:AppFunctionInstruction("生效模式；仅大写标准值，见枚举")
    @property:AppFunctionStringValueConstraint(enumValues = ["DRIVING", "WALKING", "BIKING", "TRANSIT"])
    val mode: String,
    @property:AppFunctionInstruction("方案摘要 1~3 个")
    val schemes: List<RouteSchemeSummary>,
    @property:AppFunctionInstruction("降级/断链警示；可为空")
    val warnings: List<String>,
)

/**
 * `prepareNavigation` 的入参；`NavigationAppOperations` 据此读取方案句柄、校验方案序号，
 * 并驱动权限、公交确认与交接创建分支。
 */
@AppFunctionInstruction("准备导航参数。")
@AppFunctionSerializable(isDescribedByKDoc = false)
data class PrepareNavigationParams(
    @property:AppFunctionInstruction("必填；planRoute 句柄，30 分钟")
    val routePlanId: String?,
    @property:AppFunctionInstruction("必填；方案序号从 0 起")
    val schemeIndex: Int?,
    @property:AppFunctionInstruction("公交断链/降级首次不传")
    val confirmationToken: String? = null,
)

/**
 * `openNavigationEntry` 的入参；`NavigationAppOperations` 用 handoffId 校验交接状态并现造导航入口 PendingIntent。
 */
@AppFunctionInstruction("导航入口参数。")
@AppFunctionSerializable(isDescribedByKDoc = false)
data class OpenNavigationEntryParams(
    @property:AppFunctionInstruction("必填；同次 prepareNavigation 的 READY")
    val handoffId: String?,
)

/**
 * `prepareNavigation` 的状态信封；`NavigationAppOperations` 按权限、确认与交接结果
 * 填充 handoffId、缺失权限、方案摘要与确认 token。
 */
@AppFunctionInstruction("准备导航结果信封。")
@AppFunctionSerializable(isDescribedByKDoc = false)
data class PrepareNavigationResult(
    @property:AppFunctionInstruction("状态信封；取值见枚举")
    @property:AppFunctionStringValueConstraint(enumValues = ["READY", "REQUIRES_PERMISSION", "REQUIRES_CONFIRMATION"])
    val status: String,
    @property:AppFunctionInstruction("仅 READY 有值；交接口令")
    val handoffId: String?,
    @property:AppFunctionInstruction("缺权限列表；缺失时用授权入口")
    val missingPermissions: List<String>,
    @property:AppFunctionInstruction("READY 时的方案摘要")
    val scheme: RouteSchemeSummary?,
    @property:AppFunctionInstruction("警示与影响说明，可为空")
    val warnings: List<String>,
    @property:AppFunctionInstruction("仅确认态有值；2 分钟一次性")
    val confirmationToken: String?,
)
