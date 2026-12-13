package com.visualzyzy.chuxingdazi.appfunctions

import com.visualzyzy.chuxingdazi.data.model.FieldType
import com.visualzyzy.chuxingdazi.data.tencent.RouteStepKind
import com.visualzyzy.chuxingdazi.data.tencent.TravelMode
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

/**
 * AppFunctions schema 取值约束契约：
 * - 生成 XML 的 enumValues 只出现在约定的输入/输出属性上（use-site 必须生效）；
 * - 输出枚举的声明集合覆盖代码实际产出集合，避免响应序列化带 spec 校验时抛错；
 * - 输入枚举的声明集合被现有参数解析接受，且只含大写标准值；
 * - 字段类型属性的枚举取值由 enumValues 声明承载，描述不逐项列举枚举值。
 */
class AppFunctionSchemaConstraintContractTest {

    private data class PropSchema(
        val description: String,
        val enumValues: List<String>,
        val patternNodes: Int,
    )

    private data class TypeSchema(
        val name: String,
        val description: String,
        val required: List<String>,
        val properties: LinkedHashMap<String, PropSchema>,
    )

    private val expectedEnumProperties = setOf(
        // 输入枚举
        "CategoryFieldInput.type",
        "PlanRouteParams.mode",
        "GetPackingItemsParams.filter",
        "GetPlaceDetailsParams.scheduleScope",
        // 输出枚举：status
        "CancelScheduleSegmentResult.status",
        "DeleteCategoryResult.status",
        "DeleteListResult.status",
        "DeletePackingItemResult.status",
        "DeletePlaceResult.status",
        "DeleteTripResult.status",
        "PlaceListRelationResult.status",
        "PrepareNavigationResult.status",
        "RemovePlaceFromTripResult.status",
        "RescheduleSegmentResult.status",
        "SetPackingItemDoneResult.status",
        "UpdateCategoryResult.status",
        "UpdateListResult.status",
        "UpdatePlaceResult.status",
        "UpdateTripResult.status",
        // 输出枚举：kind / runningStatus / mode / type
        "RouteStepSummary.kind",
        "RouteStepSummary.runningStatus",
        "RoutePlanResult.mode",
        "CategoryFieldSummary.type",
        "PlaceFieldValue.type",
    )

    private val statusResultTypes = listOf(
        "CancelScheduleSegmentResult",
        "DeleteCategoryResult",
        "DeleteListResult",
        "DeletePackingItemResult",
        "DeletePlaceResult",
        "DeleteTripResult",
        "PlaceListRelationResult",
        "PrepareNavigationResult",
        "RemovePlaceFromTripResult",
        "RescheduleSegmentResult",
        "SetPackingItemDoneResult",
        "UpdateCategoryResult",
        "UpdateListResult",
        "UpdatePlaceResult",
        "UpdateTripResult",
    )

    @Test
    fun `生成 XML 的 enumValues 只覆盖约定属性且结构计数不变`() {
        val doc = generatedDocument()
        val types = parseTypes(doc)
        val enumProps = types.values
            .flatMap { type -> type.properties.filterValues { it.enumValues.isNotEmpty() }.keys.map { "${type.name}.$it" } }
            .toSet()

        val enumValueNodes = doc.getElementsByTagName("enumValues").length
        val parsedEnumValueCount = types.values.sumOf { type ->
            type.properties.values.sumOf { it.enumValues.size }
        }
        val patternProps = types.values.flatMap { type ->
            type.properties.filterValues { it.patternNodes > 0 }.keys.map { "${type.name}.$it" }
        }.toSet()
        val parsedPatternNodes = types.values.sumOf { type ->
            type.properties.values.sumOf { it.patternNodes }
        }
        val parsedRequiredNodes = types.values.sumOf { it.required.size }

        assertEquals("生成资产必须仍包含 36 个函数", 36, doc.getElementsByTagName("appfunction").length)
        assertEquals("生成资产必须仍包含 88 个数据类型", 88, types.size)
        assertEquals("生成资产属性总数必须仍为 412", 412, types.values.sumOf { it.properties.size })
        assertTrue("enumValues 必须真正写入生成资产", enumProps.isNotEmpty())
        assertEquals("enumValues 必须只出现在约定的 24 个属性上", expectedEnumProperties, enumProps)
        assertEquals(
            "全 XML enumValues 值节点总数（含 itemType 等嵌套位置）必须为 93",
            93,
            enumValueNodes,
        )
        assertEquals(
            "全 XML enumValues 值节点数必须等于属性级解析总数",
            enumValueNodes,
            parsedEnumValueCount,
        )
        types.values.flatMap { it.properties.values }.forEach { prop ->
            assertTrue("prop.enumValues 不应包含空值", prop.enumValues.none { it.isBlank() })
        }
        assertEquals(
            "全 XML patterns 节点总数必须在整份 XML 中恰为 1",
            1,
            doc.getElementsByTagName("patterns").length,
        )
        assertEquals(
            "全 XML patterns 节点数必须等于属性级解析总数（无嵌套/其他节点泄漏）",
            doc.getElementsByTagName("patterns").length,
            parsedPatternNodes,
        )
        assertEquals(
            "patterns 只能位于 CreateCategoryParams.color",
            setOf("CreateCategoryParams.color"),
            patternProps,
        )
        assertEquals("全 XML format 节点数必须为 0", 0, doc.getElementsByTagName("format").length)
        assertEquals(
            "全 XML required 节点总数必须仍为 353",
            353,
            doc.getElementsByTagName("required").length,
        )
        assertEquals(
            "全 XML required 节点数必须等于属性级解析总数",
            parsedRequiredNodes,
            doc.getElementsByTagName("required").length,
        )
    }

