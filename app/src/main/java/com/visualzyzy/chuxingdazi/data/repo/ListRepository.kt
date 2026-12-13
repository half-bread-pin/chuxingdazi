package com.visualzyzy.chuxingdazi.data.repo

import android.database.sqlite.SQLiteConstraintException
import androidx.room.withTransaction
import com.visualzyzy.chuxingdazi.data.db.ChuxingdaziDatabase
import com.visualzyzy.chuxingdazi.data.db.dao.ListDao
import com.visualzyzy.chuxingdazi.data.db.dao.ListPageRow
import com.visualzyzy.chuxingdazi.data.db.dao.PlaceListDao
import com.visualzyzy.chuxingdazi.data.db.entity.ListEntity
import com.visualzyzy.chuxingdazi.data.db.entity.PlaceListEntity
import com.visualzyzy.chuxingdazi.data.db.dao.PlaceInListRow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/** 带版本守卫的清单写入或删除时清单已不存在（读取后被并发删除）。 */
class ListNotFoundException(message: String) : IllegalArgumentException(message)

interface ListRepository {
    fun observeAll(): Flow<List<ListEntity>>
    suspend fun getById(id: String): ListEntity?

    /** @throws NameConflictException 名称重复（S27 实时校验 + 保存置灰） */
    suspend fun create(name: String, color: String?): ListEntity

    /**
     * 带版本守卫的改名：同一事务内做版本比对、重名检查与写入，新版本按 `max(now, old + 1)` 推进。
     *
     * - `expectedUpdatedAt` 必须为正数；与当前 `list.updatedAt` 不等 → [VersionConflictException]，不写入；
     * - 重名 → [NameConflictException]；
     * - 名称没有实际变化 → 不写库、不推进版本，直接返回当前清单。
     *
     * @throws ListNotFoundException 清单已不存在
     *
     * UI 的“清单改名”仍走本方法（内部委托 [updateVersioned]，不改 UI 语义）。
     */
    suspend fun renameVersioned(listId: String, expectedUpdatedAt: Long, newName: String): ListEntity

    /**
     * 带版本守卫的修改清单（名称与颜色）：同一事务内做版本比对、重名检查与写入，
     * 新版本按 `max(now, old + 1)` 推进。
     *
     * - `newName == null` 表示不改名；非 null 时 trim 后不能为空，且不能与其它清单重名；
     * - `colorProvided == false` 表示不改颜色；`true` 时 `newColor == null` 表示清空为默认灰，
     *   非 null 必须是 `#RRGGBB`，否则抛 [IllegalArgumentException]；
     * - 目标名称与目标颜色都与当前相同 → 不写库、不推进版本，直接返回当前清单。
     *
     * @throws ListNotFoundException 清单已不存在（[IllegalArgumentException] 子类）
     * @throws IllegalArgumentException 版本参数非正数、名称为空或颜色格式非法
     */
    suspend fun updateVersioned(
        listId: String,
        expectedUpdatedAt: Long,
        newName: String?,
        colorProvided: Boolean,
        newColor: String?,
    ): ListEntity

    suspend fun setColor(id: String, color: String?)

    /**
     * S27 清单排序——direction=-1 上移 / +1 下移。
     * 实现按当前显示序整体重新编号 0..n-1 后交换两者（存量数据 sort_index 恒 0 也能正确交换）。
     *
     * 排序会推进被移动及 `sortIndex` 变化清单的 `updatedAt`；持有旧 `expectedUpdatedAt`
     * 的后续版本化写入会收到 [VersionConflictException]，需先重新读取清单。
     */
    suspend fun move(id: String, direction: Int)

    /**
     * 删清单（§5.3 删除语义）：只删 place_list 关系，点位、行程都不受影响。
     */
    suspend fun delete(listId: String)

    suspend fun listDeleteImpact(listId: String): List<PlaceListEntity>

