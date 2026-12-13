package com.visualzyzy.chuxingdazi.data.appfunctions.route

import android.app.PendingIntent
import com.visualzyzy.chuxingdazi.data.appfunctions.common.AppFunctionFailure
import com.visualzyzy.chuxingdazi.data.appfunctions.common.AppFunctionWriteGate
import com.visualzyzy.chuxingdazi.data.appfunctions.common.ConfirmationBinding
import com.visualzyzy.chuxingdazi.data.appfunctions.common.ConfirmationResult
import com.visualzyzy.chuxingdazi.data.appfunctions.common.ConfirmationStore
import com.visualzyzy.chuxingdazi.data.appfunctions.model.OpenNavigationEntryParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.PrepareNavigationParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.PrepareNavigationResult
import com.visualzyzy.chuxingdazi.data.appfunctions.model.RouteSchemeSummary
import com.visualzyzy.chuxingdazi.data.navi.HandoffInUseException
import com.visualzyzy.chuxingdazi.data.navi.HandoffLookup
import com.visualzyzy.chuxingdazi.data.navi.NavPermissionPreflight
import com.visualzyzy.chuxingdazi.data.navi.NavigationHandoffRepository
import com.visualzyzy.chuxingdazi.data.navi.NaviReadyOutcome
import com.visualzyzy.chuxingdazi.data.tencent.RouteScheme
import com.visualzyzy.chuxingdazi.data.tencent.TravelMode
import java.security.MessageDigest
import java.util.Locale
import javax.inject.Inject
import kotlinx.coroutines.CancellationException

/**
 * 导航准备的应用服务（AppFunction `prepareNavigation`、`openNavigationEntry` 与
 * `openLocationPermissionEntry` 的领域实现）。
 *
 * `prepareNavigation` 固定顺序（与契约 §1.13 一致，不可调换）：
 * 1. 读方案句柄（过期/未知 → 不存在）；
 * 2. 校验方案序号；
 * 3. 定位权限（缺 → 返回 `REQUIRES_PERMISSION`，**不初始化引擎、不重算、不建交接**）；
 * 4. 公交断链/降级二次确认（不通过 → `REQUIRES_CONFIRMATION`，不建交接）；
 * 5. 创建交接并返回 `READY` 与 `handoffId`（不返回入口本身）。
 *
 * `openNavigationEntry` 只对交接 `peek` 校验并现造 `PendingIntent`，不消费、不作废交接；
 * `openLocationPermissionEntry` 直接返回授权入口。两者都不初始化引擎、不算路、不写业务库。
 *
 * 驾/步/骑在权限通过后按存储的原请求让导航引擎重算；公交直接复用存储的 `RouteScheme`
 * （按 `schemeIndex`），不重算几何。
 *
 * 创建交接（以及公交断链/降级分支的确认 token 消费/签发）在写闸门（与「清空数据」同一把）
 * 内进行，并先复核路线方案仍在：等引擎算路期间不持有闸门，不会拖住其它写入；闸门只罩住
 * 「复核方案 → 确认 token → 建交接」这一小段。公交断链/降级分支在 token 已消费后若建交接
 * 遇占用冲突（[HandoffInUseException]），在同一闸门内按同一绑定重签 token 并返回
 * `REQUIRES_CONFIRMATION`，避免一次性 token 因暂时冲突作废而被迫重新预览。
 *
 * 本类不引用 `androidx.appfunctions`，只抛内部 [AppFunctionFailure]；单测可注入假方案、
 * 假引擎、假交接仓库与假 PendingIntent 工厂。
 */
