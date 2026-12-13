package com.visualzyzy.chuxingdazi.data.db

import com.visualzyzy.chuxingdazi.data.db.entity.ListEntity
import com.visualzyzy.chuxingdazi.data.repo.ListRepositoryImpl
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

/** 清单重排：事务内交换相邻项，且被修改行的版本按单调规则推进。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class ListRepositoryMoveTest {

    private lateinit var db: ChuxingdaziDatabase
    private lateinit var repo: ListRepositoryImpl

    @Before
    fun setUp() {
        db = TestDb.create()
        repo = ListRepositoryImpl(db, db.listDao(), db.placeListDao())
    }

    @After
    fun tearDown() {
        TestDb.closeDb(db)
    }

    @Test
    fun `move 交换相邻项并推进被修改行版本`() = runTest {
        val future = System.currentTimeMillis() + 86_400_000L
        db.listDao().insert(ListEntity("l0", "A", null, 0, future - 2, future))
        db.listDao().insert(ListEntity("l1", "B", null, 1, future - 1, future))
        db.listDao().insert(ListEntity("l2", "C", null, 2, future, future))

        repo.move("l1", -1)

        val afterUp = db.listDao().getAll().associateBy { it.id }
        assertEquals(listOf("l1", "l0", "l2"), db.listDao().getAll().map { it.id })
        assertEquals(0, afterUp.getValue("l1").sortIndex)
        assertEquals(1, afterUp.getValue("l0").sortIndex)
        assertEquals(2, afterUp.getValue("l2").sortIndex)
        assertEquals(future + 1, afterUp.getValue("l0").updatedAt)
        assertEquals(future + 1, afterUp.getValue("l1").updatedAt)
        assertEquals("未修改的行版本保持不变", future, afterUp.getValue("l2").updatedAt)

        repo.move("l1", 1)

        val afterDown = db.listDao().getAll().associateBy { it.id }
        assertEquals(listOf("l0", "l1", "l2"), db.listDao().getAll().map { it.id })
        assertEquals(0, afterDown.getValue("l0").sortIndex)
        assertEquals(1, afterDown.getValue("l1").sortIndex)
        assertTrue(afterDown.getValue("l0").updatedAt > future + 1)
        assertTrue(afterDown.getValue("l1").updatedAt > future + 1)
        assertEquals(future, afterDown.getValue("l2").updatedAt)
    }

    @Test
    fun `setColor 版本按单调规则推进且不倒退`() = runTest {
        val future = System.currentTimeMillis() + 86_400_000L
        db.listDao().insert(ListEntity("l0", "A", null, 0, future - 1, future))

        repo.setColor("l0", "#F97316")

        val after = db.listDao().getById("l0")!!
        assertEquals("#F97316", after.color)
        assertEquals(future + 1, after.updatedAt)
    }

    @Test
    fun `setColor 只改颜色并保留名称与排序字段`() = runTest {
        val future = System.currentTimeMillis() + 86_400_000L
        db.listDao().insert(ListEntity("l0", "原名", null, 7, future - 1, future))

        repo.setColor("l0", "#12ABEF")

        val after = db.listDao().getById("l0")!!
        assertEquals("原名", after.name)
        assertEquals(7, after.sortIndex)
        assertEquals("#12ABEF", after.color)
        assertEquals(future + 1, after.updatedAt)

        // 不存在的清单是无操作，不抛异常
        repo.setColor("missing", "#000000")
    }
}
