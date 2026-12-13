package com.visualzyzy.chuxingdazi.data.model

import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test

class FieldValuesCodecTest {
    @Test
    fun `原样输入保留旧值 已修改已清空和已移除字段各按当前模板编码`() {
        val schema = listOf(
            FieldDef("p_room", "房号", FieldType.NUMBER),
            FieldDef("amount", "金额", FieldType.NUMBER),
            FieldDef("hours", "营业时间", FieldType.BUSINESS_HOURS),
        )
        val previousValues = mapOf(
            "p_room" to JsonPrimitive("A102"),
            "amount" to JsonPrimitive("10"),
            "hours" to JsonPrimitive("周末营业"),
            "removed" to JsonPrimitive("旧字段值"),
        )
        val inputs = previousValues.mapValues { FieldValuesCodec.toTextInput(it.value) } +
            mapOf("amount" to "20", "hours" to "")

        val values = FieldValuesCodec.decode(
            FieldValuesCodec.fromTextInputs(schema, inputs, previousValues),
        )
        assertEquals(
            mapOf("p_room" to JsonPrimitive("A102"), "amount" to JsonPrimitive(20.0)),
            values,
        )
    }
}