    @Test
    fun `输出 status 的声明集合覆盖源码实际产出集合`() {
        val types = parseTypes(generatedDocument())
        val actual = scanResultStatusProductions()

        statusResultTypes.forEach { typeName ->
            val declared = types[typeName]?.properties?.get("status")?.enumValues
                ?: error("$typeName.status 缺少 enumValues")
            val produced = actual[typeName]
                ?: error("未在源码中找到 $typeName 的 status 产出")
            assertTrue("$typeName 未发现 status 构造点", produced.isNotEmpty())
            assertTrue(
                "$typeName.status 声明 $declared 未覆盖代码实际产出 $produced",
                declared.containsAll(produced),
            )
            assertEquals(
                "$typeName.status 声明应等于代码实际产出",
                declared.toSet(),
                produced,
            )
        }
    }

    @Test
    fun `路线步骤 kind 与 runningStatus 的声明覆盖实际取值`() {
        val types = parseTypes(generatedDocument())

        val kindDeclared = types.getValue("RouteStepSummary").properties.getValue("kind").enumValues
        assertEquals(
            "RouteStepSummary.kind 应覆盖 RouteStepKind 全部枚举名",
            RouteStepKind.values().map { it.name }.toSet(),
            kindDeclared.toSet(),
        )
        assertEquals("RouteStepSummary.kind 声明数量应与 RouteStepKind 一致", 5, kindDeclared.size)

        val mapperSource = sourceFile(
            "app/src/main/java/com/visualzyzy/chuxingdazi/data/appfunctions/route/RouteSummaryMapper.kt",
        ).readText(Charsets.UTF_8)
        val runningStatusBody = functionBody(mapperSource, "runningStatusName")
        val mappedStatuses = Regex("\\b\\d+\\s*->\\s*\"([A-Z][A-Z0-9_]*)\"")
            .findAll(runningStatusBody)
            .map { it.groupValues[1] }
            .toSet()
        assertEquals(
            "runningStatusName 映射应恰为约定的 4 个非空状态",
            setOf("NORMAL", "MAY_MISS_LAST", "NOT_STARTED", "STOPPED"),
            mappedStatuses,
        )
        assertTrue(
            "runningStatusName 其余分支应返回 null",
            Regex("else\\s*->\\s*null").containsMatchIn(runningStatusBody),
        )
        val runningDeclared = types.getValue("RouteStepSummary")
            .properties.getValue("runningStatus").enumValues.toSet()
        assertEquals(
            "RouteStepSummary.runningStatus 声明集合必须等于实际映射集合",
            mappedStatuses,
            runningDeclared,
        )

        val modeDeclared = types.getValue("RoutePlanResult").properties.getValue("mode").enumValues
        assertEquals(
            "RoutePlanResult.mode 应覆盖 TravelMode 全部枚举名",
            TravelMode.values().map { it.name }.toSet(),
            modeDeclared.toSet(),
        )
    }

