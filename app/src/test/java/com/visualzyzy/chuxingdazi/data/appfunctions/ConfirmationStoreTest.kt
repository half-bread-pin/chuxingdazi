package com.visualzyzy.chuxingdazi.data.appfunctions

import com.visualzyzy.chuxingdazi.data.appfunctions.common.ConfirmationBinding
import com.visualzyzy.chuxingdazi.data.appfunctions.common.ConfirmationResult
import com.visualzyzy.chuxingdazi.data.appfunctions.common.ConfirmationStore
import com.visualzyzy.chuxingdazi.data.appfunctions.common.InstallIdentity
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 确认 token：2 分钟过期、一次性、绑定参数/目标/版本、进程死亡/换机后失效、签名防篡改、清空。 */
class ConfirmationStoreTest {

    @get:Rule
    val folder = TemporaryFolder()

    private var now = 1_700_000_000_000L

    private fun file(): File = File(folder.root, "appfunctions/confirmation_tokens.json")

    private fun identity(name: String = "install.json"): InstallIdentity =
        InstallIdentity.load(File(folder.root, name))

    private fun store(identity: InstallIdentity = identity()): ConfirmationStore =
        ConfirmationStore(file(), identity, { now })

    private fun binding(
        function: String = "removePlaceFromTrip",
        target: String = "t1",
        digest: String = "a".repeat(64),
        versions: Map<String, Long> = mapOf("trip" to 10L),
    ) = ConfirmationBinding(function, target, digest, versions)

    @Test
    fun `签发后可一次性消费`() = runBlocking {
        val store = store()
        val token = store.issue(binding())
        assertTrue(file().isFile)
        assertEquals(64, token.length)
        assertEquals(1, store.activeCount())

        assertEquals(ConfirmationResult.CONSUMED, store.consume(token, binding()))
        assertEquals(0, store.activeCount())
        assertEquals(ConfirmationResult.NOT_FOUND, store.consume(token, binding()))
    }

    @Test
    fun `签发与核销的文件读写不占用调用方线程`() = runBlocking {
        val caller = Thread.currentThread()
        val threads = java.util.concurrent.CopyOnWriteArrayList<Thread>()
        val store = ConfirmationStore(file(), identity(), {
            now.also { threads += Thread.currentThread() }
        })
        val token = store.issue(binding())

        assertEquals(ConfirmationResult.CONSUMED, store.consume(token, binding()))

        assertEquals(2, threads.size)
        assertTrue("文件读写应切到 IO 线程", threads.none { it === caller })
    }

    @Test
    fun `超过 2 分钟过期`() = runBlocking {
        val store = store()
        val token = store.issue(binding())
        now += 2 * 60 * 1000L

        assertEquals(ConfirmationResult.EXPIRED, store.consume(token, binding()))
        assertEquals(0, store.activeCount())
    }

    @Test
    fun `未到 2 分钟仍有效`() = runBlocking {
        val store = store()
        val token = store.issue(binding())
        now += 2 * 60 * 1000L - 1

        assertEquals(ConfirmationResult.CONSUMED, store.consume(token, binding()))
    }

    @Test
    fun `参数被篡改则拒绝且不消耗原 token`() = runBlocking {
        val store = store()
        val token = store.issue(binding(digest = "a".repeat(64)))

        assertEquals(
            ConfirmationResult.MISMATCH,
            store.consume(token, binding(digest = "b".repeat(64))),
        )
        assertEquals(1, store.activeCount())
        assertEquals(ConfirmationResult.CONSUMED, store.consume(token, binding(digest = "a".repeat(64))))
    }

    @Test
    fun `函数名 目标 id 版本任一变化都拒绝`() = runBlocking {
        val store = store()
        val token = store.issue(binding())

        assertEquals(ConfirmationResult.MISMATCH, store.consume(token, binding(function = "cancelScheduleSegment")))
        assertEquals(ConfirmationResult.MISMATCH, store.consume(token, binding(target = "t2")))
        assertEquals(ConfirmationResult.MISMATCH, store.consume(token, binding(versions = mapOf("trip" to 11L))))
        assertEquals(1, store.activeCount())
        assertEquals(ConfirmationResult.CONSUMED, store.consume(token, binding()))
    }

    @Test
    fun `进程死亡后旧 token 失效`() = runBlocking {
        val first = store()
        val token = first.issue(binding())
        assertEquals(1, first.activeCount())

        val second = store()
        assertEquals(0, second.activeCount())
        assertEquals(ConfirmationResult.NOT_FOUND, second.consume(token, binding()))
    }

    @Test
    fun `不同预览签发不同 token`() = runBlocking {
        val store = store()
        val a = store.issue(binding(target = "t1"))
        val b = store.issue(binding(target = "t2"))
        assertNotEquals(a, b)
        assertEquals(2, store.activeCount())
        assertEquals(ConfirmationResult.CONSUMED, store.consume(b, binding(target = "t2")))
        assertEquals(ConfirmationResult.CONSUMED, store.consume(a, binding(target = "t1")))
    }

    @Test
    fun `清空删除文件与全部 token`() = runBlocking {
        val store = store()
        store.issue(binding())
        assertTrue(file().isFile)

        store.clear()

        assertFalse(file().exists())
        assertEquals(0, store.activeCount())
    }

    @Test
    fun `损坏文件按无 token 处理`() = runBlocking {
        file().parentFile!!.mkdirs()
        file().writeText("{not json")
        val store = store()
        assertEquals(0, store.activeCount())
        val token = store.issue(binding())
        assertEquals(ConfirmationResult.CONSUMED, store.consume(token, binding()))
    }

    @Test
    fun `换机恢复的 token 属于其它安装时被拒绝`() = runBlocking {
        val installA = identity("install-a.json")
        val installB = identity("install-b.json")
        assertNotEquals(installA.installId, installB.installId)

        val first = ConfirmationStore(file(), installA, { now })
        val token = first.issue(binding())

        // 模拟数据库/文件被恢复到新安装：同一 token 文件，不同安装身份。
        val restored = ConfirmationStore(file(), installB, { now })
        assertEquals(0, restored.activeCount())
        assertEquals(ConfirmationResult.NOT_FOUND, restored.consume(token, binding()))

        // 原安装的 token 未被删除，仍可一次消费。
        assertEquals(1, first.activeCount())
        assertEquals(ConfirmationResult.CONSUMED, first.consume(token, binding()))
    }

    @Test
    fun `本地改写 token 文件后签名校验失败`() = runBlocking {
        val store = store()
        val token = store.issue(binding(target = "t1"))
        assertEquals(1, store.activeCount())

        // 只改绑定字段，不重算签名：必须按「无 token」处理。
        val tampered = file().readText().replace("\"targetId\":\"t1\"", "\"targetId\":\"t9\"")
        assertNotEquals(file().readText(), tampered)
        file().writeText(tampered)

        assertEquals(0, store.activeCount())
        assertEquals(ConfirmationResult.NOT_FOUND, store.consume(token, binding(target = "t9")))
        assertEquals(ConfirmationResult.NOT_FOUND, store.consume(token, binding(target = "t1")))
    }
}
