package com.visualzyzy.chuxingdazi.ui.navi

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.visualzyzy.chuxingdazi.data.appfunctions.route.RoutePlanStore
import com.visualzyzy.chuxingdazi.data.navi.HandoffLaunchDecision
import com.visualzyzy.chuxingdazi.data.navi.HandoffLaunchGuard
import com.visualzyzy.chuxingdazi.data.navi.HandoffLookup
import com.visualzyzy.chuxingdazi.data.navi.NavPermissionPreflight
import com.visualzyzy.chuxingdazi.data.navi.NaviSdk
import com.visualzyzy.chuxingdazi.data.navi.NavigationHandoff
import com.visualzyzy.chuxingdazi.data.navi.NavigationHandoffRepository
import com.visualzyzy.chuxingdazi.data.navi.NodeLite
import com.visualzyzy.chuxingdazi.data.navi.PendingBusGuide
import com.visualzyzy.chuxingdazi.data.navi.SystemTtsBridge
import dagger.hilt.android.AndroidEntryPoint
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * `prepareNavigation` 的非导出跳板：唯一职责是「校验交接 → 复核权限 → 原子占用 → 启动导航页 → 提交消费」。
 *
 * 为什么需要它：`PendingIntent` 必须落在本应用的显式组件上，而导航页绝不能导出；
 * 跳板是 Activity，能在交接时刻（而不是 AI 调用时刻）重新检查权限，并就地弹出系统授权框。
 *
 * 失败态（任何一条都不崩溃、不死循环）：
 * - 交接未知/已使用/被新的驾/步/骑交接替换/过期/进程重启 → Toast 说明后 finish；
 * - 权限被拒 → 说明后 finish；系统已不再弹授权框（选过「不再询问」或多次拒绝）时，
 *   说明之外顺带打开系统应用详情页，否则没有开启权限的入口；
 * - 方案已过期/方案序号失效/引擎路线丢失/导航方式无效 → 说明后 finish；只有作废落盘成功
 *   才视为永久失效，作废写盘失败时释放占用并提示按可重试失败处理；
 * - 启动过程异常或取消/页面销毁 → 释放占用，交接在有效期内保留可重试。
 *
 * 只有「导航页启动成功」才提交消费；启动失败、取消或页面销毁时释放占用，
 * 允许用户在有效期内重发。
 */
@AndroidEntryPoint
class AppFunctionHandoffActivity : ComponentActivity() {

