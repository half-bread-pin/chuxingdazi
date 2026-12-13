package com.visualzyzy.chuxingdazi.data.appfunctions

import android.content.Context
import android.database.sqlite.SQLiteConstraintException
import androidx.test.core.app.ApplicationProvider
import com.visualzyzy.chuxingdazi.data.appfunctions.common.AppFunctionErrorCode
import com.visualzyzy.chuxingdazi.data.appfunctions.common.AppFunctionFailure
import com.visualzyzy.chuxingdazi.data.appfunctions.common.CanonicalParams
import com.visualzyzy.chuxingdazi.data.appfunctions.common.InstallIdentity
import com.visualzyzy.chuxingdazi.data.appfunctions.common.PurgeThrottle
import com.visualzyzy.chuxingdazi.data.appfunctions.common.RequestLedger
import com.visualzyzy.chuxingdazi.data.db.ChuxingdaziDatabase
import com.visualzyzy.chuxingdazi.data.db.TestDb
import com.visualzyzy.chuxingdazi.data.db.dao.AppFunctionRequestLedgerDao
import com.visualzyzy.chuxingdazi.data.db.entity.AppFunctionRequestLedgerEntity
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
 * 请求账本：首次写入、同参数重放、参数冲突、事务回滚、唯一索引冲突兜底（强制路径）、
 * 跨安装失效、过期清理与限频。
 * 业务写入用 place 表充当 fake 业务，验证「读账本 → 业务写 → 写账本」同一事务。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class RequestLedgerTest {

    private lateinit var db: ChuxingdaziDatabase
    private lateinit var identity: InstallIdentity
    private lateinit var ledger: RequestLedger

    private val digestA = CanonicalParams.digestOf("name" to JsonPrimitive("西湖"))
    private val digestB = CanonicalParams.digestOf("name" to JsonPrimitive("灵隐寺"))

    private val installFile: File
        get() = File(
            ApplicationProvider.getApplicationContext<Context>().cacheDir,
            "install-${System.nanoTime()}.json",
        )

    @Before
    fun setUp() {
        db = TestDb.create()
        identity = InstallIdentity.load(installFile)
        ledger = RequestLedger(db, identity)
    }

    @After
    fun tearDown() {
        TestDb.closeDb(db)
    }

    @Test
    fun `首次执行写业务与账本`() = runBlocking {
        val result = ledger.execute(
            functionName = "addPlace",
            requestId = "req-1",
            paramsDigest = digestA,
            serializer = String.serializer(),
        ) { "{\"placeId\":\"p1\"}" }

        assertFalse(result.replayed)
        assertEquals("{\"placeId\":\"p1\"}", result.value)
        assertEquals(1, db.appFunctionRequestLedgerDao().count())
        val row = db.appFunctionRequestLedgerDao().find("addPlace", "req-1")!!
        assertEquals(digestA, row.paramsDigest)
    }

    @Test
    fun `同 requestId 同参数回放且不重复写业务`() = runBlocking {
        var businessWrites = 0
        val first = ledger.execute("addPlace", "req-same", digestA, String.serializer()) {
            businessWrites++
            db.placeDao().insert(TestDb.place("p1", "西湖", lat = 30.1, lng = 120.1))
            "{\"placeId\":\"p1\"}"
        }
        assertFalse(first.replayed)

        val second = ledger.execute("addPlace", "req-same", digestA, String.serializer()) {
            businessWrites++
            "{\"placeId\":\"should-not-run\"}"
        }
        assertTrue(second.replayed)
        assertEquals("{\"placeId\":\"p1\"}", second.value)
        assertEquals(1, businessWrites)
        assertEquals(1, db.placeDao().getAll().size)
        assertEquals(1, db.appFunctionRequestLedgerDao().count())
    }

    @Test
    fun `回放时结果还原不了按 requestId 不可复用处理`() = runBlocking {
        // 首次按「升级前的结果形状」落账本；重放时换成「升级后的形状」，旧 JSON 缺必填字段。
        ledger.execute("updatePlace", "req-upgrade", digestA, LedgerOldShape.serializer()) {
            LedgerOldShape("p1")
        }

        var blockRuns = 0
        try {
            ledger.execute("updatePlace", "req-upgrade", digestA, LedgerNewShape.serializer()) {
                blockRuns++
                LedgerNewShape("p2", "新名")
            }
            fail("结果还原不了的账本行应拒绝复用 requestId")
        } catch (e: AppFunctionFailure) {
            assertEquals(AppFunctionErrorCode.INVALID_ARGUMENT, e.code)
            assertTrue(e.message!!.contains("requestId"))
        }

        assertEquals("block 不得重跑", 0, blockRuns)
        assertEquals("账本行不得删除", 1, db.appFunctionRequestLedgerDao().count())
    }

    @Test
    fun `同 requestId 不同参数拒绝`() = runBlocking {
        ledger.execute("addPlace", "req-conflict", digestA, String.serializer()) { "first" }

        try {
            ledger.execute("addPlace", "req-conflict", digestB, String.serializer()) {
                db.placeDao().insert(TestDb.place("p2", "灵隐寺", lat = 30.2, lng = 120.2))
                "second"
            }
            fail("同 requestId 不同参数应失败")
        } catch (e: AppFunctionFailure) {
            assertEquals(AppFunctionErrorCode.INVALID_ARGUMENT, e.code)
        }

        assertEquals(1, db.appFunctionRequestLedgerDao().count())
        // 冲突分支没有执行 block，也没有改动业务数据。
        assertEquals(0, db.placeDao().getAll().size)
        assertEquals(digestA, db.appFunctionRequestLedgerDao().find("addPlace", "req-conflict")!!.paramsDigest)
    }

    @Test
    fun `业务写入中途失败时业务与账本全部回滚`() = runBlocking {
        try {
            ledger.execute("addPlace", "req-rollback", digestA, String.serializer()) {
                db.placeDao().insert(TestDb.place("p1", "西湖", lat = 30.1, lng = 120.1))
                db.tripDao().insert(TestDb.trip("t1", "行程"))
                throw IllegalStateException("模拟业务校验失败")
            }
            fail("应抛出业务异常")
        } catch (e: IllegalStateException) {
            assertEquals("模拟业务校验失败", e.message)
        }

        assertEquals(0, db.placeDao().getAll().size)
        assertEquals(0, db.tripDao().getAll().size)
        assertEquals(0, db.appFunctionRequestLedgerDao().count())
    }

    @Test
    fun `唯一索引拒绝重复函数与 requestId`() = runBlocking {
        val now = System.currentTimeMillis()
        val first = AppFunctionRequestLedgerEntity("1", "addPlace", "dup", digestA, "a", now)
        db.appFunctionRequestLedgerDao().insert(first)

        try {
            db.appFunctionRequestLedgerDao().insert(
                AppFunctionRequestLedgerEntity("2", "addPlace", "dup", digestB, "b", now),
            )
            fail("唯一索引应拒绝重复 (functionName, requestId)")
        } catch (e: SQLiteConstraintException) {
            // 预期
        }
        assertEquals(1, db.appFunctionRequestLedgerDao().count())
    }

    @Test
    fun `账本占位冲突时不执行 block 并返回先到者的重放结果`() = runBlocking {
        // 先写一条格式合法的账本行，作为「并发先到者」。
        ledger.execute("addPlace", "req-race", digestA, String.serializer()) { "first" }
        val winner = db.appFunctionRequestLedgerDao().find("addPlace", "req-race")!!

        // 竞争路径：本次读账本时先到者尚不可见，占位写入时才触发唯一约束。
        val racingDao = RacingLedgerDao(winner)
        val racing = RequestLedger(db, racingDao, identity, System::currentTimeMillis)
        var blockRuns = 0
        val result = racing.execute("addPlace", "req-race", digestA, String.serializer()) {
            blockRuns++
            db.placeDao().insert(TestDb.place("p1", "西湖", lat = 30.1, lng = 120.1))
            "second"
        }

        assertTrue(result.replayed)
        assertEquals("first", result.value)
        // 占位冲突发生在 block 之前：block 不执行，也不会有业务数据。
        assertEquals(0, blockRuns)
        assertEquals(0, db.placeDao().getAll().size)
        assertEquals(1, racingDao.insertAttempts)
    }

    @Test
    fun `账本插入冲突且摘要不同时报参数冲突且不执行 block`() = runBlocking {
        ledger.execute("addPlace", "req-race-diff", digestA, String.serializer()) { "first" }
        val winner = db.appFunctionRequestLedgerDao().find("addPlace", "req-race-diff")!!

        val racing = RequestLedger(
            db,
            RacingLedgerDao(winner),
            identity,
            System::currentTimeMillis,
        )
        var blockRuns = 0
        try {
            racing.execute("addPlace", "req-race-diff", digestB, String.serializer()) {
                blockRuns++
                db.placeDao().insert(TestDb.place("p1", "西湖", lat = 30.1, lng = 120.1))
                "second"
            }
            fail("先到者摘要不同应报参数冲突")
        } catch (e: AppFunctionFailure) {
            assertEquals(AppFunctionErrorCode.INVALID_ARGUMENT, e.code)
        }
        assertEquals(0, blockRuns)
        assertEquals(0, db.placeDao().getAll().size)
    }

    @Test
    fun `兜底分支遇到无效先到者同样拒绝复用 requestId`() = runBlocking {
        // 先到者是旧格式 raw 行：真实库中保留，fake 仅在占位冲突后让它可见。
        val invalidWinner = AppFunctionRequestLedgerEntity(
            "invalid-winner", "addPlace", "req-bad-race", digestA, "{}",
            System.currentTimeMillis(),
        )
        db.appFunctionRequestLedgerDao().insert(invalidWinner)

        val racing = RequestLedger(
            db,
            RacingLedgerDao(invalidWinner),
            identity,
            System::currentTimeMillis,
        )
        var blockRuns = 0
        try {
            racing.execute("addPlace", "req-bad-race", digestA, String.serializer()) {
                blockRuns++
                db.placeDao().insert(TestDb.place("p1", "西湖", lat = 30.1, lng = 120.1))
                "second"
            }
            fail("兜底分支遇到无效先到者应拒绝复用 requestId")
        } catch (e: AppFunctionFailure) {
            assertEquals(AppFunctionErrorCode.INVALID_ARGUMENT, e.code)
            assertTrue(e.message!!.contains("requestId"))
        }

        assertEquals(0, blockRuns)
        assertEquals(0, db.placeDao().getAll().size)
        assertEquals(1, db.appFunctionRequestLedgerDao().count())
        assertEquals(
            "invalid-winner",
            db.appFunctionRequestLedgerDao().find("addPlace", "req-bad-race")!!.id,
        )
    }

    @Test
    fun `账本结果更新失败时业务写入回滚`() = runBlocking {
        val failing = UpdateFailingDao(db.appFunctionRequestLedgerDao())
        val racing = RequestLedger(db, failing, identity, System::currentTimeMillis)

        try {
            racing.execute("addPlace", "req-update-fail", digestA, String.serializer()) {
                db.placeDao().insert(TestDb.place("p1", "西湖", lat = 30.1, lng = 120.1))
                "done"
            }
            fail("结果更新失败应抛出")
        } catch (e: IllegalStateException) {
            assertEquals("模拟结果更新失败", e.message)
        }

        assertEquals(0, db.placeDao().getAll().size)
        assertEquals(0, db.appFunctionRequestLedgerDao().count())
    }

    @Test
    fun `其它安装写入的账本行拒绝复用同一 requestId`() = runBlocking {
        ledger.execute("addPlace", "req-install", digestA, String.serializer()) {
            db.placeDao().insert(TestDb.place("p1", "西湖", lat = 30.1, lng = 120.1))
            "first"
        }
        val rowBefore = db.appFunctionRequestLedgerDao().find("addPlace", "req-install")!!

        val otherIdentity = InstallIdentity.load(
            File(
                ApplicationProvider.getApplicationContext<Context>().cacheDir,
                "install-other-${System.nanoTime()}.json",
            ),
        )
        val otherLedger = RequestLedger(db, otherIdentity)

        var blockRuns = 0
        try {
            otherLedger.execute("addPlace", "req-install", digestA, String.serializer()) {
                blockRuns++
                db.placeDao().insert(TestDb.place("p2", "灵隐寺", lat = 30.2, lng = 120.2))
                "second"
            }
            fail("异安装账本行应拒绝复用 requestId")
        } catch (e: AppFunctionFailure) {
            assertEquals(AppFunctionErrorCode.INVALID_ARGUMENT, e.code)
            assertTrue(e.message!!.contains("requestId"))
        }

        assertEquals("block 不得重跑", 0, blockRuns)
        assertEquals("业务数据不得重复", 1, db.placeDao().getAll().size)
        assertEquals("账本行不得删除", 1, db.appFunctionRequestLedgerDao().count())
        assertEquals(
            rowBefore.id,
            db.appFunctionRequestLedgerDao().find("addPlace", "req-install")!!.id,
        )

        // 原安装的账本行未被破坏，仍可正常重放。
        val replay = ledger.execute("addPlace", "req-install", digestA, String.serializer()) {
            "should-not-run"
        }
        assertTrue(replay.replayed)
        assertEquals("first", replay.value)
    }

    @Test
    fun `旧格式账本行拒绝复用同一 requestId`() = runBlocking {
        db.appFunctionRequestLedgerDao().insert(
            AppFunctionRequestLedgerEntity(
                "legacy", "addPlace", "req-legacy", digestA, "{}", System.currentTimeMillis(),
            ),
        )

        var blockRuns = 0
        try {
            ledger.execute("addPlace", "req-legacy", digestA, String.serializer()) {
                blockRuns++
                db.placeDao().insert(TestDb.place("p1", "西湖", lat = 30.1, lng = 120.1))
                "second"
            }
            fail("旧格式账本行应拒绝复用 requestId")
        } catch (e: AppFunctionFailure) {
            assertEquals(AppFunctionErrorCode.INVALID_ARGUMENT, e.code)
        }
        assertEquals(0, blockRuns)
        assertEquals(0, db.placeDao().getAll().size)
        assertEquals(1, db.appFunctionRequestLedgerDao().count())
    }

    @Test
    fun `篡改信封的账本行拒绝复用同一 requestId`() = runBlocking {
        val forged = """{"version":1,"installId":"${identity.installId}",""" +
            """"mac":"${"0".repeat(64)}","resultJson":"""" + """"fake"}"""
        db.appFunctionRequestLedgerDao().insert(
            AppFunctionRequestLedgerEntity(
                "forged", "addPlace", "req-forged", digestA, forged, System.currentTimeMillis(),
            ),
        )

        var blockRuns = 0
        try {
            ledger.execute("addPlace", "req-forged", digestA, String.serializer()) {
                blockRuns++
                db.placeDao().insert(TestDb.place("p1", "西湖", lat = 30.1, lng = 120.1))
                "second"
            }
            fail("篡改信封的账本行应拒绝复用 requestId")
        } catch (e: AppFunctionFailure) {
            assertEquals(AppFunctionErrorCode.INVALID_ARGUMENT, e.code)
        }
        assertEquals(0, blockRuns)
        assertEquals(0, db.placeDao().getAll().size)
        assertEquals(1, db.appFunctionRequestLedgerDao().count())
    }

    @Test
    fun `空白 requestId 与非法摘要拒绝`() = runBlocking {
        listOf("", "   ").forEach { requestId ->
            try {
                ledger.execute("addPlace", requestId, digestA, String.serializer()) { "x" }
                fail("空白 requestId 应被拒绝")
            } catch (e: AppFunctionFailure) {
                assertEquals(AppFunctionErrorCode.INVALID_ARGUMENT, e.code)
            }
        }
        try {
            ledger.execute("addPlace", "req", "not-a-digest", String.serializer()) { "x" }
            fail("非法摘要应被拒绝")
        } catch (e: AppFunctionFailure) {
            assertEquals(AppFunctionErrorCode.INVALID_ARGUMENT, e.code)
        }
        assertEquals(0, db.appFunctionRequestLedgerDao().count())
    }

    @Test
    fun `执行路径按小时限频清理过期账本`() = runBlocking {
        var clock = 1_700_000_000_000L
        val timedLedger = RequestLedger(
            db,
            db.appFunctionRequestLedgerDao(),
            identity,
            { clock },
            purgeThrottle = PurgeThrottle(),
        )

        timedLedger.execute("addPlace", "req-t0", digestA, String.serializer()) { "t0" }
        db.appFunctionRequestLedgerDao().insert(
            AppFunctionRequestLedgerEntity(
                "old-0", "addPlace", "old-0", digestA, "{}",
                clock - RequestLedger.RETENTION_MS - 5_000,
            ),
        )

        // 距上次清理整一小时：触发清理，超期行被删；未超期的 req-t0 保留。
        clock += RequestLedger.PURGE_INTERVAL_MS
        timedLedger.execute("addPlace", "req-t1", digestB, String.serializer()) { "t1" }
        assertNull(db.appFunctionRequestLedgerDao().find("addPlace", "old-0"))
        assertNotNull(db.appFunctionRequestLedgerDao().find("addPlace", "req-t0"))
        assertNotNull(db.appFunctionRequestLedgerDao().find("addPlace", "req-t1"))

        // 再插一条超期行，但距上次清理不足一小时：限频跳过，行仍在。
        db.appFunctionRequestLedgerDao().insert(
            AppFunctionRequestLedgerEntity(
                "old-1", "addPlace", "old-1", digestA, "{}",
                clock - RequestLedger.RETENTION_MS - 5_000,
            ),
        )
        clock += RequestLedger.PURGE_INTERVAL_MS - 1
        timedLedger.execute("addPlace", "req-t2", digestB, String.serializer()) { "t2" }
        assertNotNull(db.appFunctionRequestLedgerDao().find("addPlace", "old-1"))

        // 补满限频窗口：下一次执行才清掉。
        clock += 1
        timedLedger.execute("addPlace", "req-t3", digestB, String.serializer()) { "t3" }
        assertNull(db.appFunctionRequestLedgerDao().find("addPlace", "old-1"))
        assertNotNull(db.appFunctionRequestLedgerDao().find("addPlace", "req-t2"))
    }

    @Test
    fun `限频计时在 RequestLedger 实例间共享`() = runBlocking {
        var clock = 1_700_000_000_000L
        val throttle = PurgeThrottle()
        val first = RequestLedger(
            db, db.appFunctionRequestLedgerDao(), identity, { clock },
            purgeThrottle = throttle,
        )
        val second = RequestLedger(
            db, db.appFunctionRequestLedgerDao(), identity, { clock },
            purgeThrottle = throttle,
        )

        // 第一个实例在 t0 清理一次。
        first.execute("addPlace", "req-shared-0", digestA, String.serializer()) { "s0" }
        db.appFunctionRequestLedgerDao().insert(
            AppFunctionRequestLedgerEntity(
                "shared-old", "addPlace", "shared-old", digestA, "{}",
                clock - RequestLedger.RETENTION_MS - 5_000,
            ),
        )

        // 30 分钟后换第二个实例：仍应被进程级限频挡住，不重新扫表。
        clock += 30L * 60L * 1000L
        second.execute("addPlace", "req-shared-1", digestB, String.serializer()) { "s1" }
        assertNotNull(db.appFunctionRequestLedgerDao().find("addPlace", "shared-old"))

        // 距第一次清理满一小时：再次触发清理。
        clock += 30L * 60L * 1000L
        first.execute("addPlace", "req-shared-2", digestB, String.serializer()) { "s2" }
        assertNull(db.appFunctionRequestLedgerDao().find("addPlace", "shared-old"))
    }

    @Test
    fun `清理抛异常时业务照常成功且下次重试`() = runBlocking {
        val failingDao = FailingPurgeDao()
        val timedLedger = RequestLedger(
            db, failingDao, identity, System::currentTimeMillis,
            purgeThrottle = PurgeThrottle(),
        )

        val first = timedLedger.execute("addPlace", "req-purge-fail-1", digestA, String.serializer()) {
            db.placeDao().insert(TestDb.place("p1", "西湖", lat = 30.1, lng = 120.1))
            "ok-1"
        }
        assertFalse(first.replayed)
        assertEquals("ok-1", first.value)
        assertEquals(1, db.placeDao().getAll().size)

        // 失败后计时重置：下一次执行仍会尝试清理，业务继续成功。
        val second = timedLedger.execute("addPlace", "req-purge-fail-2", digestA, String.serializer()) {
            db.placeDao().insert(TestDb.place("p2", "灵隐寺", lat = 30.2, lng = 120.2))
            "ok-2"
        }
        assertFalse(second.replayed)
        assertEquals("ok-2", second.value)
        assertEquals(2, db.placeDao().getAll().size)
        assertEquals(2, failingDao.purgeAttempts)
    }

    @Test
    fun `清理被取消时复位计时且取消向上传播`() = runBlocking {
        var clock = 1_700_000_000_000L
        val dao = CancellingPurgeDao(db.appFunctionRequestLedgerDao())
        val timedLedger = RequestLedger(
            db, dao, identity, { clock },
            purgeThrottle = PurgeThrottle(),
        )

        val first = runCatching {
            timedLedger.execute("addPlace", "req-cancel-0", digestA, String.serializer()) { "x" }
        }
        assertTrue("取消应向上传播", first.exceptionOrNull() is CancellationException)
        assertEquals(1, dao.purgeAttempts)

        // 同一时刻再次执行：若取消路径未复位计时会被限频跳过；复位后必须再次尝试清理。
        dao.cancelNext = false
        val second = timedLedger.execute("addPlace", "req-cancel-1", digestA, String.serializer()) { "y" }
        assertFalse(second.replayed)
        assertEquals(2, dao.purgeAttempts)
    }

    @Test
    fun `墙钟回拨时不会持续跳过清理`() = runBlocking {
        var clock = 1_700_000_000_000L
        val dao = CountingPurgeDao(db.appFunctionRequestLedgerDao())
        val timedLedger = RequestLedger(
            db, dao, identity, { clock },
            purgeThrottle = PurgeThrottle(),
        )

        timedLedger.execute("addPlace", "req-rb-0", digestA, String.serializer()) { "a" }
        assertEquals(1, dao.purgeAttempts)

        // 墙钟回拨 30 分钟：差值为负，不应继续跳过清理。
        clock -= 30L * 60L * 1000L
        timedLedger.execute("addPlace", "req-rb-1", digestB, String.serializer()) { "b" }
        assertEquals(2, dao.purgeAttempts)

        // 回拨后的正常推进仍按限频窗口工作。
        clock += 10L * 60L * 1000L
        timedLedger.execute("addPlace", "req-rb-2", digestB, String.serializer()) { "c" }
        assertEquals(2, dao.purgeAttempts)
    }

    /**
     * 模拟并发竞争：首次 find 看不到先到者，insert 时才触发唯一约束，之后先到者可见。
     */
    private class RacingLedgerDao(
        private val winner: AppFunctionRequestLedgerEntity,
    ) : AppFunctionRequestLedgerDao {

        var insertAttempts = 0
            private set

        private var winnerVisible = false

        override suspend fun find(
            functionName: String,
            requestId: String,
        ): AppFunctionRequestLedgerEntity? =
            if (winnerVisible &&
                winner.functionName == functionName &&
                winner.requestId == requestId
            ) {
                winner
            } else {
                null
            }

        override suspend fun count(): Int = if (winnerVisible) 1 else 0

        override suspend fun insert(entry: AppFunctionRequestLedgerEntity) {
            insertAttempts++
            if (entry.functionName == winner.functionName && entry.requestId == winner.requestId) {
                winnerVisible = true
                throw SQLiteConstraintException("UNIQUE constraint failed")
            }
        }

        override suspend fun updateResult(
            functionName: String,
            requestId: String,
            resultJson: String,
        ): Int = 1

        override suspend fun deleteOlderThan(cutoff: Long): Int = 0

        override suspend fun deleteAll() = Unit
    }

    /** 占位插入委托真实 DAO，结果更新必定失败：验证业务写入随事务回滚。 */
    private class UpdateFailingDao(
        private val delegate: AppFunctionRequestLedgerDao,
    ) : AppFunctionRequestLedgerDao {

        override suspend fun find(
            functionName: String,
            requestId: String,
        ): AppFunctionRequestLedgerEntity? = delegate.find(functionName, requestId)

        override suspend fun count(): Int = delegate.count()

        override suspend fun insert(entry: AppFunctionRequestLedgerEntity) = delegate.insert(entry)

        override suspend fun updateResult(
            functionName: String,
            requestId: String,
            resultJson: String,
        ): Int = throw IllegalStateException("模拟结果更新失败")

        override suspend fun deleteOlderThan(cutoff: Long): Int = 0

        override suspend fun deleteAll() = Unit
    }

    /** 清理首次抛取消：验证取消上抛且计时复位后下次重试。 */
    private class CancellingPurgeDao(
        private val delegate: AppFunctionRequestLedgerDao,
    ) : AppFunctionRequestLedgerDao {
        var purgeAttempts = 0
            private set
        var cancelNext = true

        override suspend fun find(
            functionName: String,
            requestId: String,
        ): AppFunctionRequestLedgerEntity? = delegate.find(functionName, requestId)

        override suspend fun count(): Int = delegate.count()

        override suspend fun insert(entry: AppFunctionRequestLedgerEntity) = delegate.insert(entry)

        override suspend fun updateResult(
            functionName: String,
            requestId: String,
            resultJson: String,
        ): Int = delegate.updateResult(functionName, requestId, resultJson)

        override suspend fun deleteOlderThan(cutoff: Long): Int {
            purgeAttempts++
            if (cancelNext) throw CancellationException("模拟清理取消")
            return delegate.deleteOlderThan(cutoff)
        }

        override suspend fun deleteAll() = delegate.deleteAll()
    }

    /** 清理计数：验证限频窗口在时钟回拨后的行为。 */
    private class CountingPurgeDao(
        private val delegate: AppFunctionRequestLedgerDao,
    ) : AppFunctionRequestLedgerDao {
        var purgeAttempts = 0
            private set

        override suspend fun find(
            functionName: String,
            requestId: String,
        ): AppFunctionRequestLedgerEntity? = delegate.find(functionName, requestId)

        override suspend fun count(): Int = delegate.count()

        override suspend fun insert(entry: AppFunctionRequestLedgerEntity) = delegate.insert(entry)

        override suspend fun updateResult(
            functionName: String,
            requestId: String,
            resultJson: String,
        ): Int = delegate.updateResult(functionName, requestId, resultJson)

        override suspend fun deleteOlderThan(cutoff: Long): Int {
            purgeAttempts++
            return delegate.deleteOlderThan(cutoff)
        }

        override suspend fun deleteAll() = delegate.deleteAll()
    }

    /** 清理必定失败：验证失败不打断业务、且计时重置后下次重试。 */
    private class FailingPurgeDao : AppFunctionRequestLedgerDao {

        var purgeAttempts = 0
            private set

        override suspend fun find(
            functionName: String,
            requestId: String,
        ): AppFunctionRequestLedgerEntity? = null

        override suspend fun count(): Int = 0

        override suspend fun insert(entry: AppFunctionRequestLedgerEntity) = Unit

        override suspend fun updateResult(
            functionName: String,
            requestId: String,
            resultJson: String,
        ): Int = 1

        override suspend fun deleteOlderThan(cutoff: Long): Int {
            purgeAttempts++
            throw IllegalStateException("模拟清理失败")
        }

        override suspend fun deleteAll() = Unit
    }
}

/** 升级前的结果形状：只有 placeId。 */
@Serializable
private data class LedgerOldShape(val placeId: String)

/** 升级后的结果形状：多一个无默认值的必填字段，旧 JSON 还原不了。 */
@Serializable
private data class LedgerNewShape(val placeId: String, val name: String)
