package com.visualzyzy.chuxingdazi.ui.route

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tencent.tencentmap.mapsdk.maps.MapView
import com.tencent.tencentmap.mapsdk.maps.model.LatLng
import com.visualzyzy.chuxingdazi.data.navi.NavPermissionPreflight
import com.visualzyzy.chuxingdazi.data.tencent.OneShotLocator
import com.visualzyzy.chuxingdazi.data.tencent.RouteMapController
import com.visualzyzy.chuxingdazi.data.tencent.TravelMode
import com.visualzyzy.chuxingdazi.data.prefs.Prefs
import com.visualzyzy.chuxingdazi.ui.theme.Primary
import com.visualzyzy.chuxingdazi.ui.trip.TripTime
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

private val ROUTE_LINE_COLOR = 0xFF2A7DE1.toInt()

/** S10 路线规划（§6 S10）：顶部卡片（起/途经/终）+ 交通方式 + 地图 polyline + 底部方案面板。 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun RouteScreen(
    onClose: () -> Unit,
    onOpenWaypointPicker: () -> Unit,
    onOpenPointSearch: (target: String) -> Unit,
    onStartNavigation: (schemeIndex: Int) -> Unit = {},
    onPreview: () -> Unit = {}, // S30 路线预览（决策 #98）：点「预览」写快照并跳转独立页
) {
    val context = LocalContext.current
    val viewModel: RouteViewModel = hiltViewModel()
    val origin by viewModel.origin.collectAsStateWithLifecycle()
    val destination by viewModel.destination.collectAsStateWithLifecycle()
    val wayStops by viewModel.wayStops.collectAsStateWithLifecycle()
    val mode by viewModel.mode.collectAsStateWithLifecycle()
    val phase by viewModel.phase.collectAsStateWithLifecycle()
    val schemes by viewModel.schemes.collectAsStateWithLifecycle()
    val selectedScheme by viewModel.selectedScheme.collectAsStateWithLifecycle()
    val staleLine by viewModel.staleLine.collectAsStateWithLifecycle()
    val loading by viewModel.loading.collectAsStateWithLifecycle()
    val loadingTimeline by viewModel.loadingTimeline.collectAsStateWithLifecycle()
    val timelineIssue by viewModel.timelineIssue.collectAsStateWithLifecycle()
    val errorMsg by viewModel.errorMsg.collectAsStateWithLifecycle()
    val planFailDialogMsg by viewModel.planFailDialogMsg.collectAsStateWithLifecycle()
    val timelineBadge by viewModel.timelineBadge.collectAsStateWithLifecycle()
    val orderEdited by viewModel.orderEdited.collectAsStateWithLifecycle()
    val myLocationFailed by viewModel.myLocationFailed.collectAsStateWithLifecycle()
    val originRefreshing by viewModel.originRefreshing.collectAsStateWithLifecycle()
    val categoriesById by viewModel.categoriesById.collectAsStateWithLifecycle()
    val categories by viewModel.categories.collectAsStateWithLifecycle()

    val mapController = remember { RouteMapController() }
    var mapRetryToken by remember { mutableStateOf(0) }
    val mapState = com.visualzyzy.chuxingdazi.ui.map.rememberTencentMapState(context, mapRetryToken)
    var mapAttached by remember(mapState) { mutableStateOf(false) }
    var placePicker by remember { mutableStateOf<PickEndpoint?>(null) }
    var showNaviSheet by remember { mutableStateOf(false) }
    var navigationPlan by remember { mutableStateOf<RouteViewModel.ConfirmedPlan?>(null) }
    var sdkPlanning by remember { mutableStateOf(false) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var showNaviNotice by remember { mutableStateOf(false) }
    var pendingJumpApp by remember { mutableStateOf<com.visualzyzy.chuxingdazi.ui.navi.ExternalApp?>(null) }
    // S31 断链场景 A 预检（2026-11-26）：公交方案带算不出公交的段 → 进页前确认
    var pendingTransitBreak by remember { mutableStateOf<List<Int>?>(null) }
    var s20Seen by remember { mutableStateOf(true) }
    // S16 跳转丢途经点确认框「不再提示」：true = 有途经点跳转不再弹确认
    var viaDropAck by remember { mutableStateOf(false) }

    var originPermissionRequest by rememberSaveable { mutableStateOf<Long?>(null) }
    fun locateOriginNow(request: Long) {
        OneShotLocator.locate(context) { lat, lng ->
            viewModel.finishOriginLocation(request, lat, lng)
        }
    }
    val originLocateLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions(),
    ) { grants ->
        val request = originPermissionRequest
        originPermissionRequest = null
        if (request != null) {
            if (grants.values.any { it }) locateOriginNow(request)
            else viewModel.finishOriginLocation(request, null, null, denied = true)
        }
    }

    LaunchedEffect(Unit) {
        s20Seen = Prefs.s20NoticeSeen(context).first()
        viaDropAck = Prefs.viaDropConfirmAck(context).first()
        // 第九轮（2026-11-08）：S20 只在进入路线页时弹；点「开始导航」直接弹 S16，不再弹 S20
        if (!s20Seen && !viewModel.s20NoticeShown) {
            viewModel.s20NoticeShown = true
            showNaviNotice = true
        }
    }

    // 导航定位权限的会话状态：是否已经申请过一次（用来区分「从未问过」与系统不再弹框），
    // 以及当前要展示的权限说明（null = 不展示）。
    var naviAskedBefore by rememberSaveable { mutableStateOf(false) }
    var naviPermissionPrompt by remember { mutableStateOf<NavPermissionPreflight.Action?>(null) }

    fun currentNavigation(): RouteViewModel.ConfirmedPlan? =
        navigationPlan?.takeIf { it == viewModel.confirmedPlan() }

    fun clearNavigation() {
        navigationPlan = null
        showNaviSheet = false
        pendingJumpApp = null
        pendingTransitBreak = null
        naviPermissionPrompt = null
        sdkPlanning = false
    }

    LaunchedEffect(navigationPlan, phase, selectedScheme, origin, destination, mode, wayStops, originRefreshing) {
        if (navigationPlan != null && currentNavigation() == null) clearNavigation()
    }

    fun launchBusGuide() {
        val plan = currentNavigation() ?: return
        val input = plan.input
        val d = input.destination
        com.visualzyzy.chuxingdazi.ui.navi.BusGuideActivity.pending =
            com.visualzyzy.chuxingdazi.data.navi.PendingBusGuide(
                scheme = plan.scheme,
                originName = input.origin.name,
                dest = com.visualzyzy.chuxingdazi.data.navi.NodeLite(d.name, d.lat, d.lng),
                waypoints = input.waypoints.map {
                    com.visualzyzy.chuxingdazi.data.navi.NodeLite(it.name, it.lat, it.lng)
                },
            )
        clearNavigation()
        context.startActivity(
            android.content.Intent(context, com.visualzyzy.chuxingdazi.ui.navi.BusGuideActivity::class.java)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    // 导航定位权限的设备状态：精确/粗定位是否授权、系统是否还愿意弹框、本次会话是否问过。
    // 判定规则全在 NavPermissionPreflight（纯 Kotlin、无 Android 依赖），这里只取状态并执行动作。
    fun naviPermissionState(): NavPermissionPreflight.State {
        val fine = androidx.core.content.ContextCompat.checkSelfPermission(
            context,
            android.Manifest.permission.ACCESS_FINE_LOCATION,
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        val coarse = androidx.core.content.ContextCompat.checkSelfPermission(
            context,
            android.Manifest.permission.ACCESS_COARSE_LOCATION,
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        val rationale = context.findActivityOrNull()
            ?.shouldShowRequestPermissionRationale(android.Manifest.permission.ACCESS_FINE_LOCATION)
            ?: false
        return NavPermissionPreflight.State(
            fineGranted = fine,
            coarseGranted = coarse,
            shouldShowRationale = rationale,
            hasRequestedBefore = naviAskedBefore,
        )
    }

    val startInAppNavi: () -> Unit = naviStart@{
        val plan = currentNavigation() ?: return@naviStart
        val input = plan.input
        com.visualzyzy.chuxingdazi.data.navi.SystemTtsBridge.preheat(context)
        if (input.mode == TravelMode.TRANSIT) {
            if (plan.scheme.transitLegFailures.isNotEmpty()) {
                pendingTransitBreak = plan.scheme.transitLegFailures
            } else {
                launchBusGuide()
            }
            return@naviStart
        }
        sdkPlanning = true
        val o = input.origin
        val d = input.destination
        val sdk = com.visualzyzy.chuxingdazi.data.navi.NaviSdk
        sdk.ensureInit(
            context,
            onReady = {
                scope.launch ready@{
                    if (currentNavigation() !== plan || !sdkPlanning) return@ready
                    sdk.planRoute(
                        context = context,
                        start = o.lat to o.lng,
                        via = input.waypoints.map { it.lat to it.lng },
                        end = d.lat to d.lng,
                        travelMode = input.mode,
                    ) { routeId, naviMode, _ ->
                        scope.launch result@{
                            if (currentNavigation() !== plan || !sdkPlanning) return@result
                            clearNavigation()
                            if (routeId != null && naviMode != null) {
                                sdk.pendingRouteId = routeId
                                sdk.pendingTravelMode = naviMode
                                context.startActivity(
                                    android.content.Intent(
                                        context,
                                        com.visualzyzy.chuxingdazi.ui.navi.NavGuideActivity::class.java,
                                    ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
                                )
                            } else {
                                viewModel.errorMsg.value = "导航算路失败，请检查路线后重试"
                            }
                        }
                    }
                }
            },
            onFail = { _ ->
                scope.launch {
                    if (currentNavigation() === plan && sdkPlanning) {
                        clearNavigation()
                        viewModel.errorMsg.value = "导航服务未能启动，请稍后重试"
                    }
                }
            },
        )
    }

    // 权限申请结果：授权即接着走导航（不需要用户再点一次）；仍缺权限则按判定结论
    // 分别给简短说明（还可再问）或设置入口（系统不再弹框）。
    val naviPermissionLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        val decision = NavPermissionPreflight.evaluate(
            naviPermissionState().copy(hasRequestedBefore = true),
        )
        when {
            !decision.requiresPermission -> startInAppNavi()
            decision.needsSettingsEntry -> naviPermissionPrompt = decision.action
            else -> {
                clearNavigation()
                android.widget.Toast.makeText(context, "未获得精确定位权限，无法开始导航", android.widget.Toast.LENGTH_LONG).show()
            }
        }
    }

    val launchInAppNavi: () -> Unit = navGuard@{
        if (currentNavigation() == null) return@navGuard
        val decision = NavPermissionPreflight.evaluate(naviPermissionState())
        when (decision.action) {
            NavPermissionPreflight.Action.PROCEED -> startInAppNavi()
            NavPermissionPreflight.Action.REQUEST -> {
                naviAskedBefore = true
                naviPermissionLauncher.launch(decision.requestPermissions.toTypedArray())
            }
            // 「拒绝过一次」与「不再询问」都先给说明，区别只在按钮是「去授权」还是「去设置」
            else -> naviPermissionPrompt = decision.action
        }
    }

    fun jumpExternal(app: com.visualzyzy.chuxingdazi.ui.navi.ExternalApp) {
        val input = currentNavigation()?.input ?: return
        clearNavigation()
        com.visualzyzy.chuxingdazi.ui.navi.jumpToExternal(
            context,
            app,
            input.origin,
            input.destination,
            input.waypoints,
            input.mode,
        )
    }

    // 一次性定位我的位置（起点默认）+ 消费 S11/S21 回传
    LaunchedEffect(Unit) {
        viewModel.consumeTransfers()
        runCatching { Prefs.lastCity(context).first()?.takeIf { it.isNotBlank() }?.let { viewModel.city = it } }
        if (viewModel.requestInitialLocation()) {
            OneShotLocator.locate(context) { lat, lng ->
                if (lat != null && lng != null) viewModel.setMyLocation(lat, lng) else viewModel.markMyLocationFailed()
            }
        }
    }

    // 地图叠加层随状态重画
    // P50（2026-11-03）问题5：视野适配只发生在「必要时刻」，其余情况不动相机——
    // 进入时不重置（相机恢复在 AndroidView factory 里），首次有终点时适配一次，
    // 首个算路方案到达时全览一次。规划期间用户可自由拖动，不会被拉回。
    LaunchedEffect(mapAttached, origin, wayStops, destination, phase, schemes, selectedScheme, staleLine, categoriesById) {
        if (!mapAttached) return@LaunchedEffect
        val map = mapController
        map.clear()
        val scheme = schemes.getOrNull(selectedScheme)
        if (scheme != null && scheme.points.size >= 2) {
            val alpha = if (phase == RouteViewModel.Phase.PENDING && staleLine) 32 else 100
            map.showRoute(scheme.points, ROUTE_LINE_COLOR, alpha)
            // S10 同步口径（§3.4 警示段，2026-11-26 审计修复轮）：公交方案含降级段 →
            // 降级段起点画断点标记（画线保持全线形态不动——S10 四方式统一实线为既有设计）
            if (mode == TravelMode.TRANSIT) {
                scheme.steps.forEach { st ->
                    if (st.degraded && st.points.isNotEmpty()) {
                        map.addNodeMarker(
                            st.points.first().latitude,
                            st.points.first().longitude,
                            RouteMapController.breakPointIcon(),
                            -3,
                        )
                    }
                }
            }
        }
        origin?.let { map.addNodeMarker(it.lat, it.lng, RouteMapController.originDot(context), -1) }
        wayStops.forEachIndexed { i, stop ->
            val color = stop.placeId?.let { categoriesById[it]?.color }?.let(::parseRouteColor) ?: 0xFF5B8DEF.toInt()
            // 第十八轮：途经点改「分类色序号圆标」（白描边 + 白色序号，S26 行程地图同一套 numberedNode）——
            // 与 GUI 途径行徽标同号同色，点线混在一起也能认出「途经 1/2/3」各是哪个点
            map.addNodeMarker(stop.lat, stop.lng, RouteMapController.numberedNode(context, i + 1, color), i)
        }
        destination?.let { map.addNodeMarker(it.lat, it.lng, RouteMapController.destinationDot(context), -2) }
        if (!viewModel.mapInitDone && destination != null) {
            // 首次出现终点：两点及以上按包围盒适配；单点没有可适配的范围，固定 16 级街道视角
            viewModel.mapInitDone = true
            val pts = listOfNotNull(origin, *wayStops.toTypedArray(), destination)
                .map { LatLng(it.lat, it.lng) }
            if (pts.size >= 2) {
                map.fitTo(pts, 140)
            } else if (pts.size == 1) {
                map.moveTo(pts[0].latitude, pts[0].longitude, 16f)
            }
        }
        if (scheme != null && !viewModel.schemeFitted) {
            viewModel.schemeFitted = true
            // 第三十一轮改版二（用户确认）：连续比例缩放——线路跨度占可见区 70%，锚 = 包围盒中心
            // （顶部遮挡 = 卡片+胶囊 ≈250dp，底部 = 面板+导航条 ≈190dp）；无档位跳变、任何长度完整入画。
            // 2026-11-16 用户需求：起终点圆点有被屏幕边缘裁掉的情况 → 算出的 zoom 再放开一级
            //（extraZoomOutLevels=1，百度 zoom−1 = 视野扩大一级），保证圆点完整落屏
            map.fitSpan(scheme.points, topReserveDp = 250f, bottomReserveDp = 190f, extraZoomOutLevels = 1f)
        }
    }

    // P50（2026-11-03）问题5：路线页拖动/缩放只记录到 viewModel.lastCamera（内存），
    // 不写主界面的相机快照 → 规划期间自由看地图，退出后主界面原地不动
    LaunchedEffect(mapAttached) {
        if (!mapAttached) return@LaunchedEffect
        mapController.setOnCameraIdle { lat, lng, zoom ->
            viewModel.lastCamera = Prefs.CameraSnapshot(lat, lng, zoom)
        }
    }

    // 每次退出导航回 S10 后重新定位“我的位置”起点：退出时间戳去重由 ViewModel 负责，
    // 重新进入组合也不会重复发起；结果交给 ViewModel 按请求序号与起点核对后处理。
    val resumeOwner = androidx.compose.ui.platform.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(resumeOwner) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                val t = com.visualzyzy.chuxingdazi.data.navi.NaviSdk.lastGuideDestroyAt
                val request = viewModel.requestOriginRefreshAfterGuide(t)
                if (request > 0L) {
                    OneShotLocator.locate(context) { lat, lng ->
                        viewModel.finishOriginRefresh(request, lat, lng)
                    }
                }
            }
        }
        resumeOwner.lifecycle.addObserver(obs)
        onDispose { resumeOwner.lifecycle.removeObserver(obs) }
    }

    Box(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        // 地图
        when (val state = mapState) {
            is com.visualzyzy.chuxingdazi.ui.map.TencentMapState.Loading -> {
                Box(modifier = Modifier.fillMaxSize())
            }

            is com.visualzyzy.chuxingdazi.ui.map.TencentMapState.Failed -> {
                Column(
                    modifier = Modifier.align(Alignment.Center),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(text = "地图引擎不可用")
                    Text(
                        text = "重试",
                        color = Primary,
                        modifier = Modifier
                            .clickable { mapRetryToken++ }
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
            }

            is com.visualzyzy.chuxingdazi.ui.map.TencentMapState.Ready -> {
                val mapView = state.mapView
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = {
                        // 腾讯版：SDK 缩放控件在 RouteMapController.attach 内关（uiSettings）
                        mapController.attach(mapView)
                        com.visualzyzy.chuxingdazi.ui.map.registerTencentMapDetachHook(
                            mapView,
                            mapController::detach,
                        )
                        // 每次 MapView 新建（含子页返回）都恢复相机：优先本页记录（规划期间
                        // 拖动过的位置），否则主界面快照。只恢复不落盘：路线页的相机改动只存
                        // viewModel.lastCamera，不影响主界面。
                        scope.launch {
                            val cam = viewModel.lastCamera
                                ?: Prefs.cameraSnapshot(context)
                            cam?.let { mapController.moveToImmediate(it.lat, it.lng, it.zoom) }
                        }
                        mapView
                    },
                )
                // 腾讯 MapView 必须转发 onStart/onResume/onPause/onStop 生命周期事件；
                // 收不到 ON_RESUME 不启动渲染管线，地图区画面纯色、起终点标记与路线线均不出。
                val mapLifecycle = androidx.compose.ui.platform.LocalLifecycleOwner.current.lifecycle
                androidx.compose.runtime.DisposableEffect(mapLifecycle, mapView) {
                    val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
                        when (event) {
                            androidx.lifecycle.Lifecycle.Event.ON_START -> runCatching { mapView.onStart() }
                            androidx.lifecycle.Lifecycle.Event.ON_RESUME -> runCatching { mapView.onResume() }
                            androidx.lifecycle.Lifecycle.Event.ON_PAUSE -> runCatching { mapView.onPause() }
                            androidx.lifecycle.Lifecycle.Event.ON_STOP -> runCatching { mapView.onStop() }
                            else -> Unit
                        }
                    }
                    mapLifecycle.addObserver(observer)
                    mapAttached = true
                    onDispose {
                        mapAttached = false
                        mapLifecycle.removeObserver(observer)
                        com.visualzyzy.chuxingdazi.ui.map.destroyTencentMapView(mapView)
                    }
                }
            }
        }

        // 顶部卡片
        Column(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 14.dp, vertical = 8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                // P51（2026-11-03）问题12：返回箭头改黑色（底图恒为浅色样式，黑箭头可见）
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "返回",
                    tint = Color.Black,
                    modifier = Modifier
                        .size(26.dp)
                        .clickable(onClick = onClose)
                        .padding(2.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                timelineBadge?.let { badge ->
                    Surface(shape = RoundedCornerShape(8.dp), color = Color(0xCC14171C)) {
                        Text(
                            text = badge,
                            fontSize = 10.5.sp,
                            color = Color.White,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    }
                }
                if (orderEdited) {
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "顺序已改，与时间轴不一致",
                        fontSize = 10.sp,
                        color = Color(0xFFFFC53D),
                    )
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
            Surface(shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surface, shadowElevation = 3.dp) {
                Column(modifier = Modifier.padding(vertical = 4.dp)) {
                    // 起点行（P33：标签紧贴圆点右边；P34：已选点位后「改为点位」→「修改点位」；P35：定位小图标）
                    StopRow(
                        colorDot = { Box(modifier = Modifier.size(11.dp).background(Color(0xFF1B6EF3), CircleShape)) },
                        // P52（2026-11-03）问题16：定位失败文案精简为「未获取到位置」
                        name = origin?.name ?: if (myLocationFailed) "未获取到位置" else "定位中…",
                        tag = "起点",
                        tagAfterDot = true,
                        trailing = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                // P35（2026-11-02）：定位小图标 → 起点变为实时我的位置（含授权处理）
                                Icon(
                                    imageVector = Icons.Filled.LocationOn,
                                    contentDescription = "起点改为我的位置",
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier
                                        .size(48.dp)
                                        .clickable(role = Role.Button, enabled = !loadingTimeline && originPermissionRequest == null) {
                                            val request = viewModel.requestOriginLocation()
                                            val fineGranted = androidx.core.content.ContextCompat.checkSelfPermission(
                                                context,
                                                android.Manifest.permission.ACCESS_FINE_LOCATION,
                                            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
                                            if (fineGranted) {
                                                locateOriginNow(request)
                                            } else {
                                                originPermissionRequest = request
                                                originLocateLauncher.launch(
                                                    arrayOf(android.Manifest.permission.ACCESS_FINE_LOCATION),
                                                )
                                            }
                                        }
                                        .padding(14.dp),
                                )
                                Text(
                                    text = if (origin != null) "修改点位" else "改为点位",
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.clickable(enabled = !loadingTimeline, role = Role.Button) { placePicker = PickEndpoint.ORIGIN }
                                        .semantics { contentDescription = "从点位选择起点" }.padding(vertical = 14.dp),
                                )
                                Text(text = "｜", fontSize = 11.sp, color = MaterialTheme.colorScheme.outlineVariant)
                                // P53（2026-11-03）问题13：「地图搜点」文字颜色与「改为点位」一致（主色）
                                Text(
                                    text = "地图搜点",
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier
                                        .clickable(enabled = !loadingTimeline, role = Role.Button) { onOpenPointSearch("origin") }
                                        .semantics { contentDescription = "起点地图搜点" },
                                )
                            }
                        },
                    )
                    Divider()
                    // 途经区（最多可见 5 行，内部滚动；长按拖拽排序）
                    val rowHeightPx = with(LocalDensity.current) { 48.dp.toPx() }
                    var dragIndex by remember { mutableStateOf(-1) }
                    var dragOffsetY by remember { mutableStateOf(0f) }
                    Column(
                        modifier = Modifier
                            .heightIn(max = with(LocalDensity.current) { (48 * 5).dp })
                            .verticalScroll(rememberScrollState()),
                    ) {
                        wayStops.forEachIndexed { index, stop ->
                            val color = stop.placeId?.let { categoriesById[it]?.color }?.let(::parseRouteColor)
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp)
                                    .graphicsLayer {
                                        if (dragIndex == index) translationY = dragOffsetY
                                    }
                                    .pointerInput(wayStops.size) {
                                        detectDragGesturesAfterLongPress(
                                            onDragStart = {
                                                dragIndex = index
                                                dragOffsetY = 0f
                                            },
                                            onDrag = { change, amt ->
                                                change.consume()
                                                dragOffsetY += amt.y
                                                while (dragOffsetY > rowHeightPx / 2 && dragIndex < wayStops.size - 1) {
                                                    viewModel.reorderWay(dragIndex, dragIndex + 1)
                                                    dragIndex++
                                                    dragOffsetY -= rowHeightPx
                                                }
                                                while (dragOffsetY < -rowHeightPx / 2 && dragIndex > 0) {
                                                    viewModel.reorderWay(dragIndex, dragIndex - 1)
                                                    dragIndex--
                                                    dragOffsetY += rowHeightPx
                                                }
                                            },
                                            onDragEnd = {
                                                viewModel.onReorderFinished()
                                                dragIndex = -1
                                                dragOffsetY = 0f
                                            },
                                            onDragCancel = {
                                                viewModel.onReorderFinished()
                                                dragIndex = -1
                                                dragOffsetY = 0f
                                            },
                                        )
                                    }
                                    .padding(horizontal = 12.dp),
                            ) {
                                // 第十八轮：序号圆标（分类色底 + 白色序号，与地图途经点标记同号同色）——
                                // 替代原 11dp 方形色点 + 行尾「途径 N」文字（序号入圆标后文字重复）
                                Box(
                                    modifier = Modifier
                                        .size(20.dp)
                                        .background((color ?: 0xFF5B8DEF.toInt()).let { Color(it) }, CircleShape),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = "${index + 1}",
                                        fontSize = 10.sp,
                                        color = Color.White,
                                        fontWeight = FontWeight.Bold,
                                    )
                                }
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = stop.name,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                WaypointOrderActions(
                                    name = stop.name,
                                    index = index,
                                    count = wayStops.size,
                                    onMove = { from, to -> viewModel.moveWay(from, to, stop.key) },
                                    onRemove = { viewModel.removeWay(it, stop.key) },
                                )
                            }
                        }
                    }
                    if (wayStops.isNotEmpty()) Divider()
                    // 终点行（P33：标签紧贴圆点右边；P54 问题9：红方框→与起点同大的红色圆点；
                    // P55 问题10：按钮顺序/文本改为「从点位选择 地图搜点」，地图搜点在行尾与起点行对齐；
                    // P56 问题11：默认占位文字「设置终点」→「尚未设置」）
                    StopRow(
                        colorDot = { Box(modifier = Modifier.size(11.dp).background(Color(0xFFE5484D), CircleShape)) },
                        name = destination?.name ?: "尚未设置",
                        tag = "终点",
                        tagAfterDot = true,
                        trailing = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = "从点位选择",
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.clickable(enabled = !loadingTimeline, role = Role.Button) { placePicker = PickEndpoint.DESTINATION }
                                        .semantics { contentDescription = "从点位选择终点" }.padding(vertical = 14.dp),
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = "地图搜点",
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier
                                        .clickable(enabled = !loadingTimeline, role = Role.Button) { onOpenPointSearch("destination") }
                                        .semantics { contentDescription = "终点地图搜点" },
                                )
                            }
                        },
                    )
                    Divider()
                    // 底部操作行
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    ) {
                        // P57（2026-11-03）问题15：去掉灰色底，上下箭头+文字与「改为点位」同主色，
                        // 视觉与右侧「＋ 添加途经点」一致
                        Text(
                            text = "⇅ 起终点互换",
                            fontSize = 11.5.sp,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .clickable(enabled = !loadingTimeline && origin != null && destination != null, role = Role.Button) { viewModel.swapEnds() }
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                        )
                        Spacer(modifier = Modifier.weight(1f))
                        Text(
                            text = "＋ 添加途径点",
                            fontSize = 12.5.sp,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.clickable(enabled = !loadingTimeline, role = Role.Button, onClick = onOpenWaypointPicker),
                        )
                    }
                }
            }

            // 交通方式切换（悬浮胶囊）
            Spacer(modifier = Modifier.height(10.dp))
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surface,
                shadowElevation = 3.dp,
                modifier = Modifier.align(Alignment.CenterHorizontally),
            ) {
                Row(modifier = Modifier.padding(4.dp).selectableGroup()) {
                    listOf(
                        TravelMode.DRIVING to "驾车",
                        TravelMode.WALKING to "步行",
                        TravelMode.BIKING to "骑行",
                        TravelMode.TRANSIT to "公交",
                    ).forEach { (m, label) ->
                        val selectedMode = mode == m
                        Text(
                            text = label,
                            fontSize = 12.sp,
                            fontWeight = if (selectedMode) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (selectedMode) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .clip(RoundedCornerShape(16.dp))
                                .background(if (selectedMode) Primary else Color.Transparent)
                                .selectable(selected = selectedMode, enabled = !loadingTimeline, role = Role.RadioButton) { viewModel.setMode(m) }
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                        )
                    }
                }
            }
        }

        // 底部面板
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp))
                .padding(16.dp)
                .navigationBarsPadding(),
        ) {
            if (phase == RouteViewModel.Phase.PENDING) {
                // P36（2026-11-02）：删掉默认提示行；只保留「改动后旧线已作数」的必要提示
                if (schemes.isNotEmpty() && staleLine) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = Color(0x1A9A6B00),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = "上图那条是改之前算的，已经不作数了 · 确认后重新计算",
                            fontSize = 11.5.sp,
                            color = com.visualzyzy.chuxingdazi.ui.theme.warningAmber(androidx.compose.foundation.isSystemInDarkTheme()),
                            lineHeight = 16.sp,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        )
                    }
                }
                (timelineIssue ?: errorMsg)?.let { err ->
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = err,
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
                Spacer(modifier = Modifier.height(12.dp))
                // 第十六轮（优化建议）：缺起点或终点时禁用「确认路线」，并写明缺哪一端
                val missingEnds = listOfNotNull(
                    if (origin == null) "起点" else null,
                    if (destination == null) "终点" else null,
                )
                PrimaryButton(
                    text = when {
                        loadingTimeline -> "正在读取当天安排…"
                        originRefreshing -> "正在更新当前位置…"
                        loading -> "规划中…"
                        missingEnds.isNotEmpty() -> "确认路线（缺${missingEnds.joinToString("和")}）"
                        else -> "确认路线"
                    },
                    enabled = !loading && !loadingTimeline && !originRefreshing && timelineIssue == null && missingEnds.isEmpty(),
                ) { viewModel.confirmRoute() }
            } else {
                // 2026-11-15（用户定调，444.png）：方案卡改横向方块——n 个均分宽度（n<3 自动扩宽）、
                // 压缩高度给地图留空间；原竖排列表与「N 条X路线」标题废除
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth().selectableGroup(),
                ) {
                    schemes.forEachIndexed { i, s ->
                        val sel = i == selectedScheme
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(64.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (sel) Primary.copy(alpha = 0.08f) else MaterialTheme.colorScheme.surfaceVariant)
                                .border(
                                    width = if (sel) 1.5.dp else 0.dp,
                                    color = if (sel) Primary else Color.Transparent,
                                    shape = RoundedCornerShape(12.dp),
                                )
                                .selectable(selected = sel, role = Role.RadioButton) { viewModel.selectScheme(i) }
                                .semantics { contentDescription = "方案 ${i + 1}" }
                                .padding(horizontal = 9.dp, vertical = 7.dp),
                        ) {
                            if (sel) {
                                // 方案的选中状态由单选项提供，角标仅用于视觉提示。
                                Text(
                                    text = "✓",
                                    color = Primary,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .clearAndSetSemantics { }
                                        .padding(top = 2.dp, end = 4.dp),
                                )
                            }
                            Column(modifier = Modifier.align(Alignment.CenterStart)) {
                                // 2026-12-01 下午拍板（修订）：方案 = 服务端路线（可多段），
                                // 方块主行显示方案内首条乘车段的合并候选线名（如「639路东线/827/847/866」，
                                // 超长省略号截断），时长挪副行；驾车/步行/骑行方块文案零改动
                                val isTransit = mode == TravelMode.TRANSIT
                                Text(
                                    text = if (isTransit) {
                                        s.steps.firstOrNull {
                                            it.kind == com.visualzyzy.chuxingdazi.data.tencent.RouteStepKind.BUS ||
                                                it.kind == com.visualzyzy.chuxingdazi.data.tencent.RouteStepKind.SUBWAY
                                        }?.displayLineTitle?.takeIf { it.isNotBlank() } ?: "公交"
                                    } else {
                                        "约 ${durationText(s.durationSec)}"
                                    },
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Spacer(modifier = Modifier.height(3.dp))
                                Text(
                                    text = buildString {
                                        if (isTransit) append("约 ${durationText(s.durationSec)} · ")
                                        append(distanceText(s.distanceM))
                                        s.lightNum?.let { append(" · $it 个红绿灯") }
                                    },
                                    fontSize = 10.sp,
                                    lineHeight = 12.5.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
                errorMsg?.let { err ->
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(text = err, fontSize = 11.5.sp, color = MaterialTheme.colorScheme.error)
                }
                Spacer(modifier = Modifier.height(10.dp))
                Row {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .clickable(enabled = !originRefreshing, role = Role.Button) {
                                val ready = viewModel.openPreview { stop ->
                                    stop.placeId?.let { categoriesById[it]?.color }?.let(::parseRouteColor)
                                }
                                if (ready) onPreview()
                            },
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(text = "预览", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                        }
                    }
                    Spacer(modifier = Modifier.width(10.dp))
                    Box(
                        modifier = Modifier
                            .weight(1.6f)
                            .height(48.dp)
                            .background(
                                if (originRefreshing) Primary.copy(alpha = 0.55f) else Primary,
                                RoundedCornerShape(14.dp),
                            )
                            .clickable(enabled = !originRefreshing, role = Role.Button) {
                                viewModel.confirmedPlan()?.let {
                                    navigationPlan = it
                                    showNaviSheet = true
                                }
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "开始导航",
                            color = Color.White,
                            fontSize = 14.5.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
        }

        // 起点/终点「从点位选」浮层
        val allPlaces by viewModel.places.collectAsStateWithLifecycle()
        placePicker?.let { endpoint ->
            PlacePickSheet(
                title = if (endpoint == PickEndpoint.ORIGIN) "起点改为…" else "终点改为…",
                places = allPlaces,
                categories = categories,
                onPick = { place ->
                    if (placePicker == endpoint) {
                        val stop = RouteViewModel.Stop(placeId = place.id, name = place.name, lat = place.lat, lng = place.lng)
                        if (endpoint == PickEndpoint.ORIGIN) viewModel.setOrigin(stop) else viewModel.setDestination(stop)
                        placePicker = null
                    }
                },
                onDismiss = { placePicker = null },
            )
        }

        // S20 导航说明（P68：样式改为视觉稿 s20.png；只在进入路线页时自动弹，
        // 点「知道了」只关闭；「开始导航」按钮不再触发 S20，直接弹 S16——第九轮 2026-11-08）
        if (showNaviNotice) {
            com.visualzyzy.chuxingdazi.ui.navi.NaviNoticeDialog(
                onGotIt = { never ->
                    showNaviNotice = false
                    if (never) {
                        s20Seen = true
                        scope.launch { Prefs.setS20NoticeSeen(context, true) }
                    }
                },
            )
        }

        val plan = currentNavigation()
        if (showNaviSheet && plan != null) {
            val input = plan.input
            com.visualzyzy.chuxingdazi.ui.navi.NaviMethodSheet(
                distanceText = distanceText(plan.scheme.distanceM),
                viaCount = input.waypoints.size,
                travelMode = input.mode,
                onStartInApp = {
                    showNaviSheet = false
                    launchInAppNavi()
                },
                onJump = { app ->
                    showNaviSheet = false
                    val dropsVia = input.waypoints.isNotEmpty() &&
                        com.visualzyzy.chuxingdazi.ui.navi.jumpDropsWaypoints(app, input.mode)
                    if (dropsVia && !viaDropAck) pendingJumpApp = app else jumpExternal(app)
                },
                onCopy = {
                    currentNavigation()?.input?.let { current ->
                        com.visualzyzy.chuxingdazi.ui.navi.copyRouteText(
                            context, current.origin, current.destination, current.waypoints, current.mode,
                        )
                    }
                    clearNavigation()
                },
                onDismiss = { clearNavigation() },
            )
        }

        if (sdkPlanning && plan != null) {
            AlertDialog(
                onDismissRequest = { clearNavigation() },
                title = { Text("正在规划导航路线") },
                text = { Text("正在获取定位并计算路线。") },
                confirmButton = {
                    androidx.compose.material3.TextButton(onClick = { clearNavigation() }) { Text("取消") }
                },
            )
        }

        // 跳转丢途经点二次确认（§6 S16）
        // 2026-11-26 α 方案落地后步行/骑行应用内导航可带途经点；2026-11-26 S31 落地后
        // 公交同样可带（分段拼接）→ 四方式均为真出口，inAppAvailable 恒 true
        pendingJumpApp?.takeIf { plan != null }?.let { app ->
            com.visualzyzy.chuxingdazi.ui.navi.ViaDropConfirmDialog(
                viaCount = wayStops.size,
                inAppAvailable = true,
                onStillJump = { dontRemind ->
                    jumpExternal(app)
                    if (dontRemind && !viaDropAck) {
                        viaDropAck = true
                        scope.launch { Prefs.setViaDropConfirmAck(context, true) }
                    }
                    pendingJumpApp = null
                },
                onUseInApp = { dontRemind ->
                    if (dontRemind && !viaDropAck) {
                        viaDropAck = true
                        scope.launch { Prefs.setViaDropConfirmAck(context, true) }
                    }
                    pendingJumpApp = null
                    launchInAppNavi()
                },
                onDismiss = { clearNavigation() },
            )
        }

        // 算路失败简短弹窗（2026-11-23，用户令：SDK 明说原因时只提示几个字，不加详细说明）。
        // 返回键只关弹窗不穿透路由（P141 同族约定）。
        planFailDialogMsg?.let { failMsg ->
            BackHandler(enabled = true) { viewModel.clearPlanFailDialog() }
            AlertDialog(
                onDismissRequest = { viewModel.clearPlanFailDialog() },
                title = { Text(text = "无法规划路线") },
                text = { Text(text = failMsg) },
                confirmButton = {
                    Text(
                        text = "知道了",
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .clickable { viewModel.clearPlanFailDialog() }
                            .padding(8.dp),
                    )
                },
            )
        }

        // S31 断链场景 A 预检（§3.4，2026-11-26）：「第 N 段（a → a'）该时段无公交」
        // +「仍要出发」（走到断点再决定）/「取消」。文案短句（「提示一律简短」令）。
        pendingTransitBreak?.takeIf { plan != null }?.let { fails ->
            val leg = fails.firstOrNull() ?: 0
            val names = buildList {
                origin?.let { add(it.name) }
                addAll(wayStops.map { it.name })
                destination?.let { add(it.name) }
            }
            val a = names.getOrNull(leg) ?: "起点"
            val b = names.getOrNull(leg + 1) ?: "终点"
            AlertDialog(
                onDismissRequest = { clearNavigation() },
                title = { Text(text = "第 ${leg + 1} 段该时段无公交", fontSize = 15.sp, fontWeight = FontWeight.SemiBold) },
                text = { Text(text = "「$a → $b」该时段无可乘线路。仍可出发，走到断点时再选步行/骑行替代。", fontSize = 13.sp) },
                confirmButton = {
                    Text(
                        text = "仍要出发",
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .clickable {
                                pendingTransitBreak = null
                                launchBusGuide()
                            }
                            .padding(8.dp),
                    )
                },
                dismissButton = {
                    Text(
                        text = "取消",
                        color = Color(0xFF8A93A3),
                        modifier = Modifier
                            .clickable { clearNavigation() }
                            .padding(8.dp),
                    )
                },
            )
        }

        // 导航定位权限说明：拒绝过一次 → 先解释再申请；系统不再弹框 → 只给说明与「去设置」。
        // 两者共用同一个弹窗，区别在按钮与是否还能拉起系统授权框。
        naviPermissionPrompt?.takeIf { plan != null }?.let { action ->
            val settingsOnly = action == NavPermissionPreflight.Action.SHOW_DENIED_EXPLANATION
            AlertDialog(
                onDismissRequest = { clearNavigation() },
                title = {
                    Text(
                        text = if (settingsOnly) "定位权限已关闭" else "导航需要定位权限",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                },
                text = {
                    Text(
                        text = if (settingsOnly) {
                            "系统不会再弹出授权框。请到系统设置 → 权限中打开「定位」，回到这里再点一次「开始导航」。"
                        } else {
                            "应用内导航需要精确定位来计算路线和判断偏航。接下来会请求定位权限，请选择「使用应用期间允许」并启用精确位置。"
                        },
                        fontSize = 13.sp,
                    )
                },
                confirmButton = {
                    Text(
                        text = if (settingsOnly) "去设置" else "去授权",
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .clickable {
                                naviPermissionPrompt = null
                                if (settingsOnly) {
                                    clearNavigation()
                                    openAppPermissionSettings(context)
                                } else {
                                    naviAskedBefore = true
                                    naviPermissionLauncher.launch(
                                        NavPermissionPreflight.REQUESTED_PERMISSIONS.toTypedArray(),
                                    )
                                }
                            }
                            .padding(8.dp),
                    )
                },
                dismissButton = {
                    Text(
                        text = if (settingsOnly) "知道了" else "取消",
                        color = Color(0xFF8A93A3),
                        modifier = Modifier
                            .clickable { clearNavigation() }
                            .padding(8.dp),
                    )
                },
            )
        }
    }
}

/**
 * 起点/终点「从点位选」底部浮层（第十七轮 2026-11-14 重做）：
 * 与「清单管理-添加点位」（S28 添加浮层）同一套点位搜索——
 * ui/common/PlaceSearchBars 多模式搜索（名称/地区/分类，可 ＋ 追加多栏 AND）+ 全库点位列表，
 * 行 = 分类色块图标 + 名称 + 「地址/区域 · 分类名」；单选，点行即回填并关闭。
 * 弹出期间系统返回键 = 关浮层（P141 同族；原 AlertDialog 在 Compose ui 1.7 下返回键会穿透）。
 */
