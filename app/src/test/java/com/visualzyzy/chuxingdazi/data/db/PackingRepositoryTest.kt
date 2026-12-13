package com.visualzyzy.chuxingdazi.data.db

import com.visualzyzy.chuxingdazi.data.repo.PackingRepositoryImpl
import com.visualzyzy.chuxingdazi.ui.common.NameLimit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

/**
 * 物资清单仓库（packing_item）：新增/截断/排序、行程隔离、计数 Flow、勾选、删除撤销、
 * 重名允许、删行程级联、清空。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class PackingRepositoryTest {

    private lateinit var db: ChuxingdaziDatabase
    private lateinit var repo: PackingRepositoryImpl

    @Before
    fun setUp() = runBlocking {
        db = TestDb.create()
        repo = PackingRepositoryImpl(db, db.packingDao())
        db.tripDao().insert(TestDb.trip("t1", "行程A"))
        db.tripDao().insert(TestDb.trip("t2", "行程B"))
    }

    @After
    fun tearDown() {
        TestDb.closeDb(db)
    }

    @Test
    fun `新增trim空白拒绝并追加末尾`() = runBlocking {
        val a = repo.addItem("t1", "  身份证  ")
        assertEquals("身份证", a?.name)
        assertEquals(0, a?.sortOrder)
        assertFalse(a!!.isDone)

        assertNull(repo.addItem("t1", "   "))

        val b = repo.addItem("t1", "充电器")
        assertEquals("充电器", b?.name)
        assertEquals(1, b?.sortOrder)
    }

    @Test
    fun `名称超过100汉字宽截断`() = runBlocking {
        val cn = "汉".repeat(101)
        val cnItem = repo.addItem("t1", cn)!!
        assertEquals(100, cnItem.name.length)
        assertEquals(100f, NameLimit.widthOf(cnItem.name))

        val half = "a".repeat(201)
        val halfItem = repo.addItem("t1", half)!!
        assertEquals(200, halfItem.name.length)
        assertEquals(100f, NameLimit.widthOf(halfItem.name))
    }

    @Test
    fun `行程隔离`() = runBlocking {
        repo.addItem("t1", "甲")
        repo.addItem("t2", "乙")
        val t1 = withTimeout(5_000) { repo.observeItems("t1").first() }
        val t2 = withTimeout(5_000) { repo.observeItems("t2").first() }
        assertEquals(listOf("甲"), t1.map { it.name })
        assertEquals(listOf("乙"), t2.map { it.name })
    }

    @Test
    fun `计数Flow随勾选变化且保持顺序`() = runBlocking {
        val a = repo.addItem("t1", "A")!!
        repo.addItem("t1", "B")

        var count = withTimeout(5_000) { repo.observeCount("t1").first() }
        assertEquals(2, count.total)
        assertEquals(0, count.done)

        repo.setDoneVersioned(a.id, a.updatedAt, true)
        count = withTimeout(5_000) { repo.observeCount("t1").first { it.done == 1 } }
        assertEquals(2, count.total)
        assertEquals(1, count.done)

        val names = withTimeout(5_000) { repo.observeItems("t1").first() }.map { it.name }
        assertEquals(listOf("A", "B"), names)
    }

    @Test
    fun `空表计数为0比0`() = runBlocking {
        val count = withTimeout(5_000) { repo.observeCount("t1").first() }
        assertEquals(0, count.total)
        assertEquals(0, count.done)
    }

    @Test
    fun `删除后撤销恢复原位置与勾选状态`() = runBlocking {
        repo.addItem("t1", "A")
        val b = repo.addItem("t1", "B")!!
        repo.addItem("t1", "C")
        repo.setDoneVersioned(b.id, b.updatedAt, true)
        val doneB = db.packingDao().getById(b.id)!!

        repo.deleteItem(b.id)
        assertEquals(
            listOf("A", "C"),
            withTimeout(5_000) { repo.observeItems("t1").first() }.map { it.name },
        )

        repo.restoreItem(doneB)
        val restored = withTimeout(5_000) { repo.observeItems("t1").first() }
        assertEquals(listOf("A", "B", "C"), restored.map { it.name })
        val row = restored.first { it.id == b.id }
        assertEquals(1, row.sortOrder)
        assertTrue(row.isDone)
    }

    @Test
    fun `重名允许作为独立项`() = runBlocking {
        val a = repo.addItem("t1", "水")!!
        val b = repo.addItem("t1", "水")!!
        assertNotEquals(a.id, b.id)
        assertEquals(2, withTimeout(5_000) { repo.observeItems("t1").first() }.size)
    }

    @Test
    fun `删除行程级联清空清单`() = runBlocking {
        repo.addItem("t1", "A")
        val trip = db.tripDao().getById("t1")!!
        db.tripDao().delete(trip)
        val left = withTimeout(5_000) { repo.observeItems("t1").first() }
        assertTrue(left.isEmpty())
        assertTrue(db.packingDao().allForBackup().isEmpty())
    }

    @Test
    fun `清空数据后清单为空`() = runBlocking {
        repo.addItem("t1", "A")
        db.packingDao().deleteAll()
        assertTrue(db.packingDao().allForBackup().isEmpty())
    }
}
