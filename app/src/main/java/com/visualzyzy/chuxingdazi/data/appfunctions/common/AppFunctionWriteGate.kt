package com.visualzyzy.chuxingdazi.data.appfunctions.common

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * AppFunctions 写入与「清空数据」共用的进程内串行闸门。
 *
 * 机制：
 * - [RequestLedger.execute] 在整段「读账本 → 业务写 → 写账本」期间持有本锁；
 * - `BackupManager.clearAll` 在同一把锁内清 token、交接与数据库；
 * - 导航准备（`prepareNavigation`）在同一把锁内「复核路线方案仍在 → 建交接」；
 * - 因此清空进行时不会插入新的账本行/业务行/导航交接，在途写要么整体先于清空完成
 *   （随后被清掉），要么在清空完成后才开始（属于清空后的新写；导航准备会发现方案已被清掉而失败）。
 *
 * 单进程内有效；跨进程（如独立进程）需要数据库级约束兜底。
 */
internal object AppFunctionWriteGate {

    private val mutex = Mutex()

    suspend fun <T> withWriteAccess(block: suspend () -> T): T = mutex.withLock { block() }
}
