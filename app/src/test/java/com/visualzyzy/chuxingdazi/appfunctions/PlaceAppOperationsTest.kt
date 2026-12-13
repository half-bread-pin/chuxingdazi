package com.visualzyzy.chuxingdazi.appfunctions

import android.content.Context
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import com.visualzyzy.chuxingdazi.data.appfunctions.common.AppFunctionErrorCode
import com.visualzyzy.chuxingdazi.data.appfunctions.common.AppFunctionFailure
import com.visualzyzy.chuxingdazi.data.appfunctions.common.InstallIdentity
import com.visualzyzy.chuxingdazi.data.appfunctions.common.RequestLedger
import com.visualzyzy.chuxingdazi.data.appfunctions.domain.PlaceAppOperations
import com.visualzyzy.chuxingdazi.data.appfunctions.domain.PlaceRegionRefresher
import com.visualzyzy.chuxingdazi.data.appfunctions.domain.PlaceSuggestionGateway
import com.visualzyzy.chuxingdazi.data.appfunctions.domain.ReverseGeocodeGateway
import com.visualzyzy.chuxingdazi.data.appfunctions.domain.SuggestionSearchHandle
import com.visualzyzy.chuxingdazi.data.appfunctions.model.AddPlaceParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.GetPlaceDetailsParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.GetPlacesParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.ReverseGeocodeParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.SearchPlacesParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.SetFieldText
import com.visualzyzy.chuxingdazi.data.appfunctions.model.UpdatePlaceParams
import com.visualzyzy.chuxingdazi.data.db.ChuxingdaziDatabase
import com.visualzyzy.chuxingdazi.data.db.TestDb
import com.visualzyzy.chuxingdazi.data.db.entity.CategoryEntity
import com.visualzyzy.chuxingdazi.data.db.entity.PlaceEntity
import com.visualzyzy.chuxingdazi.data.db.entity.PlaceListEntity
import com.visualzyzy.chuxingdazi.data.repo.CategoryRepository
import com.visualzyzy.chuxingdazi.data.repo.CategoryRepositoryImpl
import com.visualzyzy.chuxingdazi.data.repo.ListRepository
import com.visualzyzy.chuxingdazi.data.repo.ListRepositoryImpl
import com.visualzyzy.chuxingdazi.data.repo.PlaceRepository
import com.visualzyzy.chuxingdazi.data.repo.PlaceRepositoryImpl
import com.visualzyzy.chuxingdazi.data.repo.TripRepository
import com.visualzyzy.chuxingdazi.data.repo.TripRepositoryImpl
import com.visualzyzy.chuxingdazi.data.tencent.GeoCoderService
import com.visualzyzy.chuxingdazi.data.tencent.SuggestionItem
import java.io.File
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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
 * 点位与地理域应用服务：搜索、创建（账本 + 事务 + 提交后自愈）、分页、详情、版本化修改、
 * 逆地理。业务表用真实内存库；上游（联想/逆地理）用可替换网关，不触网。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class PlaceAppOperationsTest {

    private lateinit var context: Context
    private lateinit var db: ChuxingdaziDatabase
    private lateinit var placeRepository: PlaceRepository
    private lateinit var listRepository: ListRepository
    private lateinit var categoryRepository: CategoryRepository
    private lateinit var tripRepository: TripRepository
    private lateinit var ledger: RequestLedger
    private lateinit var regionRefresher: RecordingRegionRefresher
    private lateinit var suggestions: FakeSuggestionGateway
    private lateinit var geocoder: FakeReverseGeocodeGateway
    private lateinit var ops: PlaceAppOperations
    private lateinit var installFile: File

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
        categoryRepository = CategoryRepositoryImpl(db, db.categoryDao(), db.placeDao())
        tripRepository = TripRepositoryImpl(db, db.tripDao(), db.tripPlaceDao(), db.scheduleDao(), db.placeDao())
        installFile = File(context.cacheDir, "install-${System.nanoTime()}.json")
        ledger = RequestLedger(db, InstallIdentity.load(installFile))
        regionRefresher = RecordingRegionRefresher(db) {
            // markDirty 被调用时查询数据库：能读到已提交的点位，证明触发发生在提交之后。
            regionRefresher.observedPlaceCount = db.placeDao().countAll()
        }
        suggestions = FakeSuggestionGateway()
        geocoder = FakeReverseGeocodeGateway()
        ops = newOps(placeRepository)
    }

    @After
    fun tearDown() {
        if (installFile.exists()) installFile.delete()
        TestDb.closeDb(db)
    }

    private fun newOps(repository: PlaceRepository): PlaceAppOperations =
        PlaceAppOperations(
            placeRepository = repository,
            listRepository = listRepository,
            categoryRepository = categoryRepository,
            tripRepository = tripRepository,
            ledger = ledger,
            regionRefresher = regionRefresher,
            suggestionGateway = suggestions,
            reverseGeocodeGateway = geocoder,
        )

    // ---------------- searchPlaces ----------------

    @Test
    fun `searchPlaces 正常映射候选并按坐标可用性标记 selectable`() = runBlocking {
        suggestions.result = listOf(
            SuggestionItem(
                uid = "poi-1",
                name = "西湖",
                address = "杭州市西湖区",
                city = "杭州市",
                district = "西湖区",
                tag = "风景名胜",
                lat = 30.25,
                lng = 120.14,
            ),
            SuggestionItem(uid = null, name = "无坐标", address = null, city = null, district = null, tag = null, lat = null, lng = null),
            SuggestionItem(uid = "poi-3", name = "越界", address = null, city = null, district = null, tag = null, lat = 120.0, lng = 30.0),
        )

        val result = ops.searchPlaces(SearchPlacesParams(keyword = " 西湖 ", city = null, limit = null))

        assertEquals(3, result.total)
        assertFalse(result.truncated)
        assertTrue(result.items[0].selectable)
        assertEquals("poi-1", result.items[0].poiUid)
        assertFalse(result.items[1].selectable)
        assertNull(result.items[1].lat)
        assertFalse(result.items[2].selectable)
        assertNull(result.items[2].lat)
        assertEquals("全国", suggestions.lastCity)
        assertEquals("西湖", suggestions.lastKeyword)
    }

    @Test
    fun `searchPlaces 省略 limit 取 20 且超出时截断`() = runBlocking {
        suggestions.result = (1..25).map { index ->
            SuggestionItem("poi-$index", "地点$index", null, null, null, null, 30.0, 120.0)
        }

        val defaults = ops.searchPlaces(SearchPlacesParams("景点", null, null))
        assertEquals(20, defaults.items.size)
        assertEquals(25, defaults.total)
        assertTrue(defaults.truncated)
        assertEquals((1..20).map { "地点$it" }, defaults.items.map { it.name })

        val limited = ops.searchPlaces(SearchPlacesParams("景点", "杭州", 0))
        assertEquals(20, limited.items.size)
        assertEquals(25, limited.total)
        assertTrue(limited.truncated)

        val small = ops.searchPlaces(SearchPlacesParams("景点", "杭州", 3))
        assertEquals(3, small.items.size)
        assertEquals(25, small.total)
        assertTrue(small.truncated)
        assertEquals(listOf("地点1", "地点2", "地点3"), small.items.map { it.name })
    }

    @Test
    fun `searchPlaces 非法参数分别返回 InvalidArgument 与 LimitExceeded`() = runBlocking {
        assertFailure(AppFunctionErrorCode.INVALID_ARGUMENT) {
            ops.searchPlaces(SearchPlacesParams("   ", null, null))
        }
        assertFailure(AppFunctionErrorCode.INVALID_ARGUMENT) {
            ops.searchPlaces(SearchPlacesParams("西湖", null, -1))
        }
        assertFailure(AppFunctionErrorCode.LIMIT_EXCEEDED) {
            ops.searchPlaces(SearchPlacesParams("西湖", null, 21))
        }
    }

    @Test
    fun `searchPlaces 上游失败不当作空结果`() = runBlocking {
        suggestions.result = null

        assertFailure(AppFunctionErrorCode.INTERNAL) {
            ops.searchPlaces(SearchPlacesParams("西湖", null, null))
        }
    }

    @Test
    fun `searchPlaces 超时返回明确错误`() = runTest {
        suggestions.neverRespond = true

        assertFailure(AppFunctionErrorCode.INTERNAL) {
            ops.searchPlaces(SearchPlacesParams("西湖", null, null))
        }
    }

    @Test
    fun `searchPlaces 超时取消上游联想请求`() = runTest {
        suggestions.neverRespond = true

        assertFailure(AppFunctionErrorCode.INTERNAL) {
            ops.searchPlaces(SearchPlacesParams("西湖", null, null))
        }
        assertEquals(1, suggestions.cancelCount)
    }

    @Test
    fun `searchPlaces 丢弃无名称的上游候选保证候选名称非空`() = runBlocking {
        suggestions.result = listOf(
            SuggestionItem(null, "  ", null, null, null, null, 30.0, 120.0),
            SuggestionItem("poi-1", "西湖", null, null, null, null, 30.25, 120.14),
        )

        val result = ops.searchPlaces(SearchPlacesParams("西湖", null, null))

        assertEquals(listOf("西湖"), result.items.map { it.name })
        assertEquals(1, result.total)
    }

    @Test
    fun `searchPlaces 只读且重复调用不写库`() = runBlocking {
        suggestions.result = listOf(
            SuggestionItem("poi-1", "西湖", null, null, null, null, 30.25, 120.14),
        )

        val first = ops.searchPlaces(SearchPlacesParams("西湖", null, null))
        val second = ops.searchPlaces(SearchPlacesParams("西湖", null, null))

        assertEquals(first.items.map { it.name }, second.items.map { it.name })
        assertEquals(0, db.placeDao().countAll())
        assertEquals(0, db.placeListDao().countInList("sight"))
    }

    // ---------------- addPlace ----------------

    @Test
    fun `addPlace 正常落库并写清单关系与账本`() = runBlocking {
        seedList("l1", "想去")
        seedList("l2", "已去")

        val result = ops.addPlace(
            addParams(
                requestId = "req-1",
                name = "西湖",
                listIds = listOf("l2", "l1", "l2", " "),
            ),
        )

        assertFalse(result.nameTruncated)
        assertEquals(listOf("l1", "l2"), result.listIds)
        assertEquals("西湖", result.place.name)
        assertEquals("其他", result.place.categoryName)
        assertEquals(result.place.placeId, db.placeDao().getById(result.place.placeId)?.id)
        assertEquals(1, db.placeDao().countAll())
        assertTrue(db.placeListDao().countInList("l1") == 1)
        assertTrue(db.placeListDao().countInList("l2") == 1)
        assertEquals(1, db.appFunctionRequestLedgerDao().find("addPlace", "req-1")?.let { 1 } ?: 0)
    }

    @Test
    fun `addPlace 省略可选参数归入其他且不建清单关系`() = runBlocking {
        val result = ops.addPlace(
            addParams(requestId = "req-2", name = "灵隐寺", categoryId = null, listIds = null),
        )

        assertEquals("other", result.place.categoryId)
        assertEquals(emptyList<String>(), result.listIds)
        assertNull(result.place.address)
        assertEquals(0, db.placeListDao().countInList("sight"))
    }

    @Test
    fun `addPlace 拒绝空 requestId 空名称与非法坐标`() = runBlocking {
        assertFailure(AppFunctionErrorCode.INVALID_ARGUMENT) {
            ops.addPlace(addParams(requestId = "  ", name = "西湖"))
        }
        assertFailure(AppFunctionErrorCode.INVALID_ARGUMENT) {
            ops.addPlace(addParams(requestId = "r", name = "   "))
        }
        assertFailure(AppFunctionErrorCode.INVALID_ARGUMENT) {
            ops.addPlace(addParams(requestId = "r", name = "西湖", lat = null))
        }
        assertFailure(AppFunctionErrorCode.INVALID_ARGUMENT) {
            ops.addPlace(addParams(requestId = "r", name = "西湖", lng = null))
        }
        assertFailure(AppFunctionErrorCode.INVALID_ARGUMENT) {
            ops.addPlace(addParams(requestId = "r", name = "西湖", lat = 91.0))
        }
        assertFailure(AppFunctionErrorCode.INVALID_ARGUMENT) {
            ops.addPlace(addParams(requestId = "r", name = "西湖", lng = -181.0))
        }
        assertFailure(AppFunctionErrorCode.INVALID_ARGUMENT) {
            ops.addPlace(addParams(requestId = "r", name = "西湖", lat = Double.NaN))
        }
        assertEquals(0, db.placeDao().countAll())
    }

    @Test
    fun `addPlace 分类或清单不存在时整体失败`() = runBlocking {
        assertFailure(AppFunctionErrorCode.ELEMENT_NOT_FOUND) {
            ops.addPlace(addParams(requestId = "r1", name = "西湖", categoryId = "missing"))
        }
        assertFailure(AppFunctionErrorCode.ELEMENT_NOT_FOUND) {
            ops.addPlace(addParams(requestId = "r2", name = "西湖", listIds = listOf("missing")))
        }
        assertEquals(0, db.placeDao().countAll())
        assertEquals(0, db.placeListDao().countInList("missing"))
    }

    @Test
    fun `addPlace 同 requestId 同参重放只产生一条点位`() = runBlocking {
        val params = addParams(requestId = "req-replay", name = "西湖")

        val first = ops.addPlace(params)
        val second = ops.addPlace(params)

        assertEquals(first.place.placeId, second.place.placeId)
        assertEquals(first.place.updatedAt, second.place.updatedAt)
        assertEquals(1, db.placeDao().countAll())
        assertEquals(1, regionRefresher.markDirtyCalls)
        assertEquals(1, regionRefresher.kickCalls)
    }

    @Test
    fun `addPlace 同 requestId 异参按参数冲突拒绝`() = runBlocking {
        ops.addPlace(addParams(requestId = "req-conflict", name = "西湖"))

        assertFailure(AppFunctionErrorCode.INVALID_ARGUMENT) {
            ops.addPlace(addParams(requestId = "req-conflict", name = "灵隐寺"))
        }
        assertEquals(1, db.placeDao().countAll())
    }

    @Test
    fun `addPlace 5 米内同名被拒且不落库`() = runBlocking {
        db.placeDao().insert(place(id = "p0", name = "西湖", lat = 30.250000, lng = 120.140000))

        assertFailure(AppFunctionErrorCode.ELEMENT_ALREADY_EXISTS) {
            ops.addPlace(
                addParams(
                    requestId = "req-dup",
                    name = "西湖",
                    lat = 30.250020, // 约 2.2 米
                    lng = 120.140000,
                ),
            )
        }
        assertEquals(1, db.placeDao().countAll())
    }

    @Test
    fun `addPlace 事务失败时点位关系与账本一起回滚`() = runBlocking {
        seedList("l1", "想去")
        val failing = ThrowingPlaceRepository(placeRepository)
        val failingOps = newOps(failing)

        try {
            failingOps.addPlace(
                addParams(requestId = "req-rollback", name = "西湖", listIds = listOf("l1")),
            )
            fail("应抛出数据库异常")
        } catch (expected: RuntimeException) {
            assertEquals("boom", expected.message)
        }

        assertEquals(0, db.placeDao().countAll())
        assertEquals(0, db.placeListDao().countInList("l1"))
        assertNull(db.appFunctionRequestLedgerDao().find("addPlace", "req-rollback"))
        assertEquals(0, regionRefresher.markDirtyCalls)
    }

    @Test
    fun `addPlace 并发同 requestId 只落一条`() = runBlocking {
        val params = addParams(requestId = "req-concurrent", name = "西湖")

        val results = coroutineScope {
            listOf(
                async(Dispatchers.Default) { ops.addPlace(params) },
                async(Dispatchers.Default) { ops.addPlace(params) },
            ).awaitAll()
        }

        assertEquals(1, db.placeDao().countAll())
        assertEquals(1, results.map { it.place.placeId }.distinct().size)
        assertEquals(1, regionRefresher.markDirtyCalls)
    }

    @Test
    fun `addPlace 名称超过 40 汉字宽截断并回传标记`() = runBlocking {
        val longName = "测".repeat(45)

        val result = ops.addPlace(addParams(requestId = "req-long", name = longName))

        assertTrue(result.nameTruncated)
        assertEquals(40f, com.visualzyzy.chuxingdazi.data.common.NameWidth.widthOf(result.place.name))
        assertEquals(result.place.name, db.placeDao().getById(result.place.placeId)?.name)
    }

    @Test
    fun `addPlace 备注地址 poiUid 超长返回参数非法且不落库`() = runBlocking {
        assertFailure(AppFunctionErrorCode.INVALID_ARGUMENT) {
            ops.addPlace(addParams(requestId = "r-note", name = "西湖").copy(note = "注".repeat(501)))
        }
        assertFailure(AppFunctionErrorCode.INVALID_ARGUMENT) {
            ops.addPlace(addParams(requestId = "r-address", name = "西湖", address = "址".repeat(201)))
        }
        assertFailure(AppFunctionErrorCode.INVALID_ARGUMENT) {
            ops.addPlace(addParams(requestId = "r-uid", name = "西湖").copy(poiUid = "u".repeat(129)))
        }
        assertEquals("超长入参不落库", 0, db.placeDao().countAll())
    }

    @Test
    fun `addPlace 备注地址 poiUid 恰好到上限时原样保存`() = runBlocking {
        val result = ops.addPlace(
            addParams(requestId = "r-limit", name = "西湖", address = "址".repeat(200))
                .copy(poiUid = "u".repeat(128), note = "注".repeat(500)),
        )

        val row = db.placeDao().getById(result.place.placeId)!!
        assertEquals("址".repeat(200), row.address)
        assertEquals("u".repeat(128), row.poiUid)
        assertEquals("注".repeat(500), row.note)
    }

    @Test
    fun `updatePlace 备注超长返回参数非法且不写入`() = runBlocking {
        db.placeDao().insert(place("p1", "西湖", note = "原备注", updatedAt = 100L))

        assertFailure(AppFunctionErrorCode.INVALID_ARGUMENT) {
            ops.updatePlace(
                UpdatePlaceParams(
                    "p1", 100L, name = null, note = SetFieldText("注".repeat(501)),
                    categoryId = null, visited = null,
                ),
            )
        }

        val row = db.placeDao().getById("p1")!!
        assertEquals("原备注", row.note)
        assertEquals(100L, row.updatedAt)
    }

    @Test
    fun `addPlace 区域自愈在提交后才被调用`() = runBlocking {
        ops.addPlace(addParams(requestId = "req-heal", name = "西湖"))

        assertEquals(1, regionRefresher.markDirtyCalls)
        assertEquals(1, regionRefresher.kickCalls)
        // 假实现在 markDirty 内查询数据库，能读到已提交点位。
        assertEquals(1, regionRefresher.observedPlaceCount)
    }

    // ---------------- getPlaces ----------------

    @Test
    fun `getPlaces 按创建时间倒序与 id 升序稳定排序并填分类名`() = runBlocking {
        db.placeDao().insert(place("p1", "甲", createdAt = 100L))
        db.placeDao().insert(place("p2", "乙", createdAt = 300L))
        db.placeDao().insert(place("p3", "丙", createdAt = 300L))

        val page = ops.getPlaces(GetPlacesParams(null, null, null, null, null, null))

        assertEquals(listOf("p2", "p3", "p1"), page.items.map { it.placeId })
        assertTrue(page.items.all { it.categoryName == "其他" })
        assertEquals(3, page.total)
        assertFalse(page.hasMore)
    }

    @Test
    fun `getPlaces 分类行缺失时回退未知分类而不是内部 id`() = runBlocking {
        db.placeDao().insert(place("p1", "孤儿点位", categoryId = "other"))
        // 模拟分类行已不存在（如脏数据）：只让分类读取返回空表，点位行本身仍带原 id。
        categoryRepository = object : CategoryRepository by CategoryRepositoryImpl(
            db,
            db.categoryDao(),
            db.placeDao(),
        ) {
            override suspend fun getAll(): List<com.visualzyzy.chuxingdazi.data.db.entity.CategoryEntity> = emptyList()
        }
        ops = newOps(placeRepository)

        val page = ops.getPlaces(GetPlacesParams(null, null, null, null, null, null))

        assertEquals("未知分类", page.items.single().categoryName)
    }

    @Test
    fun `getPlaceDetails 分类行缺失时回退未知分类而不是内部 id`() = runBlocking {
        db.placeDao().insert(place("p1", "孤儿点位", categoryId = "other"))
        categoryRepository = object : CategoryRepository by CategoryRepositoryImpl(
            db,
            db.categoryDao(),
            db.placeDao(),
        ) {
            override suspend fun getById(id: String): CategoryEntity? = null
        }
        ops = newOps(placeRepository)

        val details = ops.getPlaceDetails(GetPlaceDetailsParams("p1", null))

        assertEquals("未知分类", details.place.categoryName)
    }

    @Test
    fun `getPlaces 多条件取交集`() = runBlocking {
        seedList("l1", "想去")
        db.placeDao().insert(place("p1", "西湖公园", categoryId = "sight", visited = true))
        db.placeDao().insert(place("p2", "西湖饭店", categoryId = "food", visited = false))
        db.placeDao().insert(place("p3", "灵隐寺", categoryId = "sight", visited = false))
        db.placeListDao().insertIgnore(PlaceListEntity("p1", "l1", 0L))
        db.placeListDao().insertIgnore(PlaceListEntity("p2", "l1", 0L))

        val result = ops.getPlaces(
            GetPlacesParams(nameKeyword = "西湖", listId = "l1", categoryId = "sight", visited = true, offset = null, limit = null),
        )

        assertEquals(listOf("p1"), result.items.map { it.placeId })
        assertEquals(1, result.total)
    }

    @Test
    fun `getPlaces 分页边界与非法参数`() = runBlocking {
        repeat(3) { index ->
            db.placeDao().insert(place("p$index", "地点$index", createdAt = index.toLong()))
        }

        val defaults = ops.getPlaces(GetPlacesParams(null, null, null, null, null, null))
        assertEquals(50, defaults.limit)
        assertEquals(0, defaults.offset)

        val zero = ops.getPlaces(GetPlacesParams(null, null, null, null, 0, 0))
        assertEquals(50, zero.limit)

        val first = ops.getPlaces(GetPlacesParams(null, null, null, null, 0, 2))
        val second = ops.getPlaces(GetPlacesParams(null, null, null, null, 2, 2))
        assertEquals(3, first.total)
        assertTrue(first.hasMore)
        assertFalse(second.hasMore)
        assertEquals(3, (first.items + second.items).map { it.placeId }.distinct().size)

        // 越界 offset：空页、真实总数、没有下一页。
        val beyond = ops.getPlaces(GetPlacesParams(null, null, null, null, 99, 2))
        assertTrue(beyond.items.isEmpty())
        assertEquals(3, beyond.total)
        assertEquals(99, beyond.offset)
        assertFalse(beyond.hasMore)

        // limit 大于总数：一页取完，hasMore=false。
        val oversized = ops.getPlaces(GetPlacesParams(null, null, null, null, 0, 200))
        assertEquals(3, oversized.items.size)
        assertEquals(3, oversized.total)
        assertFalse(oversized.hasMore)

        assertFailure(AppFunctionErrorCode.INVALID_ARGUMENT) {
            ops.getPlaces(GetPlacesParams(null, null, null, null, -1, null))
        }
        assertFailure(AppFunctionErrorCode.INVALID_ARGUMENT) {
            ops.getPlaces(GetPlacesParams(null, null, null, null, null, -1))
        }
        assertFailure(AppFunctionErrorCode.LIMIT_EXCEEDED) {
            ops.getPlaces(GetPlacesParams(null, null, null, null, null, 201))
        }
    }

    @Test
    fun `getPlaces 给出的清单或分类不存在时报错`() = runBlocking {
        assertFailure(AppFunctionErrorCode.ELEMENT_NOT_FOUND) {
            ops.getPlaces(GetPlacesParams(null, "missing", null, null, null, null))
        }
        assertFailure(AppFunctionErrorCode.ELEMENT_NOT_FOUND) {
            ops.getPlaces(GetPlacesParams(null, null, "missing", null, null, null))
        }
    }

    @Test
    fun `getPlaces 重复调用结果稳定`() = runBlocking {
        db.placeDao().insert(place("p1", "西湖", createdAt = 10L))

        val first = ops.getPlaces(GetPlacesParams(null, null, null, null, null, null))
        val second = ops.getPlaces(GetPlacesParams(null, null, null, null, null, null))

        assertEquals(first.items, second.items)
    }

    @Test
    fun `getPlaces 关键词中的百分号与下划线按字面字符匹配`() = runBlocking {
        db.placeDao().insert(place("p1", "100%湖"))
        db.placeDao().insert(place("p2", "100元湖"))
        db.placeDao().insert(place("p3", "A_B"))
        db.placeDao().insert(place("p4", "AXB"))

        // `%` 不是通配符：只命中名称里真的含 `%` 的那一行。
        val percent = ops.getPlaces(GetPlacesParams(nameKeyword = "100%", null, null, null, null, null))
        assertEquals(listOf("p1"), percent.items.map { it.placeId })
        assertEquals(1, percent.total)

        // `_` 不是单字符通配符：AXB 不该被 A_B 命中。
        val underscore = ops.getPlaces(GetPlacesParams(nameKeyword = "A_B", null, null, null, null, null))
        assertEquals(listOf("p3"), underscore.items.map { it.placeId })

        // 只给一个通配符字符时同样按字面匹配。
        val barePercent = ops.getPlaces(GetPlacesParams(nameKeyword = "%", null, null, null, null, null))
        assertEquals(listOf("p1"), barePercent.items.map { it.placeId })
        val bareUnderscore = ops.getPlaces(GetPlacesParams(nameKeyword = "_", null, null, null, null, null))
        assertEquals(listOf("p3"), bareUnderscore.items.map { it.placeId })
    }

    @Test
    fun `getPlaces 关键词大小写折叠由 SQLite LIKE 决定`() = runBlocking {
        db.placeDao().insert(place("p1", "West Lake"))
        db.placeDao().insert(place("p2", "西湖"))

        val asciiFolded = ops.getPlaces(GetPlacesParams(nameKeyword = "west lake", null, null, null, null, null))
        assertEquals(listOf("p1"), asciiFolded.items.map { it.placeId })

        // 中文没有大小写概念，等值匹配与旧实现一致。
        val chinese = ops.getPlaces(GetPlacesParams(nameKeyword = "西湖", null, null, null, null, null))
        assertEquals(listOf("p2"), chinese.items.map { it.placeId })
    }

    @Test
    fun `getPlaces 关键词按绑定参数处理而不是拼接 SQL`() = runBlocking {
        val payload = "'; DROP TABLE place; --"
        db.placeDao().insert(place("p1", "前缀$payload 后缀"))
        db.placeDao().insert(place("p2", "无关点位"))

        // 命中含该字面文本的点位；注入片段只作为普通关键词。
        val matched = ops.getPlaces(GetPlacesParams(nameKeyword = payload, null, null, null, null, null))
        assertEquals(listOf("p1"), matched.items.map { it.placeId })

        // 无匹配时也只返回空页，表与数据都还在。
        val unmatched = ops.getPlaces(
            GetPlacesParams(nameKeyword = "x$payload", null, null, null, null, null),
        )
        assertTrue(unmatched.items.isEmpty())
        assertEquals(0, unmatched.total)
        assertEquals(2, db.placeDao().countAll())
    }

    // ---------------- getPlaceDetails ----------------

    @Test
    fun `getPlaceDetails 返回备注清单字段与安排`() = runBlocking {
        seedList("l1", "想去")
        db.placeDao().insert(
            place(
                id = "p1",
                name = "西湖",
                categoryId = "transit",
                note = "记得早去",
                fieldValues = """{"trip_no":"G20"}""",
                customSchema = """[{"key":"p_ab12cd34","label":"自定","type":"TEXT"}]""",
            ),
        )
        db.placeListDao().insertIgnore(PlaceListEntity("p1", "l1", 0L))
        db.tripDao().insert(TestDb.trip("t1", "周末"))
        val today = LocalDate.now().toString()
        // 跨天到明天 09:00，保证在 UPCOMING 口径下仍在进行/未来。
        db.scheduleDao().insert(TestDb.schedule("s1", "t1", "p1", today, 9 * 60, 9 * 60 + 2880))

        val details = ops.getPlaceDetails(GetPlaceDetailsParams("p1", null))

        assertEquals("记得早去", details.note)
        assertEquals(listOf("l1"), details.lists.map { it.listId })
        assertEquals(listOf("trip_no", "p_ab12cd34"), details.fields.map { it.key })
        assertEquals("G20", details.fields.first().valueText)
        assertEquals("TEXT", details.fields.first().type)
        assertEquals(1, details.schedulesTotal)
        assertEquals("周末", details.schedules.single().tripName)
        assertEquals(LocalDate.parse(today).atStartOfDay().plusHours(9), details.schedules.single().startAt)
    }

    @Test
    fun `getPlaceDetails UPCOMING 排除已结束安排并保留进行中`() = runBlocking {
        db.placeDao().insert(place("p1", "西湖"))
        db.tripDao().insert(TestDb.trip("t1", "行程"))
        val today = LocalDate.now()
        // 结束时间 >= 现在（进行中/未来）
        db.scheduleDao().insert(
            TestDb.schedule("s-now", "t1", "p1", today.minusDays(1).toString(), 0, 48 * 60),
        )
        db.scheduleDao().insert(
            TestDb.schedule("s-future", "t1", "p1", today.plusDays(1).toString(), 9 * 60, 10 * 60),
        )
        db.scheduleDao().insert(
            TestDb.schedule("s-past", "t1", "p1", today.minusDays(40).toString(), 9 * 60, 10 * 60),
        )

        val upcoming = ops.getPlaceDetails(GetPlaceDetailsParams("p1", "UPCOMING"))
        assertEquals(setOf("s-now", "s-future"), upcoming.schedules.map { it.scheduleId }.toSet())
        assertEquals(2, upcoming.schedulesTotal)

        val all = ops.getPlaceDetails(GetPlaceDetailsParams("p1", "ALL"))
        assertEquals(3, all.schedules.size)
        assertEquals(listOf("s-past", "s-now", "s-future"), all.schedules.map { it.scheduleId })
    }

    @Test
    fun `getPlaceDetails 非法 scheduleScope 与非空 id 校验`() = runBlocking {
        db.placeDao().insert(place("p1", "西湖"))

        assertFailure(AppFunctionErrorCode.INVALID_ARGUMENT) {
            ops.getPlaceDetails(GetPlaceDetailsParams("p1", "SOMETIME"))
        }
        assertFailure(AppFunctionErrorCode.INVALID_ARGUMENT) {
            ops.getPlaceDetails(GetPlaceDetailsParams("  ", null))
        }
        assertFailure(AppFunctionErrorCode.ELEMENT_NOT_FOUND) {
            ops.getPlaceDetails(GetPlaceDetailsParams("missing", null))
        }
    }

    @Test
    fun `getPlaceDetails 安排超过 200 段时截断并回传总数`() = runBlocking {
        db.placeDao().insert(place("p1", "西湖"))
        db.tripDao().insert(TestDb.trip("t1", "行程"))
        val day = LocalDate.now().plusDays(2).toString()
        repeat(201) { index ->
            db.scheduleDao().insert(
                TestDb.schedule("s$index", "t1", "p1", day, index % 1400, index % 1400 + 30),
            )
        }

        val details = ops.getPlaceDetails(GetPlaceDetailsParams("p1", "ALL"))

        assertEquals(200, details.schedules.size)
        assertEquals(201, details.schedulesTotal)
        assertTrue(details.schedulesTruncated)
    }

    @Test
    fun `getPlaceDetails 重复调用结果一致`() = runBlocking {
        db.placeDao().insert(place("p1", "西湖"))

        val first = ops.getPlaceDetails(GetPlaceDetailsParams("p1", null))
        val second = ops.getPlaceDetails(GetPlaceDetailsParams("p1", null))

        assertEquals(first, second)
    }

    // ---------------- updatePlace ----------------

    @Test
    fun `updatePlace 分别修改四个字段并推进版本`() = runBlocking {
        val seeded = place("p1", "旧名", note = "旧备注", updatedAt = 100L)
        db.placeDao().insert(seeded)

        val result = ops.updatePlace(
            UpdatePlaceParams(
                placeId = "p1",
                expectedUpdatedAt = 100L,
                name = "新名",
                note = SetFieldText("新备注"),
                categoryId = "food",
                visited = true,
            ),
        )

        assertEquals("APPLIED", result.status)
        assertEquals("新名", result.place.place.name)
        assertEquals("新备注", result.place.note)
        assertEquals("food", result.place.place.categoryId)
        assertTrue(result.place.place.visited)
        assertTrue(result.currentUpdatedAt > 100L)
        val stored = db.placeDao().getById("p1")!!
        assertEquals(result.currentUpdatedAt, stored.updatedAt)
        assertTrue((stored.visitedAt ?: 0L) > 0L)
    }

    @Test
    fun `updatePlace 备注传 null 清空与省略不改结果不同`() = runBlocking {
        db.placeDao().insert(place("p1", "西湖", note = "原备注", updatedAt = 100L))

        val cleared = ops.updatePlace(
            UpdatePlaceParams("p1", 100L, name = null, note = SetFieldText(null), categoryId = null, visited = null),
        )
        assertNull(cleared.place.note)
        assertNull(db.placeDao().getById("p1")?.note)

        val rewritten = ops.updatePlace(
            UpdatePlaceParams("p1", cleared.currentUpdatedAt, name = null, note = SetFieldText("新备注"), categoryId = null, visited = null),
        )
        assertEquals("新备注", rewritten.place.note)

        // 省略 note（外层 null）只改回同名，备注保持不动。
        val omitted = ops.updatePlace(
            UpdatePlaceParams("p1", rewritten.currentUpdatedAt, name = "西湖", note = null, categoryId = null, visited = null),
        )
        assertEquals("新备注", omitted.place.note)
        assertEquals("新备注", db.placeDao().getById("p1")?.note)
        assertEquals(rewritten.currentUpdatedAt, omitted.currentUpdatedAt)
    }

    @Test
    fun `updatePlace 取消到访清空到访时间`() = runBlocking {
        db.placeDao().insert(
            place("p1", "西湖", visited = true, updatedAt = 100L).copy(visitedAt = 500L),
        )

        val result = ops.updatePlace(
            UpdatePlaceParams("p1", 100L, name = null, note = null, categoryId = null, visited = false),
        )

        assertFalse(result.place.place.visited)
        assertNull(db.placeDao().getById("p1")?.visitedAt)
    }

    @Test
    fun `updatePlace 一个可改字段都没给时拒绝`() = runBlocking {
        db.placeDao().insert(place("p1", "西湖", updatedAt = 100L))

        assertFailure(AppFunctionErrorCode.INVALID_ARGUMENT) {
            ops.updatePlace(UpdatePlaceParams("p1", 100L, null, null, null, null))
        }
        assertFailure(AppFunctionErrorCode.INVALID_ARGUMENT) {
            ops.updatePlace(UpdatePlaceParams("p1", 100L, name = null, note = null, categoryId = "   ", visited = null))
        }
    }

    @Test
    fun `updatePlace expectedUpdatedAt 必须是正数`() = runBlocking {
        db.placeDao().insert(place("p1", "西湖", updatedAt = 100L))

        listOf(null, 0L, -1L).forEach { expected ->
            assertFailure(AppFunctionErrorCode.INVALID_ARGUMENT) {
                ops.updatePlace(UpdatePlaceParams("p1", expected, name = "新名", null, null, null))
            }
        }
        assertEquals("西湖", db.placeDao().getById("p1")?.name)
    }

    @Test
    fun `updatePlace 点位或分类不存在`() = runBlocking {
        assertFailure(AppFunctionErrorCode.ELEMENT_NOT_FOUND) {
            ops.updatePlace(UpdatePlaceParams("missing", 100L, name = "新名", null, null, null))
        }
        db.placeDao().insert(place("p1", "西湖", updatedAt = 100L))
        assertFailure(AppFunctionErrorCode.ELEMENT_NOT_FOUND) {
            ops.updatePlace(UpdatePlaceParams("p1", 100L, null, null, "missing-category", null))
        }
    }

    @Test
    fun `updatePlace 过期版本返回 CONFLICT 且不写入`() = runBlocking {
        db.placeDao().insert(place("p1", "西湖", updatedAt = 200L))

        val result = ops.updatePlace(
            UpdatePlaceParams("p1", 100L, name = "新名", null, null, null),
        )

        assertEquals("CONFLICT", result.status)
        assertEquals(200L, result.currentUpdatedAt)
        assertEquals("西湖", result.place.place.name)
        assertEquals("西湖", db.placeDao().getById("p1")?.name)
    }

    @Test
    fun `updatePlace 过期版本即使内容相同也返回 CONFLICT 且不推进版本`() = runBlocking {
        db.placeDao().insert(place("p1", "西湖", note = "备注", categoryId = "other", updatedAt = 200L))

        val result = ops.updatePlace(
            UpdatePlaceParams("p1", 100L, name = "西湖", note = SetFieldText("备注"), categoryId = "other", visited = false),
        )

        assertEquals("CONFLICT", result.status)
        assertEquals(200L, result.currentUpdatedAt)
        assertEquals(200L, db.placeDao().getById("p1")?.updatedAt)
        assertEquals("西湖", db.placeDao().getById("p1")?.name)
    }

    @Test
    fun `updatePlace 同值更新 APPLIED 但不推进版本`() = runBlocking {
        db.placeDao().insert(place("p1", "西湖", note = "备注", categoryId = "other", updatedAt = 100L))

        val result = ops.updatePlace(
            UpdatePlaceParams("p1", 100L, name = "西湖", note = SetFieldText("备注"), categoryId = "other", visited = false),
        )

        assertEquals("APPLIED", result.status)
        assertEquals(100L, result.currentUpdatedAt)
        assertEquals(100L, db.placeDao().getById("p1")?.updatedAt)
    }

    @Test
    fun `updatePlace 改名撞同坐标同名点位返回已存在`() = runBlocking {
        db.placeDao().insert(place("p1", "同名", lat = 30.25, lng = 120.14, updatedAt = 100L))
        db.placeDao().insert(place("p2", "另名", lat = 30.25, lng = 120.14, updatedAt = 200L))

        val failure = expectFailureReturning(AppFunctionErrorCode.ELEMENT_ALREADY_EXISTS) {
            ops.updatePlace(
                UpdatePlaceParams("p2", 200L, name = "同名", note = null, categoryId = null, visited = null),
            )
        }

        assertTrue(failure.message.contains("同名"))
        val stored = db.placeDao().getById("p2")!!
        assertEquals("另名", stored.name)
        assertEquals(200L, stored.updatedAt)
    }

    @Test
    fun `updatePlace 超长名称截断后等于当前名时 APPLIED 且报告截断`() = runBlocking {
        val currentName = "测".repeat(40)
        db.placeDao().insert(place("p1", currentName, updatedAt = 100L))

        val result = ops.updatePlace(
            UpdatePlaceParams("p1", 100L, name = "测".repeat(45), note = null, categoryId = null, visited = null),
        )

        assertEquals("APPLIED", result.status)
        assertEquals(100L, result.currentUpdatedAt)
        assertTrue(result.nameTruncated)
        assertEquals(currentName, result.place.place.name)
        assertEquals(100L, db.placeDao().getById("p1")?.updatedAt)
    }

    @Test
    fun `updatePlace 名称截断与修改后再次修改`() = runBlocking {
        db.placeDao().insert(place("p1", "西湖", updatedAt = 100L))

        val truncated = ops.updatePlace(
            UpdatePlaceParams("p1", 100L, name = "测".repeat(45), null, null, null),
        )
        assertTrue(truncated.nameTruncated)
        assertEquals(40f, com.visualzyzy.chuxingdazi.data.common.NameWidth.widthOf(truncated.place.place.name))

        val renamed = ops.updatePlace(
            UpdatePlaceParams("p1", truncated.currentUpdatedAt, name = "新名字", null, null, null),
        )
        assertEquals("APPLIED", renamed.status)
        assertEquals("新名字", db.placeDao().getById("p1")?.name)
        assertNotEquals(truncated.currentUpdatedAt, renamed.currentUpdatedAt)
    }

    @Test
    fun `updatePlace 过期版本且目标分类不存在时先报分类不存在`() = runBlocking {
        db.placeDao().insert(place("p1", "西湖", updatedAt = 200L))

        assertFailure(AppFunctionErrorCode.ELEMENT_NOT_FOUND) {
            ops.updatePlace(UpdatePlaceParams("p1", 100L, null, null, "missing-category", null))
        }
        assertEquals("西湖", db.placeDao().getById("p1")?.name)
        assertEquals(200L, db.placeDao().getById("p1")?.updatedAt)
    }

    @Test
    fun `updatePlace 分类在写入事务内被删除时按分类不存在失败`() = runBlocking {
        db.placeDao().insert(place("p1", "西湖", categoryId = "other", updatedAt = 100L))
        val food = requireNotNull(db.categoryDao().getById("food"))
        val racingRepository = object : PlaceRepository by placeRepository {
            private var raced = false
            override suspend fun updateVersioned(
                placeId: String,
                expectedUpdatedAt: Long,
                mutate: (PlaceEntity) -> PlaceEntity,
            ): PlaceEntity {
                if (!raced) {
                    raced = true
                    db.categoryDao().delete(food)
                }
                return placeRepository.updateVersioned(placeId, expectedUpdatedAt, mutate)
            }
        }
        val racingOps = newOps(racingRepository)

        assertFailure(AppFunctionErrorCode.ELEMENT_NOT_FOUND) {
            racingOps.updatePlace(UpdatePlaceParams("p1", 100L, null, null, "food", null))
        }
        assertEquals("other", db.placeDao().getById("p1")?.categoryId)
    }

    @Test
    fun `updatePlace 无变化分支按事务内最新版本判定并返回冲突`() = runBlocking {
        db.placeDao().insert(place("p1", "西湖", updatedAt = 100L))
        val stale = requireNotNull(db.placeDao().getById("p1"))
        val racingRepository = object : PlaceRepository by placeRepository {
            private var raced = false
            override suspend fun getById(id: String): PlaceEntity? {
                if (id == "p1" && !raced) {
                    raced = true
                    db.placeDao().update(stale.copy(name = "并发改名", updatedAt = 200L))
                    return stale
                }
                return placeRepository.getById(id)
            }
        }
        val racingOps = newOps(racingRepository)

        val result = racingOps.updatePlace(
            UpdatePlaceParams("p1", 100L, name = "西湖", note = null, categoryId = null, visited = null),
        )

        assertEquals("CONFLICT", result.status)
        assertEquals(200L, result.currentUpdatedAt)
        assertEquals("并发改名", result.place.place.name)
    }

    // ---------------- reverseGeocode ----------------

    @Test
    fun `reverseGeocode 正常返回地址与省市区`() = runBlocking {
        geocoder.result = GeoCoderService.ReverseGeocodeInfo(
            address = "浙江省杭州市西湖区北山街",
            semantic = "北山街 · 靠近断桥残雪",
            poiName = "断桥残雪",
            province = "浙江省",
            city = "杭州市",
            district = "西湖区",
        )

        val result = ops.reverseGeocode(ReverseGeocodeParams(30.25, 120.14))

        assertEquals("浙江省杭州市西湖区北山街", result.address)
        assertEquals("断桥残雪", result.poiName)
        assertEquals("浙江省", result.province)
        assertEquals("杭州市", result.city)
        assertEquals("西湖区", result.district)
    }

    @Test
    fun `reverseGeocode 省市区缺省为空串而不是 null`() = runBlocking {
        geocoder.result = GeoCoderService.ReverseGeocodeInfo(
            address = "某地",
            semantic = "某地",
            poiName = null,
            province = "",
            city = "",
            district = "",
        )

        val result = ops.reverseGeocode(ReverseGeocodeParams(30.25, 120.14))

        assertEquals("", result.province)
        assertEquals("", result.city)
        assertEquals("", result.district)
        assertNull(result.poiName)
    }

    @Test
    fun `reverseGeocode 上游失败不返回空地址成功`() = runBlocking {
        geocoder.result = null

        assertFailure(AppFunctionErrorCode.INTERNAL) {
            ops.reverseGeocode(ReverseGeocodeParams(30.25, 120.14))
        }
    }

    @Test
    fun `reverseGeocode 上游超时返回明确错误`() = runTest {
        geocoder.neverRespond = true

        val failure = expectFailureReturning(AppFunctionErrorCode.INTERNAL) {
            ops.reverseGeocode(ReverseGeocodeParams(30.25, 120.14))
        }
        assertTrue(failure.message.contains("超时"))
    }

    @Test
    fun `reverseGeocode 地址与语义都为空时按内部错误失败`() = runBlocking {
        geocoder.result = GeoCoderService.ReverseGeocodeInfo("", "", null)
        assertFailure(AppFunctionErrorCode.INTERNAL) {
            ops.reverseGeocode(ReverseGeocodeParams(30.25, 120.14))
        }

        geocoder.result = GeoCoderService.ReverseGeocodeInfo("  ", "  ", null)
        assertFailure(AppFunctionErrorCode.INTERNAL) {
            ops.reverseGeocode(ReverseGeocodeParams(30.25, 120.14))
        }
    }

    @Test
    fun `reverseGeocode 地址缺失时用语义描述兜底保证地址非空`() = runBlocking {
        geocoder.result = GeoCoderService.ReverseGeocodeInfo(
            address = "",
            semantic = "北山街 · 靠近断桥残雪",
            poiName = null,
        )

        val result = ops.reverseGeocode(ReverseGeocodeParams(30.25, 120.14))

        assertEquals("北山街 · 靠近断桥残雪", result.address)
        assertEquals("北山街 · 靠近断桥残雪", result.semantic)
    }

    @Test
    fun `reverseGeocode 坐标缺失或越界拒绝`() = runBlocking {
        assertFailure(AppFunctionErrorCode.INVALID_ARGUMENT) {
            ops.reverseGeocode(ReverseGeocodeParams(null, 120.14))
        }
        assertFailure(AppFunctionErrorCode.INVALID_ARGUMENT) {
            ops.reverseGeocode(ReverseGeocodeParams(30.25, null))
        }
        assertFailure(AppFunctionErrorCode.INVALID_ARGUMENT) {
            ops.reverseGeocode(ReverseGeocodeParams(90.1, 120.14))
        }
        assertFailure(AppFunctionErrorCode.INVALID_ARGUMENT) {
            ops.reverseGeocode(ReverseGeocodeParams(30.25, Double.POSITIVE_INFINITY))
        }
    }

    @Test
    fun `reverseGeocode 重复调用结果一致且不写库`() = runBlocking {
        geocoder.result = GeoCoderService.ReverseGeocodeInfo("地址", "语义", null, "", "", "")

        val first = ops.reverseGeocode(ReverseGeocodeParams(30.25, 120.14))
        val second = ops.reverseGeocode(ReverseGeocodeParams(30.25, 120.14))

        assertEquals(first, second)
        assertEquals(0, db.placeDao().countAll())
    }

    // ---------------- helpers ----------------

    private suspend fun assertFailure(
        expected: AppFunctionErrorCode,
        block: suspend () -> Unit,
    ) {
        expectFailureReturning(expected, block)
    }

    private suspend fun expectFailureReturning(
        expected: AppFunctionErrorCode,
        block: suspend () -> Unit,
    ): AppFunctionFailure {
        try {
            block()
            fail("应抛出内部错误码 $expected")
        } catch (failure: AppFunctionFailure) {
            assertEquals(expected, failure.code)
            return failure
        }
        throw AssertionError("unreachable")
    }

    private fun addParams(
        requestId: String,
        name: String,
        lat: Double? = 30.25,
        lng: Double? = 120.14,
        categoryId: String? = null,
        listIds: List<String>? = null,
        address: String? = null,
    ): AddPlaceParams = AddPlaceParams(
        requestId = requestId,
        name = name,
        lat = lat,
        lng = lng,
        address = address,
        categoryId = categoryId,
        poiUid = null,
        note = null,
        listIds = listIds,
    )

    private suspend fun seedList(id: String, name: String) {
        db.listDao().insert(
            com.visualzyzy.chuxingdazi.data.db.entity.ListEntity(
                id = id,
                name = name,
                color = null,
                sortIndex = 0,
                createdAt = System.currentTimeMillis(),
                updatedAt = System.currentTimeMillis(),
            ),
        )
    }

    private fun place(
        id: String,
        name: String,
        categoryId: String = "other",
        lat: Double = 30.250000,
        lng: Double = 120.140000,
        note: String? = null,
        fieldValues: String = "{}",
        customSchema: String = "[]",
        visited: Boolean = false,
        createdAt: Long = System.currentTimeMillis(),
        updatedAt: Long = System.currentTimeMillis(),
    ): PlaceEntity = PlaceEntity(
        id = id,
        name = name,
        address = null,
        lat = lat,
        lng = lng,
        categoryId = categoryId,
        iconKey = null,
        color = null,
        note = note,
        fieldValues = fieldValues,
        customSchema = customSchema,
        source = PlaceEntity.SOURCE_MANUAL,
        poiUid = null,
        visited = visited,
        visitedAt = null,
        createdAt = createdAt,
        updatedAt = updatedAt,
    )

    private class FakeSuggestionGateway : PlaceSuggestionGateway {
        var result: List<SuggestionItem>? = emptyList()
        var neverRespond: Boolean = false
        var lastKeyword: String? = null
        var lastCity: String? = null
        var cancelCount: Int = 0

        override fun search(keyword: String, city: String?, onResult: (List<SuggestionItem>?) -> Unit) {
            searchCancellable(keyword, city, onResult)
        }

        override fun searchCancellable(
            keyword: String,
            city: String?,
            onResult: (List<SuggestionItem>?) -> Unit,
        ): SuggestionSearchHandle {
            lastKeyword = keyword
            lastCity = city
            if (!neverRespond) onResult(result)
            return SuggestionSearchHandle { cancelCount += 1 }
        }
    }

    private class FakeReverseGeocodeGateway : ReverseGeocodeGateway {
        var result: GeoCoderService.ReverseGeocodeInfo? = null
        var neverRespond: Boolean = false

        override suspend fun reverse(lat: Double, lng: Double): GeoCoderService.ReverseGeocodeInfo? {
            if (neverRespond) delay(Long.MAX_VALUE)
            return result
        }
    }

    private class RecordingRegionRefresher(
        private val db: ChuxingdaziDatabase,
        private val onMarkDirty: suspend () -> Unit,
    ) : PlaceRegionRefresher {
        var markDirtyCalls = 0
        var kickCalls = 0
        var observedPlaceCount = -1

        override suspend fun <T> inTransaction(block: suspend () -> T): T =
            db.withTransaction { block() }

        override suspend fun markDirty() {
            markDirtyCalls++
            onMarkDirty()
        }

        override fun kick() {
            kickCalls++
        }
    }

    /** 在真实写入之后抛错，用于验证账本事务把已插入的点位与关系一起回滚。 */
    private class ThrowingPlaceRepository(
        private val delegate: PlaceRepository,
    ) : PlaceRepository by delegate {
        override suspend fun add(place: PlaceEntity): PlaceEntity {
            delegate.add(place)
            throw RuntimeException("boom")
        }
    }
}
