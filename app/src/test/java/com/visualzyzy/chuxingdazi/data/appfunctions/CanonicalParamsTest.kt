package com.visualzyzy.chuxingdazi.data.appfunctions

import com.visualzyzy.chuxingdazi.data.appfunctions.common.AppFunctionFailure
import com.visualzyzy.chuxingdazi.data.appfunctions.common.CanonicalParams
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** 规范化：键序稳定、数组保序、集合去重排序、名称截断与摘要稳定。 */
class CanonicalParamsTest {

    private val json = Json

    @Test
    fun `对象键顺序不影响摘要`() {
        val a = json.parseToJsonElement("""{"b":1,"a":2}""")
        val b = json.parseToJsonElement("""{"a":2,"b":1}""")
        assertEquals(CanonicalParams.canonicalJson(a), CanonicalParams.canonicalJson(b))
        assertEquals(CanonicalParams.digest(a), CanonicalParams.digest(b))
    }

    @Test
    fun `嵌套对象键也递归排序`() {
        val value = json.parseToJsonElement("""{"z":{"b":true,"a":null},"a":[{"y":1,"x":2}]}""")
        assertEquals(
            """{"a":[{"x":2,"y":1}],"z":{"a":null,"b":true}}""",
            CanonicalParams.canonicalJson(value),
        )
    }

    @Test
    fun `数组顺序有语义不得排序`() {
        val ordered = json.parseToJsonElement("""{"waypoints":[3,1,2]}""")
        assertEquals("""{"waypoints":[3,1,2]}""", CanonicalParams.canonicalJson(ordered))
        val reversed = json.parseToJsonElement("""{"waypoints":[2,1,3]}""")
        assertNotEquals(CanonicalParams.digest(ordered), CanonicalParams.digest(reversed))
    }

    @Test
    fun `空对象摘要锚点`() {
        assertEquals(
            "44136fa355b3678a1146ad16f7e8649e94fb4fc21fe77e8310c060f61caaff8a",
            CanonicalParams.digest(json.parseToJsonElement("{}")),
        )
    }

