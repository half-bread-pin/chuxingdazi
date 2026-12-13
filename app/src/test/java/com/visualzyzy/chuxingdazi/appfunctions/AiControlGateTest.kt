package com.visualzyzy.chuxingdazi.appfunctions

import android.content.Context
import androidx.appfunctions.AppFunctionDeniedException
import androidx.appfunctions.AppFunctionDisabledException
import androidx.test.core.app.ApplicationProvider
import com.visualzyzy.chuxingdazi.data.appfunctions.common.AiControlGate
import com.visualzyzy.chuxingdazi.data.prefs.Prefs
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 「启用 AI 控制」门（P9）：
 * 1) 默认关闭，开启后判定通过；
 * 2) 关闭时入口返回官方 Disabled（1002）并带固定提示；
 * 3) 门顺序固定：隐私在前，隐私未同意时即使 AI 控制关闭也返回 Denied。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AiControlGateTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    // 下一个用例会先启动 Application 再执行 @Before，不能把隐私同意状态留给它初始化腾讯 SDK。
    @Before
    @After
    fun resetGatePreferences() = runBlocking {
        Prefs.setPrivacyAgreed(context, false)
        Prefs.setAiControlEnabled(context, false)
    }

    @Test
    fun `AI 控制默认关闭`() = runBlocking {
        assertFalse(AiControlGate.isEnabled(context))
    }

    @Test
    fun `开启后判定通过`() = runBlocking {
        Prefs.setAiControlEnabled(context, true)
        assertTrue(AiControlGate.isEnabled(context))
    }

    /** 设置页开关写入后，DataStore flow 立即读到新值（S13「启用 AI 控制」）。 */
    @Test
    fun `设置项写入后 flow 读到新值`() = runBlocking {
        Prefs.setAiControlEnabled(context, true)
        assertTrue(Prefs.aiControlEnabled(context).first())

        Prefs.setAiControlEnabled(context, false)
        assertFalse(Prefs.aiControlEnabled(context).first())
    }

    @Test
    fun `关闭时入口返回官方 Disabled 且提示到设置开启`() = runBlocking {
        Prefs.setPrivacyAgreed(context, true)

        val failure = runCatching { AppFunctionEntryGuards.requireAiControlEnabled(context) }
            .exceptionOrNull()

        assertTrue("关闭 AI 控制必须抛官方 Disabled", failure is AppFunctionDisabledException)
        assertEquals(AppFunctionEntryGuards.AI_CONTROL_DISABLED_MESSAGE, failure?.message)
        assertTrue(failure?.message.orEmpty().contains("设置"))
        assertTrue(failure?.message.orEmpty().contains("AI 控制"))
    }

    @Test
    fun `隐私未同意时优先返回隐私 Denied`() = runBlocking {
        Prefs.setPrivacyAgreed(context, false)
        Prefs.setAiControlEnabled(context, false)

        val failure = runCatching { AppFunctionEntryGuards.requireGates(context) }
            .exceptionOrNull()

        assertTrue("隐私门必须先于 AI 控制门", failure is AppFunctionDeniedException)
        assertFalse(failure is AppFunctionDisabledException)
    }

    @Test
    fun `隐私已同意且 AI 控制关闭时合并门返回 Disabled`() = runBlocking {
        Prefs.setPrivacyAgreed(context, true)
        Prefs.setAiControlEnabled(context, false)

        val failure = runCatching { AppFunctionEntryGuards.requireGates(context) }
            .exceptionOrNull()

        assertTrue(failure is AppFunctionDisabledException)
    }

    @Test
    fun `隐私已同意且 AI 控制开启时合并门放行`() = runBlocking {
        Prefs.setPrivacyAgreed(context, true)
        Prefs.setAiControlEnabled(context, true)

        AppFunctionEntryGuards.requireGates(context)
    }
}
