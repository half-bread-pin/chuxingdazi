package com.visualzyzy.chuxingdazi.data.appfunctions.domain

import android.content.Context
import androidx.room.withTransaction
import com.visualzyzy.chuxingdazi.data.db.ChuxingdaziDatabase
import com.visualzyzy.chuxingdazi.data.repo.RegionHealer
import com.visualzyzy.chuxingdazi.data.tencent.GeoCoderService
import com.visualzyzy.chuxingdazi.data.tencent.SuggestionItem
import com.visualzyzy.chuxingdazi.data.tencent.SuggestionSearcher
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/** 单次联想搜索的取消句柄：取消只作用于本次请求。 */
fun interface SuggestionSearchHandle {
    fun cancel()
}

/**
 * 地点联想搜索的可替换边界。
 *
 * 生产实现直接委托 [SuggestionSearcher]（回调式）；单测注入假实现就能覆盖超时、失败与
 * 取消路径，不需要真实网络。接口本身不引用 `androidx.appfunctions`。
 */
interface PlaceSuggestionGateway {
    fun search(keyword: String, city: String?, onResult: (List<SuggestionItem>?) -> Unit)

    /**
     * 发起可取消的联想搜索。默认实现委托 [search] 并返回空句柄，兼容只关心结果的实现；
     * 生产实现返回取消本次上游请求的句柄。
     */
    fun searchCancellable(
        keyword: String,
        city: String?,
        onResult: (List<SuggestionItem>?) -> Unit,
    ): SuggestionSearchHandle {
        search(keyword, city, onResult)
        return SuggestionSearchHandle {}
    }
}

/** 逆地理编码的可替换边界；生产实现委托挂起式 [GeoCoderService.reverseGeocode]。 */
interface ReverseGeocodeGateway {
    suspend fun reverse(lat: Double, lng: Double): GeoCoderService.ReverseGeocodeInfo?
}

/**
 * 点位写入后的事务与区域回填触发点。
 *
 * `markDirty` / `kick` 必须在业务事务提交之后调用；做成独立接口是为了让单测用假实现
 * 记录调用时机（例如在假实现里查询数据库，证明提交已完成）。
 *
 * [inTransaction] 为同域写入提供与仓储共享的数据库事务边界；默认直接执行，生产实现走
 * 应用数据库事务，单测可注入只验证操作层逻辑的假实现。
 */
interface PlaceRegionRefresher {
    suspend fun <T> inTransaction(block: suspend () -> T): T = block()
    suspend fun markDirty()
    fun kick()
}

/** 生产实现：腾讯联想搜索。 */
@Singleton
class TencentPlaceSuggestionGateway @Inject constructor(
    @ApplicationContext context: Context,
) : PlaceSuggestionGateway {

    private val searcher = SuggestionSearcher(context)

    override fun search(keyword: String, city: String?, onResult: (List<SuggestionItem>?) -> Unit) {
        searcher.search(keyword, city, onResult)
    }

    override fun searchCancellable(
        keyword: String,
        city: String?,
        onResult: (List<SuggestionItem>?) -> Unit,
    ): SuggestionSearchHandle {
        val cancel = searcher.search(keyword, city, onResult)
        return SuggestionSearchHandle { cancel() }
    }
}

/** 生产实现：腾讯逆地理。 */
@Singleton
class TencentReverseGeocodeGateway @Inject constructor(
    @ApplicationContext private val context: Context,
) : ReverseGeocodeGateway {

    override suspend fun reverse(lat: Double, lng: Double): GeoCoderService.ReverseGeocodeInfo? =
        GeoCoderService.reverseGeocode(context, lat, lng)
}

/** 生产实现：把区域自愈的触发委托给既有 [RegionHealer]。 */
@Singleton
class RegionHealerPlaceRefresher @Inject constructor(
    private val regionHealer: RegionHealer,
    private val db: ChuxingdaziDatabase,
) : PlaceRegionRefresher {

    override suspend fun <T> inTransaction(block: suspend () -> T): T =
        db.withTransaction { block() }

    override suspend fun markDirty() = regionHealer.markDirty()

    override fun kick() = regionHealer.kick()
}
