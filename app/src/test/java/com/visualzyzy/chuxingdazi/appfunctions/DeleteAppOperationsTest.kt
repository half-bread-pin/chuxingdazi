package com.visualzyzy.chuxingdazi.appfunctions

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.visualzyzy.chuxingdazi.data.appfunctions.common.AppFunctionErrorCode
import com.visualzyzy.chuxingdazi.data.appfunctions.common.AppFunctionFailure
import com.visualzyzy.chuxingdazi.data.appfunctions.common.ConfirmationStore
import com.visualzyzy.chuxingdazi.data.appfunctions.common.InstallIdentity
import com.visualzyzy.chuxingdazi.data.appfunctions.domain.DeleteAppOperations
import com.visualzyzy.chuxingdazi.data.appfunctions.domain.toCategorySummary
import com.visualzyzy.chuxingdazi.data.appfunctions.model.DeleteCategoryParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.DeleteListParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.DeletePackingItemParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.DeletePlaceParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.DeleteTripParams
import com.visualzyzy.chuxingdazi.data.db.ChuxingdaziDatabase
import com.visualzyzy.chuxingdazi.data.db.TestDb
import com.visualzyzy.chuxingdazi.data.db.entity.CategoryEntity
import com.visualzyzy.chuxingdazi.data.db.entity.ListEntity
import com.visualzyzy.chuxingdazi.data.db.entity.PackingItemEntity
import com.visualzyzy.chuxingdazi.data.db.entity.PlaceEntity
import com.visualzyzy.chuxingdazi.data.db.entity.PlaceListEntity
import com.visualzyzy.chuxingdazi.data.db.entity.ScheduleEntity
import com.visualzyzy.chuxingdazi.data.db.entity.TripEntity
import com.visualzyzy.chuxingdazi.data.db.entity.TripPlaceEntity
import com.visualzyzy.chuxingdazi.data.repo.CategoryRepository
import com.visualzyzy.chuxingdazi.data.repo.CategoryRepositoryImpl
import com.visualzyzy.chuxingdazi.data.repo.ListRepository
import com.visualzyzy.chuxingdazi.data.repo.ListRepositoryImpl
import com.visualzyzy.chuxingdazi.data.repo.PackingRepository
import com.visualzyzy.chuxingdazi.data.repo.PackingRepositoryImpl
import com.visualzyzy.chuxingdazi.data.repo.PlaceDeleteImpact
import com.visualzyzy.chuxingdazi.data.repo.PlaceDeleteOutcome
import com.visualzyzy.chuxingdazi.data.repo.PlaceRepository
import com.visualzyzy.chuxingdazi.data.repo.PlaceRepositoryImpl
import com.visualzyzy.chuxingdazi.data.repo.TripDeleteImpact
import com.visualzyzy.chuxingdazi.data.repo.TripDeleteOutcome
import com.visualzyzy.chuxingdazi.data.repo.TripRepository
import com.visualzyzy.chuxingdazi.data.repo.TripRepositoryImpl
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

