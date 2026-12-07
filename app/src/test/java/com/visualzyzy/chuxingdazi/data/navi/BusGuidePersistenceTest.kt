package com.visualzyzy.chuxingdazi.data.navi

import com.tencent.tencentmap.mapsdk.maps.model.LatLng
import com.visualzyzy.chuxingdazi.data.tencent.RouteScheme
import com.visualzyzy.chuxingdazi.data.tencent.RouteStepInfo
import com.visualzyzy.chuxingdazi.data.tencent.RouteStepKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 持久化控制器守卫（修复方案 §五 5.1 第 10 项）：到达/收尾/空段/越界不写；
 * 清理后迟到写入不重建文件；串行写入后写覆盖前写；只存剩余途经点。
 */
class BusGuidePersistenceTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val now = 1_700_000_000_000L
    private lateinit var store: BusGuidePendingStore
    private lateinit var persistence: BusGuidePersistence
    private lateinit var base: PendingBusGuide

    private val walkStep = RouteStepInfo(
        kind = RouteStepKind.WALK,
        lineTitle = null,
        directionText = null,
        stationCount = null,
        boardName = null,
        alightName = null,
        boardLoc = null,
        alightLoc = null,
        instruction = null,
        roadName = null,
        fareYuan = null,
        distanceM = 300,
        durationSec = 240,
        points = listOf(LatLng(39.1, 117.2), LatLng(39.102, 117.202)),
    )

    private val busStep = RouteStepInfo(
        kind = RouteStepKind.BUS,
        lineTitle = "685路",
        directionText = "王顶堤方向",
        stationCount = 4,
        boardName = "万东路",
        alightName = "和平路",
        boardLoc = LatLng(39.102, 117.202),
        alightLoc = LatLng(39.11, 117.21),
        instruction = null,
        roadName = null,
        fareYuan = 2.0,
        distanceM = 3000,
        durationSec = 800,
        points = listOf(LatLng(39.102, 117.202), LatLng(39.11, 117.21)),
    )

    @Before
    fun setUp() {
        store = BusGuidePendingStore(tmp.newFolder(), clock = { now })
        persistence = BusGuidePersistence(store)
        base = PendingBusGuide(
            scheme = RouteScheme(
                durationSec = 1200,
                distanceM = 3300,
                lightNum = null,
                points = listOf(LatLng(39.1, 117.2), LatLng(39.11, 117.21)),
                steps = listOf(walkStep, busStep),
            ),
            originName = "家",
            dest = NodeLite("公司", 39.2, 117.3),
            waypoints = listOf(NodeLite("途经A", 39.15, 117.25), NodeLite("途经B", 39.18, 117.28)),
        )
    }

    private fun state(
        index: Int = 0,
        arrived: Boolean = false,
        steps: List<RouteStepInfo> = base.scheme.steps,
    ) = BusUiState(steps = steps, currentIndex = index, arrived = arrived)

    @Test
    fun persistsWhenActive() {
        assertTrue(persistence.persist(base, state(), BusSessionState(0, false), isFinishing = false))
        assertNotNull(store.load())
    }

    @Test
    fun skipsWhenArrived() {
        assertFalse(persistence.persist(base, state(arrived = true), BusSessionState(0, false), isFinishing = false))
        assertNull(store.load())
    }

    @Test
    fun skipsWhenFinishing() {
        assertFalse(persistence.persist(base, state(), BusSessionState(0, false), isFinishing = true))
        assertNull(store.load())
    }

    @Test
    fun skipsWhenStepsEmpty() {
        assertFalse(
            persistence.persist(base, state(steps = emptyList()), BusSessionState(0, false), isFinishing = false),
        )
        assertNull(store.load())
    }

    @Test
    fun skipsWhenIndexOutOfRange() {
        assertFalse(persistence.persist(base, state(index = 2), BusSessionState(0, false), isFinishing = false))
        assertNull(store.load())
    }

    @Test
    fun lateWriteAfterClearDoesNotRecreateFile() {
        persistence.clear()
        assertFalse(persistence.persist(base, state(), BusSessionState(0, false), isFinishing = false))
        assertNull(store.load())
    }

    @Test
    fun laterWriteWins() {
        persistence.persist(base, state(index = 0), BusSessionState(0, false), isFinishing = false)
        persistence.persist(base, state(index = 1), BusSessionState(0, false), isFinishing = false)
        assertEquals(1, store.load()?.index)
    }

    @Test
    fun persistsOnlyRemainingWaypoints() {
        assertTrue(persistence.persist(base, state(), BusSessionState(1, false), isFinishing = false))
        val loaded = store.load()!!.pending.waypoints
        assertEquals(1, loaded.size)
        assertEquals("途经B", loaded[0].name)
    }

    @Test
    fun persistsDegradedLegContinues() {
        assertTrue(persistence.persist(base, state(), BusSessionState(0, true), isFinishing = false))
        assertTrue(store.load()!!.degradedLegContinues)
    }

    @Test
    fun persistsStepsFromStateNotFromBase() {
        val replaced = listOf(walkStep.copy(instruction = "重算后的步行"))
        persistence.persist(base, state(steps = replaced), BusSessionState(0, false), isFinishing = false)
        assertEquals("重算后的步行", store.load()!!.pending.scheme.steps[0].instruction)
    }
}
