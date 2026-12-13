package com.visualzyzy.chuxingdazi.data.appfunctions.model

import androidx.appfunctions.AppFunctionInstruction
import androidx.appfunctions.AppFunctionSerializable

/**
 * 备份导出时返回的元信息，字段与导出文件名、展示路径及导出报告对应。
 * 文件正文由备份运营层写出，本类型只承载接口回传。
 */
@AppFunctionInstruction("备份导出结果。")
@AppFunctionSerializable(isDescribedByKDoc = false)
data class ExportBackupResult(
    @property:AppFunctionInstruction("展示路径，非文件正文")
    val path: String,
    @property:AppFunctionInstruction("文件名，不含目录")
    val fileName: String,
    @property:AppFunctionInstruction("导出的点位数")
    val placeCount: Int,
    @property:AppFunctionInstruction("导出时刻，Unix 毫秒")
    val exportedAt: Long,
)
