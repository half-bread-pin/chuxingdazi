package com.visualzyzy.chuxingdazi.data.navi

import java.io.File
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 导航交接存储：TTL、被新交接作废、错误 id、并发创建、进程重启、一次性消费与损坏自愈。
 * 纯 JVM（无 Robolectric），证明交接存储不依赖 Android 运行时。
 */
class NavigationHandoffStoreTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var dir: File
    private var now = 1_000_000L

    @Before
    fun setUp() {
        dir = File(tmp.newFolder(), "appfunctions")
    }

    private fun store(
        nonce: String = "proc-1",
        ids: ArrayDeque<String> = ArrayDeque((1..16).map { "h$it" }),
    ): NavigationHandoffStore = NavigationHandoffStore(
        dir = dir,
        clock = { now },
        idFactory = { ids.removeFirstOrNull() ?: "overflow" },
        nonceFactory = { nonce },
        onCorrupt = {},
    )

    @Test
    fun `create 分配唯一 requestCode 且可 peek`() = runBlocking {
        val s = store()
        val a = s.create("plan-1", 0, "DRIVING", "route-a")
        val b = s.create("plan-1", 1, "TRANSIT", null)

        assertTrue(a.requestCode > 0)
        assertTrue(b.requestCode > a.requestCode)
        assertTrue(a.requestCode != b.requestCode)
        assertEquals(HandoffLookup.Valid(a), s.peek(a.handoffId))
        assertEquals(HandoffLookup.Valid(b), s.peek(b.handoffId))
    }

    @Test
    fun `超过 TTL 后 peek 为 Expired`() = runBlocking {
        val s = store()
        val h = s.create("plan-1", 0, "DRIVING", "route-a")
        now += NavigationHandoffRepository.TTL_MS

        assertEquals(HandoffLookup.Expired, s.peek(h.handoffId))
    }

    @Test
    fun `交接过期时刻不超过传入的路线方案过期上限`() = runBlocking {
        val s = store()
        val cap = now + 5 * 60 * 1000L
        val h = s.create("plan-1", 0, "TRANSIT", null, maxExpiresAtEpochMs = cap)

        assertEquals(cap, h.expiresAtEpochMs)
        assertEquals(HandoffLookup.Valid(h), s.peek(h.handoffId))

        now = cap
        assertEquals(HandoffLookup.Expired, s.peek(h.handoffId))
    }

    @Test
    fun `上限晚于默认 TTL 时仍按默认 TTL 过期`() = runBlocking {
        val s = store()
        val h = s.create(
            "plan-1",
            0,
            "TRANSIT",
            null,
            maxExpiresAtEpochMs = now + NavigationHandoffRepository.TTL_MS + 10_000,
        )

        assertEquals(now + NavigationHandoffRepository.TTL_MS, h.expiresAtEpochMs)
    }

    @Test
    fun `方案已过期时拒绝创建交接`() = runBlocking {
        val s = store()
        val before = now
        try {
            s.create("plan-1", 0, "TRANSIT", null, maxExpiresAtEpochMs = now)
            fail("方案已过期不应创建交接")
        } catch (_: IllegalArgumentException) {
        }
        try {
            s.create("plan-1", 0, "TRANSIT", null, maxExpiresAtEpochMs = before - 1)
            fail("方案已过期不应创建交接")
        } catch (_: IllegalArgumentException) {
        }
        assertEquals(HandoffLookup.NotFound, s.peek("h1"))
    }

    @Test
    fun `新的驾步骑交接立即作废旧交接且旧 id 得到 Superseded`() = runBlocking {
        val s = store()
        val old = s.create("plan-1", 0, "DRIVING", "route-old")
        val fresh = s.create("plan-1", 0, "WALKING", "route-new")

        assertEquals(HandoffLookup.Superseded, s.peek(old.handoffId))
        assertEquals(HandoffLookup.Valid(fresh), s.peek(fresh.handoffId))
    }

    @Test
    fun `公交交接按 id 隔离，不互相作废`() = runBlocking {
        val s = store()
        val busA = s.create("plan-1", 0, "TRANSIT", null)
        val busB = s.create("plan-1", 1, "TRANSIT", null)
        val road = s.create("plan-1", 0, "DRIVING", "route-1")

        assertEquals(HandoffLookup.Valid(busA), s.peek(busA.handoffId))
        assertEquals(HandoffLookup.Valid(busB), s.peek(busB.handoffId))
        assertEquals(HandoffLookup.Valid(road), s.peek(road.handoffId))
    }

    @Test
    fun `未知或非法 id 为 NotFound`() = runBlocking {
        val s = store()
        assertEquals(HandoffLookup.NotFound, s.peek("missing"))
        assertEquals(HandoffLookup.NotFound, s.peek("   "))
        assertEquals(HandoffLookup.NotFound, s.peek("x".repeat(NavigationHandoffRepository.MAX_ID_LENGTH + 1)))
        assertEquals(HandoffLookup.NotFound, s.peek("ctrl\u0001id"))
    }

    @Test
    fun `claim 只允许一个流程占用且 release 后有效期内可重试`() = runBlocking {
        val s = store()
        val h = s.create("plan-1", 0, "DRIVING", "route-a")

        assertEquals(HandoffLookup.Valid(h), s.claim(h.handoffId))
        assertEquals("占用期间再次 claim 应视为已占用", HandoffLookup.Consumed, s.claim(h.handoffId))
        assertEquals("占用期间条目仍为有效（尚未消费）", HandoffLookup.Valid(h), s.peek(h.handoffId))
        assertTrue("release 应把占用释放回有效", s.release(h.handoffId))
        assertFalse("重复 release 不应成功", s.release(h.handoffId))
        assertEquals("释放后可重新取得占用", HandoffLookup.Valid(h), s.claim(h.handoffId))
        assertTrue(s.commit(h.handoffId))
        assertEquals(HandoffLookup.Consumed, s.peek(h.handoffId))
        assertEquals(HandoffLookup.Consumed, s.claim(h.handoffId))
        assertFalse(s.release(h.handoffId))
        assertFalse("重复 commit 不应改写状态", s.commit(h.handoffId))
    }

    @Test
    fun `占用中的旧交接释放后被新交接替换，release 与 commit 不能复活它`() = runBlocking {
        val s = store()
        val old = s.create("plan-1", 0, "DRIVING", "route-old")
        assertEquals(HandoffLookup.Valid(old), s.claim(old.handoffId))

        try {
            s.create("plan-1", 0, "WALKING", "route-new")
            fail("占用中的旧交接不应被替换")
        } catch (_: HandoffInUseException) {
        }
        assertTrue("释放后旧交接才可被替换", s.release(old.handoffId))
        val fresh = s.create("plan-1", 0, "WALKING", "route-new")

        assertFalse("被替换后 release 不能恢复旧交接", s.release(old.handoffId))
        assertFalse("被替换后 commit 不能覆盖 Superseded 墓碑", s.commit(old.handoffId))
        assertEquals(HandoffLookup.Superseded, s.peek(old.handoffId))
        assertEquals(HandoffLookup.Valid(fresh), s.peek(fresh.handoffId))
        assertEquals(HandoffLookup.Valid(fresh), s.claim(fresh.handoffId))
    }

    @Test
    fun `invalidate 对已占用交接仍生效并写墓碑`() = runBlocking {
        val s = store()
        val h = s.create("plan-1", 0, "DRIVING", "route-a")
        assertEquals(HandoffLookup.Valid(h), s.claim(h.handoffId))

        assertTrue(s.invalidate(h.handoffId))
        assertEquals(HandoffLookup.Consumed, s.peek(h.handoffId))
        assertFalse(s.release(h.handoffId))
        assertEquals(HandoffLookup.Consumed, s.claim(h.handoffId))
    }

    @Test
    fun `invalidate 后旧 id 为 Consumed`() = runBlocking {
        val s = store()
        val h = s.create("plan-1", 0, "DRIVING", "route-a")

        assertTrue(s.invalidate(h.handoffId))
        assertEquals(HandoffLookup.Consumed, s.peek(h.handoffId))
        assertTrue(!s.invalidate(h.handoffId))
    }

    @Test
    fun `超过墓碑保留时长后旧 id 首次查询即 NotFound`() = runBlocking {
        val s = store()
        val consumed = s.create("plan-1", 0, "DRIVING", "route-a")
        assertEquals(HandoffLookup.Valid(consumed), s.claim(consumed.handoffId))
        assertTrue(s.commit(consumed.handoffId))
        val superseded = s.create("plan-1", 0, "DRIVING", "route-b")
        s.create("plan-1", 0, "WALKING", "route-c")

        // 未超 TTL：仍能给出明确失败态
        assertEquals(HandoffLookup.Consumed, s.peek(consumed.handoffId))
        assertEquals(HandoffLookup.Superseded, s.peek(superseded.handoffId))

        now += NavigationHandoffStore.TOMBSTONE_TTL_MS + 1
        // 首次查询就按未知处理，不依赖先触发一次修剪
        assertEquals(HandoffLookup.NotFound, s.peek(consumed.handoffId))
        assertEquals(HandoffLookup.NotFound, s.peek(superseded.handoffId))
    }

    @Test
    fun `invalidate 对已过期交接返回 false 且不改写状态`() = runBlocking {
        val s = store()
        val h = s.create("plan-1", 0, "DRIVING", "route-a")
        now += NavigationHandoffRepository.TTL_MS

        assertFalse(s.invalidate(h.handoffId))
        assertEquals("过期交接仍应按 Expired 判定而不是变成 Consumed", HandoffLookup.Expired, s.peek(h.handoffId))
    }

    @Test
    fun `invalidate 对旧进程交接返回 false 且不写墓碑`() = runBlocking {
        val first = store(nonce = "proc-1")
        val h = first.create("plan-1", 0, "DRIVING", "route-a")

        val second = store(nonce = "proc-2")
        assertFalse(second.invalidate(h.handoffId))
        assertEquals("旧进程交接不能因 invalidate 被改写成 Consumed", HandoffLookup.Expired, second.peek(h.handoffId))
    }

    @Test
    fun `并发创建两个驾步骑交接只有一个有效`() = runBlocking {
        val s = store()
        val first = async { s.create("plan-1", 0, "DRIVING", "route-a") }
        val second = async { s.create("plan-1", 0, "BIKING", "route-b") }
        val a = first.await()
        val b = second.await()

        val lookups = listOf(s.peek(a.handoffId), s.peek(b.handoffId))
        assertEquals(1, lookups.count { it is HandoffLookup.Valid })
        assertEquals(1, lookups.count { it == HandoffLookup.Superseded })
    }

    @Test
    fun `clear 与在途创建互斥且清空后旧交接不可用`() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var nextId = 0
        val store = NavigationHandoffStore(
            dir = dir,
            clock = { now },
            idFactory = { "h${++nextId}" },
            nonceFactory = { "proc-1" },
            onCorrupt = {},
            fileWriter = object : HandoffFileWriter {
                override fun write(target: File, text: String) {
                    kotlinx.coroutines.runBlocking {
                        entered.complete(Unit)
                        release.await()
                    }
                    AtomicHandoffFileWriter.write(target, text)
                }
            },
        )

        val createJob = launch(Dispatchers.IO) { store.create("plan-1", 0, "TRANSIT", null) }
        entered.await()

        val cleared = CompletableDeferred<Unit>()
        val clearJob = launch(Dispatchers.IO) {
            store.clear()
            cleared.complete(Unit)
        }
        assertFalse("写事务持有互斥时 clear 不得插队", cleared.isCompleted)

        release.complete(Unit)
        createJob.join()
        clearJob.join()

        assertFalse(File(dir, NavigationHandoffStore.FILE_NAME).exists())
        assertFalse(File(dir, "${NavigationHandoffStore.FILE_NAME}.tmp").exists())
        assertEquals(HandoffLookup.NotFound, store.peek("h1"))
        // 清空后仍可正常创建与读取。
        val fresh = store.create("plan-1", 0, "DRIVING", "route-new")
        assertEquals(HandoffLookup.Valid(fresh), store.peek(fresh.handoffId))
    }

    @Test
    fun `进程重启后旧交接为 Expired 而不是可启动`() = runBlocking {
        val first = store(nonce = "proc-1")
        val h = first.create("plan-1", 0, "DRIVING", "route-a")

        val second = store(nonce = "proc-2")
        assertEquals(HandoffLookup.Expired, second.peek(h.handoffId))
        assertEquals(HandoffLookup.NotFound, second.peek(h.handoffId))
    }

    @Test
    fun `文件损坏时丢弃重建，不抛错`() = runBlocking {
        dir.mkdirs()
        File(dir, NavigationHandoffStore.FILE_NAME).writeText("not-json")

        val s = store()
        val h = s.create("plan-1", 0, "DRIVING", "route-a")
        assertEquals(HandoffLookup.Valid(h), s.peek(h.handoffId))
    }

    @Test
    fun `驾步骑交接必须携带引擎路线 id，公交不得携带`() = runBlocking {
        val s = store()
        try {
            s.create("plan-1", 0, "DRIVING", null)
            fail("应拒绝缺少引擎路线 id 的驾/步/骑交接")
        } catch (_: IllegalArgumentException) {
        }
        try {
            s.create("plan-1", 0, "TRANSIT", "route-x")
            fail("应拒绝携带引擎路线 id 的公交交接")
        } catch (_: IllegalArgumentException) {
        }

        val bus = s.create("plan-1", 0, "TRANSIT", null)
        assertNull(bus.engineRouteId)
        assertNotNull(s.peek(bus.handoffId))
    }

    @Test
    fun `占用中的驾步骑交接不会被新创建替换且释放后新创建可替换旧交接`() = runBlocking {
        val s = store()
        val old = s.create("plan-1", 0, "DRIVING", "route-old")
        assertEquals(HandoffLookup.Valid(old), s.claim(old.handoffId))

        try {
            s.create("plan-1", 0, "WALKING", "route-new")
            fail("占用中的旧交接不应被替换")
        } catch (expected: HandoffInUseException) {
            // expected
        }
        assertEquals("失败的新建不得改动旧交接", HandoffLookup.Valid(old), s.peek(old.handoffId))
        assertTrue("旧流程的占用应保持有效", s.release(old.handoffId))

        val fresh = s.create("plan-1", 0, "WALKING", "route-new")
        assertEquals(HandoffLookup.Superseded, s.peek(old.handoffId))
        assertEquals(HandoffLookup.Valid(fresh), s.peek(fresh.handoffId))
    }

    @Test
    fun `公交容量淘汰跳过占用中的旧交接`() = runBlocking {
        val s = store(
            ids = ArrayDeque((1..12).map { "b$it" }),
        )
        val entries = (1..NavigationHandoffRepository.MAX_VALID).map {
            s.create("plan-1", it % 2, "TRANSIT", null)
        }
        val oldest = entries.first()
        assertEquals(HandoffLookup.Valid(oldest), s.claim(oldest.handoffId))

        val extra = s.create("plan-1", 0, "TRANSIT", null)

        assertEquals("占用中的公交交接不能被容量淘汰", HandoffLookup.Valid(oldest), s.peek(oldest.handoffId))
        assertEquals("应淘汰未被占用的次旧条目", HandoffLookup.Superseded, s.peek(entries[1].handoffId))
        assertEquals(HandoffLookup.Valid(extra), s.peek(extra.handoffId))
        assertTrue("旧公交占用仍由原流程持有", s.release(oldest.handoffId))
    }

    @Test
    fun `全部容量均被占用时拒绝创建新交接且保留全部旧交接`() = runBlocking {
        val s = store(ids = ArrayDeque((1..12).map { "c$it" }))
        val entries = (1..NavigationHandoffRepository.MAX_VALID).map {
            s.create("plan-1", 0, "TRANSIT", null)
        }
        entries.forEach { assertEquals(HandoffLookup.Valid(it), s.claim(it.handoffId)) }

        try {
            s.create("plan-1", 0, "TRANSIT", null)
            fail("容量目标都被占用时应拒绝创建")
        } catch (expected: HandoffInUseException) {
            // expected
        }
        entries.forEach { assertEquals(HandoffLookup.Valid(it), s.peek(it.handoffId)) }
    }

    @Test
    fun `主文件损坏但备份有效时读取恢复备份交接`() = runBlocking {
        val s = store()
        val h = s.create("plan-1", 0, "TRANSIT", null)
        val main = File(dir, NavigationHandoffStore.FILE_NAME)
        val backup = File(dir, "${NavigationHandoffStore.FILE_NAME}.bak")
        backup.writeText(main.readText(Charsets.UTF_8), Charsets.UTF_8)
        main.writeText("not-json", Charsets.UTF_8)

        assertEquals("主文件损坏时应从可解析备份恢复交接", HandoffLookup.Valid(h), s.peek(h.handoffId))
        assertTrue("恢复后主文件应可读", main.isFile)
        assertFalse("恢复成功后备份应清理", backup.exists())
    }

    @Test
    fun `主文件缺失但备份有效时读取与创建先恢复备份`() = runBlocking {
        val s = store()
        val old = s.create("plan-1", 0, "TRANSIT", null)
        val main = File(dir, NavigationHandoffStore.FILE_NAME)
        val backup = File(dir, "${NavigationHandoffStore.FILE_NAME}.bak")
        backup.writeText(main.readText(Charsets.UTF_8), Charsets.UTF_8)
        assertTrue(main.delete())

        assertEquals(HandoffLookup.Valid(old), s.peek(old.handoffId))
        assertTrue(main.isFile)
        assertFalse(backup.exists())

        // 再次制造主文件缺失但备份有效，直接调用 create：旧交接必须随新条目一起保留。
        backup.writeText(main.readText(Charsets.UTF_8), Charsets.UTF_8)
        assertTrue(main.delete())
        val fresh = s.create("plan-1", 1, "TRANSIT", null)
        assertEquals(HandoffLookup.Valid(old), s.peek(old.handoffId))
        assertEquals(HandoffLookup.Valid(fresh), s.peek(fresh.handoffId))
        assertFalse(backup.exists())
    }

    @Test
    fun `备份恢复失败时读取仍可读出且写入中止并保留备份`() = runBlocking {
        val s = store()
        val old = s.create("plan-1", 0, "TRANSIT", null)
        val main = File(dir, NavigationHandoffStore.FILE_NAME)
        val backup = File(dir, "${NavigationHandoffStore.FILE_NAME}.bak")
        backup.writeText(main.readText(Charsets.UTF_8), Charsets.UTF_8)
        assertTrue(main.delete())
        val blockingDir = main
        assertTrue(blockingDir.mkdir())
        val child = File(blockingDir, "keep")
        child.writeText("x", Charsets.UTF_8)

        assertEquals("恢复失败不应把备份数据当成空状态", HandoffLookup.Valid(old), s.peek(old.handoffId))
        try {
            s.create("plan-1", 1, "TRANSIT", null)
            fail("备份无法恢复时不应覆盖写入")
        } catch (expected: IOException) {
            // expected
        }
        assertTrue("恢复失败必须保留备份副本", backup.isFile && backup.length() > 0)
    }

    @Test
    fun `主文件与备份都损坏时清理备份并重建`() = runBlocking {
        val s = store()
        val old = s.create("plan-1", 0, "TRANSIT", null)
        val main = File(dir, NavigationHandoffStore.FILE_NAME)
        val backup = File(dir, "${NavigationHandoffStore.FILE_NAME}.bak")
        main.writeText("bad-main", Charsets.UTF_8)
        backup.writeText("bad-backup", Charsets.UTF_8)

        val fresh = s.create("plan-1", 0, "TRANSIT", null)
        assertEquals(HandoffLookup.Valid(fresh), s.peek(fresh.handoffId))
        assertEquals(HandoffLookup.NotFound, s.peek(old.handoffId))
        assertFalse(backup.exists())
    }

    @Test
    fun `clear 同时清理主文件与备份`() = runBlocking {
        val s = store()
        val h = s.create("plan-1", 0, "DRIVING", "route-a")
        val main = File(dir, NavigationHandoffStore.FILE_NAME)
        val backup = File(dir, "${NavigationHandoffStore.FILE_NAME}.bak")
        backup.writeText(main.readText(Charsets.UTF_8), Charsets.UTF_8)

        s.clear()

        assertFalse(main.exists())
        assertFalse(backup.exists())
        assertEquals(HandoffLookup.NotFound, s.peek(h.handoffId))
    }

    @Test
    fun `invalidate 写盘失败撤销占用后交接仍有效可重试`() = runBlocking {
        var failWrites = false
        val s = NavigationHandoffStore(
            dir = dir,
            clock = { now },
            idFactory = ArrayDeque((1..4).map { "h$it" }).let { ids -> { ids.removeFirst() } },
            nonceFactory = { "proc-1" },
            onCorrupt = {},
            fileWriter = object : HandoffFileWriter {
                override fun write(target: File, text: String) {
                    if (failWrites) throw IOException("disk full")
                    AtomicHandoffFileWriter.write(target, text)
                }
            },
        )
        val h = s.create("plan-1", 0, "DRIVING", "route-a")
        assertEquals(HandoffLookup.Valid(h), s.claim(h.handoffId))

        failWrites = true
        try {
            s.invalidate(h.handoffId)
            fail("写盘失败应抛出")
        } catch (expected: IOException) {
            // expected
        }
        failWrites = false

        assertEquals("作废失败后交接仍有效", HandoffLookup.Valid(h), s.peek(h.handoffId))
        assertFalse("作废失败的占用应已撤销", s.release(h.handoffId))
        assertEquals("撤销占用后应能重新 claim 重试", HandoffLookup.Valid(h), s.claim(h.handoffId))
        assertTrue(s.invalidate(h.handoffId))
        assertEquals(HandoffLookup.Consumed, s.peek(h.handoffId))
    }

    @Test
    fun `commit 写盘失败释放占用避免阻塞新创建且同一交接不可再次启动`() = runBlocking {
        var failWrites = false
        val ids = ArrayDeque(listOf("h1", "h2"))
        val s = NavigationHandoffStore(
            dir = dir,
            clock = { now },
            idFactory = { ids.removeFirst() },
            nonceFactory = { "proc-1" },
            onCorrupt = {},
            fileWriter = object : HandoffFileWriter {
                override fun write(target: File, text: String) {
                    if (failWrites) throw IOException("disk full")
                    AtomicHandoffFileWriter.write(target, text)
                }
            },
        )
        val h = s.create("plan-1", 0, "DRIVING", "route-a")
        assertEquals(HandoffLookup.Valid(h), s.claim(h.handoffId))

        failWrites = true
        try {
            s.commit(h.handoffId)
            fail("提交写盘失败应抛出")
        } catch (expected: IOException) {
            // expected
        }
        assertEquals("启动成功但提交落盘失败的交接仍按已使用拒绝再次占用", HandoffLookup.Consumed, s.claim(h.handoffId))
        assertFalse("写盘失败后占用已释放，不再由旧流程持有", s.release(h.handoffId))

        failWrites = false
        val fresh = s.create("plan-1", 0, "WALKING", "route-b")
        assertEquals("旧交接的占用不得阻塞新交接创建", HandoffLookup.Valid(fresh), s.peek(fresh.handoffId))
        assertEquals("旧交接应补写已使用墓碑而不是复活", HandoffLookup.Consumed, s.peek(h.handoffId))
    }

    @Test
    fun `主文件有效时清理残留备份且陈旧备份不会复活旧交接`() = runBlocking {
        val s = store(ids = ArrayDeque(listOf("h1", "h2", "h3")))
        val old = s.create("plan-1", 0, "DRIVING", "route-old")
        val main = File(dir, NavigationHandoffStore.FILE_NAME)
        val backup = File(dir, "${NavigationHandoffStore.FILE_NAME}.bak")
        val oldSnapshot = main.readText(Charsets.UTF_8)

        val fresh = s.create("plan-1", 0, "WALKING", "route-new")
        // 主文件有效时读取会主动清理残留备份。
        backup.writeText(oldSnapshot, Charsets.UTF_8)
        assertEquals(HandoffLookup.Valid(fresh), s.peek(fresh.handoffId))
        assertFalse("主文件有效时残留备份应被清理", backup.exists())

        // 模拟清理失败后残留的陈旧备份：主文件损坏时不能把旧交接复活。
        backup.writeText(oldSnapshot, Charsets.UTF_8)
        main.writeText("not-json", Charsets.UTF_8)
        assertEquals(HandoffLookup.NotFound, s.peek(old.handoffId))
        assertEquals(HandoffLookup.NotFound, s.peek(fresh.handoffId))
        assertFalse("陈旧备份不得被用于恢复", backup.exists())

        val next = s.create("plan-1", 0, "DRIVING", "route-next")
        assertTrue("恢复后的新请求码仍应单调前进", next.requestCode > fresh.requestCode)
        assertEquals(HandoffLookup.NotFound, s.peek(old.handoffId))
    }

    @Test
    fun `requestCode 回绕改用随机起点并避开保留条目与墓碑且重读不回退`() = runBlocking {
        dir.mkdirs()
        val main = File(dir, NavigationHandoffStore.FILE_NAME)
        main.writeText(
            """
            {
              "version": 1,
              "nextRequestCode": 2147483647,
              "entries": [
                {
                  "handoffId": "old-entry",
                  "requestCode": 42,
                  "routePlanId": "plan-1",
                  "schemeIndex": 0,
                  "mode": "TRANSIT",
                  "engineRouteId": null,
                  "createdAtEpochMs": $now,
                  "expiresAtEpochMs": ${now + NavigationHandoffRepository.TTL_MS},
                  "processNonce": "proc-1"
                }
              ],
              "tombstones": [
                {
                  "handoffId": "old-tomb",
                  "requestCode": 77,
                  "reason": "SUPERSEDED",
                  "atEpochMs": $now,
                  "processNonce": "proc-1"
                }
              ],
              "generation": 1
            }
            """.trimIndent(),
            Charsets.UTF_8,
        )
        // 随机起点依次撞上墓碑码 77、保留条目码 42，第三次才可用。
        val draws = ArrayDeque(listOf(77, 42, 123456789))
        val ids = ArrayDeque(listOf("h1", "h2"))
        val s = NavigationHandoffStore(
            dir = dir,
            clock = { now },
            idFactory = { ids.removeFirst() },
            nonceFactory = { "proc-1" },
            onCorrupt = {},
            freshCodeFactory = { draws.removeFirstOrNull() ?: 123456789 },
        )

        val wrapped = s.create("plan-1", 0, "TRANSIT", null)
        assertEquals(Int.MAX_VALUE, wrapped.requestCode)
        assertEquals(HandoffLookup.Valid(wrapped), s.peek(wrapped.handoffId))

        val next = s.create("plan-1", 1, "TRANSIT", null)
        assertNotEquals(NavigationHandoffRepository.FIRST_REQUEST_CODE, next.requestCode)
        assertFalse(next.requestCode in setOf(42, 77, Int.MAX_VALUE))
        assertEquals("回绕后应避开保留码并采用重抽得到的起点", 123456789, next.requestCode)

        // 重新创建实例读取：回绕后的低起点不会被 codeFloor 夹回旧高位，也不回退到 1。
        val reopenedIds = ArrayDeque(listOf("h3", "h4"))
        val reopened = NavigationHandoffStore(
            dir = dir,
            clock = { now },
            idFactory = { reopenedIds.removeFirst() },
            nonceFactory = { "proc-1" },
            onCorrupt = {},
        )
        val third = reopened.create("plan-1", 2, "TRANSIT", null)
        assertEquals(123456790, third.requestCode)
        assertTrue(third.requestCode > next.requestCode)
        assertEquals(HandoffLookup.Valid(third), reopened.peek(third.handoffId))
        assertEquals(HandoffLookup.Valid(wrapped), reopened.peek(wrapped.handoffId))
    }
}