private enum class PickEndpoint { ORIGIN, DESTINATION }

@Composable
private fun PlacePickSheet(
    title: String,
    places: List<com.visualzyzy.chuxingdazi.data.db.entity.PlaceEntity>,
    categories: List<com.visualzyzy.chuxingdazi.data.db.entity.CategoryEntity>,
    onPick: (com.visualzyzy.chuxingdazi.data.db.entity.PlaceEntity) -> Unit,
    onDismiss: () -> Unit,
) {
    var bars by remember { mutableStateOf(listOf(com.visualzyzy.chuxingdazi.ui.common.PlaceSearchBar())) }
    val markedProvinces = remember(places) {
        places.mapNotNull { it.province?.takeIf { p -> p.isNotBlank() } }.distinct()
    }
    val filtered = remember(places, bars) {
        com.visualzyzy.chuxingdazi.ui.common.filterPlacesBySearchBars(places = places, bars = bars)
    }
    val categoriesById = remember(categories) { categories.associateBy { it.id } }

    androidx.compose.ui.window.Dialog(
        onDismissRequest = onDismiss,
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false),
    ) {
        val window = (androidx.compose.ui.platform.LocalView.current.parent as? androidx.compose.ui.window.DialogWindowProvider)?.window
        androidx.compose.runtime.SideEffect { window?.setGravity(android.view.Gravity.BOTTOM) }
        Surface(
            shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp),
            color = MaterialTheme.colorScheme.surface,
            shadowElevation = 8.dp,
            modifier = Modifier.fillMaxWidth().statusBarsPadding().semantics { paneTitle = title },
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = title,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f).semantics { heading() },
                    )
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = "关闭",
                        modifier = Modifier.size(48.dp).clickable(role = Role.Button, onClick = onDismiss).padding(13.dp),
                    )
                }
                Spacer(modifier = Modifier.height(10.dp))
                com.visualzyzy.chuxingdazi.ui.common.PlaceSearchBarsSection(
                    bars = bars,
                    onBarsChange = { bars = it },
                    categories = categories,
                    markedProvinces = markedProvinces,
                )
                Spacer(modifier = Modifier.height(2.dp))
                Column(
                    modifier = Modifier
                        .heightIn(max = 320.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    filtered.forEach { place ->
                        val category = categoriesById[place.categoryId]
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(role = Role.Button) { onPick(place) }
                                .padding(vertical = 8.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(
                                        com.visualzyzy.chuxingdazi.ui.common.parseCategoryColorSafe(category?.color),
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                com.visualzyzy.chuxingdazi.ui.common.CategoryIconTinted(
                                    iconKey = category?.iconKey,
                                    size = 20.dp,
                                    tint = null,
                                )
                            }
                            Spacer(modifier = Modifier.width(11.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = place.name,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight(600),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    // 与 S28 列表行同构：地址（缺失回退省-市，再缺失「暂无地址」）· 分类名
                                    // 遗留 #9（2026-11-18）：regionLabelOf 去重直辖市「北京市-北京市」
                                    text = listOfNotNull(
                                        place.address
                                            ?: com.visualzyzy.chuxingdazi.ui.common.regionLabelOf(place.province, place.city)
                                            ?: "暂无地址",
                                        category?.name,
                                    ).joinToString(" · "),
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                    if (filtered.isEmpty()) {
                        Text(
                            text = if (places.isEmpty()) "点位库还是空的，先回主地图添加点位" else "没有匹配的点位",
                            fontSize = 12.5.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 20.dp),
                        )
                    }
                }
                Spacer(modifier = Modifier.navigationBarsPadding())
            }
        }
    }
}

