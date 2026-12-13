package com.visualzyzy.chuxingdazi.data.repo

import android.database.sqlite.SQLiteConstraintException
import androidx.room.withTransaction
import com.visualzyzy.chuxingdazi.data.db.dao.PlaceDao
import com.visualzyzy.chuxingdazi.data.db.dao.ScheduleDao
import com.visualzyzy.chuxingdazi.data.db.dao.TripPlaceDao
import com.visualzyzy.chuxingdazi.data.db.entity.ListEntity
import com.visualzyzy.chuxingdazi.data.db.entity.PlaceEntity
import com.visualzyzy.chuxingdazi.data.db.entity.PlaceListEntity
import com.visualzyzy.chuxingdazi.data.db.entity.ScheduleEntity
import com.visualzyzy.chuxingdazi.data.model.FieldSchemaCodec
import com.visualzyzy.chuxingdazi.data.db.entity.TripPlaceEntity
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** UNIQUE(name, lat, lng) 兜底命中：同名 + 坐标逐位相同（同一 POI 重复 / 并发插入）。 */
class DuplicatePlaceException(message: String) : Exception(message)

/** S07 删除确认文案需要的两个数字（§6 S07：N 个行程里还有 M 段安排）。 */
data class DeleteImpact(val tripCount: Int, val scheduleCount: Int)

interface PlaceRepository {
    fun observeAll(): Flow<List<PlaceEntity>>
    fun observeById(id: String): Flow<PlaceEntity?>
    suspend fun getById(id: String): PlaceEntity?
    suspend fun getAll(): List<PlaceEntity>
    suspend fun getByCategory(categoryId: String): List<PlaceEntity>

    /**
     * 服务端分页读取点位（AppFunctions `getPlaces`）：过滤、排序与 `LIMIT/OFFSET` 都在 SQL 内完成。
     *
     * 语义要求：
     * - 多个过滤条件取交集；`nameKeyword` 是「名称包含」匹配；
     * - 稳定排序 `createdAt DESC, id ASC`，`id` 兜底保证分页不重不漏；
     * - 页行与总数在同一读事务内取回，越界 `offset` 返回空页、`total` 仍是真实过滤总数。
     *
     * 关键词处理：仓库层把 `\`、`%`、`_` 转义后包成 `%...%` 绑定到 SQL 的 `LIKE ... ESCAPE '\'`，
     * 通配符只按字面字符匹配。大小写折叠由运行时 SQLite 的 `LIKE` 实现决定：标准 SQLite 仅对
     * ASCII 字母忽略大小写，启用 ICU 扩展的构建（Android/Robolectric 常见）还会折叠其它字母；
     * 因此与 Kotlin Unicode `ignoreCase` 不保证完全一致。中文无大小写，结果不变。
     */
    suspend fun queryPage(
        categoryId: String?,
        visited: Boolean?,
        nameKeyword: String?,
        listId: String?,
        offset: Int,
        limit: Int,
    ): PlacePageResult

    suspend fun add(place: PlaceEntity): PlaceEntity

    /** 应用层硬拦（主力，§14.1 #34）：同名 + 距离 <5m 视为同一点位。 */
    suspend fun findNearbyDuplicate(name: String, lat: Double, lng: Double): PlaceEntity?

    /**
     * 软提示：5 米内的**任意**已有点位（不管名称）——搜索「坐标很近、名称不同」
     * 的软提示与 S06/S08 保存坐标前的确认共用。excludePlaceId 用于调整坐标（排除自身）。
     */
    suspend fun findVeryClosePlace(lat: Double, lng: Double, excludePlaceId: String? = null): PlaceEntity?

    /**
     * 带版本守卫的更新：同一事务内读 → 版本比对 → 写入，新版本按 `max(now, old + 1)` 单调推进。
     *
     * - `expectedUpdatedAt` 必须为正数（0/负数不表示“跳过检查”）；
     * - 与当前 `place.updatedAt` 不等 → [VersionConflictException]，不写入；
     * - `mutate` 只能改业务字段，返回值里的 `id` 必须与当前一致（由本方法强制）。
     *
     * UI 与 AppFunctions 的“编辑点位”都必须走本方法。
     */
    suspend fun updateVersioned(
        placeId: String,
        expectedUpdatedAt: Long,
        mutate: (PlaceEntity) -> PlaceEntity,
    ): PlaceEntity

    suspend fun delete(placeId: String)
    suspend fun impactOfDelete(placeId: String): DeleteImpact
    suspend fun findByPoiUid(poiUid: String): PlaceEntity?

