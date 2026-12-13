package com.visualzyzy.chuxingdazi.appfunctions

import androidx.appfunctions.AppFunctionAppUnknownException
import androidx.appfunctions.AppFunctionDeniedException
import androidx.appfunctions.AppFunctionDisabledException
import androidx.appfunctions.AppFunctionElementAlreadyExistsException
import androidx.appfunctions.AppFunctionElementNotFoundException
import androidx.appfunctions.AppFunctionInvalidArgumentException
import androidx.appfunctions.AppFunctionLimitExceededException
import androidx.appfunctions.AppFunctionNotSupportedException
import androidx.appfunctions.AppFunctionPermissionRequiredException
import com.visualzyzy.chuxingdazi.data.appfunctions.common.AppFunctionErrorCode
import com.visualzyzy.chuxingdazi.data.appfunctions.common.AppFunctionFailure

/**
 * 薄适配层：内部错误码 → 官方异常族。
 *
 * 这是公共层唯一允许引用 `androidx.appfunctions` 的地方；领域服务、守卫、账本和确认存储
 * 保持零 AppFunctions 依赖，可在 minSdk 24 独立运行。所有函数入口都应把领域调用包在
 * [translate] 里，避免内部错误码泄漏到平台。
 */
object AppFunctionErrorMapper {

    fun toOfficial(failure: AppFunctionFailure): Exception = when (failure.code) {
        AppFunctionErrorCode.INVALID_ARGUMENT ->
            AppFunctionInvalidArgumentException(failure.message)

        // 版本冲突不是错误：只能走结果信封（status = CONFLICT），不得用异常表达。
        // 误抛到这里属于编程错误，显式失败而不是映射成 1001，避免被当作参数错误处理。
        AppFunctionErrorCode.CONFLICT ->
            error("版本冲突必须走结果信封，不得作为异常抛出")

        AppFunctionErrorCode.ELEMENT_NOT_FOUND ->
            AppFunctionElementNotFoundException(failure.message)

        AppFunctionErrorCode.ELEMENT_ALREADY_EXISTS ->
            AppFunctionElementAlreadyExistsException(failure.message)

        AppFunctionErrorCode.LIMIT_EXCEEDED ->
            AppFunctionLimitExceededException(failure.message)

        AppFunctionErrorCode.NOT_SUPPORTED ->
            AppFunctionNotSupportedException(failure.message)

        AppFunctionErrorCode.PERMISSION_REQUIRED ->
            AppFunctionPermissionRequiredException(failure.message)

        AppFunctionErrorCode.DENIED ->
            AppFunctionDeniedException(failure.message)

        // 用户关闭「AI 控制」：官方 1002，提示用户到设置里开启。
        AppFunctionErrorCode.DISABLED ->
            AppFunctionDisabledException(failure.message)

        AppFunctionErrorCode.INTERNAL ->
            AppFunctionAppUnknownException(failure.message)
    }

    /** 执行领域调用并把 [AppFunctionFailure] 翻译为官方异常；其它异常原样上抛。 */
    suspend fun <T> translate(block: suspend () -> T): T =
        try {
            block()
        } catch (failure: AppFunctionFailure) {
            throw toOfficial(failure)
        }
}
