package com.visualzyzy.chuxingdazi.ui.pick

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.test.core.app.ApplicationProvider
import com.visualzyzy.chuxingdazi.data.db.ChuxingdaziDatabase
import com.visualzyzy.chuxingdazi.data.db.TestDb
import com.visualzyzy.chuxingdazi.data.db.entity.PlaceEntity
import com.visualzyzy.chuxingdazi.data.repo.CategoryRepositoryImpl
import com.visualzyzy.chuxingdazi.data.repo.ListRepository
import com.visualzyzy.chuxingdazi.data.repo.ListRepositoryImpl
import com.visualzyzy.chuxingdazi.data.repo.PlaceRepository
import com.visualzyzy.chuxingdazi.data.repo.PlaceRepositoryImpl
import com.visualzyzy.chuxingdazi.data.repo.RegionHealer
import com.visualzyzy.chuxingdazi.data.repo.VersionConflictException
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

/**
 * S06 调整坐标保存：等待写入结果，成功才返回 true；冲突/已删除/同名同坐标都转成提示且返回 false。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class PickPlaceAdjustSaveTest {

    private lateinit var db: ChuxingdaziDatabase
    private lateinit var places: PlaceRepositoryImpl
    private lateinit var lists: ListRepositoryImpl

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        db = TestDb.create()
        places = PlaceRepositoryImpl(
            db, db.placeDao(), db.placeListDao(), db.tripPlaceDao(), db.scheduleDao(), db.trafficLegDao(),
        )
        lists = ListRepositoryImpl(db, db.listDao(), db.placeListDao())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        TestDb.closeDb(db)
    }

    private fun viewModel(repo: PlaceRepository = places): PickPlaceViewModel =
        PickPlaceViewModel(
            repo,
            CategoryRepositoryImpl(db, db.categoryDao(), db.placeDao()),
            lists,
            RegionHealer(db.placeDao(), ApplicationProvider.getApplicationContext(), CoroutineScope(Dispatchers.Unconfined)),
        )

    private suspend fun awaitUntil(timeoutMs: Long = 5_000, block: suspend () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (block()) return
            kotlinx.coroutines.delay(10)
        }
        fail("等待条件超时")
    }

    @Test
    fun `调整坐标写入成功返回 true 并推进版本`() = runBlocking {
        db.placeDao().insert(TestDb.place("p1", "西湖"))
        val before = db.placeDao().getById("p1")!!.updatedAt
        val vm = viewModel()

        val ok = vm.updateCoords("p1", 30.1, 120.2, "新地址")

        assertTrue(ok)
        val after = db.placeDao().getById("p1")!!
        assertEquals(30.1, after.lat, 0.0)
        assertEquals(120.2, after.lng, 0.0)
        assertEquals("新地址", after.address)
        assertTrue(after.updatedAt > before)
    }

    @Test
    fun `调整坐标版本冲突返回 false 发提示且不写入`() = runBlocking {
        val place = TestDb.place("p1", "西湖")
        val vm = viewModel(ConflictPlaceRepository(places))
        val events = CopyOnWriteArrayList<String>()
        val job = CoroutineScope(Dispatchers.Unconfined).launch {
            vm.writeEvents.collect { events += it }
        }

        // 包装仓库模拟读取后、写入前被其他操作改过
        val ok = updateAgainstExisting(vm, place)

        awaitUntil { events.isNotEmpty() }
        job.cancel()
        assertFalse(ok)
        assertTrue(events.first().contains("其他操作修改"))
        assertEquals("位置未被覆盖", 30.256100, db.placeDao().getById("p1")!!.lat, 0.0)
    }

    @Test
    fun `调整坐标点位已删除返回 false 发提示且不崩溃`() = runBlocking {
        val vm = viewModel()
        val events = CopyOnWriteArrayList<String>()
        val job = CoroutineScope(Dispatchers.Unconfined).launch {
            vm.writeEvents.collect { events += it }
        }

        val ok = vm.updateCoords("missing", 30.1, 120.2, "新地址")

        awaitUntil { events.isNotEmpty() }
        job.cancel()
        assertFalse(ok)
        assertTrue(events.first().contains("删除"))
    }

    @Test
    fun `调整坐标写入时点位并发删除抛 IllegalArgumentException 转提示不崩溃`() = runBlocking {
        db.placeDao().insert(TestDb.place("p1", "西湖"))
        val vm = viewModel(DeletedDuringWritePlaceRepository(places))
        val events = CopyOnWriteArrayList<String>()
        val job = CoroutineScope(Dispatchers.Unconfined).launch {
            vm.writeEvents.collect { events += it }
        }

        val ok = vm.updateCoords("p1", 30.1, 120.2, "新地址")

        awaitUntil { events.isNotEmpty() }
        job.cancel()
        assertFalse(ok)
        assertTrue(events.first().contains("删除"))
    }

    @Test
    fun `调整坐标撞同名同坐标其他点位返回 false 发提示不崩溃`() = runBlocking {
        db.placeDao().insert(TestDb.place("p1", "西湖", lat = 30.1, lng = 120.1))
        db.placeDao().insert(TestDb.place("p2", "西湖", lat = 30.2, lng = 120.2))
        val vm = viewModel()
        val events = CopyOnWriteArrayList<String>()
        val job = CoroutineScope(Dispatchers.Unconfined).launch {
            vm.writeEvents.collect { events += it }
        }

        // 把 p1 坐标改到与 p2 完全一致（同名同坐标 → 唯一约束冲突）
        val ok = vm.updateCoords("p1", 30.2, 120.2, "新地址")

        awaitUntil { events.isNotEmpty() }
        job.cancel()
        assertFalse(ok)
        assertTrue(events.first().contains("同名"))
        assertEquals(30.1, db.placeDao().getById("p1")!!.lat, 0.0)
    }

    @Test
    fun `调整坐标提交中重复触发被忽略且完成后恢复可提交`() = runBlocking {
        db.placeDao().insert(TestDb.place("p1", "西湖"))
        val slow = SlowAdjustPlaceRepository(places)
        val vm = viewModel(slow)
        var saved = 0

        vm.saveAdjustedCoords("p1", 30.1, 120.2, "新地址") { saved += 1 }
        assertTrue("提交期间应处于保存中状态", vm.adjustSaving.value)
        vm.saveAdjustedCoords("p1", 30.9, 120.9, "第二次") { saved += 1 }

        awaitUntil { saved == 1 && !vm.adjustSaving.value }
        Thread.sleep(100)

        assertEquals("重复触发不得启动第二次写入", 1, slow.attempts.get())
        assertEquals(1, saved)
        val row = db.placeDao().getById("p1")!!
        assertEquals("新地址", row.address)
        assertEquals(30.1, row.lat, 0.0)
    }

    @Test
    fun `调整坐标失败后恢复可提交并可再次提交成功`() = runBlocking {
        db.placeDao().insert(TestDb.place("p1", "西湖"))
        val repo = FailOncePlaceRepository(places)
        val vm = viewModel(repo)
        val events = CopyOnWriteArrayList<String>()
        val job = CoroutineScope(Dispatchers.Unconfined).launch {
            vm.writeEvents.collect { events += it }
        }
        var saved = 0

        vm.saveAdjustedCoords("p1", 30.1, 120.2, "新地址") { saved += 1 }
        awaitUntil { events.isNotEmpty() && !vm.adjustSaving.value }
        assertEquals(0, saved)
        assertTrue(events.first().contains("其他操作修改"))

        vm.saveAdjustedCoords("p1", 30.1, 120.2, "新地址") { saved += 1 }
        awaitUntil { saved == 1 && !vm.adjustSaving.value }
        job.cancel()
        assertEquals(30.1, db.placeDao().getById("p1")!!.lat, 0.0)
    }

    @Test
    fun `调用方作用域取消不影响调整坐标写入`() = runBlocking {
        db.placeDao().insert(TestDb.place("p1", "西湖"))
        val slow = SlowAdjustPlaceRepository(places)
        val vm = viewModel(slow)
        var saved = 0
        val caller = CoroutineScope(Job() + Dispatchers.Unconfined)

        caller.launch {
            vm.saveAdjustedCoords("p1", 30.1, 120.2, "新地址") { saved += 1 }
        }
        caller.cancel()

        awaitUntil { saved == 1 && !vm.adjustSaving.value }
        assertEquals(30.1, db.placeDao().getById("p1")!!.lat, 0.0)
    }

    @Test
    fun `保存成功置位 adjustSaved 并在消费后复位`() = runBlocking {
        db.placeDao().insert(TestDb.place("p1", "西湖"))
        val vm = viewModel()

        vm.saveAdjustedCoords("p1", 30.1, 120.2, "新地址")
        awaitUntil { vm.adjustSaved.value && !vm.adjustSaving.value }

        assertTrue("成功后应留下可被重建后屏层接续的保存完成状态", vm.adjustSaved.value)
        vm.consumeAdjustSaved()
        assertFalse(vm.adjustSaved.value)
        assertEquals(30.1, db.placeDao().getById("p1")!!.lat, 0.0)
    }

    @Test
    fun `调整坐标遇到未预期异常发提示并复位保存状态`() = runBlocking {
        db.placeDao().insert(TestDb.place("p1", "西湖"))
        val vm = viewModel(CrashingPlaceRepository(places))
        val events = CopyOnWriteArrayList<String>()
        val job = CoroutineScope(Dispatchers.Unconfined).launch {
            vm.writeEvents.collect { events += it }
        }
        var saved = 0

        vm.saveAdjustedCoords("p1", 30.1, 120.2, "新地址") { saved += 1 }
        awaitUntil { events.isNotEmpty() && !vm.adjustSaving.value }
        job.cancel()

        assertEquals(0, saved)
        assertFalse(vm.adjustSaved.value)
        assertFalse(vm.adjustSaving.value)
        assertTrue(events.first().contains("位置没有保存"))
    }

    @Test
    fun `区域刷新写失败时坐标仍视为已保存且不提示未保存`() = runBlocking {
        db.placeDao().insert(TestDb.place("p1", "西湖"))
        val vm = viewModel()
        val events = CopyOnWriteArrayList<String>()
        val job = CoroutineScope(Dispatchers.Unconfined).launch {
            vm.writeEvents.collect { events += it }
        }
        var saved = 0

        withFailingHealthyPrefsWrite {
            vm.saveAdjustedCoords("p1", 30.1, 120.2, "新地址") { saved += 1 }
            awaitUntil { saved == 1 && !vm.adjustSaving.value }
        }
        job.cancel()

        assertTrue("写入已提交后区域刷新失败不应阻止保存成功状态", vm.adjustSaved.value)
        assertEquals("写入已提交后应回调 onSaved", 1, saved)
        assertFalse(vm.adjustSaving.value)
        assertTrue(
            "写入已提交后区域刷新失败不得提示位置没有保存",
            events.none { it.contains("位置没有保存") },
        )
        val row = db.placeDao().getById("p1")!!
        assertEquals(30.1, row.lat, 0.0)
        assertEquals(120.2, row.lng, 0.0)
        assertEquals("新地址", row.address)
    }

    /** 通用仓库包装测试需要先入一行，避免被 getById 空拦截。 */
    private suspend fun updateAgainstExisting(vm: PickPlaceViewModel, place: PlaceEntity): Boolean {
        db.placeDao().insert(place)
        return vm.updateCoords(place.id, 30.1, 120.2, "新地址")
    }
}

