package com.visualzyzy.chuxingdazi.data.db

import androidx.room.withTransaction
import com.visualzyzy.chuxingdazi.data.db.entity.ListEntity
import com.visualzyzy.chuxingdazi.data.db.entity.PackingItemEntity
import com.visualzyzy.chuxingdazi.data.db.entity.PlaceListEntity
import com.visualzyzy.chuxingdazi.data.db.entity.TripPlaceEntity
import com.visualzyzy.chuxingdazi.data.repo.ListRepositoryImpl
import com.visualzyzy.chuxingdazi.data.repo.PlaceRepositoryImpl
import com.visualzyzy.chuxingdazi.data.repo.TripRepositoryImpl
import com.visualzyzy.chuxingdazi.data.repo.VersionConflictException
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

/**
 * 删除事务内影响快照复核：确认后若影响面发生并发变化（新增关系/成员/安排/物资），
 * `*DeleteVersioned` 必须抛版本冲突且不删除任何数据；影响面未变时按确认结果完整删除。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class DeleteImpactTransactionTest {

    private lateinit var db: ChuxingdaziDatabase
    private lateinit var places: PlaceRepositoryImpl
    private lateinit var lists: ListRepositoryImpl
    private lateinit var trips: TripRepositoryImpl

    @Before
    fun setUp() {
        db = TestDb.create()
        places = PlaceRepositoryImpl(
            db, db.placeDao(), db.placeListDao(), db.tripPlaceDao(), db.scheduleDao(), db.trafficLegDao(),
        )
        lists = ListRepositoryImpl(db, db.listDao(), db.placeListDao())
        trips = TripRepositoryImpl(db, db.tripDao(), db.tripPlaceDao(), db.scheduleDao(), db.placeDao())
    }

    @After
    fun tearDown() {
        TestDb.closeDb(db)
    }

    private suspend fun seedBasics(placeVersion: Long = 1_000L) {
        db.placeDao().insert(TestDb.place("p1", "西湖").copy(updatedAt = placeVersion))
        db.placeDao().insert(TestDb.place("p2", "灵隐寺"))
        db.listDao().insert(ListEntity("l1", "清单一", null, 0, 1_000, 1_000))
        db.tripDao().insert(TestDb.trip("t1", "行程一").copy(updatedAt = 1_000L))
        db.tripDao().insert(TestDb.trip("t2", "行程二").copy(updatedAt = 1_000L))
    }

    @Test
    fun `删点位事务内复核同量替换的清单关系`() = runTest {
        seedBasics()
        db.listDao().insert(ListEntity("l2", "清单二", null, 1, 1_000, 1_000))
        db.placeListDao().insertIgnore(PlaceListEntity("p1", "l1", 1_000))
        val place = db.placeDao().getById("p1")!!
        val impact = places.placeDeleteImpact("p1")
        assertEquals(1, impact.listRelations)

        db.placeListDao().remove("p1", "l1")
        db.placeListDao().insertIgnore(PlaceListEntity("p1", "l2", 1_000))

        val failure = runCatching {
            places.placeDeleteVersioned("p1", place.updatedAt, impact)
        }.exceptionOrNull()

        assertTrue(failure is VersionConflictException)
        assertNotNull(db.placeDao().getById("p1"))
        assertEquals(listOf("l2"), db.placeListDao().relationsForPlace("p1").map { it.listId })
    }

    @Test
    fun `删点位事务内复核成员与安排变化并拒绝`() = runTest {
        seedBasics()
        db.tripPlaceDao().insertIgnore(TripPlaceEntity("t1", "p1", 1_000))
        db.scheduleDao().insert(TestDb.schedule("s1", "t1", "p1", "2026-12-05", 600, 660))
        val place = db.placeDao().getById("p1")!!
        val impact = places.placeDeleteImpact("p1")

        // 确认后新增成员关系与安排（不推进点位版本）
        db.tripPlaceDao().insertIgnore(TripPlaceEntity("t2", "p1", 1_001))
        db.scheduleDao().insert(TestDb.schedule("s2", "t2", "p1", "2026-12-05", 700, 760))

        val failure = runCatching {
            places.placeDeleteVersioned("p1", place.updatedAt, impact)
        }.exceptionOrNull()

        assertTrue(failure is VersionConflictException)
        assertNotNull(db.placeDao().getById("p1"))
        assertEquals(2, db.tripPlaceDao().tripIdsForPlace("p1").size)
        assertEquals(2, db.scheduleDao().countForPlace("p1"))
    }

    @Test
    fun `安排与受影响行程并集不变时也复核实际成员关系`() = runTest {
        seedBasics()
        db.tripPlaceDao().insertIgnore(TripPlaceEntity("t1", "p1", 1_000))
        db.scheduleDao().insert(TestDb.schedule("s1", "t1", "p1", "2026-12-05", 600, 660))
        db.scheduleDao().insert(TestDb.schedule("s2", "t2", "p1", "2026-12-05", 600, 660))
        val impact = places.placeDeleteImpact("p1")

        db.tripPlaceDao().remove("t1", "p1")
        db.tripPlaceDao().insertIgnore(TripPlaceEntity("t2", "p1", 1_000))

        val failure = runCatching {
            places.placeDeleteVersioned("p1", 1_000, impact)
        }.exceptionOrNull()

        assertTrue(failure is VersionConflictException)
        assertNotNull(db.placeDao().getById("p1"))
        assertTrue(db.tripPlaceDao().isMember("t2", "p1"))
        assertEquals(2, db.scheduleDao().countForPlace("p1"))
    }

    @Test
    fun `删点位影响快照一致时成功删除并推进受影响行程版本`() = runTest {
        seedBasics()
        db.placeListDao().insertIgnore(PlaceListEntity("p1", "l1", 1_000))
        db.tripPlaceDao().insertIgnore(TripPlaceEntity("t1", "p1", 1_000))
        db.scheduleDao().insert(TestDb.schedule("s1", "t1", "p1", "2026-12-05", 600, 660))
        val place = db.placeDao().getById("p1")!!
        val impact = places.placeDeleteImpact("p1")
        val future = System.currentTimeMillis() + 86_400_000L
        db.tripDao().update(db.tripDao().getById("t1")!!.copy(updatedAt = future))

        val outcome = places.placeDeleteVersioned("p1", place.updatedAt, impact)

        assertEquals(1, outcome.removedListRelations)
        assertEquals(1, outcome.removedTripMembers)
        assertEquals(1, outcome.removedSchedules)
        assertEquals(1, outcome.affectedTrips)
        assertNull(db.placeDao().getById("p1"))
        assertEquals("受影响行程的既有更高版本按 +1 推进", future + 1, db.tripDao().getById("t1")!!.updatedAt)
        assertEquals(1_000L, db.tripDao().getById("t2")!!.updatedAt)
    }

    @Test
    fun `删清单事务内复核同量替换的成员关系`() = runTest {
        seedBasics()
        db.placeListDao().insertIgnore(PlaceListEntity("p1", "l1", 1_000))
        val list = db.listDao().getById("l1")!!
        val relations = lists.listDeleteImpact("l1")

        db.placeListDao().remove("p1", "l1")
        db.placeListDao().insertIgnore(PlaceListEntity("p2", "l1", 1_000))

        val failure = runCatching {
            lists.listDeleteVersioned("l1", list.updatedAt, relations)
        }.exceptionOrNull()

        assertTrue(failure is VersionConflictException)
        assertNotNull(db.listDao().getById("l1"))
        val fresh = lists.listDeleteImpact("l1")
        assertEquals(listOf("p2"), fresh.map { it.placeId })

        val removed = lists.listDeleteVersioned("l1", list.updatedAt, fresh)
        assertEquals(1, removed)
        assertNull(db.listDao().getById("l1"))
        assertEquals(0, db.placeListDao().countInList("l1"))
    }

    @Test
    fun `删行程事务内复核成员安排物资变化并拒绝`() = runTest {
        seedBasics()
        db.tripPlaceDao().insertIgnore(TripPlaceEntity("t1", "p1", 1_000))
        db.scheduleDao().insert(TestDb.schedule("s1", "t1", "p1", "2026-12-05", 600, 660))
        db.packingDao().insert(
            PackingItemEntity("i1", "t1", "雨伞", false, 0, 1_000, 1_000),
        )
        val trip = db.tripDao().getById("t1")!!
        val impact = trips.tripDeleteImpact("t1")
        assertEquals(1, impact.memberCount)
        assertEquals(1, impact.schedules.size)
        assertEquals(1, impact.packingCount)

        // 确认后新增物资（不推进行程版本）
        db.packingDao().insert(
            PackingItemEntity("i2", "t1", "相机", false, 1, 1_001, 1_001),
        )

        val failure = runCatching {
            trips.tripDeleteVersioned("t1", trip.updatedAt, impact)
        }.exceptionOrNull()

        assertTrue(failure is VersionConflictException)
        assertNotNull(db.tripDao().getById("t1"))
        assertEquals(2, db.packingDao().countForTrip("t1").total)
        assertEquals(1, db.tripPlaceDao().countInTrip("t1"))
        assertEquals(1, db.scheduleDao().countForTripPlace("t1", "p1"))

        val fresh = trips.tripDeleteImpact("t1")
        val outcome = trips.tripDeleteVersioned("t1", trip.updatedAt, fresh)
        assertEquals(1, outcome.removedMembers)
        assertEquals(1, outcome.removedSchedules)
        assertEquals(2, outcome.removedPackingItems)
        assertNull(db.tripDao().getById("t1"))
    }

    @Test
    fun `删行程事务内复核物资版本`() = runTest {
        seedBasics()
        val item = PackingItemEntity("i1", "t1", "雨伞", false, 0, 1_000, 1_000)
        db.packingDao().insert(item)
        val impact = trips.tripDeleteImpact("t1")
        val changed = item.copy(isDone = true, updatedAt = 1_001)
        db.packingDao().update(changed)

        val failure = runCatching {
            trips.tripDeleteVersioned("t1", 1_000, impact)
        }.exceptionOrNull()

        assertTrue(failure is VersionConflictException)
        assertEquals(1_000L, db.tripDao().getById("t1")?.updatedAt)
        assertEquals(changed, db.packingDao().getById("i1"))
    }

    @Test
    fun `删点位成功时推进超过单批绑定上限的全部受影响行程版本`() = runTest {
        seedBasics()
        val future = System.currentTimeMillis() + 86_400_000L
        val tripIds = (1..1_005).map { "shared-$it" }
        db.withTransaction {
            for (tripId in tripIds.asReversed()) {
                db.tripDao().insert(TestDb.trip(tripId, tripId).copy(updatedAt = future))
                db.tripPlaceDao().insertIgnore(TripPlaceEntity(tripId, "p1", 1_000))
            }
            db.scheduleDao().insert(TestDb.schedule("s1", "t1", "p1", "2026-12-05", 600, 660))
        }
        val impact = places.placeDeleteImpact("p1")
        assertEquals(tripIds.sorted(), impact.members.map { it.tripId })

        val outcome = places.placeDeleteVersioned("p1", 1_000, impact)

        assertEquals(tripIds.size, outcome.removedTripMembers)
        assertEquals(tripIds.size + 1, outcome.affectedTrips)
        assertNull(db.placeDao().getById("p1"))
        assertEquals(0, db.scheduleDao().countForPlace("p1"))
        val remaining = db.tripDao().getAll().associate { it.id to it.updatedAt }
        assertTrue(tripIds.all { remaining[it] == future + 1 })
        assertTrue(remaining.getValue("t1") > 1_000)
        assertEquals(1_000L, remaining["t2"])
    }
}
