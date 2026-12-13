package com.visualzyzy.chuxingdazi.data.db.dao

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Embedded
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Upsert
import androidx.room.Update
import com.visualzyzy.chuxingdazi.data.db.entity.PlaceEntity
import com.visualzyzy.chuxingdazi.data.db.entity.ScheduleEntity
import com.visualzyzy.chuxingdazi.data.db.entity.TrafficLegCacheEntity
import com.visualzyzy.chuxingdazi.data.db.entity.TripEntity
import com.visualzyzy.chuxingdazi.data.db.entity.TripPlaceEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface TripDao {

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(trip: TripEntity)

    @Update
    suspend fun update(trip: TripEntity)

    @Delete
    suspend fun delete(trip: TripEntity)

    @Query("SELECT * FROM trip WHERE id = :id")
    suspend fun getById(id: String): TripEntity?

    @Query("SELECT * FROM trip")
    fun observeAll(): Flow<List<TripEntity>>

    @Query("SELECT * FROM trip")
    suspend fun getAll(): List<TripEntity>

    /**
     * 行程分页（AppFunctions `getTrips`）：稳定排序与四项计数都在 SQL 内完成。
     *
     * 点位数、安排段数、物资总数/已备数先按 `trip_id` 预聚合，再以 `LEFT JOIN` 挂到行程行上；
     * 无关联行的计数由 `COALESCE` 落为 0。排序键 `created_at ASC, id ASC`
     * （先建的在前，`id` 兜底保证分页不重不漏）。
     */
    @Query(
        "SELECT t.*, " +
            "COALESCE(tp.place_count, 0) AS place_count, " +
            "COALESCE(s.schedule_count, 0) AS schedule_count, " +
            "COALESCE(pi.packing_total, 0) AS packing_total, " +
            "COALESCE(pi.packing_done, 0) AS packing_done " +
            "FROM trip t " +
            "LEFT JOIN (SELECT trip_id, COUNT(*) AS place_count FROM trip_place GROUP BY trip_id) tp " +
            "ON tp.trip_id = t.id " +
            "LEFT JOIN (SELECT trip_id, COUNT(*) AS schedule_count FROM schedule GROUP BY trip_id) s " +
            "ON s.trip_id = t.id " +
            "LEFT JOIN (SELECT trip_id, COUNT(*) AS packing_total, " +
            "SUM(CASE WHEN is_done = 1 THEN 1 ELSE 0 END) AS packing_done " +
            "FROM packing_item GROUP BY trip_id) pi " +
            "ON pi.trip_id = t.id " +
            "ORDER BY t.created_at ASC, t.id ASC LIMIT :limit OFFSET :offset",
    )
    suspend fun pageWithCounts(limit: Int, offset: Int): List<TripPageRow>

    @Query("SELECT COUNT(*) FROM trip")
    suspend fun countAll(): Int

    /** 清空所有数据（S13）。 */
    @Query("DELETE FROM trip")
    suspend fun deleteAll()
}

/** P7 交通腿结果缓存（用户点击计算，持久化以便重启后仍显示；备份不含此表）。 */
@Dao
interface TrafficLegDao {

    @Query("SELECT * FROM traffic_leg_cache")
    fun observeAll(): Flow<List<TrafficLegCacheEntity>>

    @Upsert
    suspend fun upsert(entity: TrafficLegCacheEntity)

    @Query("DELETE FROM traffic_leg_cache WHERE id = :id")
    suspend fun delete(id: String)

    @Query("DELETE FROM traffic_leg_cache")
    suspend fun deleteAll()

    /** 删掉与某点位相关的全部缓存腿（点位删除后表无外键，失效腿随手清）。 */
    @Query("DELETE FROM traffic_leg_cache WHERE from_place_id = :placeId OR to_place_id = :placeId")
    suspend fun deleteForPlace(placeId: String)

    /** 导入后清理失效腿（from/to 任一端点位已不存在的腿）。 */
    @Query(
        "DELETE FROM traffic_leg_cache WHERE " +
            "from_place_id NOT IN (SELECT id FROM place) OR to_place_id NOT IN (SELECT id FROM place)",
    )
    suspend fun deleteStaleLegs()
}

@Dao
interface TripPlaceDao {

    /** IGNORE：复合主键天然挡住重复加入，第二次调用静默跳过（验收清单）。 */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnore(tripPlace: TripPlaceEntity)

    @Query("DELETE FROM trip_place WHERE trip_id = :tripId AND place_id = :placeId")
    suspend fun remove(tripId: String, placeId: String)

    /** 备份导出（§5.5 tripPlaces，全量含真实 added_at——待安排池按它排）。 */
    @Query("SELECT * FROM trip_place")
    suspend fun allForBackup(): List<TripPlaceEntity>

