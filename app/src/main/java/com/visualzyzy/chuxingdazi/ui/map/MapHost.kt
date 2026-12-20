package com.visualzyzy.chuxingdazi.ui.map

import android.content.Context
import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.visualzyzy.chuxingdazi.data.prefs.Prefs
import com.visualzyzy.chuxingdazi.data.tencent.MapController
import com.visualzyzy.chuxingdazi.data.tencent.TencentSdk
import com.tencent.tencentmap.mapsdk.maps.MapView
import com.tencent.tencentmap.mapsdk.maps.TencentMapOptions
import java.util.WeakHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/** 腾讯 MapView 的异步预载/创建状态：预载中、创建失败（可重试）与就绪三态显式区分。 */
sealed interface TencentMapState {
    data object Loading : TencentMapState

    data object Failed : TencentMapState

    data class Ready(val mapView: MapView) : TencentMapState
}

/**
 * 资源所有权：接管 MapView 并在替换或关闭时销毁，保证每个实例最多销毁一次。
 * 通过 [close] 与单个资源释放，覆盖 produceState 取消/重试/页面退出各路径。
 */
internal class MapResourceOwner<T : Any>(
    private val destroy: (T) -> Unit,
) {
    private val lock = Any()

    // 弱键避免长期持有已销毁资源；依赖资源类型的 equals/hashCode（MapView 为 Object identity）。
    private val destroyed = WeakHashMap<T, Boolean>()
    private var current: T? = null
    private var closed = false

    /** 接管资源；替换旧资源时销毁旧资源。已关闭时立即销毁并返回 false。 */
    fun adopt(resource: T): Boolean {
        var toDestroy: T? = null
        var accepted = true
        synchronized(lock) {
            if (closed) {
                accepted = false
                if (!destroyed.containsKey(resource)) toDestroy = resource
            } else {
                val old = current
                current = resource
                if (old != null && old !== resource) toDestroy = old
            }
        }
        toDestroy?.let(::destroyOnce)
        return accepted
    }

    /** 释放指定资源（幂等）。 */
    fun release(resource: T) {
        synchronized(lock) {
            if (current === resource) current = null
        }
        destroyOnce(resource)
    }

    /** 释放当前资源（幂等）：produceState 重启/替换时销毁旧实例，不改变所有权开关状态。 */
    fun releaseCurrent() {
        val target = synchronized(lock) {
            current.also { current = null }
        }
        if (target != null) destroyOnce(target)
    }

    /** 关闭所有权并销毁当前资源（幂等）。 */
    fun close() {
        val target = synchronized(lock) {
            closed = true
            current.also { current = null }
        }
        if (target != null) destroyOnce(target)
    }

    private fun destroyOnce(resource: T) {
        val shouldDestroy = synchronized(lock) {
            if (destroyed.containsKey(resource)) {
                false
            } else {
                destroyed[resource] = true
                true
            }
        }
        if (shouldDestroy) runCatching { destroy(resource) }
    }
}

/**
 * MapView 销毁协调器：按资源登记 detach 钩子，销毁时先执行钩子再执行 onDestroy。
 *
 * 机制约束：
 * - 销毁全局幂等，每个资源最多执行一次 onDestroy；
 * - 已登记钩子按登记顺序在 onDestroy 之前执行，单个钩子异常不阻断其它钩子与销毁；
 * - 资源已销毁后再登记钩子时立即执行（detach 自身必须幂等且对已销毁资源安全）；
 * - 销毁后清空钩子，弱引用键避免长期持有资源。
 */
internal class MapDestroyRegistry<K : Any> {
    private val lock = Any()
    private val destroyed = WeakHashMap<K, Boolean>()
    private val detachHooks = WeakHashMap<K, MutableList<() -> Unit>>()

    fun registerDetach(key: K, detach: () -> Unit) {
        val runNow = synchronized(lock) {
            if (destroyed.containsKey(key)) {
                true
            } else {
                val hooks = detachHooks.getOrPut(key) { mutableListOf() }
                if (hooks.none { it === detach }) hooks.add(detach)
                false
            }
        }
        if (runNow) runCatching { detach() }
    }

    fun destroy(key: K, onDestroy: (K) -> Unit) {
        val hooks = synchronized(lock) {
            if (destroyed.containsKey(key)) return
            destroyed[key] = true
            detachHooks.remove(key).orEmpty()
        }
        hooks.forEach { hook -> runCatching { hook() } }
        runCatching { onDestroy(key) }
    }
}

private val mapDestroyRegistry = MapDestroyRegistry<MapView>()

/** 登记 MapView 销毁前必须执行的 detach 钩子（MapView 已销毁时立即执行）。 */
internal fun registerTencentMapDetachHook(mapView: MapView, detach: () -> Unit) {
    mapDestroyRegistry.registerDetach(mapView, detach)
}

/** MapView 全局幂等销毁：先执行已登记的 detach 钩子，再执行 onDestroy；每个实例只销毁一次。 */
internal fun destroyTencentMapView(mapView: MapView) {
    mapDestroyRegistry.destroy(mapView) { view -> view.onDestroy() }
}

