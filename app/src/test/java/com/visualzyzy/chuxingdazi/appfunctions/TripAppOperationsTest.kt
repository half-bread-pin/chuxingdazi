package com.visualzyzy.chuxingdazi.appfunctions

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.visualzyzy.chuxingdazi.data.appfunctions.common.AppFunctionErrorCode
import com.visualzyzy.chuxingdazi.data.appfunctions.common.AppFunctionFailure
import com.visualzyzy.chuxingdazi.data.appfunctions.common.ConfirmationStore
import com.visualzyzy.chuxingdazi.data.appfunctions.common.InstallIdentity
import com.visualzyzy.chuxingdazi.data.appfunctions.common.RequestLedger
import com.visualzyzy.chuxingdazi.data.appfunctions.domain.TripAppOperations
import com.visualzyzy.chuxingdazi.data.appfunctions.model.AddPlacesToTripParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.CreateTripParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.GetTripDetailsParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.GetTripsParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.RemovePlaceFromTripParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.TripDateRange
import com.visualzyzy.chuxingdazi.data.appfunctions.model.UpdateTripParams
import com.visualzyzy.chuxingdazi.data.db.ChuxingdaziDatabase
import com.visualzyzy.chuxingdazi.data.db.TestDb
import com.visualzyzy.chuxingdazi.data.db.entity.PackingItemEntity
import com.visualzyzy.chuxingdazi.data.db.entity.ScheduleEntity
import com.visualzyzy.chuxingdazi.data.db.entity.TripEntity
import com.visualzyzy.chuxingdazi.data.db.entity.TripPlaceEntity
import com.visualzyzy.chuxingdazi.data.repo.PackingRepository
import com.visualzyzy.chuxingdazi.data.repo.PackingRepositoryImpl
import com.visualzyzy.chuxingdazi.data.repo.PlaceRepository
import com.visualzyzy.chuxingdazi.data.repo.PlaceRepositoryImpl
import com.visualzyzy.chuxingdazi.data.repo.ScheduleRepository
import com.visualzyzy.chuxingdazi.data.repo.TripRepository
import com.visualzyzy.chuxingdazi.data.repo.TripRepositoryImpl
import com.visualzyzy.chuxingdazi.data.repo.VersionedTripWrite
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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
 * 行程本体域应用服务：分页排序与三组计数、创建（账本 + 事务）、详情（跨天/分组/待安排）、
 * 版本化改行程、批量加入点位、危险移出点位（两阶段确认与 token 绑定）。
 *
 * 业务表用真实内存库；账本与确认 token 用真实实现 + 临时文件，覆盖 token 的一次性与绑定校验。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class TripAppOperationsTest {

    private lateinit var context: Context
    private lateinit var db: ChuxingdaziDatabase
    private lateinit var tripRepository: TripRepository
    private lateinit var placeRepository: PlaceRepository
    private lateinit var packingRepository: PackingRepository
    private lateinit var scheduleRepository: ScheduleRepository
    private lateinit var ledger: RequestLedger
    private lateinit var store: ConfirmationStore
    private lateinit var ops: TripAppOperations
    private lateinit var installFile: File
    private lateinit var tokenFile: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = TestDb.create()
        tripRepository = TripRepositoryImpl(db, db.tripDao(), db.tripPlaceDao(), db.scheduleDao(), db.placeDao())
        placeRepository = PlaceRepositoryImpl(
            db,
            db.placeDao(),
            db.placeListDao(),
            db.tripPlaceDao(),
            db.scheduleDao(),
            db.trafficLegDao(),
        )
        packingRepository = PackingRepositoryImpl(db, db.packingDao())
        scheduleRepository = ScheduleRepository(db.scheduleDao())
        installFile = File(context.cacheDir, "install-${System.nanoTime()}.json")
        val identity = InstallIdentity.load(installFile)
        ledger = RequestLedger(db, identity)
        tokenFile = File(context.cacheDir, "tokens-${System.nanoTime()}.json")
        store = ConfirmationStore(tokenFile, identity)
        ops = TripAppOperations(
            tripRepository = tripRepository,
            placeRepository = placeRepository,
            packingRepository = packingRepository,
            scheduleRepository = scheduleRepository,
            ledger = ledger,
            confirmationStore = store,
        )
    }

    @After
    fun tearDown() {
        if (installFile.exists()) installFile.delete()
        if (tokenFile.exists()) tokenFile.delete()
        TestDb.closeDb(db)
    }

    // ---------- getTrips ----------

    @Test
    fun `getTrips 按 createdAt 升序再按 id 稳定排序并带三组计数`() = runBlocking {
        insertTrip("t2", "第二", createdAt = 2_000, updatedAt = 2_000)
        insertTrip("t1", "第一", createdAt = 1_000, updatedAt = 1_000)
        insertTrip("t3", "第三", createdAt = 3_000, updatedAt = 3_000)
        seedPlace("p1")
        seedPlace("p2")
        addMember("t2", "p1")
        addMember("t2", "p2")
        insertSchedule("s1", "t2", "p1", "2026-12-01", 600, 660)
        db.packingDao().insert(packingItem("it1", "t2", done = true))
        db.packingDao().insert(packingItem("it2", "t2", done = false))

        val page = ops.getTrips(GetTripsParams(offset = null, limit = null))

        assertEquals(listOf("t1", "t2", "t3"), page.items.map { it.tripId })
        assertEquals(3, page.total)
        assertEquals(50, page.limit)
        assertFalse(page.hasMore)
        val second = page.items.first { it.tripId == "t2" }
        assertEquals(2, second.placeCount)
        assertEquals(1, second.scheduleCount)
        assertEquals(1, second.packingDone)
        assertEquals(2, second.packingTotal)
        assertEquals(2_000L, second.updatedAt)
        assertEquals(0, page.items.first { it.tripId == "t1" }.placeCount)
    }

    @Test
    fun `getTrips createdAt 相同再按 tripId 升序`() = runBlocking {
        insertTrip("tb", "B", createdAt = 5_000, updatedAt = 5_000)
        insertTrip("ta", "A", createdAt = 5_000, updatedAt = 5_000)

        val page = ops.getTrips(GetTripsParams(offset = null, limit = null))

        assertEquals(listOf("ta", "tb"), page.items.map { it.tripId })
    }

    @Test
    fun `getTrips 分页 hasMore 与偏移`() = runBlocking {
        (1..3).forEach { insertTrip("t$it", "行程$it", createdAt = it * 1_000L) }

        val page = ops.getTrips(GetTripsParams(offset = 1, limit = 1))

        assertEquals(1, page.items.size)
        assertEquals(3, page.total)
        assertEquals(1, page.offset)
        assertEquals(1, page.limit)
        assertTrue(page.hasMore)
    }

    @Test
    fun `getTrips limit 0 取默认 50`() = runBlocking {
        insertTrip("t1", "行程", createdAt = 1_000)

        val page = ops.getTrips(GetTripsParams(offset = null, limit = 0))

        assertEquals(50, page.limit)
    }

    @Test
    fun `getTrips 分页切片上的四项计数与总数正确`() = runBlocking {
        insertTrip("t1", "第一", createdAt = 1_000, updatedAt = 1_000)
        insertTrip("t2", "第二", createdAt = 2_000, updatedAt = 2_000)
        insertTrip("t3", "第三", createdAt = 3_000, updatedAt = 3_000)
        seedPlace("p1")
        seedPlace("p2")
        seedPlace("p3")

        // t2：2 点位、1 段安排、2 条物资（1 条已备）。
        addMember("t2", "p1")
        addMember("t2", "p2")
        insertSchedule("s1", "t2", "p1", "2026-12-01", 600, 660)
        db.packingDao().insert(packingItem("i1", "t2", done = true))
        db.packingDao().insert(packingItem("i2", "t2", done = false))

        // t3：1 点位、2 段安排、1 条物资（0 已备）。
        addMember("t3", "p3")
        insertSchedule("s2", "t3", "p3", "2026-12-02", 600, 660)
        insertSchedule("s3", "t3", "p3", "2026-12-03", 600, 660)
        db.packingDao().insert(packingItem("i3", "t3", done = false))

        val first = ops.getTrips(GetTripsParams(offset = 0, limit = 2))
        assertEquals(listOf("t1", "t2"), first.items.map { it.tripId })
        assertEquals(3, first.total)
        assertTrue(first.hasMore)
        val t1 = first.items.first { it.tripId == "t1" }
        assertEquals(0, t1.placeCount)
        assertEquals(0, t1.scheduleCount)
        assertEquals(0, t1.packingDone)
        assertEquals(0, t1.packingTotal)

        val second = ops.getTrips(GetTripsParams(offset = 1, limit = 2))
        assertEquals(listOf("t2", "t3"), second.items.map { it.tripId })
        assertEquals(3, second.total)
        assertFalse(second.hasMore)
        val t2 = second.items.first { it.tripId == "t2" }
        assertEquals(2, t2.placeCount)
        assertEquals(1, t2.scheduleCount)
        assertEquals(1, t2.packingDone)
        assertEquals(2, t2.packingTotal)
        val t3 = second.items.first { it.tripId == "t3" }
        assertEquals(1, t3.placeCount)
        assertEquals(2, t3.scheduleCount)
        assertEquals(0, t3.packingDone)
        assertEquals(1, t3.packingTotal)
    }

    @Test
    fun `getTrips 非法分页参数`() {
        assertFailure(AppFunctionErrorCode.INVALID_ARGUMENT) {
            ops.getTrips(GetTripsParams(offset = -1, limit = null))
        }
        assertFailure(AppFunctionErrorCode.INVALID_ARGUMENT) {
            ops.getTrips(GetTripsParams(offset = null, limit = -1))
        }
        assertFailure(AppFunctionErrorCode.LIMIT_EXCEEDED) {
            ops.getTrips(GetTripsParams(offset = null, limit = 201))
        }
    }

    // ---------- createTrip ----------

    @Test
    fun `createTrip 无日期无点位落库并返回摘要`() = runBlocking {
        val result = ops.createTrip(
            CreateTripParams(
                requestId = "req-1",
                name = "周末",
                startDate = null,
                endDate = null,
                initialPlaceIds = null,
            ),
        )

        assertEquals("周末", result.trip.name)
        assertNull(result.trip.startDate)
        assertNull(result.trip.endDate)
        assertEquals(0, result.trip.placeCount)
        assertEquals(0, result.trip.scheduleCount)
        assertEquals(0, result.trip.packingTotal)
        assertFalse(result.nameTruncated)
        assertNotNull(db.tripDao().getById(result.trip.tripId))
    }

    @Test
    fun `createTrip 日期成对且同日合法`() = runBlocking {
        val result = ops.createTrip(
            CreateTripParams(
                requestId = "req-2",
                name = "一日",
                startDate = LocalDate.parse("2026-12-12"),
                endDate = LocalDate.parse("2026-12-12"),
                initialPlaceIds = null,
            ),
        )

        assertEquals(LocalDate.parse("2026-12-12"), result.trip.startDate)
        assertEquals(LocalDate.parse("2026-12-12"), result.trip.endDate)
    }

    @Test
    fun `createTrip 拒绝单边日期`() {
        assertFailure(AppFunctionErrorCode.INVALID_ARGUMENT) {
            ops.createTrip(
                CreateTripParams(
                    requestId = "req-3",
                    name = "单边",
                    startDate = LocalDate.parse("2026-12-12"),
                    endDate = null,
                    initialPlaceIds = null,
                ),
            )
        }
    }

    @Test
    fun `createTrip 拒绝结束早于开始`() {
        assertFailure(AppFunctionErrorCode.INVALID_ARGUMENT) {
            ops.createTrip(
                CreateTripParams(
                    requestId = "req-4",
                    name = "倒序",
                    startDate = LocalDate.parse("2026-12-12"),
                    endDate = LocalDate.parse("2026-12-11"),
                    initialPlaceIds = null,
                ),
            )
        }
    }

    @Test
    fun `createTrip 拒绝缺失或空白 requestId`() {
        assertFailure(AppFunctionErrorCode.INVALID_ARGUMENT) {
            ops.createTrip(CreateTripParams(null, "x", null, null, null))
        }
        assertFailure(AppFunctionErrorCode.INVALID_ARGUMENT) {
            ops.createTrip(CreateTripParams("   ", "x", null, null, null))
        }
    }

    @Test
    fun `createTrip 名称超过 20 汉字宽截断并回传标记`() = runBlocking {
        val result = ops.createTrip(
            CreateTripParams("req-5", "一二三四五六七八九十一二三四五六七八九十一", null, null, null),
        )

        assertTrue(result.nameTruncated)
        assertEquals(20f, com.visualzyzy.chuxingdazi.data.common.NameWidth.widthOf(result.trip.name), 0.001f)
        assertEquals(result.trip.name, db.tripDao().getById(result.trip.tripId)?.name)
    }

    @Test
    fun `createTrip 点位不存在整体失败且不落行程`() {
        assertFailure(AppFunctionErrorCode.ELEMENT_NOT_FOUND) {
            ops.createTrip(CreateTripParams("req-6", "行程", null, null, listOf("missing")))
        }
        assertEquals(0, runBlocking { db.tripDao().getAll().size })
    }

    @Test
    fun `createTrip 初始点位去重并计入 placeCount`() = runBlocking {
        seedPlace("p1")

        val result = ops.createTrip(CreateTripParams("req-7", "行程", null, null, listOf("p1", " p1 ")))

        assertEquals(1, result.trip.placeCount)
        assertEquals(1, db.tripPlaceDao().countInTrip(result.trip.tripId))
    }

    @Test
    fun `createTrip 同 requestId 同参数重放首次结果`() = runBlocking {
        val first = ops.createTrip(CreateTripParams("req-8", "行程", null, null, null))
        val second = ops.createTrip(CreateTripParams("req-8", "行程", null, null, null))

        assertEquals(first.trip.tripId, second.trip.tripId)
        assertEquals(1, db.tripDao().getAll().size)
    }

    @Test
    fun `createTrip 同 requestId 不同参数报参数冲突`() = runBlocking {
        ops.createTrip(CreateTripParams("req-9", "行程", null, null, null))

        assertFailure(AppFunctionErrorCode.INVALID_ARGUMENT) {
            ops.createTrip(CreateTripParams("req-9", "另一个名字", null, null, null))
        }
    }

    @Test
    fun `createTrip 带日期重放保留日期与名称截断标记`() = runBlocking {
        val params = CreateTripParams(
            requestId = "req-10",
            name = "行程",
            startDate = LocalDate.parse("2026-12-01"),
            endDate = LocalDate.parse("2026-12-05"),
            initialPlaceIds = null,
        )

        val first = ops.createTrip(params)
        val second = ops.createTrip(params)

        assertEquals(first, second)
        assertEquals(LocalDate.parse("2026-12-01"), second.trip.startDate)
        assertEquals(LocalDate.parse("2026-12-05"), second.trip.endDate)
    }

    // ---------- getTripDetails ----------

    @Test
    fun `getTripDetails 行程不存在报未找到`() {
        assertFailure(AppFunctionErrorCode.ELEMENT_NOT_FOUND) {
            ops.getTripDetails(GetTripDetailsParams("missing"))
        }
    }

    @Test
    fun `getTripDetails tripId 为空报非法参数`() {
        assertFailure(AppFunctionErrorCode.INVALID_ARGUMENT) {
            ops.getTripDetails(GetTripDetailsParams("  "))
        }
    }

    @Test
    fun `getTripDetails 跨天段换算起止日期时间并按开始日分组`() = runBlocking {
        insertTrip("t1", "行程", startDate = "2026-12-01", endDate = "2026-12-10", updatedAt = 1_000)
        seedPlace("p1", "西湖")
        addMember("t1", "p1", addedAt = 10)
        insertSchedule("s1", "t1", "p1", "2026-12-05", 1320, 1530, updatedAt = 2_000)
        insertSchedule("s2", "t1", "p1", "2026-12-03", 600, 660)

        val details = ops.getTripDetails(GetTripDetailsParams("t1"))

        assertEquals(2, details.scheduleTotal)
        assertFalse(details.scheduleTruncated)
        assertEquals(listOf(LocalDate.parse("2026-12-03"), LocalDate.parse("2026-12-05")), details.days.map { it.day })
        val crossDay = details.days.last().segments.single()
        assertEquals("s1", crossDay.scheduleId)
        assertEquals(LocalDateTime.parse("2026-12-05T22:00"), crossDay.startAt)
        assertEquals(LocalDateTime.parse("2026-12-06T01:30"), crossDay.endAt)
        assertEquals(2_000L, crossDay.updatedAt)
        assertEquals("西湖", crossDay.placeName)
        assertEquals(1_000L, details.trip.updatedAt)
        assertEquals(2, details.trip.scheduleCount)
    }

    @Test
    fun `getTripDetails 返回全部点位与待安排池`() = runBlocking {
        insertTrip("t1", "行程", updatedAt = 1_000)
        seedPlace("p1", "西湖")
        seedPlace("p2", "灵隐")
        addMember("t1", "p1", addedAt = 20)
        addMember("t1", "p2", addedAt = 10)
        insertSchedule("s1", "t1", "p1", "2026-12-05", 600, 660)

        val details = ops.getTripDetails(GetTripDetailsParams("t1"))

        assertEquals(listOf("p2", "p1"), details.places.map { it.placeId })
        assertEquals(listOf(10L, 20L), details.places.map { it.addedAt })
        assertEquals(listOf("p2"), details.unscheduled.map { it.placeId })
        assertEquals("灵隐", details.unscheduled.single().name)
        assertEquals(2, details.trip.placeCount)
    }

    @Test
    fun `getTripDetails 安排超过 500 段截断`() = runBlocking {
        insertTrip("t1", "行程", updatedAt = 1_000)
        seedPlace("p1")
        addMember("t1", "p1")
        repeat(501) { index ->
            insertSchedule(
                id = "s$index",
                tripId = "t1",
                placeId = "p1",
                planDate = "2026-12-05",
                startMin = index % 1440,
                endMin = (index % 1440) + 30,
            )
        }

        val details = ops.getTripDetails(GetTripDetailsParams("t1"))

        assertEquals(501, details.scheduleTotal)
        assertTrue(details.scheduleTruncated)
        assertEquals(500, details.days.sumOf { it.segments.size })
    }

    // ---------- updateTrip ----------

    @Test
    fun `updateTrip 改名成功并推进版本`() = runBlocking {
        insertTrip("t1", "旧名", updatedAt = 1_000)

        val result = ops.updateTrip(
            UpdateTripParams("t1", 1_000, "新名", null, null),
        )

        assertEquals("APPLIED", result.status)
        assertEquals("新名", result.trip.name)
        assertTrue(result.trip.updatedAt > 1_000)
        assertEquals("新名", db.tripDao().getById("t1")?.name)
        assertNull(result.confirmationToken)
    }

    @Test
    fun `updateTrip 同名幂等不推进版本`() = runBlocking {
        insertTrip("t1", "同名", updatedAt = 1_000)

        val result = ops.updateTrip(UpdateTripParams("t1", 1_000, "同名", null, null))

        assertEquals("APPLIED", result.status)
        assertEquals(1_000L, result.trip.updatedAt)
        assertEquals(1_000L, db.tripDao().getById("t1")?.updatedAt)
    }

    @Test
    fun `updateTrip 名称超宽截断并回传标记`() = runBlocking {
        insertTrip("t1", "旧名", updatedAt = 1_000)

        val result = ops.updateTrip(
            UpdateTripParams("t1", 1_000, "一二三四五六七八九十一二三四五六七八九十一", null, null),
        )

        assertTrue(result.nameTruncated)
        assertEquals(20f, com.visualzyzy.chuxingdazi.data.common.NameWidth.widthOf(result.trip.name), 0.001f)
    }

    @Test
    fun `updateTrip 拒绝 0 或缺失版本`() {
        assertFailure(AppFunctionErrorCode.INVALID_ARGUMENT) {
            ops.updateTrip(UpdateTripParams("t1", null, "名", null, null))
        }
        assertFailure(AppFunctionErrorCode.INVALID_ARGUMENT) {
            ops.updateTrip(UpdateTripParams("t1", 0, "名", null, null))
        }
    }

    @Test
    fun `updateTrip 拒绝没有任何改动`() {
        assertFailure(AppFunctionErrorCode.INVALID_ARGUMENT) {
            ops.updateTrip(UpdateTripParams("t1", 1, null, null, null))
        }
    }

    @Test
    fun `updateTrip 拒绝 dateRange 只有一侧或倒序`() {
        assertFailure(AppFunctionErrorCode.INVALID_ARGUMENT) {
            ops.updateTrip(
                UpdateTripParams(
                    "t1", 1, null,
                    TripDateRange(LocalDate.parse("2026-12-01"), null),
                    null,
                ),
            )
        }
        assertFailure(AppFunctionErrorCode.INVALID_ARGUMENT) {
            ops.updateTrip(
                UpdateTripParams(
                    "t1", 1, null,
                    TripDateRange(LocalDate.parse("2026-12-02"), LocalDate.parse("2026-12-01")),
                    null,
                ),
            )
        }
    }

    @Test
    fun `updateTrip 版本过期返回 CONFLICT 且不写`() = runBlocking {
        insertTrip("t1", "旧名", updatedAt = 1_000)

        val result = ops.updateTrip(UpdateTripParams("t1", 999, "新名", null, null))

        assertEquals("CONFLICT", result.status)
        assertEquals(1_000L, result.trip.updatedAt)
        assertEquals("旧名", db.tripDao().getById("t1")?.name)
    }

    @Test
    fun `updateTrip 行程不存在报未找到`() {
        assertFailure(AppFunctionErrorCode.ELEMENT_NOT_FOUND) {
            ops.updateTrip(UpdateTripParams("missing", 1, "名", null, null))
        }
    }

    @Test
    fun `updateTrip 扩大日期影响为 0 不要求 token`() = runBlocking {
        insertTrip("t1", "行程", startDate = "2026-12-05", endDate = "2026-12-06", updatedAt = 1_000)
        seedPlace("p1")
        addMember("t1", "p1")
        insertSchedule("s1", "t1", "p1", "2026-12-05", 600, 660)

        val result = ops.updateTrip(
            UpdateTripParams(
                "t1", 1_000, null,
                TripDateRange(LocalDate.parse("2026-12-01"), LocalDate.parse("2026-12-10")),
                null,
            ),
        )

        assertEquals("APPLIED", result.status)
        assertNull(result.confirmationToken)
        assertEquals(0, result.movedBackToUnscheduled)
        assertEquals("2026-12-01", db.tripDao().getById("t1")?.startDate)
    }

    @Test
    fun `updateTrip 相同日期只改名不要求 token`() = runBlocking {
        insertTrip("t1", "旧名", startDate = "2026-12-01", endDate = "2026-12-10", updatedAt = 1_000)

        val result = ops.updateTrip(
            UpdateTripParams(
                "t1", 1_000, "新名",
                TripDateRange(LocalDate.parse("2026-12-01"), LocalDate.parse("2026-12-10")),
                null,
            ),
        )

        assertEquals("APPLIED", result.status)
        assertEquals("新名", result.trip.name)
        assertNull(result.confirmationToken)
    }

    @Test
    fun `updateTrip 缩小日期有影响时第一次不写库`() = runBlocking {
        insertTrip("t1", "行程", startDate = "2026-12-01", endDate = "2026-12-31", updatedAt = 1_000)
        seedPlace("p1")
        addMember("t1", "p1")
        insertSchedule("s1", "t1", "p1", "2026-12-05", 600, 660)
        insertSchedule("s2", "t1", "p1", "2026-12-06", 600, 660)

        val result = ops.updateTrip(
            UpdateTripParams(
                "t1", 1_000, null,
                TripDateRange(LocalDate.parse("2026-12-10"), LocalDate.parse("2026-12-20")),
                null,
            ),
        )

        assertEquals("REQUIRES_CONFIRMATION", result.status)
        assertEquals(2, result.affectedSegments)
        assertEquals(0, result.movedBackToUnscheduled)
        assertNotNull(result.confirmationToken)
        // 不写库：日期、版本、安排行数全部不变。
        assertEquals("2026-12-01", db.tripDao().getById("t1")?.startDate)
        assertEquals(1_000L, db.tripDao().getById("t1")?.updatedAt)
        assertEquals(2, db.scheduleDao().allForBackup().size)
    }

    @Test
    fun `updateTrip 带正确 token 提交并移回区间外安排`() = runBlocking {
        insertTrip("t1", "行程", startDate = "2026-12-01", endDate = "2026-12-31", updatedAt = 1_000)
        seedPlace("p1")
        addMember("t1", "p1")
        insertSchedule("s1", "t1", "p1", "2026-12-05", 600, 660)
        val preview = ops.updateTrip(
            UpdateTripParams(
                "t1", 1_000, null,
                TripDateRange(LocalDate.parse("2026-12-10"), LocalDate.parse("2026-12-20")),
                null,
            ),
        )
        assertEquals("REQUIRES_CONFIRMATION", preview.status)

        val applied = ops.updateTrip(
            UpdateTripParams(
                "t1", 1_000, null,
                TripDateRange(LocalDate.parse("2026-12-10"), LocalDate.parse("2026-12-20")),
                preview.confirmationToken,
            ),
        )

        assertEquals("APPLIED", applied.status)
        assertEquals(1, applied.affectedSegments)
        assertEquals(1, applied.movedBackToUnscheduled)
        assertEquals(0, db.scheduleDao().allForBackup().size)
        assertTrue(applied.trip.updatedAt > 1_000)
        assertEquals(0, store.activeCount())
    }

    @Test
    fun `updateTrip 错误 token 不执行且要求重新确认`() = runBlocking {
        insertTrip("t1", "行程", startDate = "2026-12-01", endDate = "2026-12-31", updatedAt = 1_000)
        seedPlace("p1")
        addMember("t1", "p1")
        insertSchedule("s1", "t1", "p1", "2026-12-05", 600, 660)

        val result = ops.updateTrip(
            UpdateTripParams(
                "t1", 1_000, null,
                TripDateRange(LocalDate.parse("2026-12-10"), LocalDate.parse("2026-12-20")),
                "not-a-real-token",
            ),
        )

        assertEquals("REQUIRES_CONFIRMATION", result.status)
        assertNotNull(result.confirmationToken)
        assertEquals("2026-12-01", db.tripDao().getById("t1")?.startDate)
        assertEquals(1, db.scheduleDao().allForBackup().size)
    }

    @Test
    fun `updateTrip 预览后新增一段安排必须重新确认`() = runBlocking {
        insertTrip("t1", "行程", startDate = "2026-12-01", endDate = "2026-12-31", updatedAt = 1_000)
        seedPlace("p1")
        addMember("t1", "p1")
        insertSchedule("s1", "t1", "p1", "2026-12-05", 600, 660)
        val preview = ops.updateTrip(
            UpdateTripParams(
                "t1", 1_000, null,
                TripDateRange(LocalDate.parse("2026-12-10"), LocalDate.parse("2026-12-20")),
                null,
            ),
        )
        assertEquals(1, preview.affectedSegments)

        // 用遗留写入（不推进行程版本）模拟「绕过 AI 的段级修改」：影响集合变了，行程版本没变。
        insertSchedule("s2", "t1", "p1", "2026-12-06", 600, 660)

        val again = ops.updateTrip(
            UpdateTripParams(
                "t1", 1_000, null,
                TripDateRange(LocalDate.parse("2026-12-10"), LocalDate.parse("2026-12-20")),
                preview.confirmationToken,
            ),
        )

        assertEquals("REQUIRES_CONFIRMATION", again.status)
        assertEquals(2, again.affectedSegments)
        assertNotEquals(preview.confirmationToken, again.confirmationToken)
        assertEquals("2026-12-01", db.tripDao().getById("t1")?.startDate)
        assertEquals(2, db.scheduleDao().allForBackup().size)
    }

    @Test
    fun `updateTrip 预览后行程版本被外部改动返回 CONFLICT 而不是重新确认`() = runBlocking {
        insertTrip("t1", "行程", startDate = "2026-12-01", endDate = "2026-12-31", updatedAt = 1_000)
        seedPlace("p1")
        addMember("t1", "p1")
        insertSchedule("s1", "t1", "p1", "2026-12-05", 600, 660)
        val preview = ops.updateTrip(
            UpdateTripParams(
                "t1", 1_000, null,
                TripDateRange(LocalDate.parse("2026-12-10"), LocalDate.parse("2026-12-20")),
                null,
            ),
        )
        assertEquals("REQUIRES_CONFIRMATION", preview.status)

        // 外部按版本化入口改名，推进行程聚合版本；受影响段集合本身没有变化。
        tripRepository.updateTripVersioned("t1", 1_000, "外部改名", null, null)

        val again = ops.updateTrip(
            UpdateTripParams(
                "t1", 1_000, null,
                TripDateRange(LocalDate.parse("2026-12-10"), LocalDate.parse("2026-12-20")),
                preview.confirmationToken,
            ),
        )

        assertEquals("CONFLICT", again.status)
        assertNull(again.confirmationToken)
        assertEquals("外部改名", db.tripDao().getById("t1")?.name)
        assertEquals(1, db.scheduleDao().allForBackup().size)
    }

    @Test
    fun `updateTrip 已消费 token 不能再次使用`() = runBlocking {
        insertTrip("t1", "行程", startDate = "2026-12-01", endDate = "2026-12-31", updatedAt = 1_000)
        seedPlace("p1")
        addMember("t1", "p1")
        insertSchedule("s1", "t1", "p1", "2026-12-05", 600, 660)
        val preview = ops.updateTrip(
            UpdateTripParams(
                "t1", 1_000, null,
                TripDateRange(LocalDate.parse("2026-12-10"), LocalDate.parse("2026-12-20")),
                null,
            ),
        )
        val applied = ops.updateTrip(
            UpdateTripParams(
                "t1", 1_000, null,
                TripDateRange(LocalDate.parse("2026-12-10"), LocalDate.parse("2026-12-20")),
                preview.confirmationToken,
            ),
        )
        assertEquals("APPLIED", applied.status)

        val reuse = ops.updateTrip(
            UpdateTripParams(
                "t1", applied.trip.updatedAt, null,
                TripDateRange(LocalDate.parse("2026-12-12"), LocalDate.parse("2026-12-18")),
                preview.confirmationToken,
            ),
        )

        // 影响为 0（已无可移回段）时不需要 token，token 重放不会生效也不会报错。
        assertEquals("APPLIED", reuse.status)
        assertEquals(0, reuse.movedBackToUnscheduled)
    }

    // ---------- addPlacesToTrip ----------

    @Test
    fun `addPlacesToTrip 新增并推进版本`() = runBlocking {
        insertTrip("t1", "行程", updatedAt = 1_000)
        seedPlace("p1")
        seedPlace("p2")

        val result = ops.addPlacesToTrip(AddPlacesToTripParams("t1", listOf("p1", "p2")))

        assertEquals(2, result.added)
        assertEquals(0, result.alreadyPresent)
        assertTrue(result.tripUpdatedAt > 1_000)
        assertEquals(2, db.tripPlaceDao().countInTrip("t1"))
    }

    @Test
    fun `addPlacesToTrip 部分已存在只统计实际新增且仍推进版本`() = runBlocking {
        insertTrip("t1", "行程", updatedAt = 1_000)
        seedPlace("p1")
        seedPlace("p2")
        addMember("t1", "p1")

        val result = ops.addPlacesToTrip(AddPlacesToTripParams("t1", listOf("p1", "p2")))

        assertEquals(1, result.added)
        assertEquals(1, result.alreadyPresent)
        assertTrue(result.tripUpdatedAt > 1_000)
    }

    @Test
    fun `addPlacesToTrip 全部已存在不推进版本`() = runBlocking {
        insertTrip("t1", "行程", updatedAt = 1_000)
        seedPlace("p1")
        addMember("t1", "p1")

        val result = ops.addPlacesToTrip(AddPlacesToTripParams("t1", listOf("p1")))

        assertEquals(0, result.added)
        assertEquals(1, result.alreadyPresent)
        assertEquals(1_000L, result.tripUpdatedAt)
        assertEquals(1_000L, db.tripDao().getById("t1")?.updatedAt)
    }

    @Test
    fun `addPlacesToTrip 空列表返回零且行程存在校验`() = runBlocking {
        insertTrip("t1", "行程", updatedAt = 1_000)

        val result = ops.addPlacesToTrip(AddPlacesToTripParams("t1", null))

        assertEquals(0, result.added)
        assertEquals(0, result.alreadyPresent)
        assertEquals(1_000L, result.tripUpdatedAt)
    }

    @Test
    fun `addPlacesToTrip 点位不存在整体失败`() = runBlocking {
        insertTrip("t1", "行程", updatedAt = 1_000)
        seedPlace("p1")

        assertFailureSuspending(AppFunctionErrorCode.ELEMENT_NOT_FOUND) {
            ops.addPlacesToTrip(AddPlacesToTripParams("t1", listOf("p1", "missing")))
        }
        assertEquals(0, db.tripPlaceDao().countInTrip("t1"))
    }

    @Test
    fun `addPlacesToTrip 行程不存在报未找到`() {
        assertFailure(AppFunctionErrorCode.ELEMENT_NOT_FOUND) {
            ops.addPlacesToTrip(AddPlacesToTripParams("missing", listOf("p1")))
        }
    }

    @Test
    fun `addPlacesToTrip 去重后超过 200 个报超限`() {
        val ids = (1..201).map { "p$it" }

        assertFailure(AppFunctionErrorCode.LIMIT_EXCEEDED) {
            ops.addPlacesToTrip(AddPlacesToTripParams("t1", ids))
        }
    }

    @Test
    fun `addPlacesToTrip tripId 为空报非法参数`() {
        assertFailure(AppFunctionErrorCode.INVALID_ARGUMENT) {
            ops.addPlacesToTrip(AddPlacesToTripParams("  ", listOf("p1")))
        }
    }

    // ---------- removePlaceFromTrip ----------

    @Test
    fun `removePlaceFromTrip 无安排直接移出并推进版本`() = runBlocking {
        insertTrip("t1", "行程", updatedAt = 1_000)
        seedPlace("p1")
        addMember("t1", "p1")

        val result = ops.removePlaceFromTrip(
            RemovePlaceFromTripParams("t1", "p1", 1_000, null),
        )

        assertEquals("APPLIED", result.status)
        assertEquals(0, result.removedSchedules)
        assertTrue(result.tripUpdatedAt > 1_000)
        assertEquals(0, db.tripPlaceDao().countInTrip("t1"))
        assertNotNull(db.placeDao().getById("p1"))
    }

    @Test
    fun `removePlaceFromTrip 有安排第一次只预览不写库`() = runBlocking {
        insertTrip("t1", "行程", updatedAt = 1_000)
        seedPlace("p1")
        addMember("t1", "p1")
        insertSchedule("s1", "t1", "p1", "2026-12-05", 600, 660)
        insertSchedule("s2", "t1", "p1", "2026-12-06", 600, 660)

        val result = ops.removePlaceFromTrip(
            RemovePlaceFromTripParams("t1", "p1", 1_000, null),
        )

        assertEquals("REQUIRES_CONFIRMATION", result.status)
        assertEquals(2, result.removedSchedules)
        assertEquals(1_000L, result.tripUpdatedAt)
        assertNotNull(result.confirmationToken)
        assertEquals(1, db.tripPlaceDao().countInTrip("t1"))
        assertEquals(2, db.scheduleDao().allForBackup().size)
        assertEquals(1_000L, db.tripDao().getById("t1")?.updatedAt)
    }

    @Test
    fun `removePlaceFromTrip 带 token 级联删除且段数准确`() = runBlocking {
        insertTrip("t1", "行程", updatedAt = 1_000)
        insertTrip("t2", "另一行程", updatedAt = 1_000)
        seedPlace("p1")
        addMember("t1", "p1")
        addMember("t2", "p1")
        insertSchedule("s1", "t1", "p1", "2026-12-05", 600, 660)
        insertSchedule("s2", "t1", "p1", "2026-12-06", 600, 660)
        insertSchedule("s3", "t2", "p1", "2026-12-05", 600, 660)
        val preview = ops.removePlaceFromTrip(
            RemovePlaceFromTripParams("t1", "p1", 1_000, null),
        )

        val applied = ops.removePlaceFromTrip(
            RemovePlaceFromTripParams("t1", "p1", 1_000, preview.confirmationToken),
        )

        assertEquals("APPLIED", applied.status)
        assertEquals(2, applied.removedSchedules)
        assertEquals(0, db.tripPlaceDao().countInTrip("t1"))
        assertEquals(1, db.scheduleDao().allForBackup().size)
        assertEquals("t2", db.scheduleDao().allForBackup().single().tripId)
        // 点位本身与另一行程成员关系保留。
        assertNotNull(db.placeDao().getById("p1"))
        assertEquals(1, db.tripPlaceDao().countInTrip("t2"))
        assertEquals(0, store.activeCount())
    }

    @Test
    fun `removePlaceFromTrip 重复调用返回 ALREADY_ABSENT 且不推进版本`() = runBlocking {
        insertTrip("t1", "行程", updatedAt = 1_000)
        seedPlace("p1")
        addMember("t1", "p1")
        val applied = ops.removePlaceFromTrip(
            RemovePlaceFromTripParams("t1", "p1", 1_000, null),
        )
        assertEquals("APPLIED", applied.status)

        val again = ops.removePlaceFromTrip(
            RemovePlaceFromTripParams("t1", "p1", applied.tripUpdatedAt, null),
        )

        assertEquals("ALREADY_ABSENT", again.status)
        assertEquals(applied.tripUpdatedAt, again.tripUpdatedAt)
        assertEquals(applied.tripUpdatedAt, db.tripDao().getById("t1")?.updatedAt)
    }

    @Test
    fun `removePlaceFromTrip 从未加入的点位返回 ALREADY_ABSENT`() = runBlocking {
        insertTrip("t1", "行程", updatedAt = 1_000)
        seedPlace("p1")

        val result = ops.removePlaceFromTrip(
            RemovePlaceFromTripParams("t1", "p1", 1_000, null),
        )

        assertEquals("ALREADY_ABSENT", result.status)
        assertEquals(0, result.removedSchedules)
        assertEquals(1_000L, db.tripDao().getById("t1")?.updatedAt)
    }

    @Test
    fun `removePlaceFromTrip 行程或点位不存在报未找到`() {
        assertFailure(AppFunctionErrorCode.ELEMENT_NOT_FOUND) {
            ops.removePlaceFromTrip(RemovePlaceFromTripParams("missing", "p1", 1, null))
        }
    }

    @Test
    fun `removePlaceFromTrip 点位不存在报未找到`() = runBlocking {
        insertTrip("t1", "行程", updatedAt = 1_000)

        assertFailureSuspending(AppFunctionErrorCode.ELEMENT_NOT_FOUND) {
            ops.removePlaceFromTrip(RemovePlaceFromTripParams("t1", "missing", 1_000, null))
        }
    }

    @Test
    fun `removePlaceFromTrip 拒绝非正版本`() {
        assertFailure(AppFunctionErrorCode.INVALID_ARGUMENT) {
            ops.removePlaceFromTrip(RemovePlaceFromTripParams("t1", "p1", null, null))
        }
        assertFailure(AppFunctionErrorCode.INVALID_ARGUMENT) {
            ops.removePlaceFromTrip(RemovePlaceFromTripParams("t1", "p1", 0, null))
        }
    }

    @Test
    fun `removePlaceFromTrip 版本过期返回 CONFLICT 且一段不删`() = runBlocking {
        insertTrip("t1", "行程", updatedAt = 1_000)
        seedPlace("p1")
        addMember("t1", "p1")
        insertSchedule("s1", "t1", "p1", "2026-12-05", 600, 660)

        val result = ops.removePlaceFromTrip(
            RemovePlaceFromTripParams("t1", "p1", 999, null),
        )

        assertEquals("CONFLICT", result.status)
        assertEquals(1_000L, result.tripUpdatedAt)
        assertEquals(1, db.tripPlaceDao().countInTrip("t1"))
        assertEquals(1, db.scheduleDao().allForBackup().size)
        assertEquals(1_000L, db.tripDao().getById("t1")?.updatedAt)
    }

    @Test
    fun `updateTrip 已消费 token 后并发版本变化返回 CONFLICT 而不是重新确认`() = runBlocking {
        insertTrip("t1", "行程", startDate = "2026-12-01", endDate = "2026-12-31", updatedAt = 1_000)
        seedPlace("p1")
        addMember("t1", "p1")
        insertSchedule("s1", "t1", "p1", "2026-12-05", 600, 660)
        val preview = ops.updateTrip(
            UpdateTripParams(
                "t1", 1_000, null,
                TripDateRange(LocalDate.parse("2026-12-10"), LocalDate.parse("2026-12-20")),
                null,
            ),
        )
        assertEquals("REQUIRES_CONFIRMATION", preview.status)

        val racingRepository = object : TripRepository by tripRepository {
            private var raced = false
            override suspend fun updateTripVersioned(
                tripId: String,
                expectedUpdatedAt: Long,
                newName: String?,
                startDate: String?,
                endDate: String?,
            ): VersionedTripWrite {
                if (!raced) {
                    raced = true
                    tripRepository.updateTripVersioned(tripId, expectedUpdatedAt, "外部改名", null, null)
                }
                return tripRepository.updateTripVersioned(
                    tripId, expectedUpdatedAt, newName, startDate, endDate,
                )
            }
        }
        val racingOps = TripAppOperations(
            tripRepository = racingRepository,
            placeRepository = placeRepository,
            packingRepository = packingRepository,
            scheduleRepository = scheduleRepository,
            ledger = ledger,
            confirmationStore = store,
        )

        val result = racingOps.updateTrip(
            UpdateTripParams(
                "t1", 1_000, null,
                TripDateRange(LocalDate.parse("2026-12-10"), LocalDate.parse("2026-12-20")),
                preview.confirmationToken,
            ),
        )

        assertEquals("CONFLICT", result.status)
        assertNull(result.confirmationToken)
        assertEquals("外部改名", db.tripDao().getById("t1")?.name)
        assertEquals(1, db.scheduleDao().allForBackup().size)
    }

    @Test
    fun `removePlaceFromTrip 已消费 token 后并发版本变化返回 CONFLICT 而不是重新确认`() = runBlocking {
        insertTrip("t1", "行程", startDate = "2026-12-01", endDate = "2026-12-31", updatedAt = 1_000)
        seedPlace("p1")
        addMember("t1", "p1")
        insertSchedule("s1", "t1", "p1", "2026-12-05", 600, 660)
        val preview = ops.removePlaceFromTrip(
            RemovePlaceFromTripParams("t1", "p1", 1_000, null),
        )
        assertEquals("REQUIRES_CONFIRMATION", preview.status)

        val racingRepository = object : TripRepository by tripRepository {
            private var raced = false
            override suspend fun removePlaceVersioned(
                tripId: String,
                placeId: String,
                expectedUpdatedAt: Long,
            ): Pair<Int, TripEntity> {
                if (!raced) {
                    raced = true
                    tripRepository.updateTripVersioned(tripId, expectedUpdatedAt, "外部改名", null, null)
                }
                return tripRepository.removePlaceVersioned(tripId, placeId, expectedUpdatedAt)
            }
        }
        val racingOps = TripAppOperations(
            tripRepository = racingRepository,
            placeRepository = placeRepository,
            packingRepository = packingRepository,
            scheduleRepository = scheduleRepository,
            ledger = ledger,
            confirmationStore = store,
        )

        val result = racingOps.removePlaceFromTrip(
            RemovePlaceFromTripParams("t1", "p1", 1_000, preview.confirmationToken),
        )

        assertEquals("CONFLICT", result.status)
        assertNull(result.confirmationToken)
        assertEquals("外部改名", db.tripDao().getById("t1")?.name)
        assertEquals(1, db.scheduleDao().allForBackup().size)
        assertTrue(tripRepository.isPlaceInTrip("t1", "p1"))
    }

    @Test
    fun `removePlaceFromTrip 预览后新增安排必须重新确认`() = runBlocking {
        insertTrip("t1", "行程", updatedAt = 1_000)
        seedPlace("p1")
        addMember("t1", "p1")
        insertSchedule("s1", "t1", "p1", "2026-12-05", 600, 660)
        val preview = ops.removePlaceFromTrip(
            RemovePlaceFromTripParams("t1", "p1", 1_000, null),
        )
        assertEquals(1, preview.removedSchedules)

        // 绕过 AI 的段级写入：行程版本不变，段集合变了。
        insertSchedule("s2", "t1", "p1", "2026-12-06", 600, 660)

        val again = ops.removePlaceFromTrip(
            RemovePlaceFromTripParams("t1", "p1", 1_000, preview.confirmationToken),
        )

        assertEquals("REQUIRES_CONFIRMATION", again.status)
        assertEquals(2, again.removedSchedules)
        assertEquals(1, db.tripPlaceDao().countInTrip("t1"))
        assertEquals(2, db.scheduleDao().allForBackup().size)
    }

    @Test
    fun `removePlaceFromTrip 段版本变化让旧 token 失效`() = runBlocking {
        insertTrip("t1", "行程", updatedAt = 1_000)
        seedPlace("p1")
        addMember("t1", "p1")
        insertSchedule("s1", "t1", "p1", "2026-12-05", 600, 660)
        val preview = ops.removePlaceFromTrip(
            RemovePlaceFromTripParams("t1", "p1", 1_000, null),
        )

        val existing = db.scheduleDao().getById("s1")!!
        db.scheduleDao().update(existing.copy(startMin = 700, endMin = 760, updatedAt = 2_000))

        val again = ops.removePlaceFromTrip(
            RemovePlaceFromTripParams("t1", "p1", 1_000, preview.confirmationToken),
        )

        assertEquals("REQUIRES_CONFIRMATION", again.status)
        assertNotEquals(preview.confirmationToken, again.confirmationToken)
        assertEquals(1, db.tripPlaceDao().countInTrip("t1"))
    }

    @Test
    fun `removePlaceFromTrip tripId 为空报非法参数`() {
        assertFailure(AppFunctionErrorCode.INVALID_ARGUMENT) {
            ops.removePlaceFromTrip(RemovePlaceFromTripParams(null, "p1", 1, null))
        }
    }

    // ---------- 辅助 ----------

    private suspend fun insertTrip(
        id: String,
        name: String,
        startDate: String? = null,
        endDate: String? = null,
        createdAt: Long = 1_000L,
        updatedAt: Long = 1_000L,
    ) {
        db.tripDao().insert(TripEntity(id, name, startDate, endDate, createdAt, updatedAt))
    }

    private suspend fun seedPlace(id: String, name: String = "点位-$id") {
        db.placeDao().insert(TestDb.place(id, name))
    }

    private suspend fun addMember(tripId: String, placeId: String, addedAt: Long = 1_000L) {
        db.tripPlaceDao().insertIgnore(TripPlaceEntity(tripId, placeId, addedAt))
    }

    private suspend fun insertSchedule(
        id: String,
        tripId: String,
        placeId: String,
        planDate: String,
        startMin: Int,
        endMin: Int,
        updatedAt: Long = 1_000L,
    ) {
        db.scheduleDao().insert(
            ScheduleEntity(
                id = id,
                tripId = tripId,
                placeId = placeId,
                planDate = planDate,
                startMin = startMin,
                endMin = endMin,
                createdAt = 1_000L,
                updatedAt = updatedAt,
            ),
        )
    }

    private fun packingItem(id: String, tripId: String, done: Boolean): PackingItemEntity =
        PackingItemEntity(
            id = id,
            tripId = tripId,
            name = "物品$id",
            isDone = done,
            sortOrder = 0,
            createdAt = 1_000L,
            updatedAt = 1_000L,
        )

    private fun assertFailure(expected: AppFunctionErrorCode, block: suspend () -> Unit) {
        try {
            runBlocking { block() }
            fail("应当抛出 AppFunctionFailure($expected)")
        } catch (failure: AppFunctionFailure) {
            assertEquals(expected, failure.code)
        }
    }

    private suspend fun assertFailureSuspending(
        expected: AppFunctionErrorCode,
        block: suspend () -> Unit,
    ) {
        try {
            block()
            fail("应当抛出 AppFunctionFailure($expected)")
        } catch (failure: AppFunctionFailure) {
            assertEquals(expected, failure.code)
        }
    }
}
