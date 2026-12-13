package com.visualzyzy.chuxingdazi.di

import android.content.Context
import android.util.Log
import com.visualzyzy.chuxingdazi.data.appfunctions.common.AppFunctionPrivateStateCleaner
import com.visualzyzy.chuxingdazi.data.appfunctions.common.ConfirmationStore
import com.visualzyzy.chuxingdazi.data.appfunctions.common.InstallIdentity
import com.visualzyzy.chuxingdazi.data.appfunctions.route.NavigationTuning
import com.visualzyzy.chuxingdazi.data.appfunctions.route.RoutePlanStore
import com.visualzyzy.chuxingdazi.data.navi.NavigationHandoffRepository
import com.visualzyzy.chuxingdazi.data.navi.NavigationHandoffStore
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.io.File
import javax.inject.Singleton

/**
 * AppFunctions 公共层依赖。RequestLedger 由构造器直接注入数据库与安装身份；
 * ConfirmationStore 需要应用私有文件路径，由本模块提供单例。
 */
@Module
@InstallIn(SingletonComponent::class)
object AppFunctionsModule {

    /**
     * 每次安装的身份密钥：放在 `noBackupFilesDir`，系统自动备份与整机备份都不会带走。
     * 换机恢复后密钥重新生成，旧 token 与账本行随之失效。
     *
     * 每个进程只在这里读一次盘：应用启动注入 `BackupManager` 时经 `ConfirmationStore` 取到本单例，
     * 文件约百字节；AppFunctions 的调用路径上无安装身份的磁盘读写。
     * 读取/写入失败时退回进程内临时身份（不落盘、不覆盖原文件），避免启动注入崩溃；
     * 旧身份对应的 token 与账本行校验失败后按不存在/不可用处理。
     */
    @Provides
    @Singleton
    fun provideInstallIdentity(@ApplicationContext context: Context): InstallIdentity {
        val file = File(context.noBackupFilesDir, "appfunctions/install_identity.json")
        return InstallIdentity.loadOrEphemeral(file) { error ->
            Log.e("InstallIdentity", "读取安装身份失败，使用进程内临时身份：${error.message}", error)
        }
    }

    /**
     * 确认 token 文件：与密钥同放 `noBackupFilesDir`，不进入自动备份/整机备份。
     * token 本身还有进程 nonce 与安装 HMAC 双重校验。
     */
    @Provides
    @Singleton
    fun provideConfirmationStore(
        @ApplicationContext context: Context,
        identity: InstallIdentity,
    ): ConfirmationStore =
        ConfirmationStore(
            file = File(context.noBackupFilesDir, "appfunctions/confirmation_tokens.json"),
            identity = identity,
        )

    /**
     * 算路方案文件：与确认 token 同目录（`noBackupFilesDir`，不进备份）。
     * 30 分钟有效、最多 10 份；文件损坏时由 store 丢弃重建，这里只把首条损坏日志打出来。
     */
    @Provides
    @Singleton
    fun provideRoutePlanStore(@ApplicationContext context: Context): RoutePlanStore =
        RoutePlanStore(
            dir = File(context.noBackupFilesDir, "appfunctions"),
            onCorrupt = { message -> Log.w("RoutePlanStore", message) },
        )

    /**
     * 导航交接文件：与方案/确认 token 同目录（`noBackupFilesDir`，不进备份）。
     * 30 分钟有效；驾/步/骑同一时刻只有一个有效，公交按 handoffId 隔离。
     */
    @Provides
    @Singleton
    fun provideNavigationHandoffStore(@ApplicationContext context: Context): NavigationHandoffRepository =
        NavigationHandoffStore(
            dir = File(context.noBackupFilesDir, "appfunctions"),
            onCorrupt = { message -> Log.w("NavigationHandoffStore", message) },
        )

    /** 导航准备超时与时钟；生产用默认值，单测自行构造缩短超时的实例。 */
    @Provides
    fun provideNavigationTuning(): NavigationTuning = NavigationTuning()

    /**
     * 清空数据时清理 AppFunctions 私有文件的组合入口。
     *
     * `clearHandoffs` 与确认 token 一起在数据库清空前调用；`clearRoutePlans` 在数据库清空
     * 后调用。两个 store 各自持写互斥，不会与在途写交叉出半截文件。
     */
    @Provides
    @Singleton
    fun providePrivateStateCleaner(
        routePlanStore: RoutePlanStore,
        handoffRepository: NavigationHandoffRepository,
    ): AppFunctionPrivateStateCleaner = object : AppFunctionPrivateStateCleaner {
        override suspend fun clearHandoffs() {
            handoffRepository.clear()
        }

        override suspend fun clearRoutePlans() {
            routePlanStore.clear()
        }
    }
}