    /**
     * deletePlace 的只读影响快照：清单关系、行程成员、受影响的行程 id、该点位在全部行程里的安排。
     * 多次查询在同一读事务内完成，保证快照来自同一时刻；不写库，供两阶段预览与 token 绑定使用。
     */
    suspend fun placeDeleteImpact(placeId: String): PlaceDeleteImpact

    /**
     * 带版本守卫的删点位：同一事务内版本比对 → 复核影响快照 → 删 place_list / trip_place /
     * schedule / traffic_leg_cache → 删点位本身 → 批量推进全部受影响行程的聚合版本。
     *
     * `expectedUpdatedAt` 是**点位版本**；[expectedImpact] 是确认时的影响快照。任一不匹配
     * → [VersionConflictException]，不删除任何数据。
     */
    suspend fun placeDeleteVersioned(
        placeId: String,
        expectedUpdatedAt: Long,
        expectedImpact: PlaceDeleteImpact,
    ): PlaceDeleteOutcome

    /** S07 标签行：该点位所属的清单。 */
    suspend fun listsOfPlace(placeId: String): List<ListEntity>

    // ---- 区域记录 ----

    /** 「省份表」：已有点位的省份聚合（S04 按照地区筛选）。 */
    fun observeProvinceCounts(): Flow<List<com.visualzyzy.chuxingdazi.data.db.dao.RegionCountRow>>

    /** 「省份-城市记录表」：每省已用的城市聚合（S04 按照地区筛选）。 */
    fun observeProvinceCityCounts(): Flow<List<com.visualzyzy.chuxingdazi.data.db.dao.RegionCityCountRow>>

    /** 「地区未知」点位数（S04 地区胶囊新增项；自愈完成前这些点也能被筛出）。 */
    fun observeUnknownRegionCount(): Flow<Int>
}

/** 点位分页结果：当前页实体 + 过滤后的总数（同一读事务快照）。 */
data class PlacePageResult(
    val items: List<PlaceEntity>,
    val total: Int,
)

/** deletePlace 预览快照（不写库）。 */
data class PlaceDeleteImpact(
    val relations: List<PlaceListEntity>,
    val members: List<TripPlaceEntity>,
    val schedules: List<ScheduleEntity>,
) {
    val listRelations: Int get() = relations.size
    val tripMembers: Int get() = members.size
    val affectedTripIds: List<String>
        get() = (members.map { it.tripId } + schedules.map { it.tripId }).distinct()
}

/** deletePlace 事务结果。 */
data class PlaceDeleteOutcome(
    val removedListRelations: Int,
    val removedTripMembers: Int,
    val removedSchedules: Int,
    val affectedTrips: Int,
)

