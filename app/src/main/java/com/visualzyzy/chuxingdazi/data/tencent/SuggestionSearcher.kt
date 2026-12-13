package com.visualzyzy.chuxingdazi.data.tencent

import android.content.Context
import androidx.annotation.VisibleForTesting
import com.tencent.lbssearch.TencentSearch
import com.tencent.lbssearch.httpresponse.BaseObject
import com.tencent.lbssearch.httpresponse.HttpResponseListener
// ⚠️ 包段 `object` 是 Kotlin 关键字，import 必须反引号转义
import com.tencent.lbssearch.`object`.param.SuggestionParam
import com.tencent.lbssearch.`object`.result.SuggestionResultObject
import java.util.concurrent.atomic.AtomicBoolean

/** 联想搜索结果行（S05）。lat/lng 可空——个别联想结果不带坐标。 */
data class SuggestionItem(
    val uid: String?,
    val name: String,
    val address: String?,
    val city: String?,
    val district: String?,
    val tag: String?,
    val lat: Double?,
    val lng: Double?,
    // S05b 点击点位入库时手头有逆地理省份就直接带上（联想结果本身没有，默认 null）
    val province: String? = null,
)

/**
 * 腾讯联想搜索薄封装（§7.2：输入 300ms 防抖由 ViewModel 负责，这里只发请求收结果）。
 * 单实例按 key 复用 TencentSearch：同一 key 复用，key 变化重建；取消只丢弃本次回调，
 * 不调用会波及进程内其它 lbssearch 请求的取消接口。
 * 外部数据不直接当列表 key——uid 空串归一为 null（地区联想行可能出现空/重复 id）。
 */
class SuggestionSearcher(context: Context) {

    /** 单次联想请求的最小客户端边界；生产实现委托 TencentSearch，单测可替换。 */
    internal interface SearchClient {
        fun suggestion(param: SuggestionParam, listener: HttpResponseListener<BaseObject>)
    }

    private class TencentSearchClient(private val delegate: TencentSearch) : SearchClient {
        override fun suggestion(param: SuggestionParam, listener: HttpResponseListener<BaseObject>) {
            delegate.suggestion(param, listener)
        }
    }

    /** 单次请求的完成守卫：取消后只丢弃回调，不触发进程级全局取消。 */
    private class RequestGuard {
        private val pending = AtomicBoolean(true)

        fun cancel() {
            pending.set(false)
        }

        fun deliver(block: () -> Unit) {
            if (pending.compareAndSet(true, false)) block()
        }
    }

    private val appContext = context.applicationContext
    private val clientLock = Any()
    private var cachedKey: String? = null
    private var cachedClient: SearchClient? = null

    private fun client(): SearchClient? {
        val key = keyProvider.invoke().orEmpty()
        synchronized(clientLock) {
            cachedClient?.let { if (cachedKey == key) return it }
            val created = clientProvider?.invoke(appContext) ?: runCatching {
                // 必须用 3 参构造器：key 落 apiKey 位，2 参构造器会把 key 传进 secretKey 位。
                TencentSearchClient(TencentSearch(appContext, key, null))
            }.getOrNull()
            if (created != null) {
                cachedKey = key
                cachedClient = created
            }
            return created
        }
    }

    /**
     * @return 取消本次请求的句柄（只丢弃本次请求的回调，不影响共用实例上的其它请求）。
     * 回调 `null` = 请求被拒（网络/服务异常/无 key，S05 显示重试按钮）。
     * 注意：city 为空时兜底传「全国」（§6 S05 边界：定位失败无城市 → 全国检索）。
     */
    fun search(keyword: String, city: String?, onResult: (List<SuggestionItem>?) -> Unit): () -> Unit {
        val searcher = client()
        if (searcher == null) {
            onResult(null)
            return {}
        }
        val param = SuggestionParam(keyword, city?.takeIf { it.isNotBlank() } ?: "全国")
            .getSubPois(false)
            .pageIndex(1)
            .pageSize(20)
        val guard = RequestGuard()
        runCatching {
            searcher.suggestion(
                param,
                object : HttpResponseListener<BaseObject> {
                    override fun onSuccess(statusCode: Int, obj: BaseObject?) {
                        guard.deliver {
                            val result = obj as? SuggestionResultObject
                            val items = result?.data?.map { info ->
                                SuggestionItem(
                                    // 外部数据不信任：id 空串归一 null（撞 key 崩溃防护）
                                    uid = info.id?.takeIf { it.isNotBlank() },
                                    name = info.title.orEmpty(),
                                    address = info.address?.takeIf { it.isNotBlank() },
                                    city = info.city?.takeIf { it.isNotBlank() },
                                    district = info.district?.takeIf { it.isNotBlank() },
                                    tag = info.category?.takeIf { it.isNotBlank() },
                                    lat = info.latLng?.latitude,
                                    lng = info.latLng?.longitude,
                                    province = info.province?.takeIf { it.isNotBlank() },
                                )
                            } ?: emptyList()
                            onResult(items)
                        }
                    }

                    override fun onFailure(statusCode: Int, msg: String?, throwable: Throwable?) {
                        guard.deliver { onResult(null) }
                    }
                },
            )
        }.onFailure { guard.deliver { onResult(null) } }
        return { guard.cancel() }
    }

    companion object {
        /** 单测注入点：非 null 时替代生产 TencentSearch 客户端；生产恒为 null。 */
        @VisibleForTesting
        internal var clientProvider: ((Context) -> SearchClient?)? = null

        /** 单测注入点：读取当前 key；生产读取 [TencentSdk.currentKey]。 */
        @VisibleForTesting
        internal var keyProvider: () -> String? = { TencentSdk.currentKey }
    }
}
