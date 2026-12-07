package com.visualzyzy.chuxingdazi.data.db.dao

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.visualzyzy.chuxingdazi.data.db.entity.PackingItemEntity
import kotlinx.coroutines.flow.Flow

/** 物资清单计数行（入口 chip / 进度卡 / 筛选栏共用，空表时 COUNT 返回一行 0）。 */
data class PackingCountRow(
    @ColumnInfo(name = "total") val total: Int,
    @ColumnInfo(name = "done") val done: Int,
)

@Dao
interface PackingDao {

    @Query("SELECT * FROM packing_item WHERE trip_id = :tripId ORDER BY sort_order, created_at")
    fun observeForTrip(tripId: String): Flow<List<PackingItemEntity>>

    @Query(
        "SELECT COUNT(*) AS total, " +
            "COALESCE(SUM(CASE WHEN is_done = 1 THEN 1 ELSE 0 END), 0) AS done " +
            "FROM packing_item WHERE trip_id = :tripId",
    )
    fun observeCount(tripId: String): Flow<PackingCountRow>

    @Query("SELECT COALESCE(MAX(sort_order) + 1, 0) FROM packing_item WHERE trip_id = :tripId")
    suspend fun nextSortOrder(tripId: String): Int

    @Query("SELECT * FROM packing_item WHERE id = :id")
    suspend fun getById(id: String): PackingItemEntity?

    /** 备份导出（全表，含 is_done；DTO 只挑 id/tripId/name/sortOrder）。 */
    @Query("SELECT * FROM packing_item")
    suspend fun allForBackup(): List<PackingItemEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(item: PackingItemEntity)

    @Update
    suspend fun update(item: PackingItemEntity)

    @Query("DELETE FROM packing_item WHERE id = :id")
    suspend fun deleteById(id: String)

    /** 清空数据（S13）显式调用。 */
    @Query("DELETE FROM packing_item")
    suspend fun deleteAll()
}
