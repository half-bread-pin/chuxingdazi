package com.visualzyzy.chuxingdazi.a11y.compose

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.visualzyzy.chuxingdazi.data.db.ChuxingdaziDatabase
import com.visualzyzy.chuxingdazi.data.db.entity.PlaceEntity
import com.visualzyzy.chuxingdazi.data.repo.BuiltinCategories
import com.visualzyzy.chuxingdazi.data.repo.CategoryRepositoryImpl
import com.visualzyzy.chuxingdazi.data.repo.ListRepositoryImpl
import com.visualzyzy.chuxingdazi.data.repo.PlaceRepositoryImpl
import com.visualzyzy.chuxingdazi.data.repo.RegionHealer
import com.visualzyzy.chuxingdazi.data.tencent.SuggestionItem
import com.visualzyzy.chuxingdazi.ui.search.AddPointScreen
import com.visualzyzy.chuxingdazi.ui.search.SearchViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test

class AddPointScreenButtonStateTest {
    @get:Rule val compose = createComposeRule()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private lateinit var db: ChuxingdaziDatabase
    private var viewModel: SearchViewModel? = null
    private val draftColor = MutableStateFlow("")
    private val item = SuggestionItem(
        uid = "new-poi",
        name = "售票厅",
        address = "虚构路一号",
        city = "杭州市",
        district = "西湖区",
        tag = null,
        lat = 30.2,
        lng = 120.1,
        province = "浙江省",
    )

    @Before fun prepare() {
        db = Room.inMemoryDatabaseBuilder(instrumentation.targetContext, ChuxingdaziDatabase::class.java).build()
        runBlocking {
            db.categoryDao().insertIgnore(BuiltinCategories.entities(0L))
            db.placeDao().insert(
                PlaceEntity(
                    id = "east-gate",
                    name = "东门",
                    address = "虚构路一号",
                    lat = 30.2,
                    lng = 120.1,
                    categoryId = "other",
                    iconKey = null,
                    color = null,
                    note = null,
                    source = PlaceEntity.SOURCE_MANUAL,
                    poiUid = "old-poi",
                    createdAt = 1L,
                    updatedAt = 1L,
                ),
            )
        }
    }

    @After fun finish() {
        viewModel?.viewModelScope?.cancel()
        if (::db.isInitialized) db.close()
    }

    @Test fun customNameDuplicateRecoversAfterRename() {
        launch()
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("其他")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasText("确认添加") and hasClickAction()).performScrollTo().assertIsEnabled()

        compose.onNode(hasSetTextAction() and hasText("地点名称（选填）")).performTextReplacement("东门")
        compose.onNode(hasText("确认添加") and hasClickAction()).performScrollTo().performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasText("已在点位库中 · 东门")).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNode(hasText("确认添加") and hasClickAction()).performScrollTo().assertIsNotEnabled()

        compose.onNode(hasSetTextAction() and hasText("地点名称（选填）")).performTextReplacement("东门售票处")
        compose.waitForIdle()
        compose.onNode(hasText("已在点位库中 · 东门")).assertDoesNotExist()
        compose.onNode(hasText("确认添加") and hasClickAction()).performScrollTo().assertIsEnabled()
    }

    @Test fun customNameDuplicateStaysBlockedWhenEffectiveNameUnchanged() {
        launch()
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("其他")).fetchSemanticsNodes().isNotEmpty() }

        compose.onNode(hasSetTextAction() and hasText("地点名称（选填）")).performTextReplacement("东门")
        compose.onNode(hasText("确认添加") and hasClickAction()).performScrollTo().performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasText("已在点位库中 · 东门")).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNode(hasText("确认添加") and hasClickAction()).performScrollTo().assertIsNotEnabled()

        compose.onNode(hasSetTextAction() and hasText("地点名称（选填）")).performTextReplacement("  东门  ")
        compose.waitForIdle()
        compose.onNode(hasText("已在点位库中 · 东门")).assertExists()
        compose.onNode(hasText("确认添加") and hasClickAction()).performScrollTo().assertIsNotEnabled()
    }

    @Test fun poiUidDuplicateStaysBlockedAfterRename() {
        launch(item = item.copy(uid = "old-poi"), presetName = "东门")
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("其他")).fetchSemanticsNodes().isNotEmpty() }

        compose.onNode(hasText("确认添加") and hasClickAction()).performScrollTo().performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasText("已在点位库中 · 东门")).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNode(hasText("确认添加") and hasClickAction()).performScrollTo().assertIsNotEnabled()

        compose.onNode(hasSetTextAction() and hasText("地点名称（选填）")).performTextReplacement("东门售票处")
        compose.waitForIdle()
        compose.onNode(hasText("已在点位库中 · 东门")).assertExists()
        compose.onNode(hasText("确认添加") and hasClickAction()).performScrollTo().assertIsNotEnabled()
    }

    @Test fun originalNameDuplicateStaysBlockedAfterRename() {
        launch(item = item.copy(name = "东门"), presetName = "东门")
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("其他")).fetchSemanticsNodes().isNotEmpty() }

        compose.onNode(hasText("确认添加") and hasClickAction()).performScrollTo().performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasText("已在点位库中 · 东门")).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNode(hasText("确认添加") and hasClickAction()).performScrollTo().assertIsNotEnabled()

        compose.onNode(hasSetTextAction() and hasText("地点名称（选填）")).performTextReplacement("东门售票处")
        compose.waitForIdle()
        compose.onNode(hasText("已在点位库中 · 东门")).assertExists()
        compose.onNode(hasText("确认添加") and hasClickAction()).performScrollTo().assertIsNotEnabled()
    }

    @Test fun duplicateBlockReleasedWhenExistingPlaceDeleted() {
        launch()
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("其他")).fetchSemanticsNodes().isNotEmpty() }
        compose.waitUntil(5_000) {
            viewModel?.places?.value?.any { it.id == "east-gate" } == true
        }
        compose.waitForIdle()

        compose.onNode(hasSetTextAction() and hasText("地点名称（选填）")).performTextReplacement("东门")
        compose.onNode(hasText("确认添加") and hasClickAction()).performScrollTo().performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasText("已在点位库中 · 东门")).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNode(hasText("确认添加") and hasClickAction()).performScrollTo().assertIsNotEnabled()

        runBlocking { db.placeDao().deleteById("east-gate") }
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasText("已在点位库中 · 东门")).fetchSemanticsNodes().isEmpty()
        }
        compose.onNode(hasText("确认添加") and hasClickAction()).performScrollTo().assertIsEnabled()
    }

    private fun launch(
        item: SuggestionItem = this.item,
        presetName: String = "东门",
    ) {
        val places = PlaceRepositoryImpl(
            db, db.placeDao(), db.placeListDao(), db.tripPlaceDao(), db.scheduleDao(), db.trafficLegDao(),
        )
        val lists = ListRepositoryImpl(db, db.listDao(), db.placeListDao())
        val categories = CategoryRepositoryImpl(db, db.categoryDao(), db.placeDao())
        val context = instrumentation.targetContext
        val vm = SearchViewModel(
            places, lists, categories,
            RegionHealer(db.placeDao(), context, CoroutineScope(Dispatchers.Unconfined)),
            context,
        )
        viewModel = vm
        compose.setContent {
            MaterialTheme {
                AddPointScreen(
                    item = item,
                    presetName = presetName,
                    viewModel = vm,
                    draftColorFlow = draftColor,
                    onConsumeDraftColor = {},
                    onPickDraftColor = {},
                    onClose = {},
                    onAdded = {},
                )
            }
        }
    }
}
