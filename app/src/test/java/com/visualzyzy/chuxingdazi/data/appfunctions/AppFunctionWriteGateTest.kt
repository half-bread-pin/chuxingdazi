package com.visualzyzy.chuxingdazi.data.appfunctions

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.visualzyzy.chuxingdazi.data.appfunctions.common.AppFunctionPrivateStateCleaner
import com.visualzyzy.chuxingdazi.data.appfunctions.common.AppFunctionWriteGate
import com.visualzyzy.chuxingdazi.data.appfunctions.common.CanonicalParams
import com.visualzyzy.chuxingdazi.data.appfunctions.common.ConfirmationStore
import com.visualzyzy.chuxingdazi.data.appfunctions.common.InstallIdentity
import com.visualzyzy.chuxingdazi.data.appfunctions.common.RequestLedger
import com.visualzyzy.chuxingdazi.data.backup.BackupManager
import com.visualzyzy.chuxingdazi.data.db.ChuxingdaziDatabase
import com.visualzyzy.chuxingdazi.data.db.TestDb
import com.visualzyzy.chuxingdazi.data.repo.RegionHealer
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

/**
 * 写入与清空的互斥：`RequestLedger.execute` 与 `BackupManager.clearAll` 共用
 * [AppFunctionWriteGate]，清空期间不会有新账本行/业务行插入。
 *
 * 两个用例都用 CountDownLatch 证明任务在锁释放前无法完成，不依赖 `delay` 的固定等待。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class AppFunctionWriteGateTest {

    private lateinit var db: ChuxingdaziDatabase
    private lateinit var ledger: RequestLedger
    private lateinit var manager: BackupManager

    private val digest = CanonicalParams.digestOf("name" to JsonPrimitive("西湖"))

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = TestDb.create()
        val identity = InstallIdentity.load(
            File(context.cacheDir, "install-${System.nanoTime()}.json"),
        )
        ledger = RequestLedger(db, identity)
        val store = ConfirmationStore(
            File(context.cacheDir, "confirmation-${System.nanoTime()}.json"),
            identity,
        )
        val healer = RegionHealer(
            db.placeDao(),
            context,
            CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
        )
        manager = BackupManager(
            db,
            healer,
            store,
            object : AppFunctionPrivateStateCleaner {
                override suspend fun clearHandoffs() = Unit
                override suspend fun clearRoutePlans() = Unit
            },
        )
    }

    @After
    fun tearDown() {
        TestDb.closeDb(db)
    }

    @Test
    fun `清空数据在锁释放前不执行`() = runBlocking {
        db.placeDao().insert(TestDb.place("seed", "西湖"))

        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val holder = launch(Dispatchers.Default) {
            AppFunctionWriteGate.withWriteAccess {
                entered.complete(Unit)
                release.await()
            }
        }
        entered.await()

        val cleaned = CountDownLatch(1)
        val cleaner = launch(Dispatchers.Default) {
            manager.clearAll()
            cleaned.countDown()
        }
        assertFalse("清空应停在写闸门上", cleaned.await(300, TimeUnit.MILLISECONDS))
        assertEquals("锁未释放时数据必须仍在", 1, db.placeDao().getAll().size)

        release.complete(Unit)
        holder.join()
        assertTrue("释放后清空应完成", cleaned.await(2, TimeUnit.SECONDS))
        cleaner.join()

        assertEquals(0, db.placeDao().getAll().size)
        assertEquals(0, db.appFunctionRequestLedgerDao().count())
    }

    @Test
    @Config(sdk = [28]) // 与 BackupAppOperationsTest 一致：走应用私有 Context 写 Download
    fun `导出备份在锁释放前不执行`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        manager.appContextForShare = context
        db.placeDao().insert(TestDb.place("seed", "西湖"))
        val ops = com.visualzyzy.chuxingdazi.data.appfunctions.domain.BackupAppOperations(manager)

        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val holder = launch(Dispatchers.Default) {
            AppFunctionWriteGate.withWriteAccess {
                entered.complete(Unit)
                release.await()
            }
        }
        entered.await()

        val exported = CountDownLatch(1)
        val exporter = launch(Dispatchers.Default) {
            ops.exportBackup()
            exported.countDown()
        }
        assertFalse("导出应停在写闸门上", exported.await(300, TimeUnit.MILLISECONDS))
        assertEquals("锁未释放时数据必须仍在", 1, db.placeDao().getAll().size)

        release.complete(Unit)
        holder.join()
        assertTrue("释放后导出应完成", exported.await(2, TimeUnit.SECONDS))
        exporter.join()
    }

    @Test
    @Config(sdk = [28]) // 走应用私有 Context 写 Download
    fun `导出编码与写盘期间不持有写闸门`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db.placeDao().insert(TestDb.place("seed", "西湖"))
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var blockOnce = true
        manager.appContextForShare = object : android.content.ContextWrapper(context) {
            override fun getPackageName(): String {
                if (blockOnce) {
                    blockOnce = false
                    kotlinx.coroutines.runBlocking {
                        entered.complete(Unit)
                        release.await()
                    }
                }
                return super.getPackageName()
            }
        }
        val ops = com.visualzyzy.chuxingdazi.data.appfunctions.domain.BackupAppOperations(manager)

        val exporter = async(Dispatchers.Default) { ops.exportBackup() }
        withTimeout(5_000) { entered.await() }

        // 已进入写盘阶段：数据库快照已在闸门内读完，闸门应已释放，其它写入必须能完成。
        val wrote = CountDownLatch(1)
        val writer = launch(Dispatchers.Default) {
            ledger.execute("addPlace", "req-export-gate", digest, String.serializer()) {
                db.placeDao().insert(TestDb.place("p2", "灵隐寺", lat = 30.24, lng = 120.10))
                "ok"
            }
            wrote.countDown()
        }
        assertTrue("写盘阶段不得阻塞其它写入", wrote.await(2, TimeUnit.SECONDS))
        writer.join()

        release.complete(Unit)
        val result = exporter.await()
        assertTrue(result.path.isNotBlank())
        assertEquals(1, db.appFunctionRequestLedgerDao().count())
    }

    @Test
    fun `写入在锁被占用时不落库`() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val holder = launch(Dispatchers.Default) {
            AppFunctionWriteGate.withWriteAccess {
                entered.complete(Unit)
                release.await()
            }
        }
        entered.await()

        val written = CountDownLatch(1)
        val writer = launch(Dispatchers.Default) {
            ledger.execute("addPlace", "req-gate", digest, String.serializer()) {
                db.placeDao().insert(TestDb.place("p1", "西湖"))
                "ok"
            }
            written.countDown()
        }
        assertFalse("写入应停在写闸门上", written.await(300, TimeUnit.MILLISECONDS))
        assertEquals("锁未释放时不得落库", 0, db.placeDao().getAll().size)

        release.complete(Unit)
        holder.join()
        assertTrue("释放后写入应完成", written.await(2, TimeUnit.SECONDS))
        writer.join()

        assertEquals(1, db.placeDao().getAll().size)
        assertEquals(1, db.appFunctionRequestLedgerDao().count())
    }
}
