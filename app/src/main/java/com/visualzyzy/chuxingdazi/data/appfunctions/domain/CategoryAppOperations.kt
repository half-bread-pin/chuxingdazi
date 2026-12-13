package com.visualzyzy.chuxingdazi.data.appfunctions.domain

import com.visualzyzy.chuxingdazi.data.appfunctions.common.AppFunctionFailure
import com.visualzyzy.chuxingdazi.data.appfunctions.common.AppFunctionWriteGate
import com.visualzyzy.chuxingdazi.data.appfunctions.common.CanonicalParams
import com.visualzyzy.chuxingdazi.data.appfunctions.common.ConfirmationBinding
import com.visualzyzy.chuxingdazi.data.appfunctions.common.ConfirmationResult
import com.visualzyzy.chuxingdazi.data.appfunctions.common.ConfirmationStore
import com.visualzyzy.chuxingdazi.data.appfunctions.common.RequestLedger
import com.visualzyzy.chuxingdazi.data.appfunctions.model.CategoryFieldInput
import com.visualzyzy.chuxingdazi.data.appfunctions.model.CategorySummary
import com.visualzyzy.chuxingdazi.data.appfunctions.model.CreateCategoryParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.CreateCategoryResult
import com.visualzyzy.chuxingdazi.data.appfunctions.model.UpdateCategoryParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.UpdateCategoryResult
import com.visualzyzy.chuxingdazi.data.common.NameWidth
import com.visualzyzy.chuxingdazi.data.db.entity.CategoryEntity
import com.visualzyzy.chuxingdazi.data.model.FieldDef
import com.visualzyzy.chuxingdazi.data.model.FieldSchemaCodec
import com.visualzyzy.chuxingdazi.data.model.FieldType
import com.visualzyzy.chuxingdazi.data.model.IconCatalog
import com.visualzyzy.chuxingdazi.data.repo.CategoryRepository
import com.visualzyzy.chuxingdazi.data.repo.CategoryTemplateException
import com.visualzyzy.chuxingdazi.data.repo.NameConflictException
import com.visualzyzy.chuxingdazi.data.repo.VersionConflictException
import com.visualzyzy.chuxingdazi.data.repo.validateCategorySchema
import java.security.MessageDigest
import javax.inject.Inject
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject

/**
 * 分类域的应用服务：新建分类与修改分类。
 *
 * 约定与其它域一致：
 * - 不引用 `androidx.appfunctions` 类型，只抛内部 [AppFunctionFailure]；
 * - 名称统一走 [CanonicalParams.normalizeName]（trim + 40 汉字宽截断 + 回传 truncated）；
 * - 创建型（`createCategory`）由 [RequestLedger.execute] 内部持写闸门，**不在外层再包**
 *   [AppFunctionWriteGate]（该锁不可重入）；
 * - 修改（`updateCategory`）由本服务显式进入 [AppFunctionWriteGate]；带 `fields` 时走
 *   `ConfirmationStore` 两阶段：预览只算影响、不写库，token 绑定包含分类版本、模板哈希、
 *   受影响点位数、待清理字段值数与字段值快照摘要；确认时在同一临界区内
 *   `consume → 重查版本/模板哈希/影响 → 版本化写入（事务内复核快照）`。
 */
