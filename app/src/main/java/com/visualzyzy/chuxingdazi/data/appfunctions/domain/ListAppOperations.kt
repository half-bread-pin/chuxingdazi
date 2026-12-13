package com.visualzyzy.chuxingdazi.data.appfunctions.domain

import androidx.room.withTransaction
import com.visualzyzy.chuxingdazi.data.appfunctions.common.AppFunctionFailure
import com.visualzyzy.chuxingdazi.data.appfunctions.common.AppFunctionWriteGate
import com.visualzyzy.chuxingdazi.data.appfunctions.common.CanonicalParams
import com.visualzyzy.chuxingdazi.data.appfunctions.common.Paging
import com.visualzyzy.chuxingdazi.data.appfunctions.common.RequestLedger
import com.visualzyzy.chuxingdazi.data.appfunctions.model.CreateListParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.CreateListResult
import com.visualzyzy.chuxingdazi.data.appfunctions.model.GetListsParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.ListPage
import com.visualzyzy.chuxingdazi.data.appfunctions.model.ListSummary
import com.visualzyzy.chuxingdazi.data.appfunctions.model.PlaceListRelationParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.PlaceListRelationResult
import com.visualzyzy.chuxingdazi.data.appfunctions.model.UpdateListParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.UpdateListResult
import com.visualzyzy.chuxingdazi.data.db.ChuxingdaziDatabase
import com.visualzyzy.chuxingdazi.data.db.entity.ListEntity
import com.visualzyzy.chuxingdazi.data.repo.ListRepository
import com.visualzyzy.chuxingdazi.data.repo.NameConflictException
import com.visualzyzy.chuxingdazi.data.repo.PlaceRepository
import com.visualzyzy.chuxingdazi.data.repo.VersionConflictException
import javax.inject.Inject
import kotlinx.serialization.json.JsonPrimitive

/**
 * 清单域的应用服务：分页读取、创建、修改（名称/颜色）与「清单-点位」关系维护。
 *
 * 约定：
 * - 不引用 `androidx.appfunctions` 类型，也不标 `@RequiresApi(36)`；只抛内部
 *   [AppFunctionFailure]，由入口薄层映射成官方异常。
 * - 名称解析统一走 [CanonicalParams.normalizeName]：trim、按码点/字素簇截断并回传是否截断。
 * - 写入的串行临界区：创建型（`createList`）由 [RequestLedger.execute] 内部持锁；
 *   非账本写入（修改清单、关系增删）由本服务显式进入 [AppFunctionWriteGate]，与「清空数据」互斥。
 */
