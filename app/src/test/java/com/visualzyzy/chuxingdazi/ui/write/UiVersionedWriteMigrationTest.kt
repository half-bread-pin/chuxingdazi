package com.visualzyzy.chuxingdazi.ui.write

import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.visualzyzy.chuxingdazi.data.db.ChuxingdaziDatabase
import com.visualzyzy.chuxingdazi.data.db.TestDb
import com.visualzyzy.chuxingdazi.data.db.entity.ListEntity
import com.visualzyzy.chuxingdazi.data.db.entity.PackingItemEntity
import com.visualzyzy.chuxingdazi.data.db.entity.PlaceEntity
import com.visualzyzy.chuxingdazi.data.region.DistrictRepository
import com.visualzyzy.chuxingdazi.data.repo.CategoryRepositoryImpl
import com.visualzyzy.chuxingdazi.data.repo.ListRepository
import com.visualzyzy.chuxingdazi.data.repo.ListRepositoryImpl
import com.visualzyzy.chuxingdazi.data.repo.PackingRepository
import com.visualzyzy.chuxingdazi.data.repo.PackingRepositoryImpl
import com.visualzyzy.chuxingdazi.data.repo.PlaceRepository
import com.visualzyzy.chuxingdazi.data.repo.PlaceRepositoryImpl
import com.visualzyzy.chuxingdazi.data.repo.RegionHealer
import com.visualzyzy.chuxingdazi.data.repo.TripRepositoryImpl
import com.visualzyzy.chuxingdazi.data.repo.VersionConflictException
import com.visualzyzy.chuxingdazi.ui.common.RenameResult
import com.visualzyzy.chuxingdazi.ui.list.ListsViewModel
import com.visualzyzy.chuxingdazi.ui.map.MapViewModel
import com.visualzyzy.chuxingdazi.ui.markers.MarkerManageViewModel
import com.visualzyzy.chuxingdazi.ui.packing.PackingListViewModel
import com.visualzyzy.chuxingdazi.ui.pick.PickPlaceViewModel
import com.visualzyzy.chuxingdazi.ui.place.EditPlaceViewModel
import com.visualzyzy.chuxingdazi.ui.place.PlaceListChange
import com.visualzyzy.chuxingdazi.ui.place.PlaceSaveState
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
 * UI 写入路径迁移回归：点位编辑/到访切换/清单改名/物资勾选都经 *Versioned 入库。
 *
 * 选 ViewModel 级而非只做 Repository 级断言的原因：本任务的风险点是“UI 是否还绕过版本方法
 * 直接写”；只有把真实 VM 接上真实 Repository 才能证明迁移生效，并断言用户可见结果（版本推进、
 * 字段落库、冲突提示且不覆盖）。
 *
 * 冲突分支两种触发方式：表单打开之后被另一端改过（直接改库再保存）；“读版本之后、事务写入
 * 之前”被插入（委托 + 在写之前抢先落一次外部写入的仓库替身，单线程测试无法自然复现）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class UiVersionedWriteMigrationTest {

    private lateinit var db: ChuxingdaziDatabase
    private lateinit var places: PlaceRepositoryImpl
    private lateinit var lists: ListRepositoryImpl
    private lateinit var packing: PackingRepositoryImpl

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        db = TestDb.create()
        places = PlaceRepositoryImpl(
            db, db.placeDao(), db.placeListDao(), db.tripPlaceDao(), db.scheduleDao(), db.trafficLegDao(),
        )
        lists = ListRepositoryImpl(db, db.listDao(), db.placeListDao())
        packing = PackingRepositoryImpl(db, db.packingDao())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        TestDb.closeDb(db)
    }

    /** 等真实线程上的 Room 写入完成（查询执行器是独立线程，虚拟时间推不动）。 */
    private suspend fun awaitUntil(timeoutMs: Long = 5_000, block: suspend () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (block()) return
            kotlinx.coroutines.delay(10)
        }
        fail("等待条件超时")
    }

    private fun editPlaceViewModel(conflicts: Boolean = false): EditPlaceViewModel {
        val repo: PlaceRepository =
            if (conflicts) ConcurrentlyModifiedPlace(places, db) else places
        return EditPlaceViewModel(
            SavedStateHandle(mapOf("placeId" to "p1")),
            repo,
            CategoryRepositoryImpl(db, db.categoryDao(), db.placeDao()),
            lists,
        )
    }

    private fun packingViewModel(): PackingListViewModel = PackingListViewModel(
        SavedStateHandle(mapOf("tripId" to "t1")),
        packing,
        TripRepositoryImpl(db, db.tripDao(), db.tripPlaceDao(), db.scheduleDao(), db.placeDao()),
    )

    @Test
    fun `S08 保存点位经 updateVersioned 落库并推进版本`() = runBlocking {
        db.placeDao().insert(TestDb.place("p1", "西湖"))
        val before = db.placeDao().getById("p1")!!.updatedAt
        var saved = false

        editPlaceViewModel().save(
            name = "西湖新名",
            categoryId = "other",
            note = "新备注",
            fieldValuesJson = "{}",
            iconKey = null,
            visited = true,
            selectedListIds = emptySet(),
            originalListIds = emptySet(),
            onSaved = { saved = true },
        )
        awaitUntil { saved }

        val after = db.placeDao().getById("p1")!!
        assertEquals("西湖新名", after.name)
        assertEquals("新备注", after.note)
        assertTrue(after.visited)
        assertNotNull(after.visitedAt)
        assertTrue("版本必须推进", after.updatedAt > before)
    }

    @Test
    fun `S08 表单打开期间点位被改过时保存报冲突且不覆盖`() = runBlocking {
        db.placeDao().insert(TestDb.place("p1", "西湖"))
        var saved = false
        val vm = editPlaceViewModel()
        val loaded = db.placeDao().getById("p1")!!
        vm.onFormLoaded(loaded)

        // 表单打开之后、点保存之前，另一端改了表单负责的字段并推进版本
        db.placeDao().update(loaded.copy(note = "外部写入", updatedAt = loaded.updatedAt + 1))
        val externalVersion = db.placeDao().getById("p1")!!.updatedAt

        val message = CompletableDeferred<String>()
        val job = CoroutineScope(Dispatchers.Unconfined).launch {
            vm.writeEvents.collect { message.complete(it) }
        }

        vm.save(
            name = "用户改的名",
            categoryId = "other",
            note = "用户备注",
            fieldValuesJson = "{}",
            iconKey = null,
            visited = false,
            selectedListIds = emptySet(),
            originalListIds = emptySet(),
            onSaved = { saved = true },
        )
        val text = withTimeout(5_000) { message.await() }
        job.cancel()

        assertTrue(text.contains("其他操作修改"))
        assertFalse("冲突时不能走保存成功回调（不关闭页面）", saved)
        val row = db.placeDao().getById("p1")!!
        assertEquals("外部写入", row.note)
        assertEquals("西湖", row.name)
        assertEquals("外部写入的那一版保持不动", externalVersion, row.updatedAt)
    }

    @Test
    fun `S08 冲突后基线保持不变 再次保存仍冲突且不写入`() = runBlocking {
        db.placeDao().insert(TestDb.place("p1", "西湖"))
        var saved = false
        val vm = editPlaceViewModel()
        val loaded = db.placeDao().getById("p1")!!
        vm.onFormLoaded(loaded)

        // 表单打开期间另一端改了表单字段并推进版本
        db.placeDao().update(loaded.copy(note = "外部写入", updatedAt = loaded.updatedAt + 1))
        val externalVersion = db.placeDao().getById("p1")!!.updatedAt

        val messages = CopyOnWriteArrayList<String>()
        val job = CoroutineScope(Dispatchers.Unconfined).launch {
            vm.writeEvents.collect { messages += it }
        }
        repeat(2) { attempt ->
            vm.save(
                name = "用户改的名",
                categoryId = "other",
                note = "用户备注",
                fieldValuesJson = "{}",
                iconKey = null,
                visited = true,
                selectedListIds = emptySet(),
                originalListIds = emptySet(),
                onSaved = { saved = true },
            )
            awaitUntil { messages.size == attempt + 1 }
            val text = messages.last()
            assertTrue("第 ${attempt + 1} 次保存应提示被其他操作修改：$text", text.contains("其他操作修改"))
            assertTrue(
                "提示应说明本次未保存并需重新进入：$text",
                text.contains("本次未保存") && text.contains("重新进入"),
            )
            assertFalse("冲突时不能走保存成功回调", saved)
        }
        job.cancel()

        val row = db.placeDao().getById("p1")!!
        assertEquals("外部写入", row.note)
        assertEquals("西湖", row.name)
        assertEquals("外部写入的那一版保持不动", externalVersion, row.updatedAt)
        assertFalse(saved)
    }

    @Test
    fun `S08 冲突后重新装载表单可再次保存成功`() = runBlocking {
        db.placeDao().insert(TestDb.place("p1", "西湖"))
        var saved = false
        val vm = editPlaceViewModel()
        val loaded = db.placeDao().getById("p1")!!
        vm.onFormLoaded(loaded)

        // 表单打开期间另一端改了表单字段并推进版本
        db.placeDao().update(loaded.copy(note = "外部写入", updatedAt = loaded.updatedAt + 1))

        val firstMessage = CompletableDeferred<String>()
        val job = CoroutineScope(Dispatchers.Unconfined).launch {
            vm.writeEvents.collect { firstMessage.complete(it) }
        }
        vm.save(
            name = "用户改的名",
            categoryId = "other",
            note = "用户备注",
            fieldValuesJson = "{}",
            iconKey = null,
            visited = true,
            selectedListIds = emptySet(),
            originalListIds = emptySet(),
            onSaved = { saved = true },
        )
        assertTrue(withTimeout(5_000) { firstMessage.await() }.contains("其他操作修改"))
        assertFalse(saved)
        job.cancel()

        // 重新进入页面装载最新表单建立新基线，再次保存成功写入
        vm.onFormLoaded(db.placeDao().getById("p1")!!)
        vm.save(
            name = "用户改的名",
            categoryId = "other",
            note = "用户备注",
            fieldValuesJson = "{}",
            iconKey = null,
            visited = true,
            selectedListIds = emptySet(),
            originalListIds = emptySet(),
            onSaved = { saved = true },
        )
        awaitUntil { saved }

        val row = db.placeDao().getById("p1")!!
        assertEquals("用户改的名", row.name)
        assertEquals("用户备注", row.note)
        assertTrue(row.visited)
        assertTrue("版本必须推进", row.updatedAt > loaded.updatedAt + 1)
    }

    @Test
    fun `S08 改名撞同名同坐标点位时提示且不崩溃不关闭页面`() = runBlocking {
        db.placeDao().insert(TestDb.place("p1", "西湖"))
        db.placeDao().insert(TestDb.place("p2", "西湖二号"))
        var saved = false
        val vm = editPlaceViewModel()
        vm.onFormLoaded(db.placeDao().getById("p1")!!)

        val message = CompletableDeferred<String>()
        val job = CoroutineScope(Dispatchers.Unconfined).launch {
            vm.writeEvents.collect { message.complete(it) }
        }
        // 同坐标、同名称 → 唯一约束冲突（DuplicatePlaceException）
        vm.save(
            name = "西湖二号",
            categoryId = "other",
            note = null,
            fieldValuesJson = "{}",
            iconKey = null,
            visited = false,
            selectedListIds = emptySet(),
            originalListIds = emptySet(),
            onSaved = { saved = true },
        )
        val text = withTimeout(5_000) { message.await() }
        job.cancel()

        assertTrue(text.contains("同名"))
        assertFalse("冲突时不能走保存成功回调（不关闭页面）", saved)
        assertEquals("西湖", db.placeDao().getById("p1")!!.name)
    }

    @Test
    fun `S08 点位已被删除时保存提示且不崩溃`() = runBlocking {
        db.placeDao().insert(TestDb.place("p1", "西湖"))
        var saved = false
        val vm = editPlaceViewModel()
        vm.onFormLoaded(db.placeDao().getById("p1")!!)
        db.placeDao().deleteById("p1")

        val message = CompletableDeferred<String>()
        val job = CoroutineScope(Dispatchers.Unconfined).launch {
            vm.writeEvents.collect { message.complete(it) }
        }
        vm.save(
            name = "用户改的名",
            categoryId = "other",
            note = null,
            fieldValuesJson = "{}",
            iconKey = null,
            visited = false,
            selectedListIds = emptySet(),
            originalListIds = emptySet(),
            onSaved = { saved = true },
        )
        val text = withTimeout(5_000) { message.await() }
        job.cancel()

        assertTrue(text.contains("删除"))
        assertFalse(saved)
    }

    @Test
    fun `S08 表单打开期间只调整过坐标时保存不报冲突`() = runBlocking {
        db.placeDao().insert(TestDb.place("p1", "西湖"))
        var saved = false
        val vm = editPlaceViewModel()
        val loaded = db.placeDao().getById("p1")!!
        vm.onFormLoaded(loaded)

        // S06「调整」坐标：只改表单之外的字段并推进版本
        places.updateVersioned("p1", loaded.updatedAt) {
            it.copy(lat = 30.1, lng = 120.2, address = "新地址")
        }

        vm.save(
            name = "西湖新名",
            categoryId = "other",
            note = "新备注",
            fieldValuesJson = "{}",
            iconKey = null,
            visited = true,
            selectedListIds = emptySet(),
            originalListIds = emptySet(),
            onSaved = { saved = true },
        )
        awaitUntil { saved }

        val after = db.placeDao().getById("p1")!!
        assertEquals("西湖新名", after.name)
        assertEquals("新备注", after.note)
        assertEquals("表单之外的字段保留调整结果", "新地址", after.address)
        assertEquals(30.1, after.lat, 0.0)
    }

    @Test
    fun `S08 写入事务内被抢先修改时给提示且不覆盖`() = runBlocking {
        db.placeDao().insert(TestDb.place("p1", "西湖"))
        var saved = false
        val vm = editPlaceViewModel(conflicts = true)
        val message = CompletableDeferred<String>()
        val job = CoroutineScope(Dispatchers.Unconfined).launch {
            vm.writeEvents.collect { message.complete(it) }
        }

        vm.save(
            name = "用户改的名",
            categoryId = "other",
            note = "用户备注",
            fieldValuesJson = "{}",
            iconKey = null,
            visited = false,
            selectedListIds = emptySet(),
            originalListIds = emptySet(),
            onSaved = { saved = true },
        )
        val text = withTimeout(5_000) { message.await() }
        job.cancel()

        assertTrue(text.contains("其他操作修改"))
        assertFalse("冲突时不能走保存成功回调（不关闭页面）", saved)
        val row = db.placeDao().getById("p1")!!
        assertEquals("外部写入", row.note)
        assertEquals("西湖", row.name)
    }

    @Test
    fun `S08 清单关系同步失败时提示且不回调保存成功`() = runBlocking {
        db.placeDao().insert(TestDb.place("p1", "西湖"))
        val list = lists.create("杭州必吃", null)
        var saved = false
        val vm = EditPlaceViewModel(
            SavedStateHandle(mapOf("placeId" to "p1")),
            places,
            CategoryRepositoryImpl(db, db.categoryDao(), db.placeDao()),
            FailingAddPlaceListRepository(lists),
        )
        vm.onFormLoaded(db.placeDao().getById("p1")!!)

        val message = CompletableDeferred<String>()
        val job = CoroutineScope(Dispatchers.Unconfined).launch {
            vm.writeEvents.collect { message.complete(it) }
        }
        vm.save(
            name = "西湖新名",
            categoryId = "other",
            note = null,
            fieldValuesJson = "{}",
            iconKey = null,
            visited = false,
            selectedListIds = setOf(list.id),
            originalListIds = emptySet(),
            onSaved = { saved = true },
        )
        val text = withTimeout(5_000) { message.await() }
        job.cancel()

        assertTrue(text.contains("清单归属未同步"))
        assertFalse("清单关系未同步时不能走保存成功回调", saved)
        assertEquals("西湖新名", db.placeDao().getById("p1")!!.name)
    }

    @Test
    fun `S08 清单部分失败后重查且只补缺少的关系`() = runBlocking {
        db.placeDao().insert(TestDb.place("p1", "测试地点"))
        val completed = lists.create("已完成清单", null)
        val missing = lists.create("待补清单", null)
        val completedBeforeError = lists.create("已写入但返回失败清单", null)
        val calls = CopyOnWriteArrayList<String>()
        val flakyLists = object : ListRepository by lists {
            override suspend fun addPlace(placeId: String, listId: String) {
                calls += listId
                if (listId == missing.id && calls.count { it == listId } == 1) {
                    error("写入前失败")
                }
                lists.addPlace(placeId, listId)
                if (listId == completedBeforeError.id) error("写入后失败")
            }
        }
        val vm = EditPlaceViewModel(
            SavedStateHandle(mapOf("placeId" to "p1")),
            places,
            CategoryRepositoryImpl(db, db.categoryDao(), db.placeDao()),
            flakyLists,
        )
        vm.onFormLoaded(db.placeDao().getById("p1")!!)
        val saveFinished = CompletableDeferred<Unit>()
        val selected = setOf(completed.id, missing.id, completedBeforeError.id)
        val save = {
            vm.save(
                name = "测试地点新名",
                categoryId = "other",
                note = "测试备注",
                fieldValuesJson = "{}",
                iconKey = null,
                visited = true,
                selectedListIds = selected,
                originalListIds = emptySet(),
                onSaved = { saveFinished.complete(Unit) },
            )
        }
        save()
        save()
        awaitUntil { vm.saveState.value is PlaceSaveState.ListsPending }

        val pending = vm.saveState.value as PlaceSaveState.ListsPending
        assertEquals(listOf(PlaceListChange(completed.id, add = true)), pending.completed)
        assertEquals(listOf(missing.id, completedBeforeError.id), pending.remaining.map { it.listId })
        assertEquals(listOf(completed.id, missing.id, completedBeforeError.id), calls.toList())
        assertFalse(saveFinished.isCompleted)
        val savedVersion = db.placeDao().getById("p1")!!.updatedAt

        vm.retryLists { saveFinished.complete(Unit) }
        vm.retryLists { saveFinished.complete(Unit) }
        withTimeout(5_000) { saveFinished.await() }

        assertEquals(savedVersion, db.placeDao().getById("p1")!!.updatedAt)
        assertEquals(selected, places.listsOfPlace("p1").map { it.id }.toSet())
        assertEquals(listOf(completed.id, missing.id, completedBeforeError.id, missing.id), calls.toList())
    }

    @Test
    fun `S07 到访切换经 updateVersioned 推进版本并记录到访时间`() = runBlocking {
        db.placeDao().insert(TestDb.place("p1", "西湖"))
        val before = db.placeDao().getById("p1")!!.updatedAt
        val vm = MapViewModel(
            places,
            CategoryRepositoryImpl(db, db.categoryDao(), db.placeDao()),
            lists,
            TripRepositoryImpl(db, db.tripDao(), db.tripPlaceDao(), db.scheduleDao(), db.placeDao()),
            RegionHealer(db.placeDao(), ApplicationProvider.getApplicationContext(), CoroutineScope(Dispatchers.Unconfined)),
            DistrictRepository(ApplicationProvider.getApplicationContext(), db.districtDao()),
            ApplicationProvider.getApplicationContext(),
        )

        vm.toggleVisited(db.placeDao().getById("p1")!!)
        awaitUntil { db.placeDao().getById("p1")!!.visited }

        val after = db.placeDao().getById("p1")!!
        assertNotNull(after.visitedAt)
        assertTrue("版本必须推进", after.updatedAt > before)
    }

    @Test
    fun `标记管理改名换分类设图标到访都推进版本`() = runBlocking {
        db.placeDao().insert(TestDb.place("p1", "西湖"))
        val vm = MarkerManageViewModel(
            places,
            lists,
            CategoryRepositoryImpl(db, db.categoryDao(), db.placeDao()),
        )
        val v0 = db.placeDao().getById("p1")!!.updatedAt

        vm.rename("p1", "新西湖")
        awaitUntil { db.placeDao().getById("p1")!!.name == "新西湖" }
        val v1 = db.placeDao().getById("p1")!!.updatedAt
        assertTrue(v1 > v0)

        vm.changeCategory("p1", "other")
        awaitUntil { db.placeDao().getById("p1")!!.updatedAt > v1 }
        val v2 = db.placeDao().getById("p1")!!.updatedAt
        assertTrue(v2 > v1)

        vm.setIcon("p1", "ic_test")
        awaitUntil { db.placeDao().getById("p1")!!.iconKey == "ic_test" }
        val v3 = db.placeDao().getById("p1")!!.updatedAt
        assertTrue(v3 > v2)

        vm.setVisited("p1", true)
        awaitUntil { db.placeDao().getById("p1")!!.visited }
        assertTrue(db.placeDao().getById("p1")!!.updatedAt > v3)
    }

    @Test
    fun `S06 调整坐标经 updateVersioned 推进版本`() = runBlocking {
        db.placeDao().insert(TestDb.place("p1", "西湖"))
        val before = db.placeDao().getById("p1")!!.updatedAt
        val vm = PickPlaceViewModel(
            places,
            CategoryRepositoryImpl(db, db.categoryDao(), db.placeDao()),
            lists,
            RegionHealer(db.placeDao(), ApplicationProvider.getApplicationContext(), CoroutineScope(Dispatchers.Unconfined)),
        )

        vm.updateCoords("p1", 30.1, 120.2, "新地址")
        awaitUntil { db.placeDao().getById("p1")!!.lat == 30.1 }

        val after = db.placeDao().getById("p1")!!
        assertEquals("新地址", after.address)
        assertTrue("版本必须推进", after.updatedAt > before)
    }

    @Test
    fun `S27 清单改名经 renameVersioned 推进版本且重名仍按原语义提示`() = runBlocking {
        val list = lists.create("杭州必吃", null)
        val before = db.listDao().getById(list.id)!!.updatedAt
        val vm = ListsViewModel(lists)

        assertEquals(RenameResult.Success, vm.rename(list, "杭州美食"))
        val renamed = db.listDao().getById(list.id)!!
        assertEquals("杭州美食", renamed.name)
        assertTrue("版本必须推进", renamed.updatedAt > before)

        lists.create("重名清单", null)
        assertEquals(RenameResult.DuplicateName, vm.rename(renamed, "重名清单"))
        assertEquals("杭州美食", db.listDao().getById(list.id)!!.name)
    }

    @Test
    fun `S27 清单改名被抢先修改时给出冲突结果且不覆盖`() = runBlocking {
        val list = lists.create("杭州必吃", null)
        val vm = ListsViewModel(ConcurrentlyModifiedLists(lists, db))

        assertEquals(RenameResult.NameChanged("外部名字"), vm.rename(list, "用户改的名"))
        assertEquals("外部名字", db.listDao().getById(list.id)!!.name)
    }

    @Test
    fun `S27 清单打开改名后被删除时返回不存在`() = runBlocking {
        val list = lists.create("杭州必吃", null)
        val vm = ListsViewModel(DeletedBeforeRenameLists(lists, db))

        assertEquals(RenameResult.NotFound, vm.rename(list, "用户改的名"))
        assertEquals(null, db.listDao().getById(list.id))
    }

    @Test
    fun `S32 物资勾选逐条推进版本且连续勾选互不冲突`() = runBlocking {
        db.tripDao().insert(TestDb.trip("t1", "行一"))
        val a = packing.addItem("t1", "雨伞")!!
        val b = packing.addItem("t1", "充电器")!!
        val c = packing.addItem("t1", "相机")!!
        val before = listOf(a, b, c).associate { it.id to it.updatedAt }
        val vm = packingViewModel()

        listOf(a, b, c).forEach { vm.setDone(it, true) }
        awaitUntil {
            listOf(a, b, c).all { packing.getById(it.id)?.isDone == true }
        }

        listOf(a, b, c).forEach { item ->
            val row = packing.getById(item.id)!!
            assertTrue("每条各用自己的版本，互不冲突", row.updatedAt > before.getValue(item.id))
        }
    }

    @Test
    fun `S32 物资勾选被抢先修改时给提示且不覆盖`() = runBlocking {
        db.tripDao().insert(TestDb.trip("t1", "行一"))
        val item = packing.addItem("t1", "雨伞")!!
        val vm = PackingListViewModel(
            SavedStateHandle(mapOf("tripId" to "t1")),
            ConcurrentlyModifiedPacking(packing, db),
            TripRepositoryImpl(db, db.tripDao(), db.tripPlaceDao(), db.scheduleDao(), db.placeDao()),
        )
        val message = CompletableDeferred<String>()
        val job = CoroutineScope(Dispatchers.Unconfined).launch {
            vm.events.collect { message.complete(it) }
        }

        vm.setDone(item, true)
        val text = withTimeout(5_000) { message.await() }
        job.cancel()

        assertTrue(text.contains("其他操作修改"))
        val row = packing.getById(item.id)!!
        assertFalse("冲突时不能写入本次勾选", row.isDone)
        assertEquals("只保留抢先写入的那一版，未再推进", item.updatedAt + 1, row.updatedAt)
    }

    @Test
    fun `标记管理写操作取消时向上传播且不提示失败`() = runBlocking {
        db.placeDao().insert(TestDb.place("p1", "西湖"))
        val original = db.placeDao().getById("p1")!!
        val cancellingLists = CancellingWriteListRepository(lists)
        val vm = MarkerManageViewModel(
            CancellingWritePlaceRepository(places, original),
            cancellingLists,
            CategoryRepositoryImpl(db, db.categoryDao(), db.placeDao()),
        )

        vm.setPlaceLists("p1", setOf("old"), setOf("l1", "l2"))
        vm.rename("p1", "新西湖")
        vm.changeCategory("p1", "other")
        vm.setIcon("p1", "ic_test")
        vm.setVisited("p1", true)
        vm.deletePlace("p1")

        assertTrue("取消异常不得被当作业务失败提示：${vm.message.value}", vm.message.value == null)
        assertEquals(
            "取消应中止同一协程内的后续写入：${cancellingLists.addCalls}",
            listOf("p1:l1"),
            cancellingLists.addCalls,
        )
        assertTrue(
            "取消后不应继续执行后续移除：${cancellingLists.removeCalls}",
            cancellingLists.removeCalls.isEmpty(),
        )
        assertEquals(original, db.placeDao().getById("p1"))
    }

    @Test
    fun `物资写操作取消时向上传播且不提示失败`() = runBlocking {
        db.tripDao().insert(TestDb.trip("t1", "行一"))
        val item = packing.addItem("t1", "雨伞")!!
        val tripRepo = TripRepositoryImpl(db, db.tripDao(), db.tripPlaceDao(), db.scheduleDao(), db.placeDao())
        val events = CopyOnWriteArrayList<String>()
        val vm = PackingListViewModel(
            SavedStateHandle(mapOf("tripId" to "t1")),
            CancellingWritePackingRepository(packing, item),
            tripRepo,
        )
        val job = CoroutineScope(Dispatchers.Unconfined).launch {
            vm.events.collect { events += it }
        }
        vm.addItem("充电器")
        vm.setDone(item, true)
        vm.deleteItem(item)
        job.cancel()

        assertTrue("取消异常不得被当作业务失败提示：$events", events.isEmpty())
        assertNull("取消后不应记录新增成功", vm.addedId.value)
        assertTrue("取消后不应发布删除撤销条", vm.undo.value == null)
        val untouched = packing.getById(item.id)!!
        assertEquals("雨伞", untouched.name)
        assertFalse(untouched.isDone)

        // 删除成功后撤销被取消：同样不提示失败
        val undoEvents = CopyOnWriteArrayList<String>()
        val undoVm = PackingListViewModel(
            SavedStateHandle(mapOf("tripId" to "t1")),
            CancellingRestorePackingRepository(packing),
            tripRepo,
        )
        val undoJob = CoroutineScope(Dispatchers.Unconfined).launch {
            undoVm.events.collect { undoEvents += it }
        }
        undoVm.deleteItem(item)
        awaitUntil { undoVm.undo.value != null }
        undoVm.undoDelete()
        undoJob.cancel()

        assertTrue("取消异常不得被当作业务失败提示：$undoEvents", undoEvents.isEmpty())
        assertTrue("取消后不得恢复条目", packing.getById(item.id) == null)
    }
}

