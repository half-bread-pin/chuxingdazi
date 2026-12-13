package com.visualzyzy.chuxingdazi.data.db

import com.visualzyzy.chuxingdazi.data.repo.ListRepositoryImpl
import com.visualzyzy.chuxingdazi.data.repo.NameConflictException
import com.visualzyzy.chuxingdazi.data.repo.PackingRepositoryImpl
import com.visualzyzy.chuxingdazi.data.repo.PlaceRepositoryImpl
import com.visualzyzy.chuxingdazi.data.repo.VersionConflictException
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

/**
 * 9 个版本守卫方法里点位/清单/物资三条的语义（另外 6 条在 [TripVersionedWriteTest]）：
 * 正数校验、同事务比对、单调推进、幂等无变化不推进。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class AncillaryVersionedWriteTest {

    private lateinit var db: ChuxingdaziDatabase
    private lateinit var places: PlaceRepositoryImpl
    private lateinit var lists: ListRepositoryImpl
    private lateinit var packing: PackingRepositoryImpl

    @Before
    fun setUp() {
        db = TestDb.create()
        places = PlaceRepositoryImpl(
            db, db.placeDao(), db.placeListDao(), db.tripPlaceDao(), db.scheduleDao(), db.trafficLegDao(),
        )
        lists = ListRepositoryImpl(db, db.listDao(), db.placeListDao())
        packing = PackingRepositoryImpl(db, db.packingDao())
    }

    @After
    fun tearDown() {
        TestDb.closeDb(db)
    }

    @Test
    fun `点位更新按版本守卫并单调推进`() = runTest {
        db.placeDao().insert(TestDb.place("p1", "西湖"))
        val baseline = System.currentTimeMillis() + 86_400_000L
        db.placeDao().update(db.placeDao().getById("p1")!!.copy(updatedAt = baseline))

        val conflict = runCatching {
            places.updateVersioned("p1", baseline - 1) { it.copy(note = "过期写入") }
        }.exceptionOrNull()
        assertTrue(conflict is VersionConflictException)
        assertEquals(null, db.placeDao().getById("p1")!!.note)

        val zero = runCatching {
            places.updateVersioned("p1", 0L) { it.copy(note = "零版本") }
        }.exceptionOrNull()
        assertTrue(zero is IllegalArgumentException)

        val updated = places.updateVersioned("p1", baseline) { it.copy(note = "新备注") }
        assertEquals("新备注", updated.note)
        assertEquals(baseline + 1, updated.updatedAt)
        assertEquals("新备注", db.placeDao().getById("p1")!!.note)
    }

    @Test
    fun `清单改名按版本守卫、重名冲突、同名不推进`() = runTest {
        val list = lists.create("杭州必吃", null)
        val baseline = System.currentTimeMillis() + 86_400_000L
        db.listDao().update(db.listDao().getById(list.id)!!.copy(updatedAt = baseline))

        val conflict = runCatching {
            lists.renameVersioned(list.id, baseline - 1, "新名字")
        }.exceptionOrNull()
        assertTrue(conflict is VersionConflictException)
        assertEquals("杭州必吃", db.listDao().getById(list.id)!!.name)

        val noop = lists.renameVersioned(list.id, baseline, "杭州必吃")
        assertEquals(baseline, noop.updatedAt)

        val renamed = lists.renameVersioned(list.id, baseline, "杭州美食")
        assertEquals("杭州美食", renamed.name)
        assertEquals(baseline + 1, renamed.updatedAt)

        lists.create("重名清单", null)
        val duplicate = runCatching {
            lists.renameVersioned(list.id, renamed.updatedAt, "重名清单")
        }.exceptionOrNull()
        assertTrue(duplicate is NameConflictException)
        assertEquals("杭州美食", db.listDao().getById(list.id)!!.name)
    }

    @Test
    fun `物资勾选按版本守卫、同状态不推进`() = runTest {
        db.tripDao().insert(TestDb.trip("t1", "行一"))
        val item = packing.addItem("t1", "雨伞")!!
        val baseline = System.currentTimeMillis() + 86_400_000L
        db.packingDao().update(item.copy(updatedAt = baseline))

        val conflict = runCatching {
            packing.setDoneVersioned(item.id, baseline - 1, true)
        }.exceptionOrNull()
        assertTrue(conflict is VersionConflictException)
        assertEquals(false, db.packingDao().getById(item.id)!!.isDone)

        val zero = runCatching { packing.setDoneVersioned(item.id, 0L, true) }.exceptionOrNull()
        assertTrue(zero is IllegalArgumentException)

        val done = packing.setDoneVersioned(item.id, baseline, true)
        assertTrue(done.isDone)
        assertEquals(baseline + 1, done.updatedAt)

        // 再勾一次同状态：幂等，不写不推进
        val noop = packing.setDoneVersioned(item.id, done.updatedAt, true)
        assertEquals(done.updatedAt, noop.updatedAt)
        assertEquals(done.updatedAt, db.packingDao().getById(item.id)!!.updatedAt)
    }
}