    @Test
    fun `字段类型输出枚举声明覆盖 FieldType 全部取值且描述不逐项列举`() {
        val types = parseTypes(generatedDocument())
        val fieldTypeNames = FieldType.values().map { it.name }.toSet()
        assertEquals(9, fieldTypeNames.size)

        listOf("CategoryFieldSummary", "PlaceFieldValue").forEach { typeName ->
            val prop = types.getValue(typeName).properties.getValue("type")
            assertEquals("$typeName.type 声明应等于 FieldType 全部取值", fieldTypeNames, prop.enumValues.toSet())
            assertEquals("$typeName.type 枚举声明数量应为 9", 9, prop.enumValues.size)
            assertTrue("$typeName.type 描述不应为空", prop.description.isNotBlank())
            assertFalse(
                "$typeName.type 描述不应再停留在概括说法：${prop.description}",
                prop.description.contains("9 种枚举之一"),
            )
            fieldTypeNames.forEach { value ->
                assertFalse(
                    "$typeName.type 描述不应逐项列举枚举值 $value：${prop.description}",
                    prop.description.contains(value),
                )
            }
        }
    }

    @Test
    fun `输入枚举声明被代码接受且仅包含大写标准值`() {
        val types = parseTypes(generatedDocument())
        val inputFields = listOf(
            "CategoryFieldInput" to "type",
            "PlanRouteParams" to "mode",
            "GetPackingItemsParams" to "filter",
            "GetPlaceDetailsParams" to "scheduleScope",
        )
        val declaredByField = inputFields.associateWith { (typeName, propName) ->
            types.getValue(typeName).properties.getValue(propName).enumValues
        }

        declaredByField.forEach { (field, values) ->
            assertTrue("$field 缺少 enumValues", values.isNotEmpty())
            assertTrue(
                "$field 声明值必须全部为大写标准值：$values",
                values.all { Regex("^[A-Z][A-Z0-9_]*$").matches(it) },
            )
        }

        val categoryDeclared = declaredByField.getValue("CategoryFieldInput" to "type")
        assertEquals(
            "CategoryFieldInput.type 应声明 FieldType 全部取值",
            FieldType.values().map { it.name }.toSet(),
            categoryDeclared.toSet(),
        )
        val categorySource = sourceFile(
            "app/src/main/java/com/visualzyzy/chuxingdazi/data/appfunctions/domain/CategoryAppOperations.kt",
        ).readText(Charsets.UTF_8)
        val categoryResolveBody = functionBody(categorySource, "resolveFields")
        val compactCategoryBody = categoryResolveBody.replace(Regex("\\s+"), "")
        assertTrue(
            "CategoryAppOperations.resolveFields 应按 FieldType 名称精确匹配输入类型",
            compactCategoryBody.contains("FieldType.values().firstOrNull{it.name==typeName}"),
        )

        val routeDeclared = declaredByField.getValue("PlanRouteParams" to "mode")
        val routeSource = sourceFile(
            "app/src/main/java/com/visualzyzy/chuxingdazi/data/appfunctions/route/RouteAppOperations.kt",
        ).readText(Charsets.UTF_8)
        val resolveModeBody = functionBody(routeSource, "resolveMode")
        val routeMappings = Regex("\"([A-Z][A-Z0-9_]*)\"\\s*->\\s*TravelMode\\.([A-Z][A-Z0-9_]*)")
            .findAll(resolveModeBody)
            .map { it.groupValues[1] to it.groupValues[2] }
            .toList()
        assertTrue("未从 resolveMode 提取到模式映射", routeMappings.isNotEmpty())
        routeMappings.forEach { (literal, enumName) ->
            assertEquals("resolveMode 分支 $literal 应映射到同名 TravelMode", literal, enumName)
        }
        val routeAcceptedUppercase = routeMappings.map { it.first }.toSet()
        assertEquals(
            "PlanRouteParams.mode 的声明应等于 resolveMode 接受的大写值",
            routeAcceptedUppercase,
            routeDeclared.toSet(),
        )
        assertEquals(
            "PlanRouteParams.mode 的声明应等于 TravelMode 全部枚举名",
            TravelMode.values().map { it.name }.toSet(),
            routeDeclared.toSet(),
        )
        assertEquals(4, routeDeclared.size)

        val filterDeclared = declaredByField.getValue("GetPackingItemsParams" to "filter")
        val tripSource = sourceFile(
            "app/src/main/java/com/visualzyzy/chuxingdazi/data/appfunctions/domain/TripAppOperations.kt",
        ).readText(Charsets.UTF_8)
        val parseFilterBody = functionBody(tripSource, "parsePackingFilter")
        val filterMappings = Regex("\"([A-Z][A-Z0-9_]*)\"\\s*->\\s*PackingFilter\\.([A-Z][A-Z0-9_]*)")
            .findAll(parseFilterBody)
            .map { it.groupValues[1] to it.groupValues[2] }
            .toList()
        assertTrue("未从 parsePackingFilter 提取到筛选映射", filterMappings.isNotEmpty())
        filterMappings.forEach { (literal, enumName) ->
            assertEquals("parsePackingFilter 分支 $literal 应映射到同名 PackingFilter", literal, enumName)
        }
        val filterAccepted = filterMappings.map { it.first }.toSet()
        assertEquals(
            "GetPackingItemsParams.filter 的声明应等于 parsePackingFilter 接受的大写值",
            filterAccepted,
            filterDeclared.toSet(),
        )
        assertEquals(setOf("ALL", "PENDING", "DONE"), filterDeclared.toSet())

        val scopeDeclared = declaredByField.getValue("GetPlaceDetailsParams" to "scheduleScope")
        val placeSource = sourceFile(
            "app/src/main/java/com/visualzyzy/chuxingdazi/data/appfunctions/domain/PlaceAppOperations.kt",
        ).readText(Charsets.UTF_8)
        val placeDetailsBody = functionBody(placeSource, "getPlaceDetails")
        val scheduleConstants = Regex("const\\s+val\\s+(SCHEDULE_[A-Z0-9_]+)\\s*=\\s*\"([^\"]+)\"")
            .findAll(placeSource)
            .associate { it.groupValues[1] to it.groupValues[2] }
        val referencedScheduleConstants = Regex("\\bSCHEDULE_[A-Z0-9_]+\\b")
            .findAll(placeDetailsBody)
            .map { it.value }
            .toSet()
        assertTrue("getPlaceDetails 应引用 SCHEDULE_ 常量校验 scheduleScope", referencedScheduleConstants.isNotEmpty())
        val scopeAccepted = referencedScheduleConstants.map { constant ->
            scheduleConstants[constant]
                ?: error("getPlaceDetails 引用了未找到定义的常量 $constant")
        }.toSet()
        assertEquals(
            "GetPlaceDetailsParams.scheduleScope 的声明应等于 getPlaceDetails 接受的值",
            scopeAccepted,
            scopeDeclared.toSet(),
        )
        assertEquals(setOf("UPCOMING", "ALL"), scopeDeclared.toSet())
    }

