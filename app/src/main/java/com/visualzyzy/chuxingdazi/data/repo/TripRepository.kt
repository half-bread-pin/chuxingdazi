package com.visualzyzy.chuxingdazi.data.repo

import androidx.room.withTransaction
import com.visualzyzy.chuxingdazi.data.db.ChuxingdaziDatabase
import com.visualzyzy.chuxingdazi.data.db.dao.PackingItemVersionRow
import com.visualzyzy.chuxingdazi.data.db.dao.PlaceDao
import com.visualzyzy.chuxingdazi.data.db.dao.ScheduleDao
import com.visualzyzy.chuxingdazi.data.db.dao.TripDao
import com.visualzyzy.chuxingdazi.data.db.dao.TripPageRow
import com.visualzyzy.chuxingdazi.data.db.dao.TripPlaceDao
import com.visualzyzy.chuxingdazi.data.db.entity.ScheduleEntity
import com.visualzyzy.chuxingdazi.data.db.entity.TripEntity
import com.visualzyzy.chuxingdazi.data.db.entity.TripPlaceEntity
import java.time.LocalDate
import java.time.format.DateTimeParseException
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject
import javax.inject.Singleton

/** schedule 写入校验失败（§5.3 字段约定 + 应用层不变式）。 */
class InvalidScheduleException(message: String) : Exception(message)

/** 写入时安排已不存在。 */
class ScheduleNotFoundException : IllegalArgumentException("安排不存在")

/** 新行程首日的初始安排。 */
data class InitialTripSchedule(
    val placeId: String,
    val startMin: Int,
    val endMin: Int,
)

/** 带版本守卫写入时行程已不存在（读取后被并发删除）。 */
class TripNotFoundException(message: String) : IllegalArgumentException(message)

/**
 * [TripRepository.updateTripVersioned] 的结果。
 *
 * @property trip 落库后的行程（版本已推进；幂等无变化时为原值）
 * @property removedSchedules 本次改日期后，因不能完整落在新区间内而被删除的段数
 */
data class VersionedTripWrite(
    val trip: TripEntity,
    val removedSchedules: Int,
)

/** 行程分页结果：当前页行（含四项计数）+ 行程总数（同一读事务快照）。 */
data class TripPageResult(
    val items: List<TripPageRow>,
    val total: Int,
)

/** deleteTrip 预览快照（不写库）。 */
data class TripDeleteImpact(
    val members: List<TripPlaceEntity>,
    val schedules: List<ScheduleEntity>,
    val packingItems: List<PackingItemVersionRow>,
) {
    val memberCount: Int get() = members.size
    val packingCount: Int get() = packingItems.size
}

/** deleteTrip 事务结果。 */
data class TripDeleteOutcome(
    val removedMembers: Int,
    val removedSchedules: Int,
    val removedPackingItems: Int,
)

interface TripRepository {
    fun observeAll(): Flow<List<TripEntity>>
    suspend fun getById(id: String): TripEntity?

    /** 同一事务创建行程、初始成员和首日安排。 */
    suspend fun create(
        name: String,
        startDate: String?,
        endDate: String?,
        initialPlaceIds: List<String> = emptyList(),
        initialSchedules: List<InitialTripSchedule> = emptyList(),
    ): TripEntity

    /** 删行程：trip_place 与该行程全部 schedule 级联删，点位本身不动。 */
    suspend fun delete(tripId: String)

    /**
     * deleteTrip 的只读影响快照：全部成员关系、安排及物资版本。
     * 多次查询在同一读事务内完成；不写库。
     */
    suspend fun tripDeleteImpact(tripId: String): TripDeleteImpact

    /**
     * 带版本守卫的删行程：同一事务内版本比对 → 复核影响快照 → 删 schedule / trip_place /
     * packing_item → 删行程本身。
     *
     * `expectedUpdatedAt` 是**行程聚合版本**；[expectedImpact] 是确认时的影响快照。任一不匹配
     * → [VersionConflictException]，不写入。
     */
    suspend fun tripDeleteVersioned(
        tripId: String,
        expectedUpdatedAt: Long,
        expectedImpact: TripDeleteImpact,
    ): TripDeleteOutcome

