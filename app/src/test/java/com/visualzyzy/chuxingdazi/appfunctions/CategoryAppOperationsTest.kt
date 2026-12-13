package com.visualzyzy.chuxingdazi.appfunctions

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.visualzyzy.chuxingdazi.data.appfunctions.common.AppFunctionErrorCode
import com.visualzyzy.chuxingdazi.data.appfunctions.common.AppFunctionFailure
import com.visualzyzy.chuxingdazi.data.appfunctions.common.CanonicalParams
import com.visualzyzy.chuxingdazi.data.appfunctions.common.ConfirmationStore
import com.visualzyzy.chuxingdazi.data.appfunctions.common.InstallIdentity
import com.visualzyzy.chuxingdazi.data.appfunctions.common.RequestLedger
import com.visualzyzy.chuxingdazi.data.appfunctions.domain.CategoryAppOperations
import com.visualzyzy.chuxingdazi.data.appfunctions.domain.toCategorySummary
import com.visualzyzy.chuxingdazi.data.appfunctions.model.CategoryFieldInput
import com.visualzyzy.chuxingdazi.data.appfunctions.model.CreateCategoryParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.CreateCategoryResult
import com.visualzyzy.chuxingdazi.data.appfunctions.model.UpdateCategoryParams
import com.visualzyzy.chuxingdazi.data.db.ChuxingdaziDatabase
import com.visualzyzy.chuxingdazi.data.db.TestDb
import com.visualzyzy.chuxingdazi.data.db.entity.CategoryEntity
import com.visualzyzy.chuxingdazi.data.model.FieldDef
import com.visualzyzy.chuxingdazi.data.model.FieldSchemaCodec
import com.visualzyzy.chuxingdazi.data.model.FieldType
import com.visualzyzy.chuxingdazi.data.model.FieldValuesCodec
import com.visualzyzy.chuxingdazi.data.repo.CategoryRepository
import com.visualzyzy.chuxingdazi.data.repo.CategoryRepositoryImpl
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

