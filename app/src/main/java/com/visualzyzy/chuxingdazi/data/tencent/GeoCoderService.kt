package com.visualzyzy.chuxingdazi.data.tencent

import android.content.Context
import androidx.annotation.VisibleForTesting
import com.tencent.lbssearch.TencentSearch
import com.tencent.lbssearch.httpresponse.BaseObject
import com.tencent.lbssearch.httpresponse.HttpResponseListener
// ⚠️ 包段 `object` 是 Kotlin 关键字，import 必须反引号转义（com.tencent.lbssearch.object.*）
import com.tencent.lbssearch.`object`.param.Address2GeoParam
import com.tencent.lbssearch.`object`.param.Geo2AddressParam
import com.tencent.lbssearch.`object`.result.Geo2AddressResultObject
import com.tencent.lbssearch.`object`.result.Address2GeoResultObject
import com.tencent.tencentmap.mapsdk.maps.model.LatLng
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * 腾讯检索服务薄封装（lbssearch geo2address / address2geo）。
 *
 * - 按当前 key 复用 TencentSearch 实例：同一 key 复用，key 变化重建；key 经 [TencentSdk.currentKey]
 *   读取，空 key 直接返回失败（检索接口无 key 必然报错，省一次网络请求）。
 * - TencentSearch 没有请求级取消：其 cancelAll() 会经 HttpProvider 取消进程内所有在途 lbssearch
 *   请求。因此协程取消只丢弃本次请求的回调结果，不调用 cancelAll，避免波及其它并发请求。
 * - 统一使用 3 参构造器，key 必须落 apiKey 位。
 */
object GeoCoderService {

    /** 单次检索请求的最小客户端边界；生产实现委托 TencentSearch，单测可替换。 */
    internal interface SearchClient {
        fun geo2address(param: Geo2AddressParam, listener: HttpResponseListener<BaseObject>)
        fun address2geo(param: Address2GeoParam, listener: HttpResponseListener<BaseObject>)
    }

    private class TencentSearchClient(private val delegate: TencentSearch) : SearchClient {
        override fun geo2address(param: Geo2AddressParam, listener: HttpResponseListener<BaseObject>) {
            delegate.geo2address(param, listener)
        }

        override fun address2geo(param: Address2GeoParam, listener: HttpResponseListener<BaseObject>) {
            delegate.address2geo(param, listener)
        }
    }

    /** 单次请求的完成守卫：取消后只丢弃回调，不向 SDK 发起全局取消。 */
    private class RequestGuard {
        private val pending = AtomicBoolean(true)

        fun cancel() {
            pending.set(false)
        }

        fun deliver(block: () -> Unit) {
            if (pending.compareAndSet(true, false)) block()
        }
    }

    private val clientLock = Any()
    private var cachedKey: String? = null
    private var cachedClient: SearchClient? = null

    /** 单测注入点：非 null 时替代生产 TencentSearch 客户端；生产恒为 null。 */
    @VisibleForTesting
    internal var clientProvider: ((Context) -> SearchClient?)? = null
        set(value) {
            synchronized(clientLock) {
                if (field !== value) {
                    field = value
                    cachedKey = null
                    cachedClient = null
                }
            }
        }

    /** 单测注入点：读取当前 key；生产读取 [TencentSdk.currentKey]。 */
    @VisibleForTesting
    internal var keyProvider: () -> String? = { TencentSdk.currentKey }
        set(value) {
            synchronized(clientLock) {
                if (field !== value) {
                    field = value
                    cachedKey = null
                    cachedClient = null
                }
            }
        }

    private fun newClient(context: Context): SearchClient? {
        val key = keyProvider.invoke()?.takeIf { it.isNotBlank() } ?: return null
        synchronized(clientLock) {
            cachedClient?.let { if (cachedKey == key) return it }
            val created = clientProvider?.invoke(context) ?: runCatching {
                // 3 参构造器：key 必须落 apiKey 位（2 参构造器 key 进 secretKey 位不进请求）
                TencentSearchClient(TencentSearch(context.applicationContext, key, null))
            }.getOrNull()
            if (created != null) {
                cachedKey = key
                cachedClient = created
            }
            return created
        }
    }

