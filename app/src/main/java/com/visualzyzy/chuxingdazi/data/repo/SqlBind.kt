package com.visualzyzy.chuxingdazi.data.repo

/**
 * SQLite 单参数绑定变量上限约 999，分批留余量（占位符与参数一一对应、形式固定为 `?`）。
 */
internal const val SQLITE_BIND_CHUNK = 400

/** 生成 `IN (?,?,...)` 用的逗号分隔占位符，数量与绑定参数必须一致。 */
internal fun sqlPlaceholders(count: Int): String = List(count) { "?" }.joinToString(",")
