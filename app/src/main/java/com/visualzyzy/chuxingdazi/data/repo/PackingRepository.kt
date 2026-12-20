package com.visualzyzy.chuxingdazi.data.repo

import androidx.room.withTransaction
import com.visualzyzy.chuxingdazi.data.db.ChuxingdaziDatabase
import com.visualzyzy.chuxingdazi.data.db.dao.PackingCountRow
import com.visualzyzy.chuxingdazi.data.db.dao.PackingDao
import com.visualzyzy.chuxingdazi.data.db.entity.PackingItemEntity
import com.visualzyzy.chuxingdazi.ui.common.NameLimit
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow

/** 物资名称上限（单位 = 中文汉字宽：中文/全角按 1、半角按 0.5）。UI 与仓库共用。 */
const val PACKING_NAME_MAX_WIDTH = 100f

interface PackingRepository {
    fun observeItems(tripId: String): Flow<List<PackingItemEntity>>
    fun observeCount(tripId: String): Flow<PackingCountRow>

    /**
     * 一次性读取某行程的全部物资（排序同 [observeItems]）。
     *
     * 与 Flow 版本的区别：可安全地在 Room 事务内调用（AppFunctions 的账本 block 内）。
     */
    suspend fun items(tripId: String): List<PackingItemEntity>

    /** 一次性计数（同上，事务内可用）。 */
    suspend fun countNow(tripId: String): PackingCountRow

    /** 按 id 读单条（UI 勾选前取当前版本用）。 */
    suspend fun getById(id: String): PackingItemEntity?

    /** trim 后为空返回 null；超 100 汉字宽截断；sort_order 同事务取 max+1。 */
    suspend fun addItem(tripId: String, rawName: String): PackingItemEntity?

    /**
     * 带版本守卫的勾选：同一事务内做版本比对与写入，新版本按 `max(now, old + 1)` 推进。
     *
     * - `expectedUpdatedAt` 必须为正数；与当前 `item.updatedAt` 不等 → [VersionConflictException]，不写入；
     * - 勾选状态本来就是 `done` → 幂等：不写库、不推进版本，返回当前条目。
     *
     * UI 与 AppFunctions 的“物资勾选”都必须走本方法。
     */
    suspend fun setDoneVersioned(itemId: String, expectedUpdatedAt: Long, done: Boolean): PackingItemEntity

    suspend fun deleteItem(id: String)

    /**
     * 带版本守卫的删物资：同一事务内校验归属与版本 → 删除。
     *
     * @return 被删除前的条目快照
     * @throws IllegalArgumentException 条目不存在或不属于该行程
     * @throws VersionConflictException 条目版本不一致
     */
    suspend fun packingItemDeleteVersioned(
        tripId: String,
        itemId: String,
        expectedUpdatedAt: Long,
    ): PackingItemEntity

    /** 撤销：原 id、原 sort_order、原 is_done 原样插回。 */
    suspend fun restoreItem(item: PackingItemEntity)
}

@Singleton
class PackingRepositoryImpl @Inject constructor(
    private val db: ChuxingdaziDatabase,
    private val packingDao: PackingDao,
) : PackingRepository {

    override fun observeItems(tripId: String): Flow<List<PackingItemEntity>> =
        packingDao.observeForTrip(tripId)

    override fun observeCount(tripId: String): Flow<PackingCountRow> = packingDao.observeCount(tripId)

    override suspend fun items(tripId: String): List<PackingItemEntity> = packingDao.forTrip(tripId)

    override suspend fun countNow(tripId: String): PackingCountRow = packingDao.countForTrip(tripId)

    override suspend fun getById(id: String): PackingItemEntity? = packingDao.getById(id)

    override suspend fun addItem(tripId: String, rawName: String): PackingItemEntity? {
        if (tripId.isBlank()) return null
        val name = NameLimit.truncateTo(rawName.trim(), PACKING_NAME_MAX_WIDTH)
        if (name.isBlank()) return null
        return db.withTransaction {
            val now = System.currentTimeMillis()
            val item = PackingItemEntity(
                id = UUID.randomUUID().toString(),
                tripId = tripId,
                name = name,
                isDone = false,
                sortOrder = packingDao.nextSortOrder(tripId),
                createdAt = now,
                updatedAt = now,
            )
            packingDao.insert(item)
            item
        }
    }

    override suspend fun setDoneVersioned(
        itemId: String,
        expectedUpdatedAt: Long,
        done: Boolean,
    ): PackingItemEntity {
        Versioning.requireExpected(expectedUpdatedAt)
        return db.withTransaction {
            val current = packingDao.getById(itemId) ?: throw IllegalArgumentException("物资条目不存在")
            if (current.updatedAt != expectedUpdatedAt) {
                throw VersionConflictException(expectedUpdatedAt, current.updatedAt)
            }
            if (current.isDone == done) return@withTransaction current

            val updated = current.copy(
                isDone = done,
                updatedAt = Versioning.next(System.currentTimeMillis(), current.updatedAt),
            )
            packingDao.update(updated)
            updated
        }
    }

    override suspend fun deleteItem(id: String) {
        packingDao.deleteById(id)
    }

    override suspend fun packingItemDeleteVersioned(
        tripId: String,
        itemId: String,
        expectedUpdatedAt: Long,
    ): PackingItemEntity {
        Versioning.requireExpected(expectedUpdatedAt)
        return db.withTransaction {
            val current = packingDao.getById(itemId)
                ?: throw IllegalArgumentException("物资条目不存在")
            require(current.tripId == tripId) { "物资不属于该行程" }
            if (current.updatedAt != expectedUpdatedAt) {
                throw VersionConflictException(expectedUpdatedAt, current.updatedAt)
            }
            packingDao.deleteById(itemId)
            current
        }
    }

    override suspend fun restoreItem(item: PackingItemEntity) {
        db.withTransaction {
            // 撤销可安全重试，已恢复且后来被编辑的物资不能被旧快照覆盖。
            val current = packingDao.getById(item.id)
            when {
                current == null -> packingDao.insert(item)
                current != item -> throw VersionConflictException(item.updatedAt, current.updatedAt)
                else -> Unit
            }
        }
    }
}
