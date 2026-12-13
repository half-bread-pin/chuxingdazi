package com.visualzyzy.chuxingdazi.data.appfunctions.model

import androidx.appfunctions.AppFunctionInstruction
import androidx.appfunctions.AppFunctionSerializable
import androidx.appfunctions.AppFunctionStringValueConstraint
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.nullable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

/**
 * 由 `TripAppOperations.getTrips` 交给 `Paging.resolve` 归一化分页参数后查询。
 */
@AppFunctionInstruction("行程分页参数。")
@AppFunctionSerializable(isDescribedByKDoc = false)
data class GetTripsParams(
    @property:AppFunctionInstruction("起始位置；省略=0，负数非法")
    val offset: Int? = null,
    @property:AppFunctionInstruction("每页条数；省略或 0=50，1..200")
    val limit: Int? = null,
)

/**
 * 由 `TripEntity` 或分页行经 `toSummary` 映射；`updatedAt` 同时作为行程聚合版本供写入前比对。
 */
@AppFunctionInstruction("行程摘要。")
@AppFunctionSerializable(isDescribedByKDoc = false)
@Serializable
data class TripSummary(
    @property:AppFunctionInstruction("行程稳定 id")
    val tripId: String,
    @property:AppFunctionInstruction("行程名称，非空")
    val name: String,
    @property:AppFunctionInstruction("开始日；未定日期 null")
    @Serializable(with = NullableTripLocalDateSerializer::class)
    val startDate: LocalDate?,
    @property:AppFunctionInstruction("结束日；未定日期 null")
    @Serializable(with = NullableTripLocalDateSerializer::class)
    val endDate: LocalDate?,
    @property:AppFunctionInstruction("点位数，≥0")
    val placeCount: Int,
    @property:AppFunctionInstruction("安排段数，≥0")
    val scheduleCount: Int,
    @property:AppFunctionInstruction("物资已备数，≥0")
    val packingDone: Int,
    @property:AppFunctionInstruction("物资总数，≥0")
    val packingTotal: Int,
    @property:AppFunctionInstruction("Unix 毫秒；行程版本来源")
    val updatedAt: Long,
)

/**
 * `TripAppOperations.getTrips` 按分页结果组装当前页摘要、总数与生效分页参数。
 */
@AppFunctionInstruction("行程分页结果。")
@AppFunctionSerializable(isDescribedByKDoc = false)
data class TripPage(
    @property:AppFunctionInstruction("当前页行程摘要")
    val items: List<TripSummary>,
    @property:AppFunctionInstruction("全量行程数，非本页")
    val total: Int,
    @property:AppFunctionInstruction("本次生效起始位置")
    val offset: Int,
    @property:AppFunctionInstruction("本次生效每页条数")
    val limit: Int,
    @property:AppFunctionInstruction("是否还有下一页")
    val hasMore: Boolean,
)

/**
 * 入参由 `TripAppOperations.createTrip` 校验并计算参数摘要，经 `RequestLedger` 幂等创建行程。
 */
@AppFunctionInstruction("新建行程参数。")
@AppFunctionSerializable(isDescribedByKDoc = false)
data class CreateTripParams(
    @property:AppFunctionInstruction("必填；同次重试复用，新对象换新值")
    val requestId: String?,
    @property:AppFunctionInstruction("必填；≤20 汉字宽，截断")
    val name: String?,
    @property:AppFunctionInstruction("与 endDate 成对")
    val startDate: LocalDate? = null,
    @property:AppFunctionInstruction("不得早于 startDate")
    val endDate: LocalDate? = null,
    @property:AppFunctionInstruction("去重校验存在，省略=空")
    val initialPlaceIds: List<String>? = null,
)

/**
 * 由 `TripAppOperations.createTrip` 在账本事务内构造，并以 `CreateTripResult.serializer()` 写入请求账本。
 */
@AppFunctionInstruction("新建行程结果。")
@AppFunctionSerializable(isDescribedByKDoc = false)
@Serializable
data class CreateTripResult(
    @property:AppFunctionInstruction("落库行程，安排=0、物资 0/0")
    val trip: TripSummary,
    @property:AppFunctionInstruction("名称是否被截断")
    val nameTruncated: Boolean,
)

/**
 * `tripId` 由 `TripAppOperations.getTripDetails` 经 `requireId` 校验后用于加载行程。
 */
