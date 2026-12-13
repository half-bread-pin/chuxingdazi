package com.visualzyzy.chuxingdazi.data.appfunctions.common

import com.visualzyzy.chuxingdazi.data.common.NameWidth
import java.security.MessageDigest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject

/**
 * AppFunctions 参数的规范化与摘要工具。
 *
 * 规范化顺序（契约 §2.4）：
 * 1. 先由领域服务完成 trim、默认值、名称截断、集合去重/排序，得到「实际生效的参数」；
 * 2. 再交给本工具生成键序稳定的 JSON 与 SHA-256。
 *
 * 注意：
 * - 对象键递归排序，数组保持原顺序（顺序有语义的列表如途经点、清单 id 顺序不得排序）；
 * - 需要去重排序的集合显式调用 [canonicalSet]；需要保序的列表调用 [canonicalOrdered]；
 * - 摘要只覆盖生效参数，不包含 requestId 以外的时间等易变值。
 */
object CanonicalParams {

    private val json = Json { encodeDefaults = true }

    /** 一个名称的规范化结果：最终值、是否被截断、最终宽度（单位 = 中文汉字）。 */
    data class NormalizedName(
        val value: String,
        val truncated: Boolean,
        val width: Float,
    )

    /**
     * 名称规范化：trim 后按 [maxWidth] 截断。超宽时返回截断值与 `truncated=true`，
     * 由上层把最终名称和 truncated 一并返回，不做静默截断。
     *
     * 空名称（trim 后为空）不是合法参数，直接拒绝。
     */
    fun normalizeName(
        raw: String,
        maxWidth: Float = NameWidth.DEFAULT_MAX_WIDTH,
        label: String = "名称",
    ): NormalizedName {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) {
            throw AppFunctionFailure.invalidArgument("$label trim 后不能为空，请提供非空名称")
        }
        val width = NameWidth.widthOf(trimmed)
        if (width <= maxWidth) {
            return NormalizedName(trimmed, truncated = false, width = width)
        }
        val clipped = NameWidth.truncateTo(trimmed, maxWidth).trimEnd()
        // 首个字素簇自身就超宽时 truncateTo 一簇都放不下，返回空串；空名称不能落库。
        if (clipped.isEmpty()) {
            throw AppFunctionFailure.invalidArgument("$label 过长且无法按长度截断，请缩短后重试")
        }
        return NormalizedName(
            value = clipped,
            truncated = true,
            width = NameWidth.widthOf(clipped),
        )
    }

    /** 无序集合：trim → 丢弃空串 → 去重 → 排序。用于「清单 id 集合」这类无顺序语义的输入。 */
    fun canonicalSet(values: Iterable<String>): List<String> =
        values.asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .sorted()
            .toList()

    /** 有序列表：只 trim，保留原顺序与重复项（重复是否合法由领域校验）。 */
    fun canonicalOrdered(values: Iterable<String>): List<String> =
        values.map { it.trim() }

    /** 生成键序稳定的规范化 JSON（对象键递归排序，数组保持顺序）。 */
    fun canonicalJson(element: JsonElement): String =
        escapeUnpairedSurrogates(
            json.encodeToString(JsonElement.serializer(), sortObjectKeys(element)),
        )

    /** 规范化 JSON 的 SHA-256（小写十六进制）。 */
    fun digest(element: JsonElement): String = sha256Hex(canonicalJson(element))

    /** 由参数键值构建对象并直接取摘要（调用方应只放已生效的参数）。 */
    fun digestOf(vararg members: Pair<String, JsonElement>): String =
        digest(buildJsonObject { members.forEach { (k, v) -> put(k, v) } })

    /** 字符串列表转 JSON 数组元素。 */
    fun stringsJson(values: Iterable<String>): JsonArray =
        buildJsonArray { values.forEach { add(JsonPrimitive(it)) } }

    /** 可空字符串：null 显式写成 JSON null，与「未提供」由调用方在建模时区分。 */
    fun nullableText(value: String?): JsonElement =
        if (value == null) JsonNull else JsonPrimitive(value)

    /** 十六进制 SHA-256。 */
    fun sha256Hex(text: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        return buildString(bytes.size * 2) {
            for (b in bytes) {
                val v = b.toInt() and 0xFF
                append(HEX[v ushr 4])
                append(HEX[v and 0x0F])
            }
        }
    }

    private fun sortObjectKeys(element: JsonElement): JsonElement = when (element) {
        is JsonObject -> {
            val sorted = LinkedHashMap<String, JsonElement>(element.size)
            element.keys.sorted().forEach { key -> sorted[key] = sortObjectKeys(element.getValue(key)) }
            JsonObject(sorted)
        }
        is JsonArray -> JsonArray(element.map { sortObjectKeys(it) })
        else -> element
    }

    /**
     * 把 JSON 文本中孤立 UTF-16 代理项转义为 `\uXXXX`，保持合法代理对与普通字符原样。
     * UTF-8 编码会把孤立代理项替换为 `?`，不转义会导致不同字符串得到相同摘要。
     */
    private fun escapeUnpairedSurrogates(text: String): String {
        val out = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                c.isHighSurrogate() && i + 1 < text.length && text[i + 1].isLowSurrogate() -> {
                    out.append(c).append(text[i + 1])
                    i += 2
                    continue
                }
                c.isHighSurrogate() || c.isLowSurrogate() -> {
                    out.append("\\u")
                    val hex = c.code.toString(16).padStart(4, '0')
                    out.append(hex)
                }
                else -> out.append(c)
            }
            i++
        }
        return out.toString()
    }

    private val HEX = "0123456789abcdef".toCharArray()
}
