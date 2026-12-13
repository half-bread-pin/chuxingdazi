package com.visualzyzy.chuxingdazi.data.appfunctions.domain

import com.visualzyzy.chuxingdazi.data.appfunctions.common.AppFunctionFailure
import com.visualzyzy.chuxingdazi.data.appfunctions.common.AppFunctionWriteGate
import com.visualzyzy.chuxingdazi.data.appfunctions.common.CanonicalParams
import com.visualzyzy.chuxingdazi.data.appfunctions.common.ConfirmationBinding
import com.visualzyzy.chuxingdazi.data.appfunctions.common.ConfirmationResult
import com.visualzyzy.chuxingdazi.data.appfunctions.common.ConfirmationStore
import com.visualzyzy.chuxingdazi.data.appfunctions.model.DeleteCategoryParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.DeleteCategoryResult
import com.visualzyzy.chuxingdazi.data.appfunctions.model.DeleteListParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.DeleteListResult
import com.visualzyzy.chuxingdazi.data.appfunctions.model.DeletePackingItemParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.DeletePackingItemResult
import com.visualzyzy.chuxingdazi.data.appfunctions.model.DeletePlaceParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.DeletePlaceResult
import com.visualzyzy.chuxingdazi.data.appfunctions.model.DeleteTripParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.DeleteTripResult
import com.visualzyzy.chuxingdazi.data.db.entity.CategoryEntity
import com.visualzyzy.chuxingdazi.data.db.entity.ListEntity
import com.visualzyzy.chuxingdazi.data.db.entity.PackingItemEntity
import com.visualzyzy.chuxingdazi.data.db.entity.PlaceEntity
import com.visualzyzy.chuxingdazi.data.db.entity.ScheduleEntity
import com.visualzyzy.chuxingdazi.data.db.entity.TripEntity
import com.visualzyzy.chuxingdazi.data.repo.CategoryInUseException
import com.visualzyzy.chuxingdazi.data.repo.CategoryRepository
import com.visualzyzy.chuxingdazi.data.repo.ListRepository
import com.visualzyzy.chuxingdazi.data.repo.PackingRepository
import com.visualzyzy.chuxingdazi.data.repo.PlaceRepository
import com.visualzyzy.chuxingdazi.data.repo.TripRepository
import com.visualzyzy.chuxingdazi.data.repo.VersionConflictException
import java.io.BufferedOutputStream
import java.io.DataOutputStream
import java.io.OutputStream
import java.security.DigestOutputStream
import java.security.MessageDigest
import javax.inject.Inject
import kotlinx.serialization.json.JsonPrimitive

/**
 * 删除域应用服务：点位 / 清单 / 行程 / 自定义分类 / 物资。
 *
 * 统一机制（与 `removePlaceFromTrip` 同款两阶段）：
 * - 第一次不带 token：只读取当前实体与影响快照，签发 2 分钟一次性 token，返回
 *   `REQUIRES_CONFIRMATION`，**不写库**；
 * - 带 token 重调：在 [AppFunctionWriteGate] 的同一临界区内 `重查版本与影响 → consume →
 *   调用仓储的 `*DeleteVersioned` 专用事务方法`；token 过期/已用/绑定不一致，或版本/影响
 *   已变，一律返回 `CONFLICT` 并要求重新预览，绝不盲删；
 * - token 绑定目标版本和影响快照摘要。影响快照覆盖级联删除的点位关系、行程成员、安排和物资版本。
 *
 * 事务：级联删除、确认时影响快照的复核与受影响行程的聚合版本推进都在仓储的单个
 * `db.withTransaction` 内完成（`*DeleteVersioned` 接收确认时的预期影响并在同一事务内
 * 与当前实际影响比对，不一致抛版本冲突，由本服务转成 `CONFLICT` 让调用方重新预览）；
 * 本服务不在外层另开事务。
 */
