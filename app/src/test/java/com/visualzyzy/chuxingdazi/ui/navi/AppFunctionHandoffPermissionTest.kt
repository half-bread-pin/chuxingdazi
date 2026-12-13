package com.visualzyzy.chuxingdazi.ui.navi

import android.Manifest
import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import com.visualzyzy.chuxingdazi.data.navi.HandoffLookup
import com.visualzyzy.chuxingdazi.data.navi.NavigationHandoff
import com.visualzyzy.chuxingdazi.data.navi.NavigationHandoffRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowPackageManager
import org.robolectric.shadows.ShadowToast

/**
 * 跳板页的「授权被拒」收尾：系统已不再弹授权框时必须给出开启权限的入口。
 *
 * 用例都从真实的 `onCreate` 走到系统授权请求，再把「被拒」结果送回授权回调；区别只在
 * `shouldShowRequestPermissionRationale` 的取值——申请之前它恒为「没问过」，只有结果回来
 * 之后才分得清「系统不再弹框」与「还会弹框」。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AppFunctionHandoffPermissionTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun intent(action: String): Intent =
        Intent(context, AppFunctionHandoffActivity::class.java).setAction(action)

    private fun setRationale(value: Boolean) {
        Shadow.extract<ShadowPackageManager>(context.packageManager)
            .setShouldShowRequestPermissionRationale(Manifest.permission.ACCESS_FINE_LOCATION, value)
    }

    /**
     * 把系统授权结果送回页面：系统授权框关闭后，框架把权限名与结果装进 Intent 交给页面登记的
     * 回调（`RequestMultiplePermissions` 契约解析的就是这两个 extra），这里按同样的形状投递。
     */
    private fun deliverPermissionResult(activity: AppFunctionHandoffActivity, granted: Boolean) {
        val request = shadowOf(activity).lastRequestedPermission
        val result = permissionResultIntent(request.requestedPermissions, granted)
        assertTrue(
            "授权结果必须被页面登记的回调接住",
            activity.activityResultRegistry.dispatchResult(request.requestCode, Activity.RESULT_OK, result),
        )
    }

    private fun permissionResultIntent(permissions: Array<String>, granted: Boolean): Intent {
        val grantResults = IntArray(permissions.size) {
            if (granted) PackageManager.PERMISSION_GRANTED else PackageManager.PERMISSION_DENIED
        }
        return Intent()
            .putExtra("androidx.activity.result.contract.extra.PERMISSIONS", permissions)
            .putExtra("androidx.activity.result.contract.extra.PERMISSION_GRANT_RESULTS", grantResults)
    }

    /** 用户取消系统授权框：结果里没有任何权限授予项。 */
    private fun deliverCancelledPermissionResult(activity: AppFunctionHandoffActivity) {
        val request = shadowOf(activity).lastRequestedPermission
        val result = Intent()
            .putExtra("androidx.activity.result.contract.extra.PERMISSIONS", request.requestedPermissions)
            .putExtra("androidx.activity.result.contract.extra.PERMISSION_GRANT_RESULTS", IntArray(0))
        assertTrue(
            "取消结果必须被页面登记的回调接住",
            activity.activityResultRegistry.dispatchResult(request.requestCode, Activity.RESULT_OK, result),
        )
    }

    /** 页面自己 `startActivity` 过的目标（不含走 `startActivityForResult` 的授权请求）。 */
    private fun startedBy(activity: AppFunctionHandoffActivity): List<Intent> =
        generateSequence { shadowOf(activity).nextStartedActivity }
            .takeWhile { it != null }
            .take(8)
            .toList()

    @Test
    fun `授权等待期间重建不重复请求权限且授权成功按原入口续跑`() {
        setRationale(false)
        val first = Robolectric.buildActivity(
            AppFunctionHandoffActivity::class.java,
            intent(AppFunctionHandoffActivity.ACTION_PERMISSION),
        ).setup()
        val request = shadowOf(first.get()).lastRequestedPermission
        assertNotNull(request)

        val saved = Bundle()
        first.saveInstanceState(saved)
        first.pause().stop().destroy()

        val restored = Robolectric.buildActivity(
            AppFunctionHandoffActivity::class.java,
            intent(AppFunctionHandoffActivity.ACTION_PERMISSION),
        ).setup(saved)
        val activity = restored.get()

        assertNull("重建后不得再次发起系统授权请求", shadowOf(activity).lastRequestedPermission)
        assertFalse("等待授权结果期间实例应保持存活", activity.isFinishing)
        assertEquals("重建不应产生提示", 0, ShadowToast.shownToastCount())

        shadowOf(context as Application).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        val result = permissionResultIntent(request.requestedPermissions, granted = true)
        assertTrue(
            "恢复的授权结果必须被新实例的原登记回调接住",
            activity.activityResultRegistry.dispatchResult(request.requestCode, Activity.RESULT_OK, result),
        )
        assertTrue("授权成功后应按原操作续跑并结束页面", activity.isFinishing)
        assertEquals("已获得定位权限，请重新发起导航", ShadowToast.getTextOfLatestToast())
    }

    @Test
    fun `重建后授权被拒按原入口提示并结束`() {
        setRationale(true)
        val first = Robolectric.buildActivity(
            AppFunctionHandoffActivity::class.java,
            intent(AppFunctionHandoffActivity.ACTION_PERMISSION),
        ).setup()
        val request = shadowOf(first.get()).lastRequestedPermission
        assertNotNull(request)
        val saved = Bundle()
        first.saveInstanceState(saved)
        first.pause().stop().destroy()

        val restored = Robolectric.buildActivity(
            AppFunctionHandoffActivity::class.java,
            intent(AppFunctionHandoffActivity.ACTION_PERMISSION),
        ).setup(saved)
        val activity = restored.get()
        assertNull("重建后不得再次发起系统授权请求", shadowOf(activity).lastRequestedPermission)

        val result = permissionResultIntent(request.requestedPermissions, granted = false)
        assertTrue(activity.activityResultRegistry.dispatchResult(request.requestCode, Activity.RESULT_OK, result))
        assertTrue("授权被拒后应结束页面", activity.isFinishing)
        assertEquals("未获得定位权限，导航仍需要精确定位", ShadowToast.getTextOfLatestToast())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `重建后交接授权成功重新校验并启动导航`() {
        setRationale(false)
        shadowOf(context as Application).denyPermissions(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
        )
        val id = "recreate-handoff-granted-${System.nanoTime()}"
        val dispatcher = StandardTestDispatcher()
        Dispatchers.setMain(dispatcher)
        try {
            val fake = FakeHandoffRepository(handoff(id))
            val first = Robolectric.buildActivity(
                AppFunctionHandoffActivity::class.java,
                handoffIntent(id),
            ).setup()
            first.get().handoffRepository = fake
            dispatcher.scheduler.advanceUntilIdle()
            val request = shadowOf(first.get()).lastRequestedPermission
            assertNotNull("缺权限时应发起授权请求", request)
            assertEquals("首次仅校验一次交接", 1, fake.peekCalls)

            val saved = Bundle()
            first.saveInstanceState(saved)
            first.pause().stop().destroy()

            val restored = Robolectric.buildActivity(
                AppFunctionHandoffActivity::class.java,
                handoffIntent(id),
            ).setup(saved)
            val activity = restored.get()
            activity.handoffRepository = fake
            assertNull("重建后不得再次发起系统授权请求", shadowOf(activity).lastRequestedPermission)

            shadowOf(context as Application).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
            val result = permissionResultIntent(request.requestedPermissions, granted = true)
            assertTrue(activity.activityResultRegistry.dispatchResult(request.requestCode, Activity.RESULT_OK, result))
            dispatcher.scheduler.advanceUntilIdle()

            assertTrue("导航启动后页面应结束", activity.isFinishing)
            assertEquals("授权成功后必须重新校验并占用交接", 1, fake.claimCalls)
            assertEquals("首次校验只 peek 一次", 1, fake.peekCalls)
            assertEquals("启动成功后应提交消费交接", listOf(id), fake.commitCalls)
            assertTrue("成功路径不应作废或释放交接", fake.invalidateCalls.isEmpty() && fake.releaseCalls.isEmpty())
            assertEquals(
                "应启动一次导航页",
                1,
                startedBy(activity).count { it.component?.className == NavGuideActivity::class.java.name },
            )
        } finally {
            Dispatchers.resetMain()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `重建后交接授权被拒提示并结束且不启动导航`() {
        setRationale(true)
        shadowOf(context as Application).denyPermissions(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
        )
        val id = "recreate-handoff-denied-${System.nanoTime()}"
        val dispatcher = StandardTestDispatcher()
        Dispatchers.setMain(dispatcher)
        try {
            val fake = FakeHandoffRepository(handoff(id))
            val first = Robolectric.buildActivity(
                AppFunctionHandoffActivity::class.java,
                handoffIntent(id),
            ).setup()
            first.get().handoffRepository = fake
            dispatcher.scheduler.advanceUntilIdle()
            val request = shadowOf(first.get()).lastRequestedPermission
            assertNotNull(request)

            val saved = Bundle()
            first.saveInstanceState(saved)
            first.pause().stop().destroy()

            val restored = Robolectric.buildActivity(
                AppFunctionHandoffActivity::class.java,
                handoffIntent(id),
            ).setup(saved)
            val activity = restored.get()
            activity.handoffRepository = fake

            val result = permissionResultIntent(request.requestedPermissions, granted = false)
            assertTrue(activity.activityResultRegistry.dispatchResult(request.requestCode, Activity.RESULT_OK, result))
            dispatcher.scheduler.advanceUntilIdle()

            assertTrue(activity.isFinishing)
            assertEquals("未获得定位权限，导航未开始", ShadowToast.getTextOfLatestToast())
            assertEquals("授权被拒不得启动导航页", 0, startedBy(activity).count { it.component?.className == NavGuideActivity::class.java.name })
            assertTrue(
                "授权被拒不应占用/提交/作废交接",
                fake.claimCalls == 0 && fake.commitCalls.isEmpty() && fake.invalidateCalls.isEmpty(),
            )
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `被拒且系统不再弹授权框时打开系统应用详情页`() {
        setRationale(false)
        val controller = Robolectric.buildActivity(
            AppFunctionHandoffActivity::class.java,
            intent(AppFunctionHandoffActivity.ACTION_PERMISSION),
        ).setup()

        deliverPermissionResult(controller.get(), granted = false)

        assertTrue("被拒后应结束页面", controller.get().isFinishing)
        assertEquals("未获得定位权限，导航仍需要精确定位", ShadowToast.getTextOfLatestToast())
        val settings = startedBy(controller.get()).firstOrNull {
            it.action == Settings.ACTION_APPLICATION_DETAILS_SETTINGS
        }
        assertEquals("系统不再弹框时必须给出开启入口", Settings.ACTION_APPLICATION_DETAILS_SETTINGS, settings?.action)
        assertEquals("package:${context.packageName}", settings?.data.toString())
    }

    @Test
    fun `被拒但系统仍会弹授权框时只提示不打开设置`() {
        setRationale(true)
        val controller = Robolectric.buildActivity(
            AppFunctionHandoffActivity::class.java,
            intent(AppFunctionHandoffActivity.ACTION_PERMISSION),
        ).setup()

        deliverPermissionResult(controller.get(), granted = false)

        assertTrue(controller.get().isFinishing)
        assertEquals("未获得定位权限，导航仍需要精确定位", ShadowToast.getTextOfLatestToast())
        assertEquals(
            "下次点导航入口系统还会弹框，不必跳设置",
            0,
            startedBy(controller.get()).count { it.action == Settings.ACTION_APPLICATION_DETAILS_SETTINGS },
        )
    }

    @Test
    fun `取消系统授权框只提示结束不跳设置`() {
        setRationale(false)
        val controller = Robolectric.buildActivity(
            AppFunctionHandoffActivity::class.java,
            intent(AppFunctionHandoffActivity.ACTION_PERMISSION),
        ).setup()

        deliverCancelledPermissionResult(controller.get())

        assertTrue("取消后应结束页面", controller.get().isFinishing)
        assertEquals("未获得定位权限，导航仍需要精确定位", ShadowToast.getTextOfLatestToast())
        assertEquals(
            "取消授权框不能当作永久拒绝并跳到系统设置",
            0,
            startedBy(controller.get()).count { it.action == Settings.ACTION_APPLICATION_DETAILS_SETTINGS },
        )
    }

    private fun handoffIntent(id: String): Intent =
        intent(AppFunctionHandoffActivity.ACTION_HANDOFF)
            .putExtra(AppFunctionHandoffActivity.EXTRA_HANDOFF_ID, id)

    private fun handoff(id: String) = NavigationHandoff(
        handoffId = id,
        requestCode = 1,
        routePlanId = "plan-1",
        schemeIndex = 0,
        mode = "DRIVING",
        engineRouteId = "route-1",
        createdAtEpochMs = 1L,
        expiresAtEpochMs = Long.MAX_VALUE,
    )

    private class FakeHandoffRepository(
        private val handoff: NavigationHandoff,
    ) : NavigationHandoffRepository {
        var peekCalls = 0
        var claimCalls = 0
        val commitCalls = mutableListOf<String>()
        val invalidateCalls = mutableListOf<String>()
        val releaseCalls = mutableListOf<String>()
        private val claimed = mutableSetOf<String>()

        override suspend fun create(
            routePlanId: String,
            schemeIndex: Int,
            mode: String,
            engineRouteId: String?,
            maxExpiresAtEpochMs: Long?,
        ): NavigationHandoff = throw UnsupportedOperationException()

        override suspend fun peek(handoffId: String): HandoffLookup {
            peekCalls += 1
            return if (handoffId == handoff.handoffId) {
                HandoffLookup.Valid(handoff)
            } else {
                HandoffLookup.NotFound
            }
        }

        override suspend fun claim(handoffId: String): HandoffLookup {
            claimCalls += 1
            if (handoffId != handoff.handoffId) return HandoffLookup.NotFound
            if (!claimed.add(handoffId)) return HandoffLookup.Consumed
            return HandoffLookup.Valid(handoff)
        }

        override suspend fun release(handoffId: String): Boolean {
            releaseCalls += handoffId
            return claimed.remove(handoffId)
        }

        override suspend fun commit(handoffId: String): Boolean {
            commitCalls += handoffId
            claimed.remove(handoffId)
            return handoffId == handoff.handoffId
        }

        override suspend fun invalidate(handoffId: String): Boolean {
            invalidateCalls += handoffId
            claimed.remove(handoffId)
            return true
        }

        override suspend fun clear() = Unit
    }
}
