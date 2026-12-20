package com.visualzyzy.chuxingdazi.ui.list

import androidx.lifecycle.SavedStateHandle
import com.visualzyzy.chuxingdazi.data.db.ChuxingdaziDatabase
import com.visualzyzy.chuxingdazi.data.db.TestDb
import com.visualzyzy.chuxingdazi.data.repo.CategoryRepositoryImpl
import com.visualzyzy.chuxingdazi.data.repo.ListRepository
import com.visualzyzy.chuxingdazi.data.repo.ListRepositoryImpl
import com.visualzyzy.chuxingdazi.data.repo.PlaceRepositoryImpl
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
class ListDetailMembershipTest {
    private lateinit var db: ChuxingdaziDatabase
    private lateinit var lists: ListRepositoryImpl

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        db = TestDb.create()
        lists = ListRepositoryImpl(db, db.listDao(), db.placeListDao())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        TestDb.closeDb(db)
    }

    @Test
    fun `部分失败后重查缺失关系 跳过已写入和外部补齐的成员`() = runBlocking {
        val list = lists.create("测试清单", null)
        val added = TestDb.place("added", "已关联")
        val external = TestDb.place("external", "稍后由其他操作关联")
        val missing = TestDb.place("missing", "需要重试")
        val present = TestDb.place("existing", "已有成员")
        val candidates = listOf(added, external, missing, present)
        candidates.forEach { db.placeDao().insert(it) }
        lists.addPlace(present.id, list.id)

        val waiting = CompletableDeferred<Unit>()
        val attempts = mutableListOf<String>()
        var fail = true
        val repository = object : ListRepository by lists {
            override suspend fun addPlace(placeId: String, listId: String) {
                attempts += placeId
                waiting.await()
                if (fail && placeId in setOf(external.id, missing.id)) error("写入失败")
                lists.addPlace(placeId, listId)
                if (fail && placeId == added.id) error("写入后返回失败")
            }
        }
        val viewModel = viewModel(list.id, repository)
        viewModel.addPlaces(candidates + added)
        viewModel.addPlaces(candidates)
        waiting.complete(Unit)

        val first = withTimeout(5_000) { viewModel.batch.first { it != null && !it.running } }!!
        assertEquals(listOf(MemberAddStatus.Added, MemberAddStatus.Failed, MemberAddStatus.Failed, MemberAddStatus.AlreadyPresent),
            first.items.map { it.status })
        assertTrue(first.canRetry)
        val firstAddedRelation = lists.listDeleteImpact(list.id).single { it.placeId == added.id }
        assertEquals(listOf(added.id, external.id, missing.id), attempts)

        lists.addPlace(external.id, list.id)
        fail = false
        viewModel.retryMissingPlaces()
        val retried = withTimeout(5_000) { viewModel.batch.first { it != null && !it.running } }!!
        assertEquals(listOf(MemberAddStatus.Added, MemberAddStatus.AlreadyPresent, MemberAddStatus.Added, MemberAddStatus.AlreadyPresent),
            retried.items.map { it.status })
        assertFalse(retried.canRetry)
        assertEquals(listOf(added.id, external.id, missing.id, missing.id), attempts)
        val relations = lists.listDeleteImpact(list.id)
        assertEquals(candidates.map { it.id }.toSet(), relations.map { it.placeId }.toSet())
        assertEquals(firstAddedRelation, relations.single { it.placeId == added.id })

        viewModel.removePlace(added)
        val removal = withTimeout(5_000) { viewModel.removal.first { it != null && !it.running } }!!
        assertTrue(removal.succeeded)
        assertFalse(lists.isPlaceInList(added.id, list.id))
        assertEquals(added, db.placeDao().getById(added.id))
    }

    @Test
    fun `清单颜色立即写入且删除确认拒绝变化的成员快照`() = runBlocking {
        val list = lists.create("排序清单", null)
        val neighbor = lists.create("相邻清单", null)
        val place = TestDb.place("p1", "新加入的点位")
        db.placeDao().insert(place)
        val viewModel = ListsViewModel(lists)
        assertTrue(viewModel.setColor(list.id, "#3B82F6"))
        assertEquals("#3B82F6", lists.getById(list.id)?.color)
        assertTrue(viewModel.move(list.id, -1))
        assertEquals(listOf(list.id, neighbor.id), db.listDao().getAll().map { it.id })
        val preview = viewModel.deletePreview(list.id)!!
        assertTrue(preview.relations.isEmpty())
        lists.addPlace(place.id, list.id)
        assertFalse(viewModel.delete(preview))
        assertNotNull(lists.getById(list.id))
        assertTrue(lists.isPlaceInList(place.id, list.id))
    }

    private fun viewModel(listId: String, repository: ListRepository): ListDetailViewModel {
        val places = PlaceRepositoryImpl(
            db, db.placeDao(), db.placeListDao(), db.tripPlaceDao(), db.scheduleDao(), db.trafficLegDao(),
        )
        val categories = CategoryRepositoryImpl(db, db.categoryDao(), db.placeDao())
        return ListDetailViewModel(SavedStateHandle(mapOf("listId" to listId)), repository, places, categories)
    }
}
