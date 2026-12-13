package com.visualzyzy.chuxingdazi.appfunctions

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.visualzyzy.chuxingdazi.data.appfunctions.common.AppFunctionErrorCode
import com.visualzyzy.chuxingdazi.data.appfunctions.common.AppFunctionFailure
import com.visualzyzy.chuxingdazi.data.appfunctions.common.InstallIdentity
import com.visualzyzy.chuxingdazi.data.appfunctions.common.RequestLedger
import com.visualzyzy.chuxingdazi.data.appfunctions.domain.ListAppOperations
import com.visualzyzy.chuxingdazi.data.appfunctions.model.CreateListParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.PlaceListRelationParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.UpdateListParams
import com.visualzyzy.chuxingdazi.data.db.ChuxingdaziDatabase
import com.visualzyzy.chuxingdazi.data.db.TestDb
import com.visualzyzy.chuxingdazi.data.db.entity.ListEntity
import com.visualzyzy.chuxingdazi.data.db.entity.PlaceListEntity
import com.visualzyzy.chuxingdazi.data.repo.ListRepository
import com.visualzyzy.chuxingdazi.data.repo.ListRepositoryImpl
import com.visualzyzy.chuxingdazi.data.repo.PlaceRepository
import com.visualzyzy.chuxingdazi.data.repo.PlaceRepositoryImpl
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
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
 * 清单与分类域的应用服务：分页排序、名称截断、版本冲突、关系幂等与 requestId 重放。
 *
 * 业务表用真实内存库；服务层只依赖 Repository/账本，不涉及 Binder。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class ListAppOperationsTest {

    private lateinit var context: Context
    private lateinit var db: ChuxingdaziDatabase
    private lateinit var listRepository: ListRepository
    private lateinit var placeRepository: PlaceRepository
    private lateinit var ledger: RequestLedger
    private lateinit var ops: ListAppOperations
    private lateinit var installFile: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = TestDb.create()
        listRepository = ListRepositoryImpl(db, db.listDao(), db.placeListDao())
        placeRepository = PlaceRepositoryImpl(
            db,
            db.placeDao(),
            db.placeListDao(),
            db.tripPlaceDao(),
            db.scheduleDao(),
            db.trafficLegDao(),
        )
        installFile = File(context.cacheDir, "install-${System.nanoTime()}.json")
        ledger = RequestLedger(db, InstallIdentity.load(installFile))
        ops = ListAppOperations(db, listRepository, placeRepository, ledger)
    }

    @After
    fun tearDown() {
        if (installFile.exists()) installFile.delete()
        TestDb.closeDb(db)
    }

    // ---------- getLists ----------

    @Test
    fun `getLists 按排序值与创建时间倒序稳定排序并带实时点位数`() = runBlocking {
        seedList("l1", "清单一", sortIndex = 0, createdAt = 100L)
        seedList("l2", "清单二", sortIndex = 0, createdAt = 200L)
        seedList("l3", "清单三", sortIndex = -1, createdAt = 50L)
        db.placeDao().insert(TestDb.place("p1", "西湖"))
        db.placeDao().insert(TestDb.place("p2", "灵隐寺", lat = 30.240000, lng = 120.100000))
        db.placeListDao().insertIgnore(PlaceListEntity("p1", "l1", 0L))
        db.placeListDao().insertIgnore(PlaceListEntity("p2", "l1", 0L))

        val page = ops.getLists(null, null)

        assertEquals(listOf("l3", "l2", "l1"), page.items.map { it.listId })
        assertEquals(listOf(0, 0, 2), page.items.map { it.placeCount })
        assertEquals(3, page.total)
        assertFalse(page.hasMore)
    }

    @Test
    fun `getLists 省略与 0 都取默认页大小且分页不重不漏`() = runBlocking {
        seedList("l1", "一", sortIndex = 0, createdAt = 100L)
        seedList("l2", "二", sortIndex = 0, createdAt = 90L)
        seedList("l3", "三", sortIndex = 0, createdAt = 80L)

        val defaults = ops.getLists(null, null)
        assertEquals(50, defaults.limit)
        assertEquals(0, defaults.offset)

        val zeroZero = ops.getLists(0, 0)
        assertEquals(50, zeroZero.limit)
        assertEquals(0, zeroZero.offset)

        val first = ops.getLists(0, 2)
        assertEquals(listOf("l1", "l2"), first.items.map { it.listId })
        assertEquals(3, first.total)
        assertTrue(first.hasMore)

        val second = ops.getLists(2, 2)
        assertEquals(listOf("l3"), second.items.map { it.listId })
        assertEquals(3, second.total)
        assertFalse(second.hasMore)

        val beyond = ops.getLists(9, 2)
        assertTrue(beyond.items.isEmpty())
        assertFalse(beyond.hasMore)
    }

    @Test
    fun `getLists 拒绝负 offset 与超过 200 的 limit`() = runBlocking {
        assertFailure(AppFunctionErrorCode.INVALID_ARGUMENT) { ops.getLists(-1, null) }
        assertFailure(AppFunctionErrorCode.INVALID_ARGUMENT) { ops.getLists(null, -1) }
        assertFailure(AppFunctionErrorCode.LIMIT_EXCEEDED) { ops.getLists(null, 201) }
    }

    @Test
    fun `getLists 排序值与创建时间都相同时按 id 升序`() = runBlocking {
        seedList("lb", "B", sortIndex = 0, createdAt = 100L)
        seedList("la", "A", sortIndex = 0, createdAt = 100L)

        val page = ops.getLists(null, null)

        assertEquals(listOf("la", "lb"), page.items.map { it.listId })
    }

    @Test
    fun `getLists 第二页的 placeCount 与真实关系一致`() = runBlocking {
        seedList("l1", "一", sortIndex = 0, createdAt = 300L)
        seedList("l2", "二", sortIndex = 0, createdAt = 200L)
        seedList("l3", "三", sortIndex = 0, createdAt = 100L)
        db.placeDao().insert(TestDb.place("p1", "点位1"))
        db.placeDao().insert(TestDb.place("p2", "点位2"))
        db.placeDao().insert(TestDb.place("p3", "点位3"))
        db.placeListDao().insertIgnore(PlaceListEntity("p1", "l2", 0L))
        db.placeListDao().insertIgnore(PlaceListEntity("p2", "l2", 0L))
        db.placeListDao().insertIgnore(PlaceListEntity("p3", "l3", 0L))

        val first = ops.getLists(0, 2)
        assertEquals(listOf("l1", "l2"), first.items.map { it.listId })
        assertEquals(listOf(0, 2), first.items.map { it.placeCount })
        assertEquals(3, first.total)
        assertTrue(first.hasMore)

        val second = ops.getLists(2, 2)
        assertEquals(listOf("l3"), second.items.map { it.listId })
        assertEquals(listOf(1), second.items.map { it.placeCount })
        assertEquals(3, second.total)
        assertFalse(second.hasMore)
    }

    // ---------- createList ----------

    @Test
    fun `createList 正常落库并返回清单摘要`() = runBlocking {
        seedList("l0", "旧清单", sortIndex = 0, createdAt = 10L)

        val result = ops.createList(CreateListParams("req-1", "  周末  ", "#ff8800"))

        assertEquals("周末", result.list.name)
        assertEquals("#ff8800", result.list.colorHex)
        assertEquals(0, result.list.placeCount)
        assertFalse(result.nameTruncated)
        val stored = listRepository.getById(result.list.listId)
        assertNotNull(stored)
        assertEquals("周末", stored!!.name)
        // 新建清单排在列表最前。
        assertEquals(result.list.listId, listRepository.observeAll().first().first().id)
    }

    @Test
    fun `createList 省略颜色与空白颜色都落为默认灰`() = runBlocking {
        val omitted = ops.createList(CreateListParams("req-1", "清单甲", null))
        val blank = ops.createList(CreateListParams("req-2", "清单乙", "   "))
        assertNull(omitted.list.colorHex)
        assertNull(blank.list.colorHex)
    }

    @Test
    fun `createList 拒绝空 requestId 空名称与非法颜色`() = runBlocking {
        assertFailure(AppFunctionErrorCode.INVALID_ARGUMENT) {
            ops.createList(CreateListParams(null, "清单", null))
        }
        assertFailure(AppFunctionErrorCode.INVALID_ARGUMENT) {
            ops.createList(CreateListParams("   ", "清单", null))
        }
        assertFailure(AppFunctionErrorCode.INVALID_ARGUMENT) {
            ops.createList(CreateListParams("req-1", "   ", null))
        }
        assertFailure(AppFunctionErrorCode.INVALID_ARGUMENT) {
            ops.createList(CreateListParams("req-2", "清单", "#FFF"))
        }
        assertFailure(AppFunctionErrorCode.INVALID_ARGUMENT) {
            ops.createList(CreateListParams("req-3", "清单", "FF8800"))
        }
        assertEquals(0, db.listDao().getAll().size)
    }

    @Test
    fun `createList 重名返回已存在`() = runBlocking {
        ops.createList(CreateListParams("req-1", "周末", null))
        assertFailure(AppFunctionErrorCode.ELEMENT_ALREADY_EXISTS) {
            ops.createList(CreateListParams("req-2", "周末", null))
        }
        assertEquals(1, db.listDao().getAll().size)
    }

    @Test
    fun `createList 名称超 40 汉字宽截断并标记`() = runBlocking {
        val longName = "汉".repeat(41)
        val result = ops.createList(CreateListParams("req-1", longName, null))

        assertTrue(result.nameTruncated)
        assertEquals(40, result.list.name.length)
        assertEquals(40, listRepository.getById(result.list.listId)!!.name.length)
    }

    @Test
    fun `createList 同 requestId 同参数重放首次结果且不新增`() = runBlocking {
        // 模拟「首次调用已提交、结果未返回」：同 requestId 再次到达必须返回首次创建的那一条。
        val first = ops.createList(CreateListParams("req-replay", "周末", "#112233"))
        val replay = ops.createList(CreateListParams("req-replay", " 周末 ", "#112233"))

        assertEquals(first.list.listId, replay.list.listId)
        assertEquals(first.list.updatedAt, replay.list.updatedAt)
        assertEquals(1, db.listDao().getAll().size)
        assertEquals(1, db.appFunctionRequestLedgerDao().count())
    }

    @Test
    fun `createList 同 requestId 不同参数按参数冲突拒绝且不写库`() = runBlocking {
        ops.createList(CreateListParams("req-1", "周末", null))
        assertFailure(AppFunctionErrorCode.INVALID_ARGUMENT) {
            ops.createList(CreateListParams("req-1", "工作日", null))
        }
        assertEquals(1, db.listDao().getAll().size)
    }

    // ---------- updateList ----------

    @Test
    fun `updateList 写入新名称并推进版本`() = runBlocking {
        seedList("l1", "旧名", updatedAt = 1_000L, color = "#112233")

        val result = ops.updateList(UpdateListParams("l1", 1_000L, "新名", null))

        assertEquals("APPLIED", result.status)
        assertEquals("新名", result.list.name)
        assertEquals("#112233", result.list.colorHex)
        assertFalse(result.nameTruncated)
        val stored = listRepository.getById("l1")!!
        assertEquals("新名", stored.name)
        assertEquals("#112233", stored.color)
        assertTrue(stored.updatedAt > 1_000L)
    }

    @Test
    fun `updateList 同名视为无变化且版本不推进`() = runBlocking {
        seedList("l1", "旧名", updatedAt = 1_000L)

        val result = ops.updateList(UpdateListParams("l1", 1_000L, "旧名", null))

        assertEquals("APPLIED", result.status)
        assertEquals(1_000L, result.list.updatedAt)
    }

    @Test
    fun `updateList 仅改颜色成功并推进版本`() = runBlocking {
        seedList("l1", "旧名", updatedAt = 1_000L)

        val result = ops.updateList(UpdateListParams("l1", 1_000L, null, "#ff8800"))

        assertEquals("APPLIED", result.status)
        assertEquals("旧名", result.list.name)
        assertEquals("#ff8800", result.list.colorHex)
        assertFalse(result.nameTruncated)
        val stored = listRepository.getById("l1")!!
        assertEquals("#ff8800", stored.color)
        assertEquals("旧名", stored.name)
        assertTrue(stored.updatedAt > 1_000L)
    }

    @Test
    fun `updateList 名称与颜色同时改`() = runBlocking {
        seedList("l1", "旧名", updatedAt = 1_000L, color = "#112233")

        val result = ops.updateList(UpdateListParams("l1", 1_000L, " 新名 ", "#aabbcc"))

        assertEquals("APPLIED", result.status)
        assertEquals("新名", result.list.name)
        assertEquals("#aabbcc", result.list.colorHex)
        assertFalse(result.nameTruncated)
        val stored = listRepository.getById("l1")!!
        assertEquals("新名", stored.name)
        assertEquals("#aabbcc", stored.color)
        assertTrue(stored.updatedAt > 1_000L)
    }

    @Test
    fun `updateList 非法颜色报参数错误且不写库`() = runBlocking {
        seedList("l1", "旧名", updatedAt = 1_000L, color = "#112233")

        assertFailure(AppFunctionErrorCode.INVALID_ARGUMENT) {
            ops.updateList(UpdateListParams("l1", 1_000L, null, "#FFF"))
        }
        assertFailure(AppFunctionErrorCode.INVALID_ARGUMENT) {
            ops.updateList(UpdateListParams("l1", 1_000L, "新名", "FF8800"))
        }
        assertEquals("旧名", listRepository.getById("l1")!!.name)
        assertEquals("#112233", listRepository.getById("l1")!!.color)
        assertEquals(1_000L, listRepository.getById("l1")!!.updatedAt)
    }

    @Test
    fun `updateList colorHex 空串或空白恢复默认灰`() = runBlocking {
        seedList("l1", "旧名", updatedAt = 1_000L, color = "#112233")

        val empty = ops.updateList(UpdateListParams("l1", 1_000L, null, ""))

        assertEquals("APPLIED", empty.status)
        assertNull(empty.list.colorHex)
        assertNull(listRepository.getById("l1")!!.color)
        assertTrue(listRepository.getById("l1")!!.updatedAt > 1_000L)

        val now = listRepository.getById("l1")!!.updatedAt
        listRepository.updateVersioned("l1", now, null, colorProvided = true, newColor = "#445566")
        val blank = ops.updateList(
            UpdateListParams("l1", listRepository.getById("l1")!!.updatedAt, null, "   "),
        )
        assertEquals("APPLIED", blank.status)
        assertNull(blank.list.colorHex)
        assertNull(listRepository.getById("l1")!!.color)
    }

    @Test
    fun `updateList 不改名只改色时旧版本返回冲突`() = runBlocking {
        seedList("l1", "旧名", updatedAt = 1_000L, color = "#112233")

        val result = ops.updateList(UpdateListParams("l1", 999L, null, "#ff8800"))

        assertEquals("CONFLICT", result.status)
        assertEquals("旧名", result.list.name)
        assertEquals("#112233", result.list.colorHex)
        assertEquals(1_000L, result.list.updatedAt)
        assertFalse(result.nameTruncated)
        assertEquals("#112233", listRepository.getById("l1")!!.color)
    }

    @Test
    fun `updateList 版本过期返回 CONFLICT 且返回当前清单`() = runBlocking {
        seedList("l1", "旧名", updatedAt = 1_000L)
        db.placeDao().insert(TestDb.place("p1", "西湖"))
        db.placeListDao().insertIgnore(PlaceListEntity("p1", "l1", 0L))

        val result = ops.updateList(UpdateListParams("l1", 999L, "新名", "#ff8800"))

        assertEquals("CONFLICT", result.status)
        assertEquals("旧名", result.list.name)
        assertEquals(1, result.list.placeCount)
        assertEquals(1_000L, result.list.updatedAt)
        assertFalse(result.nameTruncated)
        assertEquals("旧名", listRepository.getById("l1")!!.name)
    }

    @Test
    fun `updateList 名称与颜色都不传或无变化时不写库且不推版本`() = runBlocking {
        seedList("l1", "旧名", updatedAt = 1_000L, color = "#112233")

        val omitted = ops.updateList(UpdateListParams("l1", 1_000L, null, null))
        assertEquals("APPLIED", omitted.status)
        assertEquals("旧名", omitted.list.name)
        assertEquals("#112233", omitted.list.colorHex)
        assertEquals(1_000L, omitted.list.updatedAt)
        assertFalse(omitted.nameTruncated)

        val same = ops.updateList(UpdateListParams("l1", 1_000L, "旧名", " #112233 "))
        assertEquals("APPLIED", same.status)
        assertEquals(1_000L, same.list.updatedAt)
        assertFalse(same.nameTruncated)
        assertEquals(1_000L, listRepository.getById("l1")!!.updatedAt)
    }

    @Test
    fun `updateList 拒绝缺失版本非正版本与空名称`() = runBlocking {
        seedList("l1", "旧名", updatedAt = 1_000L)

        assertFailure(AppFunctionErrorCode.INVALID_ARGUMENT) {
            ops.updateList(UpdateListParams("l1", null, "新名", null))
        }
        assertFailure(AppFunctionErrorCode.INVALID_ARGUMENT) {
            ops.updateList(UpdateListParams("l1", 0L, "新名", null))
        }
        assertFailure(AppFunctionErrorCode.INVALID_ARGUMENT) {
            ops.updateList(UpdateListParams("l1", 1_000L, "  ", null))
        }
    }

    @Test
    fun `updateList 不存在返回找不到且重名返回已存在`() = runBlocking {
        seedList("l1", "甲", updatedAt = 1_000L)
        seedList("l2", "乙", updatedAt = 1_000L)

        assertFailure(AppFunctionErrorCode.ELEMENT_NOT_FOUND) {
            ops.updateList(UpdateListParams("missing", 1L, "新名", null))
        }
        assertFailure(AppFunctionErrorCode.ELEMENT_ALREADY_EXISTS) {
            ops.updateList(UpdateListParams("l1", 1_000L, "乙", null))
        }
        assertEquals("甲", listRepository.getById("l1")!!.name)
    }

    @Test
    fun `updateList 清单不存在时先报不存在而不是参数错误`() = runBlocking {
        // 契约 #8 的校验顺序：id → 清单存在 → 版本参数 → 名称/颜色参数。
        // 多错并存（不存在 id + 缺版本 + 空名称 + 非法颜色）时必须先报 ELEMENT_NOT_FOUND。
        assertFailure(AppFunctionErrorCode.ELEMENT_NOT_FOUND) {
            ops.updateList(UpdateListParams("missing", null, "  ", "bad"))
        }
    }

    @Test
    fun `updateList 名称超宽截断并标记`() = runBlocking {
        seedList("l1", "旧名", updatedAt = 1_000L)

        val result = ops.updateList(UpdateListParams("l1", 1_000L, "汉".repeat(41), null))

        assertEquals("APPLIED", result.status)
        assertTrue(result.nameTruncated)
        assertEquals(40, listRepository.getById("l1")!!.name.length)
    }

    @Test
    fun `updateList 只改颜色时 nameTruncated 为 false`() = runBlocking {
        seedList("l1", "旧名", updatedAt = 1_000L)

        val result = ops.updateList(UpdateListParams("l1", 1_000L, null, "#00ff00"))

        assertEquals("APPLIED", result.status)
        assertFalse(result.nameTruncated)
    }

    // ---------- addPlaceToList ----------

    @Test
    fun `addPlaceToList 建立关系并返回 ADDED`() = runBlocking {
        seedList("l1", "周末", updatedAt = 1_000L)
        db.placeDao().insert(TestDb.place("p1", "西湖"))

        val result = ops.addPlaceToList(PlaceListRelationParams("l1", "p1"))

        assertEquals("ADDED", result.status)
        assertEquals(1, result.placeCount)
        assertEquals(1, db.placeListDao().countInList("l1"))
    }

    @Test
    fun `addPlaceToList 重复调用返回 ALREADY_PRESENT 且不产生重复关系`() = runBlocking {
        seedList("l1", "周末", updatedAt = 1_000L)
        db.placeDao().insert(TestDb.place("p1", "西湖"))

        ops.addPlaceToList(PlaceListRelationParams("l1", "p1"))
        val again = ops.addPlaceToList(PlaceListRelationParams("l1", "p1"))

        assertEquals("ALREADY_PRESENT", again.status)
        assertEquals(1, again.placeCount)
        assertEquals(1, db.placeListDao().countInList("l1"))
    }

    @Test
    fun `addPlaceToList 两端不存在或 id 为空都报错`() = runBlocking {
        seedList("l1", "周末", updatedAt = 1_000L)
        db.placeDao().insert(TestDb.place("p1", "西湖"))

        assertFailure(AppFunctionErrorCode.ELEMENT_NOT_FOUND) {
            ops.addPlaceToList(PlaceListRelationParams("missing", "p1"))
        }
        assertFailure(AppFunctionErrorCode.ELEMENT_NOT_FOUND) {
            ops.addPlaceToList(PlaceListRelationParams("l1", "missing"))
        }
        assertFailure(AppFunctionErrorCode.INVALID_ARGUMENT) {
            ops.addPlaceToList(PlaceListRelationParams(null, "p1"))
        }
        assertFailure(AppFunctionErrorCode.INVALID_ARGUMENT) {
            ops.addPlaceToList(PlaceListRelationParams("l1", "   "))
        }
        assertEquals(0, db.placeListDao().countInList("l1"))
    }

    // ---------- removePlaceFromList ----------

    @Test
    fun `removePlaceFromList 只断关系不删点位`() = runBlocking {
        seedList("l1", "周末", updatedAt = 1_000L)
        db.placeDao().insert(TestDb.place("p1", "西湖"))
        db.placeListDao().insertIgnore(PlaceListEntity("p1", "l1", 0L))

        val result = ops.removePlaceFromList(PlaceListRelationParams("l1", "p1"))

        assertEquals("REMOVED", result.status)
        assertEquals(0, result.placeCount)
        assertEquals(0, db.placeListDao().countInList("l1"))
        assertNotNull(placeRepository.getById("p1"))
    }

    @Test
    fun `removePlaceFromList 关系不存在返回 ALREADY_ABSENT`() = runBlocking {
        seedList("l1", "周末", updatedAt = 1_000L)
        db.placeDao().insert(TestDb.place("p1", "西湖"))

        val result = ops.removePlaceFromList(PlaceListRelationParams("l1", "p1"))

        assertEquals("ALREADY_ABSENT", result.status)
        assertEquals(0, result.placeCount)
    }

    @Test
    fun `removePlaceFromList 主体不存在仍报错`() = runBlocking {
        seedList("l1", "周末", updatedAt = 1_000L)
        db.placeDao().insert(TestDb.place("p1", "西湖"))

        assertFailure(AppFunctionErrorCode.ELEMENT_NOT_FOUND) {
            ops.removePlaceFromList(PlaceListRelationParams("missing", "p1"))
        }
        assertFailure(AppFunctionErrorCode.ELEMENT_NOT_FOUND) {
            ops.removePlaceFromList(PlaceListRelationParams("l1", "missing"))
        }
    }

    // ---------- helpers ----------

    private suspend fun seedList(
        id: String,
        name: String,
        sortIndex: Int = 0,
        createdAt: Long = 1_000L,
        updatedAt: Long = createdAt,
        color: String? = null,
    ) {
        db.listDao().insert(ListEntity(id, name, color, sortIndex, createdAt, updatedAt))
    }

    private suspend fun assertFailure(
        expected: AppFunctionErrorCode,
        block: suspend () -> Unit,
    ) {
        try {
            block()
        } catch (failure: AppFunctionFailure) {
            assertEquals(expected, failure.code)
            return
        }
        fail("应当抛出 $expected")
    }
}