    /**
     * 逆地理编码结果（S06/S03 pointed_information：semantic=主地址语义化描述，
     * address=完整地址，poiName=附近 POI 名）。
     * province/city 来自腾讯 address_component（只信 SDK，App 不自建区划库），
     * 保存点位时一并落库；取不到为空串。
     */
    data class ReverseGeocodeInfo(
        val address: String,
        val semantic: String,
        val poiName: String?,
        val province: String = "",
        val city: String = "",
        val district: String = "",
    ) {
        /** 名称兜底链：附近 POI 名 → 语义化描述 → 完整地址（§6 S06 名称留空回退）。 */
        val nameCandidate: String
            get() = poiName?.takeIf { it.isNotBlank() }
                ?: semantic.takeIf { it.isNotBlank() }
                ?: address

        val provinceOrNull: String? get() = province.takeIf { it.isNotBlank() }
        val cityOrNull: String? get() = city.takeIf { it.isNotBlank() }
    }

    /**
     * 挂起式逆地理。失败（无 key / 请求错误 / 无结果）返回 null。
     * formatted_addresses.recommend = 腾讯的「推荐地址」（语义化，如「北山街 · 靠近断桥残雪」同位）；
     * pois 首个 = 附近 POI（名称兜底链首位）。
     */
    suspend fun reverseGeocode(context: Context, lat: Double, lng: Double): ReverseGeocodeInfo? {
        val client = newClient(context) ?: return null
        return suspendCancellableCoroutine { cont ->
            val guard = RequestGuard()
            cont.invokeOnCancellation { guard.cancel() }
            if (!cont.isActive) return@suspendCancellableCoroutine
            runCatching {
                client.geo2address(
                    Geo2AddressParam(LatLng(lat, lng)).getPoi(true),
                    object : HttpResponseListener<BaseObject> {
                        override fun onSuccess(statusCode: Int, obj: BaseObject?) {
                            guard.deliver {
                                if (!cont.isActive) return@deliver
                                val result = (obj as? Geo2AddressResultObject)?.result
                                if (result == null) {
                                    cont.resume(null)
                                    return@deliver
                                }
                                val address = result.address.orEmpty()
                                val semantic = result.formatted_addresses?.recommend.orEmpty()
                                if (address.isBlank() && semantic.isBlank()) {
                                    cont.resume(null)
                                    return@deliver
                                }
                                val component = result.address_component
                                cont.resume(
                                    ReverseGeocodeInfo(
                                        address = address,
                                        semantic = semantic,
                                        poiName = result.pois?.firstOrNull()?.title
                                            ?: result.address_reference?.famous_area?.title?.takeIf { it.isNotBlank() },
                                        province = component?.province.orEmpty(),
                                        city = component?.city.orEmpty(),
                                        district = component?.district.orEmpty(),
                                    ),
                                )
                            }
                        }

                        override fun onFailure(statusCode: Int, msg: String?, throwable: Throwable?) {
                            guard.deliver { if (cont.isActive) cont.resume(null) }
                        }
                    },
                )
            }.onFailure {
                guard.deliver { if (cont.isActive) cont.resume(null) }
            }
        }
    }

    /** 城市名 → 城市中心坐标（P10 选中某市后地图切换；失败回 null 由调用方提示）。 */
    suspend fun geocode(context: Context, name: String): LatLng? {
        val client = newClient(context) ?: return null
        return suspendCancellableCoroutine { cont ->
            val guard = RequestGuard()
            cont.invokeOnCancellation { guard.cancel() }
            if (!cont.isActive) return@suspendCancellableCoroutine
            runCatching {
                client.address2geo(
                    Address2GeoParam(name),
                    object : HttpResponseListener<BaseObject> {
                        override fun onSuccess(statusCode: Int, obj: BaseObject?) {
                            guard.deliver {
                                if (!cont.isActive) return@deliver
                                val result = obj as? Address2GeoResultObject
                                cont.resume(result?.result?.latLng)
                            }
                        }

                        override fun onFailure(statusCode: Int, msg: String?, throwable: Throwable?) {
                            guard.deliver { if (cont.isActive) cont.resume(null) }
                        }
                    },
                )
            }.onFailure {
                guard.deliver { if (cont.isActive) cont.resume(null) }
            }
        }
    }
}
