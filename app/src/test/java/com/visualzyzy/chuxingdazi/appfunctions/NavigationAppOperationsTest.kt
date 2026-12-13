package com.visualzyzy.chuxingdazi.appfunctions

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.tencent.tencentmap.mapsdk.maps.model.LatLng
import com.visualzyzy.chuxingdazi.data.appfunctions.common.AppFunctionErrorCode
import com.visualzyzy.chuxingdazi.data.appfunctions.common.AppFunctionFailure
import com.visualzyzy.chuxingdazi.data.appfunctions.common.ConfirmationStore
import com.visualzyzy.chuxingdazi.data.appfunctions.common.InstallIdentity
import com.visualzyzy.chuxingdazi.data.appfunctions.model.OpenNavigationEntryParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.PrepareNavigationParams
import com.visualzyzy.chuxingdazi.data.appfunctions.route.EnginePlanResult
import com.visualzyzy.chuxingdazi.data.appfunctions.route.NavPermissionSource
import com.visualzyzy.chuxingdazi.data.appfunctions.route.NavigationAppOperations
import com.visualzyzy.chuxingdazi.data.appfunctions.route.NavigationEngineGateway
import com.visualzyzy.chuxingdazi.data.appfunctions.route.NavigationIntentFactory
import com.visualzyzy.chuxingdazi.data.appfunctions.route.NavigationTuning
import com.visualzyzy.chuxingdazi.data.appfunctions.route.RoutePlanReader
import com.visualzyzy.chuxingdazi.data.appfunctions.route.StoredRouteNode
import com.visualzyzy.chuxingdazi.data.appfunctions.route.StoredRoutePlan
import com.visualzyzy.chuxingdazi.data.appfunctions.route.StoredRouteRequest
import com.visualzyzy.chuxingdazi.data.navi.HandoffInUseException
import com.visualzyzy.chuxingdazi.data.navi.HandoffLookup
import com.visualzyzy.chuxingdazi.data.navi.NavPermissionPreflight
import com.visualzyzy.chuxingdazi.data.navi.NaviReadyOutcome
import com.visualzyzy.chuxingdazi.data.navi.NavigationHandoff
import com.visualzyzy.chuxingdazi.data.navi.NavigationHandoffRepository
import com.visualzyzy.chuxingdazi.data.tencent.RouteScheme
import com.visualzyzy.chuxingdazi.data.tencent.RouteStepInfo
import com.visualzyzy.chuxingdazi.data.tencent.RouteStepKind
import com.visualzyzy.chuxingdazi.data.tencent.TravelMode
import com.visualzyzy.chuxingdazi.ui.navi.AppFunctionHandoffActivity
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