/** 模拟挂起写入遇到协程取消：写入口直接抛 CancellationException，验证不会被当成业务失败吞掉。 */
private class CancellingWritePlaceRepository(
    private val delegate: PlaceRepository,
    private val place: PlaceEntity,
) : PlaceRepository by delegate {
    override suspend fun getById(id: String): PlaceEntity? = place

    override suspend fun updateVersioned(
        placeId: String,
        expectedUpdatedAt: Long,
        mutate: (PlaceEntity) -> PlaceEntity,
    ): PlaceEntity = throw CancellationException("cancelled")

    override suspend fun delete(placeId: String) {
        throw CancellationException("cancelled")
    }
}

private class CancellingWriteListRepository(
    private val delegate: ListRepository,
) : ListRepository by delegate {
    val addCalls = CopyOnWriteArrayList<String>()
    val removeCalls = CopyOnWriteArrayList<String>()

    override suspend fun addPlace(placeId: String, listId: String) {
        addCalls += "$placeId:$listId"
        throw CancellationException("cancelled")
    }

    override suspend fun removePlace(placeId: String, listId: String) {
        removeCalls += "$placeId:$listId"
        throw CancellationException("cancelled")
    }
}

private class CancellingWritePackingRepository(
    private val delegate: PackingRepository,
    private val item: PackingItemEntity,
) : PackingRepository by delegate {
    override suspend fun getById(id: String): PackingItemEntity? = item

    override suspend fun addItem(tripId: String, rawName: String): PackingItemEntity? =
        throw CancellationException("cancelled")

    override suspend fun setDoneVersioned(
        itemId: String,
        expectedUpdatedAt: Long,
        done: Boolean,
    ): PackingItemEntity = throw CancellationException("cancelled")

    override suspend fun packingItemDeleteVersioned(
        tripId: String,
        itemId: String,
        expectedUpdatedAt: Long,
    ): PackingItemEntity = throw CancellationException("cancelled")
}

