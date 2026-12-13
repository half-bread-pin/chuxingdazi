package com.visualzyzy.chuxingdazi.data.db

import com.visualzyzy.chuxingdazi.data.db.dao.CategoryDao
import com.visualzyzy.chuxingdazi.data.db.dao.PlaceDao
import com.visualzyzy.chuxingdazi.data.model.FieldDef
import com.visualzyzy.chuxingdazi.data.model.FieldSchemaCodec
import com.visualzyzy.chuxingdazi.data.model.FieldValuesCodec
import com.visualzyzy.chuxingdazi.data.model.FieldType
import com.visualzyzy.chuxingdazi.data.repo.BuiltinCategories
import com.visualzyzy.chuxingdazi.data.repo.BuiltinIds
import com.visualzyzy.chuxingdazi.data.repo.CategoryRepositoryImpl
import com.visualzyzy.chuxingdazi.data.repo.CategoryTemplateException
import com.visualzyzy.chuxingdazi.data.repo.NameConflictException
import com.visualzyzy.chuxingdazi.data.repo.PlaceRepositoryImpl
import com.visualzyzy.chuxingdazi.data.repo.VersionConflictException
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

/**
 * §5.4 内置分类种子 + §14.1 #33 名称唯一 + §5.3 删自定义分类语义。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class CategoryRepositoryTest {

    private lateinit var db: ChuxingdaziDatabase
    private lateinit var categoryRepository: CategoryRepositoryImpl
    private lateinit var categoryDao: CategoryDao
    private lateinit var placeDao: PlaceDao

    @Before
    fun setUp() {
        db = TestDb.create()
        categoryRepository = CategoryRepositoryImpl(db, db.categoryDao(), db.placeDao())
        categoryDao = db.categoryDao()
        placeDao = db.placeDao()
    }

    @After
    fun tearDown() {
        TestDb.closeDb(db)
    }

    @Test
    fun `历史模板和自定义字段同键时 影响快照与清理仅覆盖模板值`() = runTest {
        categoryRepository.seedBuiltins()
        val shared = FieldDef("p_ab123456", "历史模板字段", FieldType.TEXT)
        val customSchema = FieldSchemaCodec.encode(listOf(shared.copy(label = "点位自定义字段")))
        val category = categoryRepository.create("历史分类", "other_point", "#334455")
        val legacy = category.copy(fieldSchema = FieldSchemaCodec.encode(listOf(shared)))
        categoryDao.update(legacy)
        val custom = TestDb.place("p-custom", "自定义点位", legacy.id, fieldValues = """{"p_ab123456":"自定义值"}""")
            .copy(customSchema = customSchema)
        val template = TestDb.place("p-template", "模板点位", legacy.id, fieldValues = """{"p_ab123456":"模板值"}""")
        placeDao.insert(custom)
        placeDao.insert(template)

        val impact = categoryRepository.fieldValuesImpactSnapshot(legacy.id, setOf(shared.key))
        assertEquals(1, impact.placeCount)
        assertEquals(1, impact.droppedValueCount)
        categoryRepository.updateCategoryVersioned(legacy.id, legacy.updatedAt, null, null, null, emptyList(), impact)

        assertEquals(custom, placeDao.getById(custom.id))
        assertTrue(FieldValuesCodec.decode(placeDao.getById(template.id)!!.fieldValues).isEmpty())

        val restored = categoryDao.getById(legacy.id)!!.copy(fieldSchema = legacy.fieldSchema)
        categoryDao.update(restored)
        categoryRepository.deleteCustom(legacy.id, restored.updatedAt)
        val migrated = placeDao.getById(custom.id)!!
        assertEquals(BuiltinIds.OTHER, migrated.categoryId)
        assertEquals(custom.customSchema, migrated.customSchema)
        assertEquals(custom.fieldValues, migrated.fieldValues)
    }

    @Test
    fun `新增模板字段和迁入点位均按实际键阻止冲突`() = runTest {
        categoryRepository.seedBuiltins()
        val placeRepository = PlaceRepositoryImpl(
            db, placeDao, db.placeListDao(), db.tripPlaceDao(), db.scheduleDao(), db.trafficLegDao(),
        )
        val field = FieldDef("details", "自定义说明", FieldType.TEXT)
        val customSchema = FieldSchemaCodec.encode(listOf(field))
        val target = categoryRepository.create("目标分类", "other_point", "#556677", listOf(field))
        val place = TestDb.place("move", "待迁入点位", BuiltinIds.OTHER).copy(customSchema = customSchema)
        placeRepository.add(place)
        val move = runCatching {
            placeRepository.updateVersioned(place.id, place.updatedAt) { it.copy(categoryId = target.id) }
        }
        assertTrue(move.exceptionOrNull() is CategoryTemplateException)
        val create = runCatching {
            placeRepository.add(place.copy(id = "new", name = "新点位", categoryId = target.id))
        }
        assertTrue(create.exceptionOrNull() is CategoryTemplateException)
        assertNull(placeDao.getById("new"))
        assertEquals(place, placeDao.getById(place.id))

        val other = categoryDao.getById(BuiltinIds.OTHER)!!
        val addField = runCatching {
            categoryRepository.updateCategoryVersioned(other.id, other.updatedAt, "改名", null, null, listOf(field))
        }
        assertTrue(addField.exceptionOrNull() is CategoryTemplateException)
        assertEquals(other, categoryDao.getById(other.id))

        val historical = TestDb.place("legacy", "历史点位", target.id).copy(customSchema = customSchema)
        placeDao.insert(historical)
        val edited = placeRepository.updateVersioned(historical.id, historical.updatedAt) {
            it.copy(note = "只改备注")
        }
        assertEquals("只改备注", edited.note)
    }

    @Test
    fun `删除分类使用面板基线 防止清理面板打开后写入的新值`() = runTest {
        categoryRepository.seedBuiltins()
        val baseline = categoryRepository.create("旧分类", "other_point", "#334455")
        val field = FieldDef("details", "后添加字段", FieldType.TEXT)
        categoryRepository.updateTemplateSchema(baseline.id, listOf(field))
        val place = TestDb.place("p-new", "已补字段值", baseline.id, fieldValues = """{"details":"保留"}""")
        placeDao.insert(place)

        val failure = runCatching { categoryRepository.deleteCustom(baseline.id, baseline.updatedAt) }
        assertTrue(failure.exceptionOrNull() is VersionConflictException)
        assertNotNull(categoryDao.getById(baseline.id))
        assertEquals(place, placeDao.getById(place.id))
    }

    @Test
    fun `种子幂等且不覆盖用户已改的值`() = runTest {
        categoryRepository.seedBuiltins()
        categoryRepository.seedBuiltins()
        assertEquals(BuiltinCategories.specs.size, categoryDao.getAll().size)

        // 用户改了「美食」的颜色后再 seed，颜色不被覆盖（§5.4：不覆盖用户已改的值）
        categoryRepository.updateAppearance(BuiltinIds.FOOD, "food", "#123456")
        categoryRepository.seedBuiltins()
        assertEquals("#123456", categoryDao.getById(BuiltinIds.FOOD)?.color)
    }

    @Test
    fun `内置分类的默认字段模板正确且全部非必填`() = runTest {
        categoryRepository.seedBuiltins()
        val food = categoryDao.getById(BuiltinIds.FOOD)!!
        val schema = com.visualzyzy.chuxingdazi.data.model.FieldSchemaCodec.decode(food.fieldSchema)
        assertEquals(2, schema.size)
        assertEquals("人均价格", schema[0].label)
        assertEquals(FieldType.MONEY, schema[0].type)
        assertTrue(schema.all { !it.required })

        val other = categoryDao.getById(BuiltinIds.OTHER)!!
        assertTrue(com.visualzyzy.chuxingdazi.data.model.FieldSchemaCodec.decode(other.fieldSchema).isEmpty())
    }

    @Test
    fun `分类名全局唯一，含内置分类名`() = runTest {
        categoryRepository.seedBuiltins()

        assertTrue(
            runCatching { categoryRepository.create("美食", "food", "#000000") }
                .exceptionOrNull() is NameConflictException,
        )
        // 与自定义分类冲突
        categoryRepository.create("咖啡馆", "coffee", "#000000")
        assertTrue(
            runCatching { categoryRepository.create("咖啡馆", "coffee", "#000000") }
                .exceptionOrNull() is NameConflictException,
        )
        // 改名撞别的分类
        val custom = categoryDao.getAll().first { !it.isBuiltin && it.name == "咖啡馆" }
        assertTrue(
            runCatching { categoryRepository.rename(custom.id, "景点") }
                .exceptionOrNull() is NameConflictException,
        )
        // 改成自己的名字不冲突
        categoryRepository.rename(custom.id, "咖啡馆")
    }

    @Test
    fun `删自定义分类时点位回落 other 并清理该模板的孤儿值`() = runTest {
        categoryRepository.seedBuiltins()
        val custom = categoryRepository.create("咖啡馆", "coffee", "#0EA5E9")
        categoryRepository.updateFieldSchema(
            custom.id,
            listOf(
                FieldDef("price", "人均价格", FieldType.MONEY),
                FieldDef("wifi", "有 WiFi", FieldType.TEXT),
            ),
        )

        // 一个点位只填了 price 和别的通用 key
        placeDao.insert(
            TestDb.place("p1", "楼上咖啡", custom.id, fieldValues = """{"price":32.0,"user_note":"记得带书"}"""),
        )
        placeDao.insert(TestDb.place("p2", "无字段值的店", custom.id))

        categoryRepository.deleteCustom(custom.id)

        assertNull(categoryDao.getById(custom.id))
        val migrated = placeDao.getById("p1")!!
        assertEquals(BuiltinIds.OTHER, migrated.categoryId)
        // 该分类模板的 key 被清理，其它 key 保留（§5.3 删除语义表）
        val values = com.visualzyzy.chuxingdazi.data.model.FieldValuesCodec.decode(migrated.fieldValues)
        assertTrue(!values.containsKey("price"))
        assertEquals("\"记得带书\"", values["user_note"].toString())
        // 无 field_values 的点位也正常迁移
        assertEquals(BuiltinIds.OTHER, placeDao.getById("p2")!!.categoryId)
        assertEquals(2, placeDao.countByCategory(BuiltinIds.OTHER))
    }

    @Test
    fun `内置分类不可删除`() = runTest {
        categoryRepository.seedBuiltins()
        val result = runCatching { categoryRepository.deleteCustom(BuiltinIds.FOOD) }
        assertTrue(result.exceptionOrNull() is IllegalStateException)
        assertNotNull(categoryDao.getById(BuiltinIds.FOOD))
    }

    @Test
    fun `分类带点位数由一条查询取回，顺序与逐个读取一致`() = runTest {
        categoryRepository.seedBuiltins()
        val custom = categoryRepository.create("咖啡馆", "coffee", "#0EA5E9")
        repeat(3) { placeDao.insert(TestDb.place("food-$it", "小吃 $it", BuiltinIds.FOOD)) }
        placeDao.insert(TestDb.place("coffee-0", "咖啡", custom.id))

        val rows = categoryRepository.getAllWithPlaceCount()

        assertEquals(categoryRepository.getAll().map { it.id }, rows.map { it.category.id })
        val counts = rows.associate { it.category.id to it.placeCount }
        assertEquals(3, counts[BuiltinIds.FOOD])
        assertEquals(1, counts[custom.id])
        assertEquals(0, counts[BuiltinIds.OTHER])
    }

    @Test
    fun `清单成员判断按点位与清单定位`() = runTest {
        val listRepository = com.visualzyzy.chuxingdazi.data.repo.ListRepositoryImpl(db, db.listDao(), db.placeListDao())
        val list = listRepository.create("杭州必吃", null)
        val other = listRepository.create("苏州", null)
        placeDao.insert(TestDb.place("p1", "楼外楼"))
        listRepository.addPlace("p1", list.id)

        assertTrue(listRepository.isPlaceInList("p1", list.id))
        assertFalse(listRepository.isPlaceInList("p1", other.id))
        assertFalse(listRepository.isPlaceInList("ghost", list.id))

        listRepository.removePlace("p1", list.id)
        assertFalse(listRepository.isPlaceInList("p1", list.id))
    }

    @Test
    fun `清单名唯一且删清单不删点位`() = runTest {
        val listRepository = com.visualzyzy.chuxingdazi.data.repo.ListRepositoryImpl(db, db.listDao(), db.placeListDao())
        val list = listRepository.create("杭州必吃", "#F97316")
        assertTrue(
            runCatching { listRepository.create("杭州必吃", null) }
                .exceptionOrNull() is NameConflictException,
        )

        placeDao.insert(TestDb.place("p1", "楼外楼"))
        listRepository.addPlace("p1", list.id)
        assertEquals(1, listRepository.placesInList(list.id).size)

        listRepository.delete(list.id)
        assertNull(listRepository.getById(list.id))
        // 点位本身还在（§5.3：删清单只删 place_list 关系）
        assertNotNull(placeDao.getById("p1"))
        assertEquals(0, db.placeListDao().countInList(list.id))
    }

    @Test
    fun `清理被删字段值时点位版本按单调规则推进`() = runTest {
        categoryRepository.seedBuiltins()
        val custom = categoryRepository.create("咖啡馆", "coffee", "#0EA5E9")
        categoryRepository.updateFieldSchema(
            custom.id,
            listOf(
                FieldDef("keep", "保留", FieldType.TEXT),
                FieldDef("drop", "待删", FieldType.TEXT),
            ),
        )
        val future = System.currentTimeMillis() + 86_400_000L
        placeDao.insert(
            TestDb.place("p1", "楼上咖啡", custom.id, fieldValues = """{"keep":"a","drop":"b"}""")
                .copy(updatedAt = future),
        )

        categoryRepository.updateTemplateSchema(custom.id, listOf(FieldDef("keep", "保留", FieldType.TEXT)))

        val after = placeDao.getById("p1")!!
        assertFalse(com.visualzyzy.chuxingdazi.data.model.FieldValuesCodec.decode(after.fieldValues).containsKey("drop"))
        assertEquals(future + 1, after.updatedAt)
    }

    @Test
    fun `删除自定义分类迁移点位版本按单调规则推进`() = runTest {
        categoryRepository.seedBuiltins()
        val custom = categoryRepository.create("咖啡馆", "coffee", "#0EA5E9")
        categoryRepository.updateFieldSchema(
            custom.id,
            listOf(FieldDef("price", "人均价格", FieldType.MONEY)),
        )
        val future = System.currentTimeMillis() + 86_400_000L
        placeDao.insert(
            TestDb.place("p1", "楼上咖啡", custom.id, fieldValues = """{"price":32.0}""")
                .copy(updatedAt = future),
        )

        categoryRepository.deleteCustom(custom.id)

        val after = placeDao.getById("p1")!!
        assertEquals(BuiltinIds.OTHER, after.categoryId)
        assertEquals(future + 1, after.updatedAt)
    }

    @Test
    fun `更新模板时分类自身版本按单调规则推进`() = runTest {
        categoryRepository.seedBuiltins()
        val custom = categoryRepository.create("咖啡馆", "coffee", "#0EA5E9")
        val future = System.currentTimeMillis() + 86_400_000L
        categoryDao.update(custom.copy(updatedAt = future))

        categoryRepository.updateTemplateSchema(custom.id, listOf(FieldDef("keep", "保留", FieldType.TEXT)))

        assertEquals(future + 1, categoryDao.getById(custom.id)!!.updatedAt)
    }

    @Test
    fun `影响快照只反映待删字段值，忽略无关字段与无关版本`() = runTest {
        categoryRepository.seedBuiltins()
        val custom = categoryRepository.create("咖啡馆", "coffee", "#0EA5E9")
        categoryRepository.updateFieldSchema(
            custom.id,
            listOf(
                FieldDef("keep", "保留", FieldType.TEXT),
                FieldDef("other", "无关", FieldType.TEXT),
                FieldDef("drop", "待删", FieldType.TEXT),
            ),
        )
        placeDao.insert(
            TestDb.place("p1", "A", custom.id, fieldValues = """{"keep":"a","drop":"x"}""")
                .copy(updatedAt = 100),
        )
        placeDao.insert(
            TestDb.place("p2", "B", custom.id, fieldValues = """{"keep":"b"}""")
                .copy(updatedAt = 100),
        )
        val before = categoryRepository.fieldValuesImpactSnapshot(custom.id, setOf("drop"))
        assertEquals(1, before.placeCount)
        assertEquals(1, before.droppedValueCount)

        // 无关字段值与 updatedAt 变化、新增不含待删字段的点位：快照不变。
        placeDao.update(
            placeDao.getById("p1")!!.copy(
                fieldValues = """{"keep":"changed","other":"new","drop":"x"}""",
                updatedAt = 9_999,
            ),
        )
        placeDao.update(
            placeDao.getById("p2")!!.copy(updatedAt = 9_999),
        )
        placeDao.insert(TestDb.place("p3", "C", custom.id, fieldValues = """{"keep":"c"}"""))
        val unrelatedChanged = categoryRepository.fieldValuesImpactSnapshot(custom.id, setOf("drop"))
        assertEquals(before, unrelatedChanged)

        // 待删字段值内容变化：摘要变化、计数不变。
        placeDao.update(
            placeDao.getById("p1")!!.copy(fieldValues = """{"keep":"changed","drop":"mutated"}"""),
        )
        val valueChanged = categoryRepository.fieldValuesImpactSnapshot(custom.id, setOf("drop"))
        assertEquals(1, valueChanged.droppedValueCount)
        assertTrue(valueChanged.digest != unrelatedChanged.digest)

        // 新增带待删字段值的点位：影响数量与摘要都变化。
        placeDao.insert(TestDb.place("p4", "D", custom.id, fieldValues = """{"drop":"y"}"""))
        val added = categoryRepository.fieldValuesImpactSnapshot(custom.id, setOf("drop"))
        assertEquals(2, added.placeCount)
        assertEquals(2, added.droppedValueCount)
        assertTrue(added.digest != valueChanged.digest)
    }
}
