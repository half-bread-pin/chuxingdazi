package com.visualzyzy.chuxingdazi.ui.packing

import androidx.lifecycle.SavedStateHandle
import com.visualzyzy.chuxingdazi.data.db.ChuxingdaziDatabase
import com.visualzyzy.chuxingdazi.data.db.TestDb
import com.visualzyzy.chuxingdazi.data.db.entity.PackingItemEntity
import com.visualzyzy.chuxingdazi.data.repo.PackingRepository
import com.visualzyzy.chuxingdazi.data.repo.PackingRepositoryImpl
import com.visualzyzy.chuxingdazi.data.repo.TripRepositoryImpl
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
class PackingListViewModelTest {
    private lateinit var db: ChuxingdaziDatabase
    private lateinit var packing: PackingRepository
    private lateinit var scheduler: TestCoroutineScheduler

    @Before
    fun setUp() {
        scheduler = TestCoroutineScheduler()
        Dispatchers.setMain(UnconfinedTestDispatcher(scheduler))
        db = TestDb.create()
        packing = PackingRepositoryImpl(db, db.packingDao())
        runBlocking { db.tripDao().insert(TestDb.trip("trip", "周末")) }
    }

    @After
    fun tearDown() {
        TestDb.closeDb(db)
        Dispatchers.resetMain()
    }

    private fun viewModel(repository: PackingRepository = packing): PackingListViewModel =
        PackingListViewModel(
            SavedStateHandle(mapOf("tripId" to "trip")),
            repository,
            TripRepositoryImpl(db, db.tripDao(), db.tripPlaceDao(), db.scheduleDao(), db.placeDao()),
        )

    @Test
    fun `同次添加只写一次且失败后保留名称`() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        var writes = 0
        val vm = viewModel(object : PackingRepository by packing {
            override suspend fun addItem(tripId: String, rawName: String): PackingItemEntity? {
                writes++
                if (writes == 1) error("写入失败")
                gate.await()
                return packing.addItem(tripId, rawName)
            }
        })
        vm.updateInput("雨伞")
        vm.addItem()
        withTimeout(5_000) { vm.adding.first { !it } }
        assertEquals("雨伞", vm.input.value)
        assertNull(vm.addedId.value)

        vm.addItem()
        vm.addItem()
        assertEquals("雨伞", vm.input.value)
        assertEquals(2, writes)
        gate.complete(Unit)
        withTimeout(5_000) { vm.adding.first { !it } }
        assertEquals("", vm.input.value)
        assertEquals(vm.addedId.value, packing.items("trip").single().id)
    }

    @Test
    fun `撤销失败仍可重试且不会覆盖恢复后的新修改`() = runBlocking {
        val original = packing.addItem("trip", "虚构水杯")!!
        var first = true
        val vm = viewModel(object : PackingRepository by packing {
            override suspend fun restoreItem(item: PackingItemEntity) {
                if (first) {
                    first = false
                    throw java.io.IOException()
                }
                packing.restoreItem(item)
            }
        })
        vm.deleteItem(original)
        val pending = withTimeout(5_000) { vm.undo.first { it != null } }!!
        withTimeout(5_000) { vm.pendingItemIds.first { original.id !in it } }
        vm.undoDelete(pending.token)
        withTimeout(5_000) { vm.pendingItemIds.first { original.id !in it } }
        assertEquals(pending, vm.undo.value)
        assertNull(packing.getById(original.id))
        vm.undoDelete(pending.token)
        withTimeout(5_000) { vm.undo.first { it == null } }
        assertEquals(original, packing.getById(original.id))
        val newer = packing.setDoneVersioned(original.id, original.updatedAt, true)
        val retry = runCatching { packing.restoreItem(original) }
        assertTrue(retry.exceptionOrNull() is com.visualzyzy.chuxingdazi.data.repo.VersionConflictException)
        assertEquals(newer, packing.getById(original.id))
    }

    @Test
    fun `勾选和删除都拒绝旧版本而撤销恢复实际删除的条目`() = runBlocking {
        val original = packing.addItem("trip", "雨伞")!!
        val latest = packing.setDoneVersioned(original.id, original.updatedAt, true)
        val vm = viewModel()

        vm.setDone(original, true)
        withTimeout(5_000) { vm.feedback.first { it?.contains("其他操作修改") == true } }
        withTimeout(5_000) { vm.pendingItemIds.first { original.id !in it } }
        assertEquals(latest, packing.getById(original.id))

        vm.deleteItem(original)
        withTimeout(5_000) { vm.feedback.first { it?.contains("删除未保存") == true } }
        withTimeout(5_000) { vm.pendingItemIds.first { original.id !in it } }
        assertNull(vm.undo.value)
        assertEquals(latest, packing.getById(original.id))

        vm.deleteItem(latest, timeoutMillis = 15_000)
        val undo = withTimeout(5_000) { vm.undo.first { it != null } }!!
        withTimeout(5_000) { vm.pendingItemIds.first { original.id !in it } }
        assertEquals(latest, undo.item)
        assertNull(packing.getById(original.id))
        scheduler.advanceTimeBy(5_001)
        scheduler.runCurrent()
        assertEquals(undo, vm.undo.value)
        vm.undoDelete(undo.token)
        withTimeout(5_000) { vm.feedback.first { it?.contains("已恢复") == true } }
        assertTrue(packing.getById(original.id)!!.isDone)
        assertNull(vm.undo.value)
    }
}
