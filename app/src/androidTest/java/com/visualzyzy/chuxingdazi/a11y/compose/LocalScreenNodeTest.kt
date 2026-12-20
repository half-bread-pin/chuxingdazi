package com.visualzyzy.chuxingdazi.a11y.compose

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.visualzyzy.chuxingdazi.a11y.nodes.LocalPlaceNodes
import com.visualzyzy.chuxingdazi.a11y.nodes.NodeSelector
import com.visualzyzy.chuxingdazi.a11y.nodes.StandardNodes
import com.visualzyzy.chuxingdazi.a11y.nodes.changeAndCheckPlace
import com.visualzyzy.chuxingdazi.a11y.nodes.createRenameAndMoveList
import com.visualzyzy.chuxingdazi.a11y.nodes.readSameNamePlace
import com.visualzyzy.chuxingdazi.data.db.ChuxingdaziDatabase
import com.visualzyzy.chuxingdazi.data.db.entity.PlaceEntity
import com.visualzyzy.chuxingdazi.data.db.entity.TripEntity
import com.visualzyzy.chuxingdazi.data.repo.BuiltinCategories
import com.visualzyzy.chuxingdazi.data.repo.CategoryRepositoryImpl
import com.visualzyzy.chuxingdazi.data.repo.ListRepositoryImpl
import com.visualzyzy.chuxingdazi.data.repo.PackingRepositoryImpl
import com.visualzyzy.chuxingdazi.data.repo.PlaceRepositoryImpl
import com.visualzyzy.chuxingdazi.data.repo.TripRepositoryImpl
import com.visualzyzy.chuxingdazi.ui.list.ListsScreen
import com.visualzyzy.chuxingdazi.ui.list.ListsViewModel
import com.visualzyzy.chuxingdazi.ui.markers.MarkerManageScreen
import com.visualzyzy.chuxingdazi.ui.markers.MarkerManageViewModel
import com.visualzyzy.chuxingdazi.ui.packing.PackingListScreen
import com.visualzyzy.chuxingdazi.ui.packing.PackingListViewModel
import com.visualzyzy.chuxingdazi.ui.place.EditPlaceScreen
import com.visualzyzy.chuxingdazi.ui.place.EditPlaceViewModel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/** 页面级验证使用独立内存库，所有业务操作经可见的标准节点完成。 */
class LocalScreenNodeTest {
    @get:Rule val compose = createComposeRule()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val nodes by lazy { StandardNodes(instrumentation.uiAutomation, instrumentation.targetContext.packageName, compose::waitForIdle) }
    private lateinit var db: ChuxingdaziDatabase
    private val lists by lazy { ListRepositoryImpl(db, db.listDao(), db.placeListDao()) }
    private val name = "虚构星桥展馆"
    private val address = "虚构云雀路十一号"
    private val otherAddress = "虚构绒云路二十一号"
    private val list = "虚构星桥清单"

    @Before fun prepare() {
        db = Room.inMemoryDatabaseBuilder(instrumentation.targetContext, ChuxingdaziDatabase::class.java).build()
        runBlocking {
            db.categoryDao().insertIgnore(BuiltinCategories.entities(0L))
            val first = PlaceEntity(
                id = "a", name = name, address = address, lat = 30.2, lng = 120.1, categoryId = "other",
                iconKey = null, color = null, note = "门口集合", source = PlaceEntity.SOURCE_MANUAL,
                poiUid = null, createdAt = 1L, updatedAt = 1L,
            )
            db.placeDao().insert(first)
            db.placeDao().insert(first.copy(id = "b", address = otherAddress, lat = 30.3))
            lists.addPlace(first.id, lists.create(list, null).id)
            db.tripDao().insert(TripEntity("trip", "虚构行程", "2030-05-01", "2030-05-02", 1L, 1L))
        }
    }

    @After fun finish() {
        if (::db.isInitialized) db.close()
    }

    @Composable
    private inline fun <reified VM : ViewModel> Screen(
        crossinline create: () -> VM,
        noinline content: @Composable (VM) -> Unit,
    ) {
        val owner = remember { object : ViewModelStoreOwner { override val viewModelStore = ViewModelStore() } }
        DisposableEffect(owner) { onDispose { owner.viewModelStore.clear() } }
        CompositionLocalProvider(LocalViewModelStoreOwner provides owner) {
            val model = viewModel<VM> { create() }
            MaterialTheme { content(model) }
        }
    }

    private fun openMarkers() {
        val places = PlaceRepositoryImpl(db, db.placeDao(), db.placeListDao(), db.tripPlaceDao(), db.scheduleDao(), db.trafficLegDao())
        val categories = CategoryRepositoryImpl(db, db.categoryDao(), db.placeDao())
        compose.setContent {
            var editing by remember { mutableStateOf<String?>(null) }
            val id = editing
            if (id == null) {
                Screen({ MarkerManageViewModel(places, lists, categories) }) {
                    MarkerManageScreen(onClose = {}, onEditPlace = { editing = it }, viewModel = it)
                }
            } else {
                Screen({ EditPlaceViewModel(SavedStateHandle(mapOf("placeId" to id)), places, categories, lists) }) {
                    EditPlaceScreen(onClose = { editing = null }, onAdjustCoords = {})
                }
            }
        }
        LocalPlaceNodes(nodes).awaitMarkerManagement()
    }

    @Test fun selectsOneOfTwoSameNamePlaces() {
        openMarkers()
        nodes.readSameNamePlace(name, address, otherAddress, "其他", list, false)
    }

    @Test fun savesAndReopensTheRightPlace() {
        openMarkers()
        nodes.changeAndCheckPlace(name, address, list, "门口集合", "西门集合")
    }

    @Test fun createsRenamesAndMovesOneList() {
        compose.setContent {
            Screen({ ListsViewModel(lists) }) { ListsScreen(onClose = {}) }
        }
        nodes.createRenameAndMoveList(list, "虚构新清单", "虚构改名清单")
    }

    @Test fun addsChecksAndCancelsDeletingOneItem() {
        compose.setContent {
            Screen({
                PackingListViewModel(
                    SavedStateHandle(mapOf("tripId" to "trip")), PackingRepositoryImpl(db, db.packingDao()),
                    TripRepositoryImpl(db, db.tripDao(), db.tripPlaceDao(), db.scheduleDao(), db.placeDao()),
                )
            }) { PackingListScreen(onClose = {}, viewModel = it) }
        }
        nodes.awaitVisible("核对物资输入标签", NodeSelector(label = "物资名称"))
        val field = NodeSelector(editable = true)
        nodes.setText("填写物资名称", field, "虚构水杯")
        nodes.awaitVisible("核对物资名称", field.copy(text = "虚构水杯"))
        nodes.click("添加物资", NodeSelector(text = "＋ 添加"))
        val action = "确认 虚构水杯"
        nodes.checked("新增物资未确认", action, expected = false)
        nodes.click("勾选物资", NodeSelector(label = action))
        nodes.checked("物资已确认", action, expected = true)
        nodes.awaitVisible("核对准备进度", NodeSelector(text = "全部物资已确认，旅途中也可随时补充和核对"))
        nodes.click("查看删除确认", NodeSelector(label = "删除 虚构水杯"))
        nodes.awaitVisible("核对删除目标", NodeSelector(labelPattern = Regex("确定从行程的物资清单中删除.*虚构水杯")))
        nodes.click("取消删除", NodeSelector(text = "取消"))
        nodes.checked("取消后物资仍在", action, expected = true)
    }
}
