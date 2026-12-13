package com.visualzyzy.chuxingdazi.appfunctions

import android.content.Context
import androidx.appfunctions.AppFunctionPermissionRequiredException
import androidx.test.core.app.ApplicationProvider
import com.tencent.tencentmap.mapsdk.maps.model.LatLng
import com.visualzyzy.chuxingdazi.data.appfunctions.common.AppFunctionErrorCode
import com.visualzyzy.chuxingdazi.data.appfunctions.common.AppFunctionFailure
import com.visualzyzy.chuxingdazi.data.appfunctions.domain.ReverseGeocodeGateway
import com.visualzyzy.chuxingdazi.data.appfunctions.model.PlaceRef
import com.visualzyzy.chuxingdazi.data.appfunctions.model.PlanRouteParams
import com.visualzyzy.chuxingdazi.data.appfunctions.route.RouteAppOperations
import com.visualzyzy.chuxingdazi.data.appfunctions.route.RouteLastCitySource
import com.visualzyzy.chuxingdazi.data.appfunctions.route.RoutePlanStore
import com.visualzyzy.chuxingdazi.data.appfunctions.route.RoutePlanningGateway
import com.visualzyzy.chuxingdazi.data.db.ChuxingdaziDatabase
import com.visualzyzy.chuxingdazi.data.db.TestDb
import com.visualzyzy.chuxingdazi.data.db.entity.PlaceEntity
import com.visualzyzy.chuxingdazi.data.prefs.Prefs
import com.visualzyzy.chuxingdazi.data.repo.PlaceRepository
import com.visualzyzy.chuxingdazi.data.repo.PlaceRepositoryImpl
import com.visualzyzy.chuxingdazi.data.tencent.GeoCoderService
import com.visualzyzy.chuxingdazi.data.tencent.RoutePlanException
import com.visualzyzy.chuxingdazi.data.tencent.RouteScheme
import com.visualzyzy.chuxingdazi.data.tencent.RouteStepInfo
import com.visualzyzy.chuxingdazi.data.tencent.RouteStepKind
import com.visualzyzy.chuxingdazi.data.tencent.TravelMode
import java.io.File
import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

