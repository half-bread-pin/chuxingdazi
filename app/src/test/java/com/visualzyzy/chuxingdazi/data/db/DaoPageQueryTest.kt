package com.visualzyzy.chuxingdazi.data.db

import com.visualzyzy.chuxingdazi.data.db.dao.CategoryDao
import com.visualzyzy.chuxingdazi.data.db.dao.ListDao
import com.visualzyzy.chuxingdazi.data.db.dao.PackingDao
import com.visualzyzy.chuxingdazi.data.db.dao.PlaceDao
import com.visualzyzy.chuxingdazi.data.db.dao.PlaceListDao
import com.visualzyzy.chuxingdazi.data.db.dao.ScheduleDao
import com.visualzyzy.chuxingdazi.data.db.dao.TripDao
import com.visualzyzy.chuxingdazi.data.db.dao.TripPlaceDao
import com.visualzyzy.chuxingdazi.data.db.entity.CategoryEntity
import com.visualzyzy.chuxingdazi.data.db.entity.ListEntity
import com.visualzyzy.chuxingdazi.data.db.entity.PackingItemEntity
import com.visualzyzy.chuxingdazi.data.db.entity.PlaceListEntity
import com.visualzyzy.chuxingdazi.data.db.entity.TripEntity
import com.visualzyzy.chuxingdazi.data.db.entity.TripPlaceEntity
import com.visualzyzy.chuxingdazi.data.repo.BuiltinCategories
import com.visualzyzy.chuxingdazi.data.repo.BuiltinIds
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

