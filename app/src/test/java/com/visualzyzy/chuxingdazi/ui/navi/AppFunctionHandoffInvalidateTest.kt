package com.visualzyzy.chuxingdazi.ui.navi

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.visualzyzy.chuxingdazi.data.navi.HandoffLookup
import com.visualzyzy.chuxingdazi.data.navi.NavigationHandoff
import com.visualzyzy.chuxingdazi.data.navi.NavigationHandoffRepository
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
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
 * 跳板启动成功后提交消费交接的可靠性：失败时有限重试并记录，同进程内即使落盘提交失败也不能
 * 再次启动同一交接；页面销毁取消协程不能中断提交段，启动失败前不会误提交或释放。
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AppFunctionHandoffInvalidateTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val mainDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
        shadowOf(context as Application).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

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

    private fun intent(id: String): Intent =
        Intent(context, AppFunctionHandoffActivity::class.java)
            .setAction(AppFunctionHandoffActivity.ACTION_HANDOFF)
            .putExtra(AppFunctionHandoffActivity.EXTRA_HANDOFF_ID, id)

    private fun startedBy(activity: AppFunctionHandoffActivity): List<Intent> =
        generateSequence { shadowOf(activity).nextStartedActivity }
            .takeWhile { it != null }
            .take(8)
            .toList()

    @Test
    fun `提交消费抛异常时有限重试且同进程再次点击被拒绝`() {
        val id = "invalidate-throws-1"
        val fake = FakeHandoffRepository(handoff(id))
        fake.commitResult = { throw IOException("disk full") }

        val first = Robolectric.buildActivity(
            AppFunctionHandoffActivity::class.java,
            intent(id),
        ).setup()
        first.get().handoffRepository = fake
        mainDispatcher.scheduler.advanceUntilIdle()

        assertTrue("启动成功后页面应结束", first.get().isFinishing)
        assertEquals("提交消费应有界重试 3 次", 3, fake.commitCalls.size)
        assertEquals(
            "应先启动一次导航页",
            1,
            startedBy(first.get()).count { it.component?.className == NavGuideActivity::class.java.name },
        )

        val second = Robolectric.buildActivity(
            AppFunctionHandoffActivity::class.java,
            intent(id),
        ).setup()
        second.get().handoffRepository = fake
        mainDispatcher.scheduler.advanceUntilIdle()

        assertTrue("重复点击应结束", second.get().isFinishing)
        assertEquals("该导航请求已使用，请重新发起", ShadowToast.getTextOfLatestToast())
        assertEquals("不得再次启动导航页", 0, startedBy(second.get()).size)
        assertEquals("已启动过的交接不应再次发起校验/占用，首次校验与复核占用各一次", 1, fake.peekCalls)
        assertEquals("复核时原子占用一次", 1, fake.claimCalls)
        assertTrue("启动成功后不应释放占用", fake.releaseCalls.isEmpty())
    }

    @Test
    fun `提交消费前两次失败后重试成功`() {
        val id = "invalidate-retry-success-1"
        val fake = FakeHandoffRepository(handoff(id))
        var attempts = 0
        fake.commitResult = {
            attempts += 1
            if (attempts < 3) throw IOException("transient")
            true
        }

        val controller = Robolectric.buildActivity(
            AppFunctionHandoffActivity::class.java,
            intent(id),
        ).setup()
        controller.get().handoffRepository = fake
        mainDispatcher.scheduler.advanceUntilIdle()

        assertTrue(controller.get().isFinishing)
        assertEquals(3, attempts)
        assertEquals(1, startedBy(controller.get()).size)
    }

    @Test
    fun `页面销毁取消协程时提交消费段仍完成`() {
        val id = "invalidate-cancel-survives-1"
        val fake = FakeHandoffRepository(handoff(id))
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var commitFinished = false
        fake.commitResult = {
            entered.complete(Unit)
            release.await()
            commitFinished = true
            true
        }

        val controller = Robolectric.buildActivity(
            AppFunctionHandoffActivity::class.java,
            intent(id),
        ).setup()
        controller.get().handoffRepository = fake
        mainDispatcher.scheduler.runCurrent()
        assertTrue("应已进入提交消费段", entered.isCompleted)

        // 模拟页面 finish/销毁导致 lifecycleScope 取消。
        controller.pause().stop().destroy()
        release.complete(Unit)
        mainDispatcher.scheduler.advanceUntilIdle()

        assertTrue("提交消费段不能被页面销毁取消", commitFinished)
        assertTrue("已启动的导航不应释放占用", fake.releaseCalls.isEmpty())
    }

    @Test
    fun `仓库抛出的取消异常不当作写入失败重试`() {
        val id = "invalidate-cancel-exception-1"
        val fake = FakeHandoffRepository(handoff(id))
        fake.commitResult = { throw CancellationException("cancelled") }

        val first = Robolectric.buildActivity(
            AppFunctionHandoffActivity::class.java,
            intent(id),
        ).setup()
        first.get().handoffRepository = fake
        mainDispatcher.scheduler.advanceUntilIdle()

        assertEquals("取消异常不得当作失败重试", 1, fake.commitCalls.size)
        assertTrue("页面仍应结束", first.get().isFinishing)
        assertEquals("首次应启动一次导航页", 1, startedBy(first.get()).size)
        assertTrue("启动成功不应释放占用", fake.releaseCalls.isEmpty())

        val second = Robolectric.buildActivity(
            AppFunctionHandoffActivity::class.java,
            intent(id),
        ).setup()
        second.get().handoffRepository = fake
        mainDispatcher.scheduler.advanceUntilIdle()

        assertEquals("该导航请求已使用，请重新发起", ShadowToast.getTextOfLatestToast())
        assertEquals("重复点击不得再次启动导航页", 0, startedBy(second.get()).size)
    }

    private class FakeHandoffRepository(
        private val handoff: NavigationHandoff,
    ) : NavigationHandoffRepository {
        var peekCalls = 0
        var claimCalls = 0
        val commitCalls = mutableListOf<String>()
        val invalidateCalls = mutableListOf<String>()
        val releaseCalls = mutableListOf<String>()
        private val claimed = mutableSetOf<String>()
        var commitResult: suspend (String) -> Boolean = { true }

        override suspend fun create(
            routePlanId: String,
            schemeIndex: Int,
            mode: String,
            engineRouteId: String?,
            maxExpiresAtEpochMs: Long?,
        ): NavigationHandoff = throw UnsupportedOperationException()

        override suspend fun peek(handoffId: String): HandoffLookup {
            peekCalls += 1
            return if (handoffId == handoff.handoffId) HandoffLookup.Valid(handoff) else HandoffLookup.NotFound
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
            return commitResult(handoffId)
        }

        override suspend fun invalidate(handoffId: String): Boolean {
            invalidateCalls += handoffId
            return confirmedRemove(handoffId)
        }

        private fun confirmedRemove(handoffId: String): Boolean {
            claimed.remove(handoffId)
            return handoffId == handoff.handoffId
        }

        override suspend fun clear() = Unit
    }
}
