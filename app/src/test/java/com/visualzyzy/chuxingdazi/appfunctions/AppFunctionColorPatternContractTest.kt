package com.visualzyzy.chuxingdazi.appfunctions

import android.os.PatternMatcher
import androidx.appfunctions.AppFunctionData
import androidx.appfunctions.AppFunctionDataSpec
import androidx.appfunctions.metadata.AppFunctionComponentsMetadata
import androidx.appfunctions.metadata.AppFunctionObjectTypeMetadata
import androidx.appfunctions.metadata.AppFunctionStringTypeMetadata
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.w3c.dom.Element

/**
 * `CreateCategoryParams.color` 的 `#RRGGBB` pattern 契约：
 * - 验证所选 `PatternMatcher` type 对合法/非法色值的语义；
 * - 生成 XML 只在 `CreateCategoryParams.color` 写入该 pattern，结构计数不变；
 * - 按生成 XML 的 pattern/type 走 `AppFunctionDataSpec` 校验路径，合法放行、非法拒绝。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AppFunctionColorPatternContractTest {

    private val expectedPattern = "#[0-9A-Fa-f]{6}"
    private val expectedType = PatternMatcher.PATTERN_ADVANCED_GLOB

    private val validColors = listOf(
        "#000000",
        "#FFFFFF",
        "#a1B2c3",
        "#123456",
        "#abcdef",
        "#ABCDEF",
        "#0a0B9f",
    )

    private val invalidColors = listOf(
        "red",
        "#FFF",
        "#1234567",
        "#GGGGGG",
        "",
        " #123456",
        "123456",
        "#12345",
        "#123456 ",
        "#12345g",
        "xx#123456",
        "#123456xx",
        "#1234 56",
        "#",
        "##12345",
        "#123456\n",
        "#123456\t",
        "#-12345",
        "#12345.",
    )

    @Test
    fun `实测 ADVANCED_GLOB pattern 接受全部合法色值且拒绝全部非法色值`() {
        assertEquals("ADVANCED_GLOB 协议编码应为 3", 3, expectedType)
        val matcher = PatternMatcher(expectedPattern, expectedType)
        validColors.forEach { value ->
            assertTrue("合法色值应被接受：$value", matcher.match(value))
        }
        invalidColors.forEach { value ->
            assertFalse("非法色值应被拒绝：$value", matcher.match(value))
        }
    }

    @Test
    fun `生成 XML 只在 CreateCategoryParams color 上写入约定 pattern 且结构计数不变`() {
        val doc = generatedDocument()
        val types = parseTypes(doc)
        val allPatternProps = types.values.flatMap { type ->
            type.properties.values
                .filter { it.patterns.isNotEmpty() }
                .map { "${type.name}.${it.name}" to it.patterns }
        }

        assertEquals("patterns 只允许出现 1 个属性", 1, allPatternProps.size)
        val (propName, patterns) = allPatternProps.single()
        assertEquals("CreateCategoryParams.color", propName)
        val declared = patterns.single()
        assertEquals("unused", declared.id)
        assertEquals("生成 XML 的 pattern type 应为 ADVANCED_GLOB 协议值 3", 3, declared.type)
        assertEquals(expectedPattern, declared.value)

        val globalPatternNodes = doc.getElementsByTagName("patterns").length
        assertEquals("全 XML patterns 节点必须恰有 1 个（含 itemType 等嵌套位置）", 1, globalPatternNodes)
        assertEquals(
            "全 XML patterns 节点数必须与属性级 patterns 总数一致",
            globalPatternNodes,
            types.values.sumOf { type -> type.properties.values.sumOf { it.patterns.size } },
        )
        assertEquals("全 XML format 节点数必须为 0", 0, doc.getElementsByTagName("format").length)
        assertEquals("全 XML required 节点总数必须仍为 353", 353, doc.getElementsByTagName("required").length)
        assertEquals("全 XML enumValues 节点总数必须仍为 93", 93, doc.getElementsByTagName("enumValues").length)

        val color = types.getValue("CreateCategoryParams").properties.getValue("color")
        assertEquals("必填；#RRGGBB，不套默认色", color.description)
        assertEquals("true", color.isNullable)
        assertTrue("color 不应声明 enumValues", color.enumValues.isEmpty())
        assertEquals("color 不应声明 format", null, color.format)
        assertEquals(
            listOf("requestId", "name", "color"),
            types.getValue("CreateCategoryParams").required,
        )

        assertEquals("生成资产必须仍包含 36 个函数", 36, doc.getElementsByTagName("appfunction").length)
        assertEquals("生成资产必须仍包含 88 个数据类型", 88, types.size)
        assertEquals("生成资产属性总数必须仍为 412", 412, types.values.sumOf { it.properties.size })
        assertEquals(
            "全部类型 required 总数必须仍为 353",
            353,
            types.values.sumOf { it.required.size },
        )
        assertEquals(
            "带 enumValues 的属性数必须仍为 24",
            24,
            types.values.sumOf { type -> type.properties.values.count { it.enumValues.isNotEmpty() } },
        )
        assertEquals(
            "enumValues 节点总数必须仍为 93",
            93,
            types.values.sumOf { type -> type.properties.values.sumOf { it.enumValues.size } },
        )
        assertEquals(
            "format 声明数必须仍为 0",
            0,
            types.values.sumOf { type -> type.properties.values.count { it.format != null } },
        )
    }

    @Test
    fun `平台 AppFunctionDataSpec 校验路径按生成 XML 的 pattern 放行合法值并拒绝非法值`() {
        val color = parseTypes(generatedDocument())
            .getValue("CreateCategoryParams")
            .properties.getValue("color")
        val declared = color.patterns.single()

        val stringMetadata = AppFunctionStringTypeMetadata(
            isNullable = true,
            description = color.description,
            enumValues = null,
            patternMatchers = listOf(PatternMatcher(declared.value, declared.type)),
            format = null,
        )
        val objectMetadata = AppFunctionObjectTypeMetadata(
            properties = mapOf("color" to stringMetadata),
            required = listOf("color"),
            qualifiedName = CREATE_CATEGORY_QUALIFIED_NAME,
            isNullable = true,
            description = "新建分类参数。",
        )
        val spec = AppFunctionDataSpec.Companion.create(
            objectMetadata,
            AppFunctionComponentsMetadata(),
        )

        validColors.forEach { value ->
            val data = AppFunctionData.Builder(spec).setString("color", value).build()
            assertEquals(CREATE_CATEGORY_QUALIFIED_NAME, data.qualifiedName)
            assertEquals(value, data.getString("color"))
        }
        invalidColors.forEach { value ->
            assertThrows(
                "非法色值应被 AppFunctionDataSpec 拒绝：$value",
                IllegalArgumentException::class.java,
            ) {
                AppFunctionData.Builder(spec).setString("color", value)
            }
        }
    }

    // ---------------- 生成资产解析 ----------------

    private data class PatternXml(
        val id: String,
        val type: Int,
        val value: String,
    )

    private data class PropXml(
        val name: String,
        val description: String,
        val isNullable: String?,
        val type: String,
        val enumValues: List<String>,
        val patterns: List<PatternXml>,
        val format: String?,
    )

    private data class TypeXml(
        val name: String,
        val required: List<String>,
        val properties: LinkedHashMap<String, PropXml>,
    )

    private fun generatedDocument() = DocumentBuilderFactory.newInstance()
        .apply { isNamespaceAware = false }
        .newDocumentBuilder()
        .parse(GeneratedAppFunctionAsset.file())

    private fun parseTypes(doc: org.w3c.dom.Document): Map<String, TypeXml> {
        val typeNodes = doc.getElementsByTagName("dataTypes")
        val result = LinkedHashMap<String, TypeXml>()
        for (index in 0 until typeNodes.length) {
            val typeElement = typeNodes.item(index) as Element
            val typeName = typeElement.directChildren("name").single().textContent.substringAfterLast('.')
            val meta = typeElement.directChildren("dataTypeMetadata").single()
            val required = meta.directChildren("required").map { it.textContent }
            val properties = LinkedHashMap<String, PropXml>()
            meta.directChildren("properties").forEach { propElement ->
                val propName = propElement.directChildren("name").single().textContent
                val propMeta = propElement.directChildren("dataTypeMetadata").single()
                val patterns = propMeta.directChildren("patterns").map { patternElement ->
                    PatternXml(
                        id = patternElement.directChildren("id").firstOrNull()?.textContent ?: "",
                        type = patternElement.directChildren("type").single().textContent.trim().toInt(),
                        value = patternElement.directChildren("value").single().textContent,
                    )
                }
                val enumValues = propMeta.directChildren("enumValues").map { it.textContent }
                val format = propMeta.directChildren("format").firstOrNull()?.textContent
                properties[propName] = PropXml(
                    name = propName,
                    description = propMeta.directChildren("description").firstOrNull()?.textContent ?: "",
                    isNullable = propMeta.directChildren("isNullable").firstOrNull()?.textContent,
                    type = propMeta.directChildren("type").firstOrNull()?.textContent ?: "",
                    enumValues = enumValues,
                    patterns = patterns,
                    format = format,
                )
            }
            result[typeName] = TypeXml(typeName, required, properties)
        }
        return result
    }

    private fun Element.directChildren(tagName: String): List<Element> {
        val children = mutableListOf<Element>()
        val nodes = childNodes
        for (index in 0 until nodes.length) {
            val node = nodes.item(index)
            if (node is Element && node.tagName == tagName) {
                children += node
            }
        }
        return children
    }

    private companion object {
        const val CREATE_CATEGORY_QUALIFIED_NAME =
            "com.visualzyzy.chuxingdazi.data.appfunctions.model.CreateCategoryParams"
    }
}
