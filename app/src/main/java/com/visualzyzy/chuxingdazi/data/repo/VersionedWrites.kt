package com.visualzyzy.chuxingdazi.data.repo

/**
 * 版本前置条件不匹配：调用方带来的 `expectedUpdatedAt` 与当前行不一致。
 *
 * 领域层只负责“拒绝并带上当前版本”，不决定返回形态；AppFunctions 函数层把它转成
 * `status=CONFLICT` 的结果信封，UI 层把它转成用户可见的“已被其他操作修改”提示。
 */
class VersionConflictException(
    val expectedUpdatedAt: Long,
    val actualUpdatedAt: Long,
) : Exception("数据已被其他操作修改（期望版本 $expectedUpdatedAt，当前版本 $actualUpdatedAt）")

/**
 * 版本守卫写入的公共规则。
 *
 * - 期望版本必须是正数；`0` 与负数不接受，也**不**表示“跳过检查”；
 * - 新版本单调推进：`max(now, old + 1)`，避免同一毫秒内两次写入得到相同版本（ABA）。
 */
internal object Versioning {

    fun requireExpected(value: Long) {
        require(value > 0) { "expectedUpdatedAt 必须是正数；0 与负数不表示跳过版本检查" }
    }

    fun next(now: Long, previous: Long): Long = maxOf(now, previous + 1)
}
