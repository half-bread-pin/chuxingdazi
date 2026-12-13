package com.visualzyzy.chuxingdazi.appfunctions

import java.io.File

/**
 * 定位 KSP 生成的功能资产 XML。
 *
 * debug/release 任一生成任务都可能留下产物：收集全部存在的非空候选，只有一份时直接使用；
 * 多份并存时取 `lastModified()` 最新的一份，避免读取陈旧变体；若最新 mtime 并列但字节不一致则失败。
 */
internal object GeneratedAppFunctionAsset {

    private val relativeCandidates = listOf(
        "build/generated/ksp/debug/resources/assets/chuxing_app_function_service.xml",
        "app/build/generated/ksp/debug/resources/assets/chuxing_app_function_service.xml",
        "build/generated/ksp/release/resources/assets/chuxing_app_function_service.xml",
        "app/build/generated/ksp/release/resources/assets/chuxing_app_function_service.xml",
    )

    fun file(): File {
        val candidates = relativeCandidates.map(::File)
        val existing = candidates.filter { it.isFile && it.length() > 0L }
        check(existing.isNotEmpty()) {
            "找不到 KSP 生成的功能资产，候选：${candidates.joinToString { it.absolutePath }}"
        }
        if (existing.size == 1) {
            return existing.single()
        }
        val latestModified = existing.maxOf { it.lastModified() }
        val latest = existing.filter { it.lastModified() == latestModified }
        val reference = latest.first()
        val referenceBytes = reference.readBytes()
        latest.drop(1).forEach { candidate ->
            check(candidate.readBytes().contentEquals(referenceBytes)) {
                "多个最新 KSP 生成的功能资产内容不一致，拒绝挑选陈旧产物：${latest.joinToString { it.absolutePath }}"
            }
        }
        return reference
    }
}