/**
 * RegionHealer 是不可继承的终态类且直接写 Prefs 的单例 DataStore，无法通过构造函数注入替身；
 * 这里临时把该 DataStore 实例换成写入即失败的假实现，模拟 markDirty 抛异常。
 */
private suspend fun <T> withFailingHealthyPrefsWrite(block: suspend () -> T): T {
    val delegateField = Class.forName("com.visualzyzy.chuxingdazi.data.prefs.PrefsKt")
        .getDeclaredField("dataStore\$delegate")
    delegateField.isAccessible = true
    val delegate = delegateField.get(null)
    val instanceField = delegate.javaClass.getDeclaredField("INSTANCE")
    instanceField.isAccessible = true
    val original = instanceField.get(delegate)
    instanceField.set(delegate, FailingPreferencesDataStore())
    try {
        return block()
    } finally {
        instanceField.set(delegate, original)
    }
}

private class FailingPreferencesDataStore : DataStore<Preferences> {
    override val data: Flow<Preferences> = flowOf(emptyPreferences())

    override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
        throw IOException("模拟 DataStore 写入失败")
}

/** 写入前延迟，便于验证提交期间的重复点击与状态恢复。 */
private class SlowAdjustPlaceRepository(
    private val delegate: PlaceRepository,
) : PlaceRepository by delegate {
    val attempts = AtomicInteger(0)

    override suspend fun updateVersioned(
        placeId: String,
        expectedUpdatedAt: Long,
        mutate: (PlaceEntity) -> PlaceEntity,
    ): PlaceEntity {
        attempts.incrementAndGet()
        withContext(Dispatchers.Default) { Thread.sleep(150) }
        return delegate.updateVersioned(placeId, expectedUpdatedAt, mutate)
    }
}