/**
 * 分页/计数 SQL 与显示序一致性：
 * - 行程分页四项计数（含无关联行的 0 计数）与 `created_at ASC, id ASC` 分页；
 * - 分类点位数（含 0 计数）与内置/自定义排序；
 * - 清单点位数（含 0 计数）与 `getAll` / `observeAll` / `pageWithCounts` 同序。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class DaoPageQueryTest {

    private lateinit var db: ChuxingdaziDatabase
    private lateinit var tripDao: TripDao
    private lateinit var tripPlaceDao: TripPlaceDao
    private lateinit var scheduleDao: ScheduleDao
    private lateinit var packingDao: PackingDao
    private lateinit var placeDao: PlaceDao
    private lateinit var placeListDao: PlaceListDao
    private lateinit var categoryDao: CategoryDao
    private lateinit var listDao: ListDao

    @Before
    fun setUp() {
        db = TestDb.create()
        tripDao = db.tripDao()
        tripPlaceDao = db.tripPlaceDao()
        scheduleDao = db.scheduleDao()
        packingDao = db.packingDao()
        placeDao = db.placeDao()
        placeListDao = db.placeListDao()
        categoryDao = db.categoryDao()
        listDao = db.listDao()
    }

    @After
    fun tearDown() {
        TestDb.closeDb(db)
    }

    private fun trip(id: String, name: String, createdAt: Long): TripEntity =
        TripEntity(id, name, null, null, createdAt, createdAt)

    private fun packing(id: String, tripId: String, isDone: Boolean, sortOrder: Int = 0): PackingItemEntity =
        PackingItemEntity(id, tripId, "物资$id", isDone, sortOrder, 1_000L, 1_000L)

    @Test
    fun `行程分页计数含零值且按创建时间与id分页`() = runTest {
        placeDao.insert(TestDb.place("p1", "点位1"))
        placeDao.insert(TestDb.place("p2", "点位2"))
        placeDao.insert(TestDb.place("p3", "点位3"))

        // 创建时间：t_c 与 t_a 相同，按 id 兜底 t_a 在前；t_b 最晚。
        tripDao.insert(trip("t_b", "晚建", 200))
        tripDao.insert(trip("t_c", "同刻C", 100))
        tripDao.insert(trip("t_a", "同刻A", 100))

        tripPlaceDao.insertIgnore(TripPlaceEntity("t_a", "p1", 1))
        tripPlaceDao.insertIgnore(TripPlaceEntity("t_a", "p2", 2))
        scheduleDao.insert(TestDb.schedule("s1", "t_a", "p1", "2026-10-31", 570, 600))
        packingDao.insert(packing("pi1", "t_a", isDone = true, sortOrder = 0))
        packingDao.insert(packing("pi2", "t_a", isDone = false, sortOrder = 1))

        tripPlaceDao.insertIgnore(TripPlaceEntity("t_c", "p3", 1))
        scheduleDao.insert(TestDb.schedule("s2", "t_c", "p3", "2026-10-31", 600, 630))
        packingDao.insert(packing("pi3", "t_c", isDone = true))

        val all = tripDao.pageWithCounts(10, 0)
        assertEquals(listOf("t_a", "t_c", "t_b"), all.map { it.trip.id })

        val a = all[0]
        assertEquals(2, a.placeCount)
        assertEquals(1, a.scheduleCount)
        assertEquals(2, a.packingTotal)
        assertEquals(1, a.packingDone)

        val c = all[1]
        assertEquals(1, c.placeCount)
        assertEquals(1, c.scheduleCount)
        assertEquals(1, c.packingTotal)
        assertEquals(1, c.packingDone)

        val b = all[2]
        assertEquals("无关联行的行程计数必须为 0", 0, b.placeCount)
        assertEquals(0, b.scheduleCount)
        assertEquals(0, b.packingTotal)
        assertEquals(0, b.packingDone)

        assertEquals(listOf("t_a", "t_c"), tripDao.pageWithCounts(2, 0).map { it.trip.id })
        assertEquals(listOf("t_b"), tripDao.pageWithCounts(2, 2).map { it.trip.id })
        assertEquals(emptyList<String>(), tripDao.pageWithCounts(2, 4).map { it.trip.id })
    }

    @Test
    fun `分类计数含零值且保持内置在前自定义按创建时间排序`() = runTest {
        categoryDao.insert(
            CategoryEntity(
                id = "cat_b",
                name = "自定义B",
                iconKey = "other_point",
                color = "#111111",
                sortIndex = 0,
                isBuiltin = false,
                createdAt = 1_000,
                updatedAt = 1_000,
            ),
        )
        categoryDao.insert(
            CategoryEntity(
                id = "cat_a",
                name = "自定义A",
                iconKey = "other_point",
                color = "#222222",
                sortIndex = 0,
                isBuiltin = false,
                createdAt = 2_000,
                updatedAt = 2_000,
            ),
        )
        placeDao.insert(TestDb.place("p1", "点位1", categoryId = "cat_b"))
        placeDao.insert(TestDb.place("p2", "点位2", categoryId = "cat_b"))
        placeDao.insert(TestDb.place("p3", "点位3", categoryId = BuiltinIds.OTHER))

        val rows = categoryDao.allWithPlaceCount()
        val expectedOrder = BuiltinCategories.specs.map { it.first } + listOf("cat_b", "cat_a")
        assertEquals(expectedOrder, rows.map { it.category.id })
        assertEquals(expectedOrder, categoryDao.getAll().map { it.id })

        val countById = rows.associate { it.category.id to it.placeCount }
        assertEquals(2, countById["cat_b"])
        assertEquals(1, countById[BuiltinIds.OTHER])
        assertEquals(0, countById["cat_a"])
        assertEquals(0, countById[BuiltinIds.SIGHT])
    }

    @Test
    fun `清单分页计数含零值且与getAll和observeAll同序`() = runTest {
        placeDao.insert(TestDb.place("p1", "点位1"))
        placeDao.insert(TestDb.place("p2", "点位2"))
        placeDao.insert(TestDb.place("p3", "点位3"))

        // sort_index 升序优先；同序号按 created_at 倒序；完全相同按 id 升序兜底。
        listDao.insert(ListEntity("l_c", "后建", null, 0, 200, 200))
        listDao.insert(ListEntity("l_b", "同刻B", null, 0, 100, 100))
        listDao.insert(ListEntity("l_a", "同刻A", null, 0, 100, 100))
        listDao.insert(ListEntity("l_d", "最靠前", null, -1, 50, 50))

        placeListDao.insertIgnore(PlaceListEntity("p1", "l_c", 1))
        placeListDao.insertIgnore(PlaceListEntity("p2", "l_c", 2))
        placeListDao.insertIgnore(PlaceListEntity("p3", "l_a", 1))

        val expectedOrder = listOf("l_d", "l_c", "l_a", "l_b")
        assertEquals(expectedOrder, listDao.getAll().map { it.id })
        assertEquals(expectedOrder, listDao.observeAll().first().map { it.id })

        val page = listDao.pageWithCounts(10, 0)
        assertEquals(expectedOrder, page.map { it.list.id })
        val countById = page.associate { it.list.id to it.placeCount }
        assertEquals(0, countById["l_d"])
        assertEquals(2, countById["l_c"])
        assertEquals(1, countById["l_a"])
        assertEquals(0, countById["l_b"])

        assertEquals(listOf("l_d", "l_c"), listDao.pageWithCounts(2, 0).map { it.list.id })
        assertEquals(listOf("l_a", "l_b"), listDao.pageWithCounts(2, 2).map { it.list.id })
        assertEquals(emptyList<String>(), listDao.pageWithCounts(2, 4).map { it.list.id })
    }

    @Test
    fun `tripPlace insertIgnore 重复加入静默跳过`() = runTest {
        placeDao.insert(TestDb.place("p1", "点位1"))
        tripDao.insert(trip("t1", "行程", 100))

        tripPlaceDao.insertIgnore(TripPlaceEntity("t1", "p1", 1))
        tripPlaceDao.insertIgnore(TripPlaceEntity("t1", "p1", 2))

        assertEquals(1, tripPlaceDao.countInTrip("t1"))
        assertEquals(1L, tripPlaceDao.membersForTrip("t1").single().addedAt)
    }
}
