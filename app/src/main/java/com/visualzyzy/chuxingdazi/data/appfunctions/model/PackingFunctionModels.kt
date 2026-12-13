package com.visualzyzy.chuxingdazi.data.appfunctions.model

import androidx.appfunctions.AppFunctionInstruction
import androidx.appfunctions.AppFunctionSerializable
import androidx.appfunctions.AppFunctionStringValueConstraint
import kotlinx.serialization.Serializable

/**
 * `getPackingItems` 的查询入参；领域层解析 filter 与分页参数并校验 tripId 对应行程存在后筛选清单。
 */
@AppFunctionInstruction("物资清单查询参数。")
@AppFunctionSerializable(isDescribedByKDoc = false)
data class GetPackingItemsParams(
    @property:AppFunctionInstruction("必填；目标行程 id")
    val tripId: String?,
    @property:AppFunctionInstruction("省略=ALL；仅大写标准值，见枚举")
    @property:AppFunctionStringValueConstraint(enumValues = ["ALL", "PENDING", "DONE"])
    val filter: String? = null,
    @property:AppFunctionInstruction("起始位置；省略=0，负数非法")
    val offset: Int? = null,
    @property:AppFunctionInstruction("每页条数；省略或 0=50，1..200")
    val limit: Int? = null,
)

/**
 * 物资实体 `PackingItemEntity` 的只读摘要，由 `toSummary()` 映射并嵌在分页结果与增改结果中；
 * 标注 `@Serializable` 以便随账本结果编码回放。
 */
@AppFunctionInstruction("物资摘要。")
@AppFunctionSerializable(isDescribedByKDoc = false)
@Serializable
data class PackingItemSummary(
    @property:AppFunctionInstruction("物资稳定 id")
    val itemId: String,
    @property:AppFunctionInstruction("物资名称原文")
    val name: String,
    @property:AppFunctionInstruction("布尔；是否已备齐")
    val done: Boolean,
    @property:AppFunctionInstruction("清单内顺序值")
    val sortOrder: Int,
    @property:AppFunctionInstruction("Unix 毫秒；勾选的版本来源")
    val updatedAt: Long,
)

/**
 * `getPackingItems` 的分页返回体；由 `TripAppOperations.getPackingItems` 按全量计数与筛选切片组装。
 */
@AppFunctionInstruction("物资分页结果。")
@AppFunctionSerializable(isDescribedByKDoc = false)
data class PackingPage(
    @property:AppFunctionInstruction("当前页物资，按顺序升序")
    val items: List<PackingItemSummary>,
    @property:AppFunctionInstruction("物资总数，不受 filter 影响")
    val total: Int,
    @property:AppFunctionInstruction("已完成数，不受 filter 影响")
    val done: Int,
    @property:AppFunctionInstruction("当前 filter 总数；hasMore 依据")
    val filteredTotal: Int,
    @property:AppFunctionInstruction("本次生效起始位置")
    val offset: Int,
    @property:AppFunctionInstruction("本次生效每页条数")
    val limit: Int,
    @property:AppFunctionInstruction("筛选后是否还有下一页")
    val hasMore: Boolean,
)

/**
 * `addPackingItem` 的入参；领域层校验 requestId、tripId 并归一化名称后，以请求账本保证同 requestId 幂等。
 */
@AppFunctionInstruction("新增物资参数。")
@AppFunctionSerializable(isDescribedByKDoc = false)
data class AddPackingItemParams(
    @property:AppFunctionInstruction("必填；同次重试复用，新对象换新值")
    val requestId: String?,
    @property:AppFunctionInstruction("必填；行程须存在")
    val tripId: String?,
    @property:AppFunctionInstruction("必填；trim 非空；≤100 汉字宽")
    val rawName: String?,
)

/**
 * `addPackingItem` 的落库结果；`@Serializable` 供 `RequestLedger` 将首次结果编码进账本行，同 requestId 重试时回放。
 */
@AppFunctionInstruction("新增物资结果。")
@AppFunctionSerializable(isDescribedByKDoc = false)
@Serializable
data class AddPackingItemResult(
    @property:AppFunctionInstruction("落库物资，默认未完成、末尾")
    val item: PackingItemSummary,
    @property:AppFunctionInstruction("名称是否被截断")
    val nameTruncated: Boolean,
    @property:AppFunctionInstruction("当前已完成数（含新增）")
    val done: Int,
    @property:AppFunctionInstruction("当前物资总数（含新增）")
    val total: Int,
)

/**
 * `setPackingItemDone` 的入参；领域层校验 id 与版本后，在写闸门内执行带版本前置条件的勾选写入。
 */
@AppFunctionInstruction("勾选物资参数。")
@AppFunctionSerializable(isDescribedByKDoc = false)
data class SetPackingItemDoneParams(
    @property:AppFunctionInstruction("必填；目标行程 id")
    val tripId: String?,
    @property:AppFunctionInstruction("必填；须属于该行程")
    val itemId: String?,
    @property:AppFunctionInstruction("必填正数；来自该条 updatedAt")
    val expectedUpdatedAt: Long?,
    @property:AppFunctionInstruction("必填；true=已备齐，省略不默认 false")
    val done: Boolean?,
)

/**
 * `setPackingItemDone` 的状态信封结果；APPLIED 返回落库后的物资，CONFLICT 返回版本不一致时的当前物资。
 */
@AppFunctionInstruction("勾选物资结果。")
@AppFunctionSerializable(isDescribedByKDoc = false)
data class SetPackingItemDoneResult(
    @property:AppFunctionInstruction("状态信封；取值见枚举")
    @property:AppFunctionStringValueConstraint(enumValues = ["APPLIED", "CONFLICT"])
    val status: String,
    @property:AppFunctionInstruction("APPLIED=落库后；CONFLICT=当前")
    val item: PackingItemSummary,
    @property:AppFunctionInstruction("当前或落库后版本，Unix 毫秒")
    val currentUpdatedAt: Long,
)
