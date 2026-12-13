package com.visualzyzy.chuxingdazi.data.db

import com.visualzyzy.chuxingdazi.data.db.dao.PlaceDao
import com.visualzyzy.chuxingdazi.data.db.dao.ScheduleDao
import com.visualzyzy.chuxingdazi.data.db.dao.TripDao
import com.visualzyzy.chuxingdazi.data.db.dao.TripPlaceDao
import com.visualzyzy.chuxingdazi.data.db.entity.ScheduleEntity
import com.visualzyzy.chuxingdazi.data.repo.PlaceRepositoryImpl
import com.visualzyzy.chuxingdazi.data.repo.TripRepositoryImpl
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
 * 版本守卫写入的语义：
 * - 期望版本必须为正数（0/负数拒绝，不表示跳过）；
 * - 检查与写入同事务，过期版本不写；
 * - 版本单调推进 `max(now, old+1)`，同一毫秒两次写入也不会 ABA；
 * - 行程聚合版本：改名/改日期、增删点位、增改删安排都推进；幂等无变化不推进。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class TripVersionedWriteTest {

    private lateinit var db: ChuxingdaziDatabase
    private lateinit var repo: TripRepositoryImpl
    private lateinit var tripDao: TripDao
    private lateinit var tripPlaceDao: TripPlaceDao
    private lateinit var scheduleDao: ScheduleDao
    private lateinit var placeDao: PlaceDao

    @Before
    fun setUp() {
        db = TestDb.create()
        tripDao = db.tripDao()
        tripPlaceDao = db.tripPlaceDao()
        scheduleDao = db.scheduleDao()
        placeDao = db.placeDao()
        repo = TripRepositoryImpl(db, tripDao, tripPlaceDao, scheduleDao, placeDao)
    }

    @After
    fun tearDown() {
        TestDb.closeDb(db)
    }

    private suspend fun seedTrip(
        startDate: String? = "2026-10-01",
        endDate: String? = "2026-10-05",
        placeIds: List<String> = listOf("p1"),
    ): String {
        placeIds.forEach { placeDao.insert(TestDb.place(it, "点位$it")) }
        return repo.create("杭州行", startDate, endDate, placeIds).id
    }

    /** 安排写入以当前行程聚合版本为前置条件。 */
    private suspend fun addSchedule(schedule: ScheduleEntity): Pair<ScheduleEntity, Long> =
        repo.addScheduleVersioned(schedule, tripDao.getById(schedule.tripId)!!.updatedAt)

    /** 把旅行/段版本抬到未来，证明“同一毫秒”下仍按 old+1 推进。 */
    private suspend fun forceFutureVersion(tripId: String, scheduleId: String? = null): Long {
        val future = System.currentTimeMillis() + 86_400_000L
        tripDao.update(tripDao.getById(tripId)!!.copy(updatedAt = future))
        scheduleId?.let { scheduleDao.update(scheduleDao.getById(it)!!.copy(updatedAt = future)) }
        return future
    }

    @Test
    fun `期望版本为 0 或负数直接拒绝且不写入`() = runTest {
        val tripId = seedTrip()
        val before = tripDao.getById(tripId)!!

        listOf(0L, -1L).forEach { bad ->
            val failure = runCatching {
                repo.updateTripVersioned(tripId, bad, "改名", null, null)
            }.exceptionOrNull()
            assertTrue("expectedUpdatedAt=$bad 应被拒绝", failure is IllegalArgumentException)
        }
        assertEquals(before.name, tripDao.getById(tripId)!!.name)
        assertEquals(before.updatedAt, tripDao.getById(tripId)!!.updatedAt)

        listOf(0L, -1L).forEach { bad ->
            val addFailure = runCatching {
                repo.addScheduleVersioned(
                    TestDb.schedule("s_bad", tripId, "p1", "2026-10-01", 540, 600),
                    bad,
                )
            }.exceptionOrNull()
            assertTrue("新增安排的 expectedUpdatedAt=$bad 应被拒绝", addFailure is IllegalArgumentException)
        }
        assertEquals(0, scheduleDao.forTrip(tripId).size)

        val added = addSchedule(TestDb.schedule("s1", tripId, "p1", "2026-10-01", 540, 600))
        val scheduleFailure = runCatching {
            repo.updateScheduleVersioned(added.first.copy(endMin = 630), 0L)
        }.exceptionOrNull()
        assertTrue(scheduleFailure is IllegalArgumentException)
        assertEquals(600, scheduleDao.getById("s1")!!.endMin)

        val removeFailure = runCatching {
            repo.removePlaceVersioned(tripId, "p1", -5L)
        }.exceptionOrNull()
        assertTrue(removeFailure is IllegalArgumentException)
        assertEquals(1, tripPlaceDao.placesForTrip(tripId).size)
    }

    @Test
    fun `过期版本返回冲突且不写入`() = runTest {
        val tripId = seedTrip()
        val current = tripDao.getById(tripId)!!

        val tripFailure = runCatching {
            repo.updateTripVersioned(tripId, current.updatedAt - 1, "新名字", null, null)
        }.exceptionOrNull()
        assertTrue(tripFailure is VersionConflictException)
        assertEquals("杭州行", tripDao.getById(tripId)!!.name)
        assertEquals(current.updatedAt, tripDao.getById(tripId)!!.updatedAt)

        val added = addSchedule(TestDb.schedule("s1", tripId, "p1", "2026-10-01", 540, 600))
        val scheduleFailure = runCatching {
            repo.updateScheduleVersioned(added.first.copy(endMin = 700), added.first.updatedAt - 1)
        }.exceptionOrNull()
        assertTrue(scheduleFailure is VersionConflictException)
        assertEquals(600, scheduleDao.getById("s1")!!.endMin)

        val removeFailure = runCatching {
            repo.removePlaceVersioned(tripId, "p1", added.second - 1)
        }.exceptionOrNull()
        assertTrue(removeFailure is VersionConflictException)
        assertEquals(1, tripPlaceDao.placesForTrip(tripId).size)
        assertEquals(1, scheduleDao.forTrip(tripId).size)
    }

    @Test
    fun `新增安排行程版本过期时冲突且不插入不推进`() = runTest {
        val tripId = seedTrip()
        val current = tripDao.getById(tripId)!!

        val failure = runCatching {
            repo.addScheduleVersioned(
                TestDb.schedule("s1", tripId, "p1", "2026-10-01", 540, 600),
                current.updatedAt - 1,
            )
        }.exceptionOrNull()
        assertTrue(failure is VersionConflictException)
        val conflict = failure as VersionConflictException
        assertEquals(current.updatedAt - 1, conflict.expectedUpdatedAt)
        assertEquals(current.updatedAt, conflict.actualUpdatedAt)
        assertEquals("版本冲突不得插入安排", 0, scheduleDao.forTrip(tripId).size)
        assertEquals("版本冲突不得推进行程版本", current.updatedAt, tripDao.getById(tripId)!!.updatedAt)

        // 带当前版本重试即可写入并推进行程聚合版本
        val added = repo.addScheduleVersioned(
            TestDb.schedule("s1", tripId, "p1", "2026-10-01", 540, 600),
            current.updatedAt,
        )
        assertEquals(1, scheduleDao.forTrip(tripId).size)
        assertTrue(added.second > current.updatedAt)
        assertEquals(added.second, tripDao.getById(tripId)!!.updatedAt)
    }

    @Test
    fun `同一毫秒连续更新版本仍严格递增`() = runTest {
        val tripId = seedTrip()
        val added = addSchedule(TestDb.schedule("s1", tripId, "p1", "2026-10-01", 540, 600))
        val baseline = forceFutureVersion(tripId, "s1")

        val first = repo.updateScheduleVersioned(added.first.copy(endMin = 630), baseline)
        assertEquals("段版本按 old+1 推进", baseline + 1, first.first.updatedAt)
        assertEquals("行程聚合版本同步 old+1", baseline + 1, first.second)

        val second = repo.updateScheduleVersioned(first.first.copy(endMin = 660), first.first.updatedAt)
        assertEquals(baseline + 2, second.first.updatedAt)
        assertEquals(baseline + 2, second.second)
        assertTrue(second.first.updatedAt > first.first.updatedAt)
        assertTrue(second.second > first.second)
    }

    @Test
    fun `幂等无变化不推进版本`() = runTest {
        val tripId = seedTrip()
        val added = addSchedule(TestDb.schedule("s1", tripId, "p1", "2026-10-01", 540, 600))
        val tripAfterAdd = tripDao.getById(tripId)!!

        // 1) 重复加入已存在点位
        val repeatAdd = repo.addPlacesVersioned(tripId, listOf("p1", "p1"))
        assertEquals(0, repeatAdd.first)
        assertEquals(tripAfterAdd.updatedAt, repeatAdd.second.updatedAt)
        assertEquals(tripAfterAdd.updatedAt, tripDao.getById(tripId)!!.updatedAt)

        // 2) 同值改行程（同名 + 同日期）
        val noopTrip = repo.updateTripVersioned(tripId, tripAfterAdd.updatedAt, "杭州行", "2026-10-01", "2026-10-05")
        assertEquals(0, noopTrip.removedSchedules)
        assertEquals(tripAfterAdd.updatedAt, noopTrip.trip.updatedAt)

        // 3) 同值改安排
        val noopSchedule = repo.updateScheduleVersioned(added.first, added.first.updatedAt)
        assertEquals(added.first.updatedAt, noopSchedule.first.updatedAt)
        assertEquals(tripAfterAdd.updatedAt, noopSchedule.second)
        assertEquals(tripAfterAdd.updatedAt, tripDao.getById(tripId)!!.updatedAt)
    }

    @Test
    fun `改名与改日期各自推进行程聚合版本`() = runTest {
        val tripId = seedTrip()
        val v0 = tripDao.getById(tripId)!!.updatedAt

        val renamed = repo.updateTripVersioned(tripId, v0, "新名字", null, null)
        assertEquals("新名字", renamed.trip.name)
        assertTrue(renamed.trip.updatedAt > v0)

        val redated = repo.updateTripVersioned(tripId, renamed.trip.updatedAt, null, "2026-10-02", "2026-10-04")
        assertEquals("2026-10-02", redated.trip.startDate)
        assertTrue(redated.trip.updatedAt > renamed.trip.updatedAt)

        // 只传一侧日期视为非法，不写入
        val bad = runCatching {
            repo.updateTripVersioned(tripId, redated.trip.updatedAt, null, "2026-10-02", null)
        }.exceptionOrNull()
        assertTrue(bad is IllegalArgumentException)
        assertEquals("2026-10-04", tripDao.getById(tripId)!!.endDate)
    }

    @Test
    fun `增删行程点位推进聚合版本`() = runTest {
        val tripId = seedTrip(placeIds = listOf("p1", "p2"))
        placeDao.insert(TestDb.place("p3", "灵隐寺"))
        val v0 = tripDao.getById(tripId)!!.updatedAt

        val added = repo.addPlacesVersioned(tripId, listOf("p3", "p3"))
        assertEquals(1, added.first)
        assertTrue(added.second.updatedAt > v0)

        val removed = repo.removePlaceVersioned(tripId, "p3", added.second.updatedAt)
        assertEquals(0, removed.first)
        assertTrue(removed.second.updatedAt > added.second.updatedAt)
        assertEquals(listOf("p1", "p2"), tripPlaceDao.placesForTrip(tripId).map { it.id }.sorted())
    }

    @Test
    fun `新增修改删除安排各自推进行程聚合版本`() = runTest {
        val tripId = seedTrip()
        val v0 = tripDao.getById(tripId)!!.updatedAt

        val added = addSchedule(TestDb.schedule("s1", tripId, "p1", "2026-10-01", 540, 600))
        assertTrue(added.second > v0)

        val updated = repo.updateScheduleVersioned(added.first.copy(endMin = 630), added.first.updatedAt)
        assertTrue(updated.second > added.second)
        assertEquals(630, scheduleDao.getById("s1")!!.endMin)

        val deleted = repo.deleteScheduleVersioned("s1", updated.first.updatedAt)
        assertTrue(deleted.second > updated.second)
        assertEquals(0, scheduleDao.forTrip(tripId).size)
        assertEquals(updated.first, deleted.first)
    }

    @Test
    fun `移出行程级联删除段数准确且版本冲突时一段都不删`() = runTest {
        placeDao.insert(TestDb.place("p1", "杭州东站"))
        val trip1 = repo.create("行一", null, null, listOf("p1")).id
        val trip2 = repo.create("行二", null, null, listOf("p1")).id
        scheduleDao.insert(TestDb.schedule("s1", trip1, "p1", "2026-10-31", 570, 600))
        scheduleDao.insert(TestDb.schedule("s2", trip1, "p1", "2026-10-31", 780, 840))
        scheduleDao.insert(TestDb.schedule("s3", trip2, "p1", "2026-11-05", 570, 600))
        val v1 = tripDao.getById(trip1)!!.updatedAt

        // 版本不匹配：成员、安排、版本全部保持原样（检查先于任何删除）
        val conflict = runCatching {
            repo.removePlaceVersioned(trip1, "p1", v1 - 1)
        }.exceptionOrNull()
        assertTrue(conflict is VersionConflictException)
        assertEquals(2, scheduleDao.forTrip(trip1).size)
        assertEquals(1, tripPlaceDao.placesForTrip(trip1).size)

        val removed = repo.removePlaceVersioned(trip1, "p1", v1)
        assertEquals(2, removed.first)
        assertTrue(removed.second.updatedAt > v1)
        assertEquals(0, scheduleDao.forTrip(trip1).size)
        assertTrue(tripPlaceDao.placesForTrip(trip1).isEmpty())
        // 另一行程不受影响
        assertEquals(listOf("s3"), scheduleDao.forTrip(trip2).map { it.schedule.id })
    }

    @Test
    fun `改日期预览与写入同一规则，移回待安排的段数一致`() = runTest {
        val tripId = seedTrip()
        placeDao.insert(TestDb.place("p2", "灵隐寺"))
        repo.addPlacesVersioned(tripId, listOf("p2"))
        addSchedule(TestDb.schedule("s_in", tripId, "p1", "2026-10-01", 540, 600))
        // 跨天尾落到 10-06，新区间 10-02..10-04 内整段在外
        addSchedule(TestDb.schedule("s_tail", tripId, "p1", "2026-10-05", 1320, 1530))
        // 0 分钟段只占开始日一天
        addSchedule(TestDb.schedule("s_zero", tripId, "p2", "2026-10-05", 600, 600))

        val preview = repo.outOfRangeSchedules(tripId, "2026-10-02", "2026-10-04")
        assertEquals(listOf("s_in", "s_tail", "s_zero"), preview.map { it.id }.sorted())
        // 预览不写库
        assertEquals(3, scheduleDao.forTrip(tripId).size)

        val version = tripDao.getById(tripId)!!.updatedAt
        val result = repo.updateTripVersioned(tripId, version, null, "2026-10-02", "2026-10-04")
        assertEquals(preview.size, result.removedSchedules)
        assertEquals(0, scheduleDao.forTrip(tripId).size)
        // 点位仍在行程里，只是回到待安排池
        assertEquals(listOf("p1", "p2"), repo.unscheduledPlaces(tripId).map { it.id }.sorted())
    }

    @Test
    fun `交换安排起点在同一事务写两段且聚合版本只推进一次`() = runTest {
        val tripId = seedTrip()
        val s1 = addSchedule(TestDb.schedule("s1", tripId, "p1", "2026-10-01", 540, 600)).first
        val s2 = addSchedule(TestDb.schedule("s2", tripId, "p1", "2026-10-01", 660, 720)).first

        // 等长交换：s1 ← 660..720，s2 ← 540..600
        val result = repo.swapScheduleStarts(
            s1.copy(startMin = s2.startMin, endMin = s2.startMin + (s1.endMin - s1.startMin)),
            s1.updatedAt,
            s2.copy(startMin = s1.startMin, endMin = s1.startMin + (s2.endMin - s2.startMin)),
            s2.updatedAt,
        )
        val written = result.first.associateBy { it.id }
        assertEquals(660, written.getValue("s1").startMin)
        assertEquals(720, written.getValue("s1").endMin)
        assertEquals(540, written.getValue("s2").startMin)
        assertEquals(600, written.getValue("s2").endMin)
        assertEquals("s1 时长保持 60", 60, written.getValue("s1").endMin - written.getValue("s1").startMin)
        assertEquals("s2 时长保持 60", 60, written.getValue("s2").endMin - written.getValue("s2").startMin)

        // 行程聚合版本只推进一次：大于两段旧版本，且与库里唯一一次推进一致。
        assertTrue(result.second > s1.updatedAt)
        assertTrue(result.second > s2.updatedAt)
        assertEquals(result.second, tripDao.getById(tripId)!!.updatedAt)
        assertEquals(660, scheduleDao.getById("s1")!!.startMin)
        assertEquals(540, scheduleDao.getById("s2")!!.startMin)
    }

    @Test
    fun `交换时第二段版本过期则两段都保持原值`() = runTest {
        val tripId = seedTrip()
        val s1 = addSchedule(TestDb.schedule("s1", tripId, "p1", "2026-10-01", 540, 600)).first
        val s2 = addSchedule(TestDb.schedule("s2", tripId, "p1", "2026-10-01", 660, 720)).first

        val failure = runCatching {
            repo.swapScheduleStarts(
                s1.copy(startMin = 660, endMin = 720),
                s1.updatedAt,
                s2.copy(startMin = 540, endMin = 600),
                s2.updatedAt - 1,
            )
        }.exceptionOrNull()

        assertTrue(failure is VersionConflictException)
        // 半交换回归：第一段也不得落库。
        assertEquals(540, scheduleDao.getById("s1")!!.startMin)
        assertEquals(600, scheduleDao.getById("s1")!!.endMin)
        assertEquals(660, scheduleDao.getById("s2")!!.startMin)
        assertEquals(720, scheduleDao.getById("s2")!!.endMin)
    }

    @Test
    fun `交换时第一段版本过期则两段都保持原值`() = runTest {
        val tripId = seedTrip()
        val s1 = addSchedule(TestDb.schedule("s1", tripId, "p1", "2026-10-01", 540, 600)).first
        val s2 = addSchedule(TestDb.schedule("s2", tripId, "p1", "2026-10-01", 660, 720)).first

        val failure = runCatching {
            repo.swapScheduleStarts(
                s1.copy(startMin = 660, endMin = 720),
                s1.updatedAt - 1,
                s2.copy(startMin = 540, endMin = 600),
                s2.updatedAt,
            )
        }.exceptionOrNull()

        assertTrue(failure is VersionConflictException)
        assertEquals(540, scheduleDao.getById("s1")!!.startMin)
        assertEquals(600, scheduleDao.getById("s1")!!.endMin)
        assertEquals(660, scheduleDao.getById("s2")!!.startMin)
        assertEquals(720, scheduleDao.getById("s2")!!.endMin)
    }

    @Test
    fun `交换两段都没有实际变化时不写库且不推进版本`() = runTest {
        val tripId = seedTrip()
        val s1 = addSchedule(TestDb.schedule("s1", tripId, "p1", "2026-10-01", 540, 600)).first
        val s2 = addSchedule(TestDb.schedule("s2", tripId, "p1", "2026-10-01", 660, 720)).first
        val tripBefore = tripDao.getById(tripId)!!.updatedAt

        val result = repo.swapScheduleStarts(s1, s1.updatedAt, s2, s2.updatedAt)

        assertEquals(listOf("s1", "s2"), result.first.map { it.id })
        assertEquals(tripBefore, result.second)
        assertEquals(tripBefore, tripDao.getById(tripId)!!.updatedAt)
        assertEquals(s1.updatedAt, scheduleDao.getById("s1")!!.updatedAt)
        assertEquals(s2.updatedAt, scheduleDao.getById("s2")!!.updatedAt)
    }

    @Test
    fun `交换跨行程两段被拒绝且不写库`() = runTest {
        val trip1 = seedTrip()
        val trip2 = repo.create("另一行", "2026-10-01", "2026-10-05", listOf("p1")).id
        val s1 = addSchedule(TestDb.schedule("s1", trip1, "p1", "2026-10-01", 540, 600)).first
        val s2 = addSchedule(TestDb.schedule("s2", trip2, "p1", "2026-10-01", 660, 720)).first

        val failure = runCatching {
            repo.swapScheduleStarts(
                s1.copy(startMin = 660, endMin = 720),
                s1.updatedAt,
                s2.copy(startMin = 540, endMin = 600),
                s2.updatedAt,
            )
        }.exceptionOrNull()

        assertTrue(failure is IllegalArgumentException)
        assertEquals(540, scheduleDao.getById("s1")!!.startMin)
        assertEquals(660, scheduleDao.getById("s2")!!.startMin)
    }

    @Test
    fun `交换跨天两段被拒绝且不写库`() = runTest {
        val tripId = seedTrip()
        val s1 = addSchedule(TestDb.schedule("s1", tripId, "p1", "2026-10-01", 540, 600)).first
        val s2 = addSchedule(TestDb.schedule("s2", tripId, "p1", "2026-10-02", 660, 720)).first

        val failure = runCatching {
            repo.swapScheduleStarts(
                s1.copy(startMin = 660, endMin = 720),
                s1.updatedAt,
                s2.copy(startMin = 540, endMin = 600),
                s2.updatedAt,
            )
        }.exceptionOrNull()

        assertTrue("跨天不能交换，必须先拒绝", failure is IllegalArgumentException)
        assertEquals(540, scheduleDao.getById("s1")!!.startMin)
        assertEquals("2026-10-01", scheduleDao.getById("s1")!!.planDate)
        assertEquals(660, scheduleDao.getById("s2")!!.startMin)
        assertEquals("2026-10-02", scheduleDao.getById("s2")!!.planDate)
    }

    @Test
    fun `交换只改时刻，参数里的 planDate 不落库`() = runTest {
        val tripId = seedTrip()
        val s1 = addSchedule(TestDb.schedule("s1", tripId, "p1", "2026-10-01", 540, 600)).first
        val s2 = addSchedule(TestDb.schedule("s2", tripId, "p1", "2026-10-01", 660, 720)).first

        // 入参故意把两段指到别的日期：落库日归属仍取当前行。
        repo.swapScheduleStarts(
            s1.copy(planDate = "2026-10-03", startMin = 660, endMin = 720),
            s1.updatedAt,
            s2.copy(planDate = "2026-10-04", startMin = 540, endMin = 600),
            s2.updatedAt,
        )

        val written1 = scheduleDao.getById("s1")!!
        val written2 = scheduleDao.getById("s2")!!
        assertEquals(660, written1.startMin)
        assertEquals(60, written1.endMin - written1.startMin)
        assertEquals("2026-10-01", written1.planDate)
        assertEquals("2026-10-01", written2.planDate)
    }

    @Test
    fun `批量加入点位校验缺失并支持大批量去重插入`() = runTest {
        val trip = repo.create("批量行程", null, null, emptyList())
        val bulkIds = (1..205).map { "bulk-$it" }
        placeDao.insertIgnore(bulkIds.map { TestDb.place(it, "批量点$it") })

        val added = repo.addPlacesVersioned(trip.id, bulkIds)
        assertEquals(205, added.first)
        assertEquals(205, tripPlaceDao.countInTrip(trip.id))
        assertTrue(added.second.updatedAt > trip.updatedAt)

        // 已存在成员不计新增，不重复推进版本
        val after = tripDao.getById(trip.id)!!
        val repeat = repo.addPlacesVersioned(trip.id, bulkIds)
        assertEquals(0, repeat.first)
        assertEquals(after.updatedAt, repeat.second.updatedAt)

        // 缺失点位整批拒绝，不部分插入
        val failure = runCatching {
            repo.addPlacesVersioned(trip.id, listOf("bulk-1", "missing-id", "bulk-2"))
        }.exceptionOrNull()
        assertTrue(failure is IllegalArgumentException)
        assertEquals("点位不存在：missing-id", failure?.message)
        assertEquals(205, tripPlaceDao.countInTrip(trip.id))
    }

    @Test
    fun `删点位批量推进受影响行程版本并保留既有更高版本`() = runTest {
        placeDao.insert(TestDb.place("p1", "西湖"))
        placeDao.insert(TestDb.place("p2", "灵隐寺"))
        val t1 = repo.create("t1", null, null, listOf("p1", "p2")).id
        val t2 = repo.create("t2", null, null, listOf("p1")).id
        val t3 = repo.create("t3", null, null, listOf("p2")).id
        val future = System.currentTimeMillis() + 86_400_000L
        tripDao.update(tripDao.getById(t1)!!.copy(updatedAt = future))
        val t2Before = tripDao.getById(t2)!!.updatedAt
        val t3Before = tripDao.getById(t3)!!.updatedAt
        val placeRepo = PlaceRepositoryImpl(
            db, db.placeDao(), db.placeListDao(), db.tripPlaceDao(), db.scheduleDao(), db.trafficLegDao(),
        )

        placeRepo.delete("p1")

        assertEquals("既有更高版本按 +1 继续推进", future + 1, tripDao.getById(t1)!!.updatedAt)
        assertTrue("普通版本严格增大", tripDao.getById(t2)!!.updatedAt > t2Before)
        assertEquals("未受影响的行程版本不变", t3Before, tripDao.getById(t3)!!.updatedAt)
    }

    @Test
    fun `旧删点位入口清掉行程成员与安排并推进行程版本`() = runTest {
        val tripId = seedTrip(placeIds = listOf("p1"))
        addSchedule(TestDb.schedule("s1", tripId, "p1", "2026-10-01", 540, 600))
        val before = tripDao.getById(tripId)!!
        val placeRepo = PlaceRepositoryImpl(
            db, db.placeDao(), db.placeListDao(), db.tripPlaceDao(), db.scheduleDao(), db.trafficLegDao(),
        )

        placeRepo.delete("p1")

        val after = tripDao.getById(tripId)!!
        assertTrue("受影响行程的聚合版本应推进", after.updatedAt > before.updatedAt)
        assertEquals(0, tripPlaceDao.placesForTrip(tripId).size)
        assertTrue(scheduleDao.forTrip(tripId).isEmpty())
        assertTrue(placeDao.getById("p1") == null)
    }
}
