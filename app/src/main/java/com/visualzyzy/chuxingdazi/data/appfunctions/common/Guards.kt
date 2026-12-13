package com.visualzyzy.chuxingdazi.data.appfunctions.common

import android.content.Context
import com.visualzyzy.chuxingdazi.data.prefs.Prefs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first

/**
 * 函数执行前的公共门禁（本身不抛官方异常，只产出内部判定）。
 *
 * 入口适配层负责把未通过的结果转成官方 `AppFunctionDeniedException` /
 * `AppFunctionPermissionRequiredException`，从而让公共层保持零 `androidx.appfunctions` 依赖。
 */
object PrivacyGate {

    /** 是否已同意隐私政策；读取失败按未同意处理（不泄露业务数据）。 */
    suspend fun isAgreed(context: Context): Boolean =
        readOrDefault(false) { Prefs.privacyAgreed(context).first() }
}

/**
 * 「启用 AI 控制」开关的判定层。
 *
 * 默认关闭；读取失败也按关闭处理（失败方向安全，不放行任何业务数据）。
 * 本对象只做判定，不抛官方异常，保持公共层零 `androidx.appfunctions` 依赖。
 */
object AiControlGate {

    suspend fun isEnabled(context: Context): Boolean =
        readOrDefault(false) { Prefs.aiControlEnabled(context).first() }
}

object SdkKeyGate {

    /**
     * `searchPlaces` / `reverseGeocode` / `planRoute` / `prepareNavigation` 使用。
     *
     * 三种结局分开报：已配置放行；确实没配抛 PERMISSION_REQUIRED（入口映射为官方
     * PermissionRequired，引导 S02/S13）；读取失败抛 INTERNAL（入口映射为 3000），
     * 不能把存储故障说成「请去填 Key」。
     */
    suspend fun requireKey(context: Context) {
        val configured = try {
            !Prefs.sdkKey(context).first().isNullOrBlank()
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Exception) {
            throw AppFunctionFailure.internal("读取应用设置失败，请稍后重试", error)
        }
        if (!configured) {
            throw AppFunctionFailure.permissionRequired(
                "尚未配置腾讯位置服务 Key，请先在应用设置中填写后再调用本函数",
            )
        }
    }
}

/**
 * 读取失败按 [fallback] 处理；协程取消必须继续向上传播，不能被兜底吞掉。
 * `runCatching` 会连取消一起吞掉，读取设置这类「失败按缺省值」的地方统一用本函数。
 */
internal suspend fun <T> readOrDefault(fallback: T, read: suspend () -> T): T =
    try {
        read()
    } catch (cancel: CancellationException) {
        throw cancel
    } catch (_: Exception) {
        fallback
    }