@AppFunctionInstruction("行程详情参数。")
@AppFunctionSerializable(isDescribedByKDoc = false)
data class GetTripDetailsParams(
    @property:AppFunctionInstruction("必填；目标行程 id")
    val tripId: String?,
)

/**
 * 由 `PlaceEntity` 经 `toTripPlaceSummary` 映射，`addedAt` 取自行程成员关系的加入时刻。
 */
@AppFunctionInstruction("行程点位摘要。")
@AppFunctionSerializable(isDescribedByKDoc = false)
data class TripPlaceSummary(
    @property:AppFunctionInstruction("点位稳定 id")
    val placeId: String,
    @property:AppFunctionInstruction("点位名称，非空")
    val name: String,
    @property:AppFunctionInstruction("分类 id")
    val categoryId: String,
    @property:AppFunctionInstruction("GCJ02 纬度 -90..90")
    val lat: Double,
    @property:AppFunctionInstruction("GCJ02 经度 -180..180")
    val lng: Double,
    @property:AppFunctionInstruction("加入时刻，Unix 毫秒")
    val addedAt: Long,
)

/**
 * 由 `ScheduleEntity` / `ScheduleWithPlaceRow` 经 `toScheduleSummary` 映射，将计划日与分钟偏移换算为 `LocalDateTime`；
 * 带 `@Serializable` 供嵌套在账本可序列化结果中回放。
 */
@AppFunctionInstruction("安排摘要。")
@AppFunctionSerializable(isDescribedByKDoc = false)
@Serializable
data class ScheduleSummary(
    @property:AppFunctionInstruction("安排段稳定 id")
    val scheduleId: String,
    @property:AppFunctionInstruction("所属行程 id")
    val tripId: String,
    @property:AppFunctionInstruction("关联点位 id")
    val placeId: String,
    @property:AppFunctionInstruction("关联点位名称")
    val placeName: String,
    @property:AppFunctionInstruction("绝对开始时间，本地时区")
    @Serializable(with = TripLocalDateTimeSerializer::class)
    val startAt: LocalDateTime,
    @property:AppFunctionInstruction("绝对结束时间，本地时区；跨天/跨多天为实际结束日时刻（单段最长 30 天）")
    @Serializable(with = TripLocalDateTimeSerializer::class)
    val endAt: LocalDateTime,
    @property:AppFunctionInstruction("该段版本，Unix 毫秒")
    val updatedAt: Long,
)

/**
 * `TripAppOperations.getTripDetails` 将截断后的安排按开始日分组后构造。
 */
@AppFunctionInstruction("单日安排。")
@AppFunctionSerializable(isDescribedByKDoc = false)
data class TripDaySchedules(
    @property:AppFunctionInstruction("开始日；跨天段归开始日")
    val day: LocalDate,
    @property:AppFunctionInstruction("当天安排，按开始升序")
    val segments: List<ScheduleSummary>,
)

/**
 * 由 `TripAppOperations.getTripDetails` 汇总行程摘要、点位、按天安排与待安排点位，安排最多保留 500 段。
 */
@AppFunctionInstruction("行程详情。")
@AppFunctionSerializable(isDescribedByKDoc = false)
data class TripDetails(
    @property:AppFunctionInstruction("行程摘要（含版本）")
    val trip: TripSummary,
    @property:AppFunctionInstruction("全部点位，按加入升序")
    val places: List<TripPlaceSummary>,
    @property:AppFunctionInstruction("按开始日分组，升序")
    val days: List<TripDaySchedules>,
    @property:AppFunctionInstruction("待安排点位，按加入升序")
    val unscheduled: List<TripPlaceSummary>,
    @property:AppFunctionInstruction("安排总段数（截断前）")
    val scheduleTotal: Int,
    @property:AppFunctionInstruction("超 500 段被截断")
    val scheduleTruncated: Boolean,
)

/**
 * 作为 `UpdateTripParams.dateRange` 的嵌套入参，由 `TripAppOperations.updateTrip` 校验两端齐全且结束不早于开始。
 */
@AppFunctionInstruction("日期区间；提供 dateRange 时两字段都必须有值，整体省略 dateRange 才表示不改日期。")
@AppFunctionSerializable(isDescribedByKDoc = false)
data class TripDateRange(
    @property:AppFunctionInstruction("新区间开始日；提供 dateRange 时必填")
    val startDate: LocalDate?,
    @property:AppFunctionInstruction("新区间结束日；提供 dateRange 时必填，不得早于 startDate")
    val endDate: LocalDate?,
)

