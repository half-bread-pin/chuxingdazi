package com.visualzyzy.chuxingdazi.data.db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.visualzyzy.chuxingdazi.data.db.entity.AppFunctionRequestLedgerEntity

/**
 * 请求账本 DAO。所有写操作都应发生在调用方（RequestLedger）持有的
 * `db.withTransaction` 内，DAO 自身不再开事务。
 */
@Dao
interface AppFunctionRequestLedgerDao {

    @Query(
        "SELECT * FROM app_function_request_ledger " +
            "WHERE function_name = :functionName AND request_id = :requestId LIMIT 1",
    )
    suspend fun find(functionName: String, requestId: String): AppFunctionRequestLedgerEntity?

    @Query("SELECT COUNT(*) FROM app_function_request_ledger")
    suspend fun count(): Int

    /** ABORT：重复 `(function_name, request_id)` 交给调用方按重放/冲突处理。 */
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(entry: AppFunctionRequestLedgerEntity)

    /** 占位行写入后，把 block 的结果更新进同一行（返回受影响行数）。 */
    @Query(
        "UPDATE app_function_request_ledger SET result_json = :resultJson " +
            "WHERE function_name = :functionName AND request_id = :requestId",
    )
    suspend fun updateResult(functionName: String, requestId: String, resultJson: String): Int

    /** 清理已完成的过期结果（`created_at` 严格早于截止时刻）。 */
    @Query("DELETE FROM app_function_request_ledger WHERE created_at < :cutoff")
    suspend fun deleteOlderThan(cutoff: Long): Int

    /** S13 清空数据。 */
    @Query("DELETE FROM app_function_request_ledger")
    suspend fun deleteAll()
}
