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
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 内部错误码到官方异常族的契约映射。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AppFunctionErrorMapperTest {

    @Test
    fun `每个错误码映射到对应官方异常类型与消息`() {
        val cases: List<Pair<AppFunctionErrorCode, Class<out Exception>>> = listOf(
            AppFunctionErrorCode.INVALID_ARGUMENT to AppFunctionInvalidArgumentException::class.java,
            AppFunctionErrorCode.ELEMENT_NOT_FOUND to AppFunctionElementNotFoundException::class.java,
            AppFunctionErrorCode.ELEMENT_ALREADY_EXISTS to AppFunctionElementAlreadyExistsException::class.java,
            AppFunctionErrorCode.LIMIT_EXCEEDED to AppFunctionLimitExceededException::class.java,
            AppFunctionErrorCode.NOT_SUPPORTED to AppFunctionNotSupportedException::class.java,
            AppFunctionErrorCode.PERMISSION_REQUIRED to AppFunctionPermissionRequiredException::class.java,
            AppFunctionErrorCode.DENIED to AppFunctionDeniedException::class.java,
            AppFunctionErrorCode.DISABLED to AppFunctionDisabledException::class.java,
            AppFunctionErrorCode.INTERNAL to AppFunctionAppUnknownException::class.java,
        )
        cases.forEach { (code, expectedType) ->
            val message = "原因-$code"
            val mapped = AppFunctionErrorMapper.toOfficial(AppFunctionFailure(code, message))
            assertTrue("$code 应映射为 ${expectedType.simpleName}", expectedType.isInstance(mapped))
            assertEquals(message, mapped.message)
        }
    }

    @Test
    fun `CONFLICT 走 error 抛 IllegalStateException`() {
        val result = runCatching {
            AppFunctionErrorMapper.toOfficial(AppFunctionFailure(AppFunctionErrorCode.CONFLICT, "冲突"))
        }
        assertTrue(result.exceptionOrNull() is IllegalStateException)
    }

    @Test
    fun `translate 成功时返回块的结果`() = runTest {
        val value = AppFunctionErrorMapper.translate { 42 }
        assertEquals(42, value)
    }

    @Test
    fun `translate 把 AppFunctionFailure 翻译为官方异常`() = runTest {
        try {
            AppFunctionErrorMapper.translate<Unit> {
                throw AppFunctionFailure.elementNotFound("点位不存在")
            }
            fail("应抛官方异常")
        } catch (mapped: AppFunctionElementNotFoundException) {
            assertEquals("点位不存在", mapped.message)
        }
    }

    @Test
    fun `translate 对其它异常原样上抛`() = runTest {
        val original = IllegalArgumentException("原始错误")
        try {
            AppFunctionErrorMapper.translate<Unit> { throw original }
            fail("应原样上抛")
        } catch (caught: Exception) {
            assertSame(original, caught)
        }
    }
}
