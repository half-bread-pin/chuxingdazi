package com.visualzyzy.chuxingdazi.data.navi

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 候播队列：ready 判定与入队/出队同锁，覆盖历史竞态
 * 「speak 先读到未就绪 → init 成功倒空队列 → 才入队」的确定性复现与修复。
 */
class TtsPendingQueueTest {

    @Test
    fun `未就绪时入队返回false并由onReady取走`() {
        val queue = TtsPendingQueue()
        assertFalse(queue.offer("准备出发"))
        assertEquals(listOf("准备出发"), queue.onReady())
    }

    @Test
    fun `就绪后直接播报不再入队`() {
        val queue = TtsPendingQueue()
        queue.onReady()
        assertTrue(queue.offer("前方左转"))
        assertTrue(queue.onReady().isEmpty())
    }

    @Test
    fun `容量溢出丢最旧`() {
        val queue = TtsPendingQueue(capacity = 2)
        queue.offer("一")
        queue.offer("二")
        queue.offer("三")
        assertEquals(listOf("二", "三"), queue.onReady())
    }

    @Test
    fun `到达收口只保留最后一条到达类播报`() {
        val queue = TtsPendingQueue()
        queue.offer("准备出发")
        queue.offer("即将到达目的地")
        queue.offer("前方右转")
        queue.offer("已到达目的地附近")
        queue.clearKeepArrival()
        assertEquals(listOf("已到达目的地附近"), queue.onReady())
    }

    @Test
    fun `全部清空`() {
        val queue = TtsPendingQueue()
        queue.offer("一")
        queue.offer("二")
        queue.clearAll()
        assertTrue(queue.onReady().isEmpty())
    }
}
