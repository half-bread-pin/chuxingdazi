package com.visualzyzy.chuxingdazi.ui.settings

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.visualzyzy.chuxingdazi.data.appfunctions.common.AppFunctionPrivateStateCleaner
import com.visualzyzy.chuxingdazi.data.appfunctions.common.ConfirmationStore
import com.visualzyzy.chuxingdazi.data.appfunctions.common.InstallIdentity
import com.visualzyzy.chuxingdazi.data.backup.BackupManager
import com.visualzyzy.chuxingdazi.data.backup.ImportPreview
import com.visualzyzy.chuxingdazi.data.backup.ImportReport
import com.visualzyzy.chuxingdazi.data.db.ChuxingdaziDatabase
import com.visualzyzy.chuxingdazi.data.db.TestDb
import com.visualzyzy.chuxingdazi.data.region.DistrictRepository
import com.visualzyzy.chuxingdazi.data.repo.PlaceRepositoryImpl
import com.visualzyzy.chuxingdazi.data.repo.RegionHealer
import java.io.File
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class SettingsBackupImportTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var db: ChuxingdaziDatabase
    private lateinit var viewModel: SettingsViewModel
    private val firstFile = Uri.parse("content://backup-fixture/first")
    private val secondFile = Uri.parse("content://backup-fixture/second")
    private val preview = ImportPreview(
        backupPlaces = 1,
        backupLists = 0,
        backupTrips = 0,
        backupSchedules = 0,
        newPlaces = 0,
        conflictPlaces = 1,
        newLists = 0,
        conflictLists = 0,
        newTrips = 0,
        conflictTrips = 0,
        newSchedules = 0,
        conflictSchedules = 0,
        localOnlyPlaces = 0,
        localOnlyLists = 0,
        localOnlyTrips = 0,
    )
    private val report = ImportReport(1, 0, 0, 0, 0, 0)

    @Before
    fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher())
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
        viewModel = SettingsViewModel(
            backupManager = manager,
            placeRepository = PlaceRepositoryImpl(
                db, db.placeDao(), db.placeListDao(), db.tripPlaceDao(), db.scheduleDao(), db.trafficLegDao(),
            ),
            districtRepository = DistrictRepository(context, db.districtDao()),
        )
    }

    @After
    fun tearDown() {
        if (::db.isInitialized) TestDb.closeDb(db)
        Dispatchers.resetMain()
    }

    @Test
    fun `取消读取后迟到的预览不能替换后选备份`() = runTest {
        lateinit var finishFirstRead: Continuation<Pair<String, ImportPreview>>
        val readFiles = mutableListOf<Uri>()
        viewModel.loadImportPreview = { _, uri ->
            readFiles += uri
            if (uri == firstFile) {
                suspendCoroutine { finishFirstRead = it }
            } else {
                "second" to preview
            }
        }
        val writes = mutableListOf<String>()
        viewModel.persistImport = { text, _ ->
            writes += text
            report
        }

        viewModel.prepareImport(context, firstFile)
        val first = viewModel.importState.value as SettingsViewModel.ImportState.Loading
        runCurrent()
        viewModel.prepareImport(context, secondFile)
        assertEquals(listOf(firstFile), readFiles)

        viewModel.cancelImport(first.requestId)
        assertNull(viewModel.importState.value)
        viewModel.prepareImport(context, secondFile)
        runCurrent()
        val second = viewModel.importState.value as SettingsViewModel.ImportState.Preview

        finishFirstRead.resume("first" to preview.copy(backupPlaces = 2))
        runCurrent()
        assertEquals(second, viewModel.importState.value)
        assertNull(viewModel.message.value)

        viewModel.confirmImport(second.requestId, keepBoth = true)
        runCurrent()
        assertEquals(listOf("second"), writes)
    }

    @Test
    fun `过期预览不能取消或确认另一份备份且当前预览只提交一次`() = runTest {
        viewModel.loadImportPreview = { _, uri ->
            checkNotNull(uri.lastPathSegment) to preview
        }
        val releaseWrite = CompletableDeferred<Unit>()
        val writes = mutableListOf<Pair<String, Boolean>>()
        viewModel.persistImport = { text, keepBoth ->
            writes += text to keepBoth
            releaseWrite.await()
            report
        }

        viewModel.prepareImport(context, firstFile)
        val first = viewModel.importState.value as SettingsViewModel.ImportState.Loading
        runCurrent()
        assertTrue(viewModel.importState.value is SettingsViewModel.ImportState.Preview)
        viewModel.cancelImport(first.requestId)
        assertNull(viewModel.importState.value)

        viewModel.prepareImport(context, secondFile)
        runCurrent()
        val second = viewModel.importState.value as SettingsViewModel.ImportState.Preview
        viewModel.cancelImport(first.requestId)
        viewModel.confirmImport(first.requestId, keepBoth = false)
        runCurrent()
        assertEquals(second, viewModel.importState.value)
        assertTrue(writes.isEmpty())

        viewModel.confirmImport(second.requestId, keepBoth = true)
        viewModel.confirmImport(second.requestId, keepBoth = false)
        viewModel.prepareImport(context, firstFile)
        runCurrent()
        assertTrue(viewModel.busy.value)
        assertNull(viewModel.importState.value)
        assertEquals(listOf("second" to true), writes)

        releaseWrite.complete(Unit)
        runCurrent()
        assertFalse(viewModel.busy.value)
        assertEquals(report, viewModel.importDone.value)
    }

    @Test
    fun `预览失败提示不包含解析细节并允许重新选择`() = runTest {
        viewModel.loadImportPreview = { _, uri ->
            if (uri == firstFile) error("fixture-diagnostic")
            "second" to preview
        }

        viewModel.prepareImport(context, firstFile)
        runCurrent()
        assertNull(viewModel.importState.value)
        assertEquals("无法读取备份，请检查文件格式后重试", viewModel.message.value)

        viewModel.prepareImport(context, secondFile)
        runCurrent()
        assertTrue(viewModel.importState.value is SettingsViewModel.ImportState.Preview)
    }
}
