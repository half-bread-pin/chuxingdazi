package com.visualzyzy.chuxingdazi.appfunctions

import android.content.Context
import androidx.appfunctions.AppFunctionDeniedException
import com.visualzyzy.chuxingdazi.data.appfunctions.common.AiControlGate
import com.visualzyzy.chuxingdazi.data.appfunctions.common.AppFunctionFailure
import com.visualzyzy.chuxingdazi.data.appfunctions.common.PrivacyGate
import com.visualzyzy.chuxingdazi.data.appfunctions.common.SdkKeyGate

/**
 * 入口层守卫：把公共层的判定转成官方异常。
 *
 * 隐私门必须在参数校验之前执行，未同意时只返回 Denied，不泄露「参数非法」等信息。
 * AI 控制门紧跟隐私门之后：未开启时返回 Disabled(1002)，提示用户在应用设置中开启。
 * Key 门只供 `searchPlaces` / `reverseGeocode` / `planRoute` / `prepareNavigation` 使用。
 */
object AppFunctionEntryGuards {

    /** 关闭「AI 控制」时的固定提示；测试逐字锁定，避免文案漂移。 */
    const val AI_CONTROL_DISABLED_MESSAGE =
        "AI 控制未开启：请在应用「设置 → AI 控制」中开启后重试"

    suspend fun requirePrivacyAgreed(context: Context) {
        if (!PrivacyGate.isAgreed(context)) {
            throw AppFunctionDeniedException(
                "用户尚未同意隐私政策，不能读取或修改业务数据；请先引导用户在应用内同意隐私政策后重试",
            )
        }
    }

    /** 未开启「AI 控制」时抛官方 Disabled（1002）；内部码经 [AppFunctionErrorMapper] 映射。 */
    suspend fun requireAiControlEnabled(context: Context) {
        if (!AiControlGate.isEnabled(context)) {
            throw AppFunctionErrorMapper.toOfficial(
                AppFunctionFailure.disabled(AI_CONTROL_DISABLED_MESSAGE),
            )
        }
    }

    /**
     * 所有对外函数统一的第一道门：先隐私、后 AI 控制（顺序不可颠倒）。
     *
     * 合并入口避免 34 处各写两行、将来新增函数漏掉其中一道门。
     */
    suspend fun requireGates(context: Context) {
        requirePrivacyAgreed(context)
        requireAiControlEnabled(context)
    }

    /** 无 Key 时抛官方 PermissionRequired（内部错误码经 [AppFunctionErrorMapper] 映射）。 */
    suspend fun requireSdkKey(context: Context) {
        try {
            SdkKeyGate.requireKey(context)
        } catch (failure: com.visualzyzy.chuxingdazi.data.appfunctions.common.AppFunctionFailure) {
            throw AppFunctionErrorMapper.toOfficial(failure)
        }
    }
}
