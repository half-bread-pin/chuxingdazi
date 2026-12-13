package com.visualzyzy.chuxingdazi.ui.list

import com.visualzyzy.chuxingdazi.data.db.ChuxingdaziDatabase
import com.visualzyzy.chuxingdazi.data.db.TestDb
import com.visualzyzy.chuxingdazi.data.db.entity.ListEntity
import com.visualzyzy.chuxingdazi.data.repo.ListNotFoundException
import com.visualzyzy.chuxingdazi.data.repo.ListRepository
import com.visualzyzy.chuxingdazi.data.repo.ListRepositoryImpl
import com.visualzyzy.chuxingdazi.ui.common.RenameResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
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
class ListsRenameBatch3Test {

    private lateinit var db: ChuxingdaziDatabase
    private lateinit var lists: ListRepositoryImpl

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        db = TestDb.create()
        lists = ListRepositoryImpl(db, db.listDao(), db.placeListDao())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        TestDb.closeDb(db)
    }

    @Test
    fun `空名称参数错误返回失败而非成功`() = runBlocking {
        val list = lists.create("杭州必吃", null)
        val before = db.listDao().getById(list.id)!!.updatedAt
        val vm = ListsViewModel(lists)

        val result = vm.rename(list, "   ")

        assertEquals(RenameResult.Failed, result)
        assertEquals("杭州必吃", db.listDao().getById(list.id)!!.name)
        assertEquals(before, db.listDao().getById(list.id)!!.updatedAt)
    }

    @Test
    fun `仓储参数错误返回失败而非成功`() = runBlocking {
        val list = lists.create("杭州必吃", null)
        val vm = ListsViewModel(InvalidArgumentListRepository(lists))

        val result = vm.rename(list, "新名字")

        assertEquals(RenameResult.Failed, result)
        assertEquals("杭州必吃", db.listDao().getById(list.id)!!.name)
    }

    @Test
    fun `清单已删除时 updateVersioned 抛 ListNotFoundException`() = runBlocking {
        val list = lists.create("杭州必吃", null)
        db.listDao().delete(list)

        val error = runCatching {
            lists.updateVersioned(
                listId = list.id,
                expectedUpdatedAt = list.updatedAt,
                newName = "新名字",
                colorProvided = false,
                newColor = null,
            )
        }.exceptionOrNull()

        assertTrue(error is ListNotFoundException)
        assertTrue(error is IllegalArgumentException)
    }

    @Test
    fun `清单名称并发更新后旧草稿多次提交均返回当前名称`() = runBlocking {
        val list = lists.create("杭州必吃", null)
        val vm = ListsViewModel(lists)
        val latest = lists.renameVersioned(list.id, list.updatedAt, "外部名称")

        repeat(2) {
            val result = vm.rename(list, "草稿")
            assertEquals(RenameResult.NameChanged("外部名称"), result)
            assertTrue((result as RenameResult.NameChanged).message.contains("外部名称"))
            assertEquals(latest, lists.getById(list.id))
        }
        assertEquals(RenameResult.Success, vm.rename(latest, "草稿"))
        assertEquals("草稿", lists.getById(list.id)?.name)
    }

    @Test
    fun `清单换色和排序后可改名且保留新颜色及顺序`() = runBlocking {
        val list = lists.create("杭州必吃", null)
        val other = lists.create("其他清单", null)
        lists.setColor(list.id, "#112233")
        assertEquals(listOf(other.id, list.id), db.listDao().getAll().map { it.id })
        lists.move(list.id, -1)
        val updated = lists.getById(list.id)!!
        assertEquals("#112233", updated.color)
        assertEquals(listOf(list.id, other.id), db.listDao().getAll().map { it.id })

        assertEquals(RenameResult.Success, ListsViewModel(lists).rename(list, "新名字"))

        val renamed = lists.getById(list.id)!!
        assertEquals(updated.copy(name = "新名字", updatedAt = renamed.updatedAt), renamed)
        assertTrue(renamed.updatedAt > updated.updatedAt)
    }
}

/** 模拟仓储参数校验失败（非“清单不存在”）。 */
private class InvalidArgumentListRepository(
    private val delegate: ListRepository,
) : ListRepository by delegate {
    override suspend fun renameVersioned(
        listId: String,
        expectedUpdatedAt: Long,
        newName: String,
    ): ListEntity = throw IllegalArgumentException("expectedUpdatedAt 必须是正数")
}
