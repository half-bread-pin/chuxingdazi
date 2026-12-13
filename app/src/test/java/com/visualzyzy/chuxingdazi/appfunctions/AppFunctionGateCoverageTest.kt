package com.visualzyzy.chuxingdazi.appfunctions

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 入口门覆盖的结构回归。
 *
 * 为什么读源码：`requireGates(this)` 的调用点不会进入编译产物（无注解、无反射元数据），
 * 新增一个 `@AppFunctionDeclaration` 却忘记加门时编译与现有行为测试都发现不了。
 * 这里在测试期直接统计入口源码的调用点数量，并逐 `translate` 块核对首句，把
 * 「36 个函数一个不落且门在最前」锁成可执行断言。
 */
class AppFunctionGateCoverageTest {

    private val serviceRelativePath =
        "app/src/main/java/com/visualzyzy/chuxingdazi/appfunctions/BaseChuxingAppFunctionService.kt"

    private fun readServiceSource(): String {
        val candidates = listOf(
            File(serviceRelativePath),
            File("../$serviceRelativePath"),
            File(System.getProperty("user.dir"), serviceRelativePath),
            File(System.getProperty("user.dir"), "../$serviceRelativePath"),
        )
        val file = candidates.firstOrNull { it.isFile }
            ?: error("找不到入口源码，候选：${candidates.joinToString { it.absolutePath }}")
        return file.readText(Charsets.UTF_8)
    }

    @Test
    fun `36 个对外函数全部使用合并门且不再单点调用隐私门`() {
        val text = readServiceSource()

        val declarations = Regex("@AppFunctionDeclaration").findAll(text).count()
        val gateCalls = Regex("""AppFunctionEntryGuards\.requireGates\(this\)""")
            .findAll(text)
            .count()
        val singlePrivacyCalls = Regex("""AppFunctionEntryGuards\.requirePrivacyAgreed\(""")
            .findAll(text)
            .count()

        assertEquals("对外函数数量必须仍是 36", 36, declarations)
        assertEquals("每个对外函数都必须调用 requireGates(this)", declarations, gateCalls)
        assertEquals("入口不得绕过合并门单独调用隐私门", 0, singlePrivacyCalls)

        val blocks = translateBlocks(text)
        assertEquals("每个对外函数都必须有一个 translate 块", declarations, blocks.size)
        blocks.forEachIndexed { index, block ->
            val firstStatement = stripLeadingComments(block)
                .lineSequence()
                .map { it.trim() }
                .firstOrNull { it.isNotEmpty() }
            assertEquals(
                "第 ${index + 1} 个 translate 块的首句必须是 requireGates(this)",
                "AppFunctionEntryGuards.requireGates(this)",
                firstStatement,
            )
        }
    }

    /** 按花括号配对切出每个 `AppFunctionErrorMapper.translate { ... }` 的块内容。 */
    private fun translateBlocks(text: String): List<String> {
        val marker = "AppFunctionErrorMapper.translate"
        val blocks = mutableListOf<String>()
        var searchFrom = 0
        while (true) {
            val markerIndex = text.indexOf(marker, searchFrom)
            if (markerIndex < 0) break
            val open = text.indexOf('{', markerIndex + marker.length)
            if (open < 0) error("translate 调用缺少代码块")
            var depth = 0
            var end = -1
            for (i in open until text.length) {
                when (text[i]) {
                    '{' -> depth++
                    '}' -> {
                        depth--
                        if (depth == 0) {
                            end = i
                            break
                        }
                    }
                }
            }
            if (end < 0) error("translate 代码块花括号不配对")
            blocks += text.substring(open + 1, end)
            searchFrom = end + 1
        }
        return blocks
    }

    private fun stripLeadingComments(block: String): String {
        var index = 0
        while (index < block.length) {
            when {
                block[index].isWhitespace() -> index++
                block.startsWith("//", index) -> {
                    val newline = block.indexOf('\n', index)
                    index = if (newline < 0) block.length else newline + 1
                }
                block.startsWith("/*", index) -> {
                    val close = block.indexOf("*/", index + 2)
                    index = if (close < 0) block.length else close + 2
                }
                else -> break
            }
        }
        return block.substring(index)
    }
}
