package com.visualzyzy.chuxingdazi.di

import com.visualzyzy.chuxingdazi.data.appfunctions.route.AndroidNavPermissionSource
import com.visualzyzy.chuxingdazi.data.appfunctions.route.NavPermissionSource
import com.visualzyzy.chuxingdazi.data.appfunctions.route.NaviSdkEngineGateway
import com.visualzyzy.chuxingdazi.data.appfunctions.route.NavigationEngineGateway
import com.visualzyzy.chuxingdazi.data.appfunctions.route.NavigationIntentFactory
import com.visualzyzy.chuxingdazi.data.appfunctions.route.PrefsRouteLastCitySource
import com.visualzyzy.chuxingdazi.data.appfunctions.route.RouteLastCitySource
import com.visualzyzy.chuxingdazi.data.appfunctions.route.RoutePlanReader
import com.visualzyzy.chuxingdazi.data.appfunctions.route.RoutePlanningGateway
import com.visualzyzy.chuxingdazi.data.appfunctions.route.StoreRoutePlanReader
import com.visualzyzy.chuxingdazi.data.appfunctions.route.TencentRoutePlanningGateway
import com.visualzyzy.chuxingdazi.ui.navi.AndroidNavigationIntentFactory
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/**
 * 路线域应用服务的可替换边界绑定。
 *
 * 生产用腾讯算路与 DataStore 城市来源；单测直接构造 `RouteAppOperations` 并传入假网关，
 * 不加载本模块、不连真实网络。导航交接的引擎/权限/Intent 工厂同样在此绑定。
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class RouteFunctionsModule {

    @Binds
    abstract fun bindRoutePlanningGateway(impl: TencentRoutePlanningGateway): RoutePlanningGateway

    @Binds
    abstract fun bindRouteLastCitySource(impl: PrefsRouteLastCitySource): RouteLastCitySource

    @Binds
    abstract fun bindRoutePlanReader(impl: StoreRoutePlanReader): RoutePlanReader

    @Binds
    abstract fun bindNavigationEngineGateway(impl: NaviSdkEngineGateway): NavigationEngineGateway

    @Binds
    abstract fun bindNavPermissionSource(impl: AndroidNavPermissionSource): NavPermissionSource

    @Binds
    abstract fun bindNavigationIntentFactory(impl: AndroidNavigationIntentFactory): NavigationIntentFactory
}
