package com.visualzyzy.chuxingdazi.data.backup

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.visualzyzy.chuxingdazi.data.db.ChuxingdaziDatabase
import com.visualzyzy.chuxingdazi.data.db.TestDb
import com.visualzyzy.chuxingdazi.data.db.entity.PackingItemEntity
import com.visualzyzy.chuxingdazi.data.appfunctions.common.AppFunctionPrivateStateCleaner
import com.visualzyzy.chuxingdazi.data.appfunctions.common.ConfirmationStore
import com.visualzyzy.chuxingdazi.data.appfunctions.common.InstallIdentity
import com.visualzyzy.chuxingdazi.data.repo.RegionHealer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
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
 * 备份格式 1.0 的物资清单：版本号、往返、不含勾选、旧 0.5 兼容、
 * 导入覆盖/保留两者与 tripId 重映射、clearAll。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class PackingBackupTest {

    private lateinit var db: ChuxingdaziDatabase
    private lateinit var manager: BackupManager
    private val now = System.currentTimeMillis()

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = TestDb.create()
        val healer = RegionHealer(
            db.placeDao(),
            context,
            CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
        )
        manager = BackupManager(
            db,
            healer,
            ConfirmationStore(
                java.io.File(context.cacheDir, "confirmation-${System.nanoTime()}.json"),
                InstallIdentity.load(
                    java.io.File(context.cacheDir, "install-${System.nanoTime()}.json"),
                ),
            ),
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
    fun `新备份版本为1_0含清单且不含勾选状态`() {
        val dto = BackupFile(
            exportedAt = now,
            packingItems = listOf(PackingItemDto("p1", "t1", "身份证", 0)),
        )
        val body = Json { encodeDefaults = true }.encodeToString(dto)
        assertTrue(body.contains("\"version\":1.0"))
        assertTrue(body.contains("\"packingItems\""))
        assertTrue(body.contains("\"name\":\"身份证\""))
        assertFalse(body.contains("isDone"))

        val decoded = Json { ignoreUnknownKeys = true }.decodeFromString<BackupFile>(body)
        assertEquals(listOf(PackingItemDto("p1", "t1", "身份证", 0)), decoded.packingItems)
    }

    @Test
    fun `旧0_5备份缺清单字段解码为空列表`() {
        val old = """{"format":"chuxingdazi-backup","version":0.5,"exportedAt":1,"places":[]}"""
        val parsed = Json { ignoreUnknownKeys = true }.decodeFromString<BackupFile>(old)
        assertEquals(0.5, parsed.version, 0.0)
        assertTrue(parsed.packingItems.isEmpty())
    }

    @Test
    fun `导入覆盖同id保留本地勾选`() = runBlocking {
        db.tripDao().insert(TestDb.trip("t1", "行程A"))
        db.packingDao().insert(PackingItemEntity("p1", "t1", "旧名", true, 5, now, now))

        val backup = BackupFile(
            exportedAt = now,
            trips = listOf(TripDto("t1", "行程A", null, null)),
            packingItems = listOf(PackingItemDto("p1", "t1", "新名", 2)),
        )
        manager.import(Json { encodeDefaults = true }.encodeToString(backup), keepBoth = false)

        val row = db.packingDao().getById("p1")!!
        assertEquals("新名", row.name)
        assertEquals(2, row.sortOrder)
        assertTrue(row.isDone)
        assertEquals("t1", row.tripId)
    }

    @Test
    fun `导入保留两者新建未确认项且行程重映射`() = runBlocking {
        db.tripDao().insert(TestDb.trip("t1", "行程A"))
        db.packingDao().insert(PackingItemEntity("p1", "t1", "旧名", true, 5, now, now))

        val backup = BackupFile(
            exportedAt = now,
            trips = listOf(TripDto("t1", "行程A", null, null)),
            packingItems = listOf(PackingItemDto("p1", "t1", "新名", 2)),
        )
        manager.import(Json { encodeDefaults = true }.encodeToString(backup), keepBoth = true)

        val local = db.packingDao().getById("p1")!!
        assertEquals("旧名", local.name)
        assertTrue(local.isDone)
        assertEquals("t1", local.tripId)

        val newTripId = db.tripDao().getAll().first { it.id != "t1" }.id
        val created = db.packingDao().allForBackup().first { it.id != "p1" }
        assertEquals("新名", created.name)
        assertFalse(created.isDone)
        assertEquals(2, created.sortOrder)
        assertEquals(newTripId, created.tripId)
    }

    @Test
    fun `导入孤儿清单项静默跳过`() = runBlocking {
        db.tripDao().insert(TestDb.trip("t1", "行程A"))
        val backup = BackupFile(
            exportedAt = now,
            trips = listOf(TripDto("t1", "行程A", null, null)),
            packingItems = listOf(
                PackingItemDto("p1", "t1", "有效", 0),
                PackingItemDto("p2", "gone", "孤儿", 1),
            ),
        )
        manager.import(Json { encodeDefaults = true }.encodeToString(backup), keepBoth = false)

        val all = db.packingDao().allForBackup()
        assertEquals(1, all.size)
        assertEquals("有效", all[0].name)
    }

    @Test
    fun `clearAll显式清空物资清单`() = runBlocking {
        db.tripDao().insert(TestDb.trip("t1", "行程A"))
        db.packingDao().insert(PackingItemEntity("p1", "t1", "身份证", false, 0, now, now))

        manager.clearAll()

        assertTrue(db.packingDao().allForBackup().isEmpty())
    }
}
