package com.visualzyzy.chuxingdazi.appfunctions

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.visualzyzy.chuxingdazi.data.appfunctions.common.AppFunctionErrorCode
import com.visualzyzy.chuxingdazi.data.appfunctions.common.AppFunctionFailure
import com.visualzyzy.chuxingdazi.data.appfunctions.common.ConfirmationStore
import com.visualzyzy.chuxingdazi.data.appfunctions.common.InstallIdentity
import com.visualzyzy.chuxingdazi.data.appfunctions.common.RequestLedger
import com.visualzyzy.chuxingdazi.data.appfunctions.domain.TripAppOperations
import com.visualzyzy.chuxingdazi.data.appfunctions.model.AddPackingItemParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.CancelScheduleSegmentParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.GetPackingItemsParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.RescheduleSegmentParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.ScheduleSegmentParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.SetPackingItemDoneParams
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
import com.visualzyzy.chuxingdazi.data.repo.VersionConflictException
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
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
 * 安排域（#19/#20/#21）与物资域（#25/#26/#27）应用服务。
 *
 * 覆盖重点：
 * - 时间换算：整分、0 分钟、跨天、恰好 30 天、超 30 天、秒/纳秒非 0、不做吸附；
 * - 警示：重叠与区间外只提示不拦；
 * - 版本：段版本、幂等不推进、同毫秒连续写入仍严格递增；
 * - 确认：取消安排首次不写库、错误 token 不执行、token 绑定段版本 + 行程聚合版本；
 * - 物资：filter 三态下 `filteredTotal`/`hasMore`、跨行程隔离、100 字宽截断。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class SchedulePackingAppOperationsTest {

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

    // ---------- #19 scheduleSegment：时间规则 ----------

    @Test
    fun `scheduleSegment 0 分钟合法且起止相同`() = runBlocking {
        seedTripWithPlace()

        val result = ops.scheduleSegment(
            ScheduleSegmentParams(
                requestId = "r1",
                tripId = "t1",
                placeId = "p1",
                startDate = LocalDate.of(2026, 12, 1),
                startTime = LocalTime.of(10, 0),
                endDate = LocalDate.of(2026, 12, 1),
                endTime = LocalTime.of(10, 0),
            ),
        )

        assertEquals(LocalDateTime.of(2026, 12, 1, 10, 0), result.segment.startAt)
        assertEquals(LocalDateTime.of(2026, 12, 1, 10, 0), result.segment.endAt)
        assertEquals(1, db.scheduleDao().allForBackup().size)
        assertTrue(result.tripUpdatedAt > 1_000L)
    }

    @Test
    fun `scheduleSegment 跨天给出明确结束日期时间`() = runBlocking {
        seedTripWithPlace()

        val result = ops.scheduleSegment(
            ScheduleSegmentParams(
                requestId = "r1",
                tripId = "t1",
                placeId = "p1",
                startDate = LocalDate.of(2026, 12, 1),
                startTime = LocalTime.of(22, 0),
                endDate = LocalDate.of(2026, 12, 2),
                endTime = LocalTime.of(1, 30),
            ),
        )

        assertEquals(LocalDateTime.of(2026, 12, 1, 22, 0), result.segment.startAt)
        assertEquals(LocalDateTime.of(2026, 12, 2, 1, 30), result.segment.endAt)
        val stored = db.scheduleDao().getById(result.segment.scheduleId)!!
        assertEquals("2026-12-01", stored.planDate)
        assertEquals(1320, stored.startMin)
        assertEquals(1530, stored.endMin)
    }

    @Test
    fun `scheduleSegment 恰好 30 天合法`() = runBlocking {
        seedTripWithPlace()

        val result = ops.scheduleSegment(
            ScheduleSegmentParams(
                requestId = "r1",
                tripId = "t1",
                placeId = "p1",
                startDate = LocalDate.of(2026, 1, 1),
                startTime = LocalTime.of(0, 0),
                endDate = LocalDate.of(2026, 1, 31),
                endTime = LocalTime.of(0, 0),
            ),
        )

        assertEquals(LocalDateTime.of(2026, 1, 31, 0, 0), result.segment.endAt)
        assertEquals(43200, db.scheduleDao().getById(result.segment.scheduleId)!!.endMin)
    }

    @Test
    fun `scheduleSegment 超 30 天拒绝`() = runBlocking {
        seedTripWithPlace()

        assertFailure(AppFunctionErrorCode.INVALID_ARGUMENT) {
            ops.scheduleSegment(
                ScheduleSegmentParams(
                    requestId = "r1",
                    tripId = "t1",
                    placeId = "p1",
                    startDate = LocalDate.of(2026, 1, 1),
                    startTime = LocalTime.of(0, 0),
                    endDate = LocalDate.of(2026, 1, 31),
                    endTime = LocalTime.of(0, 1),
                ),
            )
        }
        assertFailure(AppFunctionErrorCode.INVALID_ARGUMENT) {
            ops.scheduleSegment(
                ScheduleSegmentParams(
                    requestId = "r2",
                    tripId = "t1",
                    placeId = "p1",
                    startDate = LocalDate.of(2026, 1, 1),
                    startTime = LocalTime.of(0, 0),
                    endDate = LocalDate.of(2026, 2, 1),
                    endTime = LocalTime.of(0, 0),
                ),
            )
        }
        assertEquals(0, db.scheduleDao().allForBackup().size)
    }

    @Test
    fun `scheduleSegment 秒或纳秒非 0 拒绝且不做吸附`() = runBlocking {
        seedTripWithPlace()

        assertFailure(AppFunctionErrorCode.INVALID_ARGUMENT) {
            ops.scheduleSegment(
                ScheduleSegmentParams(
                    requestId = "r1",
                    tripId = "t1",
                    placeId = "p1",
                    startDate = LocalDate.of(2026, 12, 1),
                    startTime = LocalTime.of(10, 7, 30),
                    endDate = LocalDate.of(2026, 12, 1),
                    endTime = LocalTime.of(11, 0),
                ),
            )
        }
        assertFailure(AppFunctionErrorCode.INVALID_ARGUMENT) {
            ops.scheduleSegment(
                ScheduleSegmentParams(
                    requestId = "r2",
                    tripId = "t1",
                    placeId = "p1",
                    startDate = LocalDate.of(2026, 12, 1),
                    startTime = LocalTime.of(10, 7),
                    endDate = LocalDate.of(2026, 12, 1),
                    endTime = LocalTime.of(11, 0, 0, 500),
                ),
            )
        }
        assertEquals(0, db.scheduleDao().allForBackup().size)
    }

    @Test
    fun `scheduleSegment 结束早于开始拒绝`() = runBlocking {
        seedTripWithPlace()

        assertFailure(AppFunctionErrorCode.INVALID_ARGUMENT) {
            ops.scheduleSegment(
                ScheduleSegmentParams(
                    requestId = "r1",
                    tripId = "t1",
                    placeId = "p1",
                    startDate = LocalDate.of(2026, 12, 2),
                    startTime = LocalTime.of(10, 0),
                    endDate = LocalDate.of(2026, 12, 2),
                    endTime = LocalTime.of(9, 0),
                ),
            )
        }
        assertFailure(AppFunctionErrorCode.INVALID_ARGUMENT) {
            ops.scheduleSegment(
                ScheduleSegmentParams(
                    requestId = "r2",
                    tripId = "t1",
                    placeId = "p1",
                    startDate = LocalDate.of(2026, 12, 2),
                    startTime = LocalTime.of(10, 0),
                    endDate = LocalDate.of(2026, 12, 1),
                    endTime = LocalTime.of(23, 0),
                ),
            )
        }
    }

    @Test
    fun `scheduleSegment 缺少任一时间字段拒绝`() = runBlocking {
        seedTripWithPlace()

        assertFailure(AppFunctionErrorCode.INVALID_ARGUMENT) {
            ops.scheduleSegment(
                ScheduleSegmentParams("r1", "t1", "p1", null, LocalTime.of(10, 0), LocalDate.of(2026, 12, 1), LocalTime.of(11, 0)),
            )
        }
        assertFailure(AppFunctionErrorCode.INVALID_ARGUMENT) {
            ops.scheduleSegment(
                ScheduleSegmentParams("r2", "t1", "p1", LocalDate.of(2026, 12, 1), LocalTime.of(10, 0), LocalDate.of(2026, 12, 1), null),
            )
        }
    }

    // ---------- #19 scheduleSegment：警示 ----------

    @Test
    fun `scheduleSegment 与已有安排重叠只提示不拦`() = runBlocking {
        seedTripWithPlace()
        insertSchedule("s1", "t1", "p1", "2026-12-01", 600, 660)

        val result = ops.scheduleSegment(
            ScheduleSegmentParams(
                requestId = "r1",
                tripId = "t1",
                placeId = "p1",
                startDate = LocalDate.of(2026, 12, 1),
                startTime = LocalTime.of(10, 30),
                endDate = LocalDate.of(2026, 12, 1),
                endTime = LocalTime.of(11, 30),
            ),
        )

        assertTrue(result.warnings.any { it.contains("重叠") })
        assertEquals(2, db.scheduleDao().allForBackup().size)
    }

    @Test
    fun `scheduleSegment 首尾相接不算重叠`() = runBlocking {
        seedTripWithPlace()
        insertSchedule("s1", "t1", "p1", "2026-12-01", 600, 660)

        val result = ops.scheduleSegment(
            ScheduleSegmentParams(
                requestId = "r1",
                tripId = "t1",
                placeId = "p1",
                startDate = LocalDate.of(2026, 12, 1),
                startTime = LocalTime.of(11, 0),
                endDate = LocalDate.of(2026, 12, 1),
                endTime = LocalTime.of(12, 0),
            ),
        )

        assertTrue(result.warnings.none { it.contains("重叠") })
    }

    @Test
    fun `scheduleSegment 超出行程日期区间只提示且不自动写行程日期`() = runBlocking {
        insertTrip("t1", "行程", startDate = "2026-12-01", endDate = "2026-12-03")
        seedPlace("p1")
        addMember("t1", "p1")

        val outside = ops.scheduleSegment(
            ScheduleSegmentParams(
                requestId = "r1",
                tripId = "t1",
                placeId = "p1",
                startDate = LocalDate.of(2026, 12, 5),
                startTime = LocalTime.of(9, 0),
                endDate = LocalDate.of(2026, 12, 5),
                endTime = LocalTime.of(10, 0),
            ),
        )
        assertTrue(outside.warnings.any { it.contains("行程日期区间") })
        assertEquals(1, db.scheduleDao().allForBackup().size)
    }

    @Test
    fun `scheduleSegment 未定日期行程不写 start_date`() = runBlocking {
        seedTripWithPlace()

        ops.scheduleSegment(
            ScheduleSegmentParams(
                requestId = "r1",
                tripId = "t1",
                placeId = "p1",
                startDate = LocalDate.of(2026, 12, 5),
                startTime = LocalTime.of(9, 0),
                endDate = LocalDate.of(2026, 12, 5),
                endTime = LocalTime.of(10, 0),
            ),
        )

        val trip = db.tripDao().getById("t1")!!
        assertNull(trip.startDate)
        assertNull(trip.endDate)
    }

    // ---------- #19 scheduleSegment：校验、幂等、版本 ----------

    @Test
    fun `scheduleSegment 推进行程聚合版本`() = runBlocking {
        seedTripWithPlace()

        val result = ops.scheduleSegment(
            ScheduleSegmentParams(
                "r1", "t1", "p1",
                LocalDate.of(2026, 12, 1), LocalTime.of(9, 0),
                LocalDate.of(2026, 12, 1), LocalTime.of(10, 0),
            ),
        )

        assertEquals(result.tripUpdatedAt, db.tripDao().getById("t1")!!.updatedAt)
        assertTrue(result.tripUpdatedAt > 1_000L)
    }

    @Test
    fun `scheduleSegment 同 requestId 同参重放不重复建段`() = runBlocking {
        seedTripWithPlace()
        val params = ScheduleSegmentParams(
            "r1", "t1", "p1",
            LocalDate.of(2026, 12, 1), LocalTime.of(22, 0),
            LocalDate.of(2026, 12, 2), LocalTime.of(1, 30),
        )

        val first = ops.scheduleSegment(params)
        val second = ops.scheduleSegment(params)

        assertEquals(first.segment.scheduleId, second.segment.scheduleId)
        assertEquals(first.segment.startAt, second.segment.startAt)
        assertEquals(first.segment.endAt, second.segment.endAt)
        assertEquals(1, db.scheduleDao().allForBackup().size)
    }

    @Test
    fun `scheduleSegment 同 requestId 异参拒绝`() = runBlocking {
        seedTripWithPlace()
        ops.scheduleSegment(
            ScheduleSegmentParams(
                "r1", "t1", "p1",
                LocalDate.of(2026, 12, 1), LocalTime.of(9, 0),
                LocalDate.of(2026, 12, 1), LocalTime.of(10, 0),
            ),
        )

        assertFailure(AppFunctionErrorCode.INVALID_ARGUMENT) {
            ops.scheduleSegment(
                ScheduleSegmentParams(
                    "r1", "t1", "p1",
                    LocalDate.of(2026, 12, 1), LocalTime.of(11, 0),
                    LocalDate.of(2026, 12, 1), LocalTime.of(12, 0),
                ),
            )
        }
        assertEquals(1, db.scheduleDao().allForBackup().size)
    }

    @Test
    fun `scheduleSegment requestId 为空拒绝`() = runBlocking {
        seedTripWithPlace()

        assertFailure(AppFunctionErrorCode.INVALID_ARGUMENT) {
            ops.scheduleSegment(
                ScheduleSegmentParams(
                    "  ", "t1", "p1",
                    LocalDate.of(2026, 12, 1), LocalTime.of(9, 0),
                    LocalDate.of(2026, 12, 1), LocalTime.of(10, 0),
                ),
            )
        }
    }

    @Test
    fun `scheduleSegment 点位不在行程里拒绝`() = runBlocking {
        insertTrip("t1", "行程")
        seedPlace("p1")

        assertFailure(AppFunctionErrorCode.INVALID_ARGUMENT) {
            ops.scheduleSegment(
                ScheduleSegmentParams(
                    "r1", "t1", "p1",
                    LocalDate.of(2026, 12, 1), LocalTime.of(9, 0),
                    LocalDate.of(2026, 12, 1), LocalTime.of(10, 0),
                ),
            )
        }
        assertEquals(0, db.scheduleDao().allForBackup().size)
    }

    @Test
    fun `scheduleSegment 行程或点位不存在报不存在`() = runBlocking {
        seedPlace("p1")
        assertFailure(AppFunctionErrorCode.ELEMENT_NOT_FOUND) {
            ops.scheduleSegment(
                ScheduleSegmentParams(
                    "r1", "t1", "p1",
                    LocalDate.of(2026, 12, 1), LocalTime.of(9, 0),
                    LocalDate.of(2026, 12, 1), LocalTime.of(10, 0),
                ),
            )
        }

        insertTrip("t1", "行程")
        assertFailure(AppFunctionErrorCode.ELEMENT_NOT_FOUND) {
            ops.scheduleSegment(
                ScheduleSegmentParams(
                    "r2", "t1", "missing",
                    LocalDate.of(2026, 12, 1), LocalTime.of(9, 0),
                    LocalDate.of(2026, 12, 1), LocalTime.of(10, 0),
                ),
            )
        }
    }

    @Test
    fun `scheduleSegment 版本冲突回滚后重试同一账本请求成功`() = runBlocking {
        seedTripWithPlace()
        var attempts = 0
        val flaky = object : TripRepository by tripRepository {
            override suspend fun addScheduleVersioned(
                schedule: ScheduleEntity,
                expectedUpdatedAt: Long,
            ): Pair<ScheduleEntity, Long> {
                attempts++
                if (attempts == 1) {
                    throw VersionConflictException(expectedUpdatedAt, expectedUpdatedAt + 1)
                }
                return tripRepository.addScheduleVersioned(schedule, expectedUpdatedAt)
            }
        }
        val retryingOps = opsWithTripRepository(flaky)
        val params = ScheduleSegmentParams(
            "r1", "t1", "p1",
            LocalDate.of(2026, 12, 1), LocalTime.of(9, 0),
            LocalDate.of(2026, 12, 1), LocalTime.of(10, 0),
        )

        val result = retryingOps.scheduleSegment(params)

        assertEquals(2, attempts)
        assertEquals(1, db.scheduleDao().allForBackup().size)
        assertEquals(result.tripUpdatedAt, db.tripDao().getById("t1")!!.updatedAt)

        val replay = retryingOps.scheduleSegment(params)
        assertEquals(result.segment.scheduleId, replay.segment.scheduleId)
        assertEquals(2, attempts)
        assertEquals(1, db.scheduleDao().allForBackup().size)
    }

    @Test
    fun `scheduleSegment 版本冲突重试耗尽返回 3000 且同一 requestId 可再试`() = runBlocking {
        seedTripWithPlace()
        var attempts = 0
        val flaky = object : TripRepository by tripRepository {
            override suspend fun addScheduleVersioned(
                schedule: ScheduleEntity,
                expectedUpdatedAt: Long,
            ): Pair<ScheduleEntity, Long> {
                attempts++
                if (attempts <= 3) {
                    throw VersionConflictException(expectedUpdatedAt, expectedUpdatedAt + attempts)
                }
                return tripRepository.addScheduleVersioned(schedule, expectedUpdatedAt)
            }
        }
        val retryingOps = opsWithTripRepository(flaky)
        val params = ScheduleSegmentParams(
            "r1", "t1", "p1",
            LocalDate.of(2026, 12, 1), LocalTime.of(9, 0),
            LocalDate.of(2026, 12, 1), LocalTime.of(10, 0),
        )

        try {
            retryingOps.scheduleSegment(params)
            fail("应当抛出 AppFunctionFailure(INTERNAL)")
        } catch (failure: AppFunctionFailure) {
            assertEquals(AppFunctionErrorCode.INTERNAL, failure.code)
            assertTrue(failure.message.contains("刚被其他操作修改"))
            assertTrue(failure.message.contains("requestId"))
        }
        assertEquals(3, attempts)
        assertEquals(0, db.scheduleDao().allForBackup().size)

        val retried = retryingOps.scheduleSegment(params)

        assertEquals(4, attempts)
        assertEquals(1, db.scheduleDao().allForBackup().size)
        assertEquals(retried.tripUpdatedAt, db.tripDao().getById("t1")!!.updatedAt)
    }

    // ---------- #20 rescheduleSegment ----------

    @Test
    fun `rescheduleSegment 成功同时推进段版本与行程版本且保持归属`() = runBlocking {
        val original = seedScheduledSegment()

        val tripBefore = db.tripDao().getById("t1")!!.updatedAt
        val result = ops.rescheduleSegment(
            RescheduleSegmentParams(
                scheduleId = original.id,
                expectedUpdatedAt = original.updatedAt,
                startDate = LocalDate.of(2026, 12, 1),
                startTime = LocalTime.of(14, 0),
                endDate = LocalDate.of(2026, 12, 1),
                endTime = LocalTime.of(15, 30),
            ),
        )

        assertEquals("APPLIED", result.status)
        assertEquals(LocalDateTime.of(2026, 12, 1, 14, 0), result.segment.startAt)
        assertEquals(LocalDateTime.of(2026, 12, 1, 15, 30), result.segment.endAt)
        assertEquals(original.id, result.segment.scheduleId)
        assertEquals(original.tripId, result.segment.tripId)
        assertEquals(original.placeId, result.segment.placeId)
        val stored = db.scheduleDao().getById(original.id)!!
        assertTrue(stored.updatedAt > original.updatedAt)
        assertTrue(result.tripUpdatedAt > tripBefore)
        assertEquals(result.tripUpdatedAt, db.tripDao().getById("t1")!!.updatedAt)
    }

    @Test
    fun `rescheduleSegment 同值改动视为无变化且两个版本都不推进`() = runBlocking {
        val original = seedScheduledSegment()
        val tripBefore = db.tripDao().getById("t1")!!.updatedAt

        val result = ops.rescheduleSegment(
            RescheduleSegmentParams(
                scheduleId = original.id,
                expectedUpdatedAt = original.updatedAt,
                startDate = LocalDate.of(2026, 12, 1),
                startTime = LocalTime.of(9, 0),
                endDate = LocalDate.of(2026, 12, 1),
                endTime = LocalTime.of(10, 0),
            ),
        )

        assertEquals("APPLIED", result.status)
        assertEquals(original.updatedAt, result.segment.updatedAt)
        assertEquals(tripBefore, result.tripUpdatedAt)
    }

    @Test
    fun `rescheduleSegment 过期版本返回 CONFLICT 且不写`() = runBlocking {
        val original = seedScheduledSegment()

        val result = ops.rescheduleSegment(
            RescheduleSegmentParams(
                scheduleId = original.id,
                expectedUpdatedAt = original.updatedAt - 1,
                startDate = LocalDate.of(2026, 12, 1),
                startTime = LocalTime.of(14, 0),
                endDate = LocalDate.of(2026, 12, 1),
                endTime = LocalTime.of(15, 0),
            ),
        )

        assertEquals("CONFLICT", result.status)
        assertEquals(original.startMin, db.scheduleDao().getById(original.id)!!.startMin)
        assertEquals(original.updatedAt, db.scheduleDao().getById(original.id)!!.updatedAt)
    }

    @Test
    fun `rescheduleSegment 安排不存在报不存在`() = runBlocking {
        seedTripWithPlace()

        assertFailure(AppFunctionErrorCode.ELEMENT_NOT_FOUND) {
            ops.rescheduleSegment(
                RescheduleSegmentParams(
                    "missing", 1L,
                    LocalDate.of(2026, 12, 1), LocalTime.of(9, 0),
                    LocalDate.of(2026, 12, 1), LocalTime.of(10, 0),
                ),
            )
        }
    }

    @Test
    fun `rescheduleSegment 版本非正拒绝`() = runBlocking {
        val original = seedScheduledSegment()

        assertFailure(AppFunctionErrorCode.INVALID_ARGUMENT) {
            ops.rescheduleSegment(
                RescheduleSegmentParams(
                    original.id, 0L,
                    LocalDate.of(2026, 12, 1), LocalTime.of(14, 0),
                    LocalDate.of(2026, 12, 1), LocalTime.of(15, 0),
                ),
            )
        }
        assertFailure(AppFunctionErrorCode.INVALID_ARGUMENT) {
            ops.rescheduleSegment(
                RescheduleSegmentParams(
                    original.id, null,
                    LocalDate.of(2026, 12, 1), LocalTime.of(14, 0),
                    LocalDate.of(2026, 12, 1), LocalTime.of(15, 0),
                ),
            )
        }
    }

    @Test
    fun `rescheduleSegment 跨天改为同日`() = runBlocking {
        seedTripWithPlace()
        insertSchedule("s1", "t1", "p1", "2026-12-01", 1320, 1530, updatedAt = 1_000)
        val original = db.scheduleDao().getById("s1")!!

        val result = ops.rescheduleSegment(
            RescheduleSegmentParams(
                scheduleId = "s1",
                expectedUpdatedAt = original.updatedAt,
                startDate = LocalDate.of(2026, 12, 1),
                startTime = LocalTime.of(9, 0),
                endDate = LocalDate.of(2026, 12, 1),
                endTime = LocalTime.of(10, 0),
            ),
        )

        assertEquals("APPLIED", result.status)
        assertEquals(LocalDateTime.of(2026, 12, 1, 10, 0), result.segment.endAt)
        assertEquals(600, db.scheduleDao().getById("s1")!!.endMin)
    }

    @Test
    fun `rescheduleSegment 与其他安排重叠只提示`() = runBlocking {
        seedTripWithPlace()
        insertSchedule("s1", "t1", "p1", "2026-12-01", 600, 660, updatedAt = 1_000)
        insertSchedule("s2", "t1", "p1", "2026-12-01", 700, 760, updatedAt = 1_000)

        val result = ops.rescheduleSegment(
            RescheduleSegmentParams(
                scheduleId = "s2",
                expectedUpdatedAt = 1_000,
                startDate = LocalDate.of(2026, 12, 1),
                startTime = LocalTime.of(10, 30),
                endDate = LocalDate.of(2026, 12, 1),
                endTime = LocalTime.of(11, 30),
            ),
        )

        assertEquals("APPLIED", result.status)
        assertTrue(result.warnings.any { it.contains("重叠") })
    }

    @Test
    fun `rescheduleSegment 同毫秒连续两次版本仍严格递增`() = runBlocking {
        val original = seedScheduledSegment()

        val first = ops.rescheduleSegment(
            RescheduleSegmentParams(
                original.id, original.updatedAt,
                LocalDate.of(2026, 12, 1), LocalTime.of(11, 0),
                LocalDate.of(2026, 12, 1), LocalTime.of(12, 0),
            ),
        )
        val second = ops.rescheduleSegment(
            RescheduleSegmentParams(
                original.id, first.segment.updatedAt,
                LocalDate.of(2026, 12, 1), LocalTime.of(13, 0),
                LocalDate.of(2026, 12, 1), LocalTime.of(14, 0),
            ),
        )

        assertTrue(second.segment.updatedAt > first.segment.updatedAt)
        assertTrue(second.tripUpdatedAt > first.tripUpdatedAt)
    }

    // ---------- #21 cancelScheduleSegment ----------

    @Test
    fun `cancelScheduleSegment 首次预览不写库且返回快照`() = runBlocking {
        val original = seedScheduledSegment()
        val tripBefore = db.tripDao().getById("t1")!!.updatedAt

        val preview = ops.cancelScheduleSegment(
            CancelScheduleSegmentParams(original.id, original.updatedAt, null),
        )

        assertEquals("REQUIRES_CONFIRMATION", preview.status)
        assertEquals(1, preview.affectedSegments)
        assertNotNull(preview.confirmationToken)
        val snapshot = preview.cancelled!!
        assertEquals(original.id, snapshot.scheduleId)
        assertEquals("行程", snapshot.tripName)
        assertEquals("点位-p1", snapshot.placeName)
        assertEquals(LocalDateTime.of(2026, 12, 1, 9, 0), snapshot.startAt)
        assertEquals(LocalDateTime.of(2026, 12, 1, 10, 0), snapshot.endAt)
        assertEquals(1, db.scheduleDao().allForBackup().size)
        assertEquals(1, db.tripPlaceDao().countInTrip("t1"))
        assertEquals(tripBefore, db.tripDao().getById("t1")!!.updatedAt)
        assertEquals(1, store.activeCount())
    }

    @Test
    fun `cancelScheduleSegment 错误 token 不执行并重新预览`() = runBlocking {
        val original = seedScheduledSegment()

        val again = ops.cancelScheduleSegment(
            CancelScheduleSegmentParams(original.id, original.updatedAt, "bogus-token"),
        )

        assertEquals("REQUIRES_CONFIRMATION", again.status)
        assertNotNull(again.confirmationToken)
        assertEquals(1, db.scheduleDao().allForBackup().size)
    }

    @Test
    fun `cancelScheduleSegment 正确 token 删除该段且不动行程点位`() = runBlocking {
        val original = seedScheduledSegment()
        val tripBefore = db.tripDao().getById("t1")!!.updatedAt
        val preview = ops.cancelScheduleSegment(
            CancelScheduleSegmentParams(original.id, original.updatedAt, null),
        )

        val applied = ops.cancelScheduleSegment(
            CancelScheduleSegmentParams(original.id, original.updatedAt, preview.confirmationToken),
        )

        assertEquals("APPLIED", applied.status)
        assertEquals(original.id, applied.cancelled!!.scheduleId)
        assertNull(applied.confirmationToken)
        assertEquals(0, db.scheduleDao().allForBackup().size)
        assertEquals(1, db.tripPlaceDao().countInTrip("t1"))
        assertTrue(applied.tripUpdatedAt > tripBefore)
        assertEquals(0, store.activeCount())
    }

    @Test
    fun `cancelScheduleSegment token 绑定行程聚合版本`() = runBlocking {
        val original = seedScheduledSegment()
        val preview = ops.cancelScheduleSegment(
            CancelScheduleSegmentParams(original.id, original.updatedAt, null),
        )

        // 绕过 AI 只改行程聚合版本（段版本不变）：旧 token 必须失效。
        val trip = db.tripDao().getById("t1")!!
        db.tripDao().update(trip.copy(updatedAt = trip.updatedAt + 50))

        val again = ops.cancelScheduleSegment(
            CancelScheduleSegmentParams(original.id, original.updatedAt, preview.confirmationToken),
        )

        assertEquals("REQUIRES_CONFIRMATION", again.status)
        assertNotEquals(preview.confirmationToken, again.confirmationToken)
        assertEquals(1, db.scheduleDao().allForBackup().size)
    }

    @Test
    fun `cancelScheduleSegment 段版本变化使旧 token 失效`() = runBlocking {
        val original = seedScheduledSegment()
        val preview = ops.cancelScheduleSegment(
            CancelScheduleSegmentParams(original.id, original.updatedAt, null),
        )

        // 绕过 AI 直接改段（行程版本不变）：只有段版本绑定能发现。
        val stored = db.scheduleDao().getById(original.id)!!
        db.scheduleDao().update(stored.copy(startMin = 700, endMin = 760, updatedAt = stored.updatedAt + 7))

        // 段版本已不是调用方带来的 expectedUpdatedAt → 版本前置条件不成立，报 CONFLICT。
        val again = ops.cancelScheduleSegment(
            CancelScheduleSegmentParams(original.id, original.updatedAt, preview.confirmationToken),
        )

        assertEquals("CONFLICT", again.status)
        assertEquals(1, db.scheduleDao().allForBackup().size)
    }

    @Test
    fun `cancelScheduleSegment 过期版本返回 CONFLICT 且不删`() = runBlocking {
        val original = seedScheduledSegment()

        val result = ops.cancelScheduleSegment(
            CancelScheduleSegmentParams(original.id, original.updatedAt - 1, null),
        )

        assertEquals("CONFLICT", result.status)
        assertNull(result.cancelled)
        assertEquals(1, db.scheduleDao().allForBackup().size)
    }

    @Test
    fun `cancelScheduleSegment 安排不存在与版本非正`() = runBlocking {
        assertFailure(AppFunctionErrorCode.ELEMENT_NOT_FOUND) {
            ops.cancelScheduleSegment(CancelScheduleSegmentParams("missing", 1L, null))
        }
        val original = seedScheduledSegment()
        assertFailure(AppFunctionErrorCode.INVALID_ARGUMENT) {
            ops.cancelScheduleSegment(CancelScheduleSegmentParams(original.id, 0L, null))
        }
        assertFailure(AppFunctionErrorCode.INVALID_ARGUMENT) {
            ops.cancelScheduleSegment(CancelScheduleSegmentParams(original.id, null, null))
        }
    }

    // ---------- #25 getPackingItems ----------

    @Test
    fun `getPackingItems filter 三态计数与筛选口径`() = runBlocking {
        seedTripWithPlace()
        insertPacking("i1", "t1", done = false, sortOrder = 0)
        insertPacking("i2", "t1", done = true, sortOrder = 1)
        insertPacking("i3", "t1", done = false, sortOrder = 2)

        val all = ops.getPackingItems(GetPackingItemsParams("t1", null, null, null))
        assertEquals(3, all.total)
        assertEquals(1, all.done)
        assertEquals(3, all.filteredTotal)
        assertEquals(listOf("i1", "i2", "i3"), all.items.map { it.itemId })

        val pending = ops.getPackingItems(GetPackingItemsParams("t1", "PENDING", null, null))
        assertEquals(3, pending.total)
        assertEquals(1, pending.done)
        assertEquals(2, pending.filteredTotal)
        assertEquals(listOf("i1", "i3"), pending.items.map { it.itemId })

        val done = ops.getPackingItems(GetPackingItemsParams("t1", "done", null, null))
        assertEquals(3, done.total)
        assertEquals(1, done.done)
        assertEquals(1, done.filteredTotal)
        assertEquals(listOf("i2"), done.items.map { it.itemId })
    }

    @Test
    fun `getPackingItems 筛选后刚好一页时 hasMore 基于 filteredTotal`() = runBlocking {
        seedTripWithPlace()
        insertPacking("i1", "t1", done = false, sortOrder = 0)
        insertPacking("i2", "t1", done = true, sortOrder = 1)
        insertPacking("i3", "t1", done = false, sortOrder = 2)

        val page = ops.getPackingItems(GetPackingItemsParams("t1", "PENDING", 0, 2))
        assertEquals(2, page.items.size)
        assertEquals(2, page.filteredTotal)
        assertFalse(page.hasMore)

        val firstHalf = ops.getPackingItems(GetPackingItemsParams("t1", "PENDING", 0, 1))
        assertTrue(firstHalf.hasMore)

        val secondHalf = ops.getPackingItems(GetPackingItemsParams("t1", "PENDING", 1, 1))
        assertFalse(secondHalf.hasMore)
        assertEquals(listOf("i3"), secondHalf.items.map { it.itemId })
    }

    @Test
    fun `getPackingItems 读取后发生删除和勾选变化时三种筛选均沿用同一快照`() = runBlocking {
        seedTripWithPlace()
        val interleavedRepository = object : PackingRepository by packingRepository {
            override suspend fun items(tripId: String): List<PackingItemEntity> {
                val snapshot = packingRepository.items(tripId)
                val completed = snapshot.single { it.id == "i3" }
                packingRepository.deleteItem("i2")
                packingRepository.setDoneVersioned(completed.id, completed.updatedAt, false)
                return snapshot
            }
        }
        val interleavedOps = TripAppOperations(
            tripRepository = tripRepository,
            placeRepository = placeRepository,
            packingRepository = interleavedRepository,
            scheduleRepository = scheduleRepository,
            ledger = ledger,
            confirmationStore = store,
        )
        val expectedItems = mapOf(
            "ALL" to listOf("i1" to false, "i2" to true, "i3" to true),
            "DONE" to listOf("i2" to true, "i3" to true),
            "PENDING" to listOf("i1" to false),
        )
        for ((filter, expected) in expectedItems) {
            insertPacking("i1", "t1", done = false, sortOrder = 0)
            insertPacking("i2", "t1", done = true, sortOrder = 1)
            insertPacking("i3", "t1", done = true, sortOrder = 2)

            val page = interleavedOps.getPackingItems(GetPackingItemsParams("t1", filter, 0, 1))

            assertEquals(filter, 3, page.total)
            assertEquals(filter, 2, page.done)
            assertEquals(filter, expected.size, page.filteredTotal)
            assertEquals(filter, expected.take(1), page.items.map { it.itemId to it.done })
            assertEquals(filter, expected.size > 1, page.hasMore)
            assertEquals(
                filter,
                listOf("i1" to false, "i3" to false),
                packingRepository.items("t1").map { it.id to it.isDone },
            )

            packingRepository.deleteItem("i1")
            packingRepository.deleteItem("i3")
        }
    }

    @Test
    fun `getPackingItems 空清单与行程不存在与非法参数`() = runBlocking {
        seedTripWithPlace()
        val empty = ops.getPackingItems(GetPackingItemsParams("t1", null, null, null))
        assertEquals(0, empty.total)
        assertEquals(0, empty.done)
        assertEquals(0, empty.filteredTotal)
        assertFalse(empty.hasMore)

        assertFailure(AppFunctionErrorCode.ELEMENT_NOT_FOUND) {
            ops.getPackingItems(GetPackingItemsParams("missing", null, null, null))
        }
        assertFailure(AppFunctionErrorCode.INVALID_ARGUMENT) {
            ops.getPackingItems(GetPackingItemsParams("t1", "UNKNOWN", null, null))
        }
        assertFailure(AppFunctionErrorCode.INVALID_ARGUMENT) {
            ops.getPackingItems(GetPackingItemsParams("t1", null, -1, null))
        }
        assertFailure(AppFunctionErrorCode.LIMIT_EXCEEDED) {
            ops.getPackingItems(GetPackingItemsParams("t1", null, null, 201))
        }
    }

    // ---------- #26 addPackingItem ----------

    @Test
    fun `addPackingItem 追加在末尾并返回完成进度`() = runBlocking {
        seedTripWithPlace()
        insertPacking("i1", "t1", done = true, sortOrder = 0)

        val result = ops.addPackingItem(AddPackingItemParams("r1", "t1", " 充电器 "))

        assertEquals("充电器", result.item.name)
        assertFalse(result.item.done)
        assertEquals(1, result.item.sortOrder)
        assertFalse(result.nameTruncated)
        assertEquals(1, result.done)
        assertEquals(2, result.total)
        assertEquals(2, db.packingDao().forTrip("t1").size)
    }

    @Test
    fun `addPackingItem 名称为空拒绝且不落库`() = runBlocking {
        seedTripWithPlace()

        assertFailure(AppFunctionErrorCode.INVALID_ARGUMENT) {
            ops.addPackingItem(AddPackingItemParams("r1", "t1", "   "))
        }
        assertEquals(0, db.packingDao().forTrip("t1").size)
    }

    @Test
    fun `addPackingItem 超 100 汉字宽截断并回传标记`() = runBlocking {
        seedTripWithPlace()
        val raw = "名".repeat(101)

        val result = ops.addPackingItem(AddPackingItemParams("r1", "t1", raw))

        assertTrue(result.nameTruncated)
        assertEquals(100, result.item.name.length)
        assertEquals("名".repeat(100), result.item.name)
    }

    @Test
    fun `addPackingItem 恰好 100 字宽不截断`() = runBlocking {
        seedTripWithPlace()

        val result = ops.addPackingItem(AddPackingItemParams("r1", "t1", "名".repeat(100)))

        assertFalse(result.nameTruncated)
        assertEquals(100, result.item.name.length)
    }

    @Test
    fun `addPackingItem 同 requestId 重放不重复添加`() = runBlocking {
        seedTripWithPlace()
        val params = AddPackingItemParams("r1", "t1", "雨伞")

        val first = ops.addPackingItem(params)
        val second = ops.addPackingItem(params)

        assertEquals(first.item.itemId, second.item.itemId)
        assertEquals(first.total, second.total)
        assertEquals(1, db.packingDao().forTrip("t1").size)
    }

    @Test
    fun `addPackingItem 同 requestId 异参拒绝`() = runBlocking {
        seedTripWithPlace()
        ops.addPackingItem(AddPackingItemParams("r1", "t1", "雨伞"))

        assertFailure(AppFunctionErrorCode.INVALID_ARGUMENT) {
            ops.addPackingItem(AddPackingItemParams("r1", "t1", "雨衣"))
        }
        assertEquals(1, db.packingDao().forTrip("t1").size)
    }

    @Test
    fun `addPackingItem 行程不存在与 requestId 为空`() = runBlocking {
        seedPlace("p1")
        assertFailure(AppFunctionErrorCode.ELEMENT_NOT_FOUND) {
            ops.addPackingItem(AddPackingItemParams("r1", "missing", "雨伞"))
        }
        insertTrip("t1", "行程")
        assertFailure(AppFunctionErrorCode.INVALID_ARGUMENT) {
            ops.addPackingItem(AddPackingItemParams("  ", "t1", "雨伞"))
        }
    }

    // ---------- #27 setPackingItemDone ----------

    @Test
    fun `setPackingItemDone 勾选推进版本`() = runBlocking {
        seedTripWithPlace()
        insertPacking("i1", "t1", done = false, sortOrder = 0)

        val result = ops.setPackingItemDone(
            SetPackingItemDoneParams("t1", "i1", 1_000, true),
        )

        assertEquals("APPLIED", result.status)
        assertTrue(result.item.done)
        assertTrue(result.currentUpdatedAt > 1_000)
        assertEquals(result.currentUpdatedAt, db.packingDao().getById("i1")!!.updatedAt)
    }

    @Test
    fun `setPackingItemDone 同状态幂等且不推进版本`() = runBlocking {
        seedTripWithPlace()
        insertPacking("i1", "t1", done = true, sortOrder = 0)

        val result = ops.setPackingItemDone(
            SetPackingItemDoneParams("t1", "i1", 1_000, true),
        )

        assertEquals("APPLIED", result.status)
        assertEquals(1_000L, result.currentUpdatedAt)
        assertEquals(1_000L, db.packingDao().getById("i1")!!.updatedAt)
    }

    @Test
    fun `setPackingItemDone 过期版本返回 CONFLICT`() = runBlocking {
        seedTripWithPlace()
        insertPacking("i1", "t1", done = false, sortOrder = 0)

        val result = ops.setPackingItemDone(
            SetPackingItemDoneParams("t1", "i1", 999, true),
        )

        assertEquals("CONFLICT", result.status)
        assertEquals(1_000L, result.currentUpdatedAt)
        assertFalse(db.packingDao().getById("i1")!!.isDone)
    }

    @Test
    fun `setPackingItemDone 跨行程物资报不存在`() = runBlocking {
        seedTripWithPlace()
        insertTrip("t2", "另一个行程")
        insertPacking("i2", "t2", done = false, sortOrder = 0)

        assertFailure(AppFunctionErrorCode.ELEMENT_NOT_FOUND) {
            ops.setPackingItemDone(SetPackingItemDoneParams("t1", "i2", 1_000, true))
        }
        assertFalse(db.packingDao().getById("i2")!!.isDone)
    }

    @Test
    fun `setPackingItemDone done 缺失与版本非正与物资不存在`() = runBlocking {
        seedTripWithPlace()
        insertPacking("i1", "t1", done = false, sortOrder = 0)

        assertFailure(AppFunctionErrorCode.INVALID_ARGUMENT) {
            ops.setPackingItemDone(SetPackingItemDoneParams("t1", "i1", 1_000, null))
        }
        assertFailure(AppFunctionErrorCode.INVALID_ARGUMENT) {
            ops.setPackingItemDone(SetPackingItemDoneParams("t1", "i1", 0, true))
        }
        assertFailure(AppFunctionErrorCode.ELEMENT_NOT_FOUND) {
            ops.setPackingItemDone(SetPackingItemDoneParams("t1", "missing", 1_000, true))
        }
    }

    @Test
    fun `setPackingItemDone 同毫秒连续两次版本仍严格递增`() = runBlocking {
        seedTripWithPlace()
        insertPacking("i1", "t1", done = false, sortOrder = 0)

        val first = ops.setPackingItemDone(SetPackingItemDoneParams("t1", "i1", 1_000, true))
        val second = ops.setPackingItemDone(
            SetPackingItemDoneParams("t1", "i1", first.currentUpdatedAt, false),
        )

        assertTrue(second.currentUpdatedAt > first.currentUpdatedAt)
        assertFalse(second.item.done)
    }

    // ---------- 辅助 ----------

    private fun opsWithTripRepository(repository: TripRepository): TripAppOperations =
        TripAppOperations(
            tripRepository = repository,
            placeRepository = placeRepository,
            packingRepository = packingRepository,
            scheduleRepository = scheduleRepository,
            ledger = ledger,
            confirmationStore = store,
        )

    private suspend fun seedTripWithPlace() {
        insertTrip("t1", "行程")
        seedPlace("p1")
        addMember("t1", "p1")
    }

    /** 建一个已排 2026-12-01 09:00–10:00 的段，返回落库后的实体。 */
    private suspend fun seedScheduledSegment(): ScheduleEntity {
        seedTripWithPlace()
        insertSchedule("s1", "t1", "p1", "2026-12-01", 540, 600, updatedAt = 1_000)
        return db.scheduleDao().getById("s1")!!
    }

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

    private suspend fun insertPacking(id: String, tripId: String, done: Boolean, sortOrder: Int) {
        db.packingDao().insert(
            PackingItemEntity(
                id = id,
                tripId = tripId,
                name = "物资$id",
                isDone = done,
                sortOrder = sortOrder,
                createdAt = 1_000L,
                updatedAt = 1_000L,
            ),
        )
    }

    private fun assertFailure(expected: AppFunctionErrorCode, block: suspend () -> Unit) {
        try {
            runBlocking { block() }
            fail("应当抛出 AppFunctionFailure($expected)")
        } catch (failure: AppFunctionFailure) {
            assertEquals(expected, failure.code)
        }
    }
}