class NavigationAppOperations @Inject constructor(
    private val routePlanReader: RoutePlanReader,
    private val handoffRepository: NavigationHandoffRepository,
    private val confirmationStore: ConfirmationStore,
    private val engine: NavigationEngineGateway,
    private val intentFactory: NavigationIntentFactory,
    private val permissionSource: NavPermissionSource,
    private val tuning: NavigationTuning,
) {

    /**
     * 准备一次应用内导航。
     *
     * 失败语义：句柄不存在/过期/篡改 → `ELEMENT_NOT_FOUND`（入口映射 1500）；方案序号缺失或
     * 越界 → `INVALID_ARGUMENT`（1001）；已有导航交接处于占用中或公交交接容量均被占用 →
     * `LIMIT_EXCEEDED`（入口映射 1501，提示稍后重试）；其中公交断链/降级分支在确认 token 已
     * 消费后建交接遇占用冲突时，不丢确认能力，改为按同一绑定重签 token 返回
     * `REQUIRES_CONFIRMATION`；引擎初始化/算路失败或超时、交接落盘意外失败 → `INTERNAL`（3000）。
     */
    suspend fun prepareNavigation(params: PrepareNavigationParams): PrepareNavigationResult {
        val routePlanId = params.routePlanId?.trim().orEmpty()
        if (routePlanId.isEmpty()) {
            throw AppFunctionFailure.invalidArgument("routePlanId 必填；请先调用 planRoute 获取")
        }
        val plan = loadPlan(routePlanId)
            ?: throw AppFunctionFailure.elementNotFound("路线方案不存在或已过期，请重新算路")

        val schemeIndex = params.schemeIndex
            ?: throw AppFunctionFailure.invalidArgument("schemeIndex 必填；请传从 0 开始的方案序号")
        if (schemeIndex < 0 || schemeIndex >= plan.schemes.size) {
            throw AppFunctionFailure.invalidArgument(
                "schemeIndex 越界：本次共有 ${plan.schemes.size} 个方案（序号 0..${plan.schemes.size - 1}）",
            )
        }
        val scheme = plan.schemes[schemeIndex]
        val mode = parseMode(plan.mode)
        val summary = scheme.toRouteSchemeSummary(schemeIndex)

        // 权限门：必须在任何引擎初始化/重算/交接创建之前。
        val decision = NavPermissionPreflight.evaluate(permissionSource.state())
        if (decision.requiresPermission) {
            return PrepareNavigationResult(
                status = STATUS_REQUIRES_PERMISSION,
                handoffId = null,
                missingPermissions = decision.missingPermissions,
                scheme = null,
                warnings = emptyList(),
                confirmationToken = null,
            )
        }

        // 公交断链/降级：两阶段确认，确认前不创建交接。
        if (mode == TravelMode.TRANSIT) {
            val riskDigest = transitRiskDigest(scheme)
            if (riskDigest == null) {
                return ready(
                    plan = plan,
                    schemeIndex = schemeIndex,
                    mode = mode,
                    summary = summary,
                    engineRouteId = null,
                )
            }
            val binding = ConfirmationBinding(
                functionName = FUNCTION_NAME,
                targetId = "$routePlanId#$schemeIndex",
                paramsDigest = riskDigest,
            )
            val supplied = params.confirmationToken?.trim().orEmpty()
            // 与「清空数据」同一把闸门：先复核方案仍存在，再消费/签发确认 token 并建交接；
            // 清空已发生时不会重新写出绑定已删方案的凭证文件，也不会留下指向已删方案的入口。
            return AppFunctionWriteGate.withWriteAccess {
                val fresh = loadPlan(plan.routePlanId)
                    ?: throw AppFunctionFailure.elementNotFound("路线方案不存在或已过期，请重新算路")
                val consumed = if (supplied.isEmpty()) {
                    null
                } else {
                    consumeToken(supplied, binding)
                }
                if (consumed != ConfirmationResult.CONSUMED) {
                    // token 缺失/过期/被替换/绑定不一致：重新签发，要求按最新影响重新确认。
                    confirmationRequired(
                        plan = fresh,
                        schemeIndex = schemeIndex,
                        scheme = scheme,
                        summary = summary,
                        token = issueToken(binding),
                    )
                } else {
                    when (
                        val created = createHandoffAttempt(
                            plan = fresh,
                            schemeIndex = schemeIndex,
                            mode = mode,
                            engineRouteId = null,
                        )
                    ) {
                        is HandoffCreationOutcome.Created -> readyResult(
                            handoffId = created.handoffId,
                            plan = fresh,
                            schemeIndex = schemeIndex,
                            summary = summary,
                        )
                        HandoffCreationOutcome.InUse -> {
                            // token 已一次性消费，但交接因占用冲突未建成：按同一绑定重签并返回
                            // 与首次确认相同形态的结果，调用方用新 token 重试即可，不必重新预览。
                            confirmationRequired(
                                plan = fresh,
                                schemeIndex = schemeIndex,
                                scheme = scheme,
                                summary = summary,
                                token = issueToken(binding),
                            )
                        }
                    }
                }
            }
        }

        // 驾/步/骑：先等引擎就绪（可超时），再按原请求重算。
        when (val ready = engine.awaitReady(tuning.readyTimeoutMs)) {
            NaviReadyOutcome.Ready -> Unit
            is NaviReadyOutcome.Failed ->
                throw AppFunctionFailure.internal("导航引擎初始化失败：${ready.message}")
            NaviReadyOutcome.Timeout ->
                throw AppFunctionFailure.internal("导航引擎初始化超时，请稍后重试")
        }
        val planned = engine.planRoute(plan.request, tuning.planTimeoutMs)
        val engineRouteId = when (planned) {
            is EnginePlanResult.Success -> planned.routeId
            is EnginePlanResult.Failure ->
                throw AppFunctionFailure.internal("导航算路失败：${planned.message}")
            EnginePlanResult.Timeout ->
                throw AppFunctionFailure.internal("导航算路超时，请检查网络后重试")
        }

        return ready(
            plan = plan,
            schemeIndex = schemeIndex,
            mode = mode,
            summary = summary,
            engineRouteId = engineRouteId,
        )
    }

    /**
     * 领取一次导航入口：校验 `handoffId` 仍有效并返回可点的 `PendingIntent`。
     *
     * 只 `peek` 校验，不消费、不作废交接；同一 `handoffId` 可重复领取。交接有效后再复核
     * 其指向的路线方案仍在，避免返回点开后立即失效的入口。
     * 失败语义：`handoffId` 空白 → `INVALID_ARGUMENT`（1001）；过期/被替换/已使用/无效/
     * 方案已不存在 → `ELEMENT_NOT_FOUND`（1500，文案区分）；读取交接或创建入口的意外失败 →
     * `INTERNAL`（3000）；协程取消原样上抛。不初始化引擎、不算路、不写业务库。
     */
    suspend fun openNavigationEntry(params: OpenNavigationEntryParams): PendingIntent {
        val handoffId = params.handoffId?.trim().orEmpty()
        if (handoffId.isEmpty()) {
            throw AppFunctionFailure.invalidArgument("handoffId 必填；请先调用 prepareNavigation 准备导航")
        }
        val lookup = try {
            handoffRepository.peek(handoffId)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Exception) {
            throw AppFunctionFailure.internal("读取导航交接失败", error)
        }
        val handoff = when (lookup) {
            is HandoffLookup.Valid -> lookup.handoff
            HandoffLookup.Expired ->
                throw AppFunctionFailure.elementNotFound("导航入口已过期，请重新准备导航")
            HandoffLookup.Superseded ->
                throw AppFunctionFailure.elementNotFound("导航入口已被新的导航请求替换，请重新准备导航")
            HandoffLookup.Consumed ->
                throw AppFunctionFailure.elementNotFound("导航入口已使用过，请重新准备导航")
            HandoffLookup.NotFound ->
                throw AppFunctionFailure.elementNotFound("导航入口无效或已失效，请重新准备导航")
        }
        // 交接自身仍在有效期内，但方案可能已被清空/过期：先复核方案仍在，避免返回一个
        // 点开后才失败的入口。只读复核，不初始化引擎、不写业务库。
        loadPlan(handoff.routePlanId)
            ?: throw AppFunctionFailure.elementNotFound("路线方案已过期，请重新规划")
        return try {
            intentFactory.handoffIntent(handoff.handoffId, handoff.requestCode)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Exception) {
            throw AppFunctionFailure.internal("创建导航入口失败", error)
        }
    }

    /**
     * 领取定位授权入口：返回指向本应用授权跳板的 `PendingIntent`。
     *
     * 不检查当前权限状态（已授权时由跳板提示并结束）；不初始化引擎、不算路、不创建交接。
     * 创建入口的意外失败 → `INTERNAL`（3000）；协程取消原样上抛。
     */
    suspend fun openLocationPermissionEntry(): PendingIntent = try {
        intentFactory.permissionIntent()
    } catch (cancel: CancellationException) {
        throw cancel
    } catch (error: Exception) {
        throw AppFunctionFailure.internal("创建授权入口失败", error)
    }

    private suspend fun ready(
        plan: StoredRoutePlan,
        schemeIndex: Int,
        mode: TravelMode,
        summary: RouteSchemeSummary,
        engineRouteId: String?,
    ): PrepareNavigationResult = AppFunctionWriteGate.withWriteAccess {
        // 与「清空数据」同一把闸门，且先于建交接：清空会连路线方案一起删掉。等引擎算路期间
        // 可能刚发生过一次清空，那时再建交接就留下一个指向已删方案的导航入口。
        val fresh = loadPlan(plan.routePlanId)
            ?: throw AppFunctionFailure.elementNotFound("路线方案不存在或已过期，请重新算路")
        createHandoffLocked(
            plan = fresh,
            schemeIndex = schemeIndex,
            mode = mode,
            summary = summary,
            engineRouteId = engineRouteId,
        )
    }

    /** 建交接与构造 READY 结果；调用方必须已持有 [AppFunctionWriteGate] 并复核方案仍在。 */
    private suspend fun createHandoffLocked(
        plan: StoredRoutePlan,
        schemeIndex: Int,
        mode: TravelMode,
        summary: RouteSchemeSummary,
        engineRouteId: String?,
    ): PrepareNavigationResult = when (
        val created = createHandoffAttempt(plan, schemeIndex, mode, engineRouteId)
    ) {
        is HandoffCreationOutcome.Created -> readyResult(
            handoffId = created.handoffId,
            plan = plan,
            schemeIndex = schemeIndex,
            summary = summary,
        )
        // 旧交接仍被占用或公交容量已满：属于可重试的暂时冲突，不能泛化成内部错误。
        HandoffCreationOutcome.InUse ->
            throw AppFunctionFailure.limitExceeded("导航交接正在使用，请稍后重试")
    }

    /**
     * 尝试创建交接；调用方必须已持有 [AppFunctionWriteGate] 并复核方案仍在。
     * 占用冲突作为可预期结果返回，由调用方决定映射为 1501 或重签确认 token。
     */
    private suspend fun createHandoffAttempt(
        plan: StoredRoutePlan,
        schemeIndex: Int,
        mode: TravelMode,
        engineRouteId: String?,
    ): HandoffCreationOutcome {
        if (plan.expiresAtEpochMs <= tuning.clock()) {
            throw AppFunctionFailure.elementNotFound("路线方案已过期，请重新规划")
        }
        return try {
            val handoff = handoffRepository.create(
                routePlanId = plan.routePlanId,
                schemeIndex = schemeIndex,
                mode = mode.name,
                engineRouteId = engineRouteId,
                maxExpiresAtEpochMs = plan.expiresAtEpochMs,
            )
            HandoffCreationOutcome.Created(handoff.handoffId)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (failure: AppFunctionFailure) {
            throw failure
        } catch (inUse: HandoffInUseException) {
            HandoffCreationOutcome.InUse
        } catch (error: Exception) {
            throw AppFunctionFailure.internal("导航交接创建失败", error)
        }
    }

    private fun readyResult(
        handoffId: String,
        plan: StoredRoutePlan,
        schemeIndex: Int,
        summary: RouteSchemeSummary,
    ): PrepareNavigationResult = PrepareNavigationResult(
        status = STATUS_READY,
        handoffId = handoffId,
        missingPermissions = emptyList(),
        scheme = summary,
        warnings = warningsFor(plan, schemeIndex),
        confirmationToken = null,
    )

    private fun confirmationRequired(
        plan: StoredRoutePlan,
        schemeIndex: Int,
        scheme: RouteScheme,
        summary: RouteSchemeSummary,
        token: String,
    ): PrepareNavigationResult = PrepareNavigationResult(
        status = STATUS_REQUIRES_CONFIRMATION,
        handoffId = null,
        missingPermissions = emptyList(),
        scheme = summary,
        warnings = impactWarnings(scheme, warningsFor(plan, schemeIndex)),
        confirmationToken = token,
    )

    private fun parseMode(raw: String): TravelMode =
        runCatching { TravelMode.valueOf(raw.trim().uppercase(Locale.US)) }.getOrNull()
            ?: throw AppFunctionFailure.internal("方案数据损坏：未知出行方式 $raw")

    private suspend fun issueToken(binding: ConfirmationBinding): String = try {
        confirmationStore.issue(binding)
    } catch (cancel: CancellationException) {
        throw cancel
    } catch (failure: AppFunctionFailure) {
        throw failure
    } catch (error: Exception) {
        throw AppFunctionFailure.internal("确认信息保存失败", error)
    }

    private suspend fun consumeToken(
        token: String,
        binding: ConfirmationBinding,
    ): ConfirmationResult = try {
        confirmationStore.consume(token, binding)
    } catch (cancel: CancellationException) {
        throw cancel
    } catch (failure: AppFunctionFailure) {
        throw failure
    } catch (error: Exception) {
        // 读文件失败按「未确认」处理：重新签发并要求再次确认，失败方向安全。
        ConfirmationResult.NOT_FOUND
    }

    private suspend fun loadPlan(routePlanId: String): StoredRoutePlan? = try {
        routePlanReader.load(routePlanId)
    } catch (cancel: CancellationException) {
        throw cancel
    } catch (failure: AppFunctionFailure) {
        throw failure
    } catch (error: Exception) {
        throw AppFunctionFailure.internal("读取路线方案失败", error)
    }

    /**
     * 按所选方案过滤落盘警示：多方案时只保留本方案带「方案 N：」前缀的条目并去掉前缀，
     * 单方案原样返回；其它方案的警示不会混入本次结果。
     */
    private fun warningsFor(plan: StoredRoutePlan, schemeIndex: Int): List<String> {
        if (plan.schemes.size <= 1) return plan.warnings
        val prefix = "方案 ${schemeIndex + 1}："
        return plan.warnings
            .filter { it.startsWith(prefix) }
            .map { it.removePrefix(prefix) }
    }

    private fun impactWarnings(scheme: RouteScheme, stored: List<String>): List<String> {
        val out = mutableListOf<String>()
        out += "该公交方案包含断链或降级段，确认后将按该方案开始公交导航"
        val failures = scheme.transitLegFailures.distinct().sorted()
        if (failures.isNotEmpty()) {
            out += "断链段：" + failures.joinToString("、") { "第 ${it + 1} 段无公交" }
        }
        val degraded = scheme.steps.withIndex().filter { it.value.degraded }.map { it.index }
        if (degraded.isNotEmpty()) {
            out += "降级为步行替代的段：" + degraded.joinToString("、") { "第 ${it + 1} 段" }
        }
        out += stored
        return out.distinct()
    }

    private companion object {
        const val FUNCTION_NAME = "prepareNavigation"
        const val STATUS_READY = "READY"
        const val STATUS_REQUIRES_PERMISSION = "REQUIRES_PERMISSION"
        const val STATUS_REQUIRES_CONFIRMATION = "REQUIRES_CONFIRMATION"
    }
}

/** 交接创建结果：占用冲突是可重试的可预期态，与其它失败区分。 */
private sealed interface HandoffCreationOutcome {
    data class Created(val handoffId: String) : HandoffCreationOutcome
    data object InUse : HandoffCreationOutcome
}

/**
 * 公交方案的风险特征哈希：断链段号 + 降级段号 + 段数。
 *
 * 作为确认 token 的 `paramsDigest`：只要方案形态变化（断链/降级集合或段数不同），
 * 旧 token 就会失配并要求重新预览。没有风险时返回 null（不需要确认）。
 */
internal fun transitRiskDigest(scheme: RouteScheme): String? {
    val failures = scheme.transitLegFailures.distinct().sorted()
    val degraded = scheme.steps.withIndex().filter { it.value.degraded }.map { it.index }
    if (failures.isEmpty() && degraded.isEmpty()) return null
    val canonical = "failures=$failures;degraded=$degraded;steps=${scheme.steps.size}"
    val digest = MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray(Charsets.UTF_8))
    return digest.joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }
}
