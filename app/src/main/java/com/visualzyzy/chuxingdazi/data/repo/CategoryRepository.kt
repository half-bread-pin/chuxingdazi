package com.visualzyzy.chuxingdazi.data.repo

import android.database.sqlite.SQLiteConstraintException
import androidx.room.withTransaction
import com.visualzyzy.chuxingdazi.data.db.ChuxingdaziDatabase
import com.visualzyzy.chuxingdazi.data.db.dao.CategoryCountRow
import com.visualzyzy.chuxingdazi.data.db.dao.CategoryDao
import com.visualzyzy.chuxingdazi.data.db.dao.PlaceDao
import com.visualzyzy.chuxingdazi.data.db.entity.CategoryEntity
import com.visualzyzy.chuxingdazi.data.db.entity.PlaceEntity
import com.visualzyzy.chuxingdazi.data.model.FieldDef
import com.visualzyzy.chuxingdazi.data.model.FieldSchemaCodec
import com.visualzyzy.chuxingdazi.data.model.FieldType
import com.visualzyzy.chuxingdazi.data.model.FieldValuesCodec
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/** UNIQUE(name) 冲突（新建/改名，含内置分类名，§14.1 #33）。 */
class NameConflictException(message: String) : Exception(message)

class CategoryTemplateException(message: String) : IllegalArgumentException(message)

internal fun validateCategorySchema(oldSchema: List<FieldDef>, schema: List<FieldDef>) {
    val oldTypes = oldSchema.associate { it.key to it.type }
    val keys = HashSet<String>()
    val textTypes = setOf(FieldType.TEXT, FieldType.LONG_TEXT, FieldType.TEL, FieldType.URL)
    for (field in schema) {
        val key = field.key
        val oldType = oldTypes[key]
        if (!keys.add(key)) throw CategoryTemplateException("模板字段键重复：$key")
        if (oldType == null && FieldSchemaCodec.isPlaceCustomFieldKey(key)) {
            throw CategoryTemplateException("字段键 $key 的 p_ 前缀保留给点位自定义字段")
        }
        if (oldType != null && oldType != field.type && !(oldType in textTypes && field.type in textTypes)) {
            throw CategoryTemplateException("字段键 $key 不能从 ${oldType.name} 改为 ${field.type.name}，请使用新键")
        }
    }
}

internal fun requireNoTemplateFieldOverlap(templateKeys: Set<String>, customKeys: Set<String>) {
    val overlap = customKeys.firstOrNull { it in templateKeys } ?: return
    throw CategoryTemplateException("模板字段键 $overlap 与点位自定义字段冲突，请更换字段键或分类")
}

private fun PlaceEntity.customFieldKeys(): Set<String> =
    FieldSchemaCodec.decode(customSchema).mapTo(HashSet()) { it.key }

/**
 * 仍有占位点使用该分类，拒绝删除。
 *
 * @property placesInUse 当前使用该分类的点位数
 */
class CategoryInUseException(val placesInUse: Int) :
    Exception("分类仍有 $placesInUse 个点位在使用，请先改用其它分类")

/**
 * `updateCategory` 的字段值影响快照：只覆盖待删除字段（removedKeys）实际存在的值与数量。
 *
 * [placeCount] 是实际含待删字段值的点位数，[droppedValueCount] 是待清理值总数，
 * [digest] 是含待删字段值的点位按 id 排序后「点位 id + 待删字段键值」的确定性摘要；
 * 无关字段、无关版本与不含待删字段值的点位都不参与。
 */
data class CategoryFieldImpactSnapshot(
    val placeCount: Int,
    val droppedValueCount: Int,
    val digest: Long,
)

interface CategoryRepository {
    fun observeAll(): Flow<List<CategoryEntity>>
    suspend fun getAll(): List<CategoryEntity>

