package com.visualzyzy.chuxingdazi

import android.app.Application
import com.visualzyzy.chuxingdazi.data.prefs.Prefs
import com.visualzyzy.chuxingdazi.data.repo.CategoryRepository
import com.visualzyzy.chuxingdazi.data.tencent.TencentSdk
import com.visualzyzy.chuxingdazi.di.ApplicationScope
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

@HiltAndroidApp
class ChuxingdaziApp : Application() {

    companion object {
        /** 进程内 Application 实例（TencentSdk.prepareNavicoreForMap 等无 Context 入口的组件用）。 */
        @Volatile
        var instance: ChuxingdaziApp? = null
            private set
    }

    @Inject
    lateinit var categoryRepository: CategoryRepository

    @Inject
    @ApplicationScope
    lateinit var appScope: CoroutineScope

    @Inject
    lateinit var backupManager: com.visualzyzy.chuxingdazi.data.backup.BackupManager

    @Inject
    lateinit var districtRepository: com.visualzyzy.chuxingdazi.data.region.DistrictRepository

    override fun onCreate() {
        super.onCreate()
        instance = this
        // 备份导出/分享需要 ContentResolver 与分享用 Context（BackupManager 不持 Context）
        backupManager.resolverProvider = { contentResolver }
        backupManager.appContextForShare = this
        // 启动流程：仅在用户已同意隐私后才初始化腾讯 SDK。
        // 未同意（首装）时不做任何 SDK 初始化，等 S01 同意后再调 TencentSdk.ensureInitialized。
        // 预载 navix/navicore 传 false：AI 以后台 bound-service 拉起进程时，最初几百毫秒会被
        // 系统按后台应用挡住网络，此刻 navix 鉴权必失败并被 SDK 记住（导航页随后报 -201）。
        // navicore 由第一个前台建图/导航入口在建图之前加载（时序铁律见 prepareNavicoreForMap）。
        val snapshot = runBlocking { Prefs.snapshot(this@ChuxingdaziApp) }
        if (snapshot.privacyAgreed) {
            TencentSdk.ensureInitialized(this, snapshot.sdkKey, preloadNavigation = false)
            // 行政区划数据：2 个月到期检查（只在启动时查一次；到期后台刷新，不影响 UI）
            appScope.launch { districtRepository.refreshIfDue() }
        }
        // 内置 7 分类种子：幂等，缺哪个补哪个，不覆盖用户已改的值
        appScope.launch { categoryRepository.seedBuiltins() }
    }
}
