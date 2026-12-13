package com.visualzyzy.chuxingdazi.data.appfunctions.model

import androidx.appfunctions.AppFunctionInstruction
import androidx.appfunctions.AppFunctionSerializable
import androidx.appfunctions.AppFunctionStringValueConstraint

/**
 * `DeleteAppOperations.deletePlace` 入参；首次不带 token 只预览并签发确认 token，
 * 带 token 时版本化级联删除点位。
 */
@AppFunctionInstruction("删除点位参数。")
@AppFunctionSerializable(isDescribedByKDoc = false)
data class DeletePlaceParams(
    @property:AppFunctionInstruction("必填；目标点位 id")
    val placeId: String?,
    @property:AppFunctionInstruction("必填正数；来自点位 updatedAt")
    val expectedUpdatedAt: Long?,
    @property:AppFunctionInstruction("首次省略；确认阶段带 token")
    val confirmationToken: String? = null,
)

/**
 * `deletePlace` 预览、冲突或 `APPLIED` 分支的结果信封，携带影响快照或实际删除计数。
 */
@AppFunctionInstruction("删除点位结果。")
@AppFunctionSerializable(isDescribedByKDoc = false)
data class DeletePlaceResult(
    @property:AppFunctionInstruction("状态信封；取值见枚举")
    @property:AppFunctionStringValueConstraint(enumValues = ["APPLIED", "CONFLICT", "REQUIRES_CONFIRMATION"])
    val status: String,
    @property:AppFunctionInstruction("目标点位 id")
    val placeId: String,
    @property:AppFunctionInstruction("点位名称，供复述")
    val name: String,
    @property:AppFunctionInstruction("当前或删除前版本")
    val currentUpdatedAt: Long,
    @property:AppFunctionInstruction("清单关系数（预览=将删，APPLIED=实际删除）")
    val removedListRelations: Int,
    @property:AppFunctionInstruction("行程成员数（预览=将删，APPLIED=实际删除）")
    val removedTripMembers: Int,
    @property:AppFunctionInstruction("安排段数；跨全部行程（预览=将删，APPLIED=实际删除）")
    val removedSchedules: Int,
    @property:AppFunctionInstruction("版本被推进的行程数（预览=将推进，APPLIED=实际推进）")
    val affectedTrips: Int,
    @property:AppFunctionInstruction("仅确认态有值；2 分钟一次性")
    val confirmationToken: String?,
)

/**
 * `DeleteAppOperations.deleteList` 入参；首次不带 token 只预览并签发确认 token，
 * 带 token 时版本化删除清单及其点位关联。
 */
@AppFunctionInstruction("删除清单参数。")
@AppFunctionSerializable(isDescribedByKDoc = false)
data class DeleteListParams(
    @property:AppFunctionInstruction("必填；目标清单 id")
    val listId: String?,
    @property:AppFunctionInstruction("必填正数；来自 getLists 的 updatedAt")
    val expectedUpdatedAt: Long?,
    @property:AppFunctionInstruction("首次省略；确认阶段带 token")
    val confirmationToken: String? = null,
)

/**
 * `deleteList` 预览、冲突或 `APPLIED` 分支的结果信封，携带关联数或实际删除数。
 */
@AppFunctionInstruction("删除清单结果。")
@AppFunctionSerializable(isDescribedByKDoc = false)
data class DeleteListResult(
    @property:AppFunctionInstruction("状态信封；取值见枚举")
    @property:AppFunctionStringValueConstraint(enumValues = ["APPLIED", "CONFLICT", "REQUIRES_CONFIRMATION"])
    val status: String,
    @property:AppFunctionInstruction("目标清单 id")
    val listId: String,
    @property:AppFunctionInstruction("清单名称，供复述")
    val name: String,
    @property:AppFunctionInstruction("当前或删除前版本")
    val currentUpdatedAt: Long,
    @property:AppFunctionInstruction("关联数（预览=将删，APPLIED=实际删除）")
    val removedPlaceRelations: Int,
    @property:AppFunctionInstruction("仅确认态有值；2 分钟一次性")
    val confirmationToken: String?,
)

/**
 * `DeleteAppOperations.deleteTrip` 入参；首次不带 token 只预览并签发确认 token，
 * 带 token 时版本化级联删除行程。
 */
@AppFunctionInstruction("删除行程参数。")
@AppFunctionSerializable(isDescribedByKDoc = false)
data class DeleteTripParams(
    @property:AppFunctionInstruction("必填；目标行程 id")
    val tripId: String?,
    @property:AppFunctionInstruction("必填正数；行程聚合版本")
    val expectedUpdatedAt: Long?,
    @property:AppFunctionInstruction("首次省略；确认阶段带 token")
    val confirmationToken: String? = null,
)

/**
 * `deleteTrip` 预览、冲突或 `APPLIED` 分支的结果信封，携带成员/安排/物资计数。
 */