    /**
     * 同一事务内复核清单版本和关系快照，然后删清单与其全部点位关系。
     *
     * @return 实际删除的清单关系数
     * @throws ListNotFoundException 清单已不存在（[IllegalArgumentException] 子类）
     * @throws VersionConflictException 清单版本或关系快照不一致
     */
    suspend fun listDeleteVersioned(
        listId: String,
        expectedUpdatedAt: Long,
        expectedRelations: List<PlaceListEntity>,
    ): Int

    suspend fun addPlace(placeId: String, listId: String)
    suspend fun removePlace(placeId: String, listId: String)

    /** 点位是否已在清单里；只做存在性判断。 */
    suspend fun isPlaceInList(placeId: String, listId: String): Boolean

    suspend fun placesInList(listId: String): List<PlaceInListRow>
    suspend fun countInListSync(listId: String): Int

    /**
     * 服务端分页读取清单（AppFunctions `getLists`）：排序 `sortIndex ASC, createdAt DESC, id ASC`
     * 与每行点位数都在 SQL 内完成，页行与总数在同一读事务内取回。
     */
    suspend fun pageWithCounts(offset: Int, limit: Int): ListPageResult

    /** S28 清单详情：清单内点位实时流（place/place_list 任一变化即刷新）。 */
    fun observePlacesInList(listId: String): Flow<List<PlaceInListRow>>

    /** S28 添加浮层：清单成员 id 集合实时流。 */
    fun observePlaceIdsInList(listId: String): Flow<Set<String>>

    /** S04 清单筛选（多选）：多个清单点位 id 的并集（清单数量小，逐清单查再并集）。 */
    suspend fun placeIdsInLists(listIds: Collection<String>): Set<String>
}

/** 清单分页结果：当前页行（含点位数）+ 清单总数（同一读事务快照）。 */
data class ListPageResult(
    val items: List<ListPageRow>,
    val total: Int,
)

