package com.visualzyzy.chuxingdazi.data.appfunctions.model

import android.os.PatternMatcher
import androidx.appfunctions.AppFunctionInstruction
import androidx.appfunctions.AppFunctionPatternMatcher
import androidx.appfunctions.AppFunctionSerializable
import androidx.appfunctions.AppFunctionStringValueConstraint
import kotlinx.serialization.Serializable

/**
 * 分类字段模板的单字段视图，由 `CategoryEntity.fieldSchema` 经 `FieldSchemaCodec.decode`
 * 展开后随 [CategorySummary] 返回，`type` 取 `FieldType` 枚举名。
 */
@AppFunctionInstruction("分类字段定义。")
@AppFunctionSerializable(isDescribedByKDoc = false)
@Serializable
data class CategoryFieldSummary(
    @property:AppFunctionInstruction("字段稳定键；保留旧值须原样回传")
    val key: String,
    @property:AppFunctionInstruction("展示名；≤40 汉字宽")
    val label: String,
    @property:AppFunctionInstruction("字段类型；取值见枚举")
    @property:AppFunctionStringValueConstraint(enumValues = ["TEXT", "NUMBER", "MONEY", "TIME_RANGE", "DATETIME", "TEL", "URL", "LONG_TEXT", "BUSINESS_HOURS"])
    val type: String,
    @property:AppFunctionInstruction("占位提示；null=无")
    val placeholder: String?,
    @property:AppFunctionInstruction("布尔；必填标记")
    val required: Boolean,
)

/**
 * 分类实体到函数模型的适配结果，由 `toCategorySummary` 构造；点位数由仓储实时计数传入，
 * 字段模板按存储顺序展开。
 */
@AppFunctionInstruction("分类摘要。")
@AppFunctionSerializable(isDescribedByKDoc = false)
@Serializable
data class CategorySummary(
    @property:AppFunctionInstruction("稳定 id；内置固定/UUID")
    val id: String,
    @property:AppFunctionInstruction("全局唯一名称")
    val name: String,
    @property:AppFunctionInstruction("IconCatalog.all 中的键")
    val iconKey: String,
    @property:AppFunctionInstruction("#RRGGBB")
    val color: String,
    @property:AppFunctionInstruction("内置标记；内置不可删")
    val builtIn: Boolean,
    @property:AppFunctionInstruction("Unix 毫秒；≥1 才是合法版本")
    val updatedAt: Long,
    @property:AppFunctionInstruction("实时点位数，≥0")
    val placeCount: Int,
    @property:AppFunctionInstruction("字段模板，按展示顺序")
    val fields: List<CategoryFieldSummary>,
)

/**
 * 新建或替换字段模板时传入的字段定义。省略 key 时生成稳定的模板键。
 */
@AppFunctionInstruction("字段模板输入（整体替换）。")
@AppFunctionSerializable(isDescribedByKDoc = false)
data class CategoryFieldInput(
    @property:AppFunctionInstruction("省略自动生成；新键匹配 ^[a-z][a-z0-9_]{0,31}\$，排除 p_ 前缀；旧键原样回传")
    val key: String? = null,
    @property:AppFunctionInstruction("必填；trim 非空；≤40 汉字宽")
    val label: String?,
    @property:AppFunctionInstruction("必填；字段类型。同键改型仅支持 TEXT/LONG_TEXT/TEL/URL 互换")
    @property:AppFunctionStringValueConstraint(enumValues = ["TEXT", "NUMBER", "MONEY", "TIME_RANGE", "DATETIME", "TEL", "URL", "LONG_TEXT", "BUSINESS_HOURS"])
    val type: String?,
    @property:AppFunctionInstruction("≤40 汉字宽，空=无")
    val placeholder: String? = null,
    @property:AppFunctionInstruction("省略=false")
    val required: Boolean? = null,
)

/**
 * `CategoryAppOperations.createCategory` 的入参，经 `RequestLedger.execute` 按 requestId
 * 去重后写入分类仓储。
 */