    @Test
    fun `PlaceRef 等无枚举字段不写 enumValues`() {
        val types = parseTypes(generatedDocument())
        val placeRef = types.getValue("PlaceRef")
        assertEquals(setOf("placeId", "lat", "lng"), placeRef.properties.keys)
        assertTrue("PlaceRef 不应声明必填字段（placeId 与 lat/lng 二选一）", placeRef.required.isEmpty())
        assertEquals(
            "PlaceRef 描述应保持二选一契约",
            "路线端点；placeId 与 lat/lng 二选一，同给报 1001。",
            placeRef.description,
        )
        placeRef.properties.values.forEach { prop ->
            assertTrue("PlaceRef 属性不应声明 enumValues", prop.enumValues.isEmpty())
        }
    }

    // ---------------- 生成资产解析 ----------------

    private fun generatedDocument() = DocumentBuilderFactory.newInstance()
        .apply { isNamespaceAware = false }
        .newDocumentBuilder()
        .parse(GeneratedAppFunctionAsset.file())

    private fun parseTypes(doc: org.w3c.dom.Document): Map<String, TypeSchema> {
        val typeNodes = doc.getElementsByTagName("dataTypes")
        val result = LinkedHashMap<String, TypeSchema>()
        for (index in 0 until typeNodes.length) {
            val typeElement = typeNodes.item(index) as Element
            val typeName = typeElement.directChildren("name").single().textContent.substringAfterLast('.')
            val meta = typeElement.directChildren("dataTypeMetadata").single()
            val description = meta.directChildren("description").firstOrNull()?.textContent ?: ""
            val required = meta.directChildren("required").map { it.textContent }
            val properties = LinkedHashMap<String, PropSchema>()
            meta.directChildren("properties").forEach { propElement ->
                val propName = propElement.directChildren("name").single().textContent
                val propMeta = propElement.directChildren("dataTypeMetadata").single()
                val propDescription = propMeta.directChildren("description").firstOrNull()?.textContent ?: ""
                val enumValues = propMeta.directChildren("enumValues").map { it.textContent }
                val patternNodes = propMeta.directChildren("patterns").size
                properties[propName] = PropSchema(propDescription, enumValues, patternNodes)
            }
            result[typeName] = TypeSchema(typeName, description, required, properties)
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

    // ---------------- 源码实际产出扫描 ----------------

    private fun sourceFile(relativePath: String): File {
        val candidates = listOf(
            File(relativePath),
            File("../$relativePath"),
            File(System.getProperty("user.dir"), relativePath),
            File(System.getProperty("user.dir"), "../$relativePath"),
        )
        return candidates.firstOrNull { it.isFile }
            ?: error("找不到源码文件 $relativePath，候选：${candidates.joinToString { it.absolutePath }}")
    }

    private fun sourceDir(relativePath: String): File {
        val candidates = listOf(
            File(relativePath),
            File("../$relativePath"),
            File(System.getProperty("user.dir"), relativePath),
            File(System.getProperty("user.dir"), "../$relativePath"),
        )
        return candidates.firstOrNull { it.isDirectory }
            ?: error("找不到源码目录 $relativePath，候选：${candidates.joinToString { it.absolutePath }}")
    }

    /**
     * 结果类只在 `domain`/`route` 下以 `类型名(...)` 构造；扫描 `STATUS_*` 常量与
     * `status = "..."` 字面量，构造点缺值会直接失败，避免静默漏收。
     */
    private fun scanResultStatusProductions(): Map<String, Set<String>> {
        val root = "app/src/main/java/com/visualzyzy/chuxingdazi/data/appfunctions"
        val files = listOf(
            sourceDir("$root/domain"),
            sourceDir("$root/route"),
        ).flatMap { dir ->
            dir.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        }
        val constRegex = Regex("const\\s+val\\s+(STATUS_[A-Z0-9_]+)\\s*=\\s*\"([^\"]+)\"")
        val statusLiteralRegex = Regex("status\\s*=\\s*\"([^\"]+)\"")
        val statusTokenRegex = Regex("STATUS_[A-Z0-9_]+")
        val actual = statusResultTypes.associateWith { mutableSetOf<String>() }

        files.forEach { file ->
            val text = file.readText(Charsets.UTF_8)
            val constants = constRegex.findAll(text).associate { it.groupValues[1] to it.groupValues[2] }
            statusResultTypes.forEach { typeName ->
                constructorSpans(text, typeName).forEach { span ->
                    val tokens = statusTokenRegex.findAll(span).map { it.value }.toSet()
                    val literals = statusLiteralRegex.findAll(span).map { it.groupValues[1] }.toSet()
                    val resolved = tokens.map { token ->
                        constants[token]
                            ?: error("${file.name} 中 $typeName 引用了未找到定义的常量 $token")
                    }.toSet()
                    val values = resolved + literals
                    if (values.isEmpty()) {
                        error("${file.name} 中 $typeName 构造点未提取到 status 取值")
                    }
                    actual.getValue(typeName) += values
                }
            }
        }
        return actual.mapValues { it.value.toSet() }
    }

    /**
     * 扫描范围锚定源码中 `fun <name>(` 到配对花括号的完整函数体（先移除注释），
     * 对空白/换行排版不敏感；若函数被重命名或重构导致无法定位，测试会明确报错。
     */
    private fun functionBody(source: String, functionName: String): String {
        val cleanSource = stripKotlinComments(source)
        val declaration = Regex("\\bfun\\s+${Regex.escape(functionName)}\\s*\\(")
            .find(cleanSource)
            ?: error("未找到函数 $functionName")
        val paramClose = matchingDelimiter(cleanSource, declaration.range.last, '(', ')')
        val braceOpen = nextCodeChar(cleanSource, paramClose + 1) { it == '{' || it == '=' }
            ?: error("函数 $functionName 缺少函数体")
        val bodyBrace = if (cleanSource[braceOpen] == '{') {
            braceOpen
        } else {
            nextCodeChar(cleanSource, braceOpen + 1) { it == '{' }
                ?: error("函数 $functionName 的表达式体缺少花括号")
        }
        val bodyEnd = matchingDelimiter(cleanSource, bodyBrace, '{', '}')
        return cleanSource.substring(bodyBrace + 1, bodyEnd)
    }

    private fun nextCodeChar(source: String, from: Int, predicate: (Char) -> Boolean): Int? {
        var index = from
        while (index < source.length) {
            when {
                source.startsWith("//", index) -> {
                    val newline = source.indexOf('\n', index)
                    index = if (newline < 0) source.length else newline + 1
                }
                source.startsWith("/*", index) -> {
                    val end = source.indexOf("*/", index + 2)
                    index = if (end < 0) source.length else end + 2
                }
                source.startsWith("\"\"\"", index) -> {
                    val end = source.indexOf("\"\"\"", index + 3)
                    index = if (end < 0) source.length else end + 3
                }
                source[index] == '"' -> index = skipQuoted(source, index, '"')
                source[index] == '\'' -> index = skipQuoted(source, index, '\'')
                else -> {
                    if (predicate(source[index])) return index
                    index++
                }
            }
        }
        return null
    }

    private fun stripKotlinComments(source: String): String {
        val out = StringBuilder(source.length)
        var index = 0
        while (index < source.length) {
            when {
                source.startsWith("//", index) -> {
                    val newline = source.indexOf('\n', index)
                    if (newline < 0) break
                    out.append('\n')
                    index = newline + 1
                }
                source.startsWith("/*", index) -> {
                    val end = source.indexOf("*/", index + 2)
                    out.append(' ')
                    index = if (end < 0) source.length else end + 2
                }
                source.startsWith("\"\"\"", index) -> {
                    val end = source.indexOf("\"\"\"", index + 3)
                    val next = if (end < 0) source.length else end + 3
                    out.append(source, index, next)
                    index = next
                }
                source[index] == '"' -> {
                    val next = skipQuoted(source, index, '"')
                    out.append(source, index, next)
                    index = next
                }
                source[index] == '\'' -> {
                    val next = skipQuoted(source, index, '\'')
                    out.append(source, index, next)
                    index = next
                }
                else -> {
                    out.append(source[index])
                    index++
                }
            }
        }
        return out.toString()
    }

    private fun constructorSpans(source: String, typeName: String): List<String> {
        val regex = Regex("\\b${Regex.escape(typeName)}\\s*\\(")
        val spans = mutableListOf<String>()
        var from = 0
        while (true) {
            val match = regex.find(source, from) ?: break
            val open = match.range.last
            val before = source.substring(0, match.range.first).trimEnd()
            if (before.endsWith("class")) {
                from = open + 1
                continue
            }
            val close = matchingDelimiter(source, open, '(', ')')
            spans += source.substring(open + 1, close)
            from = close + 1
        }
        return spans
    }

    private fun matchingDelimiter(source: String, openIndex: Int, openChar: Char, closeChar: Char): Int {
        var depth = 0
        var index = openIndex
        while (index < source.length) {
            when {
                source.startsWith("//", index) -> {
                    val newline = source.indexOf('\n', index)
                    index = if (newline < 0) source.length else newline + 1
                }
                source.startsWith("/*", index) -> {
                    val end = source.indexOf("*/", index + 2)
                    index = if (end < 0) source.length else end + 2
                }
                source.startsWith("\"\"\"", index) -> {
                    val end = source.indexOf("\"\"\"", index + 3)
                    index = if (end < 0) source.length else end + 3
                }
                source[index] == '"' -> index = skipQuoted(source, index, '"')
                source[index] == '\'' -> index = skipQuoted(source, index, '\'')
                source[index] == openChar -> {
                    depth++
                    index++
                }
                source[index] == closeChar -> {
                    depth--
                    if (depth == 0) return index
                    index++
                }
                else -> index++
            }
        }
        error("括号/花括号不配对：$openIndex")
    }

    private fun skipQuoted(source: String, quoteStart: Int, quote: Char): Int {
        var index = quoteStart + 1
        while (index < source.length) {
            val char = source[index]
            if (char == '\\') {
                index += 2
                continue
            }
            if (char == quote) return index + 1
            index++
        }
        return source.length
    }
}
