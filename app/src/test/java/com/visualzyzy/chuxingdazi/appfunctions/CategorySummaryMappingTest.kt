package com.visualzyzy.chuxingdazi.appfunctions

import com.visualzyzy.chuxingdazi.data.appfunctions.domain.toCategorySummary
import com.visualzyzy.chuxingdazi.data.db.dao.CategoryCountRow
import com.visualzyzy.chuxingdazi.data.db.entity.CategoryEntity
import com.visualzyzy.chuxingdazi.data.model.FieldDef
import com.visualzyzy.chuxingdazi.data.model.FieldSchemaCodec
import com.visualzyzy.chuxingdazi.data.model.FieldType
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** getCategories 的实体适配：字段模板展开顺序、类型枚举名、空模板与非法 JSON 容错。 */
class CategorySummaryMappingTest {

    private fun entity(schema: String, updatedAt: Long = 0L) = CategoryEntity(
        id = "food",
        name = "美食",
        iconKey = "restaurant",
        color = "#FF8800",
        isBuiltin = true,
        fieldSchema = schema,
        createdAt = 0L,
        updatedAt = updatedAt,
    )

    @Test
    fun `映射保留分类标识并展开字段模板`() {
        val schema = listOf(
            FieldDef(
                key = "openHours",
                label = "营业时间",
                type = FieldType.BUSINESS_HOURS,
                placeholder = "09:00-18:00",
            ),
            FieldDef(key = "avgPrice", label = "人均", type = FieldType.MONEY, required = true),
        )
        val summary = entity(FieldSchemaCodec.encode(schema), updatedAt = 1_700_000_000_123L)
            .toCategorySummary()

        assertEquals("food", summary.id)
        assertEquals("美食", summary.name)
        assertEquals("restaurant", summary.iconKey)
        assertEquals("#FF8800", summary.color)
        assertTrue(summary.builtIn)
        assertEquals(1_700_000_000_123L, summary.updatedAt)
        assertEquals(listOf("openHours", "avgPrice"), summary.fields.map { it.key })
        assertEquals(listOf("营业时间", "人均"), summary.fields.map { it.label })
        assertEquals(listOf("BUSINESS_HOURS", "MONEY"), summary.fields.map { it.type })
        assertEquals(listOf(false, true), summary.fields.map { it.required })
        assertEquals("09:00-18:00", summary.fields[0].placeholder)
        assertNull(summary.fields[1].placeholder)
        assertEquals(0, summary.placeCount)
    }

    @Test
    fun `映射带回并发版本供删除原样回传`() {
        val summary = entity("[]", updatedAt = 1_700_000_000_456L).toCategorySummary()

        assertEquals(1_700_000_000_456L, summary.updatedAt)
    }

    @Test
    fun `空模板与非法 JSON 都映射为空字段列表`() {
        assertTrue(entity("[]").toCategorySummary().fields.isEmpty())
        assertTrue(entity("not-json").toCategorySummary().fields.isEmpty())
    }

    @Test
    fun `自定义分类 builtIn 为 false`() {
        val custom = entity("[]").copy(id = "custom-uuid", isBuiltin = false)
        assertFalse(custom.toCategorySummary().builtIn)
    }

    @Test
    fun `getCategories 汇总带回每个分类的 placeCount`() = runBlocking {
        val summaries = loadCategorySummaries {
            listOf(
                CategoryCountRow(entity("[]"), placeCount = 7),
                CategoryCountRow(entity("[]").copy(id = "hotel"), placeCount = 0),
            )
        }

        assertEquals(listOf("food", "hotel"), summaries.map { it.id })
        assertEquals("点位数取自同一查询的结果列", listOf(7, 0), summaries.map { it.placeCount })
    }
}
