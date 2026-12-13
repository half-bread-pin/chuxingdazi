package com.visualzyzy.chuxingdazi.ui.navi

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

/**
 * 跳板重入守卫：处理中的实例收到第二个请求时不覆盖当前请求，只提示一次后丢弃。
 *
 * 三个用例都从真实的 `onCreate` / `onNewIntent` 入口走完整分发链，不直接调用私有方法，
 * 分别命中三种互斥状态：等待系统授权框（`pendingPermissionResult` 非空）、请求已受理且协程
 * 仍在处理（`handlingIntent` 已置位）、实例已进入结束态（`isFinishing`）。守卫一旦回归
 * （置位挪到 `when` 之后、去掉等待者判断、把结束态并进处理中分支），对应断言即失败。
 *
 * 主调度器换成不自动推进的测试调度器：`lifecycleScope.launch` 里的交接校验停在「已受理、
 * 未完成」，这正是真实场景中 IO 校验尚未返回的窗口。
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AppFunctionHandoffReentryTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Before
    fun pauseMainDispatcher() {
        Dispatchers.setMain(StandardTestDispatcher())
    }

    @After
    fun restoreMainDispatcher() {
        Dispatchers.resetMain()
    }

    private fun intent(action: String, handoffId: String? = null): Intent =
        Intent(context, AppFunctionHandoffActivity::class.java)
            .setAction(action)
            .also { if (handoffId != null) it.putExtra(AppFunctionHandoffActivity.EXTRA_HANDOFF_ID, handoffId) }

    @Test
    fun `等待授权期间收到第二个请求只提示不重入`() {
        // 缺精确定位且未问过 → ACTION_PERMISSION 会挂起等系统授权框，实例保持存活。
        val controller = Robolectric.buildActivity(
            AppFunctionHandoffActivity::class.java,
            intent(AppFunctionHandoffActivity.ACTION_PERMISSION),
        ).setup()

        assertFalse("授权等待期间不应结束实例", controller.get().isFinishing)
        assertNotNull(
            "首个请求必须已发起系统授权",
            shadowOf(controller.get()).lastRequestedPermission,
        )
        assertEquals("首个请求不应产生提示", 0, ShadowToast.shownToastCount())

        controller.newIntent(intent(AppFunctionHandoffActivity.ACTION_HANDOFF, "another"))

        assertEquals(1, ShadowToast.shownToastCount())
        assertEquals("正在处理上一个导航请求", ShadowToast.getTextOfLatestToast())
    }

    @Test
    fun `请求处理中收到第二个请求只提示不重入`() {
        // 交接校验的协程停在测试调度器上（模拟 IO 尚未返回）：此时只有 handlingIntent
        // 成立（既不等待授权，也没有结束），专门覆盖这条守卫。
        val controller = Robolectric.buildActivity(
            AppFunctionHandoffActivity::class.java,
            intent(AppFunctionHandoffActivity.ACTION_HANDOFF, "in-progress"),
        ).setup()

        assertFalse("协程尚未完成时实例不应结束", controller.get().isFinishing)
        assertEquals("首个请求不应产生提示", 0, ShadowToast.shownToastCount())

        controller.newIntent(intent(AppFunctionHandoffActivity.ACTION_PERMISSION))

        assertEquals(1, ShadowToast.shownToastCount())
        assertEquals("正在处理上一个导航请求", ShadowToast.getTextOfLatestToast())
    }

    @Test
    fun `onNewIntent 过忙被拒后仍保留原 Intent`() {
        val original = intent(AppFunctionHandoffActivity.ACTION_HANDOFF, "original-request")
        val controller = Robolectric.buildActivity(
            AppFunctionHandoffActivity::class.java,
            original,
        ).setup()

        controller.newIntent(intent(AppFunctionHandoffActivity.ACTION_HANDOFF, "dropped-request"))

        assertEquals("正在处理上一个导航请求", ShadowToast.getTextOfLatestToast())
        val activity = controller.get()
        assertEquals(
            "被拒的 Intent 不能替换当前 Intent",
            "original-request",
            activity.intent.getStringExtra(AppFunctionHandoffActivity.EXTRA_HANDOFF_ID),
        )
        assertEquals(AppFunctionHandoffActivity.ACTION_HANDOFF, activity.intent.action)
    }

    @Test
    fun `重建时不重复分发处理中的请求`() {
        val controller = Robolectric.buildActivity(
            AppFunctionHandoffActivity::class.java,
            intent(AppFunctionHandoffActivity.ACTION_HANDOFF, "processing-request"),
        ).setup()
        assertFalse("协程尚未执行时实例不应结束", controller.get().isFinishing)
        assertEquals(0, ShadowToast.shownToastCount())

        val saved = Bundle()
        controller.saveInstanceState(saved)
        controller.pause().stop().destroy()

        val restored = Robolectric.buildActivity(
            AppFunctionHandoffActivity::class.java,
            intent(AppFunctionHandoffActivity.ACTION_HANDOFF, "processing-request"),
        ).setup(saved)

        assertTrue("处理中的请求重建后应直接结束，不重复分发", restored.get().isFinishing)
        assertEquals("重建不应产生重复分发提示", 0, ShadowToast.shownToastCount())
    }

    @Test
    fun `实例已结束态收到第二个请求不再提示处理中`() {
        // 空 handoffId 同步走失败态并 finish：守卫应命中 isFinishing 分支，而不是把它
        // 报成「正在处理上一个导航请求」。
        val controller = Robolectric.buildActivity(
            AppFunctionHandoffActivity::class.java,
            intent(AppFunctionHandoffActivity.ACTION_HANDOFF, ""),
        ).setup()

        assertEquals("导航请求无效，请重新发起", ShadowToast.getTextOfLatestToast())
        assertEquals(1, ShadowToast.shownToastCount())

        controller.newIntent(intent(AppFunctionHandoffActivity.ACTION_PERMISSION))

        assertEquals("结束态不应再产出「处理中」提示", 1, ShadowToast.shownToastCount())
        assertEquals("导航请求无效，请重新发起", ShadowToast.getTextOfLatestToast())
    }
}
