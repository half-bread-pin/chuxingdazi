package com.visualzyzy.chuxingdazi.data.navi

/** 启动导航前的交接复核结论。 */
sealed interface HandoffLaunchDecision {

    /** 交接此刻仍有效；[handoff] 是本次读到的最新内容，应以它启动。 */
    data class Launch(val handoff: NavigationHandoff) : HandoffLaunchDecision

    /** 交接已不可用；[lookup] 给出具体失败态，由跳板转成提示并结束。 */
    data class Reject(val lookup: HandoffLookup) : HandoffLaunchDecision
}

/**
 * 跳板「校验 → 启动」的复核与占用点。
 *
 * 跳板进入时 peek 过一次，但权限授权可能耗时；授权期间新交接会把旧交接置为
 * `SUPERSEDED`，或旧交接直接过期、被消费、被清空。因此授权回调成功之后必须调用
 * [NavigationHandoffRepository.claim] 原子完成「重新校验当前有效交接 → 占用」：
 * 校验 handoffId、TTL、processNonce 与单一有效规则都在存储的同一互斥内完成，返回
 * `Valid` 时该条目已被唯一占用（持久化条目保留，尚未写已使用墓碑）。被新交接替换的旧交接
 * 不会取得 `Valid`，并发占用只有一方成功；只有返回 `Valid` 才允许启动导航，且启动的是
 * 本次读到的交接而不是内存里的旧对象。启动成功后由调用方 [NavigationHandoffRepository.commit]
 * 写入已使用墓碑；启动失败、取消或页面销毁时 [NavigationHandoffRepository.release] 释放占用，
 * 被替换/作废的旧交接即使释放也不会恢复有效。
 */
object HandoffLaunchGuard {

    suspend fun revalidate(
        repository: NavigationHandoffRepository,
        handoffId: String,
    ): HandoffLaunchDecision = when (val lookup = repository.claim(handoffId)) {
        is HandoffLookup.Valid -> HandoffLaunchDecision.Launch(lookup.handoff)
        else -> HandoffLaunchDecision.Reject(lookup)
    }
}
