package com.visualzyzy.chuxingdazi.appfunctions

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.visualzyzy.chuxingdazi.data.appfunctions.common.AppFunctionErrorCode
import com.visualzyzy.chuxingdazi.data.appfunctions.common.AppFunctionFailure
import com.visualzyzy.chuxingdazi.data.appfunctions.common.AppFunctionPrivateStateCleaner
import com.visualzyzy.chuxingdazi.data.appfunctions.common.ConfirmationStore
import com.visualzyzy.chuxingdazi.data.appfunctions.common.InstallIdentity
import com.visualzyzy.chuxingdazi.data.appfunctions.domain.BackupAppOperations
import com.visualzyzy.chuxingdazi.data.appfunctions.model.ExportBackupResult
import com.visualzyzy.chuxingdazi.data.backup.BackupManager
import com.visualzyzy.chuxingdazi.data.db.ChuxingdaziDatabase
import com.visualzyzy.chuxingdazi.data.db.TestDb
import com.visualzyzy.chuxingdazi.data.repo.RegionHealer
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

/**
 * 备份导出服务：成功时只回路径与数量、失败不伪装成功、结果模型不含可读取正文的授权。
 *
 * 成功路径用 API 28 的公开下载目录分支（写入普通文件）；失败路径用 API 29+ 的
 * MediaStore 分支（未注入 resolver 时必然失败），覆盖「写不进去不当作成功」。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class BackupAppOperationsTest {

    private lateinit var context: Context
    private lateinit var db: ChuxingdaziDatabase
    private lateinit var manager: BackupManager
    private lateinit var ops: BackupAppOperations
    private lateinit var storeFile: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = TestDb.create()
        storeFile = File(context.cacheDir, "confirmation-${System.nanoTime()}.json")
        val store = ConfirmationStore(
            storeFile,
            InstallIdentity.load(File(context.cacheDir, "install-${System.nanoTime()}.json")),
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
        ops = BackupAppOperations(manager)
    }

    @After
    fun tearDown() {
        if (storeFile.exists()) storeFile.delete()
        TestDb.closeDb(db)
    }

    @Test
    fun `导出成功返回文件名点数与路径`() = runBlocking {
        manager.appContextForShare = context
        db.placeDao().insert(TestDb.place("p1", "西湖"))
        db.placeDao().insert(TestDb.place("p2", "灵隐寺", lat = 30.240000, lng = 120.100000))

        val result = ops.exportBackup()

        assertTrue(result.path.isNotBlank())
        assertTrue(result.path.endsWith(result.fileName))
        assertTrue(result.fileName.startsWith("我的出行搭子备份-"))
        assertTrue(result.fileName.endsWith(".json"))
        assertEquals(2, result.placeCount)
        assertTrue(result.exportedAt > 0)
    }

    @Test
    fun `返回的 exportedAt 与备份正文及文件名使用同一时刻`() = runBlocking {
        manager.appContextForShare = context

        val result = ops.exportBackup()

        assertTrue(result.exportedAt > 0)
        val file = File(result.path)
        assertTrue("导出文件应存在：${result.path}", file.isFile)
        val body = file.readText(Charsets.UTF_8)
        val bodyExportedAt = Regex("\"exportedAt\"\\s*:\\s*(\\d+)")
            .find(body)
            ?.groupValues
            ?.get(1)
            ?.toLong()
        assertEquals("返回时刻必须与备份正文 exportedAt 一致", result.exportedAt, bodyExportedAt)
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.CHINA).format(Date(result.exportedAt))
        assertTrue(
            "文件名时间戳必须来自导出实际使用的时刻：${result.fileName} vs $stamp",
            result.fileName.contains(stamp),
        )
    }

    @Test
    fun `重复导出生成不同文件且每次都是新结果`() = runBlocking {
        manager.appContextForShare = context

        val first = ops.exportBackup()
        Thread.sleep(1_100) // 文件名精确到秒
        val second = ops.exportBackup()

        assertFalse(first.fileName == second.fileName)
        assertEquals(0, first.placeCount)
        assertEquals(0, second.placeCount)
    }

    @Test
    fun `导出写盘不占用调用方线程`() = runBlocking {
        val caller = Thread.currentThread()
        lateinit var writer: Thread
        // 分享用 Context 在文件写完之后才被读取：记下读取它的线程，即执行写盘的线程。
        manager.appContextForShare = object : android.content.ContextWrapper(context) {
            override fun getPackageName(): String {
                writer = Thread.currentThread()
                return super.getPackageName()
            }
        }

        val result = ops.exportBackup()

        assertTrue(result.path.isNotBlank())
        assertFalse("写盘应切到 IO 线程", writer === caller)
    }

    @Test
    @Config(sdk = [34])
    fun `无法写入下载目录时映射为内部失败而不是成功`() = runBlocking {
        // API 29+ 走 MediaStore；未注入 resolverProvider 必然拿不到 ContentResolver。
        assertFailure(AppFunctionErrorCode.INTERNAL) { ops.exportBackup() }
    }

    @Test
    fun `未注入分享用 Context 时映射为内部失败`() = runBlocking {
        manager.appContextForShare = null
        assertFailure(AppFunctionErrorCode.INTERNAL) { ops.exportBackup() }
    }

    @Test
    fun `结果模型不含文件正文与可读取正文的授权`() {
        val names = ExportBackupResult::class.java.declaredFields
            .filterNot { java.lang.reflect.Modifier.isStatic(it.modifiers) }
            .map { it.name }
            .toSet()
        assertEquals(setOf("path", "fileName", "placeCount", "exportedAt"), names)
    }

    private suspend fun assertFailure(
        expected: AppFunctionErrorCode,
        block: suspend () -> Unit,
    ) {
        try {
            block()
        } catch (failure: AppFunctionFailure) {
            assertEquals(expected, failure.code)
            return
        }
        fail("应当抛出 $expected")
    }
}
