package com.visualzyzy.chuxingdazi.data.db.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * AppFunctions 请求账本（DB v11 新增内部表，不进入用户备份）。
 *
 * 语义：
 * - `(function_name, request_id)` 唯一：同一函数内一个 requestId 只能成功写入一次；
 * - `params_digest` 是规范化参数的 SHA-256。重复请求时先比摘要：相同则回放
 *   [resultJson]，不同则按参数冲突拒绝，绝不拿旧结果冒充新请求；
 * - `result_json` 是内部信封（含写入安装的 id 与 HMAC 校验），不是业务返回的直接 JSON；
 *   只允许经 `RequestLedger.execute` 的 `decodeResult` 读取，其它代码不得直接解析；
 * - 记录与业务写入处于同一 Room 事务，业务失败时账本行一并回滚；
 * - 无法验证的信封（异安装/旧格式/被篡改）会让该 requestId 被拒绝复用，不会被删除后重跑。
 *
 * 表只保留已完成的结果；清理按 [createdAt] 删除超过保留窗口的行。
 */
@Entity(
    tableName = "app_function_request_ledger",
    indices = [
        Index(
            value = ["function_name", "request_id"],
            name = "idx_appfn_ledger_function_request",
            unique = true,
        ),
    ],
)
data class AppFunctionRequestLedgerEntity(
    @PrimaryKey
    val id: String,
    @ColumnInfo(name = "function_name")
    val functionName: String,
    @ColumnInfo(name = "request_id")
    val requestId: String,
    @ColumnInfo(name = "params_digest")
    val paramsDigest: String,
    @ColumnInfo(name = "result_json")
    val resultJson: String,
    @ColumnInfo(name = "created_at")
    val createdAt: Long,
)