    @Query(
        "SELECT p.* FROM trip_place tp JOIN place p ON p.id = tp.place_id " +
            "WHERE tp.trip_id = :tripId ORDER BY tp.added_at",
    )
    suspend fun placesForTrip(tripId: String): List<PlaceEntity>

    /**
     * 行程成员行（含 `added_at`），按加入时间稳定排序。
     *
     * 供行程详情返回「每个点位加入行程的时刻」；与 [placesForTrip] 分开取，避免改动
     * 已被 UI 使用的查询返回类型。
     */
    @Query("SELECT * FROM trip_place WHERE trip_id = :tripId ORDER BY added_at, place_id")
    suspend fun membersForTrip(tripId: String): List<TripPlaceEntity>

    /**
     * 待安排池（§5.3 文档钦点 SQL）：属于该行程、但在该行程里没有任何 schedule 的点位。
     * 排了两次的点位也不在池子里——再排第三段从详情页「＋ 再安排一段」进（§6 S14）。
     */
    @Query(
        "SELECT p.* FROM trip_place tp JOIN place p ON p.id = tp.place_id " +
            "WHERE tp.trip_id = :tripId " +
            "AND NOT EXISTS (SELECT 1 FROM schedule s WHERE s.trip_id = :tripId AND s.place_id = tp.place_id) " +
            "ORDER BY tp.added_at",
    )
    suspend fun unscheduledPlaces(tripId: String): List<PlaceEntity>

    @Query("SELECT COUNT(DISTINCT trip_id) FROM trip_place WHERE place_id = :placeId")
    suspend fun countTripsForPlace(placeId: String): Int

    @Query("SELECT trip_id FROM trip_place WHERE place_id = :placeId")
    suspend fun tripIdsForPlace(placeId: String): List<String>

    @Query("SELECT * FROM trip_place WHERE place_id = :placeId ORDER BY trip_id")
    suspend fun membersForPlace(placeId: String): List<TripPlaceEntity>

    @Query("SELECT COUNT(*) FROM trip_place WHERE trip_id = :tripId")
    suspend fun countInTrip(tripId: String): Int

    /** 点位是否已是行程成员；只做存在性判断，不读出整张关系表。 */
    @Query("SELECT EXISTS(SELECT 1 FROM trip_place WHERE trip_id = :tripId AND place_id = :placeId)")
    suspend fun isMember(tripId: String, placeId: String): Boolean

    /** 各行程点位数（S23 卡片角标，响应式）。 */
    @Query("SELECT trip_id AS trip_id, COUNT(*) AS cnt FROM trip_place GROUP BY trip_id")
    fun observeCountByTrip(): Flow<List<TripCountRow>>

    /** 清空所有数据（S13）。 */
    @Query("DELETE FROM trip_place")
    suspend fun deleteAll()

    @Query("DELETE FROM trip_place WHERE place_id = :placeId")
    suspend fun deleteAllForPlace(placeId: String)

    /** deleteTrip 事务的一半：删该行程的全部成员关系。 */
    @Query("DELETE FROM trip_place WHERE trip_id = :tripId")
    suspend fun deleteAllForTrip(tripId: String)
}

/** 时间轴/按天查询的行：安排 + 点位名 + 分类（渲染色块需要）。 */
data class ScheduleWithPlaceRow(
    @Embedded val schedule: ScheduleEntity,
    @androidx.room.ColumnInfo(name = "place_name") val placeName: String,
    @androidx.room.ColumnInfo(name = "category_id") val categoryId: String,
)

/** S07「已安排」区块行：带行程名。
 *  不并入 [ScheduleWithPlaceRow]——它被 forTrip/forDay 两个查询共用，加字段会连累编译。 */
data class ScheduleWithTripRow(
    @Embedded val schedule: ScheduleEntity,
    @androidx.room.ColumnInfo(name = "trip_name") val tripName: String,
)

/** S23 行程卡计数角标行。 */
data class TripCountRow(
    @androidx.room.ColumnInfo(name = "trip_id") val tripId: String,
    @androidx.room.ColumnInfo(name = "cnt") val cnt: Int,
)

/** 行程分页行：行程本体 + 点位数/安排数/物资已备数/物资总数（SQL 预聚合 JOIN 一次取回）。 */
data class TripPageRow(
    @Embedded val trip: TripEntity,
    @androidx.room.ColumnInfo(name = "place_count") val placeCount: Int,
    @androidx.room.ColumnInfo(name = "schedule_count") val scheduleCount: Int,
    @androidx.room.ColumnInfo(name = "packing_total") val packingTotal: Int,
    @androidx.room.ColumnInfo(name = "packing_done") val packingDone: Int,
)

@Dao
interface ScheduleDao {

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(schedule: ScheduleEntity)

    @Update
    suspend fun update(schedule: ScheduleEntity)

