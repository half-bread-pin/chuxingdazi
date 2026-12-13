package com.visualzyzy.chuxingdazi.data.appfunctions

import com.visualzyzy.chuxingdazi.data.appfunctions.common.InstallIdentity
import java.io.File
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 安装身份读取：损坏内容重新生成，已存在文件读取失败时传播错误且不覆盖原文件。 */
class InstallIdentityTest {

    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun `损坏内容重新生成且后续读取稳定`() {
        val file = File(folder.root, "install_identity.json")
        file.writeText("{not-valid-json")
        assertTrue(file.isFile)

        val first = InstallIdentity.load(file)
        val second = InstallIdentity.load(file)

        assertEquals(first.installId, second.installId)
        assertTrue(file.readText().contains("\"version\":1"))
    }

    @Test
    fun `读取已有文件失败时传播错误且不覆盖原文件`() {
        val directory = File(folder.root, "identity-as-directory")
        assertTrue(directory.mkdirs())
        val marker = File(directory, "keep.txt")
        marker.writeText("keep")
        assertTrue(marker.isFile)

        val result = runCatching { InstallIdentity.load(directory) }

        assertTrue("目录路径读取应抛 IOException", result.exceptionOrNull() is IOException)
        assertTrue("目录本身应保持原样", directory.isDirectory)
        assertEquals("keep", marker.readText())
    }

    @Test
    fun `有效身份文件不会被轮换`() {
        val file = File(folder.root, "install_identity.json")
        val first = InstallIdentity.load(file)
        val second = InstallIdentity.load(file)

        assertEquals(first.installId, second.installId)
        assertNotEquals("", first.installId)
    }

    @Test
    fun `loadOrEphemeral 正常路径读取已有身份且不回调错误`() {
        val file = File(folder.root, "install_identity.json")
        val created = InstallIdentity.load(file)
        var failed = false

        val loaded = InstallIdentity.loadOrEphemeral(file) { failed = true }

        assertEquals(created.installId, loaded.installId)
        assertFalse(failed)
    }

    @Test
    fun `loadOrEphemeral 读取失败时返回同一临时身份且不写盘不覆盖原路径`() {
        val directory = File(folder.root, "identity-as-directory")
        assertTrue(directory.mkdirs())
        val marker = File(directory, "keep.txt")
        marker.writeText("keep")
        assertTrue(marker.isFile)
        val errors = mutableListOf<IOException>()

        val first = InstallIdentity.loadOrEphemeral(directory) { errors += it }
        val second = InstallIdentity.loadOrEphemeral(directory) { errors += it }

        assertEquals("两次失败都应回调错误", 2, errors.size)
        assertEquals("同一文件路径重复失败应复用同一临时身份", first.installId, second.installId)
        assertTrue("临时身份应可正常生成 MAC", first.macOf(listOf("x")).isNotBlank())
        assertTrue(first.verify(first.macOf(listOf("x")), listOf("x")))
        assertTrue("原路径应保持为目录", directory.isDirectory)
        assertEquals("目录内原有文件应保持原样", "keep", marker.readText())
        assertEquals("不得在失败路径下写入身份文件", listOf("keep.txt"), directory.list()?.toList())
    }
}
