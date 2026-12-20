package com.visualzyzy.chuxingdazi.ui.search

import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.visualzyzy.chuxingdazi.data.db.TestDb
import com.visualzyzy.chuxingdazi.data.db.entity.PlaceEntity
import com.visualzyzy.chuxingdazi.data.repo.CategoryRepositoryImpl
import com.visualzyzy.chuxingdazi.data.repo.ListRepository
import com.visualzyzy.chuxingdazi.data.repo.ListRepositoryImpl
import com.visualzyzy.chuxingdazi.data.repo.PlaceRepositoryImpl
import com.visualzyzy.chuxingdazi.data.repo.RegionHealer
import com.visualzyzy.chuxingdazi.data.tencent.SuggestionItem
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class SearchViewModelTest {
    private val dispatcher = UnconfinedTestDispatcher()
    private val db = TestDb.create()
    private val places = PlaceRepositoryImpl(
        db, db.placeDao(), db.placeListDao(), db.tripPlaceDao(), db.scheduleDao(), db.trafficLegDao(),
    )
    private val lists = ListRepositoryImpl(db, db.listDao(), db.placeListDao())
    private lateinit var viewModel: SearchViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        if (::viewModel.isInitialized) viewModel.viewModelScope.cancel()
        Dispatchers.resetMain()
        TestDb.closeDb(db)
    }

    private fun createViewModel(listRepository: ListRepository = lists): SearchViewModel {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        viewModel = SearchViewModel(
            places, listRepository, CategoryRepositoryImpl(db, db.categoryDao(), db.placeDao()),
            RegionHealer(db.placeDao(), context, CoroutineScope(Dispatchers.Unconfined)),
            context,
        )
        return viewModel
    }

    @Test
    fun `迟到结果和失败无法覆盖当前关键词及城市`() = runTest(dispatcher) {
        val vm = createViewModel()
        val requests = mutableListOf<Request>()
        vm.requestSuggestions = { keyword, city, reply ->
            val request = Request(keyword, city, reply)
            requests.add(request)
            ({ request.cancelled = true })
        }

        vm.saveCity("杭州")
        vm.onQueryChange("旧联想")
        advanceTimeBy(300)
        runCurrent()
        vm.onQueryChange("新联想")
        advanceTimeBy(300)
        runCurrent()
        vm.saveCity("宁波")
        advanceTimeBy(300)
        runCurrent()

        assertEquals(listOf("旧联想" to "杭州", "新联想" to "杭州", "新联想" to "宁波"),
            requests.map { it.keyword to it.city })
        assertTrue(requests[0].cancelled)
        assertTrue(requests[1].cancelled)
        requests[2].reply(listOf(suggestion("新联想")))
        requests[0].reply(listOf(suggestion("旧联想")))
        requests[1].reply(null)
        runCurrent()
        assertEquals("新联想", vm.rows.value!!.single().item.name)
        assertFalse(vm.searching.value)
        assertFalse(vm.requestRejected.value)

        vm.retry()
        advanceTimeBy(300)
        runCurrent()
        val retry = requests.last()
        vm.clearQuery()
        retry.reply(listOf(suggestion("过期结果")))
        runCurrent()
        assertTrue(retry.cancelled)
        assertEquals(null, vm.rows.value)
        assertFalse(vm.searching.value)
        assertFalse(vm.requestRejected.value)
    }

    @Test
    fun `超时可重试且空结果独立于失败`() = runTest(dispatcher) {
        val vm = createViewModel()
        val requests = mutableListOf<Request>()
        vm.requestSuggestions = { keyword, city, reply ->
            val request = Request(keyword, city, reply)
            requests.add(request)
            ({ request.cancelled = true })
        }
        vm.saveCity("杭州")
        vm.onQueryChange("测试")
        advanceTimeBy(30_301)

        assertTrue(requests.single().cancelled)
        assertTrue(vm.requestRejected.value)
        assertFalse(vm.searching.value)
        assertEquals(null, vm.rows.value)

        vm.retry()
        advanceTimeBy(300)
        runCurrent()
        requests.last().reply(emptyList())
        runCurrent()
        assertEquals(emptyList<SearchResultRow>(), vm.rows.value)
        assertFalse(vm.requestRejected.value)
        assertFalse(vm.searching.value)
    }

    @Test
    fun `点位已保存时重查并只补加未确认的清单关系`() = runBlocking {
        val committed = lists.create("已提交", null)
        val missing = lists.create("未提交", null)
        val unreadable = lists.create("暂不可读", null)
        val attempts = mutableListOf<String>()
        var firstAttempt = true
        val flaky = object : ListRepository by lists {
            override suspend fun addPlace(placeId: String, listId: String) {
                attempts.add(listId)
                if (firstAttempt && listId == missing.id) throw IOException("写入失败")
                lists.addPlace(placeId, listId)
                if (firstAttempt && listId == committed.id) throw IOException("提交后连接中断")
            }

            override suspend fun isPlaceInList(placeId: String, listId: String): Boolean {
                if (firstAttempt && listId == unreadable.id) throw IOException("无法查询关系")
                return lists.isPlaceInList(placeId, listId)
            }
        }
        val vm = createViewModel(flaky)
        val ids = linkedSetOf(committed.id, missing.id, unreadable.id)
        val item = suggestion("博物馆").copy(uid = "poi", lat = 30.2, lng = 120.1, province = "浙江省")
        vm.addSingle("draft", item, "other", ids)

        val partial = awaitSaved("draft")
        assertEquals(mapOf(
            committed.id to ListMembership.SAVED,
            missing.id to ListMembership.MISSING,
            unreadable.id to ListMembership.UNVERIFIED,
        ), partial.memberships)
        assertFalse(partial.complete)
        assertEquals(listOf(committed.id, missing.id), attempts)
        assertEquals(listOf(partial.place), places.getAll())

        lists.removePlace("draft", committed.id)
        firstAttempt = false
        vm.retryMemberships("another", partial)
        assertEquals("draft" to partial, vm.pointSave.value)
        vm.retryMemberships("draft", partial)
        val complete = awaitSaved("draft")
        assertTrue(complete.complete)
        assertEquals(listOf(committed.id, missing.id, missing.id, unreadable.id), attempts)
        assertEquals(listOf(partial.place), places.getAll())
        assertFalse(lists.isPlaceInList("draft", committed.id))
        assertTrue(lists.isPlaceInList("draft", missing.id))
        assertTrue(lists.isPlaceInList("draft", unreadable.id))
        vm.retryMemberships("draft", partial)
        assertEquals("draft" to complete, vm.pointSave.value)
    }

    @Test
    fun `有效名称去除首尾空白并在空名时回退原名与未命名`() {
        assertEquals("东门", effectivePlaceName("  东门  ", "售票厅"))
        assertEquals("售票厅", effectivePlaceName("   ", " 售票厅 "))
        assertEquals("未命名地点", effectivePlaceName("", "  "))
    }

    @Test
    fun `自定义名称命中东门后改名重新提交进入附近确认且保留表单字段`() = runBlocking {
        val existing = insertPlace(id = "east-gate", name = "东门", poiUid = "old-poi")
        val category = CategoryRepositoryImpl(db, db.categoryDao(), db.placeDao())
            .create("检票口", "star", "#FF0000", emptyList())
        val list = lists.create("出行清单", null)
        val vm = createViewModel()
        val item = suggestion("售票厅").copy(uid = "new-poi", lat = 30.2, lng = 120.1, province = "浙江省")

        vm.addSingle(
            "draft", item, category.id, setOf(list.id),
            customName = "  东门  ", note = "  门口集合  ", fieldValuesJson = """{"p_1":"靠窗"}""",
        )
        val duplicate = awaitResult("draft") as SearchPointSave.Existing
        assertEquals(existing.id, duplicate.place.id)
        assertEquals("东门", duplicate.checkedName)
        assertEquals(DuplicateReason.CustomName, duplicate.reason)
        assertTrue(duplicate.appliesTo(effectivePlaceName("东门 ", item.name)))
        assertFalse(duplicate.appliesTo(effectivePlaceName("东门售票处", item.name)))
        assertEquals(listOf(existing), places.getAll())

        vm.addSingle(
            "draft", item, category.id, setOf(list.id),
            customName = "东门 ", note = "  门口集合  ", fieldValuesJson = """{"p_1":"靠窗"}""",
        )
        val spaced = awaitResult("draft") as SearchPointSave.Existing
        assertEquals("东门", spaced.checkedName)
        assertEquals(DuplicateReason.CustomName, spaced.reason)

        vm.addSingle(
            "draft", item, category.id, setOf(list.id),
            customName = "东门售票处", note = "  门口集合  ", fieldValuesJson = """{"p_1":"靠窗"}""",
        )
        val confirm = awaitResult("draft") as SearchPointSave.ConfirmSimilar
        assertEquals(listOf(existing.id), confirm.places.map { it.id })
        assertEquals(listOf(existing), places.getAll())

        vm.addSingle(
            "draft", item, category.id, setOf(list.id),
            customName = "东门售票处", note = "  门口集合  ", fieldValuesJson = """{"p_1":"靠窗"}""",
            confirmedSimilarIds = setOf(existing.id),
        )
        val saved = awaitSaved("draft")
        assertEquals(2, places.getAll().size)
        val created = checkNotNull(places.getById("draft"))
        assertEquals("东门售票处", created.name)
        assertEquals(category.id, created.categoryId)
        assertEquals("门口集合", created.note)
        assertEquals("""{"p_1":"靠窗"}""", created.fieldValues)
        assertEquals("东门售票处", saved.place.name)
        assertEquals(mapOf(list.id to ListMembership.SAVED), saved.memberships)
        assertTrue(lists.isPlaceInList("draft", list.id))
    }

    @Test
    fun `同一POI标识命中后改名重新提交仍返回既有结论`() = runBlocking {
        val existing = insertPlace(id = "poi-place", name = "东门", poiUid = "same-poi", lat = 30.3, lng = 120.2)
        val vm = createViewModel()
        val item = suggestion("另一个名字").copy(uid = "same-poi", lat = 30.2, lng = 120.1)

        vm.addSingle("draft", item, "other", emptySet(), customName = "东门")
        val first = awaitResult("draft") as SearchPointSave.Existing
        assertEquals(existing.id, first.place.id)
        assertEquals("东门", first.checkedName)
        assertEquals(DuplicateReason.PoiUid, first.reason)
        assertTrue(first.appliesTo("东门售票处"))

        vm.addSingle("draft", item, "other", emptySet(), customName = "东门售票处")
        val renamed = awaitResult("draft") as SearchPointSave.Existing
        assertEquals(existing.id, renamed.place.id)
        assertEquals("东门售票处", renamed.checkedName)
        assertEquals(DuplicateReason.PoiUid, renamed.reason)
        assertEquals(listOf(existing), places.getAll())
    }

    @Test
    fun `原名五米内命中后改名重新提交仍返回原名重复`() = runBlocking {
        val existing = insertPlace(id = "east-gate", name = "东门", poiUid = "old-poi")
        val vm = createViewModel()
        val item = suggestion("东门").copy(uid = "new-poi", lat = 30.2, lng = 120.1)

        vm.addSingle("draft", item, "other", emptySet(), customName = "东门售票处")
        val first = awaitResult("draft") as SearchPointSave.Existing
        assertEquals(existing.id, first.place.id)
        assertEquals("东门售票处", first.checkedName)
        assertEquals(DuplicateReason.OriginalName, first.reason)
        assertTrue(first.appliesTo("另一个售票处"))

        vm.addSingle("draft", item, "other", emptySet(), customName = "另一个售票处")
        val renamed = awaitResult("draft") as SearchPointSave.Existing
        assertEquals(existing.id, renamed.place.id)
        assertEquals("另一个售票处", renamed.checkedName)
        assertEquals(DuplicateReason.OriginalName, renamed.reason)
        assertEquals(listOf(existing), places.getAll())
    }

    private suspend fun insertPlace(
        id: String,
        name: String,
        poiUid: String? = null,
        lat: Double = 30.2,
        lng: Double = 120.1,
    ): PlaceEntity = PlaceEntity(
        id = id,
        name = name,
        address = null,
        lat = lat,
        lng = lng,
        categoryId = "other",
        iconKey = null,
        color = null,
        note = null,
        source = PlaceEntity.SOURCE_MANUAL,
        poiUid = poiUid,
        createdAt = 1L,
        updatedAt = 1L,
    ).also { places.add(it) }

    private suspend fun awaitResult(draftId: String): SearchPointSave = withTimeout(5_000) {
        val completed = viewModel.pointSave.first { it?.first == draftId && it.second != SearchPointSave.Saving }
        checkNotNull(completed).second
    }

    private suspend fun awaitSaved(draftId: String): SearchPointSave.Saved = awaitResult(draftId) as SearchPointSave.Saved

    private fun suggestion(name: String) = SuggestionItem(null, name, null, null, null, null, null, null)

    private data class Request(
        val keyword: String,
        val city: String?,
        val reply: (List<SuggestionItem>?) -> Unit,
        var cancelled: Boolean = false,
    )
}