/**
 * 入参由 `TripAppOperations.updateTrip` 校验版本与日期后，在写闸门内执行两阶段确认和版本化写入。
 */
@AppFunctionInstruction("修改行程参数。")
@AppFunctionSerializable(isDescribedByKDoc = false)
data class UpdateTripParams(
    @property:AppFunctionInstruction("必填；目标行程 id")
    val tripId: String?,
    @property:AppFunctionInstruction("必填正数；行程聚合版本")
    val expectedUpdatedAt: Long?,
    @property:AppFunctionInstruction("null=不改，≤20 汉字宽")
    val name: String? = null,
    @property:AppFunctionInstruction("null=不改，不能清空日期")
    val dateRange: TripDateRange? = null,
    @property:AppFunctionInstruction("越界危险变更时必填")
    val confirmationToken: String? = null,
)

/**
 * 由 `TripAppOperations.updateTrip` 的已应用、冲突与确认预览分支构造返回，状态值取 `STATUS_*` 常量。
 */
@AppFunctionInstruction("修改行程结果。")
@AppFunctionSerializable(isDescribedByKDoc = false)
data class UpdateTripResult(
    @property:AppFunctionInstruction("状态信封；取值见枚举")
    @property:AppFunctionStringValueConstraint(enumValues = ["APPLIED", "CONFLICT", "REQUIRES_CONFIRMATION"])
    val status: String,
    @property:AppFunctionInstruction("APPLIED=落库后；其它=当前")
    val trip: TripSummary,
    @property:AppFunctionInstruction("预计移回待安排段数")
    val affectedSegments: Int,
    @property:AppFunctionInstruction("APPLIED 时实际删除段数")
    val movedBackToUnscheduled: Int,
    @property:AppFunctionInstruction("仅确认态有值；2 分钟一次性")
    val confirmationToken: String?,
    @property:AppFunctionInstruction("名称是否被截断")
    val nameTruncated: Boolean,
)

/**
 * 入参点位集合由 `TripAppOperations.addPlacesToTrip` 去重并检查批量上限后交给仓储版本化写入。
 */
@AppFunctionInstruction("批量加入行程参数。")
@AppFunctionSerializable(isDescribedByKDoc = false)
data class AddPlacesToTripParams(
    @property:AppFunctionInstruction("必填；目标行程 id")
    val tripId: String?,
    @property:AppFunctionInstruction("去重后 ≤200 个，须存在")
    val placeIds: List<String>? = null,
)

/**
 * 由 `TripAppOperations.addPlacesToTrip` 依据 `addPlacesVersioned` 的新增计数与落库行程版本构造。
 */
@AppFunctionInstruction("批量加入行程结果。")
@AppFunctionSerializable(isDescribedByKDoc = false)
data class AddPlacesToTripResult(
    @property:AppFunctionInstruction("目标行程 id")
    val tripId: String,
    @property:AppFunctionInstruction("实际新增数")
    val added: Int,
    @property:AppFunctionInstruction("本已在行程数")
    val alreadyPresent: Int,
    @property:AppFunctionInstruction("落库后行程版本；无新增=原值")
    val tripUpdatedAt: Long,
)

/**
 * 入参由 `TripAppOperations.removePlaceFromTrip` 校验版本及成员关系，并用 `tripId`/`placeId` 计算确认绑定摘要。
 */
@AppFunctionInstruction("移出行程参数。")
@AppFunctionSerializable(isDescribedByKDoc = false)
data class RemovePlaceFromTripParams(
    @property:AppFunctionInstruction("必填；目标行程 id")
    val tripId: String?,
    @property:AppFunctionInstruction("必填；要移出点位 id")
    val placeId: String?,
    @property:AppFunctionInstruction("必填正数；行程聚合版本（非点位）")
    val expectedUpdatedAt: Long?,
    @property:AppFunctionInstruction("有安排时必填")
    val confirmationToken: String? = null,
)

/**
 * 由 `TripAppOperations.removePlaceFromTrip` 的已移出、已不存在、冲突与确认预览分支构造返回。
 */