@Singleton
class PlaceRepositoryImpl @Inject constructor(
    private val db: com.visualzyzy.chuxingdazi.data.db.ChuxingdaziDatabase,
    private val placeDao: PlaceDao,
    private val placeListDao: com.visualzyzy.chuxingdazi.data.db.dao.PlaceListDao,
    private val tripPlaceDao: TripPlaceDao,
    private val scheduleDao: ScheduleDao,
    private val trafficLegDao: com.visualzyzy.chuxingdazi.data.db.dao.TrafficLegDao,
) : PlaceRepository {

    override fun observeAll(): Flow<List<PlaceEntity>> = placeDao.observeAll()

    override fun observeById(id: String): Flow<PlaceEntity?> = placeDao.observeById(id)

    override suspend fun getById(id: String): PlaceEntity? = placeDao.getById(id)

    override suspend fun getAll(): List<PlaceEntity> = placeDao.getAll()

    override suspend fun getByCategory(categoryId: String): List<PlaceEntity> = placeDao.getByCategory(categoryId)

    override suspend fun queryPage(
        categoryId: String?,
        visited: Boolean?,
        nameKeyword: String?,
        listId: String?,
        offset: Int,
        limit: Int,
    ): PlacePageResult = db.withTransaction {
        // 关键词只在这一处转义并包成包含模式；SQL 侧固定 LIKE ... ESCAPE '\' 且全部走参数绑定。
        val pattern = likeContainsPattern(nameKeyword)
        PlacePageResult(
            items = placeDao.pagePlaces(categoryId, visited, pattern, listId, limit, offset),
            total = placeDao.countPlaces(categoryId, visited, pattern, listId),
        )
    }

    override suspend fun add(place: PlaceEntity): PlaceEntity {
        try {
            if (place.customSchema == "[]") {
                placeDao.insert(place)
            } else {
                db.withTransaction {
                    validateCustomFields(place)
                    placeDao.insert(place)
                }
            }
            return place
        } catch (e: SQLiteConstraintException) {
            throw DuplicatePlaceException("已存在同名且坐标相同的点位：${place.name}")
        }
    }

    override suspend fun findNearbyDuplicate(name: String, lat: Double, lng: Double): PlaceEntity? =
        placeDao.findSameName(name).firstOrNull { distanceMeters(it.lat, it.lng, lat, lng) < 5.0 }

    override suspend fun findVeryClosePlace(lat: Double, lng: Double, excludePlaceId: String?): PlaceEntity? =
        placeDao.getAll().minByOrNull { distanceMeters(it.lat, it.lng, lat, lng) }
            ?.takeIf { distanceMeters(it.lat, it.lng, lat, lng) < 5.0 && it.id != excludePlaceId }

    override suspend fun updateVersioned(
        placeId: String,
        expectedUpdatedAt: Long,
        mutate: (PlaceEntity) -> PlaceEntity,
    ): PlaceEntity {
        Versioning.requireExpected(expectedUpdatedAt)
        return db.withTransaction {
            val current = placeDao.getById(placeId) ?: throw IllegalArgumentException("点位不存在")
            if (current.updatedAt != expectedUpdatedAt) {
                throw VersionConflictException(expectedUpdatedAt, current.updatedAt)
            }
            val mutated = mutate(current)
            require(mutated.id == current.id) { "不可通过更新修改点位 id" }
            validateCustomFields(mutated, current)
            val updated = mutated.copy(
                updatedAt = Versioning.next(System.currentTimeMillis(), current.updatedAt),
            )
            try {
                placeDao.update(updated)
            } catch (e: SQLiteConstraintException) {
                throw DuplicatePlaceException("已存在同名且坐标相同的点位：${updated.name}")
            }
            updated
        }
    }

    private suspend fun validateCustomFields(place: PlaceEntity, previous: PlaceEntity? = null) {
        val sameCategory = previous?.categoryId == place.categoryId
        if (sameCategory && previous?.customSchema == place.customSchema) return
        val customKeys = FieldSchemaCodec.decode(place.customSchema).mapTo(HashSet()) { it.key }
        if (customKeys.isEmpty()) return
        // 迁入时校验全部点位自定义键，原分类内只校验新增键。
        if (sameCategory && previous != null) {
            FieldSchemaCodec.decode(previous.customSchema).forEach { customKeys.remove(it.key) }
        }
        if (customKeys.isEmpty()) return
        val template = db.categoryDao().getById(place.categoryId)?.fieldSchema ?: return
        val templateKeys = FieldSchemaCodec.decode(template).mapTo(HashSet()) { it.key }
        requireNoTemplateFieldOverlap(templateKeys, customKeys)
    }

    /**
     * 删点位（§5.3 删除语义）：同一事务内删除它在**所有行程**里的 schedule、trip_place、
     * place_list 关系与 traffic_leg_cache，再删点位本身，并推进仍存在的受影响行程的聚合版本；
     * 行程本身保留，即使因此变空也不删。traffic_leg_cache 无外键（P7），失效腿同步清。
     */
    override suspend fun delete(placeId: String) {
        db.withTransaction {
            val memberTripIds = tripPlaceDao.tripIdsForPlace(placeId)
            val schedules = scheduleDao.allForPlace(placeId)
            val affectedTripIds = (memberTripIds + schedules.map { it.tripId }).distinct()

            scheduleDao.deleteAllForPlace(placeId)
            tripPlaceDao.deleteAllForPlace(placeId)
            placeListDao.deleteAllForPlace(placeId)
            trafficLegDao.deleteForPlace(placeId)
            placeDao.deleteById(placeId)

            val now = System.currentTimeMillis()
            bumpTripVersions(affectedTripIds, now)
        }
    }

    override suspend fun impactOfDelete(placeId: String): DeleteImpact =
        DeleteImpact(
            tripCount = tripPlaceDao.countTripsForPlace(placeId),
            scheduleCount = scheduleDao.countForPlace(placeId),
        )

    override suspend fun placeDeleteImpact(placeId: String): PlaceDeleteImpact = db.withTransaction {
        readPlaceDeleteImpact(placeId)
    }

    private suspend fun readPlaceDeleteImpact(placeId: String): PlaceDeleteImpact = PlaceDeleteImpact(
        relations = placeListDao.relationsForPlace(placeId),
        members = tripPlaceDao.membersForPlace(placeId),
        schedules = scheduleDao.allForPlace(placeId),
    )

    override suspend fun placeDeleteVersioned(
        placeId: String,
        expectedUpdatedAt: Long,
        expectedImpact: PlaceDeleteImpact,
    ): PlaceDeleteOutcome {
        Versioning.requireExpected(expectedUpdatedAt)
        return db.withTransaction {
            val place = placeDao.getById(placeId) ?: throw IllegalArgumentException("点位不存在")
            if (place.updatedAt != expectedUpdatedAt) {
                throw VersionConflictException(expectedUpdatedAt, place.updatedAt)
            }
            val currentImpact = readPlaceDeleteImpact(placeId)
            if (currentImpact != expectedImpact) {
                throw VersionConflictException(expectedUpdatedAt, place.updatedAt)
            }

            scheduleDao.deleteAllForPlace(placeId)
            tripPlaceDao.deleteAllForPlace(placeId)
            placeListDao.deleteAllForPlace(placeId)
            trafficLegDao.deleteForPlace(placeId)
            placeDao.deleteById(placeId)

            val now = System.currentTimeMillis()
            val affectedTrips = bumpTripVersions(currentImpact.affectedTripIds, now)
            PlaceDeleteOutcome(
                removedListRelations = currentImpact.listRelations,
                removedTripMembers = currentImpact.tripMembers,
                removedSchedules = currentImpact.schedules.size,
                affectedTrips = affectedTrips,
            )
        }
    }

    /**
     * 批量推进受影响行程的聚合版本：单条 SQL 按 [Versioning.next] 语义推进
     * （`updated_at >= now` 则 +1，否则取 now），避免逐行程读改写；返回实际存在的行数。
     * 受影响 id 按 SQLite 变量上限分批。
     *
     * 事务约束：`db.query` 与 `db.openHelper.writableDatabase.execSQL` 走同一个 Room 管理的
     * 可写连接，依赖当前调用方已处于 `db.withTransaction` 内，才能与级联删除同事务提交/回滚；
     * 升级 Room 时需用 DeleteImpactTransactionTest / DaoPageQueryTest 类回归测试验证该前提。
     */
    private fun bumpTripVersions(tripIds: List<String>, now: Long): Int {
        val distinct = tripIds.distinct()
        if (distinct.isEmpty()) return 0
        val database = db.openHelper.writableDatabase
        var affected = 0
        distinct.chunked(SQLITE_BIND_CHUNK).forEach { chunk ->
            val existing = mutableListOf<String>()
            val queryArgs = Array<Any?>(chunk.size) { chunk[it] }
            db.query(
                "SELECT id FROM trip WHERE id IN (${sqlPlaceholders(chunk.size)})",
                queryArgs,
            ).use { cursor ->
                while (cursor.moveToNext()) existing += cursor.getString(0)
            }
            if (existing.isEmpty()) return@forEach
            val updateArgs = arrayOfNulls<Any>(existing.size + 2)
            updateArgs[0] = now
            updateArgs[1] = now
            existing.forEachIndexed { index, id -> updateArgs[index + 2] = id }
            database.execSQL(
                "UPDATE trip SET updated_at = CASE WHEN updated_at >= ? THEN updated_at + 1 ELSE ? END " +
                    "WHERE id IN (${sqlPlaceholders(existing.size)})",
                updateArgs,
            )
            affected += existing.size
        }
        return affected
    }

    override suspend fun findByPoiUid(poiUid: String): PlaceEntity? = placeDao.findByPoiUid(poiUid)

    override suspend fun listsOfPlace(placeId: String): List<ListEntity> = placeListDao.listsForPlace(placeId)

    override fun observeProvinceCounts(): Flow<List<com.visualzyzy.chuxingdazi.data.db.dao.RegionCountRow>> =
        placeDao.observeProvinceCounts()

    override fun observeProvinceCityCounts(): Flow<List<com.visualzyzy.chuxingdazi.data.db.dao.RegionCityCountRow>> =
        placeDao.observeProvinceCityCounts()

    override fun observeUnknownRegionCount(): Flow<Int> = placeDao.observeUnknownRegionCount()

    /**
     * 把关键词转成 SQLite `LIKE` 的包含模式。
     *
     * 先按 `ESCAPE '\'` 转义 `\`、`%`、`_`（让它们按字面字符匹配），再包成 `%...%`；
     * 空白关键词返回 `null`，对应 SQL 里的「不过滤」。这里只生成绑定值，不参与 SQL 文本。
     */
    private fun likeContainsPattern(keyword: String?): String? {
        val value = keyword?.trim().orEmpty()
        if (value.isEmpty()) return null
        val escaped = buildString(value.length + 2) {
            value.forEach { ch ->
                if (ch == '\\' || ch == '%' || ch == '_') append('\\')
                append(ch)
            }
        }
        return "%$escaped%"
    }

    private fun distanceMeters(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
        val r = 6371000.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLng = Math.toRadians(lng2 - lng1)
        val h = sin(dLat / 2).pow(2) + cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLng / 2).pow(2)
        return 2 * r * asin(sqrt(h))
    }
}
