package com.visualzyzy.chuxingdazi.data.navi

import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test

/**
 * NavigatorZygote 阶段记录：已成功的 init/start 在失败重试时不再重复执行，
 * 未成功的阶段仍可重试；首次 init 的 Key 绑定后用于后续注入。
 */
class NaviZygoteStageTest {

    @Test
    fun `init 与 start 已成功时重试不再重复调用且沿用首次 Key`() {
        val stage = NaviZygoteStage()
        var initCalls = 0
        var startCalls = 0
        val initKeys = mutableListOf<String>()

        val firstKey = stage.ensureStarted(
            key = "key-a",
            init = { key ->
                initCalls++
                initKeys += key
            },
            start = { startCalls++ },
        )
        assertEquals("key-a", firstKey)
        assertEquals(1, initCalls)
        assertEquals(1, startCalls)
        assertEquals(listOf("key-a"), initKeys)

        // 模拟后续 navicore 加载/注入失败后的重试：zygote 阶段已完成，只应沿用首次 Key。
        val retryKey = stage.ensureStarted(
            key = "key-b",
            init = { key ->
                initCalls++
                initKeys += key
            },
            start = { startCalls++ },
        )
        assertEquals("key-a", retryKey)
        assertEquals(1, initCalls)
        assertEquals(1, startCalls)
    }

    @Test
    fun `start 失败后重试只补做 start 不重复 init`() {
        val stage = NaviZygoteStage()
        var initCalls = 0
        var startCalls = 0

        try {
            stage.ensureStarted(
                key = "key-a",
                init = { initCalls++ },
                start = {
                    startCalls++
                    throw IllegalStateException("start failed")
                },
            )
            fail("start 异常应向外抛出")
        } catch (ignored: IllegalStateException) {
            // 预期
        }
        assertEquals(1, initCalls)
        assertEquals(1, startCalls)

        val key = stage.ensureStarted(
            key = "key-b",
            init = { initCalls++ },
            start = { startCalls++ },
        )
        assertEquals(1, initCalls)
        assertEquals(2, startCalls)
        assertEquals("key-a", key)
    }

    @Test
    fun `init 失败后重试重新执行 init 与 start 并使用新 Key`() {
        val stage = NaviZygoteStage()
        var initCalls = 0
        var startCalls = 0
        val initKeys = mutableListOf<String>()

        try {
            stage.ensureStarted(
                key = "key-a",
                init = { key ->
                    initCalls++
                    initKeys += key
                    throw IllegalStateException("init failed")
                },
                start = { startCalls++ },
            )
            fail("init 异常应向外抛出")
        } catch (ignored: IllegalStateException) {
            // 预期
        }
        assertEquals(1, initCalls)
        assertEquals(0, startCalls)

        val key = stage.ensureStarted(
            key = "key-b",
            init = { key ->
                initCalls++
                initKeys += key
            },
            start = { startCalls++ },
        )
        assertEquals(2, initCalls)
        assertEquals(1, startCalls)
        assertEquals(listOf("key-a", "key-b"), initKeys)
        assertEquals("key-b", key)
    }
}