private class CancellingRestorePackingRepository(
    private val delegate: PackingRepository,
) : PackingRepository by delegate {
    override suspend fun restoreItem(item: PackingItemEntity) {
        throw CancellationException("cancelled")
    }
}

/** 模拟“读到版本之后、事务写入之前”另一端抢先改了同一点位：本次写入必须被拒绝。 */
private class ConcurrentlyModifiedPlace(
    private val delegate: PlaceRepository,
    private val db: ChuxingdaziDatabase,
) : PlaceRepository by delegate {
    override suspend fun updateVersioned(
        placeId: String,
        expectedUpdatedAt: Long,
        mutate: (PlaceEntity) -> PlaceEntity,
    ): PlaceEntity {
        val current = db.placeDao().getById(placeId)!!
        db.placeDao().update(current.copy(note = "外部写入", updatedAt = current.updatedAt + 1))
        throw VersionConflictException(expectedUpdatedAt, current.updatedAt + 1)
    }
}

/** 模拟清单关系写入失败（place_list 同步异常）。 */
private class FailingAddPlaceListRepository(
    private val delegate: ListRepository,
) : ListRepository by delegate {
    override suspend fun addPlace(placeId: String, listId: String) {
        throw IllegalStateException("模拟清单关系写入失败")
    }
}

