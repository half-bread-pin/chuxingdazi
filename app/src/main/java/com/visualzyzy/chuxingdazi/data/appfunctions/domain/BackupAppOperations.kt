package com.visualzyzy.chuxingdazi.data.appfunctions.domain

import com.visualzyzy.chuxingdazi.data.appfunctions.common.AppFunctionFailure
import com.visualzyzy.chuxingdazi.data.appfunctions.model.ExportBackupResult
import com.visualzyzy.chuxingdazi.data.backup.BackupManager
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 备份域的应用服务：把既有 [BackupManager.export] 的产物收敛成只含路径与数量的结果。
 *
 * 约束：
 * - 只读业务数据，不写库、不查腾讯 Key、不查定位/存储运行时权限；
 * - 不返回文件正文、不返回可读取正文的授权（`shareUri` 被丢弃），本版不开放导入；
 * - 导出写盘失败是真正的失败，不把空文件或异常压成成功；
 * - [BackupManager.export] 仅在读取数据库快照（含导出时间戳取值）时持有与「清空数据」
 *   共用的写闸门，并在同一数据库事务内读取全部导出表，避免看到清空或并发写入中的半快照；
 *   JSON 编码与写文件在锁外进行。本函数不是账本写入，不会重复进入 `RequestLedger` 的锁。
 * - 组装 JSON 与写文件在 IO 调度器上执行：函数入口运行在主线程，`export` 里的
 *   MediaStore 插入与整文件写入是同步调用，留在主线程会在数据量大时卡住界面。
 */
class BackupAppOperations @Inject constructor(
    private val backupManager: BackupManager,
) {

    /** 导出明文 JSON 到系统 Download 目录，返回展示路径、文件名、点位数与导出时刻。 */
    suspend fun exportBackup(): ExportBackupResult {
        val result = try {
            withContext(Dispatchers.IO) { backupManager.export() }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Exception) {
            throw AppFunctionFailure.internal(
                "导出备份失败：${error.message ?: "无法写入下载目录"}",
                error,
            )
        }
        return ExportBackupResult(
            path = result.path,
            fileName = result.path.substringAfterLast('/').substringAfterLast('\\'),
            placeCount = result.count,
            exportedAt = result.exportedAt,
        )
    }
}
