package com.visualzyzy.chuxingdazi.data.appfunctions

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.tencent.tencentmap.mapsdk.maps.model.LatLng
import com.visualzyzy.chuxingdazi.data.appfunctions.common.AppFunctionPrivateStateCleaner
import com.visualzyzy.chuxingdazi.data.appfunctions.common.ConfirmationBinding
import com.visualzyzy.chuxingdazi.data.appfunctions.common.ConfirmationStore
import com.visualzyzy.chuxingdazi.data.appfunctions.common.InstallIdentity
import com.visualzyzy.chuxingdazi.data.appfunctions.route.RoutePlanStore
import com.visualzyzy.chuxingdazi.data.appfunctions.route.StoredRouteNode
import com.visualzyzy.chuxingdazi.data.appfunctions.route.StoredRouteRequest
import com.visualzyzy.chuxingdazi.data.backup.BackupManager
import com.visualzyzy.chuxingdazi.data.db.ChuxingdaziDatabase
import com.visualzyzy.chuxingdazi.data.db.TestDb
import com.visualzyzy.chuxingdazi.data.db.entity.AppFunctionRequestLedgerEntity
import com.visualzyzy.chuxingdazi.data.db.entity.ListEntity
import com.visualzyzy.chuxingdazi.data.db.entity.PackingItemEntity
import com.visualzyzy.chuxingdazi.data.navi.HandoffLookup
import com.visualzyzy.chuxingdazi.data.navi.NavigationHandoffStore
import com.visualzyzy.chuxingdazi.data.repo.RegionHealer
import com.visualzyzy.chuxingdazi.data.tencent.RouteScheme
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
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

/**
 * 内部状态隔离：
 * - 备份 DTO 只含业务字段，请求账本/确认 token 不进备份；
 * - S13 清空数据同时清掉 ledger 与 confirmation 文件，内置分类保留。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class BackupInternalStateTest {

    private lateinit var context: Context
    private lateinit var db: ChuxingdaziDatabase
    private lateinit var store: ConfirmationStore
    private lateinit var storeFile: File
    private lateinit var manager: BackupManager
    private lateinit var stateDir: File
    private lateinit var routePlanStore: RoutePlanStore
    private lateinit var handoffStore: NavigationHandoffStore

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = TestDb.create()
        storeFile = File(context.cacheDir, "confirmation-${System.nanoTime()}.json")
        store = ConfirmationStore(
            storeFile,
            InstallIdentity.load(File(context.cacheDir, "install-${System.nanoTime()}.json")),
        )
        val healer = RegionHealer(
            db.placeDao(),
            context,
            CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
        )
        stateDir = File(context.cacheDir, "appfunctions-${System.nanoTime()}")
        routePlanStore = RoutePlanStore(stateDir)
        handoffStore = NavigationHandoffStore(stateDir)
        manager = BackupManager(
            db,
            healer,
            store,
            object : AppFunctionPrivateStateCleaner {
                override suspend fun clearHandoffs() {
                    handoffStore.clear()
                }

                override suspend fun clearRoutePlans() {
                    routePlanStore.clear()
                }
            },
        )
    }

    @After
    fun tearDown() {
        if (storeFile.exists()) storeFile.delete()
        stateDir.deleteRecursively()
        TestDb.closeDb(db)
    }

    @Test
    fun `备份正文不含账本与确认 token`() = runBlocking {
        seedBusinessAndInternalState()

        val body = manager.buildBackupJson(exportedAt = 123L)
        val root = Json.parseToJsonElement(body).jsonObject

        assertEquals(
            setOf(
                "format", "version", "exportedAt", "categories", "lists", "places",
                "placeLists", "trips", "tripPlaces", "schedules", "packingItems",
            ),
            root.keys,
        )
        assertTrue(body.contains("西湖"))
        listOf(
            "app_function_request_ledger",
            "request_id",
            "params_digest",
            "result_json",
            "confirmation",
            "confirmationToken",
            "routePlanId",
        ).forEach { forbidden ->
            assertFalse("备份不应包含 $forbidden", body.contains(forbidden))
        }
    }

    @Test
    fun `清空数据一并清掉账本与确认文件`() = runBlocking {
        seedBusinessAndInternalState()
        assertTrue(storeFile.isFile)
        assertEquals(1, db.appFunctionRequestLedgerDao().count())

        manager.clearAll()

        assertEquals(0, db.appFunctionRequestLedgerDao().count())
        assertEquals(0, store.activeCount())
        assertFalse(storeFile.exists())
        assertTrue(db.placeDao().getAll().isEmpty())
        assertTrue(db.tripDao().getAll().isEmpty())
        assertTrue(db.packingDao().allForBackup().isEmpty())
        // 内置分类是种子，不随业务数据清空。
        assertFalse(db.categoryDao().getAll().isEmpty())
    }

    @Test
    fun `清空数据删除路线方案与导航交接且旧句柄不可用`() = runBlocking {
        seedBusinessAndInternalState()
        val plan = routePlanStore.save(request(), listOf(scheme()), emptyList())
        val handoff = handoffStore.create(plan.routePlanId, 0, "TRANSIT", null)
        val planFile = File(stateDir, RoutePlanStore.FILE_NAME)
        val handoffFile = File(stateDir, NavigationHandoffStore.FILE_NAME)
        assertTrue(planFile.isFile)
        assertTrue(handoffFile.isFile)

        manager.clearAll()

        assertFalse(planFile.exists())
        assertFalse(handoffFile.exists())
        assertNull("旧 routePlanId 必须不可用", routePlanStore.load(plan.routePlanId))
        assertEquals(HandoffLookup.NotFound, handoffStore.peek(handoff.handoffId))
    }

    private fun request() = StoredRouteRequest(
        mode = "TRANSIT",
        origin = StoredRouteNode("起点", 30.2561, 120.1428),
        destination = StoredRouteNode("终点", 30.2761, 120.1628),
        wayPoints = emptyList(),
        city = "杭州",
        departureEpochSec = 1_700_000_000L,
    )

    private fun scheme() = RouteScheme(
        durationSec = 600,
        distanceM = 1_000,
        lightNum = null,
        points = listOf(LatLng(30.2561, 120.1428), LatLng(30.2761, 120.1628)),
    )

    private suspend fun seedBusinessAndInternalState() {
        db.listDao().insert(ListEntity("l1", "周末", "#FF8800", 0, 1_600_000_000_000L, 1_600_000_000_000L))
        db.placeDao().insert(TestDb.place("p1", "西湖"))
        db.tripDao().insert(TestDb.trip("t1", "杭州行"))
        db.packingDao().insert(
            PackingItemEntity("k1", "t1", "充电器", false, 0, 1_600_000_000_000L, 1_600_000_000_000L),
        )
        db.appFunctionRequestLedgerDao().insert(
            AppFunctionRequestLedgerEntity(
                id = "ledger-1",
                functionName = "addPlace",
                requestId = "req-1",
                paramsDigest = "a".repeat(64),
                resultJson = """{"placeId":"p1"}""",
                createdAt = 1_600_000_000_000L,
            ),
        )
        store.issue(ConfirmationBinding("removePlaceFromTrip", "t1", "a".repeat(64), mapOf("trip" to 1L)))
    }
}