@AppFunctionInstruction("移出行程结果。")
@AppFunctionSerializable(isDescribedByKDoc = false)
data class RemovePlaceFromTripResult(
    @property:AppFunctionInstruction("状态信封；取值见枚举")
    @property:AppFunctionStringValueConstraint(enumValues = ["APPLIED", "CONFLICT", "REQUIRES_CONFIRMATION", "ALREADY_ABSENT"])
    val status: String,
    @property:AppFunctionInstruction("目标行程 id")
    val tripId: String,
    @property:AppFunctionInstruction("目标点位 id")
    val placeId: String,
    @property:AppFunctionInstruction("级联删段数；预览=将删")
    val removedSchedules: Int,
    @property:AppFunctionInstruction("落库后版本；未写入=当前")
    val tripUpdatedAt: Long,
    @property:AppFunctionInstruction("仅确认态有值；2 分钟一次性")
    val confirmationToken: String?,
)

/**
 * 账本回放用的日期时间序列化器：ISO-8601 本地日期时间文本（`yyyy-MM-ddTHH:mm:ss`）。
 *
 * 机制：`ScheduleSegmentResult` 要进请求账本，账本用不带 `java.time` 模块的 JSON；因此
 * `LocalDateTime` 字段显式绑定 ISO 文本序列化器，不依赖 `@Contextual`。
 */
object TripLocalDateTimeSerializer : KSerializer<LocalDateTime> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("TripLocalDateTime", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: LocalDateTime) {
        encoder.encodeString(value.toString())
    }

    override fun deserialize(decoder: Decoder): LocalDateTime =
        LocalDateTime.parse(decoder.decodeString())
}

/**
 * 入参由 `TripAppOperations.scheduleSegment` 校验整分与时间区间并计算摘要，经 `RequestLedger` 幂等写入安排。
 */
@AppFunctionInstruction("新建安排参数；四时间字段必给。")
@AppFunctionSerializable(isDescribedByKDoc = false)
data class ScheduleSegmentParams(
    @property:AppFunctionInstruction("必填；同次重试复用，新对象换新值")
    val requestId: String?,
    @property:AppFunctionInstruction("必填；点位须已在行程")
    val tripId: String?,
    @property:AppFunctionInstruction("必填；目标点位 id")
    val placeId: String?,
    @property:AppFunctionInstruction("必填；开始日")
    val startDate: LocalDate?,
    @property:AppFunctionInstruction("必填；整分")
    val startTime: LocalTime?,
    @property:AppFunctionInstruction("必填；≥startDate")
    val endDate: LocalDate?,
    @property:AppFunctionInstruction("必填；整分，最长 30 天")
    val endTime: LocalTime?,
)

/**
 * 由 `TripAppOperations.scheduleSegment` 在账本事务内构造，并以 `ScheduleSegmentResult.serializer()` 写入请求账本。
 */
@AppFunctionInstruction("新建安排结果。")
@AppFunctionSerializable(isDescribedByKDoc = false)
@Serializable
data class ScheduleSegmentResult(
    @property:AppFunctionInstruction("落库安排，含版本")
    val segment: ScheduleSummary,
    @property:AppFunctionInstruction("重叠/越界只读提示")
    val warnings: List<String>,
    @property:AppFunctionInstruction("落库后行程版本")
    val tripUpdatedAt: Long,
)

/**
 * 入参由 `TripAppOperations.rescheduleSegment` 校验时间区间与段版本后，在写闸门内更新安排时间。
 */
@AppFunctionInstruction("修改安排时间参数。")
@AppFunctionSerializable(isDescribedByKDoc = false)
data class RescheduleSegmentParams(
    @property:AppFunctionInstruction("必填；目标安排 id")
    val scheduleId: String?,
    @property:AppFunctionInstruction("必填正数；该段 updatedAt")
    val expectedUpdatedAt: Long?,
    @property:AppFunctionInstruction("必填；新开始日")
    val startDate: LocalDate?,
    @property:AppFunctionInstruction("必填；整分")
    val startTime: LocalTime?,
    @property:AppFunctionInstruction("必填；≥startDate")
    val endDate: LocalDate?,
    @property:AppFunctionInstruction("必填；整分")
    val endTime: LocalTime?,
)

/**
 * `TripAppOperations.rescheduleSegment` 按 `APPLIED`/`CONFLICT` 分支返回更新后的安排摘要与警示。
 */
