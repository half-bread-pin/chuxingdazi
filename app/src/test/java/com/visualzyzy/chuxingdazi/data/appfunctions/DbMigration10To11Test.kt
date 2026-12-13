package com.visualzyzy.chuxingdazi.data.appfunctions

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.visualzyzy.chuxingdazi.data.db.ChuxingdaziDatabase
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

/**
 * v10 → v11 迁移：用导出的 v10 schema 建真实库并写入点位/清单/行程/安排/物资，
 * 再按生产配置打开 Room，验证业务数据无损、新账本表可读写。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class DbMigration10To11Test {

    private lateinit var context: Context
    private lateinit var dbName: String
    private var db: ChuxingdaziDatabase? = null

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        dbName = "migration-10-11-${System.nanoTime()}.db"
    }

    @After
    fun tearDown() {
        db?.close()
        deleteDbFiles(dbName)
    }

    @Test
    fun `v10 真实业务数据迁移到 v11 且账本可写`() = runBlocking {
        createV10DatabaseWithBusinessData()

        val room = Room.databaseBuilder(context, ChuxingdaziDatabase::class.java, dbName)
            .addMigrations(ChuxingdaziDatabase.MIGRATION_10_11)
            .allowMainThreadQueries()
            .build()
        db = room
        // 强制打开并触发 onUpgrade。
        assertEquals(11, room.openHelper.writableDatabase.version)

        // 点位：名称/坐标/备注/字段/自定义 schema/到访时间全部保留。
        val places = room.placeDao().getAll().sortedBy { it.id }
        assertEquals(2, places.size)
        val westLake = room.placeDao().getById("p1")!!
        assertEquals("西湖", westLake.name)
        assertEquals("杭州西湖", westLake.address)
        assertEquals(30.25, westLake.lat, 0.0)
        assertEquals(120.15, westLake.lng, 0.0)
        assertEquals("sight", westLake.categoryId)
        assertEquals("备注", westLake.note)
        assertEquals("""{"openHours":"08:00-18:00"}""", westLake.fieldValues)
        assertEquals("""[{"key":"p_1","label":"门票","type":"TEXT"}]""", westLake.customSchema)
        assertEquals(true, westLake.visited)
        assertEquals(1_700_000_000_000L, westLake.visitedAt)
        assertEquals("浙江", westLake.province)
        assertEquals("杭州", westLake.city)

        // 清单与关系。
        assertEquals("周末", room.listDao().getById("l1")!!.name)
        assertEquals("#FF8800", room.listDao().getById("l1")!!.color)
        assertEquals(listOf("p1"), room.placeListDao().placesInList("l1").map { it.place.id })

        // 行程与行程成员。
        val trip = room.tripDao().getById("t1")!!
        assertEquals("杭州行", trip.name)
        assertEquals("2026-12-13", trip.startDate)
        assertEquals("2026-12-15", trip.endDate)
        assertEquals(setOf("p1", "p2"), room.tripPlaceDao().allForBackup().map { it.placeId }.toSet())

        // 安排段。
        val schedule = room.scheduleDao().getById("s1")!!
        assertEquals("t1", schedule.tripId)
        assertEquals("p1", schedule.placeId)
        assertEquals("2026-12-13", schedule.planDate)
        assertEquals(540, schedule.startMin)
        assertEquals(600, schedule.endMin)
        assertEquals(3, schedule.sortHint)

        // 物资。
        val packing = room.packingDao().allForBackup().single()
        assertEquals("t1", packing.tripId)
        assertEquals("充电器", packing.name)
        assertTrue(packing.isDone)
        assertEquals(0, packing.sortOrder)

        // 新表：写入/查询/计数。
        val ledgerDao = room.appFunctionRequestLedgerDao()
        ledgerDao.insert(
            com.visualzyzy.chuxingdazi.data.db.entity.AppFunctionRequestLedgerEntity(
                id = "ledger-1",
                functionName = "addPlace",
                requestId = "req-migrated",
                paramsDigest = "a".repeat(64),
                resultJson = """{"placeId":"p1"}""",
                createdAt = 1_700_000_100_000L,
            ),
        )
        val row = ledgerDao.find("addPlace", "req-migrated")
        assertNotNull(row)
        assertEquals("""{"placeId":"p1"}""", row!!.resultJson)
        assertEquals(1, ledgerDao.count())
    }

    private fun createV10DatabaseWithBusinessData() {
        val dbFile = context.getDatabasePath(dbName)
        dbFile.parentFile?.mkdirs()
        deleteDbFiles(dbName)
        val sqlite = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
        try {
            applyV10Schema(sqlite)

            sqlite.execSQL(
                "INSERT INTO category (id,name,icon_key,color,sort_index,is_builtin,field_schema,created_at,updated_at) " +
                    "VALUES (?,?,?,?,?,?,?,?,?)",
                arrayOf("sight", "景点", "travel_mountain", "#4CAF50", 0, 1, "[]", 1_600_000_000_000L, 1_600_000_000_000L),
            )
            sqlite.execSQL(
                "INSERT INTO category (id,name,icon_key,color,sort_index,is_builtin,field_schema,created_at,updated_at) " +
                    "VALUES (?,?,?,?,?,?,?,?,?)",
                arrayOf("food", "美食", "food_utensils", "#FF5722", 1, 1, "[]", 1_600_000_000_000L, 1_600_000_000_000L),
            )

            sqlite.execSQL(
                "INSERT INTO list (id,name,color,sort_index,created_at,updated_at) VALUES (?,?,?,?,?,?)",
                arrayOf("l1", "周末", "#FF8800", 0, 1_600_000_000_000L, 1_600_000_000_000L),
            )

            sqlite.execSQL(
                "INSERT INTO place (id,name,address,lat,lng,category_id,icon_key,color,note,field_values,custom_schema,source,poi_uid,province,city,visited,visited_at,created_at,updated_at) " +
                    "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                arrayOf(
                    "p1", "西湖", "杭州西湖", 30.25, 120.15, "sight", null, null, "备注",
                    """{"openHours":"08:00-18:00"}""", """[{"key":"p_1","label":"门票","type":"TEXT"}]""",
                    "SEARCH", "poi-1", "浙江", "杭州", 1, 1_700_000_000_000L,
                    1_600_000_000_000L, 1_600_000_100_000L,
                ),
            )
            sqlite.execSQL(
                "INSERT INTO place (id,name,address,lat,lng,category_id,icon_key,color,note,field_values,custom_schema,source,poi_uid,province,city,visited,visited_at,created_at,updated_at) " +
                    "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                arrayOf(
                    "p2", "灵隐寺", null, 30.24, 120.10, "food", null, null, null,
                    "{}", "[]", "MANUAL", null, "浙江", "杭州", 0, null,
                    1_600_000_000_000L, 1_600_000_000_000L,
                ),
            )

            sqlite.execSQL(
                "INSERT INTO place_list (place_id,list_id,added_at) VALUES (?,?,?)",
                arrayOf("p1", "l1", 1_600_000_000_000L),
            )

            sqlite.execSQL(
                "INSERT INTO trip (id,name,start_date,end_date,created_at,updated_at) VALUES (?,?,?,?,?,?)",
                arrayOf("t1", "杭州行", "2026-12-13", "2026-12-15", 1_600_000_000_000L, 1_600_000_000_000L),
            )
            sqlite.execSQL(
                "INSERT INTO trip_place (trip_id,place_id,added_at) VALUES (?,?,?)",
                arrayOf("t1", "p1", 1_600_000_000_000L),
            )
            sqlite.execSQL(
                "INSERT INTO trip_place (trip_id,place_id,added_at) VALUES (?,?,?)",
                arrayOf("t1", "p2", 1_600_000_100_000L),
            )

            sqlite.execSQL(
                "INSERT INTO schedule (id,trip_id,place_id,plan_date,start_min,end_min,sort_hint,created_at,updated_at) " +
                    "VALUES (?,?,?,?,?,?,?,?,?)",
                arrayOf("s1", "t1", "p1", "2026-12-13", 540, 600, 3, 1_600_000_000_000L, 1_600_000_000_000L),
            )

            sqlite.execSQL(
                "INSERT INTO packing_item (id,trip_id,name,is_done,sort_order,created_at,updated_at) VALUES (?,?,?,?,?,?,?)",
                arrayOf("k1", "t1", "充电器", 1, 0, 1_600_000_000_000L, 1_600_000_000_000L),
            )

            sqlite.execSQL(
                "INSERT INTO traffic_leg_cache (id,from_place_id,to_place_id,mode,minutes,distance_m,created_at) VALUES (?,?,?,?,?,?,?)",
                arrayOf("leg1", "p1", "p2", "DRIVE", 12, 3400, 1_600_000_000_000L),
            )

            sqlite.execSQL(
                "INSERT INTO district (adcode,name,parentId,sortIndex) VALUES (?,?,?,?)",
                arrayOf(330100, "杭州市", 330000, 0),
            )

            sqlite.version = 10
        } finally {
            sqlite.close()
        }
    }

    private fun applyV10Schema(sqlite: SQLiteDatabase) {
        val schema = readSchema(10)
        val database = schema["database"]!!.jsonObject
        val entities = database["entities"]!!.jsonArray
        for (entity in entities) {
            val obj = entity.jsonObject
            val table = obj["tableName"]!!.jsonPrimitive.content
            sqlite.execSQL(obj["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", table))
            obj["indices"]?.jsonArray?.forEach { index ->
                val createSql = index.jsonObject["createSql"]!!.jsonPrimitive.content
                sqlite.execSQL(createSql.replace("\${TABLE_NAME}", table))
            }
        }
    }

    private fun readSchema(version: Int): kotlinx.serialization.json.JsonObject {
        val relative = "schemas/com.visualzyzy.chuxingdazi.data.db.ChuxingdaziDatabase/$version.json"
        val candidates = listOf(
            File(relative),
            File("app/$relative"),
            File(System.getProperty("user.dir") ?: ".", relative),
            File(System.getProperty("user.dir") ?: ".", "app/$relative"),
        )
        val file = candidates.firstOrNull { it.isFile }
            ?: error("找不到 Room schema $version.json，候选：${candidates.joinToString { it.absolutePath }}")
        return Json.parseToJsonElement(file.readText(Charsets.UTF_8)).jsonObject
    }

    private fun deleteDbFiles(name: String) {
        val path = context.getDatabasePath(name)
        listOf(path, File("${path.path}-wal"), File("${path.path}-shm"), File("${path.path}-journal"))
            .forEach { if (it.exists()) it.delete() }
    }
}