    /** 全部分类及各自的点位数，一条 SQL 取回（AppFunctions `getCategories`）。 */
    suspend fun getAllWithPlaceCount(): List<CategoryCountRow>
    suspend fun getById(id: String): CategoryEntity?

    /** 名称实时查重（S09 编辑面板；excludeId = 编辑自身时排除）。 */
    suspend fun isNameTaken(name: String, excludeId: String? = null): Boolean

    /** 首启种子：幂等，已存在的不覆盖（§5.4）。 */
    suspend fun seedBuiltins()

    /**
     * 新建自定义分类。
     *
     * @param schema 初始字段模板；省略为空模板。[List] 原样编码进 field_schema
     * @throws NameConflictException 名称与已有分类（含内置）重复
     */
    suspend fun create(
        name: String,
        iconKey: String,
        color: String,
        schema: List<FieldDef> = emptyList(),
    ): CategoryEntity

    /** @throws NameConflictException 新名称与其它分类重复（编辑自身除外） */
    suspend fun rename(id: String, newName: String)

    suspend fun updateAppearance(id: String, iconKey: String, color: String)
    suspend fun updateFieldSchema(id: String, schema: List<FieldDef>)

    /**
     * 更新分类模板字段（§3.4）：单事务内更新 field_schema，
     * 并清理该分类**所有点位** field_values 里「被删字段」的值（孤儿值清理，与
     * deleteCustom 的清理同款语义）。新增字段不动已有值。
     */
    suspend fun updateTemplateSchema(id: String, schema: List<FieldDef>)

    /**
     * 删自定义分类（§5.2 / §5.3 删除语义）：单事务内把名下点位迁到 other
     * 并**同时清理这些点位 field_values 里属于该分类模板的 key**，然后删分类。
     * @throws IllegalStateException 内置分类不可删除
     */
    suspend fun deleteCustom(id: String, expectedUpdatedAt: Long? = null)

    /** deleteCategory 的只读影响：当前使用该分类的点位数。不写库。 */
    suspend fun categoryDeleteImpact(categoryId: String): Int

    /** updateCategory 的只读影响：该分类下的点位数（与 [categoryDeleteImpact] 同源计数）。 */
    suspend fun categoryPlaceCount(categoryId: String): Int

    /**
     * `updateCategory` 预览/确认的影响快照：不写库，只读取该分类点位中属于 [removedKeys]
     * 的实际值与数量，按点位 id 排序生成确定性摘要。
     */
    suspend fun fieldValuesImpactSnapshot(
        categoryId: String,
        removedKeys: Set<String>,
        introducedKeys: Set<String> = emptySet(),
    ): CategoryFieldImpactSnapshot

    /**
     * 带版本守卫的分类更新（`updateCategory` 的写路径）：单事务内版本比对 → 名称查重 →
     * 复核字段值影响快照（传入 [expectedImpact] 时）→ 更新名称/图标/颜色/模板，模板变化时
     * 清理孤儿值（与 [updateTemplateSchema] 同款语义）。
     *
     * 传入 null 的字段保持原值；`schema` 为 null 表示不改模板。
     *
     * @param expectedImpact 确认时使用的字段值影响快照；与事务内当前快照不一致时抛
     *   [VersionConflictException] 且不执行清理
     * @throws IllegalArgumentException 分类不存在
     * @throws VersionConflictException 分类版本或字段值影响快照不一致
     * @throws NameConflictException 新名称与其它分类重复
     */
    suspend fun updateCategoryVersioned(
        categoryId: String,
        expectedUpdatedAt: Long,
        name: String?,
        iconKey: String?,
        color: String?,
        schema: List<FieldDef>?,
        expectedImpact: CategoryFieldImpactSnapshot? = null,
    )

