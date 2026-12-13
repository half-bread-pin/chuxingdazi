package com.visualzyzy.chuxingdazi.data.appfunctions.common

/**
 * 公共层内部错误码。领域应用服务、守卫、账本和确认存储只抛本类型，
 * 由 AppFunctions 入口的薄适配层（`appfunctions/AppFunctionErrorMapper`）映射为官方异常族。
 *
 * 这样公共层不引用 `androidx.appfunctions` 类型，也不依赖 API 36，可在 minSdk 24 独立运行。
 */
enum class AppFunctionErrorCode {
    INVALID_ARGUMENT,
    ELEMENT_NOT_FOUND,
    ELEMENT_ALREADY_EXISTS,
    LIMIT_EXCEEDED,
    NOT_SUPPORTED,
    PERMISSION_REQUIRED,
    DENIED,
    /** 用户在「设置 → AI 控制」关闭了本能力；对应官方错误码 1002。 */
    DISABLED,
    CONFLICT,
    INTERNAL,
}

/**
 * 统一内部异常。`message` 是给调用方/用户看的简短原因，不携带参数全文或敏感数据。
 */
class AppFunctionFailure(
    val code: AppFunctionErrorCode,
    override val message: String,
    cause: Throwable? = null,
) : Exception(message, cause) {

    companion object {
        fun invalidArgument(message: String, cause: Throwable? = null): AppFunctionFailure =
            AppFunctionFailure(AppFunctionErrorCode.INVALID_ARGUMENT, message, cause)

        fun elementNotFound(message: String): AppFunctionFailure =
            AppFunctionFailure(AppFunctionErrorCode.ELEMENT_NOT_FOUND, message)

        fun elementAlreadyExists(message: String): AppFunctionFailure =
            AppFunctionFailure(AppFunctionErrorCode.ELEMENT_ALREADY_EXISTS, message)

        fun limitExceeded(message: String): AppFunctionFailure =
            AppFunctionFailure(AppFunctionErrorCode.LIMIT_EXCEEDED, message)

        fun notSupported(message: String): AppFunctionFailure =
            AppFunctionFailure(AppFunctionErrorCode.NOT_SUPPORTED, message)

        fun permissionRequired(message: String): AppFunctionFailure =
            AppFunctionFailure(AppFunctionErrorCode.PERMISSION_REQUIRED, message)

        fun denied(message: String): AppFunctionFailure =
            AppFunctionFailure(AppFunctionErrorCode.DENIED, message)

        fun disabled(message: String): AppFunctionFailure =
            AppFunctionFailure(AppFunctionErrorCode.DISABLED, message)

        fun internal(message: String, cause: Throwable? = null): AppFunctionFailure =
            AppFunctionFailure(AppFunctionErrorCode.INTERNAL, message, cause)
    }
}