    suspend fun placesForTrip(tripId: String): List<com.visualzyzy.chuxingdazi.data.db.entity.PlaceEntity>

    /** 行程成员行（含 `added_at`），按加入时间排序；供行程详情与移出成员预检。 */
    suspend fun membersForTrip(tripId: String): List<TripPlaceEntity>

    /** 待安排池（§5.3 钦点查询）。 */
    suspend fun unscheduledPlaces(tripId: String): List<com.visualzyzy.chuxingdazi.data.db.entity.PlaceEntity>

    /** S23 行程卡：各行程的点位计数。 */
    suspend fun placeCountByTrip(): Map<String, Int>

    /**
     * 服务端分页读取行程（AppFunctions `getTrips`）：排序 `createdAt ASC, id ASC` 与
     * 点位数/安排数/物资计数都在 SQL 内完成，页行与总数在同一读事务内取回。
     */
    suspend fun pageWithCounts(offset: Int, limit: Int): TripPageResult

    /** S23 行程卡：各行程点位计数（响应式流）。 */
    fun observePlaceCountByTrip(): Flow<List<com.visualzyzy.chuxingdazi.data.db.dao.TripCountRow>>

    suspend fun schedulesForTrip(tripId: String): List<com.visualzyzy.chuxingdazi.data.db.dao.ScheduleWithPlaceRow>

    /** 按天取安排（跨天段绝对分钟区间重叠，§5.3 核心查询 1）。 */
    suspend fun schedulesForDay(tripId: String, day: String): List<com.visualzyzy.chuxingdazi.data.db.dao.ScheduleWithPlaceRow>

    /** S07「已安排」区块：带行程名。 */
    suspend fun schedulesForPlace(placeId: String): List<com.visualzyzy.chuxingdazi.data.db.dao.ScheduleWithTripRow>

    /** 某点位在某行程里的全部安排；「移出行程」的影响面与确认绑定用。 */
    suspend fun schedulesForTripPlace(tripId: String, placeId: String): List<ScheduleEntity>

    /** 点位是否已是行程成员。 */
    suspend fun isPlaceInTrip(tripId: String, placeId: String): Boolean

    // ---------------- 带版本守卫的写入（UI 与 AppFunctions 共用） ----------------

    /**
     * 同一事务内改名和/或改日期，并推进行程聚合版本。
     *
     * - `expectedUpdatedAt` 必填正数；与当前 `trip.updatedAt` 不等 → [VersionConflictException]，不写入。
     * - `newName = null` 表示不改名；`startDate`/`endDate` 同时为 null 表示不改日期，
     *   同时非 null 才写入（本版不支持清空日期），只给一侧 → `IllegalArgumentException`。
     * - 改日期时，不能完整落在新区间内的安排（任一端伸出即算）同事务删除，
     *   判定见 [TripScheduleRange]。
     * - 名称与日期都没有实际变化 → 不写库、不推进版本，`removedSchedules = 0`。
     */
    suspend fun updateTripVersioned(
        tripId: String,
        expectedUpdatedAt: Long,
        newName: String?,
        startDate: String?,
        endDate: String?,
    ): VersionedTripWrite

    /**
     * 把已有点位加进行程（只建成员关系），同事务批量校验行程/点位存在并批量插入。
     *
     * 实际新增 > 0 才推进聚合版本；全部已存在时返回 `(0, 原行程)`，不写库。
     * @return (实际新增条数, 落库后的行程)
     */
    suspend fun addPlacesVersioned(tripId: String, placeIds: List<String>): Pair<Int, TripEntity>

    /**
     * 把点位移出行程：同事务删成员、级联删该点位在本行程的全部安排、推进聚合版本。
     *
     * `expectedUpdatedAt` 是**行程聚合版本**；不匹配 → [VersionConflictException]，不写入。
     * @return (实际删除的安排段数, 落库后的行程)
     */
    suspend fun removePlaceVersioned(tripId: String, placeId: String, expectedUpdatedAt: Long): Pair<Int, TripEntity>