/** 首次写入抛版本冲突，后续正常写入。 */
private class FailOncePlaceRepository(
    private val delegate: PlaceRepository,
) : PlaceRepository by delegate {
    private val attempts = AtomicInteger(0)

    override suspend fun updateVersioned(
        placeId: String,
        expectedUpdatedAt: Long,
        mutate: (PlaceEntity) -> PlaceEntity,
    ): PlaceEntity {
        if (attempts.incrementAndGet() == 1) {
            throw VersionConflictException(expectedUpdatedAt, expectedUpdatedAt + 1)
        }
        return delegate.updateVersioned(placeId, expectedUpdatedAt, mutate)
    }
}

/** 模拟读取版本后、写入事务前被其他操作抢先修改。 */
private class ConflictPlaceRepository(private val delegate: PlaceRepository) : PlaceRepository by delegate {
    override suspend fun updateVersioned(
        placeId: String,
        expectedUpdatedAt: Long,
        mutate: (PlaceEntity) -> PlaceEntity,
    ): PlaceEntity = throw VersionConflictException(expectedUpdatedAt, expectedUpdatedAt + 1)
}

/** 模拟读取点位后、写入事务前点位被并发删除（仓储事务内抛 IllegalArgumentException）。 */
private class DeletedDuringWritePlaceRepository(private val delegate: PlaceRepository) : PlaceRepository by delegate {
    override suspend fun updateVersioned(
        placeId: String,
        expectedUpdatedAt: Long,
        mutate: (PlaceEntity) -> PlaceEntity,
    ): PlaceEntity = throw IllegalArgumentException("点位不存在")
}

/** 模拟写入时的未预期异常（如数据库错误）。 */
private class CrashingPlaceRepository(private val delegate: PlaceRepository) : PlaceRepository by delegate {
    override suspend fun updateVersioned(
        placeId: String,
        expectedUpdatedAt: Long,
        mutate: (PlaceEntity) -> PlaceEntity,
    ): PlaceEntity = throw IllegalStateException("模拟数据库写入失败")
}
