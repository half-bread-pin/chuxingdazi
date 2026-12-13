package com.visualzyzy.chuxingdazi.data.appfunctions.model

import androidx.appfunctions.AppFunctionInstruction
import androidx.appfunctions.AppFunctionSerializable
import androidx.appfunctions.AppFunctionStringValueConstraint
import java.time.LocalDateTime
import kotlinx.serialization.Serializable

/**
 * searchPlaces 的入参；由 PlaceAppOperations 解析 keyword、city 与 limit 后调用地点联想网关，不访问本地库。
 */
@AppFunctionInstruction("地点搜索参数。")
@AppFunctionSerializable(isDescribedByKDoc = false)
data class SearchPlacesParams(
    @property:AppFunctionInstruction("必填；trim 非空")
    val keyword: String?,
    @property:AppFunctionInstruction("省略/空白=全国")
    val city: String? = null,
    @property:AppFunctionInstruction("省略或 0=20，1..20")
    val limit: Int? = null,
)

/**
 * searchPlaces 将上游 SuggestionItem 映射为该类型；有效坐标同时回填 lat/lng，否则两者置空且 selectable=false。
 */
@AppFunctionInstruction("搜索候选。")
@AppFunctionSerializable(isDescribedByKDoc = false)
data class PlaceCandidate(
    @property:AppFunctionInstruction("候选名称，非空")
    val name: String,
    @property:AppFunctionInstruction("详细地址；未回传 null")
    val address: String?,
    @property:AppFunctionInstruction("城市；未回传 null")
    val city: String?,
    @property:AppFunctionInstruction("区县；未回传 null")
    val district: String?,
    @property:AppFunctionInstruction("标签；未回传 null")
    val tag: String?,
    @property:AppFunctionInstruction("服务商 POI 标识，可空")
    val poiUid: String?,
    @property:AppFunctionInstruction("GCJ02 纬度；缺失/非法 null")
    val lat: Double?,
    @property:AppFunctionInstruction("GCJ02 经度；缺失/非法 null")
    val lng: Double?,
    @property:AppFunctionInstruction("true 才可用于 addPlace")
    val selectable: Boolean,
)

/**
 * searchPlaces 的返回；items 截断到 limit，total 保留上游候选总数，仅用于接口回传、不落库。
 */
@AppFunctionInstruction("地点搜索返回。")
@AppFunctionSerializable(isDescribedByKDoc = false)
data class SearchPlacesResult(
    @property:AppFunctionInstruction("本次候选，≤limit 条")
    val items: List<PlaceCandidate>,
    @property:AppFunctionInstruction("候选总数（可能大于 items.size），≥0")
    val total: Int,
    @property:AppFunctionInstruction("上游多于 limit 被截断")
    val truncated: Boolean,
)

/**
 * addPlace 的入参；requestId 与规范化参数摘要供 RequestLedger 重放判定，其余字段在账本事务内校验并写入 PlaceEntity。
 */
@AppFunctionInstruction("新建点位参数。")
@AppFunctionSerializable(isDescribedByKDoc = false)
data class AddPlaceParams(
    @property:AppFunctionInstruction("必填；同次重试复用，新对象换新值")
    val requestId: String?,
    @property:AppFunctionInstruction("必填；≤40 汉字宽，截断")
    val name: String?,
    @property:AppFunctionInstruction("必填 GCJ02 纬度 -90..90")
    val lat: Double?,
    @property:AppFunctionInstruction("必填 GCJ02 经度 -180..180")
    val lng: Double?,
    @property:AppFunctionInstruction("≤200 汉字宽，超长 1001")
    val address: String? = null,
    @property:AppFunctionInstruction("省略/空白=其他，非空须存在")
    val categoryId: String? = null,
    @property:AppFunctionInstruction("≤128 字符")
    val poiUid: String? = null,
    @property:AppFunctionInstruction("空白=未提供；≤500 汉字宽")
    val note: String? = null,
    @property:AppFunctionInstruction("去重校验存在，省略=空")
    val listIds: List<String>? = null,
)

/**
 * @Serializable 供账本/备份回放；由 PlaceEntity.toSummary 生成，分类名由调用方按当前分类表注入。
 */
@AppFunctionInstruction("点位摘要。")
@AppFunctionSerializable(isDescribedByKDoc = false)
@Serializable
data class PlaceSummary(
    @property:AppFunctionInstruction("稳定 id；点位")
    val placeId: String,
    @property:AppFunctionInstruction("点位名称，非空")
    val name: String,
    @property:AppFunctionInstruction("详细地址；未填 null")
    val address: String?,
    @property:AppFunctionInstruction("分类 id；对账基准")
    val categoryId: String,
    @property:AppFunctionInstruction("分类名；缺失时「未知分类」")
    val categoryName: String,
    @property:AppFunctionInstruction("GCJ02 纬度 -90..90")
    val lat: Double,
    @property:AppFunctionInstruction("GCJ02 经度 -180..180")
    val lng: Double,
    @property:AppFunctionInstruction("布尔；已到访")
    val visited: Boolean,
    @property:AppFunctionInstruction("到访时间，Unix 毫秒；未到访 null")
    val visitedAt: Long?,
    @property:AppFunctionInstruction("Unix 毫秒；updatePlace 来源")
    val updatedAt: Long,
)

