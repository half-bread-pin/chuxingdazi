package com.visualzyzy.chuxingdazi.data.prefs

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.test.core.app.ApplicationProvider
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** AI 控制开关存放在设备本地 noBackupFilesDir；旧 settings 里的历史值只清理、绝不作为新授权。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PrefsAiControlTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val legacyKey = booleanPreferencesKey("ai_control_enabled")

    @Before
    fun setUp() {
        runBlocking {
            context.dataStore.edit { it.remove(legacyKey) }
        }
    }

    @Test
    fun `写入后新文件在 noBackupFilesDir 且旧 store 不含该键`() = runBlocking {
        Prefs.setAiControlEnabled(context, true)
        assertTrue(Prefs.aiControlEnabled(context).first())

        val newStoreFile = File(context.noBackupFilesDir, "ai_control.preferences_pb")
        assertTrue("AI 控制状态应落在 noBackupFilesDir", newStoreFile.isFile)
        assertNull("旧 settings DataStore 不应保留 ai_control_enabled", context.dataStore.data.first()[legacyKey])
        assertFalse(
            context.dataStore.data.first().asMap().keys.any { it.name == "ai_control_enabled" },
        )
    }

    @Test
    fun `旧 settings 中的开启状态首次读取不会生效且旧键被清理`() = runBlocking {
        context.dataStore.edit { it[legacyKey] = true }

        assertFalse("旧备份里的开启状态不得自动成为授权", Prefs.aiControlEnabled(context).first())
        assertNull("旧键应被清理", context.dataStore.data.first()[legacyKey])
        assertFalse("再次读取仍保持关闭", Prefs.aiControlEnabled(context).first())
    }

    @Test
    fun `旧 settings 中的开启状态在首次写入时被丢弃`() = runBlocking {
        context.dataStore.edit { it[legacyKey] = true }

        Prefs.setAiControlEnabled(context, false)

        assertFalse(Prefs.aiControlEnabled(context).first())
        assertNull(context.dataStore.data.first()[legacyKey])

        // 清理后用户主动开启仍正常工作。
        Prefs.setAiControlEnabled(context, true)
        assertTrue(Prefs.aiControlEnabled(context).first())
    }

    @Test
    fun `并发读取与写关闭不会被旧开启值覆盖且无死锁`() = runBlocking {
        context.dataStore.edit { it[legacyKey] = true }

        withTimeout(10_000) {
            val readers = (1..4).map {
                async(Dispatchers.IO) { Prefs.aiControlEnabled(context).first() }
            }
            val writers = (1..4).map {
                async(Dispatchers.IO) { Prefs.setAiControlEnabled(context, false) }
            }
            Prefs.setAiControlEnabled(context, false)
            readers.awaitAll()
            writers.awaitAll()
        }

        assertFalse("最终值必须为关闭", Prefs.aiControlEnabled(context).first())
        assertNull("旧键必须被清理", context.dataStore.data.first()[legacyKey])
    }
}