    /**
     * 新建一段安排：同事务做行程聚合版本比对、校验时间与成员关系、插入、推进所属行程聚合版本。
     *
     * `expectedUpdatedAt` 是**行程聚合版本**；不匹配 → [VersionConflictException]，不插入、不推进版本。
     * @return (落库的安排, 行程推进后的新版本)
     * @throws InvalidScheduleException 时间区间非法或点位不在行程里
     */
    suspend fun addScheduleVersioned(schedule: ScheduleEntity, expectedUpdatedAt: Long): Pair<ScheduleEntity, Long>

    /**
     * 修改一段安排的时间：同事务做版本比对、保持 tripId/placeId/id 不变、推进该段版本与行程聚合版本。
     *
     * 时间与 sortHint 都没有变化时视为幂等：不写库、两个版本都不推进。
     * @return (落库的安排, 行程推进后的新版本)
     */
    suspend fun updateScheduleVersioned(schedule: ScheduleEntity, expectedUpdatedAt: Long): Pair<ScheduleEntity, Long>

    /** 整段按天移动时，按当前行程已填写的开始/结束日期在同一事务校验并写入；无法解析的已填日期同样拒绝。 */
    suspend fun shiftScheduleWithinTripVersioned(
        schedule: ScheduleEntity,
        expectedUpdatedAt: Long,
    ): Pair<ScheduleEntity, Long>

    /**
     * 交换两段安排的开始时间（上移/下移）：同一事务内读两行、分别做版本比对、一起写入，
     * 只推进所属行程聚合版本一次。
     *
     * - 两段必须属于同一行程、处于同一天，且 id 不能相同；
     * - 任一 `expectedUpdatedAt` 与当前行不一致 → [VersionConflictException]，两行都不写入；
     * - 保持各自 id/tripId/placeId/createdAt/planDate，只取参数里的 startMin/endMin/sortHint；
     * - 两段都没有实际变化时幂等：不写库、版本不推进，返回当前行与原行程版本。
     * @return (按参数顺序排列的落库安排, 行程推进后的新版本)
     */
    suspend fun swapScheduleStarts(
        first: ScheduleEntity,
        firstExpectedUpdatedAt: Long,
        second: ScheduleEntity,
        secondExpectedUpdatedAt: Long,
    ): Pair<List<ScheduleEntity>, Long>

    /**
     * 删除一段安排：同事务做版本比对、删除、推进所属行程聚合版本。
     *
     * @return (被删除前的安排快照, 行程推进后的新版本)
     */
    suspend fun deleteScheduleVersioned(scheduleId: String, expectedUpdatedAt: Long): Pair<ScheduleEntity, Long>

    /**
     * 改日期的只读预览：返回不能完整落在 `[startDate, endDate]` 内的安排（任一端伸出即算）。
     *
     * 与 [updateTripVersioned] 使用同一个 [TripScheduleRange] 判定，供两阶段确认
     * 的“影响数量”计算；不写库。
     */
    suspend fun outOfRangeSchedules(tripId: String, startDate: String, endDate: String): List<ScheduleEntity>
}