/**
 * 分类域应用服务：`createCategory` 的校验/幂等，`updateCategory` 的「显示属性免确认」与
 * 「模板整体替换两阶段确认」。
 *
 * 业务表用真实内存库；账本与确认 token 用真实实现 + 临时文件。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class CategoryAppOperationsTest {

    private lateinit var context: Context
    private lateinit var db: ChuxingdaziDatabase
    private lateinit var categoryRepository: CategoryRepository
    private lateinit var identity: InstallIdentity
    private lateinit var tokenFile: File
    private lateinit var installFile: File
    private lateinit var ops: CategoryAppOperations

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = TestDb.create()
        categoryRepository = CategoryRepositoryImpl(db, db.categoryDao(), db.placeDao())
        installFile = File(context.cacheDir, "category-install-${System.nanoTime()}.json")
        identity = InstallIdentity.load(installFile)
        tokenFile = File(context.cacheDir, "category-tokens-${System.nanoTime()}.json")
        ops = newOps(ConfirmationStore(tokenFile, identity))
    }

    @After
    fun tearDown() {
        if (installFile.exists()) installFile.delete()
        tokenFile.parentFile?.listFiles()
            ?.filter { it.name.startsWith("category-tokens-") && it.name.endsWith(".json") }
            ?.forEach { it.delete() }
        TestDb.closeDb(db)
    }

    // ---------------- createCategory ----------------

    @Test
    fun `旧自动键账本可重放且新自动键避开显式键`() = runBlocking {
        val explicitKey = FieldSchemaCodec.stableTemplateFieldKey("|0|房号|TEXT|0")
        val previousKey = "p_" + explicitKey.removePrefix("c_")
        val oldFields = listOf(
            FieldDef(previousKey, "房号", FieldType.TEXT),
            FieldDef(explicitKey, "楼层", FieldType.TEXT),
        )
        val schema = FieldSchemaCodec.encode(oldFields)
        seedCategory(schema = schema)
        val previousResult = CreateCategoryResult(categoryRepository.getById("c1")!!.toCategorySummary(), false)
        val previousDigest = CanonicalParams.digestOf(
            "name" to JsonPrimitive("露营"),
            "color" to JsonPrimitive("#123456"),
            "iconKey" to JsonPrimitive("travel_tent"),
            "fields" to buildJsonArray {
                oldFields.forEach { field ->
                    add(buildJsonObject {
                        put("key", JsonPrimitive(field.key))
                        put("label", JsonPrimitive(field.label))
                        put("type", JsonPrimitive(field.type.name))
                        put("placeholder", JsonNull)
                        put("required", JsonPrimitive(false))
                    })
                }
            },
        )
        RequestLedger(db, identity).execute(
            "createCategory", "old-request", previousDigest, CreateCategoryResult.serializer(),
        ) { previousResult }

        val field = CategoryFieldInput(null, "房号", "TEXT", null, null)
        val explicit = CategoryFieldInput(explicitKey, "楼层", "TEXT", null, null)
        val params = CreateCategoryParams("old-request", "露营", "#123456", "travel_tent", listOf(field, explicit))
        val existingCategoryIds = categoryRepository.getAll().map { it.id }.toSet()
        assertEquals(previousResult, ops.createCategory(params))
        val changedReplay = expectFailure { ops.createCategory(params.copy(color = "#654321")) }
        assertEquals(AppFunctionErrorCode.INVALID_ARGUMENT, changedReplay.code)
        val fresh = params.copy(requestId = "new-request", name = "新露营")
        val newResult = ops.createCategory(fresh)
        val nextKey = FieldSchemaCodec.stableTemplateFieldKey("|0|房号|TEXT|1")
        assertEquals(listOf(nextKey, explicitKey), newResult.category.fields.map { it.key })
        val wrongKey = expectFailure {
            ops.createCategory(fresh.copy(fields = listOf(field.copy(key = previousKey), explicit)))
        }
        assertEquals(AppFunctionErrorCode.INVALID_ARGUMENT, wrongKey.code)
        assertEquals(
            existingCategoryIds + newResult.category.id,
            categoryRepository.getAll().map { it.id }.toSet(),
        )
    }

    @Test
    fun `createCategory 正常落库并返回完整摘要`() = runBlocking {
        val fields = listOf(
            CategoryFieldInput(key = null, label = "人均", type = "MONEY", placeholder = "元", required = true),
            CategoryFieldInput(key = "open_time", label = "营业时间", type = "BUSINESS_HOURS", placeholder = null, required = null),
        )

        val result = ops.createCategory(
            CreateCategoryParams(
                requestId = "req-1",
                name = "露营",
                color = "#112233",
                iconKey = "travel_tent",
                fields = fields,
            ),
        )

        assertFalse(result.nameTruncated)
        assertEquals("露营", result.category.name)
        assertEquals("#112233", result.category.color)
        assertEquals("travel_tent", result.category.iconKey)
        assertFalse(result.category.builtIn)
        assertEquals(0, result.category.placeCount)
        assertEquals(listOf("MONEY", "BUSINESS_HOURS"), result.category.fields.map { it.type })
        assertEquals(listOf("元", null), result.category.fields.map { it.placeholder })
        assertEquals(listOf(true, false), result.category.fields.map { it.required })
        assertTrue(result.category.fields[0].key.matches(Regex("^c_[0-9a-f]{8}$")))
        assertEquals("open_time", result.category.fields[1].key)

        val stored = categoryRepository.getById(result.category.id)!!
        assertEquals(result.category.name, stored.name)
        val storedFields = FieldSchemaCodec.decode(stored.fieldSchema)
        assertEquals(result.category.fields.map { it.key }, storedFields.map { it.key })
        assertEquals(listOf(FieldType.MONEY, FieldType.BUSINESS_HOURS), storedFields.map { it.type })
    }

    @Test
    fun `createCategory 名称超宽截断并回传标记`() = runBlocking {
        val longName = "露".repeat(41)

        val result = ops.createCategory(
            CreateCategoryParams("req-2", longName, "#112233", null, null),
        )

        assertTrue(result.nameTruncated)
        assertEquals(40, result.category.name.length)
        assertEquals("露".repeat(40), result.category.name)
        assertEquals("other_point", result.category.iconKey)
    }

    @Test
    fun `createCategory 名称重复返回已存在`() = runBlocking {
        val failure = expectFailure {
            ops.createCategory(CreateCategoryParams("req-3", "景点", "#112233", null, null))
        }

        assertEquals(AppFunctionErrorCode.ELEMENT_ALREADY_EXISTS, failure.code)
    }

    @Test
    fun `createCategory 非法颜色返回参数非法`() = runBlocking {
        listOf("red", "#12345", "#GGGGGG", "").forEach { color ->
            val failure = expectFailure {
                ops.createCategory(CreateCategoryParams("req-4-$color", "露营", color, null, null))
            }
            assertEquals("color=$color", AppFunctionErrorCode.INVALID_ARGUMENT, failure.code)
        }
        assertTrue(categoryRepository.getAll().none { it.name == "露营" })
    }

    @Test
    fun `createCategory 未知 iconKey 返回参数非法且不静默退化`() = runBlocking {
        val failure = expectFailure {
            ops.createCategory(
                CreateCategoryParams("req-5", "露营", "#112233", "no_such_icon", null),
            )
        }

        assertEquals(AppFunctionErrorCode.INVALID_ARGUMENT, failure.code)
        assertTrue(categoryRepository.getAll().none { it.name == "露营" })
    }

    @Test
    fun `createCategory 非法字段 type 返回参数非法`() = runBlocking {
        val failure = expectFailure {
            ops.createCategory(
                CreateCategoryParams(
                    "req-6",
                    "露营",
                    "#112233",
                    null,
                    listOf(CategoryFieldInput(null, "人均", "text", null, null)),
                ),
            )
        }

        assertEquals(AppFunctionErrorCode.INVALID_ARGUMENT, failure.code)
        assertTrue(categoryRepository.getAll().none { it.name == "露营" })
    }

    @Test
    fun `createCategory 字段 key 重复返回参数非法`() = runBlocking {
        val failure = expectFailure {
            ops.createCategory(
                CreateCategoryParams(
                    "req-7",
                    "露营",
                    "#112233",
                    null,
                    listOf(
                        CategoryFieldInput("a", "甲", "TEXT", null, null),
                        CategoryFieldInput("a", "乙", "TEXT", null, null),
                    ),
                ),
            )
        }

        assertEquals(AppFunctionErrorCode.INVALID_ARGUMENT, failure.code)
        assertTrue(categoryRepository.getAll().none { it.name == "露营" })
    }

    @Test
    fun `createCategory 字段 placeholder 超过 40 汉字宽返回参数非法`() = runBlocking {
        val failure = expectFailure {
            ops.createCategory(
                CreateCategoryParams(
                    "req-7-long-placeholder",
                    "露营",
                    "#112233",
                    null,
                    listOf(CategoryFieldInput("a", "甲", "TEXT", "占".repeat(41), null)),
                ),
            )
        }

        assertEquals(AppFunctionErrorCode.INVALID_ARGUMENT, failure.code)
        assertTrue(categoryRepository.getAll().none { it.name == "露营" })

        // 恰好 40 汉字宽合法，占位提示原样保存
        ops.createCategory(
            CreateCategoryParams(
                "req-7-ok-placeholder",
                "野餐",
                "#112233",
                null,
                listOf(CategoryFieldInput("a", "甲", "TEXT", "占".repeat(40), null)),
            ),
        )
        val saved = categoryRepository.getAll().first { it.name == "野餐" }
        assertEquals(
            "占".repeat(40),
            com.visualzyzy.chuxingdazi.data.model.FieldSchemaCodec.decode(saved.fieldSchema).single().placeholder,
        )
    }

    @Test
    fun `createCategory 同一 requestId 重放不重复创建`() = runBlocking {
        val params = CreateCategoryParams(
            "req-8",
            "露营",
            "#112233",
            "travel_tent",
            listOf(CategoryFieldInput("a", "甲", "TEXT", null, null)),
        )

        val first = ops.createCategory(params)
        val second = ops.createCategory(params)

        assertEquals(first.category.id, second.category.id)
        assertEquals(1, categoryRepository.getAll().count { it.name == "露营" })
    }

    // ---------------- updateCategory：显示属性 ----------------

    @Test
    fun `updateCategory 只改名不需要 token 且直接生效`() = runBlocking {
        seedCategory(updatedAt = 1_000)

        val result = ops.updateCategory(
            UpdateCategoryParams("c1", 1_000, "新露营", null, null, null, null),
        )

        assertEquals("APPLIED", result.status)
        assertNull(result.confirmationToken)
        assertEquals("新露营", result.category.name)
        assertEquals(0, result.affectedPlaceCount)
        assertTrue(result.removedFieldKeys.isEmpty())
        assertEquals(0, result.droppedValueCount)
        assertTrue(result.category.updatedAt > 1_000)
        assertEquals("新露营", categoryRepository.getById("c1")!!.name)
    }

    @Test
    fun `updateCategory 改名为已存在分类返回已存在`() = runBlocking {
        seedCategory(updatedAt = 1_000)

        val failure = expectFailure {
            ops.updateCategory(UpdateCategoryParams("c1", 1_000, "景点", null, null, null, null))
        }

        assertEquals(AppFunctionErrorCode.ELEMENT_ALREADY_EXISTS, failure.code)
        assertEquals("露营", categoryRepository.getById("c1")!!.name)
    }

    @Test
    fun `updateCategory 版本过期返回 CONFLICT 且不写库`() = runBlocking {
        seedCategory(updatedAt = 1_000)

        val result = ops.updateCategory(
            UpdateCategoryParams("c1", 999, "新露营", null, null, null, null),
        )

        assertEquals("CONFLICT", result.status)
        assertEquals(1_000, result.category.updatedAt)
        assertEquals("露营", categoryRepository.getById("c1")!!.name)
    }

    // ---------------- updateCategory：模板两阶段 ----------------

    @Test
    fun `updateCategory 带 fields 首次调用只算影响不写库`() = runBlocking {
        seedCategory(updatedAt = 1_000, schema = twoFieldSchema())
        seedPlace("p1", mapOf("a" to JsonPrimitive("x"), "b" to JsonPrimitive("y")))
        seedPlace("p2", mapOf("a" to JsonPrimitive("z")))

        val result = ops.updateCategory(
            UpdateCategoryParams(
                categoryId = "c1",
                expectedUpdatedAt = 1_000,
                name = null,
                iconKey = null,
                color = null,
                fields = listOf(keepA()),
                confirmationToken = null,
            ),
        )

        assertEquals("REQUIRES_CONFIRMATION", result.status)
        assertEquals("仅含待删字段值的点位计入受影响数", 1, result.affectedPlaceCount)
        assertEquals(listOf("b"), result.removedFieldKeys)
        assertEquals(1, result.droppedValueCount)
        assertNotNull(result.confirmationToken)
        assertEquals(listOf("a"), result.category.fields.map { it.key })

        val stored = categoryRepository.getById("c1")!!
        assertEquals(1_000, stored.updatedAt)
        assertEquals(2, FieldSchemaCodec.decode(stored.fieldSchema).size)
        assertEquals(
            setOf("a", "b"),
            FieldValuesCodec.decode(db.placeDao().getById("p1")!!.fieldValues).keys,
        )
    }

    @Test
    fun `updateCategory 结果 placeCount 返回分类实时总点位数而不是受影响数`() = runBlocking {
        seedCategory(updatedAt = 1_000, schema = twoFieldSchema())
        seedPlace("p1", mapOf("a" to JsonPrimitive("x"), "b" to JsonPrimitive("y")))
        seedPlace("p2", mapOf("a" to JsonPrimitive("z")))
        val params = UpdateCategoryParams(
            categoryId = "c1",
            expectedUpdatedAt = 1_000,
            name = null,
            iconKey = null,
            color = null,
            fields = listOf(keepA()),
            confirmationToken = null,
        )

        val preview = ops.updateCategory(params)
        assertEquals("REQUIRES_CONFIRMATION", preview.status)
        assertEquals("分类总点位数应为 2", 2, preview.category.placeCount)
        assertEquals("仅含待删字段值的点位计入受影响数", 1, preview.affectedPlaceCount)

        val applied = ops.updateCategory(params.copy(confirmationToken = preview.confirmationToken))
        assertEquals("APPLIED", applied.status)
        assertEquals("分类总点位数应为 2", 2, applied.category.placeCount)
        assertEquals(1, applied.affectedPlaceCount)
    }

    @Test
    fun `updateCategory 确认后移除字段并清掉所有点位的该字段值`() = runBlocking {
        seedCategory(updatedAt = 1_000, schema = twoFieldSchema())
        seedPlace("p1", mapOf("a" to JsonPrimitive("x"), "b" to JsonPrimitive("y")))
        seedPlace("p2", mapOf("a" to JsonPrimitive("z")))
        val params = UpdateCategoryParams("c1", 1_000, null, null, null, listOf(keepA()), null)
        val preview = ops.updateCategory(params)

        val applied = ops.updateCategory(
            params.copy(confirmationToken = preview.confirmationToken),
        )

        assertEquals("APPLIED", applied.status)
        assertEquals(1, applied.affectedPlaceCount)
        assertEquals(listOf("b"), applied.removedFieldKeys)
        assertEquals(1, applied.droppedValueCount)
        assertNull(applied.confirmationToken)
        assertTrue(applied.category.updatedAt > 1_000)
        assertEquals(listOf("a"), applied.category.fields.map { it.key })

        val p1 = FieldValuesCodec.decode(db.placeDao().getById("p1")!!.fieldValues)
        val p2 = FieldValuesCodec.decode(db.placeDao().getById("p2")!!.fieldValues)
        assertEquals(setOf("a"), p1.keys)
        assertEquals(setOf("a"), p2.keys)
        assertEquals("x", p1.getValue("a").toString().trim('"'))
        assertEquals("z", p2.getValue("a").toString().trim('"'))
        assertEquals(1, FieldSchemaCodec.decode(categoryRepository.getById("c1")!!.fieldSchema).size)
    }

    @Test
    fun `updateCategory 错误 token 不执行`() = runBlocking {
        seedCategory(updatedAt = 1_000, schema = twoFieldSchema())
        seedPlace("p1", mapOf("b" to JsonPrimitive("y")))

        val result = ops.updateCategory(
            UpdateCategoryParams("c1", 1_000, null, null, null, listOf(keepA()), "deadbeef"),
        )

        assertEquals("CONFLICT", result.status)
        assertEquals(1_000, categoryRepository.getById("c1")!!.updatedAt)
        assertEquals(2, FieldSchemaCodec.decode(categoryRepository.getById("c1")!!.fieldSchema).size)
        assertEquals("y", FieldValuesCodec.decode(db.placeDao().getById("p1")!!.fieldValues)
            .getValue("b").toString().trim('"'))
    }

    @Test
    fun `updateCategory 过期 token 不执行`() = runBlocking {
        val expiredOps = newOps(
            ConfirmationStore(tokenFile, identity, ttlMs = 0),
        )
        seedCategory(updatedAt = 1_000, schema = twoFieldSchema())
        val params = UpdateCategoryParams("c1", 1_000, null, null, null, listOf(keepA()), null)
        val preview = expiredOps.updateCategory(params)
        assertEquals("REQUIRES_CONFIRMATION", preview.status)

        val result = expiredOps.updateCategory(
            params.copy(confirmationToken = preview.confirmationToken),
        )

        assertEquals("CONFLICT", result.status)
        assertEquals(1_000, categoryRepository.getById("c1")!!.updatedAt)
        assertEquals(2, FieldSchemaCodec.decode(categoryRepository.getById("c1")!!.fieldSchema).size)
    }

    @Test
    fun `updateCategory 预览后影响变化返回 CONFLICT`() = runBlocking {
        seedCategory(updatedAt = 1_000, schema = twoFieldSchema())
        seedPlace("p1", mapOf("b" to JsonPrimitive("y")))
        val params = UpdateCategoryParams("c1", 1_000, null, null, null, listOf(keepA()), null)
        val preview = ops.updateCategory(params)
        assertEquals(1, preview.affectedPlaceCount)

        // 预览后该分类新增一个点位：影响面从 1 变 2，旧 token 必须失效。
        seedPlace("p2", mapOf("b" to JsonPrimitive("z")))

        val result = ops.updateCategory(
            params.copy(confirmationToken = preview.confirmationToken),
        )

        assertEquals("CONFLICT", result.status)
        assertEquals(1_000, categoryRepository.getById("c1")!!.updatedAt)
        assertEquals(2, FieldSchemaCodec.decode(categoryRepository.getById("c1")!!.fieldSchema).size)
    }

    @Test
    fun `updateCategory 预览后点位字段值计数变化返回 CONFLICT 且不清理`() = runBlocking {
        seedCategory(updatedAt = 1_000, schema = twoFieldSchema())
        seedPlace("p1", mapOf("a" to JsonPrimitive("x"), "b" to JsonPrimitive("y")))
        seedPlace("p2", mapOf("a" to JsonPrimitive("z")))
        val params = UpdateCategoryParams("c1", 1_000, null, null, null, listOf(keepA()), null)
        val preview = ops.updateCategory(params)
        assertEquals("REQUIRES_CONFIRMATION", preview.status)
        assertEquals(1, preview.droppedValueCount)

        // 预览后给 p2 新增了待删除字段 b：待清理计数 1 → 2，旧 token 必须失效。
        val p2 = db.placeDao().getById("p2")!!
        db.placeDao().update(
            p2.copy(
                fieldValues = FieldValuesCodec.encode(
                    mapOf("a" to JsonPrimitive("z"), "b" to JsonPrimitive("新值")),
                ),
            ),
        )

        val result = ops.updateCategory(params.copy(confirmationToken = preview.confirmationToken))

        assertEquals("CONFLICT", result.status)
        assertEquals(2, FieldSchemaCodec.decode(categoryRepository.getById("c1")!!.fieldSchema).size)
        assertEquals(
            setOf("a", "b"),
            FieldValuesCodec.decode(db.placeDao().getById("p1")!!.fieldValues).keys,
        )
        assertEquals(
            setOf("a", "b"),
            FieldValuesCodec.decode(db.placeDao().getById("p2")!!.fieldValues).keys,
        )
    }

    @Test
    fun `updateCategory 预览后点位字段值内容变化返回 CONFLICT 且不清理`() = runBlocking {
        seedCategory(updatedAt = 1_000, schema = twoFieldSchema())
        seedPlace("p1", mapOf("a" to JsonPrimitive("x"), "b" to JsonPrimitive("y")))
        val params = UpdateCategoryParams("c1", 1_000, null, null, null, listOf(keepA()), null)
        val preview = ops.updateCategory(params)
        assertEquals("REQUIRES_CONFIRMATION", preview.status)

        // 预览后只改待删除字段的内容（计数仍为 1）：快照摘要变化，旧 token 必须失效。
        val p1 = db.placeDao().getById("p1")!!
        db.placeDao().update(
            p1.copy(
                fieldValues = FieldValuesCodec.encode(
                    mapOf("a" to JsonPrimitive("x"), "b" to JsonPrimitive("改过")),
                ),
            ),
        )

        val result = ops.updateCategory(params.copy(confirmationToken = preview.confirmationToken))

        assertEquals("CONFLICT", result.status)
        assertEquals(2, FieldSchemaCodec.decode(categoryRepository.getById("c1")!!.fieldSchema).size)
        val stored = FieldValuesCodec.decode(db.placeDao().getById("p1")!!.fieldValues)
        assertEquals("改过", stored.getValue("b").toString().trim('"'))
    }

    @Test
    fun `updateCategory 预览后删除含待删字段值的点位返回 CONFLICT 且不清理`() = runBlocking {
        seedCategory(updatedAt = 1_000, schema = twoFieldSchema())
        seedPlace("p1", mapOf("a" to JsonPrimitive("x"), "b" to JsonPrimitive("y")))
        val params = UpdateCategoryParams("c1", 1_000, null, null, null, listOf(keepA()), null)
        val preview = ops.updateCategory(params)
        assertEquals("REQUIRES_CONFIRMATION", preview.status)

        db.placeDao().deleteById("p1")

        val result = ops.updateCategory(params.copy(confirmationToken = preview.confirmationToken))
        assertEquals("CONFLICT", result.status)
        assertEquals(2, FieldSchemaCodec.decode(categoryRepository.getById("c1")!!.fieldSchema).size)
    }

    @Test
    fun `updateCategory 预览后无关字段值与无关版本变化仍可确认`() = runBlocking {
        seedCategory(updatedAt = 1_000, schema = twoFieldSchema())
        seedPlace("p1", mapOf("a" to JsonPrimitive("x"), "b" to JsonPrimitive("y")))
        seedPlace("p2", mapOf("a" to JsonPrimitive("z")))
        val params = UpdateCategoryParams("c1", 1_000, null, null, null, listOf(keepA()), null)
        val preview = ops.updateCategory(params)
        assertEquals("REQUIRES_CONFIRMATION", preview.status)
        assertEquals(1, preview.affectedPlaceCount)
        assertEquals(1, preview.droppedValueCount)

        // 预览后：受影响点位只改无关字段与 updatedAt；无关点位改 updatedAt；
        // 新增一个不含待删字段值的点位。这些都不影响待清理字段值，旧 token 应仍然有效。
        val p1 = db.placeDao().getById("p1")!!
        db.placeDao().update(
            p1.copy(
                fieldValues = FieldValuesCodec.encode(
                    mapOf("a" to JsonPrimitive("改无关字段"), "b" to JsonPrimitive("y")),
                ),
                updatedAt = p1.updatedAt + 100,
            ),
        )
        val p2 = db.placeDao().getById("p2")!!
        db.placeDao().update(p2.copy(updatedAt = p2.updatedAt + 100))
        seedPlace("p3", mapOf("a" to JsonPrimitive("new")))

        val applied = ops.updateCategory(params.copy(confirmationToken = preview.confirmationToken))

        assertEquals("APPLIED", applied.status)
        assertEquals(1, applied.affectedPlaceCount)
        assertEquals(1, applied.droppedValueCount)
        assertEquals(listOf("a"), FieldSchemaCodec.decode(categoryRepository.getById("c1")!!.fieldSchema).map { it.key })
        val values = FieldValuesCodec.decode(db.placeDao().getById("p1")!!.fieldValues)
        assertEquals(setOf("a"), values.keys)
        assertEquals("改无关字段", values.getValue("a").toString().trim('"'))
    }

    @Test
    fun `updateCategory 改 label 保留 key 时点位值仍在`() = runBlocking {
        seedCategory(updatedAt = 1_000, schema = twoFieldSchema())
        seedPlace("p1", mapOf("a" to JsonPrimitive("x"), "b" to JsonPrimitive("y")))
        val params = UpdateCategoryParams(
            "c1",
            1_000,
            null,
            null,
            null,
            listOf(
                CategoryFieldInput("a", "甲改名", "TEXT", null, null),
                CategoryFieldInput("b", "乙", "TEXT", null, null),
            ),
            null,
        )
        val preview = ops.updateCategory(params)

        val applied = ops.updateCategory(params.copy(confirmationToken = preview.confirmationToken))

        assertEquals("APPLIED", applied.status)
        assertTrue(applied.removedFieldKeys.isEmpty())
        assertEquals(0, applied.droppedValueCount)
        val fields = FieldSchemaCodec.decode(categoryRepository.getById("c1")!!.fieldSchema)
        assertEquals("甲改名", fields.first { it.key == "a" }.label)
        assertEquals("x", FieldValuesCodec.decode(db.placeDao().getById("p1")!!.fieldValues)
            .getValue("a").toString().trim('"'))
    }

    @Test
    fun `保留模板键时拒绝会丢值的改型`() = runBlocking {
        val schema = FieldSchemaCodec.encode(listOf(FieldDef("room", "房号", FieldType.TEXT)))
        seedCategory(schema = schema)
        seedPlace("p1", mapOf("room" to JsonPrimitive("A102")))

        for (newType in listOf("NUMBER", "BUSINESS_HOURS")) {
            val failure = expectFailure {
                ops.updateCategory(
                    UpdateCategoryParams(
                        "c1", 1_000, null, null, null,
                        listOf(CategoryFieldInput("room", "房号", newType, null, null)), null,
                    ),
                )
            }
            assertEquals(AppFunctionErrorCode.INVALID_ARGUMENT, failure.code)
            assertTrue(failure.message.orEmpty().contains("room"))
        }
        assertEquals(schema, categoryRepository.getById("c1")!!.fieldSchema)
        assertEquals("""{"room":"A102"}""", db.placeDao().getById("p1")!!.fieldValues)
    }

    @Test
    fun `禁止把点位的键新增到模板 但可保留历史模板键`() = runBlocking {
        val historical = FieldDef("p_ab123456", "历史字段", FieldType.TEXT)
        val camelCase = FieldDef("openHours", "开放时间", FieldType.TEXT)
        seedCategory(schema = FieldSchemaCodec.encode(listOf(historical, camelCase)))
        seedPlace("p1", mapOf("p_cd123456" to JsonPrimitive("A102")))
        val place = db.placeDao().getById("p1")!!
        val custom = FieldDef("p_cd123456", "自定义房号", FieldType.TEXT)
        db.placeDao().update(place.copy(customSchema = FieldSchemaCodec.encode(listOf(custom))))
        val keep = listOf(
            CategoryFieldInput(historical.key, "已改名", "LONG_TEXT", null, null),
            CategoryFieldInput(camelCase.key, camelCase.label, "TEXT", null, null),
        )
        val reserved = CategoryFieldInput(custom.key, "模板房号", "TEXT", null, null)
        val params = UpdateCategoryParams("c1", 1_000, null, null, null, keep, null)
        val failure = expectFailure { ops.updateCategory(params.copy(fields = keep + reserved)) }
        assertEquals(AppFunctionErrorCode.INVALID_ARGUMENT, failure.code)
        val createFailure = expectFailure {
            ops.createCategory(CreateCategoryParams("reserved-key", "新分类", "#112233", null, listOf(reserved)))
        }
        assertEquals(AppFunctionErrorCode.INVALID_ARGUMENT, createFailure.code)
        val preview = ops.updateCategory(params)
        val applied = ops.updateCategory(params.copy(confirmationToken = preview.confirmationToken))
        assertEquals("APPLIED", applied.status)
        assertEquals(listOf(historical.key, camelCase.key), applied.category.fields.map { it.key })
    }

    @Test
    fun `updateCategory 新字段省略 key 自动生成且模板内唯一`() = runBlocking {
        seedCategory(updatedAt = 1_000, schema = twoFieldSchema())
        seedPlace("p1", mapOf("a" to JsonPrimitive("x")))
        val params = UpdateCategoryParams(
            "c1",
            1_000,
            null,
            null,
            null,
            listOf(
                keepA(),
                CategoryFieldInput(null, "新字段", "NUMBER", null, null),
            ),
            null,
        )
        val preview = ops.updateCategory(params)

        val keys = preview.category.fields.map { it.key }
        assertEquals(2, keys.size)
        assertTrue(keys[1].matches(Regex("^c_[0-9a-f]{8}$")))
        assertEquals(2, keys.toSet().size)

        // 确认调用不带 key 也能命中同一套自动 key（稳定生成），并成功落库。
        val applied = ops.updateCategory(params.copy(confirmationToken = preview.confirmationToken))

        assertEquals("APPLIED", applied.status)
        assertEquals(keys, applied.category.fields.map { it.key })
        assertEquals(keys, FieldSchemaCodec.decode(categoryRepository.getById("c1")!!.fieldSchema).map { it.key })
        assertEquals("x", FieldValuesCodec.decode(db.placeDao().getById("p1")!!.fieldValues)
            .getValue("a").toString().trim('"'))
    }

    @Test
    fun `updateCategory 内置分类允许修改`() = runBlocking {
        val shop = categoryRepository.getById("shop")!!
        assertTrue(shop.isBuiltin)

        val result = ops.updateCategory(
            UpdateCategoryParams("shop", shop.updatedAt, "购物2", null, "#000000", null, null),
        )

        assertEquals("APPLIED", result.status)
        assertEquals("购物2", result.category.name)
        assertEquals("#000000", result.category.color)
        assertEquals("购物2", categoryRepository.getById("shop")!!.name)
    }

    @Test
    fun `updateCategory expectedUpdatedAt 非正数返回参数非法`() = runBlocking {
        seedCategory(updatedAt = 1_000)

        listOf(0L, -1L).forEach { value ->
            val failure = expectFailure {
                ops.updateCategory(UpdateCategoryParams("c1", value, "新露营", null, null, null, null))
            }
            assertEquals(AppFunctionErrorCode.INVALID_ARGUMENT, failure.code)
        }
        assertNotEquals("新露营", categoryRepository.getById("c1")!!.name)
    }

    // ---------------- helpers ----------------

    private fun newOps(store: ConfirmationStore): CategoryAppOperations =
        CategoryAppOperations(
            categoryRepository = categoryRepository,
            ledger = RequestLedger(db, identity),
            confirmationStore = store,
        )

    private fun twoFieldSchema(): String = FieldSchemaCodec.encode(
        listOf(
            FieldDef("a", "甲", FieldType.TEXT),
            FieldDef("b", "乙", FieldType.TEXT),
        ),
    )

    private fun keepA(): CategoryFieldInput =
        CategoryFieldInput("a", "甲", "TEXT", null, null)

    private suspend fun seedCategory(
        id: String = "c1",
        name: String = "露营",
        schema: String = "[]",
        updatedAt: Long = 1_000,
    ) {
        db.categoryDao().insert(
            CategoryEntity(
                id = id,
                name = name,
                iconKey = "travel_tent",
                color = "#123456",
                sortIndex = 0,
                isBuiltin = false,
                fieldSchema = schema,
                createdAt = 1,
                updatedAt = updatedAt,
            ),
        )
    }

    private suspend fun seedPlace(id: String, values: Map<String, JsonPrimitive>) {
        db.placeDao().insert(
            TestDb.place(
                id = id,
                name = "点位-$id",
                categoryId = "c1",
                fieldValues = FieldValuesCodec.encode(values),
            ),
        )
    }

    private suspend fun expectFailure(block: suspend () -> Unit): AppFunctionFailure {
        try {
            block()
            fail("应当抛出 AppFunctionFailure")
            error("unreachable")
        } catch (failure: AppFunctionFailure) {
            return failure
        }
    }
}
