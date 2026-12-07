package com.visualzyzy.chuxingdazi.data.navi

/**
 * 引擎未就绪时的候播队列：ready 判定与入队/出队在同一把锁内，
 * 保证一句话要么当场播，要么入队且之后必被 onReady 取出。
 */
internal class TtsPendingQueue(private val capacity: Int = 4) {

    private val lock = Any()
    private val pending = ArrayDeque<String>()
    private var ready = false

    /** true = 引擎已就绪、应立即播报；false = 已入队等待 onReady 补播。 */
    fun offer(text: String): Boolean = synchronized(lock) {
        if (ready) {
            true
        } else {
            if (pending.size >= capacity) pending.removeFirst()
            pending.addLast(text)
            false
        }
    }

    /** 引擎就绪：置 ready 并取走当前积压（调用方按序播报）。 */
    fun onReady(): List<String> = synchronized(lock) {
        ready = true
        pending.toList().also { pending.clear() }
    }

    /** 到达收口：只保留最后一条含「到达/目的地」的积压。 */
    fun clearKeepArrival() {
        synchronized(lock) {
            val keep = pending.lastOrNull { it.contains("到达") || it.contains("目的地") }
            pending.clear()
            keep?.let { pending.addLast(it) }
        }
    }

    fun clearAll() {
        synchronized(lock) { pending.clear() }
    }
}
