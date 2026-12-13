package com.visualzyzy.chuxingdazi.di

import com.visualzyzy.chuxingdazi.data.appfunctions.domain.PlaceRegionRefresher
import com.visualzyzy.chuxingdazi.data.appfunctions.domain.PlaceSuggestionGateway
import com.visualzyzy.chuxingdazi.data.appfunctions.domain.RegionHealerPlaceRefresher
import com.visualzyzy.chuxingdazi.data.appfunctions.domain.ReverseGeocodeGateway
import com.visualzyzy.chuxingdazi.data.appfunctions.domain.TencentPlaceSuggestionGateway
import com.visualzyzy.chuxingdazi.data.appfunctions.domain.TencentReverseGeocodeGateway
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/**
 * 点位域应用服务的可替换边界绑定。
 *
 * 生产用腾讯实现；单测直接构造 `PlaceAppOperations` 并传入假网关，不加载本模块。
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class PlaceFunctionsModule {

    @Binds
    abstract fun bindPlaceSuggestionGateway(impl: TencentPlaceSuggestionGateway): PlaceSuggestionGateway

    @Binds
    abstract fun bindReverseGeocodeGateway(impl: TencentReverseGeocodeGateway): ReverseGeocodeGateway

    @Binds
    abstract fun bindPlaceRegionRefresher(impl: RegionHealerPlaceRefresher): PlaceRegionRefresher
}
