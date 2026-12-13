package com.visualzyzy.chuxingdazi.data.db.dao

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Embedded
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.visualzyzy.chuxingdazi.data.db.entity.CategoryEntity
import com.visualzyzy.chuxingdazi.data.db.entity.ListEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface CategoryDao {

    // 预设分类排最左（按 sort_index），用户新建按创建时间排在后面。
    // 用户新建分类 sort_index=0，只按 sort_index 排序会插进内置分类中间。
    @Query(
        "SELECT * FROM category ORDER BY is_builtin DESC, " +
            "CASE WHEN is_builtin = 1 THEN sort_index ELSE created_at END",
    )
    fun observeAll(): Flow<List<CategoryEntity>>

    @Query(
        "SELECT * FROM category ORDER BY is_builtin DESC, " +
            "CASE WHEN is_builtin = 1 THEN sort_index ELSE created_at END",
    )
    suspend fun getAll(): List<CategoryEntity>

    /**
     * 全部分类及各自的点位数（AppFunctions `getCategories`）：点位数先按 `category_id`
     * 预聚合并以 `LEFT JOIN` 挂回分类行，无点位的分类由 `COALESCE` 落为 0；排序与 [getAll] 一致。
     */
    @Query(
        "SELECT c.*, COALESCE(p.place_count, 0) AS place_count " +
            "FROM category c " +
            "LEFT JOIN (SELECT category_id, COUNT(*) AS place_count FROM place GROUP BY category_id) p " +
            "ON p.category_id = c.id " +
            "ORDER BY c.is_builtin DESC, " +
            "CASE WHEN c.is_builtin = 1 THEN c.sort_index ELSE c.created_at END",
    )
    suspend fun allWithPlaceCount(): List<CategoryCountRow>

    @Query("SELECT * FROM category WHERE id = :id")
    suspend fun getById(id: String): CategoryEntity?

    /** 名称查重（新建/改名实时校验，含内置分类名，§14.1 #33）。 */
    @Query("SELECT * FROM category WHERE name = :name LIMIT 1")
    suspend fun findByName(name: String): CategoryEntity?

    /** 种子数据用 IGNORE：已存在（含用户改过的内置分类）不覆盖，保证幂等（§5.4）。 */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnore(categories: List<CategoryEntity>): List<Long>

    /** 新建/更新走 ABORT / @Update：UNIQUE(name) 冲突时抛 SQLite 异常，由仓库转译。 */
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(category: CategoryEntity)

    @Update
    suspend fun update(category: CategoryEntity)

    @Delete
    suspend fun delete(category: CategoryEntity)
}

@Dao
interface ListDao {

    // sort_index 生效（S27 可排序）；同序号内按创建时间倒序，`id` 兜底保证与分页顺序一致
    @Query("SELECT * FROM list ORDER BY sort_index ASC, created_at DESC, id ASC")
    fun observeAll(): Flow<List<ListEntity>>

    @Query("SELECT * FROM list ORDER BY sort_index ASC, created_at DESC, id ASC")
    suspend fun getAll(): List<ListEntity>

    /**
     * 清单分页（AppFunctions `getLists`）：稳定排序与每行点位数都在 SQL 内完成。
     *
     * 点位数先按 `list_id` 预聚合并以 `LEFT JOIN` 挂回清单行，无点位的清单由 `COALESCE`
     * 落为 0；排序键 `sort_index ASC, created_at DESC, id ASC`
     * （同序号内按创建时间倒序，`id` 兜底保证分页不重不漏）。
     */
    @Query(
        "SELECT l.*, COALESCE(pl.place_count, 0) AS place_count " +
            "FROM list l " +
            "LEFT JOIN (SELECT list_id, COUNT(*) AS place_count FROM place_list GROUP BY list_id) pl " +
            "ON pl.list_id = l.id " +
            "ORDER BY l.sort_index ASC, l.created_at DESC, l.id ASC " +
            "LIMIT :limit OFFSET :offset",
    )
    suspend fun pageWithCounts(limit: Int, offset: Int): List<ListPageRow>

    @Query("SELECT COUNT(*) FROM list")
    suspend fun countAll(): Int

    /** 新建清单排到最前（sort_index = 当前最小值 − 1，保持「新建在上」的直觉）。 */
    @Query("SELECT MIN(sort_index) FROM list")
    suspend fun getMinSortIndex(): Int?

    @Query("SELECT * FROM list WHERE id = :id")
    suspend fun getById(id: String): ListEntity?

    @Query("SELECT * FROM list WHERE name = :name LIMIT 1")
    suspend fun findByName(name: String): ListEntity?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnore(list: ListEntity): Long

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(list: ListEntity)

    @Update
    suspend fun update(list: ListEntity)

    @Delete
    suspend fun delete(list: ListEntity)

    /** 清空所有数据（S13）。 */
    @Query("DELETE FROM list")
    suspend fun deleteAll()
}

/** 分类计数行：分类本体 + 该分类的点位数（SQL 预聚合 JOIN 一次取回）。 */
data class CategoryCountRow(
    @Embedded val category: CategoryEntity,
    @ColumnInfo(name = "place_count") val placeCount: Int,
)

/** 清单分页行：清单本体 + 该清单的点位数（SQL 预聚合 JOIN 一次取回）。 */
data class ListPageRow(
    @Embedded val list: ListEntity,
    @ColumnInfo(name = "place_count") val placeCount: Int,
)