@AppFunctionInstruction("新建分类参数。")
@AppFunctionSerializable(isDescribedByKDoc = false)
data class CreateCategoryParams(
    @property:AppFunctionInstruction("必填；同次重试复用，新对象换新值")
    val requestId: String?,
    @property:AppFunctionInstruction("必填；trim 非空；≤40 汉字宽，截断")
    val name: String?,
    @property:AppFunctionInstruction("必填；#RRGGBB，不套默认色")
    @property:AppFunctionStringValueConstraint(
        patternMatchers = [
            AppFunctionPatternMatcher(
                pattern = "#[0-9A-Fa-f]{6}",
                type = PatternMatcher.PATTERN_ADVANCED_GLOB,
            ),
        ],
    )
    val color: String?,
    @property:AppFunctionInstruction("省略=other_point 或须在 IconCatalog")
    val iconKey: String? = null,
    @property:AppFunctionInstruction("省略/空=空模板")
    val fields: List<CategoryFieldInput>? = null,
)

/**
 * `createCategory` 落库后的返回模型，由 `RequestLedger` 按 `CreateCategoryResult.serializer()`
 * 缓存并在同 requestId 重放时复用。
 */
@AppFunctionInstruction("新建分类结果。")
@AppFunctionSerializable(isDescribedByKDoc = false)
@Serializable
data class CreateCategoryResult(
    @property:AppFunctionInstruction("落库分类；placeCount 恒 0")
    val category: CategorySummary,
    @property:AppFunctionInstruction("名称是否被截断")
    val nameTruncated: Boolean,
)

/**
 * `CategoryAppOperations.updateCategory` 的入参；带 `fields` 时走 `ConfirmationStore`
 * 两阶段确认，不带时只更新显示属性。
 */
@AppFunctionInstruction("修改分类参数。")
@AppFunctionSerializable(isDescribedByKDoc = false)
data class UpdateCategoryParams(
    @property:AppFunctionInstruction("必填；内置与自定义都可改")
    val categoryId: String?,
    @property:AppFunctionInstruction("必填正数；来自 getCategories")
    val expectedUpdatedAt: Long?,
    @property:AppFunctionInstruction("null=不改，同 createCategory")
    val name: String? = null,
    @property:AppFunctionInstruction("null=不改，须 IconCatalog")
    val iconKey: String? = null,
    @property:AppFunctionInstruction("null=不改，#RRGGBB")
    val color: String? = null,
    @property:AppFunctionInstruction("null=不改，否则整体替换须确认")
    val fields: List<CategoryFieldInput>? = null,
    @property:AppFunctionInstruction("带 fields 首次省略；确认原样重调，2 分钟一次性")
    val confirmationToken: String? = null,
)

/**
 * `updateCategory` 各分支的返回：预览签发 token、确认后落库或版本冲突时回传当前分类。
 */
@AppFunctionInstruction("修改分类结果。")
@AppFunctionSerializable(isDescribedByKDoc = false)
@Serializable
data class UpdateCategoryResult(
    @property:AppFunctionInstruction("状态信封；取值见枚举")
    @property:AppFunctionStringValueConstraint(enumValues = ["APPLIED", "CONFLICT", "REQUIRES_CONFIRMATION"])
    val status: String,
    @property:AppFunctionInstruction("当前分类；确认时含新模板")
    val category: CategorySummary,
    @property:AppFunctionInstruction("是否截断；未改名 false")
    val nameTruncated: Boolean,
    @property:AppFunctionInstruction("受模板影响点位数；仅改显示=0")
    val affectedPlaceCount: Int,
    @property:AppFunctionInstruction("移除字段 key，按旧序；仅改显示=[]")
    val removedFieldKeys: List<String>,
    @property:AppFunctionInstruction("被移除字段有值条目数；仅改显示=0")
    val droppedValueCount: Int,
    @property:AppFunctionInstruction("仅 REQUIRES_CONFIRMATION 有值")
    val confirmationToken: String?,
)
