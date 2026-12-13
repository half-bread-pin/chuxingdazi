package com.visualzyzy.chuxingdazi.data.db.dao

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.visualzyzy.chuxingdazi.data.db.entity.ListEntity
import com.visualzyzy.chuxingdazi.data.db.entity.PlaceEntity
import com.visualzyzy.chuxingdazi.data.db.entity.PlaceListEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface PlaceDao {

    /** 默认 ABORT：UNIQUE(name, lat, lng) 兜底会抛异常，由仓库转译为重复点位（§14.1 #34）。 */
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(place: PlaceEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnore(places: List<PlaceEntity>)

    @Update
    suspend fun update(place: PlaceEntity)

    @Delete
    suspend fun delete(place: PlaceEntity)

    @Query("DELETE FROM place WHERE id = :id")
    suspend fun deleteById(id: String)

    /** 清空所有数据（S13）。 */
    @Query("DELETE FROM place")
    suspend fun deleteAll()

    @Query("SELECT * FROM place WHERE id = :id")
    suspend fun getById(id: String): PlaceEntity?

    /** S08 编辑页：点位变化实时回流（S06 调整模式保存后自动刷新）。 */
    @Query("SELECT * FROM place WHERE id = :id")
    fun observeById(id: String): Flow<PlaceEntity?>

    @Query("SELECT * FROM place ORDER BY created_at DESC")
    fun observeAll(): Flow<List<PlaceEntity>>

    @Query("SELECT * FROM place ORDER BY created_at DESC")
    suspend fun getAll(): List<PlaceEntity>

    @Query("SELECT * FROM place WHERE category_id = :categoryId ORDER BY created_at DESC")
    suspend fun getByCategory(categoryId: String): List<PlaceEntity>

    /**
     * 点位分页（AppFunctions `getPlaces`）：过滤、稳定排序与 `LIMIT/OFFSET` 全部在 SQL 内完成。
     *
     * 所有外部值都是命名参数绑定，SQL 文本不拼接任何调用方输入。`pattern` 由仓库层把
     * `\`、`%`、`_` 转义后包成 `%...%`；这里固定 `ESCAPE '\'`，让通配符按字面字符匹配。
     * 过滤谓词必须与 [countPlaces] 逐字一致，否则总数与页内容会错位。
     */
    @Query(
        "SELECT p.* FROM place p WHERE " +
            "(:categoryId IS NULL OR p.category_id = :categoryId) AND " +
            "(:visited IS NULL OR p.visited = :visited) AND " +
            "(:pattern IS NULL OR p.name LIKE :pattern ESCAPE '\\') AND " +
            "(:listId IS NULL OR p.id IN " +
            "(SELECT pl.place_id FROM place_list pl WHERE pl.list_id = :listId)) " +
            "ORDER BY p.created_at DESC, p.id ASC LIMIT :limit OFFSET :offset",
    )
    suspend fun pagePlaces(
        categoryId: String?,
        visited: Boolean?,
        pattern: String?,
        listId: String?,
        limit: Int,
        offset: Int,
    ): List<PlaceEntity>

    /** [pagePlaces] 的计数版：谓词逐字一致，不带排序与分页。 */
    @Query(
        "SELECT COUNT(*) FROM place p WHERE " +
            "(:categoryId IS NULL OR p.category_id = :categoryId) AND " +
            "(:visited IS NULL OR p.visited = :visited) AND " +
            "(:pattern IS NULL OR p.name LIKE :pattern ESCAPE '\\') AND " +
            "(:listId IS NULL OR p.id IN " +
            "(SELECT pl.place_id FROM place_list pl WHERE pl.list_id = :listId))",
    )
    suspend fun countPlaces(
        categoryId: String?,
        visited: Boolean?,
        pattern: String?,
        listId: String?,
    ): Int

    /** POI uid 查重（S05：命中提示「已在库」，非唯一索引）。 */
    @Query("SELECT * FROM place WHERE poi_uid = :poiUid LIMIT 1")
    suspend fun findByPoiUid(poiUid: String): PlaceEntity?

    /** 同名点位（应用层再按距离 <5m 硬拦；SQL 算不了球面距离，Kotlin 侧过滤）。 */
    @Query("SELECT * FROM place WHERE name = :name")
    suspend fun findSameName(name: String): List<PlaceEntity>

    @Query("SELECT COUNT(*) FROM place WHERE category_id = :categoryId")
    suspend fun countByCategory(categoryId: String): Int

    /** 删自定义分类时，把名下点位整体迁到 other（§5.2 注释；事务由仓库包）。 */
    @Query("UPDATE place SET category_id = :toCategoryId, updated_at = :now WHERE category_id = :fromCategoryId")
    suspend fun moveCategory(fromCategoryId: String, toCategoryId: String, now: Long)

    /** S04 分类胶囊 / S28 分类筛选的数量角标。 */
    @Query("SELECT COUNT(*) FROM place")
    suspend fun countAll(): Int

    // ---- 区域记录 ----
    // 「省份表 / 省份-城市记录表」= 下面的 GROUP BY 聚合（走 idx_place_region 覆盖索引，索引扫描不回表）；
    // 「省份-点位 / 城市-点位记录表」= place 行本体（province/city 列），按区域查点位走同一索引。

    /** S04 按照地区筛选：已有点位的省份清单（省份表），带每省点位数。 */
    @Query(
        "SELECT province AS name, COUNT(*) AS placeCount FROM place " +
            "WHERE province IS NOT NULL AND province != '' " +
            "GROUP BY province ORDER BY placeCount DESC, name",
    )
    fun observeProvinceCounts(): Flow<List<RegionCountRow>>

    /** S04 按照地区筛选：每个省份下的已用城市（省份-城市记录表），带数量。 */
    @Query(
        "SELECT province, city, COUNT(*) AS placeCount FROM place " +
            "WHERE province IS NOT NULL AND province != '' AND city IS NOT NULL AND city != '' " +
            "GROUP BY province, city ORDER BY province, placeCount DESC, city",
    )
    fun observeProvinceCityCounts(): Flow<List<RegionCityCountRow>>

    /** 自愈：region 还没回填的点位，分批取。 */
    @Query(
        "SELECT * FROM place WHERE province IS NULL OR province = '' OR city IS NULL OR city = '' " +
            "ORDER BY created_at DESC LIMIT :limit",
    )
    suspend fun getPlacesMissingRegion(limit: Int): List<PlaceEntity>

    @Query("SELECT COUNT(*) FROM place WHERE province IS NULL OR province = '' OR city IS NULL OR city = ''")
    suspend fun countMissingRegion(): Int

    /** S04「地区未知」胶囊：region 信息不全的点位数，实时流。 */
    @Query("SELECT COUNT(*) FROM place WHERE province IS NULL OR province = '' OR city IS NULL OR city = ''")
    fun observeUnknownRegionCount(): Flow<Int>

    /**
     * 自愈回填一行的 province/city：不刷新 updated_at——后台自愈不该把「最近编辑」类
     * 排序/展示打乱；province/city 不是用户编辑的内容。
     */
    @Query("UPDATE place SET province = :province, city = :city WHERE id = :id")
    suspend fun setRegion(id: String, province: String?, city: String?)
}

/** 「省份表」聚合行：name=省份名，placeCount=该省已有点位数。 */
data class RegionCountRow(val name: String, val placeCount: Int)

/** 「省份-城市记录表」聚合行。 */
data class RegionCityCountRow(
    val province: String,
    val city: String,
    val placeCount: Int,
)

/** 点位在清单里的行（S28 列表用）。 */
data class PlaceInListRow(
    @androidx.room.Embedded val place: PlaceEntity,
    @androidx.room.ColumnInfo(name = "added_at_in_list") val addedAtInList: Long,
)

@Dao
interface PlaceListDao {

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnore(placeList: PlaceListEntity)

    @Query("DELETE FROM place_list WHERE place_id = :placeId AND list_id = :listId")
    suspend fun remove(placeId: String, listId: String)

    @Query(
        "SELECT p.*, pl.added_at AS added_at_in_list FROM place_list pl " +
            "JOIN place p ON p.id = pl.place_id WHERE pl.list_id = :listId " +
            "ORDER BY pl.added_at DESC",
    )
    suspend fun placesInList(listId: String): List<PlaceInListRow>

    /** S28 清单详情：清单内点位的实时流（JOIN 同时观察 place/place_list 两表）。 */
    @Query(
        "SELECT p.*, pl.added_at AS added_at_in_list FROM place_list pl " +
            "JOIN place p ON p.id = pl.place_id WHERE pl.list_id = :listId " +
            "ORDER BY pl.added_at DESC",
    )
    fun observePlacesInList(listId: String): Flow<List<PlaceInListRow>>

    /** S28 添加浮层：某清单的成员 id 集合（排除已加入用）。 */
    @Query("SELECT place_id FROM place_list WHERE list_id = :listId")
    fun observePlaceIdsInList(listId: String): Flow<List<String>>

    @Query("SELECT COUNT(*) FROM place_list WHERE list_id = :listId")
    suspend fun countInList(listId: String): Int

    @Query("SELECT * FROM place_list WHERE list_id = :listId ORDER BY place_id")
    suspend fun relationsForList(listId: String): List<PlaceListEntity>

    /** 点位是否已在清单里；只做存在性判断，不读出整张关系表。 */
    @Query("SELECT EXISTS(SELECT 1 FROM place_list WHERE place_id = :placeId AND list_id = :listId)")
    suspend fun isPlaceInList(placeId: String, listId: String): Boolean

    /** 删点位预检：该点位当前在多少个清单里（deletePlace 的影响面之一）。 */
    @Query("SELECT COUNT(*) FROM place_list WHERE place_id = :placeId")
    suspend fun countForPlace(placeId: String): Int

    @Query("SELECT * FROM place_list WHERE place_id = :placeId ORDER BY list_id")
    suspend fun relationsForPlace(placeId: String): List<PlaceListEntity>

    @Query("DELETE FROM place_list WHERE list_id = :listId")
    suspend fun deleteAllForList(listId: String)

    /** deletePlace 事务的一半：删该点位的全部清单关系（点位与清单本体保留）。 */
    @Query("DELETE FROM place_list WHERE place_id = :placeId")
    suspend fun deleteAllForPlace(placeId: String)

    /** 备份导出：全部点位↔清单关联。 */
    @Query("SELECT place_id AS place_id, list_id AS list_id, added_at AS added_at FROM place_list")
    suspend fun allForBackup(): List<com.visualzyzy.chuxingdazi.data.db.dao.PlaceListBackupRow>

    /** 清空所有数据（S13）。 */
    @Query("DELETE FROM place_list")
    suspend fun deleteAll()

    @Query("SELECT list.* FROM place_list pl JOIN list ON list.id = pl.list_id WHERE pl.place_id = :placeId ORDER BY pl.added_at DESC")
    suspend fun listsForPlace(placeId: String): List<ListEntity>
}

/** 备份导出用的行（§5.5 placeLists）。 */
data class PlaceListBackupRow(
    @androidx.room.ColumnInfo(name = "place_id") val placeId: String,
    @androidx.room.ColumnInfo(name = "list_id") val listId: String,
    @androidx.room.ColumnInfo(name = "added_at") val addedAt: Long,
)
