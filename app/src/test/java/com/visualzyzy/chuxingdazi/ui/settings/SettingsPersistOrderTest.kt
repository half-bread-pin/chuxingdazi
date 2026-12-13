package com.visualzyzy.chuxingdazi.ui.settings

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.visualzyzy.chuxingdazi.data.appfunctions.common.AppFunctionPrivateStateCleaner
import com.visualzyzy.chuxingdazi.data.appfunctions.common.ConfirmationStore
import com.visualzyzy.chuxingdazi.data.appfunctions.common.InstallIdentity
import com.visualzyzy.chuxingdazi.data.backup.BackupManager
import com.visualzyzy.chuxingdazi.data.db.ChuxingdaziDatabase
import com.visualzyzy.chuxingdazi.data.db.TestDb
import com.visualzyzy.chuxingdazi.data.prefs.Prefs
import com.visualzyzy.chuxingdazi.data.region.DistrictRepository
import com.visualzyzy.chuxingdazi.data.repo.PlaceRepositoryImpl
import com.visualzyzy.chuxingdazi.data.repo.RegionHealer
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

/**
 * 设置项「先落盘、后改界面」的顺序：界面状态永远是持久化成功后的值。
 *
 * 真实 DataStore 走成功路径（开关打开后界面与存储一致）；失败与取消路径用
 * [persistThenCommit] 直接验证——DataStore 没有可注入的失败入口。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class SettingsPersistOrderTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var db: ChuxingdaziDatabase

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        if (::db.isInitialized) TestDb.closeDb(db)
    }

    private fun viewModel(): SettingsViewModel {
        db = TestDb.create()
        val store = ConfirmationStore(
            File(context.cacheDir, "confirmation-${System.nanoTime()}.json"),
            InstallIdentity.load(File(context.cacheDir, "install-${System.nanoTime()}.json")),
        )
        val manager = BackupManager(
            db,
            RegionHealer(db.placeDao(), context, CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)),
            store,
            object : AppFunctionPrivateStateCleaner {
                override suspend fun clearHandoffs() = Unit
                override suspend fun clearRoutePlans() = Unit
            },
        )
        return SettingsViewModel(
            backupManager = manager,
            placeRepository = PlaceRepositoryImpl(
                db, db.placeDao(), db.placeListDao(), db.tripPlaceDao(), db.scheduleDao(), db.trafficLegDao(),
            ),
            districtRepository = DistrictRepository(context, db.districtDao()),
        )
    }

    @Test
    fun `AI 控制开关显示的状态不超前于持久化值`() = runBlocking {
        Prefs.setAiControlEnabled(context, false)
        val vm = viewModel()
        assertFalse(vm.aiControlEnabled.value)

        // 界面开关与持久化值由不同协程先后更新：等开关变成「开」之后，存储必须已经是「开」
        vm.setAiControl(context, true)
        withTimeout(5_000) { vm.aiControlEnabled.first { it } }
        assertTrue("界面显示已开时存储必须已开", Prefs.aiControlEnabled(context).first())
        assertNull("成功路径不应有提示", vm.message.value)

        vm.setAiControl(context, false)
        withTimeout(5_000) { vm.aiControlEnabled.first { !it } }
        assertFalse("界面显示已关时存储必须已关", Prefs.aiControlEnabled(context).first())
        assertNull(vm.message.value)
    }

    @Test
    fun `refresh 读取期间发起的 AI 写入必须等待 refresh 完成`() = runBlocking {
        Prefs.setAiControlEnabled(context, false)
        val vm = viewModel()
        val readStarted = CompletableDeferred<Unit>()
        val releaseRead = CompletableDeferred<Unit>()
        val writerStarted = CompletableDeferred<Unit>()
        vm.aiControlReader = { ctx ->
            val stale = Prefs.aiControlEnabled(ctx).first()
            readStarted.complete(Unit)
            releaseRead.await()
            stale
        }
        vm.aiControlWriter = { ctx, enabled ->
            writerStarted.complete(Unit)
            Prefs.setAiControlEnabled(ctx, enabled)
        }

        vm.refresh(context)
        withTimeout(5_000) { readStarted.await() }
        vm.setAiControl(context, true)

        assertFalse("写入必须等待 refresh 释放串行锁", writerStarted.isCompleted)
        assertTrue("写入期间开关处于忙碌态", vm.aiControlBusy.value)

        releaseRead.complete(Unit)
        withTimeout(5_000) { vm.aiControlBusy.first { !it } }
        withTimeout(5_000) { writerStarted.await() }
        withTimeout(5_000) { vm.aiControlEnabled.first { it } }

        assertTrue("界面最终必须为新值", vm.aiControlEnabled.value)
        assertTrue("持久化最终必须为新值", Prefs.aiControlEnabled(context).first())
        assertNull(vm.message.value)
    }

    @Test
    fun `AI 开关写盘期间忽略重复调用且最终界面与持久化一致`() = runBlocking {
        Prefs.setAiControlEnabled(context, false)
        val vm = viewModel()
        val writeStarted = CompletableDeferred<Unit>()
        val releaseWrite = CompletableDeferred<Unit>()
        val calls = mutableListOf<Boolean>()
        vm.aiControlWriter = { ctx, enabled ->
            calls += enabled
            writeStarted.complete(Unit)
            releaseWrite.await()
            Prefs.setAiControlEnabled(ctx, enabled)
        }

        vm.setAiControl(context, true)
        withTimeout(5_000) { writeStarted.await() }
        assertTrue(vm.aiControlBusy.value)

        // 第一次写盘未完成时第二次点击（UI 此时也被禁用）：不能按旧 checked 值重复提交。
        vm.setAiControl(context, false)
        assertEquals(listOf(true), calls)
        assertTrue(vm.aiControlBusy.value)

        releaseWrite.complete(Unit)
        withTimeout(5_000) { vm.aiControlBusy.first { !it } }

        assertEquals(listOf(true), calls)
        assertTrue("界面最终为新值", vm.aiControlEnabled.value)
        assertTrue("持久化最终为新值", Prefs.aiControlEnabled(context).first())
        assertNull(vm.message.value)
    }

    @Test
    fun `通知开关写盘期间忽略重复调用且最终界面与持久化一致`() = runBlocking {
        Prefs.setS20NoticeSeen(context, false)
        val vm = viewModel()
        assertTrue(vm.noticeEnabled.value)
        val writeStarted = CompletableDeferred<Unit>()
        val releaseWrite = CompletableDeferred<Unit>()
        val calls = mutableListOf<Boolean>()
        vm.noticeWriter = { ctx, enabled ->
            calls += enabled
            writeStarted.complete(Unit)
            releaseWrite.await()
            Prefs.setS20NoticeSeen(ctx, !enabled)
        }

        vm.setNotice(context, false)
        withTimeout(5_000) { writeStarted.await() }
        assertTrue(vm.noticeBusy.value)

        // 第一次写盘未完成时第二次点击（UI 此时也被禁用）：不能按旧 checked 值重复提交。
        vm.setNotice(context, true)
        assertEquals(listOf(false), calls)
        assertTrue(vm.noticeBusy.value)

        releaseWrite.complete(Unit)
        withTimeout(5_000) { vm.noticeBusy.first { !it } }

        assertEquals(listOf(false), calls)
        assertFalse("界面最终为新值", vm.noticeEnabled.value)
        assertTrue("持久化最终为新值", Prefs.s20NoticeSeen(context).first())
        assertNull(vm.message.value)
    }

    @Test
    fun `写入成功后才提交界面状态`() = runBlocking {
        val calls = mutableListOf<String>()

        persistThenCommit(
            write = { calls += "write" },
            commit = { calls += "commit" },
            onFailure = { calls += "failure" },
        )

        assertEquals(listOf("write", "commit"), calls)
    }

    @Test
    fun `写入失败时界面状态不变并回报失败`() = runBlocking {
        var committed = false
        var reported: Exception? = null

        persistThenCommit(
            write = { throw IllegalStateException("disk full") },
            commit = { committed = true },
            onFailure = { reported = it },
        )

        assertFalse("写入失败不能改界面状态", committed)
        assertNotNull(reported)
        assertEquals("disk full", reported?.message)
    }

    @Test
    fun `协程取消不是写入失败，照常上抛`() = runBlocking {
        var committed = false
        var reported = false
        var cancelled = false

        // 先让任务跑到「正在写入」的挂起点，再取消：模拟写入途中页面销毁。
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                persistThenCommit(
                    write = { awaitCancellation() },
                    commit = { committed = true },
                    onFailure = { reported = true },
                )
            } catch (cancel: CancellationException) {
                cancelled = true
            }
        }
        assertTrue("任务应停在写入途中", job.isActive)
        job.cancelAndJoin()

        assertFalse(committed)
        assertFalse("取消不应被当成写入失败", reported)
        assertTrue("取消必须传到调用方", cancelled)
    }
}