/**
 * addPlace 的返回并作为 RequestLedger 账本结果序列化保存；携带落库后的 PlaceSummary 与实际写入的清单 id。
 */
@AppFunctionInstruction("新建点位结果。")
@AppFunctionSerializable(isDescribedByKDoc = false)
@Serializable
data class AddPlaceResult(
    @property:AppFunctionInstruction("落库点位，含真实 id 与版本")
    val place: PlaceSummary,
    @property:AppFunctionInstruction("名称是否被截断")
    val nameTruncated: Boolean,
    @property:AppFunctionInstruction("实际写入清单关系")
    val listIds: List<String>,
)

/**
 * getPlaces 的入参；经 Paging.resolve 归一 offset/limit，过滤条件与分页下推给 PlaceRepository.queryPage。
 */
@AppFunctionInstruction("点位列表查询参数。")
@AppFunctionSerializable(isDescribedByKDoc = false)
data class GetPlacesParams(
    @property:AppFunctionInstruction("仅按名称子串，ASCII 不分大小写")
    val nameKeyword: String? = null,
    @property:AppFunctionInstruction("须存在；过滤条件")
    val listId: String? = null,
    @property:AppFunctionInstruction("须存在；过滤条件")
    val categoryId: String? = null,
    @property:AppFunctionInstruction("null=不过滤")
    val visited: Boolean? = null,
    @property:AppFunctionInstruction("起始位置；省略=0，负数非法")
    val offset: Int? = null,
    @property:AppFunctionInstruction("每页条数；省略或 0=50，1..200")
    val limit: Int? = null,
)

/**
 * getPlaces 的返回；从仓储分页结果映射当前页摘要，并回传生效的 offset/limit 与是否还有下一页。
 */
@AppFunctionInstruction("点位分页结果。")
@AppFunctionSerializable(isDescribedByKDoc = false)
data class PlacePage(
    @property:AppFunctionInstruction("当前页点位摘要")
    val items: List<PlaceSummary>,
    @property:AppFunctionInstruction("过滤后全量点数，非本页")
    val total: Int,
    @property:AppFunctionInstruction("本次生效起始位置")
    val offset: Int,
    @property:AppFunctionInstruction("本次生效每页条数")
    val limit: Int,
    @property:AppFunctionInstruction("是否还有下一页")
    val hasMore: Boolean,
)

/**
 * getPlaceDetails 的入参；scheduleScope 规范化大写后决定是否包含已结束的安排。
 */
@AppFunctionInstruction("点位详情查询参数。")
@AppFunctionSerializable(isDescribedByKDoc = false)
data class GetPlaceDetailsParams(
    @property:AppFunctionInstruction("必填；目标点位 id")
    val placeId: String?,
    @property:AppFunctionInstruction("省略=UPCOMING；仅大写标准值，见枚举")
    @property:AppFunctionStringValueConstraint(enumValues = ["UPCOMING", "ALL"])
    val scheduleScope: String? = null,
)

/**
 * PlaceDetails 中每个所属清单的引用；由 placeRepository.listsOfPlace 的行映射，仅回传 id、名称与颜色。
 */
@AppFunctionInstruction("清单引用摘要。")
@AppFunctionSerializable(isDescribedByKDoc = false)
data class ListRefSummary(
    @property:AppFunctionInstruction("清单稳定 id")
    val listId: String,
    @property:AppFunctionInstruction("清单名称，非空")
    val name: String,
    @property:AppFunctionInstruction("#RRGGBB；null=默认灰")
    val colorHex: String?,
)

/**
 * PlaceDetails.fields 的单项；由 FieldDef 与 FieldValuesCodec 解码出的值渲染出展示文本。
 */
@AppFunctionInstruction("点位字段展示值。")
@AppFunctionSerializable(isDescribedByKDoc = false)
data class PlaceFieldValue(
    @property:AppFunctionInstruction("字段键；稳定")
    val key: String,
    @property:AppFunctionInstruction("字段展示名，非空")
    val label: String,
    @property:AppFunctionInstruction("字段类型；取值见枚举")
    @property:AppFunctionStringValueConstraint(enumValues = ["TEXT", "NUMBER", "MONEY", "TIME_RANGE", "DATETIME", "TEL", "URL", "LONG_TEXT", "BUSINESS_HOURS"])
    val type: String,
    @property:AppFunctionInstruction("展示文本；null=无值")
    val valueText: String?,
)

/**
 * PlaceDetails.schedules 的单项；由 ScheduleWithTripRow 按 planDate 与起止分钟换算为本地 LocalDateTime。
 */
