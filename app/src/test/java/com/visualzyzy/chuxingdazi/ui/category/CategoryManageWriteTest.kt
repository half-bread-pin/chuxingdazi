package com.visualzyzy.chuxingdazi.ui.category

import androidx.lifecycle.SavedStateHandle
import com.visualzyzy.chuxingdazi.data.db.ChuxingdaziDatabase
import com.visualzyzy.chuxingdazi.data.db.TestDb
import com.visualzyzy.chuxingdazi.data.model.FieldDef
import com.visualzyzy.chuxingdazi.data.model.FieldSchemaCodec
import com.visualzyzy.chuxingdazi.data.model.FieldType
import com.visualzyzy.chuxingdazi.data.model.FieldValuesCodec
import com.visualzyzy.chuxingdazi.data.repo.CategoryRepositoryImpl
import com.visualzyzy.chuxingdazi.data.repo.PlaceRepositoryImpl
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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

    @Test
    fun `已有分类立即写颜色并保留分类编辑草稿`() = runBlocking {
        val baseline = categories.create("已有分类", "other_point", "#334455")
        val field = FieldDef("room", "房号", FieldType.TEXT)
        viewModel.openEditor(baseline)
        viewModel.editDraft { it.copy(name = "待保存名称", iconKey = "travel_tent", fields = listOf(field)) }
        val picker = colorPicker(baseline.id, baseline.updatedAt)
        withTimeout(5_000) { picker.state.first { !it.loading } }

        val saved = CompletableDeferred<String>()
        picker.saveColor("#123456") { saved.complete(it) }
        val newHex = withTimeout(5_000) { saved.await() }
        val afterColor = categories.getById(baseline.id)!!
        assertEquals(baseline.copy(color = newHex, updatedAt = afterColor.updatedAt), afterColor)
        assertTrue(afterColor.updatedAt > baseline.updatedAt)

        viewModel.acceptColorResult(newHex)
        val draft = viewModel.editor.value!!
        assertEquals(afterColor, draft.baseline)
        assertEquals("待保存名称", draft.name)
        assertEquals("travel_tent", draft.iconKey)
        assertEquals(listOf(field), draft.fields)
        assertTrue(draft.colorSaved)
        viewModel.saveEditor()
        assertNull(withTimeout(5_000) { viewModel.editor.first { it?.saving != true } })
        val stored = categories.getById(baseline.id)!!
        assertEquals(newHex, stored.color)
        assertEquals("待保存名称", stored.name)
        assertEquals("travel_tent", stored.iconKey)
        assertEquals(listOf(field), FieldSchemaCodec.decode(stored.fieldSchema))
    }

    @Test
    fun `新建分类在选色页回传时不写分类 直到保存草稿`() = runBlocking {
        viewModel.startCreating()
        viewModel.editDraft { it.copy(name = "颜色草稿") }
        val picker = ColorPickerViewModel(SavedStateHandle(mapOf("draft" to "1", "categoryId" to "__draft__")), categories)
        val saved = CompletableDeferred<String>()
        picker.saveColor("#123456") { saved.complete(it) }
        viewModel.acceptColorResult(withTimeout(5_000) { saved.await() })
        assertFalse(categories.isNameTaken("颜色草稿"))
        assertEquals("#123456", viewModel.editor.value?.color)
        assertFalse(viewModel.editor.value!!.colorSaved)
        viewModel.saveEditor()
        assertNull(withTimeout(5_000) { viewModel.editor.first { it?.saving != true } })
        assertEquals("#123456", categories.getAll().single { it.name == "颜色草稿" }.color)
    }

    @Test
    fun `分类在打开选色页之前或之后改变时拒绝覆盖版本`() = runBlocking {
        val baseline = categories.create("已有分类", "other_point", "#334455")
        val ready = colorPicker(baseline.id, baseline.updatedAt)
        withTimeout(5_000) { ready.state.first { !it.loading } }
        categories.updateCategoryVersioned(baseline.id, baseline.updatedAt, "外部改名", null, "#CCDDEE", null)
        val latest = categories.getById(baseline.id)

        val late = colorPicker(baseline.id, baseline.updatedAt)
        assertTrue(withTimeout(5_000) { late.state.first { !it.loading } }.outdated)
        var returned = false
        late.saveColor("#ABCDEF") { returned = true }
        ready.saveColor("#ABCDEF") { returned = true }
        assertTrue(withTimeout(5_000) { ready.state.first { it.outdated } }.outdated)
        assertFalse(returned)
        assertEquals(latest, categories.getById(baseline.id))
    }

    @Test
    fun `待删除字段影响变化后须重新确认才清理字段值`() = runBlocking {
        val field = FieldDef("room", "房号", FieldType.TEXT)
        val baseline = categories.create("有模板的分类", "other_point", "#334455", listOf(field))
        val place = TestDb.place("p1", "点位", baseline.id, fieldValues = """{"room":"A102"}""")
        db.placeDao().insert(place)
        viewModel.openEditor(baseline)
        viewModel.editDraft { it.copy(fields = emptyList()) }
        viewModel.saveEditor()
        val impact = withTimeout(5_000) { viewModel.editor.first { it?.deletionImpact != null } }!!.deletionImpact!!
        assertEquals(1, impact.placeCount)
        assertEquals(1, impact.droppedValueCount)
        assertEquals(place, db.placeDao().getById(place.id))

        val updatedPlace = place.copy(fieldValues = """{"room":"A103"}""")
        db.placeDao().update(updatedPlace)
        viewModel.confirmFieldDeletionImpact()
        val rejected = withTimeout(5_000) { viewModel.editor.first { it?.issue != null } }!!
        assertTrue(rejected.issue is CategoryEditorIssue.Message)
        assertEquals(baseline, categories.getById(baseline.id))
        assertEquals(updatedPlace, db.placeDao().getById(place.id))

        viewModel.saveEditor()
        withTimeout(5_000) { viewModel.editor.first { it?.deletionImpact != null } }
        viewModel.confirmFieldDeletionImpact()
        assertNull(withTimeout(5_000) { viewModel.editor.first { it?.saving != true } })
        assertTrue(FieldSchemaCodec.decode(categories.getById(baseline.id)!!.fieldSchema).isEmpty())
        assertTrue(FieldValuesCodec.decode(db.placeDao().getById(place.id)!!.fieldValues).isEmpty())
    }

    private fun colorPicker(categoryId: String, version: Long) = ColorPickerViewModel(
        SavedStateHandle(mapOf("categoryId" to categoryId, "version" to version)), categories,
    )
}
