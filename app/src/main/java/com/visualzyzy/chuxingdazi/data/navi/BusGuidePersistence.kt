package com.visualzyzy.chuxingdazi.data.navi

/**
 * 写盘守卫（纯函数）：开关已关（到达/退出清理后）、已到达、无段或段号越界、
 * Activity 正在收尾 → 不写，避免把删掉的文件重建出来或写出 load 读不回来的快照。
 */
internal fun shouldPersistBusGuide(
    active: Boolean,
    arrived: Boolean,
    stepCount: Int,
    index: Int,
    isFinishing: Boolean,
): Boolean = active && !arrived && !isFinishing && stepCount > 0 && index in 0 until stepCount

/**
 * 快照持久化控制器：所有写入与清理共用一把锁——
 * 清理先置开关为 false 再删文件，迟到的写入（onPause / 状态采集）不会再建出文件；
 * 串行写入保证「后写的覆盖先写的」。耗时 IO 由调用方放到 IO 线程执行。
 */
internal class BusGuidePersistence(private val store: BusGuidePendingStore) {
    private val lock = Any()
    private var active = true

    fun persist(
        base: PendingBusGuide,
        state: BusUiState,
        session: BusSessionState,
        isFinishing: Boolean,
    ): Boolean = synchronized(lock) {
        if (!shouldPersistBusGuide(active, state.arrived, state.steps.size, state.currentIndex, isFinishing)) {
            return false
        }
        val cursor = session.waypointCursor.coerceIn(0, base.waypoints.size)
        store.save(
            // 只存剩余途经点：恢复后 waypoints 从 0 计，已走过的不会再算回去
            pending = base.copy(
                scheme = base.scheme.copy(steps = state.steps),
                waypoints = base.waypoints.drop(cursor),
            ),
            index = state.currentIndex,
            degradedLegContinues = session.degradedLegContinues,
            overshotWindowEndEpochMs = session.overshotWindowEndEpochMs,
        )
    }

    /** 停止写盘并删除快照（到达 / 主动退出 / 收尾兜底共用）。 */
    fun clear() = synchronized(lock) {
        active = false
        store.clear()
    }
}