@AppFunctionInstruction("修改安排时间结果。")
@AppFunctionSerializable(isDescribedByKDoc = false)
data class RescheduleSegmentResult(
    @property:AppFunctionInstruction("状态信封；取值见枚举")
    @property:AppFunctionStringValueConstraint(enumValues = ["APPLIED", "CONFLICT"])
    val status: String,
    @property:AppFunctionInstruction("APPLIED=落库后；CONFLICT=当前")
    val segment: ScheduleSummary,
    @property:AppFunctionInstruction("重叠/越界只读提示")
    val warnings: List<String>,
    @property:AppFunctionInstruction("落库后版本；冲突=当前")
    val tripUpdatedAt: Long,
)

/**
 * 入参由 `TripAppOperations.cancelScheduleSegment` 校验段版本与确认 token 后版本化删除安排。
 */
@AppFunctionInstruction("取消安排参数。")
@AppFunctionSerializable(isDescribedByKDoc = false)
data class CancelScheduleSegmentParams(
    @property:AppFunctionInstruction("必填；目标安排 id")
    val scheduleId: String?,
    @property:AppFunctionInstruction("必填正数；该段 updatedAt")
    val expectedUpdatedAt: Long?,
    @property:AppFunctionInstruction("首次省略；确认带 token")
    val confirmationToken: String? = null,
)

/**
 * 由 `ScheduleEntity.toSnapshot` 在取消安排的确认预览与删除结果阶段生成段快照。
 */
@AppFunctionInstruction("取消安排快照。")
@AppFunctionSerializable(isDescribedByKDoc = false)
data class ScheduleSnapshot(
    @property:AppFunctionInstruction("已/将取消安排 id")
    val scheduleId: String,
    @property:AppFunctionInstruction("所属行程 id")
    val tripId: String,
    @property:AppFunctionInstruction("所属行程名")
    val tripName: String,
    @property:AppFunctionInstruction("关联点位 id")
    val placeId: String,
    @property:AppFunctionInstruction("关联点位名")
    val placeName: String,
    @property:AppFunctionInstruction("绝对开始日期时间")
    val startAt: LocalDateTime,
    @property:AppFunctionInstruction("绝对结束日期时间")
    val endAt: LocalDateTime,
)

/**
 * 由 `TripAppOperations.cancelScheduleSegment` 的确认预览、冲突与已取消分支构造返回。
 */
@AppFunctionInstruction("取消安排结果。")
@AppFunctionSerializable(isDescribedByKDoc = false)
data class CancelScheduleSegmentResult(
    @property:AppFunctionInstruction("状态信封；取值见枚举")
    @property:AppFunctionStringValueConstraint(enumValues = ["APPLIED", "CONFLICT", "REQUIRES_CONFIRMATION"])
    val status: String,
    @property:AppFunctionInstruction("快照；CONFLICT 时 null")
    val cancelled: ScheduleSnapshot?,
    @property:AppFunctionInstruction("恒为 1")
    val affectedSegments: Int,
    @property:AppFunctionInstruction("落库后版本；未写入=当前")
    val tripUpdatedAt: Long,
    @property:AppFunctionInstruction("仅确认态有值；2 分钟一次性")
    val confirmationToken: String?,
)

/**
 * 账本回放用的日期序列化器：ISO-8601 文本（`yyyy-MM-dd`）。
 *
 * 机制：`CreateTripResult` 要进请求账本，账本用不带 `java.time` 模块的 JSON；因此日期
 * 字段显式绑定 ISO 文本序列化器，不依赖 `@Contextual`。
 */
object TripLocalDateSerializer : KSerializer<LocalDate> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("TripLocalDate", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: LocalDate) {
        encoder.encodeString(value.toString())
    }

    override fun deserialize(decoder: Decoder): LocalDate =
        LocalDate.parse(decoder.decodeString())
}

/** [TripLocalDateSerializer] 的可空包装。 */
class NullableTripLocalDateSerializer : KSerializer<LocalDate?> {
    private val delegate = TripLocalDateSerializer.nullable

    override val descriptor: SerialDescriptor = delegate.descriptor

    override fun serialize(encoder: Encoder, value: LocalDate?) {
        delegate.serialize(encoder, value)
    }

    override fun deserialize(decoder: Decoder): LocalDate? =
        delegate.deserialize(decoder)
}