@Composable
private fun StopRow(
    colorDot: @Composable () -> Unit,
    name: String,
    tag: String,
    trailing: @Composable () -> Unit,
    tagAfterDot: Boolean = false, // P33（2026-11-02）：标签紧贴圆点右边
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .height(48.dp)
            .padding(horizontal = 12.dp),
    ) {
        colorDot()
        if (tagAfterDot) {
            Spacer(modifier = Modifier.width(6.dp))
            Text(text = tag, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = name,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (!tagAfterDot) {
            Text(text = tag, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(modifier = Modifier.width(10.dp))
        }
        trailing()
    }
}

@Composable
internal fun WaypointOrderActions(
    name: String,
    index: Int,
    count: Int,
    onMove: (Int, Int) -> Unit,
    onRemove: (Int) -> Unit,
) {
    val stop = "第 ${index + 1} 个途经点 $name"
    Row(verticalAlignment = Alignment.CenterVertically) {
        WaypointAction("↑", "上移$stop", index > 0) { onMove(index, index - 1) }
        WaypointAction("↓", "下移$stop", index < count - 1) { onMove(index, index + 1) }
        WaypointAction("×", "移除$stop") { onRemove(index) }
    }
}

@Composable
private fun WaypointAction(symbol: String, label: String, enabled: Boolean = true, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(48.dp)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        val tint = MaterialTheme.colorScheme.onSurfaceVariant
        Text(symbol, color = if (enabled) tint else tint.copy(alpha = 0.35f), fontSize = 16.sp)
    }
}

@Composable
private fun Divider() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 19.dp)
            .height(1.dp)
            .background(MaterialTheme.colorScheme.outlineVariant),
    )
}

