package com.visualzyzy.chuxingdazi.data.navi

import android.util.Log
import com.tencent.tencentmap.mapsdk.maps.TencentMapOptions

/**
 * 把运行时地图 Key 注入 Navix 内置导航地图的共享 [TencentMapOptions]。
 *
 * 机制：Navix 的 `com.tencent.navix.core.view.NavigatorMapView` 用静态 `sOptions` 构造 mapsdk
 * `MapView`（`initMapOptions` 直接返回/改写该实例，且 `NavigatorConfig.MapOptions` 没有
 * map key 入口），所以 Navix 地图创建的 mapsdk `SDKContext` 默认不带地图 Key。若进程内没有
 * 带 Key 的主地图挂在 mapsdk `hk` 队列头（冷启动 AI 直达导航页），`SDKInfo.getSdkApiKey()`
 * 为空，鉴权请求 key 为空并返回 -201。Navix 地图创建前改写 `sOptions` 的 mapKey 即可让
 * mapsdk 的 `um` 初始化读到 Key。
 *
 * 约束：
 * - Key 只由调用方传入运行时值，不写死、不改 manifest；
 * - 只修改共享实例的 mapKey，不替换静态字段、不创建 MapView/地图引擎；
 * - 通过反射访问内部类字段：SDK 升级移除该字段时返回 false 并跳过，保持原行为。
 */
internal object NavixMapKeyInjector {

    private const val TAG = "NavixMapKey"
    private const val NAVIGATOR_MAP_VIEW_CLASS = "com.tencent.navix.core.view.NavigatorMapView"
    private const val FIELD_S_OPTIONS = "sOptions"

    /** 纯逻辑：Key 非空且与当前共享选项的 mapKey 不同才需要写入。 */
    internal fun needsInjection(key: String?, currentMapKey: String?): Boolean =
        !key.isNullOrBlank() && key != currentMapKey

    /**
     * 将 [key] 写入 `NavigatorMapView.sOptions.mapKey`。返回共享选项是否已带该 Key；
     * 空 Key、反射失败或写入失败时返回 false（保持原行为，不抛出）。
     */
    @Synchronized
    fun inject(
        key: String?,
        resolveOptions: () -> TencentMapOptions? = { resolveSharedOptions() },
    ): Boolean {
        if (key.isNullOrBlank()) return false
        val options = resolveOptions() ?: return false
        return runCatching {
            val changed = needsInjection(key, options.mapKey)
            if (changed) options.mapKey = key
            val injected = options.mapKey == key
            if (injected && changed) {
                Log.i(TAG, "NavigatorMapView.sOptions mapKey injected, keyLength=${key.length}")
            }
            injected
        }.getOrElse { false }
    }

    internal fun resolveSharedOptions(
        className: String = NAVIGATOR_MAP_VIEW_CLASS,
        fieldName: String = FIELD_S_OPTIONS,
    ): TencentMapOptions? = runCatching {
        val clazz = Class.forName(
            className,
            true,
            NavixMapKeyInjector::class.java.classLoader,
        )
        clazz.getField(fieldName).get(null) as? TencentMapOptions
    }.getOrNull()
}
