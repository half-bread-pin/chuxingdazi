package com.visualzyzy.chuxingdazi.ui.category

import com.visualzyzy.chuxingdazi.data.db.ChuxingdaziDatabase
import com.visualzyzy.chuxingdazi.data.db.TestDb
import com.visualzyzy.chuxingdazi.data.model.FieldDef
import com.visualzyzy.chuxingdazi.data.model.FieldSchemaCodec
import com.visualzyzy.chuxingdazi.data.model.FieldType
import com.visualzyzy.chuxingdazi.data.repo.CategoryRepositoryImpl
import com.visualzyzy.chuxingdazi.data.repo.PlaceRepositoryImpl
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class CategoryManageWriteTest {
    private lateinit var db: ChuxingdaziDatabase
    private lateinit var categories: CategoryRepositoryImpl
    private lateinit var viewModel: CategoryManageViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        db = TestDb.create()
        categories = CategoryRepositoryImpl(db, db.categoryDao(), db.placeDao())
        val places = PlaceRepositoryImpl(
            db, db.placeDao(), db.placeListDao(), db.tripPlaceDao(), db.scheduleDao(), db.trafficLegDao(),
        )
        viewModel = CategoryManageViewModel(categories, places)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        TestDb.closeDb(db)
    }

    @Test
    fun `旧面板改名保留草稿 新增的模板字段及点位值仍在`() = runBlocking {
        val baseline = categories.create("旧分类", "other_point", "#334455")
        viewModel.openEditor(baseline)
        viewModel.editDraft { it.copy(name = "我的草稿") }
        val added = FieldDef("room", "房号", FieldType.TEXT)
        categories.updateCategoryVersioned(baseline.id, baseline.updatedAt, null, null, null, listOf(added))
        val latest = categories.getById(baseline.id)!!
        val place = TestDb.place("p1", "已有点位", baseline.id, fieldValues = """{"room":"A102"}""")
        db.placeDao().insert(place)

        viewModel.saveEditor()
        val retained = withTimeout(5_000) { viewModel.editor.first { it?.saving != true } }!!
        assertEquals("我的草稿", retained.name)
        assertEquals(baseline, retained.baseline)
        assertEquals(CategoryEditorIssue.Conflict(latest), retained.issue)
        viewModel.saveEditor()
        assertEquals(retained, viewModel.editor.value)
        assertEquals(latest, categories.getById(baseline.id))
        assertEquals(place, db.placeDao().getById(place.id))

        viewModel.loadLatestCategory()
        assertEquals(listOf(added), viewModel.editor.value?.fields)
    }

    @Test
    fun `颜色在草稿中可往返 保存将外观与模板一起推进一次版本`() = runBlocking {
        val category = categories.create("旧分类", "other_point", "#334455")
        val baseline = category.copy(updatedAt = System.currentTimeMillis() + 60_000L)
        db.categoryDao().update(baseline)
        val field = FieldDef("room", "房号", FieldType.TEXT)
        viewModel.openEditor(baseline)
        viewModel.editDraft { it.copy(name = "新分类", iconKey = "travel_tent", fields = listOf(field)) }
        viewModel.updateDraftColor("#123456")
        assertEquals(baseline, categories.getById(baseline.id))

        viewModel.saveEditor()
        assertNull(withTimeout(5_000) { viewModel.editor.first { it?.saving != true } })
        val stored = categories.getById(baseline.id)!!
        assertEquals(baseline.updatedAt + 1, stored.updatedAt)
        assertEquals("新分类", stored.name)
        assertEquals("travel_tent", stored.iconKey)
        assertEquals("#123456", stored.color)
        assertEquals(listOf(field), FieldSchemaCodec.decode(stored.fieldSchema))
    }
}
