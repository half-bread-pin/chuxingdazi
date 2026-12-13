package com.visualzyzy.chuxingdazi.di

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.visualzyzy.chuxingdazi.data.appfunctions.common.ConfirmationBinding
import com.visualzyzy.chuxingdazi.data.appfunctions.common.ConfirmationResult
import com.visualzyzy.chuxingdazi.data.appfunctions.common.InstallIdentity
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 确认 token 文件必须落在 noBackupFilesDir，旧 filesDir 路径不再使用。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AppFunctionsModuleTest {

    private val binding = ConfirmationBinding("removePlaceFromTrip", "t1", "a".repeat(64))

    @Test
    fun `token 文件写入 noBackupFilesDir 且不再写 filesDir`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val identity = InstallIdentity.load(
            File(context.cacheDir, "install-${System.nanoTime()}.json"),
        )

        val legacy = File(context.filesDir, "appfunctions/confirmation_tokens.json")
        if (legacy.exists()) legacy.delete()
        assertFalse(legacy.exists())

        val store = AppFunctionsModule.provideConfirmationStore(context, identity)
        val token = store.issue(binding)

        val expected = File(
            context.noBackupFilesDir,
            "appfunctions/confirmation_tokens.json",
        )
        assertTrue("token 文件应位于 noBackupFilesDir", expected.isFile)
        assertFalse("不得再写 filesDir", legacy.exists())
        assertEquals(ConfirmationResult.CONSUMED, store.consume(token, binding))
    }

    @Test
    fun `安装身份读取失败时 provider 返回临时身份且不覆盖原路径`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val target = File(context.noBackupFilesDir, "appfunctions/install_identity.json")
        target.parentFile?.mkdirs()
        if (target.exists()) {
            if (target.isDirectory) target.deleteRecursively() else target.delete()
        }
        assertTrue(target.mkdirs())
        val marker = File(target, "keep.txt")
        marker.writeText("keep")

        val identity = AppFunctionsModule.provideInstallIdentity(context)
        val again = AppFunctionsModule.provideInstallIdentity(context)

        assertTrue(identity.installId.isNotBlank())
        assertEquals(identity.installId, again.installId)
        assertTrue("失败路径应保持为目录", target.isDirectory)
        assertEquals("原路径内容不得被覆盖", "keep", marker.readText())
        target.deleteRecursively()
    }
}
