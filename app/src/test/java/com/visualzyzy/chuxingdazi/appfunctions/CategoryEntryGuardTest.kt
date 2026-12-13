package com.visualzyzy.chuxingdazi.appfunctions

import android.content.Context
import androidx.appfunctions.AppFunctionAppUnknownException
import androidx.appfunctions.AppFunctionDeniedException
import androidx.test.core.app.ApplicationProvider
import com.visualzyzy.chuxingdazi.data.appfunctions.common.AppFunctionErrorCode
import com.visualzyzy.chuxingdazi.data.appfunctions.common.AppFunctionFailure
import com.visualzyzy.chuxingdazi.data.db.dao.CategoryCountRow
import com.visualzyzy.chuxingdazi.data.db.entity.CategoryEntity
import com.visualzyzy.chuxingdazi.data.prefs.Prefs
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * `getCategories` 的两道非成功路径（P4-A 审计 重要-1）：
 * 1) 隐私未同意 → 官方 Denied（入口第一道门）；
 * 2) 数据层异常 → 内部 INTERNAL，入口映射为官方 AppUnknown，而不是原始异常。
 *
 * 成功路径的实体映射由 `CategorySummaryMappingTest` 覆盖。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CategoryEntryGuardTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
    }

    @Test
    fun `未同意隐私时分类入口首道门返回 Denied`() = runBlocking {
        Prefs.setPrivacyAgreed(context, false)

        val failure = try {
            AppFunctionEntryGuards.requirePrivacyAgreed(context)
            null
        } catch (denied: AppFunctionDeniedException) {
            denied
        }

        assertTrue("未同意隐私必须抛官方 Denied", failure is AppFunctionDeniedException)
    }

    @Test
    fun `隐私门内部码经映射器得到官方 Denied`() {
        val official = AppFunctionErrorMapper.toOfficial(AppFunctionFailure.denied("未同意"))

        assertTrue(official is AppFunctionDeniedException)
    }

    @Test
    fun `分类数据层异常收敛为 INTERNAL 并映射为 AppUnknown`() = runBlocking {
        val failure = try {
            loadCategorySummaries { throw IllegalStateException("db down") }
            null
        } catch (internal: AppFunctionFailure) {
            internal
        }

        assertEquals(AppFunctionErrorCode.INTERNAL, failure?.code)
        assertTrue(AppFunctionErrorMapper.toOfficial(failure!!) is AppFunctionAppUnknownException)
    }

    @Test
    fun `分类读取成功时按字段模板顺序映射`() = runBlocking {
        val entity = CategoryEntity(
            id = "transit",
            name = "交通",
            iconKey = "transport_train",
            color = "#3B82F6",
            sortIndex = 3,
            isBuiltin = true,
            fieldSchema = """[{"key":"trip_no","label":"班次","type":"TEXT","required":false}]""",
            createdAt = 1L,
            updatedAt = 1L,
        )

        val summaries = loadCategorySummaries {
            listOf(CategoryCountRow(entity, placeCount = 3), CategoryCountRow(entity.copy(id = "hotel"), 0))
        }

        assertEquals(2, summaries.size)
        assertEquals("transit", summaries.first().id)
        assertEquals("交通", summaries.first().name)
        assertEquals(listOf("trip_no"), summaries.first().fields.map { it.key })
        assertEquals("TEXT", summaries.first().fields.single().type)
        assertEquals("点位数取自同一查询的结果列", 3, summaries.first().placeCount)
        assertEquals(0, summaries.last().placeCount)
    }
}