@Singleton
class TripRepositoryImpl @Inject constructor(
    private val db: ChuxingdaziDatabase,
    private val tripDao: TripDao,
    private val tripPlaceDao: TripPlaceDao,
    private val scheduleDao: ScheduleDao,
    private val placeDao: PlaceDao,
) : TripRepository {

    override fun observeAll(): Flow<List<TripEntity>> = tripDao.observeAll()

    override suspend fun getById(id: String): TripEntity? = tripDao.getById(id)

    override suspend fun create(
        name: String,
        startDate: String?,
        endDate: String?,
        initialPlaceIds: List<String>,
        initialSchedules: List<InitialTripSchedule>,
    ): TripEntity {
        require(endDate == null || startDate == null || endDate >= startDate) { "end_date 必须 >= start_date" }
        val now = System.currentTimeMillis()
        val trip = TripEntity(
            id = java.util.UUID.randomUUID().toString(),
            name = name.trim(),
            startDate = startDate,
            endDate = endDate,
            createdAt = now,
            updatedAt = now,
        )
        db.withTransaction {
            tripDao.insert(trip)
            initialPlaceIds.forEach { placeId ->
                tripPlaceDao.insertIgnore(TripPlaceEntity(trip.id, placeId, System.currentTimeMillis()))
            }
            initialSchedules.forEach { initial ->
                val schedule = ScheduleEntity(
                    id = java.util.UUID.randomUUID().toString(),
                    tripId = trip.id,
                    placeId = initial.placeId,
                    planDate = requireNotNull(startDate) { "安排时间前请先选开始日期" },
                    startMin = initial.startMin,
                    endMin = initial.endMin,
                    createdAt = now,
                    updatedAt = now,
                )
                requireScheduleTimeRange(schedule)
                requireScheduleMember(schedule)
                scheduleDao.insert(schedule)
            }
        }
        return trip
    }

    override suspend fun delete(tripId: String) {
        tripDao.getById(tripId)?.let { tripDao.delete(it) }
    }

    override suspend fun tripDeleteImpact(tripId: String): TripDeleteImpact = db.withTransaction {
        readTripDeleteImpact(tripId)
    }

    private suspend fun readTripDeleteImpact(tripId: String): TripDeleteImpact = TripDeleteImpact(
        members = tripPlaceDao.membersForTrip(tripId),
        schedules = scheduleDao.allForTrip(tripId),
        packingItems = db.packingDao().versionsForTrip(tripId),
    )

    override suspend fun tripDeleteVersioned(
        tripId: String,
        expectedUpdatedAt: Long,
        expectedImpact: TripDeleteImpact,
    ): TripDeleteOutcome {
        Versioning.requireExpected(expectedUpdatedAt)
        return db.withTransaction {
            val trip = tripDao.getById(tripId) ?: throw IllegalArgumentException("行程不存在")
            if (trip.updatedAt != expectedUpdatedAt) {
                throw VersionConflictException(expectedUpdatedAt, trip.updatedAt)
            }
            val currentImpact = readTripDeleteImpact(tripId)
            if (currentImpact != expectedImpact) {
                throw VersionConflictException(expectedUpdatedAt, trip.updatedAt)
            }

            scheduleDao.deleteAllForTrip(tripId)
            tripPlaceDao.deleteAllForTrip(tripId)
            db.packingDao().deleteAllForTrip(tripId)
            tripDao.delete(trip)

            TripDeleteOutcome(
                removedMembers = currentImpact.memberCount,
                removedSchedules = currentImpact.schedules.size,
                removedPackingItems = currentImpact.packingCount,
            )
        }
    }

    override suspend fun placeCountByTrip(): Map<String, Int> {
        val map = mutableMapOf<String, Int>()
        tripDao.getAll().forEach { trip ->
            map[trip.id] = tripPlaceDao.countInTrip(trip.id)
        }
        return map
    }

    override fun observePlaceCountByTrip() = tripPlaceDao.observeCountByTrip()

    override suspend fun pageWithCounts(offset: Int, limit: Int): TripPageResult = db.withTransaction {
        TripPageResult(
            items = tripDao.pageWithCounts(limit, offset),
            total = tripDao.countAll(),
        )
    }

    override suspend fun placesForTrip(tripId: String) = tripPlaceDao.placesForTrip(tripId)

    override suspend fun membersForTrip(tripId: String) = tripPlaceDao.membersForTrip(tripId)

    override suspend fun unscheduledPlaces(tripId: String) = tripPlaceDao.unscheduledPlaces(tripId)

    override suspend fun schedulesForTrip(tripId: String) = scheduleDao.forTrip(tripId)

    override suspend fun schedulesForDay(tripId: String, day: String) = scheduleDao.forDay(tripId, day)

    override suspend fun schedulesForPlace(placeId: String) = scheduleDao.forPlaceWithTrip(placeId)

    override suspend fun schedulesForTripPlace(tripId: String, placeId: String): List<ScheduleEntity> =
        scheduleDao.forTripPlace(tripId, placeId).map { it.schedule }

    override suspend fun isPlaceInTrip(tripId: String, placeId: String): Boolean =
        tripPlaceDao.isMember(tripId, placeId)

    // ---------------- 带版本守卫的写入 ----------------

    override suspend fun updateTripVersioned(
        tripId: String,
        expectedUpdatedAt: Long,
        newName: String?,
        startDate: String?,
        endDate: String?,
    ): VersionedTripWrite {
        Versioning.requireExpected(expectedUpdatedAt)
        val trimmedName = newName?.trim()
        require(trimmedName == null || trimmedName.isNotEmpty()) { "行程名称不能为空" }
        require((startDate == null) == (endDate == null)) { "起止日期必须成对提供或同时省略" }
        if (startDate != null && endDate != null) {
            val start = requireIsoDate(startDate)
            val end = requireIsoDate(endDate)
            require(!end.isBefore(start)) { "结束日期不能早于开始日期" }
        }

        return db.withTransaction {
            val current = tripDao.getById(tripId) ?: throw TripNotFoundException("行程不存在")
            if (current.updatedAt != expectedUpdatedAt) {
                throw VersionConflictException(expectedUpdatedAt, current.updatedAt)
            }

            val nameChanged = trimmedName != null && trimmedName != current.name
            val datesChanged = startDate != null &&
                (startDate != current.startDate || endDate != current.endDate)
            if (!nameChanged && !datesChanged) {
                return@withTransaction VersionedTripWrite(current, 0)
            }

            val now = System.currentTimeMillis()
            var removed = 0
            if (datesChanged) {
                scheduleDao.forTrip(tripId).forEach { row ->
                    if (TripScheduleRange.fitsWithin(row.schedule, startDate!!, endDate!!) == false) {
                        scheduleDao.deleteById(row.schedule.id)
                        removed++
                    }
                }
            }
            val updated = current.copy(
                name = if (nameChanged) trimmedName!! else current.name,
                startDate = if (datesChanged) startDate else current.startDate,
                endDate = if (datesChanged) endDate else current.endDate,
                updatedAt = Versioning.next(now, current.updatedAt),
            )
            tripDao.update(updated)
            VersionedTripWrite(updated, removed)
        }
    }

    override suspend fun addPlacesVersioned(tripId: String, placeIds: List<String>): Pair<Int, TripEntity> {
        val distinctIds = placeIds.distinct()
        return db.withTransaction {
            val trip = tripDao.getById(tripId) ?: throw IllegalArgumentException("行程不存在")
            if (distinctIds.isNotEmpty()) {
                val existingPlaceIds = existingPlaceIds(distinctIds)
                val missing = distinctIds.firstOrNull { it !in existingPlaceIds }
                if (missing != null) {
                    throw IllegalArgumentException("点位不存在：$missing")
                }
            }

            val existingMembers = tripPlaceDao.membersForTrip(tripId).mapTo(mutableSetOf()) { it.placeId }
            val newIds = distinctIds.filter { it !in existingMembers }
            if (newIds.isEmpty()) {
                return@withTransaction Pair(0, trip)
            }

            val now = System.currentTimeMillis()
            insertTripPlacesIgnoringDuplicates(tripId, newIds, now)
            val updated = trip.copy(updatedAt = Versioning.next(now, trip.updatedAt))
            tripDao.update(updated)
            Pair(newIds.size, updated)
        }
    }

    /**
     * 批量查询已存在的点位 id（`WHERE id IN (...)`，按 SQLite 变量上限分批）。
     *
     * 事务约束：`db.query` 走 Room 管理的可写连接，依赖调用方已处于 `db.withTransaction` 内
     * 才能与后续写入保持同一事务视图；升级 Room 时需以事务类回归测试验证该前提。
     */
    private fun existingPlaceIds(ids: List<String>): Set<String> {
        if (ids.isEmpty()) return emptySet()
        val existing = mutableSetOf<String>()
        ids.chunked(SQLITE_BIND_CHUNK).forEach { chunk ->
            val args = Array<Any?>(chunk.size) { chunk[it] }
            db.query(
                "SELECT id FROM place WHERE id IN (${sqlPlaceholders(chunk.size)})",
                args,
            ).use { cursor ->
                while (cursor.moveToNext()) existing += cursor.getString(0)
            }
        }
        return existing
    }

    /**
     * 事务内批量插入成员关系（`INSERT OR IGNORE`），按 SQLite 变量上限分批。
     *
     * 事务约束：`db.openHelper.writableDatabase.execSQL` 与 `db.query` 走同一个 Room 管理的
     * 可写连接，必须处于 `db.withTransaction` 内，才能与版本推进一起提交/回滚；
     * 升级 Room 时需以事务类回归测试验证该前提。
     */
    private fun insertTripPlacesIgnoringDuplicates(tripId: String, placeIds: List<String>, now: Long) {
        if (placeIds.isEmpty()) return
        val database = db.openHelper.writableDatabase
        placeIds.chunked(TRIP_PLACE_INSERT_CHUNK).forEach { chunk ->
            val values = List(chunk.size) { "(?, ?, ?)" }.joinToString(",")
            val args = arrayOfNulls<Any>(chunk.size * 3)
            chunk.forEachIndexed { index, placeId ->
                val base = index * 3
                args[base] = tripId
                args[base + 1] = placeId
                args[base + 2] = now
            }
            database.execSQL(
                "INSERT OR IGNORE INTO trip_place (trip_id, place_id, added_at) VALUES $values",
                args,
            )
        }
    }

    private companion object {
        /** 多行插入每行 3 个绑定变量：200 行 = 600 变量，留在上限内。 */
        const val TRIP_PLACE_INSERT_CHUNK = 200
    }

    override suspend fun removePlaceVersioned(
        tripId: String,
        placeId: String,
        expectedUpdatedAt: Long,
    ): Pair<Int, TripEntity> {
        Versioning.requireExpected(expectedUpdatedAt)
        return db.withTransaction {
            val trip = tripDao.getById(tripId) ?: throw IllegalArgumentException("行程不存在")
            if (trip.updatedAt != expectedUpdatedAt) {
                throw VersionConflictException(expectedUpdatedAt, trip.updatedAt)
            }
            require(isPlaceInTrip(tripId, placeId)) { "点位不在该行程里" }

            val removed = scheduleDao.countForTripPlace(tripId, placeId)
            scheduleDao.deleteForTripPlace(tripId, placeId)
            tripPlaceDao.remove(tripId, placeId)

            val updated = trip.copy(updatedAt = Versioning.next(System.currentTimeMillis(), trip.updatedAt))
            tripDao.update(updated)
            Pair(removed, updated)
        }
    }

    override suspend fun addScheduleVersioned(
        schedule: ScheduleEntity,
        expectedUpdatedAt: Long,
    ): Pair<ScheduleEntity, Long> {
        Versioning.requireExpected(expectedUpdatedAt)
        requireScheduleTimeRange(schedule)
        return db.withTransaction {
            val trip = tripDao.getById(schedule.tripId) ?: throw IllegalArgumentException("行程不存在")
            if (trip.updatedAt != expectedUpdatedAt) {
                throw VersionConflictException(expectedUpdatedAt, trip.updatedAt)
            }
            requireScheduleMember(schedule)
            scheduleDao.insert(schedule)
            val updatedTrip = trip.copy(updatedAt = Versioning.next(System.currentTimeMillis(), trip.updatedAt))
            tripDao.update(updatedTrip)
            Pair(schedule, updatedTrip.updatedAt)
        }
    }

    override suspend fun updateScheduleVersioned(
        schedule: ScheduleEntity,
        expectedUpdatedAt: Long,
    ): Pair<ScheduleEntity, Long> = updateSchedule(schedule, expectedUpdatedAt, requireWithinTrip = false)

    override suspend fun shiftScheduleWithinTripVersioned(
        schedule: ScheduleEntity,
        expectedUpdatedAt: Long,
    ): Pair<ScheduleEntity, Long> = updateSchedule(schedule, expectedUpdatedAt, requireWithinTrip = true)

    private suspend fun updateSchedule(
        schedule: ScheduleEntity,
        expectedUpdatedAt: Long,
        requireWithinTrip: Boolean,
    ): Pair<ScheduleEntity, Long> {
        Versioning.requireExpected(expectedUpdatedAt)
        requireScheduleTimeRange(schedule)
        return db.withTransaction {
            val current = scheduleDao.getById(schedule.id) ?: throw ScheduleNotFoundException()
            if (current.updatedAt != expectedUpdatedAt) {
                throw VersionConflictException(expectedUpdatedAt, current.updatedAt)
            }
            val trip = tripDao.getById(current.tripId) ?: throw IllegalArgumentException("行程不存在")
            if (requireWithinTrip) {
                // 只填一侧日期时同样约束对应边界；已填但无法解析的日期直接拒绝。
                TripScheduleRange.requireFitsWithinNullable(schedule, trip.startDate, trip.endDate)
            }

            val unchanged = current.planDate == schedule.planDate &&
                current.startMin == schedule.startMin &&
                current.endMin == schedule.endMin &&
                current.sortHint == schedule.sortHint
            if (unchanged) return@withTransaction Pair(current, trip.updatedAt)

            val now = System.currentTimeMillis()
            // 保持原 id/tripId/placeId 与 createdAt：编辑时间不能改归属。
            val updatedSchedule = current.copy(
                planDate = schedule.planDate,
                startMin = schedule.startMin,
                endMin = schedule.endMin,
                sortHint = schedule.sortHint,
                updatedAt = Versioning.next(now, current.updatedAt),
            )
            scheduleDao.update(updatedSchedule)
            val updatedTrip = trip.copy(updatedAt = Versioning.next(now, trip.updatedAt))
            tripDao.update(updatedTrip)
            Pair(updatedSchedule, updatedTrip.updatedAt)
        }
    }

    override suspend fun swapScheduleStarts(
        first: ScheduleEntity,
        firstExpectedUpdatedAt: Long,
        second: ScheduleEntity,
        secondExpectedUpdatedAt: Long,
    ): Pair<List<ScheduleEntity>, Long> {
        Versioning.requireExpected(firstExpectedUpdatedAt)
        Versioning.requireExpected(secondExpectedUpdatedAt)
        require(first.id != second.id) { "不能与自身交换安排" }
        require(first.tripId == second.tripId) { "两段安排必须属于同一行程" }
        return db.withTransaction {
            val currentFirst = scheduleDao.getById(first.id) ?: throw IllegalArgumentException("安排不存在")
            val currentSecond = scheduleDao.getById(second.id) ?: throw IllegalArgumentException("安排不存在")
            require(currentFirst.tripId == currentSecond.tripId) { "两段安排必须属于同一行程" }
            // 交换只改时刻、不改日归属：两段必须同日，planDate 一律取当前行而不取入参。
            require(currentFirst.planDate == currentSecond.planDate) { "两段安排必须在同一天" }
            if (currentFirst.updatedAt != firstExpectedUpdatedAt) {
                throw VersionConflictException(firstExpectedUpdatedAt, currentFirst.updatedAt)
            }
            if (currentSecond.updatedAt != secondExpectedUpdatedAt) {
                throw VersionConflictException(secondExpectedUpdatedAt, currentSecond.updatedAt)
            }

            // 保持原 id/tripId/placeId、createdAt 与 planDate：交换只改时刻字段。
            val nextFirst = currentFirst.copy(
                startMin = first.startMin,
                endMin = first.endMin,
                sortHint = first.sortHint,
            )
            val nextSecond = currentSecond.copy(
                startMin = second.startMin,
                endMin = second.endMin,
                sortHint = second.sortHint,
            )
            requireScheduleTimeRange(nextFirst)
            requireScheduleTimeRange(nextSecond)

            val trip = tripDao.getById(currentFirst.tripId) ?: throw IllegalArgumentException("行程不存在")
            val unchanged = currentFirst.startMin == nextFirst.startMin &&
                currentFirst.endMin == nextFirst.endMin &&
                currentFirst.sortHint == nextFirst.sortHint &&
                currentSecond.startMin == nextSecond.startMin &&
                currentSecond.endMin == nextSecond.endMin &&
                currentSecond.sortHint == nextSecond.sortHint
            if (unchanged) return@withTransaction Pair(listOf(currentFirst, currentSecond), trip.updatedAt)

            val now = System.currentTimeMillis()
            val writtenFirst = nextFirst.copy(updatedAt = Versioning.next(now, currentFirst.updatedAt))
            val writtenSecond = nextSecond.copy(updatedAt = Versioning.next(now, currentSecond.updatedAt))
            scheduleDao.update(writtenFirst)
            scheduleDao.update(writtenSecond)
            val updatedTrip = trip.copy(updatedAt = Versioning.next(now, trip.updatedAt))
            tripDao.update(updatedTrip)
            Pair(listOf(writtenFirst, writtenSecond), updatedTrip.updatedAt)
        }
    }

    override suspend fun deleteScheduleVersioned(
        scheduleId: String,
        expectedUpdatedAt: Long,
    ): Pair<ScheduleEntity, Long> {
        Versioning.requireExpected(expectedUpdatedAt)
        return db.withTransaction {
            val current = scheduleDao.getById(scheduleId) ?: throw ScheduleNotFoundException()
            if (current.updatedAt != expectedUpdatedAt) {
                throw VersionConflictException(expectedUpdatedAt, current.updatedAt)
            }
            val trip = tripDao.getById(current.tripId) ?: throw IllegalArgumentException("行程不存在")
            scheduleDao.deleteById(scheduleId)
            val updatedTrip = trip.copy(updatedAt = Versioning.next(System.currentTimeMillis(), trip.updatedAt))
            tripDao.update(updatedTrip)
            Pair(current, updatedTrip.updatedAt)
        }
    }

    override suspend fun outOfRangeSchedules(
        tripId: String,
        startDate: String,
        endDate: String,
    ): List<ScheduleEntity> = scheduleDao.forTrip(tripId).mapNotNull { row ->
        if (TripScheduleRange.fitsWithin(row.schedule, startDate, endDate) == false) row.schedule else null
    }

    /** §5.3 时间不变式：startMin ∈ [0,1439]；endMin ∈ [startMin, startMin + 43200]（0 分钟合法）。 */
    private fun requireScheduleTimeRange(schedule: ScheduleEntity) {
        if (schedule.startMin !in 0..1439) {
            throw InvalidScheduleException("startMin 必须在 0–1439：${schedule.startMin}")
        }
        if (schedule.endMin < schedule.startMin || schedule.endMin > schedule.startMin + 43200) {
            // 0 分钟安排（endMin == startMin）合法、落库按最短块渲染
            throw InvalidScheduleException("endMin 必须在 [startMin, startMin + 43200]：${schedule.endMin}")
        }
    }

    /** §5.3：点位必须先加入行程（trip_place）才能安排时间。 */
    private suspend fun requireScheduleMember(schedule: ScheduleEntity) {
        if (!isPlaceInTrip(schedule.tripId, schedule.placeId)) {
            throw InvalidScheduleException("点位必须先加入行程（trip_place）才能安排时间")
        }
    }

    private fun requireIsoDate(value: String): LocalDate = try {
        LocalDate.parse(value)
    } catch (e: DateTimeParseException) {
        throw IllegalArgumentException("日期格式必须是 yyyy-MM-dd：$value")
    }
}