    companion object {
        private const val TAG = "AppFunctionHandoff"

        const val ACTION_HANDOFF = "com.visualzyzy.chuxingdazi.action.APP_FUNCTION_HANDOFF"
        const val ACTION_PERMISSION = "com.visualzyzy.chuxingdazi.action.APP_FUNCTION_NAV_PERMISSION"
        const val EXTRA_HANDOFF_ID = "app_function_handoff_id"

        /** 授权入口保留码；交接码从 1 起单调分配，二者不冲突。 */
        const val REQUEST_CODE_PERMISSION_ENTRY = 0x4150 // "AP"

        /** 进程内防重：同一个 handoffId 只允许一个跳板实例进入启动段。 */
        private val inFlight = ConcurrentHashMap<String, Boolean>()

        /**
         * 本进程已启动过导航的 handoffId（保留最近 64 个）：落盘作废失败时仍保证同一交接
         * 不会被再次启动。访问统一在其自身锁内完成。
         */
        private const val LAUNCHED_HISTORY_LIMIT = 64
        private val launchedHandoffIds = object : LinkedHashMap<String, Boolean>(LAUNCHED_HISTORY_LIMIT + 1, 0.75f) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?): Boolean =
                size > LAUNCHED_HISTORY_LIMIT
        }

        private const val HANDOFF_WRITE_MAX_ATTEMPTS = 3
        private const val HANDOFF_WRITE_RETRY_DELAY_MS = 100L

        private const val STATE_HANDLING = "handoff_state_handling"
        private const val STATE_AWAITING_PERMISSION = "handoff_state_awaiting_permission"
        private const val STATE_PENDING_ACTION = "handoff_state_pending_action"
        private const val STATE_PENDING_HANDOFF_ID = "handoff_state_pending_handoff_id"
        private const val STATE_REQUEST_ACTION = "handoff_state_request_action"
        private const val STATE_REQUEST_HANDOFF_ID = "handoff_state_request_handoff_id"
    }

    /** 授权申请结果：区分授权成功、真实拒绝与用户取消系统授权框。 */
    private data class PermissionOutcome(val granted: Boolean, val cancelled: Boolean)

    /** 启动尝试结果：已启动页面、可重试失败（释放占用），或已作废交接并结束（不可恢复失败）。 */
    private enum class LaunchAttempt { STARTED, RETRYABLE_FAILURE, PERMANENT_FAILURE }

    @Inject
    lateinit var handoffRepository: NavigationHandoffRepository

    @Inject
    lateinit var routePlanStore: RoutePlanStore

    private var pendingPermissionResult: ((PermissionOutcome) -> Unit)? = null
    private var pendingAction: String? = null
    private var pendingHandoffId: String? = null
    private var requestAction: String? = null
    private var requestHandoffId: String? = null

    /** 本实例已接纳请求后不再重入；跳板按一次请求使用，处理完即 finish。 */
    private var handlingIntent = false

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { results ->
        val callback = pendingPermissionResult
        pendingPermissionResult = null
        pendingAction = null
        pendingHandoffId = null
        if (callback == null) {
            // 结果到达时已没有等待者（典型：授权过程中页面被系统重建且状态缺失）。
            // 正在处理其它请求时不能误结束；否则直接结束，避免留下一个透明的空页面。
            if (!handlingIntent) finish()
        } else {
            val granted = hasFineLocation() ||
                results[Manifest.permission.ACCESS_FINE_LOCATION] == true
            // 系统授权框被取消时回调结果为空；真实拒绝会带回对应权限的 false。
            val cancelled = !granted && results.isEmpty()
            callback(PermissionOutcome(granted = granted, cancelled = cancelled))
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 透明的无界面 Activity：权限框与 Toast 由系统/本页负责，不 inflate 任何内容。
        if (savedInstanceState != null) {
            if (!isSameRestoredRequest(savedInstanceState, intent)) {
                // 进程恢复旧状态的同时带来了新的请求：旧授权等待不再续接，按新请求重新处理，
                // 避免新请求被静默丢弃、旧等待状态长期占住实例。
                if (acceptIntent(intent)) processIntent(intent)
                return
            }
            restoreAfterRecreation(savedInstanceState)
            return
        }
        if (acceptIntent(intent)) processIntent(intent)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_HANDLING, handlingIntent)
        outState.putBoolean(STATE_AWAITING_PERMISSION, pendingPermissionResult != null)
        outState.putString(STATE_PENDING_ACTION, pendingAction)
        outState.putString(STATE_PENDING_HANDOFF_ID, pendingHandoffId)
        outState.putString(STATE_REQUEST_ACTION, requestAction)
        outState.putString(STATE_REQUEST_HANDOFF_ID, requestHandoffId)
    }

    /** 重建时传入的 Intent 是否仍是已保存状态所对应的那次请求。 */
    private fun isSameRestoredRequest(savedInstanceState: Bundle, incoming: Intent?): Boolean {
        val savedAction = savedInstanceState.getString(STATE_REQUEST_ACTION) ?: return true
        if (incoming?.action != savedAction) return false
        if (savedAction == ACTION_HANDOFF) {
            val savedId = savedInstanceState.getString(STATE_REQUEST_HANDOFF_ID).orEmpty()
            val incomingId = incoming.getStringExtra(EXTRA_HANDOFF_ID).orEmpty().trim()
            return savedId == incomingId
        }
        return true
    }

    /**
     * 系统重建（配置变化等）：不重放已处理的 Intent。
     *
     * 等待授权结果时保持存活，并恢复授权到达后的续跑操作（不重新弹授权框）；
     * 已在启动流程中的协程随旧实例销毁而结束，新实例直接结束，避免重复启动。
     */
    private fun restoreAfterRecreation(savedInstanceState: Bundle) {
        handlingIntent = savedInstanceState.getBoolean(STATE_HANDLING, false)
        val awaitingPermission = savedInstanceState.getBoolean(STATE_AWAITING_PERMISSION, false)
        if (!handlingIntent || !awaitingPermission) {
            finish()
            return
        }
        val action = savedInstanceState.getString(STATE_PENDING_ACTION)
        val handoffId = savedInstanceState.getString(STATE_PENDING_HANDOFF_ID)
        pendingAction = action
        pendingHandoffId = handoffId
        pendingPermissionResult = when (action) {
            ACTION_PERMISSION -> { outcome: PermissionOutcome ->
                completePermissionOnly(outcome)
            }
            ACTION_HANDOFF -> handoffId?.takeIf { it.isNotBlank() }?.let { id ->
                { outcome: PermissionOutcome -> completeHandoffAfterPermission(id, outcome) }
            }
            else -> null
        }
        if (pendingPermissionResult == null) finish()
    }

    /** singleTop 实例存活时新交接/授权 PendingIntent 走这里，避免被静默丢弃。 */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // 只有真正接纳的请求才替换当前 intent；被过忙守卫丢弃的 Intent 不能留给后续重建重放。
        if (acceptIntent(intent)) {
            setIntent(intent)
            processIntent(intent)
        }
    }

    /** 过忙/结束态守卫：返回 true 表示已接纳并开始处理。 */
    private fun acceptIntent(intent: Intent?): Boolean {
        // 实例正在结束（请求已处理完或已失败）：此时没有任何请求在处理，与「处理中」分开判断，
        // 只留日志，避免把「已结束」说成「正在处理」。
        if (isFinishing) {
            Log.w(TAG, "跳板正在结束，丢弃新请求：action=${intent?.action}")
            return false
        }
        // 正等授权结果或已进入启动流程时，新 intent 不重入：覆盖 pendingPermissionResult
        // 会让前一个请求被静默丢弃，且结果会喂给后一个请求的回调。
        if (handlingIntent || pendingPermissionResult != null) {
            Log.w(TAG, "上一个导航请求仍在处理，丢弃新请求：action=${intent?.action}")
            toast("正在处理上一个导航请求")
            return false
        }
        handlingIntent = true
        requestAction = intent?.action
        requestHandoffId = intent?.getStringExtra(EXTRA_HANDOFF_ID)?.trim()?.takeIf { it.isNotEmpty() }
        return true
    }

    private fun processIntent(intent: Intent?) {
        try {
            when (intent?.action) {
                ACTION_PERMISSION -> handlePermissionOnly()
                ACTION_HANDOFF -> handleHandoff(intent?.getStringExtra(EXTRA_HANDOFF_ID))
                else -> failAndFinish("导航请求无效，请重新发起")
            }
        } catch (error: Exception) {
            failAndFinish("导航启动失败，请重新发起")
        }
    }

    // ---------------- 授权入口 ----------------

    /** 仅申请权限：授权成功后 finish，由智能体用同一个 routePlanId 重试。 */
    private fun handlePermissionOnly() {
        // 未授权且没问过时，结论只会是 REQUEST 或 SHOW_RATIONALE_THEN_REQUEST，都直接弹系统框
        // （跳板不展示额外的说明弹窗）。
        when (NavPermissionPreflight.evaluate(permissionState()).action) {
            NavPermissionPreflight.Action.PROCEED -> {
                toast("已获得定位权限，请重新发起导航")
                finish()
            }
            else -> requestNavigationPermissions(ACTION_PERMISSION, null) { outcome ->
                completePermissionOnly(outcome)
            }
        }
    }

    private fun completePermissionOnly(outcome: PermissionOutcome) {
        if (outcome.granted) {
            toast("已获得定位权限，请重新发起导航")
            finish()
        } else {
            finishAfterPermissionDenied("未获得定位权限，导航仍需要精确定位", cancelled = outcome.cancelled)
        }
    }

    // ---------------- 交接入口 ----------------

    private fun handleHandoff(handoffId: String?) {
        val id = handoffId?.trim().orEmpty()
        if (id.isEmpty()) {
            failAndFinish("导航请求无效，请重新发起")
            return
        }
        // 本进程已启动过该交接（即使落盘作废失败）：按已使用拒绝，避免同一 PendingIntent 重复启动。
        if (isLaunchRecorded(id)) {
            reportRejected(HandoffLookup.Consumed)
            return
        }
        lifecycleScope.launch {
            try {
                when (val lookup = handoffRepository.peek(id)) {
                    is HandoffLookup.Valid -> onHandoffValid(lookup.handoff)
                    else -> reportRejected(lookup)
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                failAndFinish("导航请求校验失败，请重新发起")
            }
        }
    }

    private suspend fun onHandoffValid(handoff: NavigationHandoff) {
        when (NavPermissionPreflight.evaluate(permissionState()).action) {
            NavPermissionPreflight.Action.PROCEED ->
                launchAfterRevalidation(handoff.handoffId)
            else -> requestNavigationPermissions(ACTION_HANDOFF, handoff.handoffId) { outcome ->
                completeHandoffAfterPermission(handoff.handoffId, outcome)
            }
        }
    }

    private fun completeHandoffAfterPermission(handoffId: String, outcome: PermissionOutcome) {
        if (outcome.granted) {
            // 交接未消费，但授权期间可能已被新交接替换/过期：启动前必须重新复核。
            lifecycleScope.launch {
                try {
                    launchAfterRevalidation(handoffId)
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (error: Exception) {
                    failAndFinish("导航启动失败，请重新发起")
                }
            }
        } else {
            // 交接保留（未启动），用户可在有效期内重新点导航入口。
            finishAfterPermissionDenied("未获得定位权限，导航未开始", cancelled = outcome.cancelled)
        }
    }

    /** 启动前复核并原子占用交接：只有仍可占用的当前有效交接才进入启动。 */
    private suspend fun launchAfterRevalidation(handoffId: String) {
        if (isLaunchRecorded(handoffId)) {
            reportRejected(HandoffLookup.Consumed)
            return
        }
        // 另一流程已持有启动段槽位时在占用前结束，不为同一交接重复 claim。
        if (inFlight.containsKey(handoffId)) {
            toast("正在打开导航…")
            finish()
            return
        }
        val decision = try {
            HandoffLaunchGuard.revalidate(handoffRepository, handoffId)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Exception) {
            failAndFinish("导航启动失败，请重新发起")
            return
        }
        when (decision) {
            is HandoffLaunchDecision.Launch -> launchClaimedNavigation(decision.handoff)
            is HandoffLaunchDecision.Reject -> reportRejected(decision.lookup)
        }
    }

    private fun reportRejected(lookup: HandoffLookup) {
        when (lookup) {
            HandoffLookup.Expired -> failAndFinish("导航请求已过期，请重新发起")
            HandoffLookup.Superseded -> failAndFinish("该导航请求已被新的请求替换，请重新发起")
            HandoffLookup.Consumed -> failAndFinish("该导航请求已使用，请重新发起")
            HandoffLookup.NotFound -> failAndFinish("导航请求无效或已失效，请重新发起")
            is HandoffLookup.Valid -> failAndFinish("导航请求无效，请重新发起")
        }
    }

    /**
     * 在已取得占用后启动导航：启动成功提交消费；不可恢复失败作废交接；其余失败、取消或
     * 页面销毁释放占用，使交接在有效期内仍可重试。
     *
     * 进入本方法说明本次 revalidate 的 claim 已成功占用该交接。取得 [inFlight] 槽位前
     * 早退（本进程已记录启动 / 另一流程已进入启动段）时，本次占用尚未移交启动流程，必须
     * 当场释放；取得槽位后的释放责任仍只在 finally 中由实际取得槽位的流程承担，避免重复释放。
     */
    private suspend fun launchClaimedNavigation(handoff: NavigationHandoff) {
        val handoffId = handoff.handoffId
        var started = false
        var permanentlyInvalidated = false
        var inFlightSlot = false
        try {
            if (isLaunchRecorded(handoffId)) {
                releaseHandoffWithRetry(handoffId)
                reportRejected(HandoffLookup.Consumed)
                return
            }
            if (inFlight.putIfAbsent(handoffId, true) != null) {
                releaseHandoffWithRetry(handoffId)
                toast("正在打开导航…")
                finish()
                return
            }
            inFlightSlot = true
            currentCoroutineContext().ensureActive()
            val outcome = when (handoff.mode) {
                "TRANSIT" -> launchBus(handoff)
                "DRIVING", "WALKING", "BIKING" -> launchEngineNavigation(handoff)
                else -> {
                    if (invalidateHandoffWithRetry(handoffId)) {
                        failAndFinish("导航请求无效，请重新发起")
                        LaunchAttempt.PERMANENT_FAILURE
                    } else {
                        failAndFinish("导航启动失败，请重新发起")
                        LaunchAttempt.RETRYABLE_FAILURE
                    }
                }
            }
            when (outcome) {
                LaunchAttempt.PERMANENT_FAILURE -> permanentlyInvalidated = true
                LaunchAttempt.RETRYABLE_FAILURE -> Unit
                LaunchAttempt.STARTED -> {
                    started = true
                    markLaunched(handoffId)
                    try {
                        commitHandoffWithRetry(handoffId)
                    } finally {
                        finish()
                    }
                }
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Exception) {
            failAndFinish("导航启动失败，请重新发起")
        } finally {
            if (inFlightSlot) inFlight.remove(handoffId)
            if (inFlightSlot && !started && !permanentlyInvalidated) {
                releaseHandoffWithRetry(handoffId)
            }
        }
    }

    private suspend fun launchBus(handoff: NavigationHandoff): LaunchAttempt {
        val plan = routePlanStore.load(handoff.routePlanId)
        if (plan == null) {
            if (!invalidateHandoffWithRetry(handoff.handoffId)) {
                failAndFinish("导航启动失败，请重新发起")
                return LaunchAttempt.RETRYABLE_FAILURE
            }
            failAndFinish("路线方案已过期，请重新规划")
            return LaunchAttempt.PERMANENT_FAILURE
        }
        if (handoff.schemeIndex !in plan.schemes.indices) {
            if (!invalidateHandoffWithRetry(handoff.handoffId)) {
                failAndFinish("导航启动失败，请重新发起")
                return LaunchAttempt.RETRYABLE_FAILURE
            }
            failAndFinish("路线方案已变化，请重新规划")
            return LaunchAttempt.PERMANENT_FAILURE
        }
        val request = plan.request
        try {
            // 进程级 pending 赋值与启动前预热均纳入 try：写入后任意启动前失败都要复位静态值。
            BusGuideActivity.pending = PendingBusGuide(
                scheme = plan.schemes[handoff.schemeIndex],
                originName = request.origin.name,
                dest = NodeLite(request.destination.name, request.destination.lat, request.destination.lng),
                waypoints = request.wayPoints.map { NodeLite(it.name, it.lat, it.lng) },
            )
            SystemTtsBridge.preheat(this)
            startActivity(
                Intent(this, BusGuideActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        } catch (error: Exception) {
            // 启动失败时清除本次写入的进程级静态值，避免后续手动打开的公交导航页读到残留方案。
            BusGuideActivity.pending = null
            throw error
        }
        return LaunchAttempt.STARTED
    }

    private suspend fun launchEngineNavigation(handoff: NavigationHandoff): LaunchAttempt {
        val routeId = handoff.engineRouteId
        if (routeId.isNullOrBlank()) {
            if (!invalidateHandoffWithRetry(handoff.handoffId)) {
                failAndFinish("导航启动失败，请重新发起")
                return LaunchAttempt.RETRYABLE_FAILURE
            }
            failAndFinish("导航路线已失效，请重新发起")
            return LaunchAttempt.PERMANENT_FAILURE
        }
        val mode = runCatching { NaviSdk.NaviTravelMode.valueOf(handoff.mode) }.getOrNull()
        if (mode == null) {
            if (!invalidateHandoffWithRetry(handoff.handoffId)) {
                failAndFinish("导航启动失败，请重新发起")
                return LaunchAttempt.RETRYABLE_FAILURE
            }
            failAndFinish("导航方式无效，请重新发起")
            return LaunchAttempt.PERMANENT_FAILURE
        }
        try {
            // 进程存活期内引擎路线 id 仍有效；进程重启时交接会因 processNonce 不匹配被判过期。
            // 进程级 pending 赋值与启动前预热均纳入 try：写入后任意启动前失败都要复位静态值。
            NaviSdk.pendingRouteId = routeId
            NaviSdk.pendingTravelMode = mode
            SystemTtsBridge.preheat(this)
            startActivity(
                Intent(this, NavGuideActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        } catch (error: Exception) {
            // 启动失败时清除本次写入的进程级静态值，避免后续手动打开的导航页读到残留路线。
            NaviSdk.pendingRouteId = null
            NaviSdk.pendingTravelMode = NaviSdk.NaviTravelMode.DRIVING
            throw error
        }
        return LaunchAttempt.STARTED
    }

    private fun isLaunchRecorded(handoffId: String): Boolean = synchronized(launchedHandoffIds) {
        launchedHandoffIds.containsKey(handoffId)
    }

    private fun markLaunched(handoffId: String) {
        synchronized(launchedHandoffIds) {
            launchedHandoffIds.remove(handoffId)
            launchedHandoffIds[handoffId] = true
        }
    }

    /**
     * 导航已启动后的交接提交消费：等待并检查结果，异常时有限次重试并记录日志。
     *
     * 提交段放在 NonCancellable 中：页面 finish/销毁引起的取消不能中断最终消费；仓库自身
     * 抛出的 CancellationException 原样上抛，不当作可重试的写入失败吞掉。
     */
    private suspend fun commitHandoffWithRetry(handoffId: String) {
        withContext(NonCancellable) {
            var attempt = 1
            while (true) {
                try {
                    val committed = handoffRepository.commit(handoffId)
                    if (!committed) {
                        Log.w(TAG, "提交交接消费未命中（可能已被替换或失效）：id=$handoffId")
                    }
                    return@withContext
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (error: Exception) {
                    Log.w(TAG, "提交交接消费失败（第 $attempt 次）：id=$handoffId", error)
                    if (attempt >= HANDOFF_WRITE_MAX_ATTEMPTS) {
                        Log.e(TAG, "提交交接消费重试耗尽：id=$handoffId", error)
                        return@withContext
                    }
                    delay(HANDOFF_WRITE_RETRY_DELAY_MS * attempt)
                    attempt += 1
                }
            }
        }
    }

    /**
     * 启动未成功时释放占用：等待并检查结果，异常时有限次重试并记录日志。
     *
     * 释放段同样置于 NonCancellable 中：页面销毁导致的协程取消也必须把占用释放回有效状态，
     * 让用户能在有效期内重试；释放不会复活已被替换/作废的旧交接。
     */
    private suspend fun releaseHandoffWithRetry(handoffId: String) {
        withContext(NonCancellable) {
            var attempt = 1
            while (true) {
                try {
                    val released = handoffRepository.release(handoffId)
                    if (!released) {
                        Log.i(TAG, "交接占用无需释放或已失效：id=$handoffId")
                    }
                    return@withContext
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (error: Exception) {
                    Log.w(TAG, "释放交接占用失败（第 $attempt 次）：id=$handoffId", error)
                    if (attempt >= HANDOFF_WRITE_MAX_ATTEMPTS) {
                        Log.e(TAG, "释放交接占用重试耗尽：id=$handoffId", error)
                        return@withContext
                    }
                    delay(HANDOFF_WRITE_RETRY_DELAY_MS * attempt)
                    attempt += 1
                }
            }
        }
    }

    /**
     * 不可恢复失败时的交接作废：等待并检查结果，异常时有限次重试并记录日志。
     *
     * 返回 true 仅表示 [NavigationHandoffRepository.invalidate] 确认交接已作废（已不在有效集合中，
     * 不再占用）；返回 false 表示未作废（写盘失败重试耗尽或条目已失效），此时调用方必须按可重试
     * 失败处理并在 finally 中释放占用。作废段放在 NonCancellable 中：页面 finish/销毁引起的取消
     * 不能中断作废；仓库自身抛出的 CancellationException 原样上抛，不当作可重试的写入失败吞掉。
     */
    private suspend fun invalidateHandoffWithRetry(handoffId: String): Boolean {
        return withContext(NonCancellable) {
            var attempt = 1
            var result = false
            while (true) {
                try {
                    val invalidated = handoffRepository.invalidate(handoffId)
                    if (!invalidated) {
                        Log.w(TAG, "作废交接未命中（可能已失效）：id=$handoffId")
                    }
                    result = invalidated
                    break
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (error: Exception) {
                    Log.w(TAG, "作废交接失败（第 $attempt 次）：id=$handoffId", error)
                    if (attempt >= HANDOFF_WRITE_MAX_ATTEMPTS) {
                        Log.e(TAG, "作废交接重试耗尽：id=$handoffId", error)
                        result = false
                        break
                    }
                    delay(HANDOFF_WRITE_RETRY_DELAY_MS * attempt)
                    attempt += 1
                }
            }
            result
        }
    }

    // ---------------- 权限 ----------------

    private fun permissionState(): NavPermissionPreflight.State {
        val fine = hasFineLocation()
        val coarse = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.ACCESS_COARSE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED
        return NavPermissionPreflight.State(
            fineGranted = fine,
            coarseGranted = coarse,
            shouldShowRationale = shouldShowRequestPermissionRationale(
                Manifest.permission.ACCESS_FINE_LOCATION,
            ),
            // 跳板不展示额外的说明弹窗：按「未问过」处理，让首次授权直接弹系统框。
            hasRequestedBefore = false,
        )
    }

    private fun hasFineLocation(): Boolean =
        ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.ACCESS_FINE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED

    /**
     * 授权被拒后的收尾：说明后结束。只有真实拒绝且系统已不再弹授权框时才打开系统应用详情页——
     * 那种情况下再点导航入口也不会出现授权框，不去系统设置就没有开启权限的途径；
     * 用户主动取消授权框（cancelled）仅提示结束，不跳设置。
     */
    private fun finishAfterPermissionDenied(message: String, cancelled: Boolean = false) {
        toast(message)
        if (!cancelled && cannotAskAgain()) openAppSettings()
        finish()
    }

    /**
     * 问过之后系统是否已不再弹授权框（选过「不再询问」或多次拒绝）。
     * 只能在申请结果回来之后判断：申请之前 `shouldShowRequestPermissionRationale=false`
     * 分不清「没问过」和「不再询问」。
     */
    private fun cannotAskAgain(): Boolean = NavPermissionPreflight.evaluate(
        permissionState().copy(hasRequestedBefore = true),
    ).action == NavPermissionPreflight.Action.SHOW_DENIED_EXPLANATION

    private fun requestNavigationPermissions(
        action: String,
        handoffId: String?,
        onResult: (PermissionOutcome) -> Unit,
    ) {
        pendingAction = action
        pendingHandoffId = handoffId
        pendingPermissionResult = onResult
        permissionLauncher.launch(NavPermissionPreflight.REQUESTED_PERMISSIONS.toTypedArray())
    }

    private fun openAppSettings() {
        runCatching {
            startActivity(
                Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", packageName, null),
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    private fun failAndFinish(message: String) {
        toast(message)
        finish()
    }
}
