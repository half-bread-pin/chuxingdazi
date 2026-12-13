package com.visualzyzy.chuxingdazi.data.appfunctions.common

import android.database.sqlite.SQLiteConstraintException
import androidx.room.withTransaction
import com.visualzyzy.chuxingdazi.data.db.ChuxingdaziDatabase
import com.visualzyzy.chuxingdazi.data.db.dao.AppFunctionRequestLedgerDao
import com.visualzyzy.chuxingdazi.data.db.entity.AppFunctionRequestLedgerEntity
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/** 账本执行结果：`replayed=true` 表示本次没有写业务，只回放了首次结果。 */
data class LedgerResult<out T>(
    val value: T,
    val replayed: Boolean,
)

/**
 * 账本行内的结果信封：把首次结果绑定到写入它的那次安装。
 *
 * - [installId] 与 [mac] 由 [InstallIdentity] 生成；换机恢复、旧格式或本地改写后校验失败，
 *   该行一律**拒绝复用该 requestId**：不执行 block、不删除原行，调用方必须换新的 requestId；
 * - [resultJson] 是调用方 `encodeResult` 的原样输出；
 * - 只改 `result_json` 的内容格式，不新增列（DB v11 结构不变）。
 */
@Serializable
private data class LedgerEnvelope(
    val version: Int = 1,
    val installId: String,
    val mac: String,
    val resultJson: String,
)

/** 账本插入的唯一索引冲突（只在事务内标记，事务回滚后由调用方在事务外处理）。 */
private class LedgerConflictException(cause: Throwable) : Exception(cause)

/**
 * 请求账本事务骨架。
 *
 * 调用契约：
 * ```kotlin
 * val ledger = RequestLedger(db, installIdentity)
 * val outcome = ledger.execute(
 *     functionName = "addPlace",
 *     requestId = params.requestId,
 *     paramsDigest = CanonicalParams.digestOf(
 *         "name" to JsonPrimitive(normalized.name),
 *         "lat" to JsonPrimitive(params.lat),
 *         "lng" to JsonPrimitive(params.lng),
 *         // ...只放生效参数（已 trim / 截断 / 去重排序）
 *     ),
 * ) {
 *     // 这里已在同一个 Room 事务内：可以继续用 DAO 写业务数据。
 *     // 不要再调用 db.withTransaction；失败直接抛异常，业务与账本一起回滚。
 *     placeDao.insert(...)
 *     AddPlaceResult(...) // 返回值必须可 JSON 序列化
 * }
 * ```
 *
 * 语义：
 * - 首次请求：同一事务内先占位写账本行，再执行 [block] 写业务，最后把结果更新进账本行；
 * - 同 requestId + 同摘要：不执行 [block]，直接解码账本结果返回 `replayed=true`；
 * - 同 requestId + 不同摘要：抛 INVALID_ARGUMENT，不写任何数据；
 * - 任一步抛异常：业务写入与账本行一起回滚；
 * - 唯一索引冲突：占位写入发生在 [block] 之前，冲突异常**穿出事务**触发回滚，
 *   [block] 不会执行；随后在事务外重读账本：摘要相同则重放先到者结果，不同则报参数冲突；
 * - 账本行不属于本安装（备份恢复/本地伪造）或格式无法验证时，**拒绝复用该 requestId**：
 *   抛 INVALID_ARGUMENT，不执行 [block]、不删除原行。旧数据可能对应已提交的业务，
 *   重跑会重复写入；行内 JSON 又不可信，因此只能要求调用方换新的 requestId。
 */
