package com.visualzyzy.chuxingdazi.data.appfunctions

import com.visualzyzy.chuxingdazi.data.appfunctions.common.AppFunctionErrorCode
import com.visualzyzy.chuxingdazi.data.appfunctions.common.AppFunctionFailure
import com.visualzyzy.chuxingdazi.data.appfunctions.common.PageRequest
import com.visualzyzy.chuxingdazi.data.appfunctions.common.Paging
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** 分页契约：省略默认值、边界拒绝、offset 越界与 hasMore 语义。 */
class PagingTest {

    @Test
    fun `省略 offset 与 limit 使用默认值`() {
        assertEquals(PageRequest(0, 50), Paging.resolve(null, null))
        assertEquals(PageRequest(0, 50), Paging.resolve(0, null))
        assertEquals(PageRequest(7, 200), Paging.resolve(7, 200))
    }

    @Test
    fun `limit 为 0 按省略处理取默认值`() {
        assertEquals(PageRequest(0, 50), Paging.resolve(null, 0))
        assertEquals(PageRequest(0, 50), Paging.resolve(0, 0))
    }

    @Test
    fun `limit 负数拒绝`() {
        listOf(-1, -200).forEach { limit ->
            try {
                Paging.resolve(null, limit)
                fail("limit=$limit 应被拒绝")
            } catch (e: AppFunctionFailure) {
                assertEquals(limit.toString(), AppFunctionErrorCode.INVALID_ARGUMENT, e.code)
            }
        }
    }

    @Test
    fun `limit 1 与 200 合法`() {
        assertEquals(PageRequest(0, 1), Paging.resolve(null, 1))
        assertEquals(PageRequest(0, 200), Paging.resolve(null, 200))
    }

    @Test
    fun `limit 超过 200 按超限拒绝`() {
        try {
            Paging.resolve(null, 201)
            fail("limit=201 应被拒绝")
        } catch (e: AppFunctionFailure) {
            assertEquals(AppFunctionErrorCode.LIMIT_EXCEEDED, e.code)
        }
    }

    @Test
    fun `offset 负数拒绝但 0 合法`() {
        assertEquals(0, Paging.resolve(0, 1).offset)
        try {
            Paging.resolve(-1, 1)
            fail("offset=-1 应被拒绝")
        } catch (e: AppFunctionFailure) {
            assertEquals(AppFunctionErrorCode.INVALID_ARGUMENT, e.code)
        }
    }

    @Test
    fun `默认 50 条分页与 hasMore`() {
        val all = (0 until 120).toList()
        val first = Paging.slice(all)
        assertEquals(50, first.items.size)
        assertEquals(120, first.total)
        assertEquals(0, first.offset)
        assertEquals(50, first.limit)
        assertTrue(first.hasMore)

        val second = Paging.slice(all, offset = 50)
        assertEquals(50, second.items.size)
        assertEquals(50, second.offset)
        assertTrue(second.hasMore)

        val third = Paging.slice(all, offset = 100)
        assertEquals(20, third.items.size)
        assertFalse(third.hasMore)
    }

    @Test
    fun `offset 越界返回空且 hasMore 为 false`() {
        val slice = Paging.slice(listOf(1, 2, 3), offset = 500, limit = 10)
        assertTrue(slice.items.isEmpty())
        assertEquals(3, slice.total)
        assertFalse(slice.hasMore)
    }

    @Test
    fun `空列表 hasMore 为 false`() {
        val slice = Paging.slice(emptyList<String>())
        assertTrue(slice.items.isEmpty())
        assertEquals(0, slice.total)
        assertFalse(slice.hasMore)
    }

    @Test
    fun `正好最后一页 hasMore 为 false`() {
        val slice = Paging.slice((0 until 100).toList(), offset = 50, limit = 50)
        assertEquals(50, slice.items.size)
        assertFalse(slice.hasMore)
    }

    @Test
    fun `直接构造的负数 offset 或 limit 被拒绝而不是越界`() {
        listOf(
            PageRequest(-1, 10),
            PageRequest(0, -1),
        ).forEach { request ->
            try {
                Paging.slice(listOf(1, 2, 3), request)
                fail("非法分页请求应被拒绝：$request")
            } catch (e: AppFunctionFailure) {
                assertEquals(AppFunctionErrorCode.INVALID_ARGUMENT, e.code)
            }
        }
    }

    @Test
    fun `直接构造的 limit 为 0 按省略取默认值且 hasMore 不会死循环`() {
        val all = (0 until 120).toList()
        val slice = Paging.slice(all, PageRequest(0, 0))
        assertEquals(50, slice.items.size)
        assertEquals(50, slice.limit)
        assertTrue(slice.hasMore)

        val tail = Paging.slice(listOf(1, 2, 3), PageRequest(0, 0))
        assertEquals(3, tail.items.size)
        assertFalse(tail.hasMore)
    }
}