class ListAppOperations @Inject constructor(
    private val db: ChuxingdaziDatabase,
    private val listRepository: ListRepository,
    private val placeRepository: PlaceRepository,
    private val ledger: RequestLedger,
) {

    /**
     * 分页读取清单：排序（`sortIndex ASC, createdAt DESC, id ASC`）与每行点位数都在 SQL 内完成，
     * 页行与总数同一次读事务取回。
     *
     * 清单重排会推进被移动/序号变化清单的 `updatedAt`；基于旧 `expectedUpdatedAt` 的
     * `updateList` 会返回 `CONFLICT`，需要重新读取清单后再写。
     */
    suspend fun getLists(offset: Int?, limit: Int?): ListPage {
        val request = Paging.resolve(offset, limit)
        val page = listRepository.pageWithCounts(request.offset, request.limit)
        return ListPage(
            items = page.items.map { it.list.toListSummary(it.placeCount) },
            total = page.total,
            offset = request.offset,
            limit = request.limit,
            hasMore = request.offset + page.items.size < page.total,
        )
    }

    /**
     * 新建清单。同一 `requestId` + 同参数重放首次结果，不重复插入；
     * 同 `requestId` + 不同参数按参数冲突拒绝。
     */
    suspend fun createList(params: CreateListParams): CreateListResult {
        val requestId = params.requestId?.trim().orEmpty()
        if (requestId.isEmpty()) {
            throw AppFunctionFailure.invalidArgument("requestId 不能为空；同一次创建的重试复用同一 requestId，新建另一个对象才换新值")
        }
        val normalized = CanonicalParams.normalizeName(params.name.orEmpty(), label = "清单名称")
        val color = normalizeColor(params.colorHex)
        val digest = CanonicalParams.digestOf(
            "name" to JsonPrimitive(normalized.value),
            "color" to CanonicalParams.nullableText(color),
        )

        val outcome = ledger.execute(
            functionName = "createList",
            requestId = requestId,
            paramsDigest = digest,
            serializer = CreateListResult.serializer(),
        ) {
            val entity = try {
                listRepository.create(normalized.value, color)
            } catch (conflict: NameConflictException) {
                throw AppFunctionFailure.elementAlreadyExists(conflict.message ?: "已有同名清单")
            }
            CreateListResult(
                list = entity.toListSummary(placeCount = 0),
                nameTruncated = normalized.truncated,
            )
        }
        return outcome.value
    }

    /**
     * 带版本守卫的修改清单（名称/颜色）：版本不一致返回 `CONFLICT` 与当前清单，不写入；
     * 目标名称与目标颜色都与当前相同视为无变化（`APPLIED`，版本不推进）。
     *
     * 校验顺序与契约 #8 一致：id → 清单存在 → 版本参数 → 名称/颜色参数。
     * 多错并存时先报「清单不存在」，不把不存在的 id 误报成参数错误。
     */
    suspend fun updateList(params: UpdateListParams): UpdateListResult {
        val listId = requireId(params.listId, "清单 listId")

        return AppFunctionWriteGate.withWriteAccess {
            listRepository.getById(listId)
                ?: throw AppFunctionFailure.elementNotFound("清单不存在；请先调用 getLists 确认 listId 是否最新（可能已被删除）")

            val expected = params.expectedUpdatedAt
            if (expected == null || expected <= 0) {
                throw AppFunctionFailure.invalidArgument("expectedUpdatedAt 必须是正数；请先调用 getLists 读取最新 updatedAt 后原样回传，不要传 0 或自造")
            }
            val normalized = params.name?.let { CanonicalParams.normalizeName(it, label = "清单名称") }
            val colorProvided = params.colorHex != null
            val color = if (colorProvided) normalizeColor(params.colorHex) else null

            val updated = try {
                listRepository.updateVersioned(
                    listId = listId,
                    expectedUpdatedAt = expected,
                    newName = normalized?.value,
                    colorProvided = colorProvided,
                    newColor = color,
                )
            } catch (conflict: VersionConflictException) {
                val current = listRepository.getById(listId)
                    ?: throw AppFunctionFailure.elementNotFound("清单不存在；请先调用 getLists 确认 listId 是否最新（可能已被删除）")
                return@withWriteAccess UpdateListResult(
                    status = STATUS_CONFLICT,
                    list = current.toListSummary(listRepository.countInListSync(current.id)),
                    nameTruncated = false,
                )
            } catch (nameConflict: NameConflictException) {
                throw AppFunctionFailure.elementAlreadyExists(nameConflict.message ?: "已有同名清单")
            } catch (illegal: IllegalArgumentException) {
                // updateVersioned 在事务内发现行已消失时抛 IllegalArgumentException；
                // 名称/颜色与版本参数已在本方法前置校验，这里只可能是「清单不存在」。
                throw AppFunctionFailure.elementNotFound("清单不存在或已被删除；请先调用 getLists 确认 listId 是否最新")
            }

            UpdateListResult(
                status = STATUS_APPLIED,
                list = updated.toListSummary(listRepository.countInListSync(updated.id)),
                nameTruncated = normalized?.truncated ?: false,
            )
        }
    }

    /** 只建立清单-点位关系，不修改点位本身；已存在返回 `ALREADY_PRESENT`。 */
    suspend fun addPlaceToList(params: PlaceListRelationParams): PlaceListRelationResult =
        mutateRelation(params, add = true)

    /** 只断开关联，不删除点位或行程安排；原本不存在返回 `ALREADY_ABSENT`。 */
    suspend fun removePlaceFromList(params: PlaceListRelationParams): PlaceListRelationResult =
        mutateRelation(params, add = false)

    private suspend fun mutateRelation(
        params: PlaceListRelationParams,
        add: Boolean,
    ): PlaceListRelationResult {
        val listId = requireId(params.listId, "清单 listId")
        val placeId = requireId(params.placeId, "点位 placeId")

        return AppFunctionWriteGate.withWriteAccess {
            db.withTransaction {
                listRepository.getById(listId)
                    ?: throw AppFunctionFailure.elementNotFound("清单不存在；请先调用 getLists 确认 listId 是否最新（可能已被删除）")
                placeRepository.getById(placeId)
                    ?: throw AppFunctionFailure.elementNotFound("点位不存在；请先调用 getPlaceDetails 确认 placeId 是否最新（可能已被删除）")

                val present = listRepository.isPlaceInList(placeId, listId)
                if (add && !present) {
                    listRepository.addPlace(placeId, listId)
                } else if (!add && present) {
                    listRepository.removePlace(placeId, listId)
                }

                PlaceListRelationResult(
                    status = when {
                        add && !present -> STATUS_ADDED
                        add -> STATUS_ALREADY_PRESENT
                        present -> STATUS_REMOVED
                        else -> STATUS_ALREADY_ABSENT
                    },
                    listId = listId,
                    placeId = placeId,
                    placeCount = listRepository.countInListSync(listId),
                )
            }
        }
    }

    private fun requireId(value: String?, field: String): String {
        val trimmed = value?.trim().orEmpty()
        if (trimmed.isEmpty()) {
            throw AppFunctionFailure.invalidArgument("$field 不能为空；请传入有效 id")
        }
        return trimmed
    }

    /** 空或省略 → null（默认灰）；非空必须是 #RRGGBB。 */
    private fun normalizeColor(raw: String?): String? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        if (!COLOR_PATTERN.matches(trimmed)) {
            throw AppFunctionFailure.invalidArgument("colorHex 必须是 #RRGGBB 格式")
        }
        return trimmed
    }

    private companion object {
        const val STATUS_APPLIED = "APPLIED"
        const val STATUS_CONFLICT = "CONFLICT"
        const val STATUS_ADDED = "ADDED"
        const val STATUS_ALREADY_PRESENT = "ALREADY_PRESENT"
        const val STATUS_REMOVED = "REMOVED"
        const val STATUS_ALREADY_ABSENT = "ALREADY_ABSENT"

        val COLOR_PATTERN = Regex("^#[0-9A-Fa-f]{6}$")
    }
}

/** 清单实体到函数模型：点位数由调用方按需实时计数。 */
internal fun ListEntity.toListSummary(placeCount: Int): ListSummary =
    ListSummary(
        listId = id,
        name = name,
        colorHex = color,
        placeCount = placeCount,
        updatedAt = updatedAt,
    )