/**
 * `prepareNavigation` 的关键顺序与状态机：
 * 断链确认先于建交接、权限先于引擎初始化、缺权限不建交接、超时明确失败、
 * 旧 token/错误 token 不继续、方案特征变化要求重新预览。
 *
 * 引擎/方案/交接/Intent 全部用假实现，单测不连腾讯、不启动导航页。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NavigationAppOperationsTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var reader: FakeReader
    private lateinit var handoffs: FakeHandoffRepository
    private lateinit var engine: FakeEngine
    private lateinit var intents: FakeIntentFactory
    private lateinit var permissions: FakePermissionSource
    private lateinit var confirmationStore: ConfirmationStore
    private lateinit var tokenFile: File
    private lateinit var ops: NavigationAppOperations

    private var now = 1_700_000_000_000L
    private var confirmationClockFailure: Throwable? = null

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        reader = FakeReader()
        handoffs = FakeHandoffRepository()
        engine = FakeEngine()
        intents = FakeIntentFactory(context)
        permissions = FakePermissionSource(grantedState())
        val identity = InstallIdentity.load(File(tmp.newFolder(), "identity.json"))
        tokenFile = File(tmp.newFolder(), "tokens.json")
        confirmationStore = ConfirmationStore(
            file = tokenFile,
            identity = identity,
            now = { confirmationClockFailure?.let { throw it } ?: now },
        )
        ops = NavigationAppOperations(
            routePlanReader = reader,
            handoffRepository = handoffs,
            confirmationStore = confirmationStore,
            engine = engine,
            intentFactory = intents,
            permissionSource = permissions,
            tuning = NavigationTuning(readyTimeoutMs = 10, planTimeoutMs = 10, clock = { now }),
        )
    }

    // ---------------- 参数与权限 ----------------

    @Test
    fun `schemeIndex 越界为 InvalidArgument 且不建交接不初始化引擎`() = runBlocking {
        addPlan("plan-1", TravelMode.DRIVING, listOf(scheme(TravelMode.DRIVING)))

        expectFailure(AppFunctionErrorCode.INVALID_ARGUMENT) {
            ops.prepareNavigation(PrepareNavigationParams("plan-1", 1, null))
        }
        assertTrue(handoffs.created.isEmpty())
        assertEquals(0, engine.readyCalls)
        assertEquals(0, engine.planCalls)
    }

    @Test
    fun `schemeIndex 缺失为 InvalidArgument`() = runBlocking {
        addPlan("plan-1", TravelMode.DRIVING, listOf(scheme(TravelMode.DRIVING)))
        expectFailure(AppFunctionErrorCode.INVALID_ARGUMENT) {
            ops.prepareNavigation(PrepareNavigationParams("plan-1", null, null))
        }
    }

    @Test
    fun `routePlanId 不存在或过期均为 ElementNotFound`() = runBlocking {
        expectFailure(AppFunctionErrorCode.ELEMENT_NOT_FOUND) {
            ops.prepareNavigation(PrepareNavigationParams("missing", 0, null))
        }
        expectFailure(AppFunctionErrorCode.INVALID_ARGUMENT) {
            ops.prepareNavigation(PrepareNavigationParams("   ", 0, null))
        }
        assertTrue(handoffs.created.isEmpty())
    }

    @Test
    fun `缺定位权限返回 REQUIRES_PERMISSION 且不建交接不初始化引擎`() = runBlocking {
        permissions.state = NavPermissionPreflight.State(
            fineGranted = false,
            coarseGranted = false,
            shouldShowRationale = false,
            hasRequestedBefore = true,
        )
        addPlan("plan-1", TravelMode.DRIVING, listOf(scheme(TravelMode.DRIVING)))

        val result = ops.prepareNavigation(PrepareNavigationParams("plan-1", 0, null))

        assertEquals("REQUIRES_PERMISSION", result.status)
        assertEquals(listOf(NavPermissionPreflight.PERMISSION_FINE_LOCATION), result.missingPermissions)
        assertNull(result.handoffId)
        assertNull(result.scheme)
        assertTrue(result.warnings.isEmpty())
        assertNull(result.confirmationToken)
        assertTrue(handoffs.created.isEmpty())
        assertEquals(0, engine.readyCalls)
        assertEquals(0, engine.planCalls)
        assertEquals(0, intents.permissionCalls)
        assertTrue(intents.handoffs.isEmpty())
    }

    @Test
    fun `缺权限时公交断链也不进入确认、不签发 token`() = runBlocking {
        permissions.state = NavPermissionPreflight.State(false, false, false, true)
        addPlan(
            "plan-1",
            TravelMode.TRANSIT,
            listOf(scheme(TravelMode.TRANSIT, failures = listOf(1))),
        )

        val result = ops.prepareNavigation(PrepareNavigationParams("plan-1", 0, null))
        assertEquals("REQUIRES_PERMISSION", result.status)
        assertNull(result.confirmationToken)
        assertTrue(handoffs.created.isEmpty())
    }

    // ---------------- 驾/步/骑 ----------------

    @Test
    fun `驾步骑在权限通过后等待引擎并重算，成功返回 READY 与交接`() = runBlocking {
        engine.planResult = EnginePlanResult.Success("engine-route-1")
        addPlan("plan-1", TravelMode.DRIVING, listOf(scheme(TravelMode.DRIVING)))

        val result = ops.prepareNavigation(PrepareNavigationParams("plan-1", 0, null))

        assertEquals("READY", result.status)
        assertNotNull(result.handoffId)
        assertNotNull(result.scheme)
        assertEquals(0, result.scheme!!.schemeIndex)
        assertEquals(1, engine.readyCalls)
        assertEquals(1, engine.planCalls)
        val handoff = handoffs.created.single()
        assertEquals("DRIVING", handoff.mode)
        assertEquals("engine-route-1", handoff.engineRouteId)
        assertEquals(handoff.handoffId, result.handoffId)
        assertTrue("prepareNavigation 不创建入口", intents.handoffs.isEmpty())
        assertEquals(0, intents.permissionCalls)
    }

    @Test
    fun `引擎初始化超时为 AppUnknown 且不建交接`() = runBlocking {
        engine.readyOutcome = NaviReadyOutcome.Timeout
        addPlan("plan-1", TravelMode.WALKING, listOf(scheme(TravelMode.WALKING)))

        expectFailure(AppFunctionErrorCode.INTERNAL) {
            ops.prepareNavigation(PrepareNavigationParams("plan-1", 0, null))
        }
        assertEquals(0, engine.planCalls)
        assertTrue(handoffs.created.isEmpty())
    }

    @Test
    fun `引擎初始化失败为 AppUnknown 且不建交接`() = runBlocking {
        engine.readyOutcome = NaviReadyOutcome.Failed("no key")
        addPlan("plan-1", TravelMode.BIKING, listOf(scheme(TravelMode.BIKING)))

        expectFailure(AppFunctionErrorCode.INTERNAL) {
            ops.prepareNavigation(PrepareNavigationParams("plan-1", 0, null))
        }
        assertTrue(handoffs.created.isEmpty())
    }

    @Test
    fun `引擎算路超时或失败为 AppUnknown 且不建交接`() = runBlocking {
        addPlan("plan-1", TravelMode.DRIVING, listOf(scheme(TravelMode.DRIVING)))
        engine.planResult = EnginePlanResult.Timeout
        expectFailure(AppFunctionErrorCode.INTERNAL) {
            ops.prepareNavigation(PrepareNavigationParams("plan-1", 0, null))
        }

        addPlan("plan-2", TravelMode.DRIVING, listOf(scheme(TravelMode.DRIVING)))
        engine.planResult = EnginePlanResult.Failure("network")
        expectFailure(AppFunctionErrorCode.INTERNAL) {
            ops.prepareNavigation(PrepareNavigationParams("plan-2", 0, null))
        }
        assertTrue(handoffs.created.isEmpty())
    }

    @Test
    fun `等引擎算路期间路线方案被清空时不建交接`() = runBlocking {
        engine.planResult = EnginePlanResult.Success("engine-route-1")
        addPlan("plan-1", TravelMode.DRIVING, listOf(scheme(TravelMode.DRIVING)))
        // 算路期间发生了一次「清空数据」：路线方案已被删掉
        engine.onPlanRoute = { reader.plans.clear() }

        expectFailure(AppFunctionErrorCode.ELEMENT_NOT_FOUND) {
            ops.prepareNavigation(PrepareNavigationParams("plan-1", 0, null))
        }
        assertEquals(1, engine.planCalls)
        assertTrue("方案已删，不能再留下导航入口", handoffs.created.isEmpty())
        assertTrue(intents.handoffs.isEmpty())
    }

    // ---------------- 公交 ----------------

    @Test
    fun `公交无断链直接 READY，复用方案且不初始化引擎`() = runBlocking {
        addPlan(
            "plan-1",
            TravelMode.TRANSIT,
            listOf(scheme(TravelMode.TRANSIT)),
            warnings = listOf("部分公交线路可能错过末班车"),
        )

        val result = ops.prepareNavigation(PrepareNavigationParams("plan-1", 0, null))

        assertEquals("READY", result.status)
        assertEquals(listOf("部分公交线路可能错过末班车"), result.warnings)
        assertEquals(0, engine.readyCalls)
        assertEquals(0, engine.planCalls)
        val handoff = handoffs.created.single()
        assertEquals("TRANSIT", handoff.mode)
        assertNull(handoff.engineRouteId)
    }

    @Test
    fun `公交断链首次返回 REQUIRES_CONFIRMATION 且不建交接`() = runBlocking {
        addPlan(
            "plan-1",
            TravelMode.TRANSIT,
            listOf(scheme(TravelMode.TRANSIT, failures = listOf(1))),
        )

        val result = ops.prepareNavigation(PrepareNavigationParams("plan-1", 0, null))

        assertEquals("REQUIRES_CONFIRMATION", result.status)
        assertNotNull(result.confirmationToken)
        assertNull(result.handoffId)
        assertTrue(result.warnings.any { it.contains("断链") })
        assertTrue(handoffs.created.isEmpty())
        assertEquals(0, engine.readyCalls)
        assertEquals(0, intents.permissionCalls)
        assertTrue(intents.handoffs.isEmpty())
    }

    @Test
    fun `错误 token 不继续，仍返回 REQUIRES_CONFIRMATION 并换新 token`() = runBlocking {
        addPlan(
            "plan-1",
            TravelMode.TRANSIT,
            listOf(scheme(TravelMode.TRANSIT, failures = listOf(1))),
        )
        val first = ops.prepareNavigation(PrepareNavigationParams("plan-1", 0, null))

        val second = ops.prepareNavigation(
            PrepareNavigationParams("plan-1", 0, "not-a-token"),
        )
        assertEquals("REQUIRES_CONFIRMATION", second.status)
        assertNotNull(second.confirmationToken)
        assertTrue(second.confirmationToken != first.confirmationToken)
        assertTrue(handoffs.created.isEmpty())
    }

    @Test
    fun `正确 token 才继续并创建公交交接`() = runBlocking {
        addPlan(
            "plan-1",
            TravelMode.TRANSIT,
            listOf(scheme(TravelMode.TRANSIT, failures = listOf(1))),
        )
        val preview = ops.prepareNavigation(PrepareNavigationParams("plan-1", 0, null))
        val token = preview.confirmationToken!!

        val confirmed = ops.prepareNavigation(
            PrepareNavigationParams("plan-1", 0, token),
        )
        assertEquals("READY", confirmed.status)
        assertEquals(1, handoffs.created.size)
        assertEquals("TRANSIT", handoffs.created.single().mode)
        assertEquals(0, confirmationStore.activeCount())

        // 成功确认后原 token 已一次性作废，复用只会重新要求确认且不再建交接。
        val replay = ops.prepareNavigation(PrepareNavigationParams("plan-1", 0, token))
        assertEquals("REQUIRES_CONFIRMATION", replay.status)
        assertNotNull(replay.confirmationToken)
        assertTrue(replay.confirmationToken != token)
        assertNull(replay.handoffId)
        assertEquals(1, handoffs.created.size)
    }

    @Test
    fun `公交断链确认后遇交接占用冲突重签 token 且可凭新 token 重试成功`() = runBlocking {
        addPlan(
            "plan-1",
            TravelMode.TRANSIT,
            listOf(scheme(TravelMode.TRANSIT, failures = listOf(1))),
        )
        val preview = ops.prepareNavigation(PrepareNavigationParams("plan-1", 0, null))
        val firstToken = preview.confirmationToken!!
        handoffs.createFailure = HandoffInUseException("导航交接均在使用中，暂不能创建新的导航交接")

        val conflict = ops.prepareNavigation(PrepareNavigationParams("plan-1", 0, firstToken))

        assertEquals("REQUIRES_CONFIRMATION", conflict.status)
        assertNull(conflict.handoffId)
        assertTrue(conflict.missingPermissions.isEmpty())
        assertEquals(preview.scheme, conflict.scheme)
        assertEquals(preview.warnings, conflict.warnings)
        assertTrue(conflict.warnings.any { it.contains("断链") })
        val secondToken = conflict.confirmationToken
        assertNotNull(secondToken)
        assertTrue(secondToken != firstToken)
        assertTrue(handoffs.created.isEmpty())
        assertEquals(1, confirmationStore.activeCount())

        // 冲突持续时再次重试仍保留确认能力：继续换发新 token，不消耗成死路。
        val conflictAgain = ops.prepareNavigation(
            PrepareNavigationParams("plan-1", 0, secondToken),
        )
        assertEquals("REQUIRES_CONFIRMATION", conflictAgain.status)
        assertEquals(preview.warnings, conflictAgain.warnings)
        val thirdToken = conflictAgain.confirmationToken
        assertNotNull(thirdToken)
        assertTrue(thirdToken != secondToken)
        assertTrue(handoffs.created.isEmpty())
        assertEquals(1, confirmationStore.activeCount())

        // 占用解除后凭最新 token 直接完成确认并建交接，无需重新预览。
        handoffs.createFailure = null
        val confirmed = ops.prepareNavigation(
            PrepareNavigationParams("plan-1", 0, thirdToken),
        )
        assertEquals("READY", confirmed.status)
        assertNotNull(confirmed.handoffId)
        assertEquals(1, handoffs.created.size)
        assertEquals("TRANSIT", handoffs.created.single().mode)
        assertEquals(0, confirmationStore.activeCount())
        assertTrue(intents.handoffs.isEmpty())
    }

    @Test
    fun `公交降级确认后遇交接占用冲突同样重签 token 且保留降级警示`() = runBlocking {
        addPlan(
            "plan-1",
            TravelMode.TRANSIT,
            listOf(scheme(TravelMode.TRANSIT, degradedSteps = listOf(1))),
        )
        val preview = ops.prepareNavigation(PrepareNavigationParams("plan-1", 0, null))
        handoffs.createFailure = HandoffInUseException("导航交接均在使用中，暂不能创建新的导航交接")

        val conflict = ops.prepareNavigation(
            PrepareNavigationParams("plan-1", 0, preview.confirmationToken),
        )

        assertEquals("REQUIRES_CONFIRMATION", conflict.status)
        assertNull(conflict.handoffId)
        assertEquals(preview.scheme, conflict.scheme)
        assertEquals(preview.warnings, conflict.warnings)
        assertTrue(conflict.warnings.any { it.contains("降级") })
        val retried = conflict.confirmationToken
        assertNotNull(retried)
        assertTrue(retried != preview.confirmationToken)
        assertTrue(handoffs.created.isEmpty())
        assertEquals(1, confirmationStore.activeCount())

        handoffs.createFailure = null
        val confirmed = ops.prepareNavigation(
            PrepareNavigationParams("plan-1", 0, retried),
        )
        assertEquals("READY", confirmed.status)
        assertEquals(1, handoffs.created.size)
    }

    @Test
    fun `公交确认 token 过期仍返回 REQUIRES_CONFIRMATION 并换新 token`() = runBlocking {
        addPlan(
            "plan-1",
            TravelMode.TRANSIT,
            listOf(scheme(TravelMode.TRANSIT, failures = listOf(1))),
        )
        val preview = ops.prepareNavigation(PrepareNavigationParams("plan-1", 0, null))
        val expiredToken = preview.confirmationToken!!
        now += 2 * 60 * 1000L + 1

        val result = ops.prepareNavigation(PrepareNavigationParams("plan-1", 0, expiredToken))

        assertEquals("REQUIRES_CONFIRMATION", result.status)
        assertNull(result.handoffId)
        assertNotNull(result.confirmationToken)
        assertTrue(result.confirmationToken != expiredToken)
        assertTrue(result.warnings.any { it.contains("断链") })
        assertTrue(handoffs.created.isEmpty())
        assertEquals(1, confirmationStore.activeCount())
    }

    @Test
    fun `公交确认后交接创建非占用失败仍按内部错误且不重签 token`() = runBlocking {
        addPlan(
            "plan-1",
            TravelMode.TRANSIT,
            listOf(scheme(TravelMode.TRANSIT, failures = listOf(1))),
        )
        val preview = ops.prepareNavigation(PrepareNavigationParams("plan-1", 0, null))
        handoffs.createFailure = IllegalStateException("disk full")

        val failure = expectFailureReturning(AppFunctionErrorCode.INTERNAL) {
            ops.prepareNavigation(
                PrepareNavigationParams("plan-1", 0, preview.confirmationToken),
            )
        }
        assertEquals("导航交接创建失败", failure.message)
        assertTrue(handoffs.created.isEmpty())
        assertEquals(0, confirmationStore.activeCount())
    }

    @Test
    fun `降级段也要求确认`() = runBlocking {
        addPlan(
            "plan-1",
            TravelMode.TRANSIT,
            listOf(scheme(TravelMode.TRANSIT, degradedSteps = listOf(1))),
        )

        val result = ops.prepareNavigation(PrepareNavigationParams("plan-1", 0, null))
        assertEquals("REQUIRES_CONFIRMATION", result.status)
        assertTrue(result.warnings.any { it.contains("降级") })
        assertTrue(handoffs.created.isEmpty())
    }

    @Test
    fun `方案特征变化后旧 token 失效并换新 token`() = runBlocking {
        addPlan(
            "plan-1",
            TravelMode.TRANSIT,
            listOf(scheme(TravelMode.TRANSIT, failures = listOf(1))),
        )
        val preview = ops.prepareNavigation(PrepareNavigationParams("plan-1", 0, null))
        val oldToken = preview.confirmationToken!!

        // 同一个 routePlanId + schemeIndex，但断链特征变了（模拟底层方案被替换）。
        addPlan(
            "plan-1",
            TravelMode.TRANSIT,
            listOf(scheme(TravelMode.TRANSIT, failures = listOf(2))),
        )
        val result = ops.prepareNavigation(
            PrepareNavigationParams("plan-1", 0, oldToken),
        )

        assertEquals("REQUIRES_CONFIRMATION", result.status)
        assertNotNull(result.confirmationToken)
        assertTrue(result.confirmationToken != oldToken)
        assertTrue(handoffs.created.isEmpty())
    }

    @Test
    fun `多方案公交只返回所选方案自己的警示`() = runBlocking {
        addPlan(
            "plan-1",
            TravelMode.TRANSIT,
            listOf(
                scheme(TravelMode.TRANSIT),
                scheme(TravelMode.TRANSIT, failures = listOf(1)),
            ),
            warnings = listOf("方案 2：第 2 段无公交，已用步行替代（断链）"),
        )

        val ready = ops.prepareNavigation(PrepareNavigationParams("plan-1", 0, null))
        assertEquals("READY", ready.status)
        assertTrue("选中无警示方案时不应夹带其它方案提示", ready.warnings.isEmpty())

        val confirmation = ops.prepareNavigation(PrepareNavigationParams("plan-1", 1, null))
        assertEquals("REQUIRES_CONFIRMATION", confirmation.status)
        assertTrue(confirmation.warnings.any { it.contains("断链") })
        assertFalse(confirmation.warnings.any { it.contains("方案 2：") })
    }

    @Test
    fun `公交确认流程在写闸门内复核方案，清空后不签发 token 也不建交接`() = runBlocking {
        addPlan(
            "plan-1",
            TravelMode.TRANSIT,
            listOf(scheme(TravelMode.TRANSIT, failures = listOf(1))),
        )
        reader.hideAfterFirstLoadId = "plan-1"

        expectFailure(AppFunctionErrorCode.ELEMENT_NOT_FOUND) {
            ops.prepareNavigation(PrepareNavigationParams("plan-1", 0, null))
        }

        assertEquals(0, confirmationStore.activeCount())
        assertFalse("清空后不得重新写出确认凭证文件", tokenFile.exists())
        assertTrue(handoffs.created.isEmpty())
    }

    @Test
    fun `token 绑定方案序号，不能用于另一个方案`() = runBlocking {
        addPlan(
            "plan-1",
            TravelMode.TRANSIT,
            listOf(
                scheme(TravelMode.TRANSIT, failures = listOf(1)),
                scheme(TravelMode.TRANSIT, failures = listOf(2)),
            ),
        )
        val first = ops.prepareNavigation(PrepareNavigationParams("plan-1", 0, null))
        val tokenForScheme0 = first.confirmationToken!!

        val result = ops.prepareNavigation(
            PrepareNavigationParams("plan-1", 1, tokenForScheme0),
        )
        assertEquals("REQUIRES_CONFIRMATION", result.status)
        assertTrue(handoffs.created.isEmpty())
    }

    @Test
    fun `READY 交接的过期时刻不超过所选方案过期时刻`() = runBlocking {
        engine.planResult = EnginePlanResult.Success("engine-route-1")
        val planExpiry = now + 5 * 60 * 1000L
        addPlan(
            "plan-1",
            TravelMode.DRIVING,
            listOf(scheme(TravelMode.DRIVING)),
            expiresAtEpochMs = planExpiry,
        )

        val result = ops.prepareNavigation(PrepareNavigationParams("plan-1", 0, null))

        assertEquals("READY", result.status)
        val handoff = handoffs.created.single()
        assertEquals(planExpiry, handoff.expiresAtEpochMs)
        assertEquals(planExpiry, handoffs.lastMaxExpiresAtEpochMs)
    }

    @Test
    fun `openNavigationEntry 返回的导航入口指向不可导出的跳板且不可变`() = runBlocking {
        addPlan("plan-1", TravelMode.DRIVING, listOf(scheme(TravelMode.DRIVING)))
        val ready = ops.prepareNavigation(PrepareNavigationParams("plan-1", 0, null))

        val intent = ops.openNavigationEntry(OpenNavigationEntryParams(ready.handoffId))
        val shadow = Shadows.shadowOf(intent)

        assertTrue(shadow.isActivity)
        assertTrue(shadow.isImmutable)
        assertEquals(
            AppFunctionHandoffActivity::class.java.name,
            shadow.savedIntent.component?.className,
        )
        assertEquals(AppFunctionHandoffActivity.ACTION_HANDOFF, shadow.savedIntent.action)
        assertEquals(
            ready.handoffId,
            shadow.savedIntent.getStringExtra(AppFunctionHandoffActivity.EXTRA_HANDOFF_ID),
        )
    }

    @Test
    fun `openLocationPermissionEntry 返回指向跳板的授权入口且不可变`() = runBlocking {
        val intent = ops.openLocationPermissionEntry()
        val shadow = Shadows.shadowOf(intent)

        assertTrue(shadow.isActivity)
        assertTrue(shadow.isImmutable)
        assertEquals(
            AppFunctionHandoffActivity::class.java.name,
            shadow.savedIntent.component?.className,
        )
        assertEquals(AppFunctionHandoffActivity.ACTION_PERMISSION, shadow.savedIntent.action)
        assertNull(shadow.savedIntent.getStringExtra(AppFunctionHandoffActivity.EXTRA_HANDOFF_ID))
        assertEquals(1, intents.permissionCalls)
        assertTrue(handoffs.created.isEmpty())
        assertEquals(0, handoffs.peekCalls)
        assertEquals(0, engine.readyCalls)
        assertEquals(0, engine.planCalls)
    }

    @Test
    fun `prepareNavigation 三个状态均不产出入口且入口工厂零调用`() = runBlocking {
        permissions.state = NavPermissionPreflight.State(false, false, false, true)
        addPlan("plan-1", TravelMode.DRIVING, listOf(scheme(TravelMode.DRIVING)))
        val permission = ops.prepareNavigation(PrepareNavigationParams("plan-1", 0, null))
        assertEquals("REQUIRES_PERMISSION", permission.status)
        assertNull(permission.handoffId)
        assertEquals(0, intents.permissionCalls)
        assertTrue(intents.handoffs.isEmpty())

        permissions.state = grantedState()
        engine.planResult = EnginePlanResult.Success("engine-route-1")
        val ready = ops.prepareNavigation(PrepareNavigationParams("plan-1", 0, null))
        assertEquals("READY", ready.status)
        assertNotNull(ready.handoffId)
        assertTrue(intents.handoffs.isEmpty())

        addPlan(
            "plan-2",
            TravelMode.TRANSIT,
            listOf(scheme(TravelMode.TRANSIT, failures = listOf(1))),
        )
        val confirmation = ops.prepareNavigation(PrepareNavigationParams("plan-2", 0, null))
        assertEquals("REQUIRES_CONFIRMATION", confirmation.status)
        assertNull(confirmation.handoffId)
        assertNotNull(confirmation.confirmationToken)
        assertTrue(intents.handoffs.isEmpty())
        assertEquals(0, intents.permissionCalls)
    }

    // ---------------- 导航入口直返 ----------------

    @Test
    fun `openNavigationEntry Valid 使用 peek 的 handoffId 与 requestCode 且不消费不失效`() = runBlocking {
        addPlan("plan-1", TravelMode.DRIVING, listOf(scheme(TravelMode.DRIVING)))
        val handoff = navigationHandoff("handoff-peek", requestCode = 42)
        handoffs.peekOverride = HandoffLookup.Valid(handoff)

        val intent = ops.openNavigationEntry(OpenNavigationEntryParams("  handoff-peek  "))
        val shadow = Shadows.shadowOf(intent)

        assertTrue(shadow.isActivity)
        assertTrue(shadow.isImmutable)
        assertEquals(AppFunctionHandoffActivity.ACTION_HANDOFF, shadow.savedIntent.action)
        assertEquals(
            handoff.handoffId,
            shadow.savedIntent.getStringExtra(AppFunctionHandoffActivity.EXTRA_HANDOFF_ID),
        )
        assertEquals(listOf(handoff.handoffId to 42), intents.handoffs)
        assertEquals(1, handoffs.peekCalls)
        assertEquals(0, handoffs.claimCalls)
        assertEquals(0, handoffs.invalidateCalls)
        assertTrue(handoffs.created.isEmpty())
        assertEquals(0, engine.readyCalls)
        assertEquals(0, engine.planCalls)
    }

    @Test
    fun `openNavigationEntry 过期被替换已使用无效分别返回 1500 且文案区分`() = runBlocking {
        val cases = listOf(
            HandoffLookup.Expired to "过期",
            HandoffLookup.Superseded to "替换",
            HandoffLookup.Consumed to "使用过",
            HandoffLookup.NotFound to "无效",
        )
        val messages = mutableListOf<String>()
        cases.forEach { (lookup, keyword) ->
            handoffs.peekOverride = lookup
            val failure = expectFailureReturning(AppFunctionErrorCode.ELEMENT_NOT_FOUND) {
                ops.openNavigationEntry(OpenNavigationEntryParams("h-1"))
            }
            assertTrue("${failure.message} 应包含 $keyword", failure.message.contains(keyword))
            messages += failure.message
        }
        assertEquals("四种失败态文案必须区分", 4, messages.toSet().size)
        assertTrue(intents.handoffs.isEmpty())
        assertEquals(0, handoffs.claimCalls)
        assertEquals(0, handoffs.invalidateCalls)
        assertEquals(0, engine.readyCalls)
        assertEquals(0, engine.planCalls)
    }

    @Test
    fun `openNavigationEntry handoffId 空白为 1001 且不读取交接`() = runBlocking {
        listOf(null, "", "   ").forEach { raw ->
            expectFailure(AppFunctionErrorCode.INVALID_ARGUMENT) {
                ops.openNavigationEntry(OpenNavigationEntryParams(raw))
            }
        }
        assertEquals(0, handoffs.peekCalls)
        assertTrue(intents.handoffs.isEmpty())
        assertEquals(0, handoffs.claimCalls)
        assertEquals(0, handoffs.invalidateCalls)
    }

    @Test
    fun `openNavigationEntry peek 异常为 3000 且包装为读取导航交接失败`() = runBlocking {
        val boom = IllegalStateException("disk")
        handoffs.peekFailure = boom

        val failure = expectFailureReturning(AppFunctionErrorCode.INTERNAL) {
            ops.openNavigationEntry(OpenNavigationEntryParams("h-1"))
        }
        assertEquals("读取导航交接失败", failure.message)
        assertSame(boom, failure.cause)
        assertTrue(intents.handoffs.isEmpty())
    }

    @Test
    fun `openNavigationEntry 入口工厂异常为 3000 且包装为创建导航入口失败`() = runBlocking {
        addPlan("plan-1", TravelMode.DRIVING, listOf(scheme(TravelMode.DRIVING)))
        handoffs.peekOverride = HandoffLookup.Valid(navigationHandoff("h-1", requestCode = 7))
        val boom = IllegalStateException("pending intent")
        intents.failHandoffIntent = boom

        val failure = expectFailureReturning(AppFunctionErrorCode.INTERNAL) {
            ops.openNavigationEntry(OpenNavigationEntryParams("h-1"))
        }
        assertEquals("创建导航入口失败", failure.message)
        assertSame(boom, failure.cause)
        assertTrue(intents.handoffs.isEmpty())
    }

    @Test
    fun `openNavigationEntry 读取或创建时协程取消原样上抛`() = runBlocking {
        addPlan("plan-1", TravelMode.DRIVING, listOf(scheme(TravelMode.DRIVING)))
        val peekCancel = CancellationException("peek-cancel")
        handoffs.peekFailure = peekCancel
        expectSameCancellation(peekCancel) {
            ops.openNavigationEntry(OpenNavigationEntryParams("h-1"))
        }

        handoffs.peekFailure = null
        handoffs.peekOverride = HandoffLookup.Valid(navigationHandoff("h-1", requestCode = 7))
        val factoryCancel = CancellationException("factory-cancel")
        intents.failHandoffIntent = factoryCancel
        expectSameCancellation(factoryCancel) {
            ops.openNavigationEntry(OpenNavigationEntryParams("h-1"))
        }

        assertTrue(intents.handoffs.isEmpty())
        assertEquals(0, handoffs.claimCalls)
        assertEquals(0, handoffs.invalidateCalls)
        assertEquals(0, engine.readyCalls)
        assertEquals(0, engine.planCalls)
    }

    @Test
    fun `openNavigationEntry 方案已被删除时拒绝且不创建入口`() = runBlocking {
        engine.planResult = EnginePlanResult.Success("engine-route-1")
        addPlan("plan-1", TravelMode.DRIVING, listOf(scheme(TravelMode.DRIVING)))
        val ready = ops.prepareNavigation(PrepareNavigationParams("plan-1", 0, null))
        reader.plans.remove("plan-1")

        val failure = expectFailureReturning(AppFunctionErrorCode.ELEMENT_NOT_FOUND) {
            ops.openNavigationEntry(OpenNavigationEntryParams(ready.handoffId))
        }

        assertTrue(failure.message.contains("过期"))
        assertTrue(intents.handoffs.isEmpty())
        assertEquals(0, handoffs.claimCalls)
        assertEquals(0, handoffs.invalidateCalls)
    }

    @Test
    fun `openNavigationEntry 同一 handoffId 可重复领取且不消费不失效`() = runBlocking {
        addPlan("plan-1", TravelMode.DRIVING, listOf(scheme(TravelMode.DRIVING)))
        val handoff = handoffs.create(
            routePlanId = "plan-1",
            schemeIndex = 0,
            mode = "DRIVING",
            engineRouteId = "engine-route",
            maxExpiresAtEpochMs = null,
        )

        val first = ops.openNavigationEntry(OpenNavigationEntryParams(handoff.handoffId))
        val second = ops.openNavigationEntry(OpenNavigationEntryParams(handoff.handoffId))

        assertNotNull(first)
        assertNotNull(second)
        assertEquals(
            listOf(
                handoff.handoffId to handoff.requestCode,
                handoff.handoffId to handoff.requestCode,
            ),
            intents.handoffs,
        )
        assertEquals(2, handoffs.peekCalls)
        assertEquals(0, handoffs.claimCalls)
        assertEquals(0, handoffs.invalidateCalls)
        assertEquals(1, handoffs.created.size)
        assertEquals(0, engine.readyCalls)
        assertEquals(0, engine.planCalls)
        assertEquals(HandoffLookup.Valid(handoff), handoffs.peek(handoff.handoffId))
    }

    @Test
    fun `openLocationPermissionEntry 工厂异常为 3000 且包装为创建授权入口失败`() = runBlocking {
        val boom = IllegalStateException("permission intent")
        intents.failPermissionIntent = boom

        val failure = expectFailureReturning(AppFunctionErrorCode.INTERNAL) {
            ops.openLocationPermissionEntry()
        }
        assertEquals("创建授权入口失败", failure.message)
        assertSame(boom, failure.cause)
        assertTrue(handoffs.created.isEmpty())
        assertEquals(0, handoffs.peekCalls)
        assertEquals(0, engine.readyCalls)
        assertEquals(0, engine.planCalls)
    }

    @Test
    fun `openLocationPermissionEntry 协程取消原样上抛且不碰引擎与交接`() = runBlocking {
        val cancel = CancellationException("permission-cancel")
        intents.failPermissionIntent = cancel

        expectSameCancellation(cancel) {
            ops.openLocationPermissionEntry()
        }
        assertTrue(handoffs.created.isEmpty())
        assertEquals(0, handoffs.peekCalls)
        assertEquals(0, handoffs.claimCalls)
        assertEquals(0, handoffs.invalidateCalls)
        assertEquals(0, engine.readyCalls)
        assertEquals(0, engine.planCalls)
    }

    @Test
    fun `生产 PendingIntent 工厂显式指向跳板且不可变`() {
        val factory = com.visualzyzy.chuxingdazi.ui.navi.AndroidNavigationIntentFactory(context)
        val handoff = Shadows.shadowOf(factory.handoffIntent("h-1", 7))
        assertTrue(handoff.isActivity)
        assertTrue(handoff.isImmutable)
        assertEquals(AppFunctionHandoffActivity::class.java.name, handoff.savedIntent.component?.className)
        assertEquals(AppFunctionHandoffActivity.ACTION_HANDOFF, handoff.savedIntent.action)
        assertEquals("h-1", handoff.savedIntent.getStringExtra(AppFunctionHandoffActivity.EXTRA_HANDOFF_ID))

        val permission = Shadows.shadowOf(factory.permissionIntent())
        assertTrue(permission.isActivity)
        assertTrue(permission.isImmutable)
        assertEquals(AppFunctionHandoffActivity::class.java.name, permission.savedIntent.component?.className)
        assertEquals(AppFunctionHandoffActivity.ACTION_PERMISSION, permission.savedIntent.action)
        assertNull(permission.savedIntent.getStringExtra(AppFunctionHandoffActivity.EXTRA_HANDOFF_ID))
    }

    // ---------------- 协程取消 ----------------

    @Test
    fun `读取路线方案的协程取消原样上抛`() = runBlocking {
        val cancel = CancellationException("load-cancel")
        reader.loadFailure = cancel

        expectSameCancellation(cancel) {
            ops.prepareNavigation(PrepareNavigationParams("plan-1", 0, null))
        }
    }

    @Test
    fun `交接被占用或容量已满返回 LimitExceeded 并提示稍后重试`() = runBlocking {
        engine.planResult = EnginePlanResult.Success("engine-route-1")
        addPlan("plan-1", TravelMode.DRIVING, listOf(scheme(TravelMode.DRIVING)))
        handoffs.createFailure = HandoffInUseException("已有导航交接正在使用，暂不能创建新的导航交接")

        val failure = expectFailureReturning(AppFunctionErrorCode.LIMIT_EXCEEDED) {
            ops.prepareNavigation(PrepareNavigationParams("plan-1", 0, null))
        }
        assertEquals("导航交接正在使用，请稍后重试", failure.message)
        assertTrue(handoffs.created.isEmpty())
        assertTrue(intents.handoffs.isEmpty())

        handoffs.createFailure = HandoffInUseException("导航交接均在使用中，暂不能创建新的导航交接")
        addPlan("plan-2", TravelMode.TRANSIT, listOf(scheme(TravelMode.TRANSIT)))
        val busFailure = expectFailureReturning(AppFunctionErrorCode.LIMIT_EXCEEDED) {
            ops.prepareNavigation(PrepareNavigationParams("plan-2", 0, null))
        }
        assertEquals("导航交接正在使用，请稍后重试", busFailure.message)
        assertTrue(handoffs.created.isEmpty())

        handoffs.createFailure = IllegalStateException("disk full")
        val internal = expectFailureReturning(AppFunctionErrorCode.INTERNAL) {
            ops.prepareNavigation(PrepareNavigationParams("plan-2", 0, null))
        }
        assertEquals("导航交接创建失败", internal.message)

        // 非公交确认路径（驾/步/骑与无需确认的公交）不签发也不消费确认 token。
        assertEquals(0, confirmationStore.activeCount())
        assertFalse(tokenFile.exists())
    }

    @Test
    fun `创建导航交接时的协程取消原样上抛`() = runBlocking {
        engine.planResult = EnginePlanResult.Success("engine-route-1")
        addPlan("plan-1", TravelMode.DRIVING, listOf(scheme(TravelMode.DRIVING)))
        val cancel = CancellationException("create-cancel")
        handoffs.createFailure = cancel

        expectSameCancellation(cancel) {
            ops.prepareNavigation(PrepareNavigationParams("plan-1", 0, null))
        }
        assertTrue(handoffs.created.isEmpty())
    }

    @Test
    fun `确认 token 消费或签发时的协程取消原样上抛`() = runBlocking {
        addPlan(
            "plan-1",
            TravelMode.TRANSIT,
            listOf(scheme(TravelMode.TRANSIT, failures = listOf(1))),
        )

        val consumeCancel = CancellationException("consume-cancel")
        confirmationClockFailure = consumeCancel
        try {
            expectCancellation(consumeCancel) {
                ops.prepareNavigation(PrepareNavigationParams("plan-1", 0, "some-token"))
            }
        } finally {
            confirmationClockFailure = null
        }

        val issueCancel = CancellationException("issue-cancel")
        confirmationClockFailure = issueCancel
        try {
            expectCancellation(issueCancel) {
                ops.prepareNavigation(PrepareNavigationParams("plan-1", 0, null))
            }
        } finally {
            confirmationClockFailure = null
        }
        assertTrue(handoffs.created.isEmpty())
    }

    // ---------------- 辅助 ----------------

    private fun addPlan(
        id: String,
        mode: TravelMode,
        schemes: List<RouteScheme>,
        warnings: List<String> = emptyList(),
        expiresAtEpochMs: Long = now + 30 * 60 * 1000L,
    ) {
        val request = StoredRouteRequest(
            mode = mode.name,
            origin = StoredRouteNode("起点", 30.0, 120.0),
            destination = StoredRouteNode("终点", 30.2, 120.2),
            wayPoints = emptyList(),
            city = if (mode == TravelMode.TRANSIT) "杭州" else null,
            departureEpochSec = null,
        )
        reader.plans[id] = StoredRoutePlan(
            routePlanId = id,
            createdAtEpochMs = now,
            expiresAtEpochMs = expiresAtEpochMs,
            mode = mode.name,
            request = request,
            schemes = schemes,
            warnings = warnings,
        )
    }

    private fun scheme(
        mode: TravelMode,
        failures: List<Int> = emptyList(),
        degradedSteps: List<Int> = emptyList(),
        stepCount: Int = 3,
    ): RouteScheme {
        val kind = when (mode) {
            TravelMode.TRANSIT -> RouteStepKind.WALK
            TravelMode.DRIVING -> RouteStepKind.DRIVE
            TravelMode.WALKING -> RouteStepKind.WALK
            TravelMode.BIKING -> RouteStepKind.BIKE
        }
        val steps = (0 until stepCount).map { index ->
            RouteStepInfo(
                kind = kind,
                lineTitle = null,
                directionText = null,
                stationCount = null,
                boardName = null,
                alightName = null,
                boardLoc = null,
                alightLoc = null,
                instruction = null,
                roadName = null,
                fareYuan = null,
                distanceM = 100,
                durationSec = 60,
                points = listOf(LatLng(30.0, 120.0)),
                degraded = index in degradedSteps,
            )
        }
        return RouteScheme(
            durationSec = 600,
            distanceM = 1200,
            lightNum = null,
            points = listOf(LatLng(30.0, 120.0), LatLng(30.2, 120.2)),
            steps = steps,
            transitLegFailures = failures,
        )
    }

    private fun grantedState() = NavPermissionPreflight.State(
        fineGranted = true,
        coarseGranted = true,
        shouldShowRationale = false,
        hasRequestedBefore = true,
    )

    private fun navigationHandoff(
        id: String,
        requestCode: Int,
        mode: String = "DRIVING",
    ) = NavigationHandoff(
        handoffId = id,
        requestCode = requestCode,
        routePlanId = "plan-1",
        schemeIndex = 0,
        mode = mode,
        engineRouteId = "engine-route",
        createdAtEpochMs = now,
        expiresAtEpochMs = now + NavigationHandoffRepository.TTL_MS,
    )

    private suspend fun expectFailure(code: AppFunctionErrorCode, block: suspend () -> Unit) {
        expectFailureReturning(code, block)
    }

    private suspend fun expectFailureReturning(
        code: AppFunctionErrorCode,
        block: suspend () -> Unit,
    ): AppFunctionFailure {
        try {
            block()
            fail("应失败：$code")
        } catch (failure: AppFunctionFailure) {
            assertEquals(code, failure.code)
            return failure
        }
        throw AssertionError("应失败：$code")
    }

    private suspend fun expectSameCancellation(
        expected: CancellationException,
        block: suspend () -> Unit,
    ) {
        try {
            block()
            fail("应抛出取消异常")
        } catch (cancel: CancellationException) {
            assertSame(expected, cancel)
        }
    }

    /** 跨 IO 调度器传播的取消可能被协程库复制堆栈；这里断言类型与原始取消文案。 */
    private suspend fun expectCancellation(
        expected: CancellationException,
        block: suspend () -> Unit,
    ) {
        try {
            block()
            fail("应抛出取消异常")
        } catch (cancel: CancellationException) {
            assertEquals(expected.message, cancel.message)
        }
    }

    private class FakeReader : RoutePlanReader {
        val plans = mutableMapOf<String, StoredRoutePlan>()
        val loadCounts = mutableMapOf<String, Int>()
        var hideAfterFirstLoadId: String? = null
        var loadFailure: Throwable? = null

        override suspend fun load(routePlanId: String): StoredRoutePlan? {
            loadFailure?.let { throw it }
            val count = (loadCounts[routePlanId] ?: 0) + 1
            loadCounts[routePlanId] = count
            if (hideAfterFirstLoadId == routePlanId && count > 1) return null
            return plans[routePlanId]
        }
    }

    private class FakePermissionSource(
        var state: NavPermissionPreflight.State,
    ) : NavPermissionSource {
        override fun state(): NavPermissionPreflight.State = state
    }

    private class FakeEngine : NavigationEngineGateway {
        var readyOutcome: NaviReadyOutcome = NaviReadyOutcome.Ready
        var planResult: EnginePlanResult = EnginePlanResult.Success("engine-route")
        var readyCalls = 0
        var planCalls = 0

        /** 算路返回前执行的动作：用来模拟「等引擎期间发生了别的事」，例如清空数据。 */
        var onPlanRoute: (() -> Unit)? = null

        override suspend fun awaitReady(timeoutMs: Long): NaviReadyOutcome {
            readyCalls++
            return readyOutcome
        }

        override suspend fun planRoute(
            request: StoredRouteRequest,
            timeoutMs: Long,
        ): EnginePlanResult {
            planCalls++
            onPlanRoute?.invoke()
            return planResult
        }
    }

    private class FakeIntentFactory(private val context: Context) : NavigationIntentFactory {
        var permissionCalls = 0
        val handoffs = mutableListOf<Pair<String, Int>>()
        var failHandoffIntent: Throwable? = null
        var failPermissionIntent: Throwable? = null

        override fun handoffIntent(handoffId: String, requestCode: Int): PendingIntent {
            failHandoffIntent?.let { throw it }
            handoffs += handoffId to requestCode
            return PendingIntent.getActivity(
                context,
                requestCode,
                Intent(context, AppFunctionHandoffActivity::class.java)
                    .setAction(AppFunctionHandoffActivity.ACTION_HANDOFF)
                    .putExtra(AppFunctionHandoffActivity.EXTRA_HANDOFF_ID, handoffId),
                PendingIntent.FLAG_IMMUTABLE,
            )
        }

        override fun permissionIntent(): PendingIntent {
            failPermissionIntent?.let { throw it }
            permissionCalls++
            return PendingIntent.getActivity(
                context,
                AppFunctionHandoffActivity.REQUEST_CODE_PERMISSION_ENTRY,
                Intent(context, AppFunctionHandoffActivity::class.java)
                    .setAction(AppFunctionHandoffActivity.ACTION_PERMISSION),
                PendingIntent.FLAG_IMMUTABLE,
            )
        }
    }

    private class FakeHandoffRepository : NavigationHandoffRepository {
        val created = mutableListOf<NavigationHandoff>()
        private val valid = linkedMapOf<String, NavigationHandoff>()
        private val claimed = mutableSetOf<String>()
        private var nextRequestCode = 1
        private var now = 1_700_000_000_000L
        var peekCalls = 0
        var claimCalls = 0
        var invalidateCalls = 0
        var peekOverride: HandoffLookup? = null
        var peekFailure: Throwable? = null
        var createFailure: Throwable? = null
        var lastMaxExpiresAtEpochMs: Long? = null

        override suspend fun create(
            routePlanId: String,
            schemeIndex: Int,
            mode: String,
            engineRouteId: String?,
            maxExpiresAtEpochMs: Long?,
        ): NavigationHandoff {
            createFailure?.let { throw it }
            lastMaxExpiresAtEpochMs = maxExpiresAtEpochMs
            if (mode != "TRANSIT") {
                valid.entries.removeAll { it.value.mode != "TRANSIT" }
            }
            val defaultExpiry = now + NavigationHandoffRepository.TTL_MS
            val expiresAt = if (maxExpiresAtEpochMs == null) {
                defaultExpiry
            } else {
                minOf(defaultExpiry, maxExpiresAtEpochMs)
            }
            val handoff = NavigationHandoff(
                handoffId = "handoff-${created.size + 1}",
                requestCode = nextRequestCode++,
                routePlanId = routePlanId,
                schemeIndex = schemeIndex,
                mode = mode,
                engineRouteId = engineRouteId,
                createdAtEpochMs = now,
                expiresAtEpochMs = expiresAt,
            )
            created += handoff
            valid[handoff.handoffId] = handoff
            return handoff
        }

        override suspend fun peek(handoffId: String): HandoffLookup {
            peekCalls++
            peekFailure?.let { throw it }
            peekOverride?.let { return it }
            return valid[handoffId]?.let { HandoffLookup.Valid(it) } ?: HandoffLookup.NotFound
        }

        override suspend fun claim(handoffId: String): HandoffLookup {
            claimCalls++
            if (handoffId in claimed) return HandoffLookup.Consumed
            return valid[handoffId]?.also { claimed += handoffId }?.let { HandoffLookup.Valid(it) }
                ?: HandoffLookup.NotFound
        }

        override suspend fun release(handoffId: String): Boolean = claimed.remove(handoffId)

        override suspend fun commit(handoffId: String): Boolean {
            claimed.remove(handoffId)
            return valid.remove(handoffId) != null
        }

        override suspend fun invalidate(handoffId: String): Boolean {
            invalidateCalls++
            claimed.remove(handoffId)
            return valid.remove(handoffId) != null
        }

        override suspend fun clear() {
            valid.clear()
            claimed.clear()
        }
    }
}