/**
 * 路线域 `planRoute`：模式/坐标/途经点校验、点位现场读取、公交城市五级解析、出发时刻边界、
 * 方案摘要与警示、落盘可读回、无 Key 门与失败映射。
 *
 * 算路与逆地理全部用假网关，单测不连腾讯；点位用真实内存库。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class RouteAppOperationsTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var db: ChuxingdaziDatabase
    private lateinit var placeRepository: PlaceRepository
    private lateinit var gateway: FakeRouteGateway
    private lateinit var reverse: FakeReverseGateway
    private lateinit var storeDir: File
    private lateinit var store: RoutePlanStore
    private lateinit var ops: RouteAppOperations

    private var lastCity: String? = null
    private val lastCitySource = RouteLastCitySource { lastCity }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = TestDb.create()
        placeRepository = PlaceRepositoryImpl(
            db,
            db.placeDao(),
            db.placeListDao(),
            db.tripPlaceDao(),
            db.scheduleDao(),
            db.trafficLegDao(),
        )
        gateway = FakeRouteGateway()
        reverse = FakeReverseGateway()
        storeDir = File(tmp.newFolder(), "appfunctions")
        store = RoutePlanStore(dir = storeDir, clock = { NOW })
        ops = RouteAppOperations(
            placeRepository = placeRepository,
            routeGateway = gateway,
            reverseGeocodeGateway = reverse,
            lastCitySource = lastCitySource,
            store = store,
        )
    }

    @After
    fun tearDown() {
        TestDb.closeDb(db)
    }

    // ---------------- 基础模式 ----------------

    @Test
    fun `planRoute 驾车按全国口径算路且不查询城市`() = runBlocking {
        val origin = insertPlace("p-drive", "西湖", city = "杭州")
        gateway.result = listOf(drivingScheme())

        val result = ops.planRoute(
            params(
                mode = "DRIVING",
                origin = PlaceRef(origin.id, null, null),
                destination = PlaceRef(null, 30.2, 120.2),
            ),
        )

        assertEquals("DRIVING", result.mode)
        assertEquals(1, result.schemes.size)
        assertEquals("全国", gateway.calls.single().city)
        assertNull(gateway.calls.single().departureEpochSec)
        assertEquals(0, reverse.calls)
        assertTrue(result.routePlanId.isNotBlank())
        assertEquals(NOW + RoutePlanStore.TTL_MS, result.expiresAt.toEpochMilli())
    }

    @Test
    fun `planRoute 骑行模式大小写不敏感且对外为 BIKING`() = runBlocking {
        val origin = insertPlace("p-bike", "起点", city = "杭州")
        gateway.result = listOf(drivingScheme(kind = RouteStepKind.BIKE))

        val result = ops.planRoute(
            params("biking", PlaceRef(origin.id, null, null), PlaceRef(null, 30.2, 120.2)),
        )

        assertEquals("BIKING", result.mode)
        assertEquals(TravelMode.BIKING, gateway.calls.single().mode)
        assertEquals("BIKE", result.schemes.single().steps.single().kind)
    }

    @Test
    fun `planRoute 步行忽略出发时刻`() = runBlocking {
        val origin = insertPlace("p-walk", "起点", city = "杭州")
        gateway.result = listOf(drivingScheme(kind = RouteStepKind.WALK))

        val result = ops.planRoute(
            params(
                mode = "WALKING",
                origin = PlaceRef(origin.id, null, null),
                destination = PlaceRef(null, 30.2, 120.2),
                departureAt = Instant.ofEpochSecond(1_700_000_000),
            ),
        )

        assertEquals("WALKING", result.mode)
        assertNull(gateway.calls.single().departureEpochSec)
    }

    @Test
    fun `planRoute 拒绝 RIDING 等非法模式`() = runBlocking {
        val failure = failureOf {
            ops.planRoute(
                params("RIDING", PlaceRef(null, 30.1, 120.1), PlaceRef(null, 30.2, 120.2)),
            )
        }
        assertEquals(AppFunctionErrorCode.INVALID_ARGUMENT, failure.code)
        assertTrue(gateway.calls.isEmpty())
    }

    @Test
    fun `planRoute 模式缺失或空白时拒绝`() = runBlocking {
        assertEquals(
            AppFunctionErrorCode.INVALID_ARGUMENT,
            failureOf {
                ops.planRoute(params(null, PlaceRef(null, 30.1, 120.1), PlaceRef(null, 30.2, 120.2)))
            }.code,
        )
        assertEquals(
            AppFunctionErrorCode.INVALID_ARGUMENT,
            failureOf {
                ops.planRoute(params("  ", PlaceRef(null, 30.1, 120.1), PlaceRef(null, 30.2, 120.2)))
            }.code,
        )
    }

    // ---------------- 途经点 ----------------

    @Test
    fun `planRoute 途经点超过 15 个立即拒绝且不读点位`() = runBlocking {
        val wayPoints = (1..16).map { PlaceRef("ghost-$it", null, null) }

        val failure = failureOf {
            ops.planRoute(
                params(
                    mode = "DRIVING",
                    origin = PlaceRef(null, 30.1, 120.1),
                    destination = PlaceRef(null, 30.2, 120.2),
                    wayPoints = wayPoints,
                ),
            )
        }

        // 若是先解析点位会先报 ElementNotFound；这里必须是数量上限。
        assertEquals(AppFunctionErrorCode.LIMIT_EXCEEDED, failure.code)
        assertTrue(gateway.calls.isEmpty())
    }

    @Test
    fun `planRoute 恰好 15 个途经点可正常算路`() = runBlocking {
        val wayPoints = (0 until 15).map { PlaceRef(null, 30.10 + it * 0.001, 120.10) }
        gateway.result = listOf(drivingScheme())

        ops.planRoute(
            params(
                mode = "DRIVING",
                origin = PlaceRef(null, 30.1, 120.1),
                destination = PlaceRef(null, 30.2, 120.2),
                wayPoints = wayPoints,
            ),
        )

        assertEquals(15, gateway.calls.single().wayPoints.size)
    }

    // ---------------- 坐标与 PlaceRef ----------------

    @Test
    fun `planRoute 坐标缺失或不成对时拒绝`() = runBlocking {
        assertEquals(
            AppFunctionErrorCode.INVALID_ARGUMENT,
            failureOf {
                ops.planRoute(params("DRIVING", PlaceRef(null, 30.1, null), PlaceRef(null, 30.2, 120.2)))
            }.code,
        )
        assertEquals(
            AppFunctionErrorCode.INVALID_ARGUMENT,
            failureOf {
                ops.planRoute(params("DRIVING", PlaceRef(null, null, 120.1), PlaceRef(null, 30.2, 120.2)))
            }.code,
        )
        assertEquals(
            AppFunctionErrorCode.INVALID_ARGUMENT,
            failureOf {
                ops.planRoute(params("DRIVING", PlaceRef(null, null, null), PlaceRef(null, 30.2, 120.2)))
            }.code,
        )
    }

    @Test
    fun `planRoute 坐标越界或非有限数时拒绝`() = runBlocking {
        assertEquals(
            AppFunctionErrorCode.INVALID_ARGUMENT,
            failureOf {
                ops.planRoute(params("DRIVING", PlaceRef(null, 90.1, 120.1), PlaceRef(null, 30.2, 120.2)))
            }.code,
        )
        assertEquals(
            AppFunctionErrorCode.INVALID_ARGUMENT,
            failureOf {
                ops.planRoute(params("DRIVING", PlaceRef(null, 30.1, -180.1), PlaceRef(null, 30.2, 120.2)))
            }.code,
        )
        assertEquals(
            AppFunctionErrorCode.INVALID_ARGUMENT,
            failureOf {
                ops.planRoute(
                    params("DRIVING", PlaceRef(null, Double.NaN, 120.1), PlaceRef(null, 30.2, 120.2)),
                )
            }.code,
        )
    }

    @Test
    fun `planRoute 终点缺失时拒绝`() = runBlocking {
        assertEquals(
            AppFunctionErrorCode.INVALID_ARGUMENT,
            failureOf { ops.planRoute(params("DRIVING", PlaceRef(null, 30.1, 120.1), null)) }.code,
        )
    }

    @Test
    fun `planRoute 起点 placeId 不存在时报不存在`() = runBlocking {
        val failure = failureOf {
            ops.planRoute(params("DRIVING", PlaceRef("missing", null, null), PlaceRef(null, 30.2, 120.2)))
        }
        assertEquals(AppFunctionErrorCode.ELEMENT_NOT_FOUND, failure.code)
        assertTrue(gateway.calls.isEmpty())
    }

    @Test
    fun `planRoute placeId 与坐标同时提供时拒绝`() = runBlocking {
        val place = insertPlace("p-both", "点位", city = "杭州")
        val failure = failureOf {
            ops.planRoute(params("DRIVING", PlaceRef(place.id, 30.1, 120.1), PlaceRef(null, 30.2, 120.2)))
        }
        assertEquals(AppFunctionErrorCode.INVALID_ARGUMENT, failure.code)
    }

    @Test
    fun `planRoute 起点 placeId 现场读取坐标与名称`() = runBlocking {
        val origin = insertPlace("p-live", "断桥", lat = 30.2591, lng = 120.1489, city = "杭州")
        gateway.result = listOf(drivingScheme())

        val result = ops.planRoute(
            params("DRIVING", PlaceRef(origin.id, null, null), PlaceRef(null, 30.2, 120.2)),
        )

        val call = gateway.calls.single()
        assertEquals(30.2591, call.origin.latitude, 1e-9)
        assertEquals(120.1489, call.origin.longitude, 1e-9)
        val stored = requireNotNull(store.load(result.routePlanId))
        assertEquals("断桥", stored.request.origin.name)
        assertEquals(30.2591, stored.request.origin.lat, 1e-9)
    }

    // ---------------- 公交城市解析 ----------------

    @Test
    fun `planRoute 公交城市优先取显式 city`() = runBlocking {
        val origin = insertPlace("p-city-a", "起点", city = "杭州")
        lastCity = "上海"
        reverse.info = info("南京")
        gateway.result = listOf(transitScheme())

        ops.planRoute(
            params(
                mode = "TRANSIT",
                origin = PlaceRef(origin.id, null, null),
                destination = PlaceRef(null, 30.2, 120.2),
                city = "宁波",
            ),
        )

        assertEquals("宁波", gateway.calls.single().city)
        assertEquals(0, reverse.calls)
    }

    @Test
    fun `planRoute 公交城市其次取起点已存点位 city`() = runBlocking {
        val origin = insertPlace("p-city-b", "起点", city = "杭州")
        lastCity = "上海"
        reverse.info = info("南京")
        gateway.result = listOf(transitScheme())

        ops.planRoute(
            params(
                mode = "TRANSIT",
                origin = PlaceRef(origin.id, null, null),
                destination = PlaceRef(null, 30.2, 120.2),
                city = "   ",
            ),
        )

        assertEquals("杭州", gateway.calls.single().city)
        assertEquals(0, reverse.calls)
    }

    @Test
    fun `planRoute 公交城市第三取上次使用城市`() = runBlocking {
        lastCity = "上海"
        reverse.info = info("南京")
        gateway.result = listOf(transitScheme())

        ops.planRoute(
            params(
                mode = "TRANSIT",
                origin = PlaceRef(null, 30.1, 120.1),
                destination = PlaceRef(null, 30.2, 120.2),
            ),
        )

        assertEquals("上海", gateway.calls.single().city)
        assertEquals(0, reverse.calls)
    }

    @Test
    fun `planRoute 公交城市第四对起点逆地理取 city`() = runBlocking {
        lastCity = null
        reverse.info = info("南京")
        gateway.result = listOf(transitScheme())

        ops.planRoute(
            params(
                mode = "TRANSIT",
                origin = PlaceRef(null, 30.1, 120.1),
                destination = PlaceRef(null, 30.2, 120.2),
            ),
        )

        assertEquals("南京", gateway.calls.single().city)
        assertEquals(1, reverse.calls)
    }

    @Test
    fun `planRoute 公交城市五级都拿不到时索取 city`() = runBlocking {
        lastCity = null
        reverse.info = null
        gateway.result = listOf(transitScheme())

        val failure = failureOf {
            ops.planRoute(
                params(
                    mode = "TRANSIT",
                    origin = PlaceRef(null, 30.1, 120.1),
                    destination = PlaceRef(null, 30.2, 120.2),
                ),
            )
        }

        assertEquals(AppFunctionErrorCode.INVALID_ARGUMENT, failure.code)
        assertTrue(failure.message.contains("city"))
        assertTrue(gateway.calls.isEmpty())
    }

    @Test
    fun `planRoute 公交逆地理失败时继续索取 city`() = runBlocking {
        lastCity = null
        reverse.error = IllegalStateException("network down")

        val failure = failureOf {
            ops.planRoute(
                params(
                    mode = "TRANSIT",
                    origin = PlaceRef(null, 30.1, 120.1),
                    destination = PlaceRef(null, 30.2, 120.2),
                ),
            )
        }

        assertEquals(AppFunctionErrorCode.INVALID_ARGUMENT, failure.code)
        assertTrue(gateway.calls.isEmpty())
    }

    @Test
    fun `planRoute 公交起点逆地理超时按拿不到处理继续索取 city`() = runTest {
        lastCity = null
        reverse.neverRespond = true

        val failure = failureOf {
            ops.planRoute(
                params(
                    mode = "TRANSIT",
                    origin = PlaceRef(null, 30.1, 120.1),
                    destination = PlaceRef(null, 30.2, 120.2),
                ),
            )
        }

        assertEquals(AppFunctionErrorCode.INVALID_ARGUMENT, failure.code)
        assertTrue(failure.message.contains("city"))
        assertTrue(gateway.calls.isEmpty())
        assertEquals(1, reverse.calls)
    }

    @Test
    fun `planRoute 公交起点逆地理时外部取消原样上抛`() = runTest {
        lastCity = null
        reverse.neverRespond = true

        val result = withTimeoutOrNull(100L) {
            ops.planRoute(
                params(
                    mode = "TRANSIT",
                    origin = PlaceRef(null, 30.1, 120.1),
                    destination = PlaceRef(null, 30.2, 120.2),
                ),
            )
        }

        assertNull(result)
        assertTrue(gateway.calls.isEmpty())
    }

    @Test
    fun `planRoute 公交把出发时刻转成秒级时间戳`() = runBlocking {
        gateway.result = listOf(transitScheme())
        val departure = Instant.ofEpochSecond(1_700_000_123, 456_000_000)

        ops.planRoute(
            params(
                mode = "TRANSIT",
                origin = PlaceRef(null, 30.1, 120.1),
                destination = PlaceRef(null, 30.2, 120.2),
                city = "杭州",
                departureAt = departure,
            ),
        )

        assertEquals(1_700_000_123L, gateway.calls.single().departureEpochSec)
    }

    // ---------------- 方案摘要 ----------------

    @Test
    fun `planRoute 公交无途经点最多返回 3 个方案摘要`() = runBlocking {
        gateway.result = (0 until 4).map { transitScheme(durationSec = 100 + it) }

        val result = ops.planRoute(
            params(
                mode = "TRANSIT",
                origin = PlaceRef(null, 30.1, 120.1),
                destination = PlaceRef(null, 30.2, 120.2),
                city = "杭州",
            ),
        )

        assertEquals(3, result.schemes.size)
        assertEquals(listOf(0, 1, 2), result.schemes.map { it.schemeIndex })
    }

    @Test
    fun `planRoute 非公交只返回 1 个方案摘要`() = runBlocking {
        gateway.result = listOf(drivingScheme(), drivingScheme(durationSec = 999))

        val result = ops.planRoute(
            params("DRIVING", PlaceRef(null, 30.1, 120.1), PlaceRef(null, 30.2, 120.2)),
        )

        assertEquals(1, result.schemes.size)
    }

    @Test
    fun `planRoute 公交断链与降级写入 warnings`() = runBlocking {
        gateway.result = listOf(
            transitScheme(
                failures = listOf(1),
                steps = listOf(
                    walkStep(degraded = true),
                    busStep(runningStatus = 301),
                ),
            ),
        )

        val result = ops.planRoute(
            params(
                mode = "TRANSIT",
                origin = PlaceRef(null, 30.1, 120.1),
                destination = PlaceRef(null, 30.2, 120.2),
                city = "杭州",
            ),
        )

        val joined = result.warnings.joinToString(" | ")
        assertTrue(joined.contains("第 2 段"))
        assertTrue(joined.contains("断链"))
        assertTrue(joined.contains("错过末班车"))
    }

    @Test
    fun `planRoute 非公交不产生公交警示`() = runBlocking {
        gateway.result = listOf(drivingScheme())

        val result = ops.planRoute(
            params("DRIVING", PlaceRef(null, 30.1, 120.1), PlaceRef(null, 30.2, 120.2)),
        )

        assertTrue(result.warnings.isEmpty())
    }

    @Test
    fun `planRoute 票价汇总与段字段映射`() = runBlocking {
        gateway.result = listOf(
            transitScheme(
                steps = listOf(
                    busStep(
                        lineTitle = "A",
                        mergedTitles = listOf("A", "B"),
                        fareYuan = 2.5,
                        boardExit = "G口",
                    ),
                    busStep(lineTitle = "C", fareYuan = 1.0, alightExit = "F口", runningStatus = 302),
                ),
            ),
        )

        val result = ops.planRoute(
            params(
                mode = "TRANSIT",
                origin = PlaceRef(null, 30.1, 120.1),
                destination = PlaceRef(null, 30.2, 120.2),
                city = "杭州",
            ),
        )

        val scheme = result.schemes.single()
        assertEquals(3.5, scheme.fareYuan!!, 1e-9)
        val first = scheme.steps[0]
        assertEquals("A/B", first.lineTitle)
        assertEquals("G口", first.boardExit)
        assertEquals("NORMAL", first.runningStatus)
        val second = scheme.steps[1]
        assertEquals("F口", second.alightExit)
        assertEquals("NOT_STARTED", second.runningStatus)
    }

    @Test
    fun `planRoute 返回模型不含坐标几何但存储保留完整方案`() = runBlocking {
        gateway.result = listOf(drivingScheme())

        val result = ops.planRoute(
            params("DRIVING", PlaceRef(null, 30.1, 120.1), PlaceRef(null, 30.2, 120.2)),
        )

        val forbidden = setOf("points", "polyline", "geometry", "trajectory")
        listOf(
            com.visualzyzy.chuxingdazi.data.appfunctions.model.RouteStepSummary::class.java,
            com.visualzyzy.chuxingdazi.data.appfunctions.model.RouteSchemeSummary::class.java,
            com.visualzyzy.chuxingdazi.data.appfunctions.model.RoutePlanResult::class.java,
        ).forEach { type ->
            type.declaredFields.map { it.name }.forEach { name ->
                assertFalse("${type.simpleName}.$name 不应暴露几何", name in forbidden)
            }
        }

        val stored = requireNotNull(store.load(result.routePlanId))
        assertTrue(stored.schemes.single().points.isNotEmpty())
        assertEquals("DRIVING", stored.request.mode)
    }

    @Test
    fun `planRoute 落盘请求保存规范化后的端点与途经点`() = runBlocking {
        val origin = insertPlace("p-store", "断桥", city = "杭州")
        gateway.result = listOf(drivingScheme())

        val result = ops.planRoute(
            params(
                mode = "DRIVING",
                origin = PlaceRef(origin.id, null, null),
                destination = PlaceRef(null, 30.2, 120.2),
                wayPoints = listOf(PlaceRef(null, 30.15, 120.15)),
            ),
        )

        val stored = requireNotNull(store.load(result.routePlanId))
        assertEquals("断桥", stored.request.origin.name)
        assertEquals("30.15000,120.15000", stored.request.wayPoints.single().name)
        assertEquals(30.2, stored.request.destination.lat, 1e-9)
        assertEquals("全国", stored.request.city)
        assertNull(stored.request.departureEpochSec)
    }

    // ---------------- 清空竞态 ----------------

    @Test
    fun `planRoute 算路挂起期间清空数据后不落盘并返回不存在`() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        gateway.result = listOf(drivingScheme())
        gateway.onPlan = {
            entered.complete(Unit)
            release.await()
        }

        val pending = async(Dispatchers.Default) {
            failureOf {
                ops.planRoute(
                    params("DRIVING", PlaceRef(null, 30.1, 120.1), PlaceRef(null, 30.2, 120.2)),
                )
            }
        }
        entered.await()
        store.clear()
        release.complete(Unit)
        val failure = pending.await()

        assertEquals(AppFunctionErrorCode.ELEMENT_NOT_FOUND, failure.code)
        assertTrue(failure.message.contains("清空"))
        assertFalse(
            "清空后不得把旧世代方案写入私有存储",
            File(storeDir, RoutePlanStore.FILE_NAME).exists(),
        )
        assertNull(store.load("any"))
    }

    // ---------------- 失败与 Key 门 ----------------

    @Test
    fun `planRoute 算路回调挂起超时返回内部错误`() = runTest {
        gateway.onPlan = { awaitCancellation() }

        val failure = failureOf {
            ops.planRoute(
                params("DRIVING", PlaceRef(null, 30.1, 120.1), PlaceRef(null, 30.2, 120.2)),
            )
        }

        assertEquals(AppFunctionErrorCode.INTERNAL, failure.code)
        assertTrue(failure.message.contains("超时"))
    }

    @Test
    fun `planRoute 算路异常映射为 AppUnknown 并保留 SDK 原因`() = runBlocking {
        gateway.error = RoutePlanException("算路失败", "373 起终点距离超长")

        val failure = failureOf {
            ops.planRoute(params("DRIVING", PlaceRef(null, 30.1, 120.1), PlaceRef(null, 90.0, 120.2)))
        }

        assertEquals(AppFunctionErrorCode.INTERNAL, failure.code)
        assertTrue(failure.message.contains("373"))
    }

    @Test
    fun `planRoute 空方案映射为 AppUnknown 而不是空结果`() = runBlocking {
        gateway.result = emptyList()

        val failure = failureOf {
            ops.planRoute(params("DRIVING", PlaceRef(null, 30.1, 120.1), PlaceRef(null, 30.2, 120.2)))
        }

        assertEquals(AppFunctionErrorCode.INTERNAL, failure.code)
    }

    @Test
    fun `planRoute 无 Key 时入口 Key 门返回 PermissionRequired`() = runBlocking {
        Prefs.setSdkKey(context, "")
        try {
            AppFunctionEntryGuards.requireSdkKey(context)
            fail("应抛出 PermissionRequired")
        } catch (_: AppFunctionPermissionRequiredException) {
        } finally {
            Prefs.setSdkKey(context, "test-key")
        }
    }

    // ---------------- 工具 ----------------

    private suspend fun insertPlace(
        id: String,
        name: String,
        lat: Double = 30.2561,
        lng: Double = 120.1428,
        city: String? = null,
    ): PlaceEntity {
        val entity = PlaceEntity(
            id = id,
            name = name,
            address = null,
            lat = lat,
            lng = lng,
            categoryId = "other",
            iconKey = null,
            color = null,
            note = null,
            source = PlaceEntity.SOURCE_MANUAL,
            poiUid = null,
            province = "浙江省",
            city = city,
            visited = false,
            visitedAt = null,
            createdAt = NOW,
            updatedAt = NOW,
        )
        return placeRepository.add(entity)
    }

    private fun params(
        mode: String?,
        origin: PlaceRef?,
        destination: PlaceRef?,
        wayPoints: List<PlaceRef>? = null,
        city: String? = null,
        departureAt: Instant? = null,
    ) = PlanRouteParams(
        mode = mode,
        origin = origin,
        destination = destination,
        wayPoints = wayPoints,
        city = city,
        departureAt = departureAt,
    )

    private fun info(city: String) = GeoCoderService.ReverseGeocodeInfo(
        address = "地址",
        semantic = "语义化地址",
        poiName = null,
        province = "省",
        city = city,
        district = "区",
    )

    private fun step(
        kind: RouteStepKind,
        lineTitle: String? = null,
        directionText: String? = null,
        stationCount: Int? = null,
        boardName: String? = null,
        alightName: String? = null,
        boardExit: String? = null,
        alightExit: String? = null,
        fareYuan: Double? = null,
        degraded: Boolean = false,
        runningStatus: Int? = null,
        mergedTitles: List<String> = emptyList(),
    ) = RouteStepInfo(
        kind = kind,
        lineTitle = lineTitle,
        directionText = directionText,
        stationCount = stationCount,
        boardName = boardName,
        alightName = alightName,
        boardLoc = null,
        alightLoc = null,
        instruction = null,
        roadName = null,
        fareYuan = fareYuan,
        distanceM = 120,
        durationSec = 60,
        points = listOf(LatLng(30.1, 120.1), LatLng(30.2, 120.2)),
        degraded = degraded,
        runningStatus = runningStatus,
        mergedTitles = mergedTitles,
        boardExit = boardExit,
        alightExit = alightExit,
    )

    private fun walkStep(degraded: Boolean = false) = step(RouteStepKind.WALK, degraded = degraded)

    private fun busStep(
        lineTitle: String? = "685路",
        mergedTitles: List<String> = emptyList(),
        fareYuan: Double? = null,
        boardExit: String? = null,
        alightExit: String? = null,
        runningStatus: Int? = 300,
    ) = step(
        kind = RouteStepKind.BUS,
        lineTitle = lineTitle,
        directionText = "方向",
        stationCount = 5,
        boardName = "上车站",
        alightName = "下车站",
        boardExit = boardExit,
        alightExit = alightExit,
        fareYuan = fareYuan,
        runningStatus = runningStatus,
        mergedTitles = mergedTitles,
    )

    private fun drivingScheme(
        durationSec: Int = 600,
        kind: RouteStepKind = RouteStepKind.DRIVE,
    ) = RouteScheme(
        durationSec = durationSec,
        distanceM = 1_000,
        lightNum = 3,
        points = listOf(LatLng(30.1, 120.1), LatLng(30.2, 120.2)),
        steps = listOf(step(kind)),
    )

    private fun transitScheme(
        durationSec: Int = 600,
        failures: List<Int> = emptyList(),
        steps: List<RouteStepInfo> = listOf(walkStep(), busStep(fareYuan = 2.0)),
    ) = RouteScheme(
        durationSec = durationSec,
        distanceM = 1_200,
        lightNum = null,
        points = listOf(LatLng(30.1, 120.1), LatLng(30.2, 120.2)),
        steps = steps,
        transitLegFailures = failures,
    )

    private class GatewayCall(
        val mode: TravelMode,
        val origin: LatLng,
        val destination: LatLng,
        val wayPoints: List<LatLng>,
        val city: String,
        val departureEpochSec: Long?,
    )

    private class FakeRouteGateway : RoutePlanningGateway {
        var result: List<RouteScheme> = listOf()
        var error: Exception? = null
        val calls = mutableListOf<GatewayCall>()
        var onPlan: (suspend () -> Unit)? = null

        override suspend fun plan(
            mode: TravelMode,
            origin: LatLng,
            destination: LatLng,
            wayPoints: List<LatLng>,
            city: String,
            departureEpochSec: Long?,
        ): List<RouteScheme> {
            calls += GatewayCall(mode, origin, destination, wayPoints, city, departureEpochSec)
            error?.let { throw it }
            onPlan?.invoke()
            return result
        }
    }

    private class FakeReverseGateway : ReverseGeocodeGateway {
        var info: GeoCoderService.ReverseGeocodeInfo? = null
        var error: Exception? = null
        var neverRespond: Boolean = false
        var calls = 0

        override suspend fun reverse(lat: Double, lng: Double): GeoCoderService.ReverseGeocodeInfo? {
            calls += 1
            if (neverRespond) awaitCancellation()
            error?.let { throw it }
            return info
        }
    }

    /** 捕获内部领域异常，断言错误码与消息。 */
    private inline fun failureOf(block: () -> Unit): AppFunctionFailure {
        try {
            block()
        } catch (failure: AppFunctionFailure) {
            return failure
        }
        fail("应抛出 AppFunctionFailure")
        throw AssertionError("unreachable")
    }

    private companion object {
        const val NOW = 1_700_000_000_000L
    }
}
