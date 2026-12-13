package com.visualzyzy.chuxingdazi.data.navi

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 导航交接文件替换：目标覆盖失败时先备份再替换，失败还原不丢旧内容。 */
class HandoffFileWriterTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `直接替换失败时备份后替换成功并清理备份`() {
        val dir = tmp.newFolder()
        val target = File(dir, "navigation_handoffs.json")
        target.writeText("旧交接状态", Charsets.UTF_8)
        val tmpFile = File(dir, "navigation_handoffs.json.tmp")
        tmpFile.writeText("新交接状态", Charsets.UTF_8)
        val backup = File(dir, "navigation_handoffs.json.bak")

        val replaced = AtomicHandoffFileWriter.replace(tmpFile, target) { from, to ->
            if (from == tmpFile && to == target && target.exists()) {
                false
            } else {
                from.renameTo(to)
            }
        }

        assertTrue(replaced)
        assertEquals("新交接状态", target.readText(Charsets.UTF_8))
        assertFalse(tmpFile.exists())
        assertFalse(backup.exists())
    }

    @Test
    fun `二次替换失败时还原旧文件且清理备份`() {
        val dir = tmp.newFolder()
        val target = File(dir, "navigation_handoffs.json")
        target.writeText("旧交接状态", Charsets.UTF_8)
        val tmpFile = File(dir, "navigation_handoffs.json.tmp")
        tmpFile.writeText("新交接状态", Charsets.UTF_8)
        val backup = File(dir, "navigation_handoffs.json.bak")

        val replaced = AtomicHandoffFileWriter.replace(
            tmp = tmpFile,
            target = target,
            restoreByCopy = { _, _ -> false },
        ) { from, to ->
            if (from == tmpFile && to == target) {
                false
            } else {
                from.renameTo(to)
            }
        }

        assertFalse(replaced)
        assertTrue("替换失败后旧目标文件仍应完整存在", target.isFile)
        assertEquals("旧交接状态", target.readText(Charsets.UTF_8))
        assertFalse(backup.exists())
    }

    @Test
    fun `还原也失败时保留备份旧内容而不是丢成空文件`() {
        val dir = tmp.newFolder()
        val target = File(dir, "navigation_handoffs.json")
        target.writeText("旧交接状态", Charsets.UTF_8)
        val tmpFile = File(dir, "navigation_handoffs.json.tmp")
        tmpFile.writeText("新交接状态", Charsets.UTF_8)
        val backup = File(dir, "navigation_handoffs.json.bak")

        val replaced = AtomicHandoffFileWriter.replace(
            tmp = tmpFile,
            target = target,
            restoreByCopy = { _, _ -> false },
        ) { from, to ->
            when {
                from == tmpFile && to == target -> false
                from == backup && to == target -> false
                else -> from.renameTo(to)
            }
        }

        assertFalse(replaced)
        assertFalse(target.exists())
        assertTrue("还原失败必须保留备份现场", backup.isFile)
        assertEquals("旧交接状态", backup.readText(Charsets.UTF_8))
    }
}