/** 同上，针对清单改名。 */
private class ConcurrentlyModifiedLists(
    private val delegate: ListRepository,
    private val db: ChuxingdaziDatabase,
) : ListRepository by delegate {
    override suspend fun renameVersioned(
        listId: String,
        expectedUpdatedAt: Long,
        newName: String,
    ): ListEntity {
        val current = db.listDao().getById(listId)!!
        db.listDao().update(current.copy(name = "外部名字", updatedAt = current.updatedAt + 1))
        throw VersionConflictException(expectedUpdatedAt, current.updatedAt + 1)
    }
}

/** 模拟“getById 之后、renameVersioned 之前”清单被另一端删除。 */
private class DeletedBeforeRenameLists(
    private val delegate: ListRepository,
    private val db: ChuxingdaziDatabase,
) : ListRepository by delegate {
    override suspend fun renameVersioned(
        listId: String,
        expectedUpdatedAt: Long,
        newName: String,
    ): ListEntity {
        db.listDao().getById(listId)?.let { db.listDao().delete(it) }
        return delegate.renameVersioned(listId, expectedUpdatedAt, newName)
    }
}

/** 同上，针对物资勾选。 */
private class ConcurrentlyModifiedPacking(
    private val delegate: PackingRepository,
    private val db: ChuxingdaziDatabase,
) : PackingRepository by delegate {
    override suspend fun setDoneVersioned(
        itemId: String,
        expectedUpdatedAt: Long,
        done: Boolean,
    ): PackingItemEntity {
        val current = db.packingDao().getById(itemId)!!
        db.packingDao().update(current.copy(isDone = false, updatedAt = current.updatedAt + 1))
        throw VersionConflictException(expectedUpdatedAt, current.updatedAt + 1)
    }
}
