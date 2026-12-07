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

    /** trim 后为空返回 null；超 100 汉字宽截断；sort_order 同事务取 max+1。 */
    suspend fun addItem(tripId: String, rawName: String): PackingItemEntity?

    suspend fun setDone(id: String, done: Boolean)

    suspend fun deleteItem(id: String)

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

    override suspend fun setDone(id: String, done: Boolean) {
        val current = packingDao.getById(id) ?: return
        if (current.isDone == done) return
        packingDao.update(current.copy(isDone = done, updatedAt = System.currentTimeMillis()))
    }

    override suspend fun deleteItem(id: String) {
        packingDao.deleteById(id)
    }

    override suspend fun restoreItem(item: PackingItemEntity) {
        packingDao.insert(item)
    }
}
