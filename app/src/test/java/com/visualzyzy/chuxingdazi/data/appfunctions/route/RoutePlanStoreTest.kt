package com.visualzyzy.chuxingdazi.data.appfunctions.route

import com.tencent.tencentmap.mapsdk.maps.model.LatLng
import com.visualzyzy.chuxingdazi.data.tencent.RouteScheme
import com.visualzyzy.chuxingdazi.data.tencent.RouteStepInfo
import com.visualzyzy.chuxingdazi.data.tencent.RouteStepKind
import com.visualzyzy.chuxingdazi.data.tencent.StationLite
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 算路结果存储：全字段往返、30 分钟 TTL、最多 10 份按最旧淘汰、原子写失败保留旧文件、
 * 并发读写、损坏文件自愈（只记录一次）与伪造句柄。
 */
class RoutePlanStoreTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private var now = 1_700_000_000_000L
    private var nextId = 0

    private fun dir(): File = tmp.newFolder()

    private fun store(
        dir: File,
        writer: RoutePlanFileWriter = AtomicRoutePlanFileWriter,
        onCorrupt: (String) -> Unit = {},
    ): RoutePlanStore = RoutePlanStore(
        dir = dir,
        clock = { now },
        idFactory = { "plan-${++nextId}" },
        onCorrupt = onCorrupt,
        fileWriter = writer,
    )

    private fun file(dir: File) = File(dir, RoutePlanStore.FILE_NAME)

    private fun request(
        mode: String = "DRIVING",
        city: String? = null,
        departureEpochSec: Long? = null,
        wayPoints: List<StoredRouteNode> = emptyList(),
    ) = StoredRouteRequest(
        mode = mode,
        origin = StoredRouteNode("起点", 30.2561, 120.1428),
        destination = StoredRouteNode("终点", 30.2761, 120.1628),
        wayPoints = wayPoints,
        city = city,
        departureEpochSec = departureEpochSec,
    )

    private fun step(
        kind: RouteStepKind = RouteStepKind.DRIVE,
        fareYuan: Double? = null,
        degraded: Boolean = false,
    ) = RouteStepInfo(
        kind = kind,
        lineTitle = if (kind == RouteStepKind.BUS) "685路" else null,
        directionText = null,
        stationCount = null,
        boardName = null,
        alightName = null,
        boardLoc = null,
        alightLoc = null,
        instruction = null,
        roadName = null,
        fareYuan = fareYuan,
        distanceM = 100,
        durationSec = 60,
        points = listOf(LatLng(30.2561, 120.1428), LatLng(30.2761, 120.1628)),
        degraded = degraded,
    )

    private fun scheme(
        durationSec: Int = 600,
        distanceM: Int = 1_000,
        failures: List<Int> = emptyList(),
        steps: List<RouteStepInfo> = listOf(step()),
    ) = RouteScheme(
        durationSec = durationSec,
        distanceM = distanceM,
        lightNum = null,
        points = listOf(LatLng(30.2561, 120.1428), LatLng(30.2761, 120.1628)),
        steps = steps,
        transitLegFailures = failures,
    )

    @Test
    fun `保存后可按句柄读回完整方案与规范化请求`() = runBlocking {
        val dir = dir()
        val store = store(dir)
        val saved = store.save(
            request = request(mode = "TRANSIT", city = "杭州", departureEpochSec = 1_700_000_000),
            schemes = listOf(scheme(failures = listOf(1))),
            warnings = listOf("第 2 段无公交"),
        )

        assertTrue(saved.routePlanId.startsWith("plan-"))
        assertEquals(now + RoutePlanStore.TTL_MS, saved.expiresAtEpochMs)

        val loaded = store.load(saved.routePlanId)
        assertNotNull(loaded)
        requireNotNull(loaded)
        assertEquals("TRANSIT", loaded.mode)
        assertEquals("杭州", loaded.request.city)
        assertEquals(1_700_000_000L, loaded.request.departureEpochSec)
        assertEquals(listOf("第 2 段无公交"), loaded.warnings)
        assertEquals(2, loaded.schemes.single().points.size)
        assertEquals(120.1428, loaded.schemes.single().points.first().longitude, 1e-9)
        assertEquals(listOf(1), loaded.schemes.single().transitLegFailures)
        assertEquals(RouteStepKind.DRIVE, loaded.schemes.single().steps.single().kind)
    }

    @Test
    fun `超过 30 分钟的结果读取为 null 并清掉过期条目`() = runBlocking {
        val dir = dir()
        val store = store(dir)
        val saved = store.save(request(), listOf(scheme()), emptyList())

        now += RoutePlanStore.TTL_MS - 1
        assertNotNull(store.load(saved.routePlanId))

        now += 1
        assertNull(store.load(saved.routePlanId))
        // 过期条目已从文件清除：保存新结果后文件里只有新条目。
        val fresh = store.save(request(), listOf(scheme()), emptyList())
        assertNotNull(store.load(fresh.routePlanId))
        assertNull(store.load(saved.routePlanId))
    }

    @Test
    fun `最多保留 10 份且超出按最旧淘汰`() = runBlocking {
        val dir = dir()
        val store = store(dir)
        val ids = (1..12).map { index ->
            now += 1_000
            store.save(request(), listOf(scheme(durationSec = index)), emptyList()).routePlanId
        }

        // 最旧两份被淘汰，其余 10 份仍可读。
        assertNull(store.load(ids[0]))
        assertNull(store.load(ids[1]))
        ids.drop(2).forEach { id -> assertNotNull("$id 应仍在", store.load(id)) }
    }

    @Test
    fun `过期条目在保存前先被清理以腾出名额`() = runBlocking {
        val dir = dir()
        val store = store(dir)
        val oldId = store.save(request(), listOf(scheme()), emptyList()).routePlanId
        repeat(9) { store.save(request(), listOf(scheme()), emptyList()) }

        now += RoutePlanStore.TTL_MS
        val fresh = store.save(request(), listOf(scheme()), emptyList())
        assertNotNull(store.load(fresh.routePlanId))
        assertNull(store.load(oldId))
    }

    @Test
    fun `原子写中途失败时旧文件完整且不留临时文件`() = runBlocking {
        val dir = dir()
        val good = store(dir)
        val saved = good.save(request(), listOf(scheme()), emptyList())

        val failing = object : RoutePlanFileWriter {
            override fun write(target: File, text: String) {
                File(target.parentFile, target.name + ".tmp").writeText("{half", Charsets.UTF_8)
                throw IOException("模拟写到一半失败")
            }
        }
        val broken = store(dir, writer = failing)
        try {
            broken.save(request(), listOf(scheme()), emptyList())
            fail("应抛出 IOException")
        } catch (_: IOException) {
        }

        assertFalse(File(dir, RoutePlanStore.FILE_NAME + ".tmp").exists())
        val loaded = good.load(saved.routePlanId)
        assertNotNull(loaded)
        assertEquals(1, loaded!!.schemes.size)
    }

    @Test
    fun `原子替换二次重命名失败时还原并保留旧文件`() {
        val dir = dir()
        val target = File(dir, RoutePlanStore.FILE_NAME)
        target.writeText("旧方案完整内容", Charsets.UTF_8)
        val tmp = File(dir, RoutePlanStore.FILE_NAME + ".tmp")
        tmp.writeText("新方案内容", Charsets.UTF_8)

        val replaced = AtomicRoutePlanFileWriter.replace(tmp, target) { from, to ->
            if (from == tmp && to == target) false else from.renameTo(to)
        }

        assertFalse(replaced)
        assertTrue("替换失败后旧目标文件仍应存在", target.isFile)
        assertEquals("旧方案完整内容", target.readText(Charsets.UTF_8))
        assertFalse(File(dir, RoutePlanStore.FILE_NAME + ".bak").exists())
    }

    @Test
    fun `原子替换还原也失败时保留备份且不丢旧内容`() {
        val dir = dir()
        val target = File(dir, RoutePlanStore.FILE_NAME)
        target.writeText("旧方案完整内容", Charsets.UTF_8)
        val tmp = File(dir, RoutePlanStore.FILE_NAME + ".tmp")
        tmp.writeText("新方案内容", Charsets.UTF_8)
        val backup = File(dir, RoutePlanStore.FILE_NAME + ".bak")

        val replaced = AtomicRoutePlanFileWriter.replace(
            tmp = tmp,
            target = target,
            restoreByCopy = { _, _ -> false },
        ) { from, to ->
            when {
                from == tmp && to == target -> false
                from == backup && to == target -> false
                else -> from.renameTo(to)
            }
        }

        assertFalse(replaced)
        assertFalse("还原失败时主文件不存在", target.exists())
        assertTrue("还原失败必须保留备份现场", backup.isFile)
        assertEquals("旧方案完整内容", backup.readText(Charsets.UTF_8))
    }

    @Test
    fun `替换失败且还原失败后读取从备份恢复旧方案`() = runBlocking {
        val dir = dir()
        val good = store(dir)
        val old = good.save(request(), listOf(scheme()), emptyList())

        val failing = store(dir, writer = restoreFailingWriter())
        try {
            failing.save(request(), listOf(scheme(durationSec = 99)), emptyList())
            fail("替换与还原都失败应抛出 IOException")
        } catch (_: IOException) {
        }

        val backup = File(dir, RoutePlanStore.FILE_NAME + ".bak")
        assertFalse(file(dir).exists())
        assertTrue("还原失败后旧数据只在备份中，备份不得被删除", backup.isFile)

        val loaded = good.load(old.routePlanId)
        assertNotNull("主文件缺失时应从备份恢复旧方案", loaded)
        assertEquals(old.routePlanId, loaded!!.routePlanId)
        assertTrue("恢复后主文件应重新存在", file(dir).isFile)
        assertFalse("恢复成功后备份应清理", backup.exists())
    }

    @Test
    fun `替换失败且还原失败后 clear 一并清理备份`() = runBlocking {
        val dir = dir()
        val good = store(dir)
        val old = good.save(request(), listOf(scheme()), emptyList())
        val backup = File(dir, RoutePlanStore.FILE_NAME + ".bak")

        try {
            store(dir, writer = restoreFailingWriter()).save(request(), listOf(scheme()), emptyList())
            fail("替换与还原都失败应抛出 IOException")
        } catch (_: IOException) {
        }
        assertTrue(backup.isFile)

        good.clear()

        assertFalse("clear 必须删除备份文件", backup.exists())
        assertFalse(file(dir).exists())
        assertNull(good.load(old.routePlanId))
    }

    @Test
    fun `替换失败且还原失败后再次写入保留旧方案并清理备份`() = runBlocking {
        val dir = dir()
        val good = store(dir)
        val old = good.save(request(), listOf(scheme()), emptyList())
        val backup = File(dir, RoutePlanStore.FILE_NAME + ".bak")

        try {
            store(dir, writer = restoreFailingWriter()).save(request(), listOf(scheme()), emptyList())
            fail("替换与还原都失败应抛出 IOException")
        } catch (_: IOException) {
        }
        assertTrue(backup.isFile)

        val freshStore = store(dir)
        val fresh = freshStore.save(request(), listOf(scheme(durationSec = 77)), emptyList())

        assertNotNull("再次写入前应先收编备份中的旧方案", freshStore.load(old.routePlanId))
        assertNotNull(freshStore.load(fresh.routePlanId))
        assertFalse("再次写入成功后备份应清理", backup.exists())
        assertTrue(file(dir).isFile)
    }

    @Test
    fun `原子替换先备份旧文件且成功时清理备份`() {
        val dir = dir()
        val target = File(dir, RoutePlanStore.FILE_NAME)
        target.writeText("旧", Charsets.UTF_8)
        val tmp = File(dir, RoutePlanStore.FILE_NAME + ".tmp")
        tmp.writeText("新", Charsets.UTF_8)

        val replaced = AtomicRoutePlanFileWriter.replace(tmp, target) { from, to ->
            if (from == tmp && to == target) {
                // 模拟平台不支持直接覆盖目标：必须先移走旧文件后才成功。
                if (target.exists()) false else from.renameTo(to)
            } else {
                from.renameTo(to)
            }
        }

        assertTrue(replaced)
        assertEquals("新", target.readText(Charsets.UTF_8))
        assertFalse(tmp.exists())
        assertFalse(File(dir, RoutePlanStore.FILE_NAME + ".bak").exists())
    }

    @Test
    fun `并发读写同一 store 不产生损坏文件`() = runBlocking {
        val dir = dir()
        val store = store(dir)
        val saved = (1..24).map { index ->
            async(Dispatchers.Default) {
                store.save(request(), listOf(scheme(durationSec = index)), emptyList())
            }
        }.awaitAll()

        val readable = saved.count { store.load(it.routePlanId) != null }
        assertEquals(10, readable)
        assertTrue(file(dir).isFile)
        // 再写一份仍能正常读回，证明文件没有被并发写坏。
        val after = store.save(request(), listOf(scheme()), emptyList())
        assertNotNull(store.load(after.routePlanId))
    }

    @Test
    fun `clear 与在途写互斥且清空后文件与句柄都消失`() = runBlocking {
        val dir = dir()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val blockingWriter = object : RoutePlanFileWriter {
            override fun write(target: File, text: String) {
                kotlinx.coroutines.runBlocking {
                    entered.complete(Unit)
                    release.await()
                }
                AtomicRoutePlanFileWriter.write(target, text)
            }
        }
        val store = RoutePlanStore(
            dir = dir,
            clock = { now },
            idFactory = { "plan-${++nextId}" },
            fileWriter = blockingWriter,
        )

        val saveJob = launch(Dispatchers.IO) { store.save(request(), listOf(scheme()), emptyList()) }
        entered.await()

        val cleared = CompletableDeferred<Unit>()
        val clearJob = launch(Dispatchers.IO) {
            store.clear()
            cleared.complete(Unit)
        }
        assertFalse("写事务持有互斥时 clear 不得插队", cleared.isCompleted)

        release.complete(Unit)
        saveJob.join()
        clearJob.join()

        assertFalse("清空后目标文件必须不存在", file(dir).exists())
        assertFalse("清空后临时文件必须不存在", File(dir, "${RoutePlanStore.FILE_NAME}.tmp").exists())
        assertNull(store.load("plan-1"))
        // 清空后仍可正常写入与读取，证明互斥没有破坏 store 状态。
        val fresh = store.save(request(), listOf(scheme()), emptyList())
        assertNotNull(store.load(fresh.routePlanId))
    }

    @Test
    fun `损坏文件丢弃后按空库自愈且只记录一次`() = runBlocking {
        val dir = dir()
        val messages = mutableListOf<String>()
        val store = store(dir, onCorrupt = { messages += it })
        file(dir).writeText("not json", Charsets.UTF_8)

        assertNull(store.load("anything"))
        assertFalse(file(dir).exists())

        // 再次损坏：同一实例只记录一次。
        file(dir).writeText("{broken", Charsets.UTF_8)
        assertNull(store.load("anything"))
        assertEquals(1, messages.size)

        // 自愈后可正常写入与读取。
        val saved = store.save(request(), listOf(scheme()), emptyList())
        assertNotNull(store.load(saved.routePlanId))
    }

    @Test
    fun `版本不符的文件按损坏处理`() = runBlocking {
        val dir = dir()
        val store = store(dir)
        file(dir).writeText("""{"version":999,"entries":[]}""", Charsets.UTF_8)

        assertNull(store.load("plan-1"))
        assertFalse(file(dir).exists())
    }

    @Test
    fun `伪造或不存在的句柄读取为 null`() = runBlocking {
        val dir = dir()
        val store = store(dir)
        store.save(request(), listOf(scheme()), emptyList())

        assertNull(store.load(""))
        assertNull(store.load("not-a-real-plan"))
        assertNull(store.load("a".repeat(RoutePlanStore.MAX_ID_LENGTH + 1)))
        assertNull(store.load("plan\u0000-1"))
    }

    @Test
    fun `保存校验全部方案坐标字段并拒绝非法坐标或缺失字段`() = runBlocking {
        val dir = dir()
        val store = store(dir)

        fun customStep(
            points: List<LatLng> = listOf(LatLng(30.0, 120.0)),
            boardLoc: LatLng? = null,
            alightLoc: LatLng? = null,
            stations: List<StationLite> = emptyList(),
        ) = RouteStepInfo(
            kind = RouteStepKind.BUS,
            lineTitle = "1路",
            directionText = null,
            stationCount = 1,
            boardName = null,
            alightName = null,
            boardLoc = boardLoc,
            alightLoc = alightLoc,
            instruction = null,
            roadName = null,
            fareYuan = null,
            distanceM = 100,
            durationSec = 60,
            points = points,
            stations = stations,
        )

        fun customScheme(
            points: List<LatLng> = listOf(LatLng(30.0, 120.0)),
            steps: List<RouteStepInfo> = listOf(customStep()),
        ) = RouteScheme(
            durationSec = 600,
            distanceM = 1_000,
            lightNum = null,
            points = points,
            steps = steps,
        )

        fun coord(lat: Double, lng: Double): LatLng {
            // 腾讯 LatLng 构造器会校验范围；SDK 对象字段公开可写，用反射构造越界/非有限坐标。
            val point = LatLng(0.0, 0.0)
            LatLng::class.java.getField("latitude").setDouble(point, lat)
            LatLng::class.java.getField("longitude").setDouble(point, lng)
            return point
        }

        val invalidSchemes = listOf(
            customScheme(points = listOf(LatLng(30.0, 120.0), coord(Double.NaN, 120.0))),
            customScheme(points = listOf(LatLng(30.0, 120.0), coord(30.0, 180.1))),
            customScheme(steps = listOf(customStep(points = listOf(coord(90.1, 120.0))))),
            customScheme(steps = listOf(customStep(boardLoc = coord(91.0, 120.0)))),
            customScheme(steps = listOf(customStep(alightLoc = coord(30.0, Double.NEGATIVE_INFINITY)))),
            customScheme(steps = listOf(customStep(stations = listOf(StationLite("站", 30.0, 181.0))))),
            customScheme(steps = listOf(customStep(stations = listOf(StationLite("  ", 30.0, 120.0))))),
        )
        invalidSchemes.forEachIndexed { index, scheme ->
            try {
                store.save(request(), listOf(scheme), emptyList())
                fail("第 $index 个非法方案应被拒绝")
            } catch (_: IllegalArgumentException) {
            }
        }
        assertFalse("非法方案不得落盘", file(dir).exists())
    }

    @Test
    fun `合法边界坐标与站点字段保存后可读回`() = runBlocking {
        val dir = dir()
        val store = store(dir)
        val boundaryStep = RouteStepInfo(
            kind = RouteStepKind.BUS,
            lineTitle = "边界线",
            directionText = null,
            stationCount = 1,
            boardName = "上",
            alightName = "下",
            boardLoc = LatLng(-90.0, -180.0),
            alightLoc = LatLng(90.0, 180.0),
            instruction = null,
            roadName = null,
            fareYuan = null,
            distanceM = 100,
            durationSec = 60,
            points = listOf(LatLng(-90.0, -180.0), LatLng(90.0, 180.0)),
            stations = listOf(StationLite("边界站", 90.0, 180.0)),
        )
        val boundaryScheme = RouteScheme(
            durationSec = 600,
            distanceM = 1_000,
            lightNum = null,
            points = listOf(LatLng(-90.0, -180.0), LatLng(90.0, 180.0)),
            steps = listOf(boundaryStep),
        )

        val saved = store.save(request(), listOf(boundaryScheme), emptyList())
        val loaded = requireNotNull(store.load(saved.routePlanId))
        val step = loaded.schemes.single().steps.single()
        assertEquals(-90.0, step.boardLoc!!.latitude, 1e-9)
        assertEquals(-180.0, step.boardLoc!!.longitude, 1e-9)
        assertEquals(90.0, step.alightLoc!!.latitude, 1e-9)
        assertEquals(180.0, step.alightLoc!!.longitude, 1e-9)
        assertEquals(StationLite("边界站", 90.0, 180.0), step.stations.single())
    }

    @Test
    fun `clear 后旧代次保存被拒绝且不落盘`() = runBlocking {
        val dir = dir()
        val store = store(dir)
        val generation = store.generation
        store.clear()

        try {
            store.save(request(), listOf(scheme()), emptyList(), expectedGeneration = generation)
            fail("清空后旧代次保存应被拒绝")
        } catch (_: RoutePlanGenerationChangedException) {
        }
        assertFalse(file(dir).exists())
        val fresh = store.save(
            request(),
            listOf(scheme()),
            emptyList(),
            expectedGeneration = store.generation,
        )
        assertNotNull(store.load(fresh.routePlanId))
    }

    @Test
    fun `clear 删除失败时仍推进代次拒绝旧代次写回`() = runBlocking {
        val dir = dir()
        val store = store(dir)
        val oldGeneration = store.generation
        val target = file(dir)
        assertTrue("目标路径应为非空目录以模拟删除失败", target.mkdirs())
        val marker = File(target, "keep.txt")
        marker.writeText("keep")

        try {
            store.clear()
            fail("删除失败应抛出 IOException")
        } catch (_: IOException) {
        }

        assertTrue("删除失败也必须推进代次", store.generation > oldGeneration)
        try {
            store.save(
                request(),
                listOf(scheme()),
                emptyList(),
                expectedGeneration = oldGeneration,
            )
            fail("清空失败后旧代次保存仍应被拒绝")
        } catch (_: RoutePlanGenerationChangedException) {
        }
        assertTrue("原路径内容保持不变", target.isDirectory)
        assertEquals("keep", marker.readText())
    }

    @Test
    fun `保存拒绝超过 15 个途经点或空方案`() = runBlocking {
        val store = store(dir())
        val wayPoints = (1..16).map { StoredRouteNode("p$it", 30.0 + it * 0.001, 120.0) }

        try {
            store.save(
                request = request(wayPoints = wayPoints),
                schemes = listOf(scheme()),
                warnings = emptyList(),
            )
            fail("应拒绝超过 15 个途经点")
        } catch (_: IllegalArgumentException) {
        }

        try {
            store.save(request(), emptyList(), emptyList())
            fail("应拒绝空方案")
        } catch (_: IllegalArgumentException) {
        }
    }
}

/** 模拟目标已存在时直接替换失败、备份后替换仍失败且还原也失败：只留下完整的 .bak 现场。 */
private fun restoreFailingWriter(): RoutePlanFileWriter = object : RoutePlanFileWriter {
    override fun write(target: File, text: String) {
        val parent = target.parentFile ?: throw IOException("路线方案路径缺少父目录")
        if (!parent.exists() && !parent.mkdirs()) throw IOException("无法创建路线方案目录")
        val tmp = File(parent, target.name + ".tmp")
        val backup = File(parent, target.name + ".bak")
        try {
            tmp.writeText(text, Charsets.UTF_8)
            val replaced = AtomicRoutePlanFileWriter.replace(
                tmp = tmp,
                target = target,
                restoreByCopy = { _, _ -> false },
            ) { from, to ->
                when {
                    from == tmp && to == target -> false
                    from == backup && to == target -> false
                    else -> from.renameTo(to)
                }
            }
            if (!replaced) throw IOException("无法写入路线方案文件")
        } finally {
            runCatching { if (tmp.exists()) tmp.delete() }
        }
    }
}
