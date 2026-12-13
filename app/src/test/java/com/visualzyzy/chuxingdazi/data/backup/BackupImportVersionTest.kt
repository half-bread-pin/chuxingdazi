package com.visualzyzy.chuxingdazi.data.backup

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.visualzyzy.chuxingdazi.data.appfunctions.common.AppFunctionPrivateStateCleaner
import com.visualzyzy.chuxingdazi.data.appfunctions.common.ConfirmationStore
import com.visualzyzy.chuxingdazi.data.appfunctions.common.InstallIdentity
import com.visualzyzy.chuxingdazi.data.db.ChuxingdaziDatabase
import com.visualzyzy.chuxingdazi.data.db.TestDb
import com.visualzyzy.chuxingdazi.data.db.entity.CategoryEntity
import com.visualzyzy.chuxingdazi.data.db.entity.ListEntity
import com.visualzyzy.chuxingdazi.data.db.entity.PackingItemEntity
import com.visualzyzy.chuxingdazi.data.db.entity.ScheduleEntity
import com.visualzyzy.chuxingdazi.data.db.entity.TripEntity
import com.visualzyzy.chuxingdazi.data.repo.RegionHealer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

/** 备份导入覆盖同 id 行时版本按单调规则推进，不回退或停在同一毫秒。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class BackupImportVersionTest {

    private lateinit var db: ChuxingdaziDatabase
    private lateinit var manager: BackupManager

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = TestDb.create()
        manager = BackupManager(
            db,
            RegionHealer(db.placeDao(), context, CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)),
            ConfirmationStore(
                java.io.File(context.cacheDir, "confirmation-${System.nanoTime()}.json"),
                InstallIdentity.load(java.io.File(context.cacheDir, "install-${System.nanoTime()}.json")),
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
    fun `覆盖导入所有实体版本都单调推进`() = runBlocking {
        val future = System.currentTimeMillis() + 86_400_000L
        db.categoryDao().insert(
            CategoryEntity("cat1", "咖啡", "other_point", "#111111", 0, false, "[]", future, future),
        )
        db.listDao().insert(ListEntity("list1", "清单", null, 0, future, future))
        db.placeDao().insert(TestDb.place("place1", "西湖", "cat1").copy(updatedAt = future))
        db.tripDao().insert(TripEntity("trip1", "杭州行", null, null, future, future))
        db.scheduleDao().insert(
            ScheduleEntity("sched1", "trip1", "place1", "2026-10-01", 540, 600, 0, future, future),
        )
        db.packingDao().insert(
            PackingItemEntity("pack1", "trip1", "充电器", false, 0, future, future),
        )

        val backup = BackupFile(
            exportedAt = future,
            categories = listOf(CategoryDto("cat1", "咖啡", "other_point", "#222222")),
            lists = listOf(ListDto("list1", "清单", "#333333", 0)),
            places = listOf(
                PlaceDto("place1", "西湖", null, 30.2561, 120.1428, "cat1"),
            ),
            trips = listOf(TripDto("trip1", "杭州行", null, null)),
            schedules = listOf(ScheduleDto("sched1", "trip1", "place1", "2026-10-01", 540, 630)),
            packingItems = listOf(PackingItemDto("pack1", "trip1", "充电器", 1)),
        )

        manager.import(Json.encodeToString(backup), keepBoth = false)

        assertEquals(future + 1, db.categoryDao().getById("cat1")!!.updatedAt)
        assertEquals(future + 1, db.listDao().getById("list1")!!.updatedAt)
        assertEquals(future + 1, db.placeDao().getById("place1")!!.updatedAt)
        assertEquals(future + 1, db.tripDao().getById("trip1")!!.updatedAt)
        assertEquals(future + 1, db.scheduleDao().getById("sched1")!!.updatedAt)
        assertEquals(future + 1, db.packingDao().getById("pack1")!!.updatedAt)
    }
}