/**
 * 异步预载 navicore 与 key 后创建 MapView。
 *
 * 预载与初始化校验在后台线程执行，避免组合阶段占用主线程；建图门禁只校验「SDK 已初始化、
 * Key 非空、libnavicore 加载成功」，navix 初始化仅在之后异步触发预热、不参与成败判断。
 * 任一前置不满足进入 [TencentMapState.Failed]，由调用方展示错误并提供重试入口（递增
 * [retryToken] 重建）。预载完成后回到主线程创建 MapView，保证「任何地图引擎创建之前
 * libnavicore 已加载」的时序约束。MapView 所有权由本函数持有：重试/取消/离开组合都会
 * 销毁旧实例且只销毁一次。
 */
@Composable
fun rememberTencentMapState(
    context: Context,
    retryToken: Int = 0,
): TencentMapState {
    val appContext = context.applicationContext
    val owner = remember { MapResourceOwner<MapView> { destroyTencentMapView(it) } }
    DisposableEffect(owner) {
        onDispose { owner.close() }
    }
    val state by produceState<TencentMapState>(
        initialValue = TencentMapState.Loading,
        context,
        retryToken,
    ) {
        value = TencentMapState.Loading
        // produceState 重启（重试/替换）时显式销毁此前创建的 MapView。
        owner.releaseCurrent()
        var adopted: MapView? = null
        try {
            val key = withContext(Dispatchers.IO) {
                val storedKey = Prefs.sdkKey(appContext).first()
                if (!TencentSdk.canCreateMap(storedKey)) return@withContext null
                // 时序铁律：navicore 必须在任何地图创建之前加载（App 启动不预载，见 TencentSdk）；
                // 此刻页面已在前台，navix 鉴权不会撞上冷启动早期的后台网络限制。
                if (!TencentSdk.prepareNavicoreForMap()) return@withContext null
                storedKey
            }
            if (key == null) {
                value = TencentMapState.Failed
            } else {
                val options = TencentMapOptions()
                options.setMapKey(key)
                val mapView = MapView(appContext, options)
                if (owner.adopt(mapView)) {
                    adopted = mapView
                    value = TencentMapState.Ready(mapView)
                } else {
                    // owner 已关闭（离开组合/取消路径）：adopt 内部已销毁该实例，状态置为失败。
                    value = TencentMapState.Failed
                }
            }
        } catch (cancel: CancellationException) {
            adopted?.let { owner.release(it) }
            throw cancel
        } catch (_: Throwable) {
            value = TencentMapState.Failed
        }
    }
    return state
}

/** 模态覆盖地图时把 MapView 整体从无障碍树隐藏（含底图内部子控件），否则恢复默认语义。 */
private fun applyHiddenFromAccessibility(view: View, hidden: Boolean) {
    val target = if (hidden) {
        View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    } else {
        View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
    }
    if (view.importantForAccessibility != target) {
        view.importantForAccessibility = target
    }
}

/**
 * Compose 中承载腾讯 MapView。
 * 生命周期转发必须做全：onResume / onPause / onDestroy，否则泄漏或崩溃。
 * MapView 构造带 TencentMapOptions().setMapKey(...) 运行时注入用户配置的 key；
 * 预载/创建失败时占位提示并允许重试重建。
 */
@Composable
fun MapHost(
    controller: MapController,
    modifier: Modifier = Modifier,
    onMapCreated: (() -> Unit)? = null,
    onMapDisposed: (() -> Unit)? = null,
    hiddenFromAccessibility: Boolean = false,
) {
    val context = LocalContext.current
    var retryToken by remember { mutableIntStateOf(0) }
    val state = rememberTencentMapState(context, retryToken)
    when (state) {
        TencentMapState.Loading -> {
            // 后台预载建图中：先占位，完成后重组出图
            Box(modifier = modifier)
            return
        }
        TencentMapState.Failed -> {
            Box(modifier = modifier, contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = "地图视图创建失败\n请检查地图密钥配置后重试",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(horizontal = 32.dp, vertical = 16.dp),
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    TextButton(onClick = { retryToken++ }) {
                        Text(text = "重试")
                    }
                }
            }
            return
        }
        is TencentMapState.Ready -> Unit
    }
    val mapView = (state as TencentMapState.Ready).mapView
    val lifecycle = LocalLifecycleOwner.current.lifecycle

    AndroidView(
        modifier = modifier,
        factory = {
            // 关掉 SDK 自带的 +/- 缩放控件（在 MapController.attach 里统一做，
            // 腾讯走 uiSettings.setZoomControlsEnabled(false)）；只保留 App 自己的那一层
            controller.attach(mapView)
            // 登记销毁前 detach 钩子：MapView 销毁（资源 owner 释放/离开组合）时由销毁协调器在 onDestroy 前执行。
            registerTencentMapDetachHook(mapView, controller::detach)
            applyHiddenFromAccessibility(mapView, hiddenFromAccessibility)
            onMapCreated?.invoke()
            mapView
        },
        update = { view ->
            applyHiddenFromAccessibility(view, hiddenFromAccessibility)
        },
    )

    DisposableEffect(lifecycle, mapView) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> runCatching { mapView.onStart() }
                Lifecycle.Event.ON_RESUME -> runCatching { mapView.onResume() }
                Lifecycle.Event.ON_PAUSE -> runCatching { mapView.onPause() }
                Lifecycle.Event.ON_STOP -> runCatching { mapView.onStop() }
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            onMapDisposed?.invoke()
            destroyTencentMapView(mapView)
        }
    }
}