/**
 * 删除域应用服务：点位 / 清单 / 行程 / 分类 / 物资的五套两阶段确认与级联事务。
 *
 * 业务表用真实内存库；确认 token 用真实实现 + 临时文件，覆盖预览不写库、token 一次性、
 * 过期/错误 token 不执行、版本过期 CONFLICT、重复删除 ElementNotFound 与级联计数。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class DeleteAppOperationsTest {

    private lateinit var context: Context
    private lateinit var db: ChuxingdaziDatabase
    private lateinit var placeRepository: PlaceRepository
    private lateinit var listRepository: ListRepository
    private lateinit var tripRepository: TripRepository
    private lateinit var categoryRepository: CategoryRepository
    private lateinit var packingRepository: PackingRepository
    private lateinit var store: ConfirmationStore
    private lateinit var identity: InstallIdentity
    private lateinit var ops: DeleteAppOperations
    private lateinit var installFile: File
    private lateinit var tokenFile: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = TestDb.create()
        placeRepository = PlaceRepositoryImpl(
            db,
            db.placeDao(),
            db.placeListDao(),
            db.tripPlaceDao(),
            db.scheduleDao(),
            db.trafficLegDao(),
        )
        listRepository = ListRepositoryImpl(db, db.listDao(), db.placeListDao())
        tripRepository = TripRepositoryImpl(db, db.tripDao(), db.tripPlaceDao(), db.scheduleDao(), db.placeDao())
        categoryRepository = CategoryRepositoryImpl(db, db.categoryDao(), db.placeDao())
        packingRepository = PackingRepositoryImpl(db, db.packingDao())
        installFile = File(context.cacheDir, "delete-install-${System.nanoTime()}.json")
        identity = InstallIdentity.load(installFile)
        tokenFile = File(context.cacheDir, "delete-tokens-${System.nanoTime()}.json")
        store = ConfirmationStore(tokenFile, identity)
        ops = newOps(store)
    }

    @After
    fun tearDown() {
        if (installFile.exists()) installFile.delete()
        tokenFile.parentFile?.listFiles()
            ?.filter { it.name.startsWith("delete-tokens-") && it.name.endsWith(".json") }
            ?.forEach { it.delete() }
        TestDb.closeDb(db)
    }

    // ---------- deletePlace ----------

    @Test
    fun `deletePlace 预览只算影响不写库`() = runBlocking {
        seedPlace("p1", updatedAt = 1_000)
        seedList("l1")
        seedTrip("t1", updatedAt = 1_000)
        addMember("t1", "p1")
        addRelation("p1", "l1")
        insertSchedule("s1", "t1", "p1")

        val result = ops.deletePlace(DeletePlaceParams("p1", 1_000, null))

        assertEquals("REQUIRES_CONFIRMATION", result.status)
        assertEquals(1, result.removedListRelations)
        assertEquals(1, result.removedTripMembers)
        assertEquals(1, result.removedSchedules)
        assertEquals(1, result.affectedTrips)
        assertNotNull(result.confirmationToken)
        assertNotNull(db.placeDao().getById("p1"))
        assertEquals(1, db.placeListDao().countForPlace("p1"))
        assertEquals(1, db.tripPlaceDao().countInTrip("t1"))
        assertEquals(1, db.scheduleDao().allForBackup().size)
        assertEquals(1_000L, db.tripDao().getById("t1")?.updatedAt)
    }

    @Test
    fun `deletePlace 带 token 级联删除并推进受影响行程版本`() = runBlocking {
        seedPlace("p1", updatedAt = 1_000)
        seedPlace("p9", updatedAt = 1_000)
        seedList("l1")
        seedTrip("t1", updatedAt = 1_000)
        seedTrip("t2", updatedAt = 1_000)
        addMember("t1", "p1")
        addMember("t2", "p1")
        addMember("t1", "p9")
        addRelation("p1", "l1")
        insertSchedule("s1", "t1", "p1")
        insertSchedule("s2", "t2", "p1")

        val preview = ops.deletePlace(DeletePlaceParams("p1", 1_000, null))
        val applied = ops.deletePlace(DeletePlaceParams("p1", 1_000, preview.confirmationToken))

        assertEquals("APPLIED", applied.status)
        assertEquals(1, applied.removedListRelations)
        assertEquals(2, applied.removedTripMembers)
        assertEquals(2, applied.removedSchedules)
        assertEquals(2, applied.affectedTrips)
        assertNull(db.placeDao().getById("p1"))
        assertNotNull(db.placeDao().getById("p9"))
        assertNotNull(db.listDao().getById("l1"))
        assertEquals(0, db.placeListDao().countForPlace("p1"))
        assertEquals(1, db.tripPlaceDao().countInTrip("t1"))
        assertEquals(0, db.tripPlaceDao().countInTrip("t2"))
        assertEquals(0, db.scheduleDao().allForBackup().size)
        assertNotEquals(1_000L, db.tripDao().getById("t1")?.updatedAt)
        assertNotEquals(1_000L, db.tripDao().getById("t2")?.updatedAt)
        assertEquals(0, store.activeCount())
    }

    @Test
    fun `deletePlace 错误 token 不执行`() = runBlocking {
        seedPlace("p1", updatedAt = 1_000)
        seedList("l1")
        addRelation("p1", "l1")

        val result = ops.deletePlace(DeletePlaceParams("p1", 1_000, "not-a-token"))

        assertEquals("CONFLICT", result.status)
        assertNotNull(db.placeDao().getById("p1"))
        assertEquals(1, db.placeListDao().countForPlace("p1"))
    }

    @Test
    fun `deletePlace 过期 token 不执行`() = runBlocking {
        seedPlace("p1", updatedAt = 1_000)
        val expiredFile = File(context.cacheDir, "delete-tokens-expired-${System.nanoTime()}.json")
        val expiredOps = newOps(ConfirmationStore(expiredFile, identity, ttlMs = 0L))

        val preview = expiredOps.deletePlace(DeletePlaceParams("p1", 1_000, null))
        val result = expiredOps.deletePlace(DeletePlaceParams("p1", 1_000, preview.confirmationToken))

        assertEquals("CONFLICT", result.status)
        assertNotNull(db.placeDao().getById("p1"))
        assertTrue(expiredFile.delete())
    }

    @Test
    fun `deletePlace 版本过期返回 CONFLICT 且不删`() = runBlocking {
        seedPlace("p1", updatedAt = 1_000)

        val result = ops.deletePlace(DeletePlaceParams("p1", 999, null))

        assertEquals("CONFLICT", result.status)
        assertEquals(1_000L, result.currentUpdatedAt)
        assertNotNull(db.placeDao().getById("p1"))
    }

    @Test
    fun `deletePlace 重复删除返回 ElementNotFound`() = runBlocking {
        seedPlace("p1", updatedAt = 1_000)
        val preview = ops.deletePlace(DeletePlaceParams("p1", 1_000, null))
        ops.deletePlace(DeletePlaceParams("p1", 1_000, preview.confirmationToken))

        assertFailure(AppFunctionErrorCode.ELEMENT_NOT_FOUND) {
            ops.deletePlace(DeletePlaceParams("p1", 1_000, null))
        }
    }

    @Test
    fun `deletePlace 预览后新增安排使旧 token 失效`() = runBlocking {
        seedPlace("p1", updatedAt = 1_000)
        seedTrip("t1", updatedAt = 1_000)
        addMember("t1", "p1")
        insertSchedule("s1", "t1", "p1")
        val preview = ops.deletePlace(DeletePlaceParams("p1", 1_000, null))

        // 绕过 AI 的段级写入：点位版本不变，安排集合变了。
        insertSchedule("s2", "t1", "p1")

        val result = ops.deletePlace(DeletePlaceParams("p1", 1_000, preview.confirmationToken))

        assertEquals("CONFLICT", result.status)
        assertNotNull(db.placeDao().getById("p1"))
        assertEquals(2, db.scheduleDao().allForBackup().size)
    }

    @Test
    fun `deletePlace 预览后移到另一清单时拒绝旧 token`() = runBlocking {
        seedPlace("p1")
        seedList("l1")
        seedList("l2")
        addRelation("p1", "l1")
        val preview = ops.deletePlace(DeletePlaceParams("p1", 1_000, null))
        assertEquals(1, preview.removedListRelations)

        listRepository.removePlace("p1", "l1")
        listRepository.addPlace("p1", "l2")

        val result = ops.deletePlace(DeletePlaceParams("p1", 1_000, preview.confirmationToken))
        assertEquals("CONFLICT", result.status)
        assertNotNull(db.placeDao().getById("p1"))
        assertTrue(listRepository.isPlaceInList("p1", "l2"))
    }

    @Test
    fun `deletePlace 预览后改换成员行程即使受影响行程数相同也返回冲突`() = runBlocking {
        seedPlace("p1")
        seedTrip("t1")
        seedTrip("t2")
        addMember("t1", "p1")
        val preview = ops.deletePlace(DeletePlaceParams("p1", 1_000, null))
        assertEquals(1, preview.removedTripMembers)
        assertEquals(1, preview.affectedTrips)

        db.tripPlaceDao().remove("t1", "p1")
        addMember("t2", "p1")

        val result = ops.deletePlace(DeletePlaceParams("p1", 1_000, preview.confirmationToken))
        assertEquals("CONFLICT", result.status)
        assertNotNull(db.placeDao().getById("p1"))
        assertTrue(db.tripPlaceDao().isMember("t2", "p1"))
        assertEquals(1_000L, db.tripDao().getById("t2")?.updatedAt)
    }

    @Test
    fun `deletePlace 删除事务内影响快照不一致返回 CONFLICT 且不删除`() = runBlocking {
        seedPlace("p1", updatedAt = 1_000)
        seedTrip("t1", updatedAt = 1_000)
        addMember("t1", "p1")
        insertSchedule("s1", "t1", "p1")
        // 模拟 consume 与删除事务之间并发新增安排（不推进点位版本）。
        val racingRepo = object : PlaceRepository by placeRepository {
            override suspend fun placeDeleteVersioned(
                placeId: String,
                expectedUpdatedAt: Long,
                expectedImpact: PlaceDeleteImpact,
            ): PlaceDeleteOutcome {
                insertSchedule("s2", "t1", placeId)
                return placeRepository.placeDeleteVersioned(placeId, expectedUpdatedAt, expectedImpact)
            }
        }
        val racingOps = DeleteAppOperations(
            placeRepository = racingRepo,
            listRepository = listRepository,
            tripRepository = tripRepository,
            categoryRepository = categoryRepository,
            packingRepository = packingRepository,
            confirmationStore = store,
        )

        val preview = racingOps.deletePlace(DeletePlaceParams("p1", 1_000, null))
        val result = racingOps.deletePlace(DeletePlaceParams("p1", 1_000, preview.confirmationToken))

        assertEquals("CONFLICT", result.status)
        assertNotNull(db.placeDao().getById("p1"))
        assertEquals(2, db.scheduleDao().allForBackup().size)
        assertEquals(1, db.tripPlaceDao().countInTrip("t1"))
    }

    @Test
    fun `deletePlace 缺省或非正版本报非法参数`() {
        assertFailure(AppFunctionErrorCode.INVALID_ARGUMENT) {
            ops.deletePlace(DeletePlaceParams("p1", null, null))
        }
        assertFailure(AppFunctionErrorCode.INVALID_ARGUMENT) {
            ops.deletePlace(DeletePlaceParams("p1", 0, null))
        }
        assertFailure(AppFunctionErrorCode.INVALID_ARGUMENT) {
            ops.deletePlace(DeletePlaceParams("  ", 1, null))
        }
    }

    // ---------- deleteList ----------

    @Test
    fun `deleteList 预览只算关系数不写库`() = runBlocking {
        seedPlace("p1")
        seedPlace("p2")
        seedList("l1", updatedAt = 1_000)
        addRelation("p1", "l1")
        addRelation("p2", "l1")

        val result = ops.deleteList(DeleteListParams("l1", 1_000, null))

        assertEquals("REQUIRES_CONFIRMATION", result.status)
        assertEquals(2, result.removedPlaceRelations)
        assertNotNull(db.listDao().getById("l1"))
        assertEquals(2, db.placeListDao().countInList("l1"))
    }

    @Test
    fun `deleteList 带 token 只删关系保留点位`() = runBlocking {
        seedPlace("p1")
        seedPlace("p2")
        seedList("l1", updatedAt = 1_000)
        addRelation("p1", "l1")
        addRelation("p2", "l1")

        val preview = ops.deleteList(DeleteListParams("l1", 1_000, null))
        val applied = ops.deleteList(DeleteListParams("l1", 1_000, preview.confirmationToken))

        assertEquals("APPLIED", applied.status)
        assertEquals(2, applied.removedPlaceRelations)
        assertNull(db.listDao().getById("l1"))
        assertEquals(0, db.placeListDao().countInList("l1"))
        assertNotNull(db.placeDao().getById("p1"))
        assertNotNull(db.placeDao().getById("p2"))
    }

    @Test
    fun `deleteList 预览后同量替换成员时拒绝旧 token`() = runBlocking {
        seedPlace("p1")
        seedPlace("p2")
        seedList("l1")
        addRelation("p1", "l1")
        val preview = ops.deleteList(DeleteListParams("l1", 1_000, null))
        assertEquals(1, preview.removedPlaceRelations)

        listRepository.removePlace("p1", "l1")
        listRepository.addPlace("p2", "l1")

        val result = ops.deleteList(DeleteListParams("l1", 1_000, preview.confirmationToken))
        assertEquals("CONFLICT", result.status)
        assertNotNull(db.listDao().getById("l1"))
        assertTrue(listRepository.isPlaceInList("p2", "l1"))
    }

    @Test
    fun `deleteList 错误 token 不执行`() = runBlocking {
        seedList("l1", updatedAt = 1_000)

        val result = ops.deleteList(DeleteListParams("l1", 1_000, "bad"))

        assertEquals("CONFLICT", result.status)
        assertNotNull(db.listDao().getById("l1"))
    }

    @Test
    fun `deleteList 版本过期返回 CONFLICT`() = runBlocking {
        seedList("l1", updatedAt = 1_000)

        val result = ops.deleteList(DeleteListParams("l1", 500, null))

        assertEquals("CONFLICT", result.status)
        assertEquals(1_000L, result.currentUpdatedAt)
        assertNotNull(db.listDao().getById("l1"))
    }

    @Test
    fun `deleteList 重复删除返回 ElementNotFound`() = runBlocking {
        seedList("l1", updatedAt = 1_000)
        val preview = ops.deleteList(DeleteListParams("l1", 1_000, null))
        ops.deleteList(DeleteListParams("l1", 1_000, preview.confirmationToken))

        assertFailure(AppFunctionErrorCode.ELEMENT_NOT_FOUND) {
            ops.deleteList(DeleteListParams("l1", 1_000, null))
        }
    }

    // ---------- deleteTrip ----------

    @Test
    fun `deleteTrip 预览只算影响不写库`() = runBlocking {
        seedPlace("p1")
        seedTrip("t1", updatedAt = 1_000)
        addMember("t1", "p1")
        insertSchedule("s1", "t1", "p1")
        insertPacking("i1", "t1")

        val result = ops.deleteTrip(DeleteTripParams("t1", 1_000, null))

        assertEquals("REQUIRES_CONFIRMATION", result.status)
        assertEquals(1, result.removedPlaces)
        assertEquals(1, result.removedSchedules)
        assertEquals(1, result.removedPackingItems)
        assertNotNull(db.tripDao().getById("t1"))
        assertEquals(1, db.tripPlaceDao().countInTrip("t1"))
        assertEquals(1, db.scheduleDao().allForBackup().size)
        assertEquals(1, db.packingDao().allForBackup().size)
    }

    @Test
    fun `deleteTrip 带 token 级联删成员安排物资`() = runBlocking {
        seedPlace("p1")
        seedList("l1")
        addRelation("p1", "l1")
        seedTrip("t1", updatedAt = 1_000)
        seedTrip("t2", updatedAt = 1_000)
        addMember("t1", "p1")
        addMember("t2", "p1")
        insertSchedule("s1", "t1", "p1")
        insertSchedule("s2", "t2", "p1")
        insertPacking("i1", "t1")
        insertPacking("i2", "t2")

        val preview = ops.deleteTrip(DeleteTripParams("t1", 1_000, null))
        val applied = ops.deleteTrip(DeleteTripParams("t1", 1_000, preview.confirmationToken))

        assertEquals("APPLIED", applied.status)
        assertEquals(1, applied.removedPlaces)
        assertEquals(1, applied.removedSchedules)
        assertEquals(1, applied.removedPackingItems)
        assertNull(db.tripDao().getById("t1"))
        assertNotNull(db.tripDao().getById("t2"))
        assertEquals(0, db.tripPlaceDao().countInTrip("t1"))
        assertEquals(1, db.scheduleDao().allForBackup().size)
        assertEquals(1, db.packingDao().allForBackup().size)
        assertNotNull(db.placeDao().getById("p1"))
        assertEquals(1, db.placeListDao().countInList("l1"))
    }

    @Test
    fun `deleteTrip 错误 token 不执行`() = runBlocking {
        seedTrip("t1", updatedAt = 1_000)

        val result = ops.deleteTrip(DeleteTripParams("t1", 1_000, "bad"))

        assertEquals("CONFLICT", result.status)
        assertNotNull(db.tripDao().getById("t1"))
    }

    @Test
    fun `deleteTrip 预览后加物资使旧 token 失效`() = runBlocking {
        seedTrip("t1", updatedAt = 1_000)
        insertPacking("i1", "t1")
        val preview = ops.deleteTrip(DeleteTripParams("t1", 1_000, null))

        insertPacking("i2", "t1")

        val result = ops.deleteTrip(DeleteTripParams("t1", 1_000, preview.confirmationToken))

        assertEquals("CONFLICT", result.status)
        assertNotNull(db.tripDao().getById("t1"))
        assertEquals(2, db.packingDao().allForBackup().size)
    }

    @Test
    fun `deleteTrip 预览后同量替换物资需重新确认`() = runBlocking {
        seedTrip("t1")
        insertPacking("i1", "t1")
        val preview = ops.deleteTrip(DeleteTripParams("t1", 1_000, null))
        assertEquals(1, preview.removedPackingItems)

        packingRepository.deleteItem("i1")
        insertPacking("i2", "t1")

        val conflict = ops.deleteTrip(DeleteTripParams("t1", 1_000, preview.confirmationToken))
        assertEquals("CONFLICT", conflict.status)
        assertEquals(1_000L, db.tripDao().getById("t1")?.updatedAt)
        assertEquals(listOf("i2"), db.packingDao().forTrip("t1").map { it.id })

        val fresh = ops.deleteTrip(DeleteTripParams("t1", 1_000, null))
        val applied = ops.deleteTrip(DeleteTripParams("t1", 1_000, fresh.confirmationToken))
        assertEquals("APPLIED", applied.status)
        assertEquals(1, applied.removedPackingItems)
        assertNull(db.tripDao().getById("t1"))
        assertNull(db.packingDao().getById("i2"))
    }

    @Test
    fun `deleteTrip 预览后物资版本变化时拒绝旧 token`() = runBlocking {
        seedTrip("t1")
        insertPacking("i1", "t1")
        val preview = ops.deleteTrip(DeleteTripParams("t1", 1_000, null))
        val changed = packingRepository.setDoneVersioned("i1", 1_000, true)

        val conflict = ops.deleteTrip(DeleteTripParams("t1", 1_000, preview.confirmationToken))
        assertEquals("CONFLICT", conflict.status)
        assertEquals(1_000L, db.tripDao().getById("t1")?.updatedAt)
        assertEquals(changed, db.packingDao().getById("i1"))
    }

    @Test
    fun `deleteTrip 确认后事务前同量替换物资会保留新物资`() = runBlocking {
        seedTrip("t1")
        insertPacking("i1", "t1")
        val preview = ops.deleteTrip(DeleteTripParams("t1", 1_000, null))
        val racingRepo = object : TripRepository by tripRepository {
            override suspend fun tripDeleteVersioned(
                tripId: String,
                expectedUpdatedAt: Long,
                expectedImpact: TripDeleteImpact,
            ): TripDeleteOutcome {
                packingRepository.deleteItem("i1")
                insertPacking("i2", tripId)
                return tripRepository.tripDeleteVersioned(tripId, expectedUpdatedAt, expectedImpact)
            }
        }

        val result = newOps(store, racingRepo).deleteTrip(DeleteTripParams("t1", 1_000, preview.confirmationToken))
        assertEquals("CONFLICT", result.status)
        assertEquals(0, store.activeCount())
        assertEquals(1_000L, db.tripDao().getById("t1")?.updatedAt)
        assertEquals(listOf("i2"), db.packingDao().forTrip("t1").map { it.id })
    }

    @Test
    fun `deleteTrip 重复删除返回 ElementNotFound`() = runBlocking {
        seedTrip("t1", updatedAt = 1_000)
        val preview = ops.deleteTrip(DeleteTripParams("t1", 1_000, null))
        ops.deleteTrip(DeleteTripParams("t1", 1_000, preview.confirmationToken))

        assertFailure(AppFunctionErrorCode.ELEMENT_NOT_FOUND) {
            ops.deleteTrip(DeleteTripParams("t1", 1_000, null))
        }
    }

    // ---------- deleteCategory ----------

    @Test
    fun `deleteCategory 内置分类报不支持`() {
        assertFailure(AppFunctionErrorCode.NOT_SUPPORTED) {
            ops.deleteCategory(DeleteCategoryParams("sight", 1, null))
        }
    }

    @Test
    fun `deleteCategory 有占位使用时拒绝并回使用数`() = runBlocking {
        seedCategory("c1", updatedAt = 1_000)
        seedPlace("p1", categoryId = "c1")

        val result = ops.deleteCategory(DeleteCategoryParams("c1", 1_000, null))

        assertEquals("IN_USE", result.status)
        assertEquals(1, result.placesInUse)
        assertNull(result.confirmationToken)
        assertNotNull(db.categoryDao().getById("c1"))
        assertNotNull(db.placeDao().getById("p1"))
    }

    @Test
    fun `deleteCategory 使用 getCategories 返回的 updatedAt 可预览`() = runBlocking {
        seedCategory("c1", updatedAt = 42_000)

        val version = categoryRepository.getAll().first { it.id == "c1" }.toCategorySummary().updatedAt
        val preview = ops.deleteCategory(DeleteCategoryParams("c1", version, null))

        assertEquals("REQUIRES_CONFIRMATION", preview.status)
        assertEquals(version, preview.currentUpdatedAt)
        assertNotNull(db.categoryDao().getById("c1"))
    }

    @Test
    fun `deleteCategory 改到其它分类后可预览并删除`() = runBlocking {
        seedCategory("c1", updatedAt = 1_000)
        seedPlace("p1", categoryId = "c1", updatedAt = 1_000)
        db.placeDao().update(db.placeDao().getById("p1")!!.copy(categoryId = "other"))
        val version = categoryRepository.getById("c1")!!.updatedAt

        val preview = ops.deleteCategory(DeleteCategoryParams("c1", version, null))
        assertEquals("REQUIRES_CONFIRMATION", preview.status)
        assertEquals(0, preview.placesInUse)
        assertNotNull(db.categoryDao().getById("c1"))

        val applied = ops.deleteCategory(DeleteCategoryParams("c1", version, preview.confirmationToken))
        assertEquals("APPLIED", applied.status)
        assertNull(db.categoryDao().getById("c1"))
        assertEquals("other", db.placeDao().getById("p1")?.categoryId)
    }

    @Test
    fun `deleteCategory 错误 token 不执行`() = runBlocking {
        seedCategory("c1", updatedAt = 1_000)
        val version = categoryRepository.getById("c1")!!.updatedAt

        val result = ops.deleteCategory(DeleteCategoryParams("c1", version, "bad"))

        assertEquals("CONFLICT", result.status)
        assertNotNull(db.categoryDao().getById("c1"))
    }

    @Test
    fun `deleteCategory 版本过期返回 CONFLICT 并回真实占用数`() = runBlocking {
        seedCategory("c1", updatedAt = 1_000)
        seedPlace("p1", categoryId = "c1")
        seedPlace("p2", categoryId = "c1")
        val version = categoryRepository.getById("c1")!!.updatedAt

        val result = ops.deleteCategory(DeleteCategoryParams("c1", version - 1, null))

        assertEquals("CONFLICT", result.status)
        assertEquals(version, result.currentUpdatedAt)
        assertEquals(2, result.placesInUse)
        assertNotNull(db.categoryDao().getById("c1"))
    }

    @Test
    fun `deleteCategory 重复删除返回 ElementNotFound`() = runBlocking {
        seedCategory("c1", updatedAt = 1_000)
        val version = categoryRepository.getById("c1")!!.updatedAt
        val preview = ops.deleteCategory(DeleteCategoryParams("c1", version, null))
        ops.deleteCategory(DeleteCategoryParams("c1", version, preview.confirmationToken))

        assertFailure(AppFunctionErrorCode.ELEMENT_NOT_FOUND) {
            ops.deleteCategory(DeleteCategoryParams("c1", version, null))
        }
    }

    // ---------- deletePackingItem ----------

    @Test
    fun `deletePackingItem 跨行程 id 被拒`() = runBlocking {
        seedTrip("t1", updatedAt = 1_000)
        seedTrip("t2", updatedAt = 1_000)
        insertPacking("i1", "t2")

        assertFailure(AppFunctionErrorCode.ELEMENT_NOT_FOUND) {
            ops.deletePackingItem(DeletePackingItemParams("t1", "i1", 1_000, null))
        }
        assertNotNull(db.packingDao().getById("i1"))
    }

    @Test
    fun `deletePackingItem 预览不写库`() = runBlocking {
        seedTrip("t1", updatedAt = 1_000)
        insertPacking("i1", "t1", updatedAt = 1_000)

        val result = ops.deletePackingItem(DeletePackingItemParams("t1", "i1", 1_000, null))

        assertEquals("REQUIRES_CONFIRMATION", result.status)
        assertEquals(1, result.removedItems)
        assertNotNull(result.confirmationToken)
        assertNotNull(db.packingDao().getById("i1"))
    }

    @Test
    fun `deletePackingItem 带 token 删除`() = runBlocking {
        seedTrip("t1", updatedAt = 1_000)
        insertPacking("i1", "t1", updatedAt = 1_000)

        val preview = ops.deletePackingItem(DeletePackingItemParams("t1", "i1", 1_000, null))
        val applied = ops.deletePackingItem(
            DeletePackingItemParams("t1", "i1", 1_000, preview.confirmationToken),
        )

        assertEquals("APPLIED", applied.status)
        assertEquals(1, applied.removedItems)
        assertNull(db.packingDao().getById("i1"))
        assertEquals(1_000L, db.tripDao().getById("t1")?.updatedAt)
    }

    @Test
    fun `deletePackingItem 错误 token 不执行`() = runBlocking {
        seedTrip("t1", updatedAt = 1_000)
        insertPacking("i1", "t1", updatedAt = 1_000)

        val result = ops.deletePackingItem(DeletePackingItemParams("t1", "i1", 1_000, "bad"))

        assertEquals("CONFLICT", result.status)
        assertNotNull(db.packingDao().getById("i1"))
    }

    @Test
    fun `deletePackingItem 版本过期返回 CONFLICT`() = runBlocking {
        seedTrip("t1", updatedAt = 1_000)
        insertPacking("i1", "t1", updatedAt = 1_000)

        val result = ops.deletePackingItem(DeletePackingItemParams("t1", "i1", 999, null))

        assertEquals("CONFLICT", result.status)
        assertEquals(1_000L, result.currentUpdatedAt)
        assertNotNull(db.packingDao().getById("i1"))
    }

    @Test
    fun `deletePackingItem 重复删除返回 ElementNotFound`() = runBlocking {
        seedTrip("t1", updatedAt = 1_000)
        insertPacking("i1", "t1", updatedAt = 1_000)
        val preview = ops.deletePackingItem(DeletePackingItemParams("t1", "i1", 1_000, null))
        ops.deletePackingItem(DeletePackingItemParams("t1", "i1", 1_000, preview.confirmationToken))

        assertFailure(AppFunctionErrorCode.ELEMENT_NOT_FOUND) {
            ops.deletePackingItem(DeletePackingItemParams("t1", "i1", 1_000, null))
        }
    }

    // ---------- 辅助 ----------

    private fun newOps(
        confirmationStore: ConfirmationStore,
        trips: TripRepository = tripRepository,
    ) = DeleteAppOperations(
        placeRepository = placeRepository,
        listRepository = listRepository,
        tripRepository = trips,
        categoryRepository = categoryRepository,
        packingRepository = packingRepository,
        confirmationStore = confirmationStore,
    )

    private suspend fun seedPlace(
        id: String,
        name: String = "点位-$id",
        categoryId: String = "other",
        updatedAt: Long = 1_000,
    ) {
        db.placeDao().insert(
            PlaceEntity(
                id = id,
                name = name,
                address = null,
                lat = 30.25,
                lng = 120.14,
                categoryId = categoryId,
                iconKey = null,
                color = null,
                note = null,
                source = PlaceEntity.SOURCE_MANUAL,
                poiUid = null,
                createdAt = 1_000,
                updatedAt = updatedAt,
            ),
        )
    }

    private suspend fun seedList(id: String, name: String = "清单-$id", updatedAt: Long = 1_000) {
        db.listDao().insert(
            ListEntity(
                id = id,
                name = name,
                color = null,
                sortIndex = 0,
                createdAt = 1_000,
                updatedAt = updatedAt,
            ),
        )
    }

    private suspend fun seedTrip(id: String, name: String = "行程-$id", updatedAt: Long = 1_000) {
        db.tripDao().insert(TripEntity(id, name, null, null, 1_000, updatedAt))
    }

    private suspend fun seedCategory(id: String, name: String = "分类-$id", updatedAt: Long = 1_000) {
        db.categoryDao().insert(
            CategoryEntity(
                id = id,
                name = name,
                iconKey = "other_point",
                color = "#123456",
                sortIndex = 0,
                isBuiltin = false,
                fieldSchema = "[]",
                createdAt = 1_000,
                updatedAt = updatedAt,
            ),
        )
    }

    private suspend fun addMember(tripId: String, placeId: String, addedAt: Long = 1_000) {
        db.tripPlaceDao().insertIgnore(TripPlaceEntity(tripId, placeId, addedAt))
    }

    private suspend fun addRelation(placeId: String, listId: String, addedAt: Long = 1_000) {
        db.placeListDao().insertIgnore(PlaceListEntity(placeId, listId, addedAt))
    }

    private suspend fun insertSchedule(
        id: String,
        tripId: String,
        placeId: String,
        planDate: String = "2026-12-05",
        startMin: Int = 600,
        endMin: Int = 660,
        updatedAt: Long = 1_000,
    ) {
        db.scheduleDao().insert(
            ScheduleEntity(
                id = id,
                tripId = tripId,
                placeId = placeId,
                planDate = planDate,
                startMin = startMin,
                endMin = endMin,
                createdAt = 1_000,
                updatedAt = updatedAt,
            ),
        )
    }

    private suspend fun insertPacking(id: String, tripId: String, updatedAt: Long = 1_000) {
        db.packingDao().insert(
            PackingItemEntity(
                id = id,
                tripId = tripId,
                name = "物品-$id",
                isDone = false,
                sortOrder = 0,
                createdAt = 1_000,
                updatedAt = updatedAt,
            ),
        )
    }

    private fun assertFailure(expected: AppFunctionErrorCode, block: suspend () -> Unit) {
        try {
            runBlocking { block() }
            fail("应当抛出 AppFunctionFailure($expected)")
        } catch (failure: AppFunctionFailure) {
            assertEquals(expected, failure.code)
        }
    }
}