@Composable
private fun PrimaryButton(text: String, enabled: Boolean = true, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(48.dp)
            .background(if (enabled) Primary else Primary.copy(alpha = 0.55f), RoundedCornerShape(14.dp))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(text = text, color = Color.White, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold)
    }
}

private fun modeText(mode: TravelMode): String = when (mode) {
    TravelMode.DRIVING -> "驾车"
    TravelMode.WALKING -> "步行"
    TravelMode.BIKING -> "骑行"
    TravelMode.TRANSIT -> "公交"
}

fun durationText(sec: Int): String {
    val min = (sec + 59) / 60
    return if (min >= 60) "${min / 60} 小时 ${min % 60} 分钟" else "$min 分钟"
}

fun distanceText(m: Int): String = if (m >= 1000) "%.1f km".format(m / 1000f) else "$m 米"

private fun parseRouteColor(hex: String?): Int = try {
    android.graphics.Color.parseColor(hex ?: "#5B8DEF")
} catch (e: Exception) {
    0xFF5B8DEF.toInt()
}

/** 打开本应用在系统设置里的权限页（与设置页「定位权限」行同一入口）。 */
private fun openAppPermissionSettings(context: android.content.Context) {
    runCatching {
        context.startActivity(
            android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                .setData(android.net.Uri.parse("package:${context.packageName}")),
        )
    }
}

/** Compose 拿到的 Context 可能是包装过的，逐层解包才能向系统询问「是否还愿意弹授权框」。 */
private fun android.content.Context.findActivityOrNull(): android.app.Activity? {
    var current: android.content.Context? = this
    while (current is android.content.ContextWrapper) {
        if (current is android.app.Activity) return current
        current = current.baseContext
    }
    return null
}
