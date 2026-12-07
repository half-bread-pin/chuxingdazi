package com.visualzyzy.chuxingdazi.data.tencent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 断链二查话术分类（审查 #5）：
 * 只有请求成功或服务端明确「无公交」才给结论；网络/配额/key 等请求失败退回通用文案（null）。
 */
class TransitDiagnoseTextTest {

    private val noCoverage = "该路线无公交覆盖，可切换步行/骑行/驾车方式"
    private val suspended = "该时段公交已停运（末班车已过/首班未发），建议步行/骑行/打车前往"

    @Test
    fun successWithoutSchemesIsCoverageProblem() {
        assertEquals(noCoverage, diagnoseTransitText(0, hasSchemes = false))
    }

    @Test
    fun successWithSchemesMeansSuspendedNow() {
        assertEquals(suspended, diagnoseTransitText(0, hasSchemes = true))
    }

    @Test
    fun explicitNoTransitCodeIsCoverageProblem() {
        assertEquals(noCoverage, diagnoseTransitText(328, hasSchemes = false))
    }

    @Test
    fun requestFailureCodesReturnNull() {
        listOf(373, 120, 500, -1).forEach {
            assertNull("$it 是请求失败，不能断言无公交覆盖", diagnoseTransitText(it, hasSchemes = false))
        }
    }

    @Test
    fun nullStatusCodeReturnsNull() {
        assertNull(diagnoseTransitText(null, hasSchemes = false))
    }
}