class CategoryAppOperations @Inject constructor(
    private val categoryRepository: CategoryRepository,
    private val ledger: RequestLedger,
    private val confirmationStore: ConfirmationStore,
) {

    /**
     * 新建一个自定义分类。
     *
     * 同一 `requestId` + 同参数重放首次结果，不重复插入；同 `requestId` + 不同参数拒绝。
     * 新建不影响任何已有点位，因此**不需要确认 token**。
     */
    suspend fun createCategory(params: CreateCategoryParams): CreateCategoryResult {
        val requestId = params.requestId?.trim().orEmpty()
        if (requestId.isEmpty()) {
            throw AppFunctionFailure.invalidArgument("requestId 不能为空；同一次创建的重试复用同一 requestId，新建另一个对象才换新值")
        }
        val normalizedName = CanonicalParams.normalizeName(params.name.orEmpty(), label = "分类名称")
        val color = requireColor(params.color, "color")
        val iconKey = resolveCreateIcon(params.iconKey)
        val inputs = params.fields.orEmpty()
        val schema = resolveFields(inputs, oldSchema = emptyList(), seed = EMPTY_TEMPLATE_SEED)
        fun digestFor(fields: List<FieldDef>) = CanonicalParams.digestOf(
            "name" to JsonPrimitive(normalizedName.value),
            "color" to JsonPrimitive(color),
            "iconKey" to JsonPrimitive(iconKey),
            "fields" to fieldsJson(fields),
        )
        val legacyDigest = if (inputs.any { it.key.isNullOrBlank() }) {
            try {
                val legacySchema = resolveFields(
                    inputs, oldSchema = emptyList(), seed = EMPTY_TEMPLATE_SEED, reservedKeys = emptySet(),
                ) { seed ->
                    "p_" + FieldSchemaCodec.stableTemplateFieldKey(seed).removePrefix("c_")
                }
                digestFor(legacySchema)
            } catch (_: AppFunctionFailure) {
                null
            }
        } else {
            null
        }

        val outcome = ledger.execute(
            functionName = FUNCTION_CREATE_CATEGORY,
            requestId = requestId,
            paramsDigest = digestFor(schema),
            serializer = CreateCategoryResult.serializer(),
            legacyParamsDigest = legacyDigest,
        ) {
            val entity = try {
                categoryRepository.create(normalizedName.value, iconKey, color, schema)
            } catch (conflict: NameConflictException) {
                throw AppFunctionFailure.elementAlreadyExists(conflict.message ?: "已有同名分类")
            } catch (invalid: CategoryTemplateException) {
                throw AppFunctionFailure.invalidArgument(invalid.message.orEmpty())
            }
            CreateCategoryResult(
                category = entity.toCategorySummary(placeCount = 0),
                nameTruncated = normalizedName.truncated,
            )
        }
        return outcome.value
    }

    /**
     * 修改分类：只改名称/图标/颜色直接执行；带 `fields` 时整体替换模板并两阶段确认。
     */
    suspend fun updateCategory(params: UpdateCategoryParams): UpdateCategoryResult {
        val categoryId = requireId(params.categoryId)
        val expected = requireExpected(params.expectedUpdatedAt)
        val normalizedName = params.name?.let { CanonicalParams.normalizeName(it, label = "分类名称") }
        val color = params.color?.let { requireColor(it, "color") }
        val iconKey = params.iconKey?.let { requireIcon(it) }
        val fieldsProvided = params.fields != null
        val token = params.confirmationToken?.trim()?.takeIf { it.isNotEmpty() }
        val nameTruncated = normalizedName?.truncated ?: false

        return AppFunctionWriteGate.withWriteAccess {
            val current = categoryRepository.getById(categoryId)
                ?: throw AppFunctionFailure.elementNotFound("分类不存在；请先调用 getCategories 确认 categoryId 是否最新（可能已被删除）")
            if (current.updatedAt != expected) {
                return@withWriteAccess conflict(categoryId, current)
            }

            if (!fieldsProvided) {
                return@withWriteAccess updateDisplayOnly(
                    current = current,
                    expected = expected,
                    name = normalizedName?.value,
                    iconKey = iconKey,
                    color = color,
                    nameTruncated = nameTruncated,
                )
            }

            val oldSchema = FieldSchemaCodec.decode(current.fieldSchema)
            val newSchema = resolveFields(
                inputs = params.fields.orEmpty(),
                oldSchema = oldSchema,
                seed = FieldSchemaCodec.encode(oldSchema),
            )
            val oldHash = templateHash(oldSchema)
            val newHash = templateHash(newSchema)
            val oldKeys = oldSchema.map { it.key }
            val newKeys = newSchema.map { it.key }.toSet()
            val removedKeys = oldKeys.filter { it !in newKeys }
            val impact = try {
                validateCategorySchema(oldSchema, newSchema)
                categoryRepository.fieldValuesImpactSnapshot(
                    categoryId = categoryId,
                    removedKeys = removedKeys.toSet(),
                    introducedKeys = newKeys - oldKeys.toSet(),
                )
            } catch (invalid: CategoryTemplateException) {
                throw AppFunctionFailure.invalidArgument(invalid.message.orEmpty())
            }
            val affectedPlaceCount = impact.placeCount
            val droppedValueCount = impact.droppedValueCount

            val digest = CanonicalParams.digestOf(
                "name" to CanonicalParams.nullableText(normalizedName?.value),
                "iconKey" to CanonicalParams.nullableText(iconKey),
                "color" to CanonicalParams.nullableText(color),
                "fields" to fieldsJson(newSchema),
            )
            val binding = ConfirmationBinding(
                functionName = FUNCTION_UPDATE_CATEGORY,
                targetId = categoryId,
                paramsDigest = digest,
                versions = linkedMapOf(
                    VERSION_CATEGORY to current.updatedAt,
                    VERSION_OLD_SCHEMA to oldHash,
                    VERSION_NEW_SCHEMA to newHash,
                    VERSION_AFFECTED_PLACES to affectedPlaceCount.toLong(),
                    VERSION_DROPPED_VALUES to droppedValueCount.toLong(),
                    VERSION_FIELD_VALUES_SNAPSHOT to impact.digest,
                ),
            )

            if (token == null) {
                return@withWriteAccess UpdateCategoryResult(
                    status = STATUS_REQUIRES_CONFIRMATION,
                    category = current.copy(fieldSchema = FieldSchemaCodec.encode(newSchema))
                        .toCategorySummary(categoryRepository.categoryPlaceCount(categoryId)),
                    nameTruncated = nameTruncated,
                    affectedPlaceCount = affectedPlaceCount,
                    removedFieldKeys = removedKeys,
                    droppedValueCount = droppedValueCount,
                    confirmationToken = confirmationStore.issue(binding),
                )
            }
            // consume 之外再显式比对一次，便于把「影响变了」与「token 本身失效」分开表达；
            // 两者都要求重新预览，返回形态相同。
            if (confirmationStore.consume(token, binding) != ConfirmationResult.CONSUMED) {
                val latest = categoryRepository.getById(categoryId)
                    ?: throw AppFunctionFailure.elementNotFound("分类不存在；请先调用 getCategories 确认 categoryId 是否最新（可能已被删除）")
                return@withWriteAccess conflict(categoryId, latest)
            }

            try {
                categoryRepository.updateCategoryVersioned(
                    categoryId = categoryId,
                    expectedUpdatedAt = expected,
                    name = normalizedName?.value,
                    iconKey = iconKey,
                    color = color,
                    schema = newSchema,
                    expectedImpact = impact,
                )
            } catch (conflict: VersionConflictException) {
                val latest = categoryRepository.getById(categoryId)
                    ?: throw AppFunctionFailure.elementNotFound("分类不存在；请先调用 getCategories 确认 categoryId 是否最新（可能已被删除）")
                return@withWriteAccess conflict(categoryId, latest)
            } catch (nameConflict: NameConflictException) {
                throw AppFunctionFailure.elementAlreadyExists(nameConflict.message ?: "已有同名分类")
            } catch (invalid: CategoryTemplateException) {
                throw AppFunctionFailure.invalidArgument(invalid.message.orEmpty())
            } catch (illegal: IllegalArgumentException) {
                throw AppFunctionFailure.elementNotFound("分类不存在或已被删除；请先调用 getCategories 确认 categoryId 是否最新")
            }

            val updated = categoryRepository.getById(categoryId)
                ?: throw AppFunctionFailure.elementNotFound("分类不存在或已被删除；请先调用 getCategories 确认 categoryId 是否最新")
            UpdateCategoryResult(
                status = STATUS_APPLIED,
                category = updated.toCategorySummary(categoryRepository.categoryPlaceCount(categoryId)),
                nameTruncated = nameTruncated,
                affectedPlaceCount = affectedPlaceCount,
                removedFieldKeys = removedKeys,
                droppedValueCount = droppedValueCount,
                confirmationToken = null,
            )
        }
    }

    // ---------------- 显示属性 ----------------

    /** 只改名称/图标/颜色：不需要确认；与当前值完全相同则不写库、不推进版本。 */
    private suspend fun updateDisplayOnly(
        current: CategoryEntity,
        expected: Long,
        name: String?,
        iconKey: String?,
        color: String?,
        nameTruncated: Boolean,
    ): UpdateCategoryResult {
        val targetName = name ?: current.name
        val targetIcon = iconKey ?: current.iconKey
        val targetColor = color ?: current.color
        val placeCount = categoryRepository.categoryPlaceCount(current.id)
        if (targetName == current.name && targetIcon == current.iconKey && targetColor == current.color) {
            return UpdateCategoryResult(
                status = STATUS_APPLIED,
                category = current.toCategorySummary(placeCount),
                nameTruncated = nameTruncated,
                affectedPlaceCount = 0,
                removedFieldKeys = emptyList(),
                droppedValueCount = 0,
                confirmationToken = null,
            )
        }
        try {
            categoryRepository.updateCategoryVersioned(
                categoryId = current.id,
                expectedUpdatedAt = expected,
                name = name,
                iconKey = iconKey,
                color = color,
                schema = null,
            )
        } catch (conflict: VersionConflictException) {
            val latest = categoryRepository.getById(current.id)
                ?: throw AppFunctionFailure.elementNotFound("分类不存在；请先调用 getCategories 确认 categoryId 是否最新（可能已被删除）")
            return conflict(current.id, latest)
        } catch (nameConflict: NameConflictException) {
            throw AppFunctionFailure.elementAlreadyExists(nameConflict.message ?: "已有同名分类")
        } catch (illegal: IllegalArgumentException) {
            throw AppFunctionFailure.elementNotFound("分类不存在或已被删除；请先调用 getCategories 确认 categoryId 是否最新")
        }
        val updated = categoryRepository.getById(current.id)
            ?: throw AppFunctionFailure.elementNotFound("分类不存在或已被删除；请先调用 getCategories 确认 categoryId 是否最新")
        return UpdateCategoryResult(
            status = STATUS_APPLIED,
            category = updated.toCategorySummary(placeCount),
            nameTruncated = nameTruncated,
            affectedPlaceCount = 0,
            removedFieldKeys = emptyList(),
            droppedValueCount = 0,
            confirmationToken = null,
        )
    }

    private suspend fun conflict(categoryId: String, current: CategoryEntity): UpdateCategoryResult {
        val placeCount = categoryRepository.categoryPlaceCount(categoryId)
        return UpdateCategoryResult(
            status = STATUS_CONFLICT,
            category = current.toCategorySummary(placeCount),
            nameTruncated = false,
            affectedPlaceCount = 0,
            removedFieldKeys = emptyList(),
            droppedValueCount = 0,
            confirmationToken = null,
        )
    }

    // ---------------- 参数与字段校验 ----------------

    private fun requireId(value: String?): String {
        val trimmed = value?.trim().orEmpty()
        if (trimmed.isEmpty()) {
            throw AppFunctionFailure.invalidArgument("分类 categoryId 不能为空；请传入有效 id")
        }
        return trimmed
    }

    private fun requireExpected(value: Long?): Long {
        val expected = value ?: 0L
        if (expected <= 0) {
            throw AppFunctionFailure.invalidArgument("expectedUpdatedAt 必须是正数；请先调用 getCategories 读取最新 updatedAt 后原样回传，不要传 0 或自造")
        }
        return expected
    }

    /** 新建：省略（null/空白）→ 默认 other_point；提供则必须来自图标目录。 */
    private fun resolveCreateIcon(raw: String?): String {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return DEFAULT_ICON
        return requireIcon(trimmed)
    }

    /** 必须在应用图标库里；否则明确报参数非法，不退化成默认图标。 */
    private fun requireIcon(raw: String): String {
        val key = raw.trim()
        if (!IconCatalog.contains(key)) {
            throw AppFunctionFailure.invalidArgument(
                "iconKey 必须来自应用图标目录（IconCatalog.all），未知 key：$key；请改用目录中已有的 key",
            )
        }
        return key
    }

    /** 必须是非空 #RRGGBB；不套用任何默认色。 */
    private fun requireColor(raw: String?, field: String): String {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) {
            throw AppFunctionFailure.invalidArgument("分类 $field 不能为空，必须是 #RRGGBB")
        }
        if (!COLOR_PATTERN.matches(trimmed)) {
            throw AppFunctionFailure.invalidArgument("分类 $field 必须是 #RRGGBB 格式")
        }
        return trimmed
    }

    /**
     * 字段模板解析与校验。省略 key 的新字段用稳定 key（[FieldSchemaCodec.stableTemplateFieldKey]），
     * seed 由旧模板与字段序号/label/type 组成，保证预览与确认两次调用得到同一套 key。
     */
    private fun resolveFields(
        inputs: List<CategoryFieldInput>,
        oldSchema: List<FieldDef>,
        seed: String,
        reservedKeys: Set<String> = inputs.mapNotNull { it.key?.trim() }.toSet(),
        generateKey: (String) -> String = FieldSchemaCodec::stableTemplateFieldKey,
    ): List<FieldDef> {
        val taken = LinkedHashSet<String>()
        val oldKeys = oldSchema.map { it.key }.toSet()
        return inputs.mapIndexed { index, input ->
            val label = input.label?.trim().orEmpty()
            if (label.isEmpty()) {
                throw AppFunctionFailure.invalidArgument("fields[$index].label trim 后不能为空，请为每个字段填写显示名")
            }
            if (NameWidth.widthOf(label) > MAX_LABEL_WIDTH) {
                throw AppFunctionFailure.invalidArgument(
                    "fields[$index].label 超过 $MAX_LABEL_WIDTH 个汉字宽；请缩短后重试",
                )
            }
            val typeName = input.type?.trim().orEmpty()
            val type = FieldType.values().firstOrNull { it.name == typeName }
                ?: throw AppFunctionFailure.invalidArgument(
                    "fields[$index].type 必须是 TEXT/NUMBER/MONEY/TIME_RANGE/DATETIME/" +
                        "TEL/URL/LONG_TEXT/BUSINESS_HOURS 之一；请传合法枚举值之一",
                )
            val declared = input.key?.trim().orEmpty()
            val key = if (declared.isEmpty()) {
                var attempt = 0
                var candidate = ""
                while (true) {
                    candidate = generateKey(
                        "$seed|$index|$label|$typeName|$attempt",
                    )
                    // 自动 key 不得落到旧模板已有 key 上，否则会把旧值误当成本字段的值。
                    if (candidate !in oldKeys && candidate !in reservedKeys && taken.add(candidate)) break
                    attempt++
                }
                candidate
            } else {
                if (declared !in oldKeys && !KEY_PATTERN.matches(declared)) {
                    throw AppFunctionFailure.invalidArgument(
                        "fields[$index].key 必须匹配 ^[a-z][a-z0-9_]{0,31}$；或省略 key 由应用自动生成",
                    )
                }
                if (!taken.add(declared)) {
                    throw AppFunctionFailure.invalidArgument("fields 内 key 重复：$declared；请修改或删除重复项")
                }
                declared
            }
            val placeholder = input.placeholder?.trim()?.takeIf { it.isNotEmpty() }
            if (placeholder != null && NameWidth.widthOf(placeholder) > MAX_LABEL_WIDTH) {
                throw AppFunctionFailure.invalidArgument(
                    "fields[$index].placeholder 超过 $MAX_LABEL_WIDTH 个汉字宽；请缩短后重试",
                )
            }
            FieldDef(
                key = key,
                label = label,
                type = type,
                placeholder = placeholder,
                required = input.required ?: false,
            )
        }
    }

    private fun fieldsJson(schema: List<FieldDef>): JsonElement = buildJsonArray {
        schema.forEach { field ->
            add(
                buildJsonObject {
                    put("key", JsonPrimitive(field.key))
                    put("label", JsonPrimitive(field.label))
                    put("type", JsonPrimitive(field.type.name))
                    put("placeholder", CanonicalParams.nullableText(field.placeholder))
                    put("required", JsonPrimitive(field.required))
                },
            )
        }
    }

    /** 模板稳定哈希：编码文本 SHA-256 前 8 字节（Long）。 */
    private fun templateHash(schema: List<FieldDef>): Long {
        val bytes = MessageDigest.getInstance("SHA-256")
            .digest(FieldSchemaCodec.encode(schema).toByteArray(Charsets.UTF_8))
        var value = 0L
        for (index in 0 until 8) {
            value = (value shl 8) or (bytes[index].toLong() and 0xFF)
        }
        return value
    }

    private companion object {
        const val FUNCTION_CREATE_CATEGORY = "createCategory"
        const val FUNCTION_UPDATE_CATEGORY = "updateCategory"

        const val STATUS_APPLIED = "APPLIED"
        const val STATUS_REQUIRES_CONFIRMATION = "REQUIRES_CONFIRMATION"
        const val STATUS_CONFLICT = "CONFLICT"

        const val VERSION_CATEGORY = "category"
        const val VERSION_OLD_SCHEMA = "oldSchema"
        const val VERSION_NEW_SCHEMA = "newSchema"
        const val VERSION_AFFECTED_PLACES = "affectedPlaces"
        const val VERSION_DROPPED_VALUES = "droppedValues"
        const val VERSION_FIELD_VALUES_SNAPSHOT = "fieldValuesSnapshot"

        const val DEFAULT_ICON = "other_point"
        /** 字段 label 与 placeholder 的宽度上限（单位 = 中文汉字）；超出返回参数非法，不截断。 */
        const val MAX_LABEL_WIDTH = 40f
        const val EMPTY_TEMPLATE_SEED = ""

        val COLOR_PATTERN = Regex("^#[0-9A-Fa-f]{6}$")
        val KEY_PATTERN = Regex("^[a-z][a-z0-9_]{0,31}$")
    }
}

/** 实体到函数模型的适配：字段模板按存储顺序展开，类型以枚举名暴露。 */
internal fun CategoryEntity.toCategorySummary(placeCount: Int = 0): CategorySummary =
    CategorySummary(
        id = id,
        name = name,
        iconKey = iconKey,
        color = color,
        builtIn = isBuiltin,
        updatedAt = updatedAt,
        placeCount = placeCount,
        fields = FieldSchemaCodec.decode(fieldSchema).map { field ->
            com.visualzyzy.chuxingdazi.data.appfunctions.model.CategoryFieldSummary(
                key = field.key,
                label = field.label,
                type = field.type.name,
                placeholder = field.placeholder,
                required = field.required,
            )
        },
    )