class DeleteAppOperations @Inject constructor(
    private val placeRepository: PlaceRepository,
    private val listRepository: ListRepository,
    private val tripRepository: TripRepository,
    private val categoryRepository: CategoryRepository,
    private val packingRepository: PackingRepository,
    private val confirmationStore: ConfirmationStore,
) {

    /**
     * 删除点位：从所有清单移除关系、从所有行程移除成员并删除该点位的全部安排，点位行删除。
     * 清单与行程本体保留；受影响行程的聚合版本在同一事务内推进。
     */
    suspend fun deletePlace(params: DeletePlaceParams): DeletePlaceResult {
        val placeId = requireId(params.placeId, "点位 placeId")
        val expected = requireExpected(params.expectedUpdatedAt, "getPlaceDetails")
        val token = tokenOf(params.confirmationToken)

        return AppFunctionWriteGate.withWriteAccess {
            val current = placeRepository.getById(placeId)
                ?: throw AppFunctionFailure.elementNotFound("点位不存在；请先调用 getPlaceDetails 确认 placeId 是否最新（可能已被删除）")
            if (current.updatedAt != expected) {
                return@withWriteAccess conflictPlace(placeId, current)
            }

            val impact = placeRepository.placeDeleteImpact(placeId)
            val binding = ConfirmationBinding(
                functionName = FUNCTION_DELETE_PLACE,
                targetId = placeId,
                paramsDigest = deleteDigest("placeId", placeId) {
                    writeRows(impact.relations) { writeIdAndVersion(it.listId, it.addedAt) }
                    writeRows(impact.members) { writeIdAndVersion(it.tripId, it.addedAt) }
                    writeSchedules(impact.schedules)
                },
                versions = mapOf(VERSION_PLACE to current.updatedAt),
            )

            if (token == null) {
                return@withWriteAccess DeletePlaceResult(
                    status = STATUS_REQUIRES_CONFIRMATION,
                    placeId = placeId,
                    name = current.name,
                    currentUpdatedAt = current.updatedAt,
                    removedListRelations = impact.listRelations,
                    removedTripMembers = impact.tripMembers,
                    removedSchedules = impact.schedules.size,
                    affectedTrips = impact.affectedTripIds.size,
                    confirmationToken = confirmationStore.issue(binding),
                )
            }
            if (confirmationStore.consume(token, binding) != ConfirmationResult.CONSUMED) {
                return@withWriteAccess conflictPlace(placeId, current)
            }

            try {
                val outcome = placeRepository.placeDeleteVersioned(placeId, expected, impact)
                DeletePlaceResult(
                    status = STATUS_APPLIED,
                    placeId = placeId,
                    name = current.name,
                    currentUpdatedAt = expected,
                    removedListRelations = outcome.removedListRelations,
                    removedTripMembers = outcome.removedTripMembers,
                    removedSchedules = outcome.removedSchedules,
                    affectedTrips = outcome.affectedTrips,
                    confirmationToken = null,
                )
            } catch (conflict: VersionConflictException) {
                val latest = placeRepository.getById(placeId)
                    ?: throw AppFunctionFailure.elementNotFound("点位不存在；请先调用 getPlaceDetails 确认 placeId 是否最新（可能已被删除）")
                conflictPlace(placeId, latest)
            } catch (illegal: IllegalArgumentException) {
                throw AppFunctionFailure.elementNotFound("点位不存在或已被删除；请先调用 getPlaceDetails 确认 placeId 是否最新")
            }
        }
    }

    /**
     * 删除清单：只删除清单与它的点位关联，点位本身保留；不涉及行程，也不推进任何版本。
     */
    suspend fun deleteList(params: DeleteListParams): DeleteListResult {
        val listId = requireId(params.listId, "清单 listId")
        val expected = requireExpected(params.expectedUpdatedAt, "getLists")
        val token = tokenOf(params.confirmationToken)

        return AppFunctionWriteGate.withWriteAccess {
            val current = listRepository.getById(listId)
                ?: throw AppFunctionFailure.elementNotFound("清单不存在；请先调用 getLists 确认 listId 是否最新（可能已被删除）")
            if (current.updatedAt != expected) {
                return@withWriteAccess conflictList(listId, current)
            }

            val relations = listRepository.listDeleteImpact(listId)
            val binding = ConfirmationBinding(
                functionName = FUNCTION_DELETE_LIST,
                targetId = listId,
                paramsDigest = deleteDigest("listId", listId) {
                    writeRows(relations) { writeIdAndVersion(it.placeId, it.addedAt) }
                },
                versions = mapOf(VERSION_LIST to current.updatedAt),
            )

            if (token == null) {
                return@withWriteAccess DeleteListResult(
                    status = STATUS_REQUIRES_CONFIRMATION,
                    listId = listId,
                    name = current.name,
                    currentUpdatedAt = current.updatedAt,
                    removedPlaceRelations = relations.size,
                    confirmationToken = confirmationStore.issue(binding),
                )
            }
            if (confirmationStore.consume(token, binding) != ConfirmationResult.CONSUMED) {
                return@withWriteAccess conflictList(listId, current)
            }

            try {
                val removed = listRepository.listDeleteVersioned(listId, expected, relations)
                DeleteListResult(
                    status = STATUS_APPLIED,
                    listId = listId,
                    name = current.name,
                    currentUpdatedAt = expected,
                    removedPlaceRelations = removed,
                    confirmationToken = null,
                )
            } catch (conflict: VersionConflictException) {
                val latest = listRepository.getById(listId)
                    ?: throw AppFunctionFailure.elementNotFound("清单不存在；请先调用 getLists 确认 listId 是否最新（可能已被删除）")
                conflictList(listId, latest)
            } catch (illegal: IllegalArgumentException) {
                throw AppFunctionFailure.elementNotFound("清单不存在或已被删除；请先调用 getLists 确认 listId 是否最新")
            }
        }
    }

    /**
     * 删除行程：级联删除该行程的全部成员关系、安排与物资；点位与清单本身保留。
     */
    suspend fun deleteTrip(params: DeleteTripParams): DeleteTripResult {
        val tripId = requireId(params.tripId, "行程 tripId")
        val expected = requireExpected(params.expectedUpdatedAt, "getTrips")
        val token = tokenOf(params.confirmationToken)

        return AppFunctionWriteGate.withWriteAccess {
            val current = tripRepository.getById(tripId)
                ?: throw AppFunctionFailure.elementNotFound("行程不存在；请先调用 getTrips 确认 tripId 是否最新（可能已被删除）")
            if (current.updatedAt != expected) {
                return@withWriteAccess conflictTrip(tripId, current)
            }

            val impact = tripRepository.tripDeleteImpact(tripId)
            val binding = ConfirmationBinding(
                functionName = FUNCTION_DELETE_TRIP,
                targetId = tripId,
                paramsDigest = deleteDigest("tripId", tripId) {
                    writeRows(impact.members) { writeIdAndVersion(it.placeId, it.addedAt) }
                    writeSchedules(impact.schedules)
                    writeRows(impact.packingItems) { writeIdAndVersion(it.id, it.updatedAt) }
                },
                versions = mapOf(VERSION_TRIP to current.updatedAt),
            )

            if (token == null) {
                return@withWriteAccess DeleteTripResult(
                    status = STATUS_REQUIRES_CONFIRMATION,
                    tripId = tripId,
                    name = current.name,
                    currentUpdatedAt = current.updatedAt,
                    removedPlaces = impact.memberCount,
                    removedSchedules = impact.schedules.size,
                    removedPackingItems = impact.packingCount,
                    confirmationToken = confirmationStore.issue(binding),
                )
            }
            if (confirmationStore.consume(token, binding) != ConfirmationResult.CONSUMED) {
                return@withWriteAccess conflictTrip(tripId, current)
            }

            try {
                val outcome = tripRepository.tripDeleteVersioned(tripId, expected, impact)
                DeleteTripResult(
                    status = STATUS_APPLIED,
                    tripId = tripId,
                    name = current.name,
                    currentUpdatedAt = expected,
                    removedPlaces = outcome.removedMembers,
                    removedSchedules = outcome.removedSchedules,
                    removedPackingItems = outcome.removedPackingItems,
                    confirmationToken = null,
                )
            } catch (conflict: VersionConflictException) {
                val latest = tripRepository.getById(tripId)
                    ?: throw AppFunctionFailure.elementNotFound("行程不存在；请先调用 getTrips 确认 tripId 是否最新（可能已被删除）")
                conflictTrip(tripId, latest)
            } catch (illegal: IllegalArgumentException) {
                throw AppFunctionFailure.elementNotFound("行程不存在或已被删除；请先调用 getTrips 确认 tripId 是否最新")
            }
        }
    }

    /**
     * 删除自定义分类：内置分类拒绝（NotSupported）；仍有占位点使用时拒绝并返回使用数
     * （`status="IN_USE"`），不签发 token、不写库。
     */
    suspend fun deleteCategory(params: DeleteCategoryParams): DeleteCategoryResult {
        val categoryId = requireId(params.categoryId, "分类 categoryId")
        val expected = requireExpected(params.expectedUpdatedAt, "getCategories")
        val digest = CanonicalParams.digestOf("categoryId" to JsonPrimitive(categoryId))
        val token = tokenOf(params.confirmationToken)

        return AppFunctionWriteGate.withWriteAccess {
            val current = categoryRepository.getById(categoryId)
                ?: throw AppFunctionFailure.elementNotFound("分类不存在；请先调用 getCategories 确认 categoryId 是否最新（可能已被删除）")
            if (current.isBuiltin) {
                throw AppFunctionFailure.notSupported("内置分类不能删除；请仅删除自定义分类")
            }
            if (current.updatedAt != expected) {
                return@withWriteAccess conflictCategory(categoryId, current)
            }

            val placesInUse = categoryRepository.categoryDeleteImpact(categoryId)
            if (placesInUse > 0) {
                return@withWriteAccess DeleteCategoryResult(
                    status = STATUS_IN_USE,
                    categoryId = categoryId,
                    name = current.name,
                    currentUpdatedAt = current.updatedAt,
                    placesInUse = placesInUse,
                    confirmationToken = null,
                )
            }

            val binding = ConfirmationBinding(
                functionName = FUNCTION_DELETE_CATEGORY,
                targetId = categoryId,
                paramsDigest = digest,
                versions = linkedMapOf(
                    VERSION_CATEGORY to current.updatedAt,
                    VERSION_PLACES_IN_USE to placesInUse.toLong(),
                ),
            )

            if (token == null) {
                return@withWriteAccess DeleteCategoryResult(
                    status = STATUS_REQUIRES_CONFIRMATION,
                    categoryId = categoryId,
                    name = current.name,
                    currentUpdatedAt = current.updatedAt,
                    placesInUse = 0,
                    confirmationToken = confirmationStore.issue(binding),
                )
            }
            if (confirmationStore.consume(token, binding) != ConfirmationResult.CONSUMED) {
                return@withWriteAccess conflictCategory(categoryId, current)
            }

            try {
                categoryRepository.categoryDeleteVersioned(categoryId, expected)
                DeleteCategoryResult(
                    status = STATUS_APPLIED,
                    categoryId = categoryId,
                    name = current.name,
                    currentUpdatedAt = expected,
                    placesInUse = 0,
                    confirmationToken = null,
                )
            } catch (conflict: VersionConflictException) {
                val latest = categoryRepository.getById(categoryId)
                    ?: throw AppFunctionFailure.elementNotFound("分类不存在；请先调用 getCategories 确认 categoryId 是否最新（可能已被删除）")
                conflictCategory(categoryId, latest)
            } catch (inUse: CategoryInUseException) {
                DeleteCategoryResult(
                    status = STATUS_IN_USE,
                    categoryId = categoryId,
                    name = current.name,
                    currentUpdatedAt = current.updatedAt,
                    placesInUse = inUse.placesInUse,
                    confirmationToken = null,
                )
            } catch (builtin: IllegalStateException) {
                throw AppFunctionFailure.notSupported("内置分类不能删除；请仅删除自定义分类")
            } catch (illegal: IllegalArgumentException) {
                throw AppFunctionFailure.elementNotFound("分类不存在或已被删除；请先调用 getCategories 确认 categoryId 是否最新")
            }
        }
    }

    /**
     * 删除一条物资：先校验物资存在且属于该行程；不推进任何聚合版本。
     */
    suspend fun deletePackingItem(params: DeletePackingItemParams): DeletePackingItemResult {
        val tripId = requireId(params.tripId, "行程 tripId")
        val itemId = requireId(params.itemId, "物资 itemId")
        val expected = requireExpected(params.expectedUpdatedAt, "getPackingItems")
        val digest = CanonicalParams.digestOf(
            "tripId" to JsonPrimitive(tripId),
            "itemId" to JsonPrimitive(itemId),
        )
        val token = tokenOf(params.confirmationToken)

        return AppFunctionWriteGate.withWriteAccess {
            tripRepository.getById(tripId)
                ?: throw AppFunctionFailure.elementNotFound("行程不存在；请先调用 getTrips 确认 tripId 是否最新（可能已被删除）")
            val current = packingRepository.getById(itemId)
                ?: throw AppFunctionFailure.elementNotFound("物资不存在；请先调用 getPackingItems 确认 itemId 是否最新（可能已被删除）")
            if (current.tripId != tripId) {
                throw AppFunctionFailure.elementNotFound("物资不存在或不属于该行程；请先调用 getPackingItems 确认 itemId 仍属于该行程")
            }
            if (current.updatedAt != expected) {
                return@withWriteAccess conflictPackingItem(tripId, itemId, current)
            }

            val binding = ConfirmationBinding(
                functionName = FUNCTION_DELETE_PACKING_ITEM,
                targetId = itemId,
                paramsDigest = digest,
                versions = linkedMapOf(
                    VERSION_PACKING_ITEM to current.updatedAt,
                    VERSION_PACKING to 1L,
                ),
            )

            if (token == null) {
                return@withWriteAccess DeletePackingItemResult(
                    status = STATUS_REQUIRES_CONFIRMATION,
                    tripId = tripId,
                    itemId = itemId,
                    name = current.name,
                    currentUpdatedAt = current.updatedAt,
                    removedItems = 1,
                    confirmationToken = confirmationStore.issue(binding),
                )
            }
            if (confirmationStore.consume(token, binding) != ConfirmationResult.CONSUMED) {
                return@withWriteAccess conflictPackingItem(tripId, itemId, current)
            }

            try {
                packingRepository.packingItemDeleteVersioned(tripId, itemId, expected)
                DeletePackingItemResult(
                    status = STATUS_APPLIED,
                    tripId = tripId,
                    itemId = itemId,
                    name = current.name,
                    currentUpdatedAt = expected,
                    removedItems = 1,
                    confirmationToken = null,
                )
            } catch (conflict: VersionConflictException) {
                val latest = packingRepository.getById(itemId)
                    ?: throw AppFunctionFailure.elementNotFound("物资不存在；请先调用 getPackingItems 确认 itemId 是否最新（可能已被删除）")
                conflictPackingItem(tripId, itemId, latest)
            } catch (illegal: IllegalArgumentException) {
                throw AppFunctionFailure.elementNotFound("物资不存在或不属于该行程；请先调用 getPackingItems 确认 itemId 仍属于该行程")
            }
        }
    }

    // ---------------- 结果构造 ----------------

    private fun conflictPlace(placeId: String, current: PlaceEntity): DeletePlaceResult =
        DeletePlaceResult(
            status = STATUS_CONFLICT,
            placeId = placeId,
            name = current.name,
            currentUpdatedAt = current.updatedAt,
            removedListRelations = 0,
            removedTripMembers = 0,
            removedSchedules = 0,
            affectedTrips = 0,
            confirmationToken = null,
        )

    private fun conflictList(listId: String, current: ListEntity): DeleteListResult =
        DeleteListResult(
            status = STATUS_CONFLICT,
            listId = listId,
            name = current.name,
            currentUpdatedAt = current.updatedAt,
            removedPlaceRelations = 0,
            confirmationToken = null,
        )

    private fun conflictTrip(tripId: String, current: TripEntity): DeleteTripResult =
        DeleteTripResult(
            status = STATUS_CONFLICT,
            tripId = tripId,
            name = current.name,
            currentUpdatedAt = current.updatedAt,
            removedPlaces = 0,
            removedSchedules = 0,
            removedPackingItems = 0,
            confirmationToken = null,
        )

    private suspend fun conflictCategory(
        categoryId: String,
        current: CategoryEntity,
    ): DeleteCategoryResult =
        DeleteCategoryResult(
            status = STATUS_CONFLICT,
            categoryId = categoryId,
            name = current.name,
            currentUpdatedAt = current.updatedAt,
            placesInUse = categoryRepository.categoryPlaceCount(categoryId),
            confirmationToken = null,
        )

    private fun conflictPackingItem(
        tripId: String,
        itemId: String,
        current: PackingItemEntity,
    ): DeletePackingItemResult =
        DeletePackingItemResult(
            status = STATUS_CONFLICT,
            tripId = tripId,
            itemId = itemId,
            name = current.name,
            currentUpdatedAt = current.updatedAt,
            removedItems = 0,
            confirmationToken = null,
        )

    // ---------------- 公共小工具 ----------------

    private fun requireId(value: String?, field: String): String {
        val trimmed = value?.trim().orEmpty()
        if (trimmed.isEmpty()) {
            throw AppFunctionFailure.invalidArgument("$field 不能为空；请传入有效 id")
        }
        return trimmed
    }

    private fun requireExpected(value: Long?, readFunction: String): Long {
        val expected = value ?: 0L
        if (expected <= 0) {
            throw AppFunctionFailure.invalidArgument(
                "expectedUpdatedAt 必须是正数；请先调用 $readFunction 读取最新 updatedAt 后原样回传，不要传 0 或自造",
            )
        }
        return expected
    }

    private fun tokenOf(value: String?): String? =
        value?.trim()?.takeIf { it.isNotEmpty() }

    private fun deleteDigest(
        idField: String,
        id: String,
        writeImpact: DataOutputStream.() -> Unit,
    ): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val sink = object : OutputStream() {
            override fun write(value: Int) = Unit
            override fun write(bytes: ByteArray, offset: Int, count: Int) = Unit
        }
        DataOutputStream(BufferedOutputStream(DigestOutputStream(sink, digest))).use { it.writeImpact() }
        val impactDigest = buildString {
            for (byte in digest.digest()) {
                append(((byte.toInt() and 0xff) ushr 4).digitToChar(16))
                append((byte.toInt() and 0xf).digitToChar(16))
            }
        }
        return CanonicalParams.digestOf(
            idField to JsonPrimitive(id),
            "impactDigest" to JsonPrimitive(impactDigest),
        )
    }

    // DAO 提供稳定顺序。写入行数和字符串长度，避免不同字段边界产生相同的字节序列。
    private inline fun <T> DataOutputStream.writeRows(rows: List<T>, writeRow: (T) -> Unit) {
        writeInt(rows.size)
        rows.forEach(writeRow)
    }

    private fun DataOutputStream.writeText(value: String) {
        writeInt(value.length)
        writeChars(value)
    }

    private fun DataOutputStream.writeIdAndVersion(id: String, version: Long) {
        writeText(id)
        writeLong(version)
    }

    private fun DataOutputStream.writeSchedules(schedules: List<ScheduleEntity>) {
        writeRows(schedules) { schedule ->
            writeIdAndVersion(schedule.id, schedule.updatedAt)
            writeText(schedule.tripId)
            writeText(schedule.placeId)
            writeText(schedule.planDate)
            writeInt(schedule.startMin)
            writeInt(schedule.endMin)
            writeInt(schedule.sortHint)
            writeLong(schedule.createdAt)
        }
    }

    private companion object {
        const val FUNCTION_DELETE_PLACE = "deletePlace"
        const val FUNCTION_DELETE_LIST = "deleteList"
        const val FUNCTION_DELETE_TRIP = "deleteTrip"
        const val FUNCTION_DELETE_CATEGORY = "deleteCategory"
        const val FUNCTION_DELETE_PACKING_ITEM = "deletePackingItem"

        const val STATUS_APPLIED = "APPLIED"
        const val STATUS_CONFLICT = "CONFLICT"
        const val STATUS_REQUIRES_CONFIRMATION = "REQUIRES_CONFIRMATION"
        const val STATUS_IN_USE = "IN_USE"

        const val VERSION_PLACE = "place"
        const val VERSION_LIST = "list"
        const val VERSION_TRIP = "trip"
        const val VERSION_CATEGORY = "category"
        const val VERSION_PACKING_ITEM = "packingItem"

        const val VERSION_PACKING = "packing"
        const val VERSION_PLACES_IN_USE = "placesInUse"
    }
}