    @Test
    fun `字符串摘要锚点`() {
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            CanonicalParams.sha256Hex("abc"),
        )
    }

    @Test
    fun `digestOf 只覆盖给定生效参数`() {
        val d1 = CanonicalParams.digestOf("name" to json.parseToJsonElement("\"甲\""))
        val d2 = CanonicalParams.digestOf("name" to json.parseToJsonElement("\"乙\""))
        assertNotEquals(d1, d2)
        assertEquals(64, d1.length)
    }

    @Test
    fun `无序集合去重排序`() {
        assertEquals(listOf("a", "b", "c"), CanonicalParams.canonicalSet(listOf(" b", "a", "c", "a", "  ")))
        assertEquals(emptyList<String>(), CanonicalParams.canonicalSet(listOf(" ", "")))
    }

    @Test
    fun `有序列表保序且不擅自去重`() {
        assertEquals(listOf("b", "a", "b"), CanonicalParams.canonicalOrdered(listOf(" b", "a", "b ")))
    }

    @Test
    fun `名称 trim 与截断`() {
        val plain = CanonicalParams.normalizeName("  西湖  ")
        assertEquals("西湖", plain.value)
        assertFalse(plain.truncated)
        assertEquals(2f, plain.width, 0f)

        val cn = CanonicalParams.normalizeName("汉".repeat(41))
        assertTrue(cn.truncated)
        assertEquals(40, cn.value.length)
        assertEquals(40f, cn.width, 0f)

        val half = CanonicalParams.normalizeName("a".repeat(201))
        assertTrue(half.truncated)
        assertEquals(80, half.value.length)
        assertEquals(40f, half.width, 0f)

        val exact = CanonicalParams.normalizeName("a".repeat(80))
        assertFalse(exact.truncated)
        assertEquals(80, exact.value.length)
    }

    @Test
    fun `空名称拒绝`() {
        try {
            CanonicalParams.normalizeName("   ")
            fail("空白名称应被拒绝")
        } catch (e: AppFunctionFailure) {
            assertEquals(com.visualzyzy.chuxingdazi.data.appfunctions.common.AppFunctionErrorCode.INVALID_ARGUMENT, e.code)
        }
    }

    @Test
    fun `首个字素簇超宽时截断结果为空则拒绝`() {
        // "a" + 80 个组合记号构成单个字素簇，宽度 40.5，整簇放不下。
        try {
            CanonicalParams.normalizeName("a" + "\u0301".repeat(80))
            fail("截断后为空名称应被拒绝")
        } catch (e: AppFunctionFailure) {
            assertEquals(com.visualzyzy.chuxingdazi.data.appfunctions.common.AppFunctionErrorCode.INVALID_ARGUMENT, e.code)
        }
    }

    @Test
    fun `可空文本显式区分 null`() {
        assertEquals("null", CanonicalParams.nullableText(null).toString())
        assertEquals("\"x\"", CanonicalParams.nullableText("x").toString())
    }

    @Test
    fun `名称截断参与摘要`() {
        val long = CanonicalParams.normalizeName("汉".repeat(60)).value
        val short = CanonicalParams.normalizeName("汉".repeat(40)).value
        assertEquals(long, short)
        val d1 = CanonicalParams.digestOf("name" to json.parseToJsonElement("\"$long\""))
        val d2 = CanonicalParams.digestOf("name" to json.parseToJsonElement("\"$short\""))
        assertEquals(d1, d2)
    }

    @Test
    fun `emoji 名称截断不产生孤立代理项`() {
        // 39 个汉字 + 1 个 emoji：emoji 宽度为 2，总宽 41，超出 40 必须整体丢弃。
        val normalized = CanonicalParams.normalizeName("汉".repeat(39) + "😀")
        assertTrue(normalized.truncated)
        assertEquals("汉".repeat(39), normalized.value)
        assertTrue(
            normalized.value.none {
                Character.isHighSurrogate(it) || Character.isLowSurrogate(it)
            },
        )
        assertTrue(normalized.width <= com.visualzyzy.chuxingdazi.data.common.NameWidth.DEFAULT_MAX_WIDTH)

        // 38 个汉字 + emoji 正好 40，不截断且可正常编码。
        val exact = CanonicalParams.normalizeName("汉".repeat(38) + "😀")
        assertFalse(exact.truncated)
        assertEquals(40f, exact.width, 0f)
        assertEquals(
            "\"${"汉".repeat(38)}😀\"",
            Json.encodeToString(JsonPrimitive.serializer(), JsonPrimitive(exact.value)),
        )
    }

    @Test
    fun `字符串列表 JSON`() {
        val array = CanonicalParams.stringsJson(listOf("x", "y"))
        assertEquals(2, array.size)
        assertEquals("x", array[0].jsonPrimitive.content)
        assertEquals("y", array[1].jsonPrimitive.content)
    }

    @Test
    fun `孤立代理项转义后不与问号碰撞且摘要稳定`() {
        val loneHigh = CanonicalParams.digest(JsonPrimitive("\uD800"))
        val loneLow = CanonicalParams.digest(JsonPrimitive("\uDC00"))
        val question = CanonicalParams.digest(JsonPrimitive("?"))
        val literalEscape = CanonicalParams.digest(JsonPrimitive("\\uD800"))

        assertNotEquals("孤立高代理项不能与 ? 同摘要", question, loneHigh)
        assertNotEquals("孤立低代理项不能与 ? 同摘要", question, loneLow)
        assertNotEquals("高/低孤立代理项摘要应不同", loneHigh, loneLow)
        assertNotEquals("字面反斜杠文本与原代理项摘要应不同", literalEscape, loneHigh)
        assertEquals("同一孤立代理项摘要稳定", loneHigh, CanonicalParams.digest(JsonPrimitive("\uD800")))
        assertEquals(64, loneHigh.length)
    }

    @Test
    fun `合法 emoji 代理对规范化保持原字符`() {
        val emoji = JsonPrimitive("😀")
        assertEquals("\"😀\"", CanonicalParams.canonicalJson(emoji))
        assertEquals(CanonicalParams.digest(emoji), CanonicalParams.digest(JsonPrimitive("😀")))
        assertEquals(CanonicalParams.sha256Hex("\"😀\""), CanonicalParams.digest(emoji))
        assertNotEquals(CanonicalParams.digest(emoji), CanonicalParams.digest(JsonPrimitive("?")))
    }
}