@AppFunctionInstruction("点位的一段的行程安排。")
@AppFunctionSerializable(isDescribedByKDoc = false)
data class PlaceSchedule(
    @property:AppFunctionInstruction("安排段稳定 id")
    val scheduleId: String,
    @property:AppFunctionInstruction("所属行程 id")
    val tripId: String,
    @property:AppFunctionInstruction("所属行程名称")
    val tripName: String,
    @property:AppFunctionInstruction("绝对开始时间，本地时区")
    val startAt: LocalDateTime,
    @property:AppFunctionInstruction("绝对结束时间，本地时区")
    val endAt: LocalDateTime,
    @property:AppFunctionInstruction("安排版本，Unix 毫秒")
    val updatedAt: Long,
)

/**
 * getPlaceDetails 与 updatePlace 的返回；buildDetails 汇总点位、清单、字段与按时间过滤并排序的安排，最多取 200 条。
 */
@AppFunctionInstruction("点位完整详情。")
@AppFunctionSerializable(isDescribedByKDoc = false)
data class PlaceDetails(
    @property:AppFunctionInstruction("点位摘要（含版本）")
    val place: PlaceSummary,
    @property:AppFunctionInstruction("备注；未填 null")
    val note: String?,
    @property:AppFunctionInstruction("所属清单，可为空")
    val lists: List<ListRefSummary>,
    @property:AppFunctionInstruction("字段模板值，后接自定义")
    val fields: List<PlaceFieldValue>,
    @property:AppFunctionInstruction("安排，按开始升序，≤200")
    val schedules: List<PlaceSchedule>,
    @property:AppFunctionInstruction("满足 scope 总数")
    val schedulesTotal: Int,
    @property:AppFunctionInstruction("超 200 条被截断")
    val schedulesTruncated: Boolean,
)

/**
 * updatePlace 的入参；非 null 字段视为待修改，note 用 SetFieldText 表达不改/清空/设为三态。
 */
@AppFunctionInstruction("修改点位参数。")
@AppFunctionSerializable(isDescribedByKDoc = false)
data class UpdatePlaceParams(
    @property:AppFunctionInstruction("必填；目标点位 id")
    val placeId: String?,
    @property:AppFunctionInstruction("必填正数；来自点位 updatedAt")
    val expectedUpdatedAt: Long?,
    @property:AppFunctionInstruction("null=不改，空白非法")
    val name: String? = null,
    @property:AppFunctionInstruction("三态（SetFieldText）；≤500 汉字宽")
    val note: SetFieldText? = null,
    @property:AppFunctionInstruction("null=不改，须存在")
    val categoryId: String? = null,
    @property:AppFunctionInstruction("null=不改，首次 true 记时")
    val visited: Boolean? = null,
)

/**
 * updatePlace 的返回；status 区分更新成功与版本冲突，均携带当前点位详情与最新 updatedAt。
 */
@AppFunctionInstruction("修改点位结果。")
@AppFunctionSerializable(isDescribedByKDoc = false)
data class UpdatePlaceResult(
    @property:AppFunctionInstruction("状态信封；取值见枚举")
    @property:AppFunctionStringValueConstraint(enumValues = ["APPLIED", "CONFLICT"])
    val status: String,
    @property:AppFunctionInstruction("APPLIED 落库后；CONFLICT 当前")
    val place: PlaceDetails,
    @property:AppFunctionInstruction("当前版本，Unix 毫秒")
    val currentUpdatedAt: Long,
    @property:AppFunctionInstruction("名称是否被截断")
    val nameTruncated: Boolean,
)

/**
 * reverseGeocode 的入参；经纬度经合法性校验后传给逆地理网关，不访问本地库。
 */
@AppFunctionInstruction("逆地理参数。")
@AppFunctionSerializable(isDescribedByKDoc = false)
data class ReverseGeocodeParams(
    @property:AppFunctionInstruction("必填 GCJ02 纬度 -90..90")
    val lat: Double?,
    @property:AppFunctionInstruction("必填 GCJ02 经度 -180..180")
    val lng: Double?,
)

/**
 * reverseGeocode 的返回；由网关结果映射，address 为空时回退为 semantic。
 */
@AppFunctionInstruction("逆地理结果。")
@AppFunctionSerializable(isDescribedByKDoc = false)
data class ReverseGeocodeResult(
    @property:AppFunctionInstruction("完整地址，非空")
    val address: String,
    @property:AppFunctionInstruction("推荐地址描述")
    val semantic: String,
    @property:AppFunctionInstruction("附近 POI；未回传 null")
    val poiName: String?,
    @property:AppFunctionInstruction("省；未回传为空串")
    val province: String,
    @property:AppFunctionInstruction("市；未回传为空串")
    val city: String,
    @property:AppFunctionInstruction("区；未回传为空串")
    val district: String,
)
