package com.visualzyzy.chuxingdazi.data.tencent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** 腾讯位置服务状态码分类单测：0 成功；327/328/329/379 明确无公交；其余请求失败；describe 只认表内码。 */
class LbsStatusTest {

    @Test
    fun zeroIsOk() {
        assertEquals(LbsStatusCategory.OK, LbsStatus.category(0))
    }

    @Test
    fun noTransitCodes() {
        listOf(327, 328, 329, 379).forEach {
            assertEquals("$it 应归明确无公交", LbsStatusCategory.NO_TRANSIT, LbsStatus.category(it))
        }
    }

    @Test
    fun everythingElseIsRequestFailed() {
        listOf(120, 373, 500, -1, -2, -3, 10000, 19999, 12345, 408).forEach {
            assertEquals("$it 应归请求失败", LbsStatusCategory.REQUEST_FAILED, LbsStatus.category(it))
        }
    }

    @Test
    fun describeReturnsOfficialTextForTableCodes() {
        assertEquals("无可达公交路线", LbsStatus.describe(328))
        assertEquals("起终点距离超长", LbsStatus.describe(373))
        assertEquals("此key每秒请求量已达到上限", LbsStatus.describe(120))
        assertEquals("后端超时", LbsStatus.describe(500))
        assertNotNull(LbsStatus.describe(0))
    }

    @Test
    fun describeReturnsNullForInternalAndUnknownCodes() {
        listOf(-1, -2, -3, 10000, 12345).forEach {
            assertNull("$it 不在官方表内", LbsStatus.describe(it))
        }
    }
}