    @Query("DELETE FROM schedule WHERE id = :id")
    suspend fun deleteById(id: String)

    /** 备份导出（§5.5 schedules）。 */
    @Query("SELECT * FROM schedule")
    suspend fun allForBackup(): List<ScheduleEntity>

    /** 清空所有数据（S13）。 */
    @Query("DELETE FROM schedule")
    suspend fun deleteAll()

    @Query("SELECT * FROM schedule WHERE id = :id")
    suspend fun getById(id: String): ScheduleEntity?

    /** 时间轴整轴：按绝对时间排序（§5.3 核心查询 2）。 */
    @Query(
        "SELECT s.*, p.name AS place_name, p.category_id AS category_id " +
            "FROM schedule s JOIN place p ON p.id = s.place_id " +
            "WHERE s.trip_id = :tripId ORDER BY s.plan_date, s.start_min, s.sort_hint, s.created_at",
    )
    suspend fun forTrip(tripId: String): List<ScheduleWithPlaceRow>

    /** 某点位在某行程里的全部安排：行形态与排序同 [forTrip]，不读出整趟行程的安排。 */
    @Query(
        "SELECT s.*, p.name AS place_name, p.category_id AS category_id " +
            "FROM schedule s JOIN place p ON p.id = s.place_id " +
            "WHERE s.trip_id = :tripId AND s.place_id = :placeId " +
            "ORDER BY s.plan_date, s.start_min, s.sort_hint, s.created_at",
    )
    suspend fun forTripPlace(tripId: String, placeId: String): List<ScheduleWithPlaceRow>

    /**
     * 按天取安排（§5.3 核心查询 1，文档钦点 SQL）：
     * 跨天段用绝对分钟区间重叠判断——end_min-1 参与跨天天数计算，
     * 不能只 plan_date = :day，否则跨天段在后续天里查不到。
     */
    @Query(
        "SELECT s.*, p.name AS place_name, p.category_id AS category_id " +
            "FROM schedule s JOIN place p ON p.id = s.place_id " +
            "WHERE s.trip_id = :tripId " +
            "AND s.plan_date <= :day " +
            "AND date(s.plan_date, '+' || ((s.end_min - 1) / 1440) || ' days') >= :day " +
            "ORDER BY s.start_min, s.sort_hint, s.created_at",
    )
    suspend fun forDay(tripId: String, day: String): List<ScheduleWithPlaceRow>

    /** S07「已安排」区块：该点位在各行程里的全部时段，带行程名。 */
    @Query(
        "SELECT s.*, t.name AS trip_name " +
            "FROM schedule s JOIN trip t ON t.id = s.trip_id " +
            "WHERE s.place_id = :placeId ORDER BY s.plan_date, s.start_min",
    )
    suspend fun forPlaceWithTrip(placeId: String): List<ScheduleWithTripRow>

    @Query("SELECT COUNT(*) FROM schedule WHERE place_id = :placeId")
    suspend fun countForPlace(placeId: String): Int

    /**
     * 「移出该行程里的这个点位」会级联删掉的段数。
     * 与 [countForPlace] 不同：这里按 (trip_id, place_id) 限定，只统计本行程的影响。
     */
    @Query("SELECT COUNT(*) FROM schedule WHERE trip_id = :tripId AND place_id = :placeId")
    suspend fun countForTripPlace(tripId: String, placeId: String): Int

    /** S23 行程卡计数角标。 */
    @Query("SELECT trip_id, COUNT(*) AS cnt FROM schedule GROUP BY trip_id")
    fun countByTripFlow(): kotlinx.coroutines.flow.Flow<List<TripCountRow>>


    /** 「移出行程」事务的一半：删该行程下该点位的全部安排（§5.3：必须与删 trip_place 同事务）。 */
    @Query("DELETE FROM schedule WHERE trip_id = :tripId AND place_id = :placeId")
    suspend fun deleteForTripPlace(tripId: String, placeId: String)

    /** deletePlace 预检：该点位在全部行程里的安排（跨行程）。 */
    @Query("SELECT * FROM schedule WHERE place_id = :placeId ORDER BY id")
    suspend fun allForPlace(placeId: String): List<ScheduleEntity>

    @Query("SELECT * FROM schedule WHERE trip_id = :tripId ORDER BY id")
    suspend fun allForTrip(tripId: String): List<ScheduleEntity>

    /** deletePlace 事务的一半：删该点位在全部行程里的安排。 */
    @Query("DELETE FROM schedule WHERE place_id = :placeId")
    suspend fun deleteAllForPlace(placeId: String)

    /** deleteTrip 事务的一半：删该行程的全部安排。 */
    @Query("DELETE FROM schedule WHERE trip_id = :tripId")
    suspend fun deleteAllForTrip(tripId: String)
}
