package com.visualzyzy.chuxingdazi.data.appfunctions.model

import androidx.appfunctions.AppFunctionInstruction
import androidx.appfunctions.AppFunctionSerializable
import androidx.appfunctions.AppFunctionStringValueConstraint
import kotlinx.serialization.Serializable

/**
 * `ListAppOperations.getLists` 的分页入参，经 `Paging.resolve` 归一后查询
 * `ListRepository.pageWithCounts`。
 */
@AppFunctionInstruction("清单分页参数。")
@AppFunctionSerializable(isDescribedByKDoc = false)
data class GetListsParams(
    @property:AppFunctionInstruction("起始位置；省略=0，负数非法")
    val offset: Int? = null,
    @property:AppFunctionInstruction("每页条数；省略或 0=50，1..200")
    val limit: Int? = null,
)

/**
 * `ListEntity` 到函数模型的适配结果，由 `toListSummary` 构造并附带调用方实时统计的点位数。
 */
@AppFunctionInstruction("清单摘要。")
@AppFunctionSerializable(isDescribedByKDoc = false)
@Serializable
data class ListSummary(
    @property:AppFunctionInstruction("清单稳定 id")
    val listId: String,
    @property:AppFunctionInstruction("清单名称，非空")
    val name: String,
    @property:AppFunctionInstruction("#RRGGBB；null=默认灰")
    val colorHex: String?,
    @property:AppFunctionInstruction("当前点位数，≥0")
    val placeCount: Int,
    @property:AppFunctionInstruction("Unix 毫秒；修改清单的版本来源；清单排序变化会推进")
    val updatedAt: Long,
)

/**
 * `getLists` 返回的一页清单及分页元数据，页行与总数在同一个读事务内取回。
 */
@AppFunctionInstruction("清单分页结果。")
@AppFunctionSerializable(isDescribedByKDoc = false)
data class ListPage(
    @property:AppFunctionInstruction("当前页清单摘要")
    val items: List<ListSummary>,
    @property:AppFunctionInstruction("过滤后总数，非本页")
    val total: Int,
    @property:AppFunctionInstruction("本次生效起始位置")
    val offset: Int,
    @property:AppFunctionInstruction("本次生效每页条数")
    val limit: Int,
    @property:AppFunctionInstruction("是否还有下一页")
    val hasMore: Boolean,
)

/**
 * `ListAppOperations.createList` 入参，经 `RequestLedger.execute` 按 requestId 去重后
 * 写入清单仓储。
 */
@AppFunctionInstruction("新建清单参数。")
@AppFunctionSerializable(isDescribedByKDoc = false)
data class CreateListParams(
    @property:AppFunctionInstruction("必填；同次重试复用，新对象换新值")
    val requestId: String?,
    @property:AppFunctionInstruction("必填；≤40 汉字宽，超限截断")
    val name: String?,
    @property:AppFunctionInstruction("#RRGGBB，省略=默认灰")
    val colorHex: String? = null,
)

/**
 * `createList` 落库后的返回模型，由 `RequestLedger` 按 `CreateListResult.serializer()`
 * 缓存并在同 requestId 重放时复用。
 */
@AppFunctionInstruction("新建清单结果。")
@AppFunctionSerializable(isDescribedByKDoc = false)
@Serializable
data class CreateListResult(
    @property:AppFunctionInstruction("落库清单；placeCount 恒 0")
    val list: ListSummary,
    @property:AppFunctionInstruction("名称是否被截断")
    val nameTruncated: Boolean,
)

/**
 * `ListAppOperations.updateList` 入参，在 `AppFunctionWriteGate` 内按 expectedUpdatedAt
 * 执行版本化更新。
 */
@AppFunctionInstruction("修改清单参数。")
@AppFunctionSerializable(isDescribedByKDoc = false)
data class UpdateListParams(
    @property:AppFunctionInstruction("必填；目标清单 id")
    val listId: String?,
    @property:AppFunctionInstruction("必填正数；来自 getLists 的 updatedAt")
    val expectedUpdatedAt: Long?,
    @property:AppFunctionInstruction("null=不改；trim 非空，≤40 汉字宽，超限截断")
    val name: String? = null,
    @property:AppFunctionInstruction("null=不改；#RRGGBB，空串/空白=恢复默认灰")
    val colorHex: String? = null,
)

/**
 * `updateList` 按 `APPLIED`/`CONFLICT` 分支返回更新后或当前清单及截断标记。
 */
@AppFunctionInstruction("修改清单结果。")
@AppFunctionSerializable(isDescribedByKDoc = false)
data class UpdateListResult(
    @property:AppFunctionInstruction("状态信封；取值见枚举")
    @property:AppFunctionStringValueConstraint(enumValues = ["APPLIED", "CONFLICT"])
    val status: String,
    @property:AppFunctionInstruction("APPLIED=落库后；CONFLICT=当前")
    val list: ListSummary,
    @property:AppFunctionInstruction("名称是否被截断；未改名 false")
    val nameTruncated: Boolean,
)

/**
 * `addPlaceToList` / `removePlaceFromList` 共用入参，在单个事务内校验清单与点位存在后
 * 增删关联。
 */
@AppFunctionInstruction("清单-点位关系参数。")
@AppFunctionSerializable(isDescribedByKDoc = false)
data class PlaceListRelationParams(
    @property:AppFunctionInstruction("必填；清单 id")
    val listId: String?,
    @property:AppFunctionInstruction("必填；点位 id")
    val placeId: String?,
)

/**
 * 关系增删后回显本次状态、目标 id 与清单当前点位数。
 */
@AppFunctionInstruction("清单-点位关系结果。")
@AppFunctionSerializable(isDescribedByKDoc = false)
data class PlaceListRelationResult(
    @property:AppFunctionInstruction("关系状态；取值见枚举")
    @property:AppFunctionStringValueConstraint(enumValues = ["ADDED", "ALREADY_PRESENT", "REMOVED", "ALREADY_ABSENT"])
    val status: String,
    @property:AppFunctionInstruction("清单 id（回显）")
    val listId: String,
    @property:AppFunctionInstruction("点位 id（回显）")
    val placeId: String,
    @property:AppFunctionInstruction("该清单当前点位数")
    val placeCount: Int,
)
