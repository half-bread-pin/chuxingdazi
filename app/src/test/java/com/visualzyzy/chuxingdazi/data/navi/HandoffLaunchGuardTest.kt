package com.visualzyzy.chuxingdazi.data.navi

import java.io.File
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 跳板启动前复核：授权期间交接被替换、过期或被清空时，必须拒绝启动而不是复用旧交接。
 * 纯 JVM，直接驱动真实 [NavigationHandoffStore]。
 */
class HandoffLaunchGuardTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var dir: File
    private var now = 1_000_000L
    private var nextId = 0

    @Before
    fun setUp() {
        dir = File(tmp.newFolder(), "appfunctions")
    }

    private fun store(nonce: String = "proc-1"): NavigationHandoffStore = NavigationHandoffStore(
        dir = dir,
        clock = { now },
        idFactory = { "h${++nextId}" },
        nonceFactory = { nonce },
        onCorrupt = {},
    )

    @Test
    fun `交接仍有效时复核原子占用且释放后可重试、提交后消费`() = runBlocking {
        val repository = store()
        val handoff = repository.create("plan-1", 0, "TRANSIT", null)

        val decision = HandoffLaunchGuard.revalidate(repository, handoff.handoffId)

        assertTrue(decision is HandoffLaunchDecision.Launch)
        assertEquals(handoff, (decision as HandoffLaunchDecision.Launch).handoff)
        assertEquals("占用期间交接仍在有效期内但尚未消费", HandoffLookup.Valid(handoff), repository.peek(handoff.handoffId))
        assertEquals(
            "同一交接不能被二次占用启动",
            HandoffLaunchDecision.Reject(HandoffLookup.Consumed),
            HandoffLaunchGuard.revalidate(repository, handoff.handoffId),
        )
        assertTrue("启动失败/取消时应能释放占用", repository.release(handoff.handoffId))
        assertTrue(
            "释放后有效期内应可重新取得启动权",
            HandoffLaunchGuard.revalidate(repository, handoff.handoffId) is HandoffLaunchDecision.Launch,
        )
        assertTrue("启动成功后提交消费", repository.commit(handoff.handoffId))
        assertEquals("提交后写入已使用墓碑", HandoffLookup.Consumed, repository.peek(handoff.handoffId))
        assertEquals(
            "已消费交接不能再次取得启动权",
            HandoffLaunchDecision.Reject(HandoffLookup.Consumed),
            HandoffLaunchGuard.revalidate(repository, handoff.handoffId),
        )
    }

    @Test
    fun `占用中的旧交接释放后被新交接替换后释放不能复活旧交接`() = runBlocking {
        val repository = store()
        val old = repository.create("plan-1", 0, "DRIVING", "route-old")
        assertTrue(HandoffLaunchGuard.revalidate(repository, old.handoffId) is HandoffLaunchDecision.Launch)

        try {
            repository.create("plan-2", 0, "WALKING", "route-new")
            throw AssertionError("占用中的旧交接不应被替换")
        } catch (_: HandoffInUseException) {
        }
        assertTrue("释放旧交接后新交接才能创建", repository.release(old.handoffId))
        val fresh = repository.create("plan-2", 0, "WALKING", "route-new")

        assertEquals("新交接不能让旧交接恢复有效", false, repository.release(old.handoffId))
        assertEquals(false, repository.commit(old.handoffId))
        assertEquals(HandoffLookup.Superseded, repository.peek(old.handoffId))
        assertEquals(
            "旧流程不能在未来启动被替换条目",
            HandoffLaunchDecision.Reject(HandoffLookup.Superseded),
            HandoffLaunchGuard.revalidate(repository, old.handoffId),
        )
        assertEquals(HandoffLookup.Valid(fresh), repository.peek(fresh.handoffId))
        assertTrue(HandoffLaunchGuard.revalidate(repository, fresh.handoffId) is HandoffLaunchDecision.Launch)
    }

    @Test
    fun `并发复核同一交接只有一个流程取得启动权`() = runBlocking {
        val repository = store()
        val handoff = repository.create("plan-1", 0, "DRIVING", "route-a")

        val first = async { HandoffLaunchGuard.revalidate(repository, handoff.handoffId) }
        val second = async { HandoffLaunchGuard.revalidate(repository, handoff.handoffId) }
        val decisions = listOf(first.await(), second.await())

        assertEquals(1, decisions.count { it is HandoffLaunchDecision.Launch })
        assertEquals(1, decisions.count { it == HandoffLaunchDecision.Reject(HandoffLookup.Consumed) })
    }

    @Test
    fun `授权期间被新交接替换则拒绝启动旧交接`() = runBlocking {
        val repository = store()
        val old = repository.create("plan-1", 0, "DRIVING", "route-old")
        // 模拟用户在授权框停留期间，另一个 prepareNavigation 生成了新的驾/步/骑交接。
        val fresh = repository.create("plan-2", 0, "WALKING", "route-new")

        val decision = HandoffLaunchGuard.revalidate(repository, old.handoffId)

        assertEquals(HandoffLaunchDecision.Reject(HandoffLookup.Superseded), decision)
        assertEquals(HandoffLookup.Valid(fresh), repository.peek(fresh.handoffId))
    }

    @Test
    fun `授权期间过期则拒绝启动`() = runBlocking {
        val repository = store()
        val handoff = repository.create("plan-1", 0, "DRIVING", "route-a")
        now += NavigationHandoffRepository.TTL_MS

        val decision = HandoffLaunchGuard.revalidate(repository, handoff.handoffId)

        assertEquals(HandoffLaunchDecision.Reject(HandoffLookup.Expired), decision)
    }

    @Test
    fun `清空数据后旧交接复核为不存在`() = runBlocking {
        val repository = store()
        val handoff = repository.create("plan-1", 0, "DRIVING", "route-a")
        repository.clear()

        val decision = HandoffLaunchGuard.revalidate(repository, handoff.handoffId)

        assertEquals(HandoffLaunchDecision.Reject(HandoffLookup.NotFound), decision)
    }
}
