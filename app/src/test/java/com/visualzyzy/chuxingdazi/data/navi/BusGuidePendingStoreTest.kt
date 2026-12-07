package com.visualzyzy.chuxingdazi.data.navi

import com.tencent.tencentmap.mapsdk.maps.model.LatLng
import com.visualzyzy.chuxingdazi.data.tencent.RouteScheme
import com.visualzyzy.chuxingdazi.data.tencent.RouteStepInfo
import com.visualzyzy.chuxingdazi.data.tencent.RouteStepKind
import com.visualzyzy.chuxingdazi.data.tencent.StationLite
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * 公交导航快照落盘/读取/校验（修复方案 §五 5.1 第 1~7 项）：
 * 全字段往返、段号、有效期、版本、损坏数据、空步骤/越界、覆盖写。
 */
class BusGuidePendingStoreTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private var now = 1_700_000_000_000L
    private lateinit var dir: File
    private lateinit var store: BusGuidePendingStore

    private fun newStore(): BusGuidePendingStore {
        dir = tmp.newFolder()
        return BusGuidePendingStore(dir, clock = { now })
    }

    private fun snapshotFile() = File(dir, BusGuidePendingStore.FILE_NAME)

    private val walkStep = RouteStepInfo(
        kind = RouteStepKind.WALK,
        lineTitle = null,
        directionText = null,
        stationCount = null,
        boardName = null,
        alightName = null,
        boardLoc = null,
        alightLoc = null,
        instruction = "公交断链 · 步行替代",
        roadName = null,
        fareYuan = null,
        distanceM = 800,
        durationSec = 600,
        points = listOf(LatLng(39.10, 117.20), LatLng(39.104, 117.204)),
        degraded = true,
    )

    private val busStep = RouteStepInfo(
        kind = RouteStepKind.BUS,
        lineTitle = "685路",
        directionText = "王顶堤公交站方向",
        stationCount = 6,
        boardName = "万东路",
        alightName = "和平路",
        boardLoc = LatLng(39.1001, 117.2001),
        alightLoc = LatLng(39.1109, 117.2109),
        instruction = null,
        roadName = null,
        fareYuan = 2.0,
        distanceM = 4200,
        durationSec = 900,
        points = listOf(LatLng(39.1, 117.2), LatLng(39.105, 117.205), LatLng(39.11, 117.21)),
        stations = listOf(
            StationLite("万东路", 39.1001, 117.2001),
            StationLite("和平路", 39.1109, 117.2109),
        ),
        runningStatus = 300,
        mergedTitles = listOf("685路", "872路"),
        boardExit = "D1口",
        alightExit = "H口",
    )

    private val scheme = RouteScheme(
        durationSec = 1600,
        distanceM = 5200,
        lightNum = null,
        points = listOf(LatLng(39.1, 117.2), LatLng(39.11, 117.21)),
        steps = listOf(walkStep, busStep),
        trafficLevels = listOf(1, 2),
        transitLegFailures = listOf(0),
    )

    private val pending = PendingBusGuide(
        scheme = scheme,
        originName = "家",
        dest = NodeLite("公司", 39.2, 117.3),
        waypoints = listOf(NodeLite("途经A", 39.15, 117.25)),
    )

    @Test
    fun fullRoundTripPreservesEveryField() {
        store = newStore()
        assertTrue(store.save(pending, index = 1, degradedLegContinues = true))

        val snap = store.load()
        assertNotNull(snap)
        snap!!
        assertEquals(1, snap.index)
        assertTrue(snap.degradedLegContinues)
        assertEquals(now, snap.savedAt)
        assertEquals("家", snap.pending.originName)
        assertEquals("公司", snap.pending.dest.name)
        assertEquals(39.2, snap.pending.dest.lat, 0.0)
        assertEquals(117.3, snap.pending.dest.lng, 0.0)
        assertEquals(1, snap.pending.waypoints.size)
        assertEquals("途经A", snap.pending.waypoints[0].name)
        assertSchemeEquals(scheme, snap.pending.scheme)
    }

    @Test
    fun overshotWindowEndRoundTrip() {
        store = newStore()
        val end = now + 120_000L
        assertTrue(store.save(pending, index = 1, degradedLegContinues = false, overshotWindowEndEpochMs = end))
        assertEquals(end, store.load()?.overshotWindowEndEpochMs)
    }

    @Test
    fun legacySnapshotWithoutWindowLoadsAsNull() {
        store = newStore()
        store.save(pending, index = 0, degradedLegContinues = false)
        // 旧版本文件没有该字段：解码必须成功且按 null 处理
        val text = snapshotFile().readText(Charsets.UTF_8)
            .replace(Regex("\"overshotWindowEndEpochMs\":null,?"), "")
        snapshotFile().writeText(text, Charsets.UTF_8)

        val snap = store.load()
        assertNotNull(snap)
        assertNull(snap!!.overshotWindowEndEpochMs)
    }

    @Test
    fun indexRoundTrip() {        store = newStore()
        assertTrue(store.save(pending, index = 1, degradedLegContinues = false))
        assertEquals(1, store.load()?.index)
    }

    @Test
    fun validWithin59Minutes() {
        store = newStore()
        store.save(pending, index = 0, degradedLegContinues = false)
        now += 59 * 60 * 1000L
        assertNotNull(store.load())
    }

    @Test
    fun expiredAfter61MinutesDeletesFile() {
        store = newStore()
        store.save(pending, index = 0, degradedLegContinues = false)
        now += 61 * 60 * 1000L
        assertNull(store.load())
        assertFalse(snapshotFile().exists())
    }

    @Test
    fun versionMismatchDeletesFile() {
        store = newStore()
        store.save(pending, index = 0, degradedLegContinues = false)
        val text = snapshotFile().readText(Charsets.UTF_8)
        snapshotFile().writeText(text.replace("\"version\":1", "\"version\":0"), Charsets.UTF_8)

        assertNull(store.load())
        assertFalse(snapshotFile().exists())
    }

    @Test
    fun corruptJsonReturnsNullAndDeletes() {
        store = newStore()
        snapshotFile().writeText("{not json", Charsets.UTF_8)
        assertNull(store.load())
        assertFalse(snapshotFile().exists())
    }

    @Test
    fun missingFieldsReturnNullAndDelete() {
        store = newStore()
        snapshotFile().writeText("{\"version\":1}", Charsets.UTF_8)
        assertNull(store.load())
        assertFalse(snapshotFile().exists())
    }

    @Test
    fun emptyStepsRejected() {
        store = newStore()
        store.save(pending.copy(scheme = scheme.copy(steps = emptyList())), index = 0, degradedLegContinues = false)
        assertNull(store.load())
        assertFalse(snapshotFile().exists())
    }

    @Test
    fun indexOutOfRangeRejected() {
        store = newStore()
        store.save(pending, index = 5, degradedLegContinues = false)
        assertNull(store.load())
        assertFalse(snapshotFile().exists())
    }

    @Test
    fun secondSaveOverwritesFirstWithoutTempLeftover() {
        store = newStore()
        store.save(pending, index = 0, degradedLegContinues = false)
        val newer = pending.copy(originName = "新起点", dest = NodeLite("新终点", 39.3, 117.4))
        assertTrue(store.save(newer, index = 1, degradedLegContinues = true))

        val snap = store.load()
        assertEquals("新起点", snap?.pending?.originName)
        assertEquals("新终点", snap?.pending?.dest?.name)
        assertEquals(1, snap?.index)
        assertFalse(File(dir, "${BusGuidePendingStore.FILE_NAME}.tmp").exists())
    }

    @Test
    fun clearRemovesFile() {
        store = newStore()
        store.save(pending, index = 0, degradedLegContinues = false)
        store.clear()
        assertFalse(snapshotFile().exists())
        assertNull(store.load())
    }

    // ---- 字段级比较（腾讯 LatLng 不依赖 equals）----

    private fun assertSchemeEquals(expected: RouteScheme, actual: RouteScheme) {
        assertEquals(expected.durationSec, actual.durationSec)
        assertEquals(expected.distanceM, actual.distanceM)
        assertEquals(expected.lightNum, actual.lightNum)
        assertLatLngs(expected.points, actual.points)
        assertEquals(expected.trafficLevels, actual.trafficLevels)
        assertEquals(expected.transitLegFailures, actual.transitLegFailures)
        assertEquals(expected.steps.size, actual.steps.size)
        expected.steps.zip(actual.steps).forEach { (e, a) -> assertStepEquals(e, a) }
    }

    private fun assertStepEquals(expected: RouteStepInfo, actual: RouteStepInfo) {
        assertEquals(expected.kind, actual.kind)
        assertEquals(expected.lineTitle, actual.lineTitle)
        assertEquals(expected.directionText, actual.directionText)
        assertEquals(expected.stationCount, actual.stationCount)
        assertEquals(expected.boardName, actual.boardName)
        assertEquals(expected.alightName, actual.alightName)
        assertNullableLatLng(expected.boardLoc, actual.boardLoc)
        assertNullableLatLng(expected.alightLoc, actual.alightLoc)
        assertEquals(expected.instruction, actual.instruction)
        assertEquals(expected.roadName, actual.roadName)
        assertEquals(expected.fareYuan, actual.fareYuan)
        assertEquals(expected.distanceM, actual.distanceM)
        assertEquals(expected.durationSec, actual.durationSec)
        assertLatLngs(expected.points, actual.points)
        assertEquals(expected.stations, actual.stations)
        assertEquals(expected.runningStatus, actual.runningStatus)
        assertEquals(expected.mergedTitles, actual.mergedTitles)
        assertEquals(expected.degraded, actual.degraded)
        assertEquals(expected.boardExit, actual.boardExit)
        assertEquals(expected.alightExit, actual.alightExit)
    }

    private fun assertLatLngs(expected: List<LatLng>, actual: List<LatLng>) {
        assertEquals(expected.size, actual.size)
        expected.zip(actual).forEach { (e, a) ->
            assertEquals(e.latitude, a.latitude, 0.0)
            assertEquals(e.longitude, a.longitude, 0.0)
        }
    }

    private fun assertNullableLatLng(expected: LatLng?, actual: LatLng?) {
        if (expected == null || actual == null) {
            assertEquals(expected, actual)
            return
        }
        assertEquals(expected.latitude, actual.latitude, 0.0)
        assertEquals(expected.longitude, actual.longitude, 0.0)
    }
}