@Singleton
class ListRepositoryImpl @Inject constructor(
    private val db: ChuxingdaziDatabase,
    private val listDao: ListDao,
    private val placeListDao: PlaceListDao,
) : ListRepository {

    override fun observeAll(): Flow<List<ListEntity>> = listDao.observeAll()

    override suspend fun getById(id: String): ListEntity? = listDao.getById(id)

    override suspend fun create(name: String, color: String?): ListEntity {
        val now = System.currentTimeMillis()
        val entity = ListEntity(
            id = java.util.UUID.randomUUID().toString(),
            name = name.trim(),
            color = color,
            sortIndex = (listDao.getMinSortIndex() ?: 0) - 1, // 新建排最前
            createdAt = now,
            updatedAt = now,
        )
        return try {
            listDao.insert(entity)
            entity
        } catch (e: SQLiteConstraintException) {
            throw NameConflictException("已有同名清单：${entity.name}")
        }
    }

    override suspend fun renameVersioned(
        listId: String,
        expectedUpdatedAt: Long,
        newName: String,
    ): ListEntity = updateVersioned(
        listId = listId,
        expectedUpdatedAt = expectedUpdatedAt,
        newName = newName,
        colorProvided = false,
        newColor = null,
    )

    override suspend fun updateVersioned(
        listId: String,
        expectedUpdatedAt: Long,
        newName: String?,
        colorProvided: Boolean,
        newColor: String?,
    ): ListEntity {
        Versioning.requireExpected(expectedUpdatedAt)
        val name = newName?.trim()
        if (name != null) require(name.isNotEmpty()) { "清单名称不能为空" }
        if (colorProvided && newColor != null) {
            require(COLOR_PATTERN.matches(newColor)) { "颜色必须是 #RRGGBB 格式" }
        }
        return db.withTransaction {
            val current = listDao.getById(listId) ?: throw ListNotFoundException("清单不存在")
            if (current.updatedAt != expectedUpdatedAt) {
                throw VersionConflictException(expectedUpdatedAt, current.updatedAt)
            }
            if (name != null) {
                val conflict = listDao.findByName(name)
                if (conflict != null && conflict.id != listId) {
                    throw NameConflictException("已有同名清单：${conflict.name}")
                }
            }
            val targetName = name ?: current.name
            val targetColor = if (colorProvided) newColor else current.color
            if (targetName == current.name && targetColor == current.color) {
                return@withTransaction current
            }

            val updated = current.copy(
                name = targetName,
                color = targetColor,
                updatedAt = Versioning.next(System.currentTimeMillis(), current.updatedAt),
            )
            listDao.update(updated)
            updated
        }
    }

    override suspend fun setColor(id: String, color: String?) {
        // 同一写事务内重读当前行，只改颜色并相对当前版本单调推进，避免覆盖并发改名/排序。
        db.withTransaction {
            val current = listDao.getById(id) ?: return@withTransaction
            listDao.update(
                current.copy(
                    color = color,
                    updatedAt = Versioning.next(System.currentTimeMillis(), current.updatedAt),
                ),
            )
        }
    }

    override suspend fun move(id: String, direction: Int) {
        db.withTransaction {
            val lists = listDao.getAll() // 已按显示序
            val idx = lists.indexOfFirst { it.id == id }
            val target = idx + direction
            if (idx < 0 || target !in lists.indices) return@withTransaction
            val now = System.currentTimeMillis()
            // 全表重编号消化存量数据恒 0 sort_index，再交换两个位置
            lists.forEachIndexed { i, list ->
                val newIdx = when (list.id) {
                    lists[idx].id -> target
                    lists[target].id -> idx
                    else -> i
                }
                if (newIdx != list.sortIndex) {
                    listDao.update(
                        list.copy(
                            sortIndex = newIdx,
                            updatedAt = Versioning.next(now, list.updatedAt),
                        ),
                    )
                }
            }
        }
    }

    override suspend fun delete(listId: String) {
        listDao.getById(listId)?.let { listDao.delete(it) }
    }

    override suspend fun listDeleteImpact(listId: String): List<PlaceListEntity> =
        placeListDao.relationsForList(listId)

    override suspend fun listDeleteVersioned(
        listId: String,
        expectedUpdatedAt: Long,
        expectedRelations: List<PlaceListEntity>,
    ): Int {
        Versioning.requireExpected(expectedUpdatedAt)
        return db.withTransaction {
            val current = listDao.getById(listId) ?: throw ListNotFoundException("清单不存在")
            if (current.updatedAt != expectedUpdatedAt) {
                throw VersionConflictException(expectedUpdatedAt, current.updatedAt)
            }
            val relations = listDeleteImpact(listId)
            if (relations != expectedRelations) {
                throw VersionConflictException(expectedUpdatedAt, current.updatedAt)
            }
            placeListDao.deleteAllForList(listId)
            listDao.delete(current)
            relations.size
        }
    }

    override suspend fun addPlace(placeId: String, listId: String) {
        placeListDao.insertIgnore(PlaceListEntity(placeId, listId, System.currentTimeMillis()))
    }

    override suspend fun removePlace(placeId: String, listId: String) {
        placeListDao.remove(placeId, listId)
    }

    override suspend fun isPlaceInList(placeId: String, listId: String): Boolean =
        placeListDao.isPlaceInList(placeId, listId)

    override suspend fun placesInList(listId: String): List<PlaceInListRow> = placeListDao.placesInList(listId)

    override fun observePlacesInList(listId: String): Flow<List<PlaceInListRow>> =
        placeListDao.observePlacesInList(listId)

    override fun observePlaceIdsInList(listId: String): Flow<Set<String>> =
        placeListDao.observePlaceIdsInList(listId)
            .map { rows -> rows.toSet() } // kotlinx Flow.map

    override suspend fun countInListSync(listId: String): Int = placeListDao.countInList(listId)

    override suspend fun pageWithCounts(offset: Int, limit: Int): ListPageResult = db.withTransaction {
        ListPageResult(
            items = listDao.pageWithCounts(limit, offset),
            total = listDao.countAll(),
        )
    }

    override suspend fun placeIdsInLists(listIds: Collection<String>): Set<String> =
        listIds.flatMap { observePlaceIdsInList(it).first() }.toSet()

    private companion object {
        val COLOR_PATTERN = Regex("^#[0-9A-Fa-f]{6}$")
    }
}