class RequestLedger internal constructor(
    private val db: ChuxingdaziDatabase,
    private val dao: AppFunctionRequestLedgerDao,
    private val identity: InstallIdentity,
    private val now: () -> Long,
    private val purgeIntervalMs: Long = PURGE_INTERVAL_MS,
    private val purgeThrottle: PurgeThrottle = PROCESS_PURGE_THROTTLE,
) {

    @Inject
    constructor(db: ChuxingdaziDatabase, identity: InstallIdentity) :
        this(db, db.appFunctionRequestLedgerDao(), identity, System::currentTimeMillis, PURGE_INTERVAL_MS)

    private val json = Json { encodeDefaults = true }

    /**
     * 核心入口。`encodeResult` 必须生成稳定 JSON（建议对 `@Serializable` 的返回 DTO 编码），
     * `decodeResult` 必须能还原首次结果。
     * [legacyParamsDigest] 只用于重放已通过安装校验的账本行。
     */
    suspend fun <T> execute(
        functionName: String,
        requestId: String,
        paramsDigest: String,
        encodeResult: (T) -> String,
        decodeResult: (String) -> T,
        legacyParamsDigest: String? = null,
        block: suspend () -> T,
    ): LedgerResult<T> {
        val function = requireFunctionName(functionName)
        val request = requireRequestId(requestId)
        val digest = requireDigest(paramsDigest)
        val legacyDigest = legacyParamsDigest?.let(::requireDigest)

        return AppFunctionWriteGate.withWriteAccess {
            maybePurgeExpired()
            executeLocked(
                function = function,
                request = request,
                digest = digest,
                legacyDigest = legacyDigest,
                encodeResult = encodeResult,
                decodeResult = decodeResult,
                block = block,
            )
        }
    }

    /**
     * 事务内执行：先占位写入账本行（唯一索引冲突会立即抛出让事务回滚），
     * 再执行 [block] 并把结果更新进同一行；因此冲突路径绝不执行 [block]。
     * 冲突事务回滚后，在事务外按先到者的账本行决定重放/拒绝。
     */
    private suspend fun <T> executeLocked(
        function: String,
        request: String,
        digest: String,
        legacyDigest: String?,
        encodeResult: (T) -> String,
        decodeResult: (String) -> T,
        block: suspend () -> T,
    ): LedgerResult<T> {
        try {
            return db.withTransaction {
                val existing = dao.find(function, request)
                if (existing != null) {
                    val envelope = decodeEnvelope(existing)
                        ?: throw AppFunctionFailure.invalidArgument(REQUEST_ID_UNUSABLE)
                    if (existing.paramsDigest != digest && existing.paramsDigest != legacyDigest) {
                        throw AppFunctionFailure.invalidArgument(REQUEST_ID_PARAMS_CONFLICT)
                    }
                    return@withTransaction LedgerResult(
                        replayResult(envelope, decodeResult),
                        replayed = true,
                    )
                }

                val createdAt = now()
                try {
                    dao.insert(
                        AppFunctionRequestLedgerEntity(
                            id = UUID.randomUUID().toString(),
                            functionName = function,
                            requestId = request,
                            paramsDigest = digest,
                            // 占位信封；block 成功后在同一事务内更新为最终结果。
                            resultJson = encodeEnvelope(
                                installId = identity.installId,
                                functionName = function,
                                requestId = request,
                                paramsDigest = digest,
                                createdAt = createdAt,
                                resultJson = "",
                            ),
                            createdAt = createdAt,
                        ),
                    )
                } catch (constraint: SQLiteConstraintException) {
                    // 只把账本插入的唯一索引冲突标记出来；业务写入自己的约束失败照常上抛。
                    throw LedgerConflictException(constraint)
                }

                val value = block()
                val updated = dao.updateResult(
                    functionName = function,
                    requestId = request,
                    resultJson = encodeEnvelope(
                        installId = identity.installId,
                        functionName = function,
                        requestId = request,
                        paramsDigest = digest,
                        createdAt = createdAt,
                        resultJson = encodeResult(value),
                    ),
                )
                if (updated != 1) {
                    throw AppFunctionFailure.internal("请求账本写入失败")
                }
                LedgerResult(value, replayed = false)
            }
        } catch (conflict: LedgerConflictException) {
            // 冲突发生在 block 之前，事务已回滚；到事务外决定重放/拒绝。
            val raced = dao.find(function, request)
                ?: throw AppFunctionFailure.internal("请求账本写入失败", conflict)
            val envelope = decodeEnvelope(raced)
                ?: throw AppFunctionFailure.invalidArgument(REQUEST_ID_UNUSABLE, conflict)
            if (raced.paramsDigest != digest && raced.paramsDigest != legacyDigest) {
                throw AppFunctionFailure.invalidArgument(REQUEST_ID_PARAMS_CONFLICT, conflict)
            }
            return LedgerResult(replayResult(envelope, decodeResult), replayed = true)
        }
    }

    /**
     * 回放时还原首次结果。还原不了（典型：应用升级后结果类型改了形状，账本里的旧 JSON 对不上
     * 当前类型）按「该 requestId 不可复用」处理：旧结果对应的业务早已提交，不能报成普通失败
     * 让调用方拿同一个 requestId 重跑。
     */
    private fun <T> replayResult(envelope: LedgerEnvelope, decodeResult: (String) -> T): T = try {
        decodeResult(envelope.resultJson)
    } catch (cancel: CancellationException) {
        throw cancel
    } catch (failure: AppFunctionFailure) {
        throw failure
    } catch (error: Exception) {
        throw AppFunctionFailure.invalidArgument(REQUEST_ID_UNUSABLE, error)
    }

    /** 用 kotlinx.serialization 序列化返回值的便捷重载。 */
    suspend fun <T> execute(
        functionName: String,
        requestId: String,
        paramsDigest: String,
        serializer: KSerializer<T>,
        legacyParamsDigest: String? = null,
        block: suspend () -> T,
    ): LedgerResult<T> = execute(
        functionName = functionName,
        requestId = requestId,
        paramsDigest = paramsDigest,
        encodeResult = { json.encodeToString(serializer, it) },
        decodeResult = { json.decodeFromString(serializer, it) },
        legacyParamsDigest = legacyParamsDigest,
        block = block,
    )

    /**
     * 限频清理：距上次尝试超过 [purgeIntervalMs] 才扫一次表。
     *
     * 这是账本唯一的清理入口（没有对外开放的手动清理）：过期行只在这里删除，
     * 生产用进程级共享限频，多个 RequestLedger 实例合计每小时最多清理一次。
     * 清理是尽力而为的维护动作，失败不打断本次业务请求，
     * 并重置计时让下一个限频窗口重试。
     */
    private suspend fun maybePurgeExpired() {
        val current = now()
        val previous = purgeThrottle.lastAttemptAtMs.get()
        if (previous != Long.MIN_VALUE) {
            val elapsed = current - previous
            // 墙上时钟回拨时 elapsed 为负：视为可清理窗口已到，不因负差值持续跳过。
            if (elapsed in 0 until purgeIntervalMs) return
        }
        if (!purgeThrottle.lastAttemptAtMs.compareAndSet(previous, current)) return

        try {
            dao.deleteOlderThan(current - RETENTION_MS)
        } catch (cancel: CancellationException) {
            // 取消同样复位计时（不吞取消），避免取消后整个限频窗口内跳过清理。
            purgeThrottle.lastAttemptAtMs.set(Long.MIN_VALUE)
            throw cancel
        } catch (_: Exception) {
            purgeThrottle.lastAttemptAtMs.set(Long.MIN_VALUE)
        }
    }

    private fun encodeEnvelope(
        installId: String,
        functionName: String,
        requestId: String,
        paramsDigest: String,
        createdAt: Long,
        resultJson: String,
    ): String {
        val mac = identity.macOf(
            envelopeMacFields(installId, functionName, requestId, paramsDigest, createdAt, resultJson),
        )
        return json.encodeToString(
            LedgerEnvelope.serializer(),
            LedgerEnvelope(
                installId = installId,
                mac = mac,
                resultJson = resultJson,
            ),
        )
    }

    /** 校验通过返回信封，否则返回 null（按「账本行不存在」处理）。 */
    private fun decodeEnvelope(entry: AppFunctionRequestLedgerEntity): LedgerEnvelope? {
        val envelope = try {
            json.decodeFromString<LedgerEnvelope>(entry.resultJson)
        } catch (_: SerializationException) {
            return null
        } catch (_: IllegalArgumentException) {
            return null
        }
        if (envelope.version != 1) return null
        if (envelope.installId != identity.installId) return null
        val fields = envelopeMacFields(
            installId = envelope.installId,
            functionName = entry.functionName,
            requestId = entry.requestId,
            paramsDigest = entry.paramsDigest,
            createdAt = entry.createdAt,
            resultJson = envelope.resultJson,
        )
        return if (identity.verify(envelope.mac, fields)) envelope else null
    }

    private fun envelopeMacFields(
        installId: String,
        functionName: String,
        requestId: String,
        paramsDigest: String,
        createdAt: Long,
        resultJson: String,
    ): List<String> = listOf(
        ENVELOPE_VERSION.toString(),
        installId,
        functionName,
        requestId,
        paramsDigest,
        createdAt.toString(),
        resultJson,
    )

    private fun requireFunctionName(value: String): String {
        if (value.isBlank()) throw AppFunctionFailure.invalidArgument("functionName 不能为空")
        return value.trim()
    }

    private fun requireRequestId(value: String): String {
        // 空白 requestId 不能当成「未提供」：写函数必须带非空 requestId。
        if (value.isBlank()) {
            throw AppFunctionFailure.invalidArgument(
                "requestId 不能为空；同一次创建的重试复用同一 requestId，新建另一个对象才换新值",
            )
        }
        return value.trim()
    }

    private fun requireDigest(value: String): String {
        val normalized = value.trim().lowercase()
        if (normalized.length != 64 || normalized.any { it !in '0'..'9' && it !in 'a'..'f' }) {
            throw AppFunctionFailure.invalidArgument("paramsDigest 必须是 SHA-256 十六进制摘要")
        }
        return normalized
    }

    companion object {
        /** 结果至少保留 24 小时。 */
        const val RETENTION_MS: Long = 24L * 60L * 60L * 1000L

        /** 限频清理间隔：每小时最多扫一次账本表。 */
        const val PURGE_INTERVAL_MS: Long = 60L * 60L * 1000L

        /** 进程级清理计时器：所有 RequestLedger 实例共用。 */
        private val PROCESS_PURGE_THROTTLE = PurgeThrottle()

        private const val ENVELOPE_VERSION = 1

        /** 账本行无法验证（异安装/旧格式/被篡改）：不得重跑，必须换 requestId。 */
        private const val REQUEST_ID_UNUSABLE =
            "该 requestId 属于其他安装或已失效，请使用新的 requestId 重试"

        /** 同一 requestId 已用于不同参数。 */
        private const val REQUEST_ID_PARAMS_CONFLICT =
            "同一 requestId 已用于不同参数，请使用新的 requestId"
    }
}

/** 清理限频的进程级共享计时器（测试可注入独立实例）。 */
internal class PurgeThrottle {
    val lastAttemptAtMs = AtomicLong(Long.MIN_VALUE)
}
