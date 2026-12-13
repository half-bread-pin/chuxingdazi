package com.visualzyzy.chuxingdazi.ui.navi

import android.Manifest
import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.test.core.app.ApplicationProvider
import com.visualzyzy.chuxingdazi.data.navi.HandoffLookup
import com.visualzyzy.chuxingdazi.data.navi.NavigationHandoff
import com.visualzyzy.chuxingdazi.data.navi.NavigationHandoffRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowPackageManager
import org.robolectric.shadows.ShadowToast

/** 重建携带新请求不被旧状态吞掉；引擎导航不可恢复失败分支作废交接。 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AppFunctionHandoffBatch3Test {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val mainDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
        shadowOf(context as Application).denyPermissions(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
        )
        setRationale(false)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun setRationale(value: Boolean) {
        Shadow.extract<ShadowPackageManager>(context.packageManager)
            .setShouldShowRequestPermissionRationale(Manifest.permission.ACCESS_FINE_LOCATION, value)
    }

    private fun handoffIntent(id: String): Intent =
        Intent(context, AppFunctionHandoffActivity::class.java)
            .setAction(AppFunctionHandoffActivity.ACTION_HANDOFF)
            .putExtra(AppFunctionHandoffActivity.EXTRA_HANDOFF_ID, id)

    private fun handoff(
        id: String,
        engineRouteId: String? = "route-1",
        mode: String = "DRIVING",
    ) = NavigationHandoff(
        handoffId = id,
        requestCode = 1,
        routePlanId = "plan-1",
        schemeIndex = 0,
        mode = mode,
        engineRouteId = engineRouteId,
        createdAtEpochMs = 1L,
        expiresAtEpochMs = Long.MAX_VALUE,
    )

    private fun startedBy(activity: AppFunctionHandoffActivity): List<Intent> =
        generateSequence { shadowOf(activity).nextStartedActivity }
            .takeWhile { it != null }
            .take(8)
            .toList()

    private fun startedNavGuides(activity: AppFunctionHandoffActivity): Int =
        startedBy(activity).count { it.component?.className == NavGuideActivity::class.java.name }

    @Test
    fun `旧请求等待授权时重建携带新请求 应按新请求启动且不滞留等待`() {
        val oldId = "old-waiting-${System.nanoTime()}"
        val newId = "new-request-${System.nanoTime()}"
        val fake = FakeHandoffRepository(listOf(handoff(oldId), handoff(newId)))

        val first = Robolectric.buildActivity(
            AppFunctionHandoffActivity::class.java,
            handoffIntent(oldId),
        ).setup()
        first.get().handoffRepository = fake
        mainDispatcher.scheduler.advanceUntilIdle()
        val activity0 = first.get()
        assertFalse("等待授权时实例不应结束", activity0.isFinishing)
        assertTrue("旧请求应发起授权", shadowOf(activity0).lastRequestedPermission != null)

        val saved = Bundle()
        first.saveInstanceState(saved)
        first.pause().stop().destroy()

        shadowOf(context as Application).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        val restored = Robolectric.buildActivity(
            AppFunctionHandoffActivity::class.java,
            handoffIntent(newId),
        ).setup(saved)
        restored.get().handoffRepository = fake
        mainDispatcher.scheduler.advanceUntilIdle()

        val activity = restored.get()
        assertTrue("新请求应处理完成并结束", activity.isFinishing)
        assertEquals("新请求应启动一次导航页", 1, startedNavGuides(activity))
        assertEquals(listOf(newId), fake.claimedIds)
        assertEquals(listOf(newId), fake.committedIds)
        assertTrue(fake.invalidatedIds.isEmpty())
        assertTrue("旧请求不应被占用", oldId !in fake.claimedIds)
    }

    @Test
    fun `旧请求处理中重建携带新请求 应按新请求处理而非直接结束`() {
        val oldId = "old-handling-${System.nanoTime()}"
        val newId = "new-handling-${System.nanoTime()}"
        val fake = FakeHandoffRepository(listOf(handoff(oldId), handoff(newId)))

        val first = Robolectric.buildActivity(
            AppFunctionHandoffActivity::class.java,
            handoffIntent(oldId),
        ).setup()
        // 不推进调度器：旧请求处于「已受理、校验协程尚未返回」
        assertFalse(first.get().isFinishing)
        val saved = Bundle()
        first.saveInstanceState(saved)
        first.pause().stop().destroy()

        shadowOf(context as Application).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        val restored = Robolectric.buildActivity(
            AppFunctionHandoffActivity::class.java,
            handoffIntent(newId),
        ).setup(saved)
        restored.get().handoffRepository = fake
        mainDispatcher.scheduler.advanceUntilIdle()

        val activity = restored.get()
        assertTrue(activity.isFinishing)
        assertEquals(1, startedNavGuides(activity))
        assertEquals(listOf(newId), fake.claimedIds)
        assertEquals(listOf(newId), fake.committedIds)
        assertTrue("旧请求不应被处理", oldId !in fake.peekedIds)
    }

    @Test
    fun `引擎路线 id 缺失的不可恢复失败应作废交接`() {
        shadowOf(context as Application).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        val id = "engine-missing-route-${System.nanoTime()}"
        val fake = FakeHandoffRepository(listOf(handoff(id, engineRouteId = "")))

        val controller = Robolectric.buildActivity(
            AppFunctionHandoffActivity::class.java,
            handoffIntent(id),
        ).setup()
        controller.get().handoffRepository = fake
        mainDispatcher.scheduler.advanceUntilIdle()

        val activity = controller.get()
        assertTrue(activity.isFinishing)
        assertEquals("导航路线已失效，请重新发起", ShadowToast.getTextOfLatestToast())
        assertEquals("不可恢复失败必须作废交接", listOf(id), fake.invalidatedIds)
        assertEquals(listOf(id), fake.claimedIds)
        assertTrue("不可恢复失败不应提交消费", fake.committedIds.isEmpty())
        assertEquals("失败分支不得启动导航页", 0, startedNavGuides(activity))
    }

    private class FakeHandoffRepository(
        private val handoffs: List<NavigationHandoff>,
    ) : NavigationHandoffRepository {
        private val byId = handoffs.associateBy { it.handoffId }.toMutableMap()
        private val claimed = mutableSetOf<String>()
        val peekedIds = mutableListOf<String>()
        val claimedIds = mutableListOf<String>()
        val committedIds = mutableListOf<String>()
        val invalidatedIds = mutableListOf<String>()

        override suspend fun create(
            routePlanId: String,
            schemeIndex: Int,
            mode: String,
            engineRouteId: String?,
            maxExpiresAtEpochMs: Long?,
        ): NavigationHandoff = throw UnsupportedOperationException()

        override suspend fun peek(handoffId: String): HandoffLookup {
            peekedIds += handoffId
            val h = byId[handoffId] ?: return HandoffLookup.NotFound
            return HandoffLookup.Valid(h)
        }

        override suspend fun claim(handoffId: String): HandoffLookup {
            claimedIds += handoffId
            if (handoffId in claimed) return HandoffLookup.Consumed
            val h = byId[handoffId] ?: return HandoffLookup.NotFound
            claimed += handoffId
            return HandoffLookup.Valid(h)
        }

        override suspend fun release(handoffId: String): Boolean =
            claimed.remove(handoffId) && byId.containsKey(handoffId)

        override suspend fun commit(handoffId: String): Boolean {
            committedIds += handoffId
            claimed.remove(handoffId)
            return byId.remove(handoffId) != null
        }

        override suspend fun invalidate(handoffId: String): Boolean {
            invalidatedIds += handoffId
            claimed.remove(handoffId)
            return byId.remove(handoffId) != null
        }

        override suspend fun clear() {
            byId.clear()
            claimed.clear()
        }
    }
}
