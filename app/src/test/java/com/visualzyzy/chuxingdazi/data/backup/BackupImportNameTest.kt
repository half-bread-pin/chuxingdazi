package com.visualzyzy.chuxingdazi.data.backup

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.visualzyzy.chuxingdazi.data.db.ChuxingdaziDatabase
import com.visualzyzy.chuxingdazi.data.db.TestDb
import com.visualzyzy.chuxingdazi.data.db.entity.CategoryEntity
import com.visualzyzy.chuxingdazi.data.db.entity.ListEntity
import com.visualzyzy.chuxingdazi.data.appfunctions.common.AppFunctionPrivateStateCleaner
import com.visualzyzy.chuxingdazi.data.appfunctions.common.ConfirmationStore
import com.visualzyzy.chuxingdazi.data.appfunctions.common.InstallIdentity
import com.visualzyzy.chuxingdazi.data.repo.RegionHealer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

/**
 * 导入重名（分类/清单 UNIQUE(name)）：同一批备份里多个同名条目、以及覆盖分支改名，
 * 都必须从 (2)、(3)… 顺延，且同一次导入内新起的名字相互错开，不能撞唯一索引整单回滚。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class BackupImportNameTest {

    private lateinit var db: ChuxingdaziDatabase
    private lateinit var manager: BackupManager
    private val now = System.currentTimeMillis()

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = TestDb.create()
        val healer = RegionHealer(db.placeDao(), context, CoroutineScope(SupervisorJob() + Dispatchers.Unconfined))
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
    fun `同批两条同名分类与清单依次顺延`() = runTest {
        db.categoryDao().insert(
            CategoryEntity("local-weekend", "周末", "other_point", "#888888", 0, false, "[]", now, now),
        )
        db.listDao().insert(ListEntity("local-list", "清单A", null, 0, now, now))

        val backup = BackupFile(
            exportedAt = now,
            categories = listOf(
                CategoryDto("c1", "周末", "other_point", "#111111"),
                CategoryDto("c2", "周末", "other_point", "#222222"),
            ),
            lists = listOf(
                ListDto("l1", "清单A", null),
                ListDto("l2", "清单A", null),
            ),
        )
        manager.import(Json.encodeToString(backup), keepBoth = false)

        val catNames = db.categoryDao().getAll().map { it.name }
        assertTrue(catNames.containsAll(listOf("周末", "周末(2)", "周末(3)")))
        val listNames = db.listDao().getAll().map { it.name }
        assertTrue(listNames.containsAll(listOf("清单A", "清单A(2)", "清单A(3)")))
    }

    @Test
    fun `覆盖分支改名同样查重`() = runTest {
        db.categoryDao().insert(
            CategoryEntity("a", "周末", "other_point", "#888888", 0, false, "[]", now, now),
        )
        db.categoryDao().insert(
            CategoryEntity("b", "出差", "other_point", "#888888", 0, false, "[]", now, now),
        )
        db.listDao().insert(ListEntity("la", "清单A", null, 0, now, now))
        db.listDao().insert(ListEntity("lb", "清单B", null, 0, now, now))

        val backup = BackupFile(
            exportedAt = now,
            categories = listOf(CategoryDto("b", "周末", "other_point", "#111111")),
            lists = listOf(ListDto("lb", "清单A", null)),
        )
        manager.import(Json.encodeToString(backup), keepBoth = false)

        assertEquals("周末(2)", db.categoryDao().getById("b")?.name)
        assertEquals("清单A(2)", db.listDao().getById("lb")?.name)
    }

    @Test
    fun `内置分类覆盖遇到同名自定义分类不整单回滚`() = runTest {
        // 本地内置「景点」被改名为「风景」，用户又建了一个自定义分类占住「景点」
        val sight = db.categoryDao().getById("sight")!!
        db.categoryDao().update(sight.copy(name = "风景"))
        db.categoryDao().insert(
            CategoryEntity("local-custom", "景点", "other_point", "#888888", 1, false, "[]", now, now),
        )

        val backup = BackupFile(
            exportedAt = now,
            categories = listOf(
                CategoryDto("sight", "景点", "travel_mountain", "#2E9E6B", isBuiltin = 1),
            ),
        )
        manager.import(Json.encodeToString(backup), keepBoth = false)

        assertEquals("内置分类顺延改名，不撞 UNIQUE(name)", "景点(2)", db.categoryDao().getById("sight")?.name)
        assertEquals("占名的自定义分类保持原名", "景点", db.categoryDao().getById("local-custom")?.name)
    }

    @Test
    fun `内置分类补种遇到同名自定义分类不回滚`() = runTest {
        // 清掉种子的内置「景点」，让导入走「本地缺失 → 补种」分支
        db.categoryDao().delete(db.categoryDao().getById("sight")!!)
        db.categoryDao().insert(
            CategoryEntity("local-custom", "景点", "other_point", "#888888", 0, false, "[]", now, now),
        )

        val backup = BackupFile(
            exportedAt = now,
            categories = listOf(
                CategoryDto("sight", "景点", "travel_mountain", "#2E9E6B", isBuiltin = 1),
            ),
        )
        manager.import(Json.encodeToString(backup), keepBoth = false)

        assertEquals("景点(2)", db.categoryDao().getById("sight")?.name)
    }
}