    /**
     * 带版本守卫的删自定义分类：同一事务内版本比对、内置校验、占用校验 → 删分类。
     *
     * 与 [deleteCustom] 不同：**不把点位迁到 other**；仍有占位点使用 → [CategoryInUseException]。
     *
     * @throws IllegalStateException 内置分类不可删除
     * @throws CategoryInUseException 仍有占位点使用该分类
     * @throws VersionConflictException 分类版本不一致
     */
    suspend fun categoryDeleteVersioned(categoryId: String, expectedUpdatedAt: Long)
}

@Singleton
class CategoryRepositoryImpl @Inject constructor(
    private val db: ChuxingdaziDatabase,
    private val categoryDao: CategoryDao,
    private val placeDao: PlaceDao,
) : CategoryRepository {

    override fun observeAll(): Flow<List<CategoryEntity>> = categoryDao.observeAll()

    override suspend fun getAll(): List<CategoryEntity> = categoryDao.getAll()

    override suspend fun getAllWithPlaceCount(): List<CategoryCountRow> = categoryDao.allWithPlaceCount()

    override suspend fun getById(id: String): CategoryEntity? = categoryDao.getById(id)

    override suspend fun isNameTaken(name: String, excludeId: String?): Boolean {
        val found = categoryDao.findByName(name.trim()) ?: return false
        return found.id != excludeId
    }

    override suspend fun seedBuiltins() {
        categoryDao.insertIgnore(BuiltinCategories.entities(System.currentTimeMillis()))
    }

    override suspend fun create(
        name: String,
        iconKey: String,
        color: String,
        schema: List<FieldDef>,
    ): CategoryEntity {
        validateCategorySchema(emptyList(), schema)
        val now = System.currentTimeMillis()
        val entity = CategoryEntity(
            id = java.util.UUID.randomUUID().toString(),
            name = name.trim(),
            iconKey = iconKey,
            color = color,
            sortIndex = 0,
            isBuiltin = false,
            fieldSchema = FieldSchemaCodec.encode(schema),
            createdAt = now,
            updatedAt = now,
        )
        return try {
            categoryDao.insert(entity)
            entity
        } catch (e: SQLiteConstraintException) {
            throw NameConflictException("已有同名分类：${entity.name}")
        }
    }

    override suspend fun rename(id: String, newName: String) {
        db.withTransaction {
            val current = categoryDao.getById(id) ?: return@withTransaction
            writeCategory(current, name = newName.trim())
        }
    }

    override suspend fun updateAppearance(id: String, iconKey: String, color: String) {
        db.withTransaction {
            val current = categoryDao.getById(id) ?: return@withTransaction
            writeCategory(current, iconKey = iconKey, color = color)
        }
    }

    override suspend fun updateFieldSchema(id: String, schema: List<FieldDef>) {
        updateTemplateSchema(id, schema)
    }

    override suspend fun updateTemplateSchema(id: String, schema: List<FieldDef>) {
        db.withTransaction {
            val current = categoryDao.getById(id) ?: return@withTransaction
            writeCategory(current, schema = schema)
        }
    }

    override suspend fun deleteCustom(id: String, expectedUpdatedAt: Long?) {
        expectedUpdatedAt?.let(Versioning::requireExpected)
        db.withTransaction {
            val fresh = categoryDao.getById(id)
            if (fresh == null) {
                if (expectedUpdatedAt != null) throw IllegalArgumentException("分类不存在")
                return@withTransaction
            }
            check(!fresh.isBuiltin) { "内置分类不可删除" }
            if (expectedUpdatedAt != null && fresh.updatedAt != expectedUpdatedAt) {
                throw VersionConflictException(expectedUpdatedAt, fresh.updatedAt)
            }

            val now = System.currentTimeMillis()
            val schemaKeys = FieldSchemaCodec.decode(fresh.fieldSchema).map { it.key }.toSet()
            val otherKeys = FieldSchemaCodec.decode(categoryDao.getById(BuiltinIds.OTHER)?.fieldSchema ?: "[]")
                .map { it.key }.toSet()
            // 迁移点位到 other 的同时清理该分类模板的孤儿值（§5.3 删除语义表）
            for (place in placeDao.getByCategory(id)) {
                val customKeys = place.customFieldKeys()
                requireNoTemplateFieldOverlap(otherKeys, customKeys)
                placeDao.update(
                    place.copy(
                        categoryId = BuiltinIds.OTHER,
                        fieldValues = removeFieldValues(place, schemaKeys - customKeys),
                        updatedAt = Versioning.next(now, place.updatedAt),
                    ),
                )
            }
            categoryDao.delete(fresh)
        }
    }

    override suspend fun categoryDeleteImpact(categoryId: String): Int =
        placeDao.countByCategory(categoryId)

    override suspend fun categoryPlaceCount(categoryId: String): Int =
        placeDao.countByCategory(categoryId)

    override suspend fun fieldValuesImpactSnapshot(
        categoryId: String,
        removedKeys: Set<String>,
        introducedKeys: Set<String>,
    ): CategoryFieldImpactSnapshot {
        val places = if (removedKeys.isEmpty() && introducedKeys.isEmpty()) emptyList()
            else placeDao.getByCategory(categoryId)
        // 逐条解码字段 JSON 与摘要计算是纯计算，放到计算线程，不占调用方线程。
        return withContext(Dispatchers.Default) {
            validateIntroducedKeys(places, introducedKeys)
            impactSnapshotOf(places, removedKeys)
        }
    }

    override suspend fun updateCategoryVersioned(
        categoryId: String,
        expectedUpdatedAt: Long,
        name: String?,
        iconKey: String?,
        color: String?,
        schema: List<FieldDef>?,
        expectedImpact: CategoryFieldImpactSnapshot?,
    ) {
        Versioning.requireExpected(expectedUpdatedAt)
        db.withTransaction {
            val current = categoryDao.getById(categoryId)
                ?: throw IllegalArgumentException("分类不存在")
            if (current.updatedAt != expectedUpdatedAt) {
                throw VersionConflictException(expectedUpdatedAt, current.updatedAt)
            }
            writeCategory(current, name, iconKey, color, schema, expectedImpact)
        }
    }

    private suspend fun writeCategory(
        current: CategoryEntity,
        name: String? = null,
        iconKey: String? = null,
        color: String? = null,
        schema: List<FieldDef>? = null,
        expectedImpact: CategoryFieldImpactSnapshot? = null,
    ) {
        val oldSchema = FieldSchemaCodec.decode(current.fieldSchema)
        if (schema != null) validateCategorySchema(oldSchema, schema)
        val oldKeys = oldSchema.mapTo(HashSet()) { it.key }
        val newKeys = schema?.mapTo(HashSet()) { it.key } ?: oldKeys
        val removedKeys = oldKeys - newKeys
        val introducedKeys = newKeys - oldKeys
        val places = if (removedKeys.isEmpty() && introducedKeys.isEmpty()) emptyList()
            else placeDao.getByCategory(current.id)
        validateIntroducedKeys(places, introducedKeys)
        if (expectedImpact != null && impactSnapshotOf(places, removedKeys) != expectedImpact) {
            throw VersionConflictException(current.updatedAt, current.updatedAt)
        }
        val targetName = name ?: current.name
        if (targetName != current.name) {
            val duplicate = categoryDao.findByName(targetName)
            if (duplicate != null && duplicate.id != current.id) {
                throw NameConflictException("已有同名分类：$targetName")
            }
        }
        val target = current.copy(
            name = targetName,
            iconKey = iconKey ?: current.iconKey,
            color = color ?: current.color,
            fieldSchema = schema?.takeIf { it != oldSchema }?.let(FieldSchemaCodec::encode)
                ?: current.fieldSchema,
        )
        if (target == current) return
        val updatedAt = Versioning.next(System.currentTimeMillis(), current.updatedAt)
        try {
            categoryDao.update(target.copy(updatedAt = updatedAt))
        } catch (constraint: SQLiteConstraintException) {
            throw NameConflictException("已有同名分类：$targetName")
        }
        cleanRemovedFieldValues(places, removedKeys, updatedAt)
    }

    private fun validateIntroducedKeys(places: List<PlaceEntity>, introducedKeys: Set<String>) {
        if (introducedKeys.isEmpty()) return
        for (place in places) requireNoTemplateFieldOverlap(introducedKeys, place.customFieldKeys())
    }

    /**
     * 按点位 id 排序计算字段值影响快照：只收集属于 [removedKeys] 且实际存在的键值，
     * 不纳入无关字段、无关 updatedAt 与不含待删字段值的点位。
     */
    private fun impactSnapshotOf(
        places: List<PlaceEntity>,
        removedKeys: Set<String>,
    ): CategoryFieldImpactSnapshot {
        if (removedKeys.isEmpty()) {
            return CategoryFieldImpactSnapshot(
                placeCount = 0,
                droppedValueCount = 0,
                digest = stableHash(""),
            )
        }
        val sortedKeys = removedKeys.sorted()
        var affectedPlaces = 0
        var dropped = 0
        val canonical = StringBuilder()
        for (place in places.sortedBy { it.id }) {
            val values = FieldValuesCodec.decode(place.fieldValues)
            val customKeys = place.customFieldKeys()
            val presentKeys = sortedKeys.filter { it in values && it !in customKeys }
            if (presentKeys.isEmpty()) continue
            affectedPlaces += 1
            dropped += presentKeys.size
            canonical.append(place.id.length).append(':').append(place.id)
            for (key in presentKeys) {
                val value = values.getValue(key).toString()
                canonical.append('|').append(key.length).append(':').append(key)
                    .append('=').append(value.length).append(':').append(value)
            }
            canonical.append('\n')
        }
        return CategoryFieldImpactSnapshot(
            placeCount = affectedPlaces,
            droppedValueCount = dropped,
            digest = stableHash(canonical.toString()),
        )
    }

    private fun stableHash(text: String): Long {
        val bytes = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        var value = 0L
        for (index in 0 until 8) {
            value = (value shl 8) or (bytes[index].toLong() and 0xFF)
        }
        return value
    }

    /** 只清理已删模板字段的孤儿值，共用键的值归点位自定义字段。 */
    private suspend fun cleanRemovedFieldValues(
        places: List<PlaceEntity>,
        removedKeys: Set<String>,
        now: Long,
    ) {
        if (removedKeys.isEmpty()) return
        for (place in places) {
            val cleaned = removeFieldValues(place, removedKeys - place.customFieldKeys())
            if (cleaned != place.fieldValues) {
                placeDao.update(
                    place.copy(
                        fieldValues = cleaned,
                        updatedAt = Versioning.next(now, place.updatedAt),
                    ),
                )
            }
        }
    }

    private fun removeFieldValues(place: PlaceEntity, keys: Set<String>): String {
        if (keys.isEmpty()) return place.fieldValues
        val values = FieldValuesCodec.decode(place.fieldValues)
        val retained = values.filterKeys { it !in keys }
        return if (retained.size == values.size) place.fieldValues else FieldValuesCodec.encode(retained)
    }

    override suspend fun categoryDeleteVersioned(categoryId: String, expectedUpdatedAt: Long) {
        Versioning.requireExpected(expectedUpdatedAt)
        db.withTransaction {
            val current = categoryDao.getById(categoryId) ?: throw IllegalArgumentException("分类不存在")
            check(!current.isBuiltin) { "内置分类不可删除" }
            if (current.updatedAt != expectedUpdatedAt) {
                throw VersionConflictException(expectedUpdatedAt, current.updatedAt)
            }
            val placesInUse = placeDao.countByCategory(categoryId)
            if (placesInUse > 0) throw CategoryInUseException(placesInUse)
            categoryDao.delete(current)
        }
    }
}