@AppFunctionInstruction("删除行程结果。")
@AppFunctionSerializable(isDescribedByKDoc = false)
data class DeleteTripResult(
    @property:AppFunctionInstruction("状态信封；取值见枚举")
    @property:AppFunctionStringValueConstraint(enumValues = ["APPLIED", "CONFLICT", "REQUIRES_CONFIRMATION"])
    val status: String,
    @property:AppFunctionInstruction("目标行程 id")
    val tripId: String,
    @property:AppFunctionInstruction("行程名称，供复述")
    val name: String,
    @property:AppFunctionInstruction("当前或删除前版本")
    val currentUpdatedAt: Long,
    @property:AppFunctionInstruction("成员关系数（预览=将删，APPLIED=实际删除）")
    val removedPlaces: Int,
    @property:AppFunctionInstruction("安排段数（预览=将删，APPLIED=实际删除）")
    val removedSchedules: Int,
    @property:AppFunctionInstruction("物资条数（预览=将删，APPLIED=实际删除）")
    val removedPackingItems: Int,
    @property:AppFunctionInstruction("仅确认态有值；2 分钟一次性")
    val confirmationToken: String?,
)

/**
 * `DeleteAppOperations.deleteCategory` 入参；内置分类直接拒绝，仍被占用时返回 `IN_USE`，
 * 其余走确认 token 后版本化删除。
 */
@AppFunctionInstruction("删除自定义分类参数。")
@AppFunctionSerializable(isDescribedByKDoc = false)
data class DeleteCategoryParams(
    @property:AppFunctionInstruction("必填；仅自定义分类 id")
    val categoryId: String?,
    @property:AppFunctionInstruction("必填正数；来自分类 updatedAt")
    val expectedUpdatedAt: Long?,
    @property:AppFunctionInstruction("首次省略；确认阶段带 token")
    val confirmationToken: String? = null,
)

/**
 * `deleteCategory` 预览、占用、冲突或 `APPLIED` 分支的结果信封，携带当前占用点数。
 */
@AppFunctionInstruction("删除自定义分类结果。")
@AppFunctionSerializable(isDescribedByKDoc = false)
data class DeleteCategoryResult(
    @property:AppFunctionInstruction("状态信封；含占用态，取值见枚举")
    @property:AppFunctionStringValueConstraint(enumValues = ["APPLIED", "CONFLICT", "REQUIRES_CONFIRMATION", "IN_USE"])
    val status: String,
    @property:AppFunctionInstruction("目标分类 id")
    val categoryId: String,
    @property:AppFunctionInstruction("分类名称，供复述")
    val name: String,
    @property:AppFunctionInstruction("当前或删除前版本")
    val currentUpdatedAt: Long,
    @property:AppFunctionInstruction("仍使用该分类的点位数（IN_USE/CONFLICT 为当前真实占用数，APPLIED 为 0）")
    val placesInUse: Int,
    @property:AppFunctionInstruction("仅确认态有值；2 分钟一次性")
    val confirmationToken: String?,
)

/**
 * `DeleteAppOperations.deletePackingItem` 入参；首次不带 token 只预览并签发确认 token，
 * 带 token 时校验归属后版本化删除物资。
 */
@AppFunctionInstruction("删除物资参数。")
@AppFunctionSerializable(isDescribedByKDoc = false)
data class DeletePackingItemParams(
    @property:AppFunctionInstruction("必填；物资所属行程 id")
    val tripId: String?,
    @property:AppFunctionInstruction("必填；目标物资 id")
    val itemId: String?,
    @property:AppFunctionInstruction("必填正数；来自该条 updatedAt")
    val expectedUpdatedAt: Long?,
    @property:AppFunctionInstruction("首次省略；确认阶段带 token")
    val confirmationToken: String? = null,
)

/**
 * `deletePackingItem` 预览、冲突或 `APPLIED` 分支的结果信封，携带删除条数。
 */
@AppFunctionInstruction("删除物资结果。")
@AppFunctionSerializable(isDescribedByKDoc = false)
data class DeletePackingItemResult(
    @property:AppFunctionInstruction("状态信封；取值见枚举")
    @property:AppFunctionStringValueConstraint(enumValues = ["APPLIED", "CONFLICT", "REQUIRES_CONFIRMATION"])
    val status: String,
    @property:AppFunctionInstruction("物资所属行程 id")
    val tripId: String,
    @property:AppFunctionInstruction("目标物资 id")
    val itemId: String,
    @property:AppFunctionInstruction("物资名称，供复述")
    val name: String,
    @property:AppFunctionInstruction("当前或删除前版本")
    val currentUpdatedAt: Long,
    @property:AppFunctionInstruction("删除条数（0 或 1；预览=将删，APPLIED=实际删除）")
    val removedItems: Int,
    @property:AppFunctionInstruction("仅确认态有值；2 分钟一次性")
    val confirmationToken: String?,
)
