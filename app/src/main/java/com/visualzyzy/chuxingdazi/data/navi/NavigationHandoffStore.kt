package com.visualzyzy.chuxingdazi.data.navi

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.SecureRandom
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** 交接模式：与对外 `mode` 的四个大写字面量一致；构建时统一大写。 */
enum class NavigationHandoffMode { DRIVING, WALKING, BIKING, TRANSIT }

/**
 * 存在仍有效且已被 [NavigationHandoffStore.claim] 占用的交接，无法在不打断它的前提下创建新交接。
 * 新建交接不得替换或淘汰已占用条目，旧流程的启动权保持有效。
 */
class HandoffInUseException(message: String) : IOException(message)

/**
 * 一次已准备的导航交接。
 *
 * [engineRouteId] 只对驾/步/骑有意义：它是导航引擎本次重算后记录的路线 id，交接 Activity
 * 启动导航页前用它还原 `NaviSdk.pendingRouteId`。公交没有引擎算路，恒为 null，几何在
 * [routePlanId] 指向的私有方案里。
 */
data class NavigationHandoff(
    val handoffId: String,
    val requestCode: Int,
    val routePlanId: String,
    val schemeIndex: Int,
    val mode: String,
    val engineRouteId: String?,
    val createdAtEpochMs: Long,
    val expiresAtEpochMs: Long,
)

/** 交接查询结果：每一种都对应跳板 Activity 的一个可理解失败态。 */
sealed interface HandoffLookup {
    /** 仍有效，可以启动导航。 */
    data class Valid(val handoff: NavigationHandoff) : HandoffLookup

    /** 已超过有效期，或由上一个进程创建（进程重启后引擎状态已丢失）。 */
    data object Expired : HandoffLookup

    /** 被更新的一次驾/步/骑交接替换；旧 PendingIntent 到达时走这里，绝不能错启新路线。 */
    data object Superseded : HandoffLookup

    /** 已成功启动并消费过一次；重复发送同一个 PendingIntent 走这里。 */
    data object Consumed : HandoffLookup

    /** 未知/伪造/已被清理的 id。 */
    data object NotFound : HandoffLookup
}

/**
 * 交接存储的抽象：领域层只依赖本接口，单测可注入记录型假实现来断言
 * 「缺权限时没有创建交接」等行为。
 */
interface NavigationHandoffRepository {

    /**
     * 创建一次交接。驾/步/骑会立即作废未被占用的有效驾/步/骑交接（同一时刻只有一个有效）。
     * 公交交接按 handoffId 隔离，可与其它公交交接并存（最多保留 [MAX_VALID] 个）。
     *
     * 已被 [claim] 占用的有效交接不会被替换或按容量淘汰：若新的驾/步/骑交接需要替换仍被
     * 占用的旧驾/步/骑交接，或容量上限淘汰目标全部被占用，创建失败且不改动任何既有交接，
     * 保证已被占用的旧流程不会在启动前被作废。
     *
     * @param maxExpiresAtEpochMs 可选的过期上限（毫秒时间戳）；实际过期时刻取
     *   `now + TTL` 与该值的较小者，且必须晚于当前时间，保证交接过期不晚于路线方案。
     * @throws IllegalArgumentException 参数非法（模式、序号、路线 id、引擎路线 id、
     *   过期上限已不大于当前时间）
     * @throws HandoffInUseException 需要替换或淘汰的交接仍处于占用中
     * @throws IOException 落盘失败（不会返回一个读不到的交接）
     */
    suspend fun create(
        routePlanId: String,
        schemeIndex: Int,
        mode: String,
        engineRouteId: String?,
        maxExpiresAtEpochMs: Long? = null,
    ): NavigationHandoff

    /**
     * 只校验不占用也不消费；用于授权前的可用性预检。授权通过后仍须用 [claim] 复核占用。
     */
    suspend fun peek(handoffId: String): HandoffLookup

    /**
     * 原子地校验并占用（claim）：同一互斥内完成「仍是当前有效交接且未被占用」的复核，
     * 仅可用且未被占用的条目返回 [HandoffLookup.Valid]。被替换、过期、已使用或已被占用的
     * 条目不会取得 `Valid`；已被占用的条目再次 claim 返回 [HandoffLookup.Consumed]。
     * 占用不删除持久化条目、不写墓碑；启动成功后调用 [commit] 最终消费，启动失败或取消
     * 时调用 [release] 释放占用，使有效期内仍可重试。claim 返回前被取消或抛错时不留下占用。
     */
    suspend fun claim(handoffId: String): HandoffLookup

    /**
     * 释放一个仍由当前流程占用的交接：占用标记撤销后条目恢复可 claim；返回 true 表示条目
     * 仍有效并可重试，false 表示未持有占用或条目已过期/被替换/已消费（不会复活已作废条目）。
     * 不修改持久化状态、不写墓碑。
     */
    suspend fun release(handoffId: String): Boolean

    /**
     * 最终消费一个仍有效的交接（启动成功后调用）：同一互斥内从有效集合移除并写入
     * `CONSUMED` 墓碑，返回 true。条目已失效、被替换或已消费时返回 false 且不覆盖原墓碑。
     */
    suspend fun commit(handoffId: String): Boolean

    /**
     * 不可恢复失败时作废一个仍有效的交接：移除并写入 `CONSUMED` 墓碑；已不存在、已过期
     * 或来自旧进程时返回 false 且不改写状态。写盘失败时撤销占用并抛出异常，条目保持有效，
     * 调用方可以重试而不是让未启动的交接永久不可用。
     */
    suspend fun invalidate(handoffId: String): Boolean

    /** 删除全部交接与墓碑（目标文件与临时文件）；清空数据时调用。 */
    suspend fun clear()

    companion object {
        /** 交接有效期：与 `RoutePlanStore` 的 30 分钟对齐，避免承诺方案句柄之外的有效期。 */
        const val TTL_MS: Long = 30L * 60L * 1000L

        /** 同时保留的有效交接上限（公交可并存；超过时淘汰最旧）。 */
        const val MAX_VALID: Int = 8

        /** 墓碑保留上限：足够让旧 PendingIntent 得到「被替换/已使用」的明确失败态。 */
        const val MAX_TOMBSTONES: Int = 32

        /** 墓碑保留时长：2 小时；超过后旧 id 统一按「未知」处理。 */
        const val TOMBSTONE_TTL_MS: Long = 2L * 60L * 60L * 1000L

        /** 句柄最大长度（UUID 为 36；留余量但不接受任意长文本）。 */
        const val MAX_ID_LENGTH: Int = 64

        /**
         * 请求码从 1 开始（0 留作未分配）。交接与授权入口使用不同的 PendingIntent action，
         * 即使分配到的请求码与授权入口保留码 `0x4150` 相同也属于不同 PendingIntent，不会冲突。
         */
        const val FIRST_REQUEST_CODE: Int = 1
    }
}

/**
 * 交接信息的应用私有存储（单个 JSON 文件，`noBackupFilesDir`，不进备份）。
 *
 * 机制：
 * - `handoffId` 由本机生成（默认 UUID），按 id 索引；`requestCode` 在同一区段内单调递增并
 *   持久化，达到 `Int.MAX_VALUE` 后换随机起点并避开仍保留的 entries/tombstones 请求码，
 *   保证与 `PendingIntent` 一一对应（不用哈希，避免旧 PendingIntent 命中新交接）；
 * - 驾/步/骑：新建即作废旧的有效交接（写入墓碑 `SUPERSEDED`）；公交按 id 隔离；
 * - 每个条目 30 分钟有效；进程重启后旧条目因 `processNonce` 不匹配按「过期」处理，
 *   防止把上一进程的引擎路线 id 当成可用的；
 * - 消费/替换都写墓碑，旧 PendingIntent 到达时能给出「已被替换 / 已使用」而不是误启新路线；
 * - 占用（claim）与最终消费分离：占用在进程内互斥下标记，启动成功前不写墓碑，失败/取消
 *   可释放回有效状态；被占用的有效条目不会被新建交接替换或淘汰，作废后可释放且不复活；
 * - 进程内 [Mutex] 串行化、临时文件 + rename 原子写；主文件缺失或损坏且 `.bak` 可解析时
 *   先从备份恢复，备份不可解析才丢弃重建；恢复失败保留备份副本。
 *
 * 本类不引用 `androidx.appfunctions` 与 Android 运行时，可在 minSdk 24 的 JVM 单测直接运行。
 */
class NavigationHandoffStore(
    private val dir: File,
    private val clock: () -> Long = System::currentTimeMillis,
    private val idFactory: () -> String = { UUID.randomUUID().toString() },
    private val nonceFactory: () -> String = { UUID.randomUUID().toString() },
    private val onCorrupt: (String) -> Unit = {},
    private val fileWriter: HandoffFileWriter = AtomicHandoffFileWriter,
    private val freshCodeFactory: () -> Int = { 1 + SecureRandom().nextInt(Int.MAX_VALUE - 1) },
) : NavigationHandoffRepository {

    private val mutex = Mutex()
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    /** 本进程身份：旧进程写下的条目一律按「过期」处理。 */
    private val processNonce: String = nonceFactory()

    private var corruptionReported = false

    /** 进程内已占用（claim）但尚未 commit/release 的交接 id；只在互斥内读写。 */
    private val claimed = mutableSetOf<String>()

    /**
     * 本进程内已启动成功但提交消费落盘失败的交接 id：占用已释放以免长期阻塞后续创建，
     * 但读取与占用仍按已消费处理，后续成功落盘时补写已使用墓碑，保证同一交接不会被重复启动。
     * 只在互斥内读写。
     */
    private val locallyConsumed = mutableSetOf<String>()

    /** 已见/已写状态的最高代次：主文件有效时任何更旧代次的 `.bak` 都视为陈旧备份，拒绝用于恢复。 */
    private var knownGeneration: Long = 0L

    /** 已分配/已见的下一个 requestCode 下界：恢复旧备份时计数器不得回退到该值之前。 */
    private var codeFloor: Int = FIRST_REQUEST_CODE

    private var backupCleanupFailureReported = false

    private val file: File get() = File(dir, FILE_NAME)

    private val backupFile: File get() = File(dir, "$FILE_NAME.bak")

    override suspend fun create(
        routePlanId: String,
        schemeIndex: Int,
        mode: String,
        engineRouteId: String?,
        maxExpiresAtEpochMs: Long?,
    ): NavigationHandoff = withContext(Dispatchers.IO) {
        mutex.withLock {
            val normalizedMode = mode.trim().uppercase()
            require(normalizedMode in MODES) { "非法出行方式：$mode" }
            require(schemeIndex >= 0) { "方案序号不能为负" }
            requireShape(routePlanId, "routePlanId")
            if (normalizedMode == NavigationHandoffMode.TRANSIT.name) {
                require(engineRouteId == null) { "公交交接不应携带引擎路线 id" }
            } else {
                require(!engineRouteId.isNullOrBlank()) { "驾/步/骑交接必须携带引擎路线 id" }
                requireShape(engineRouteId, "engineRouteId")
            }

            val now = clock()
            val defaultExpiry = now + TTL_MS
            val expiresAt = if (maxExpiresAtEpochMs == null) {
                defaultExpiry
            } else {
                minOf(defaultExpiry, maxExpiresAtEpochMs)
            }
            require(expiresAt > now) { "路线方案已过期，不能创建导航交接" }
            val rawState = readState()
            val (state, reconciledIds) = withLocalConsumed(rawState, now)
            val valid = state.entries.filter { isUsable(it, now) }.map { it.toModel() }.toMutableList()
            val tomb = state.tombstones.toMutableList()

            // 单一有效驾/步/骑交接：新建只作废未被占用的旧驾/步/骑交接；占用中的旧交接
            // 不能被替换，避免旧流程失去启动权后仍启动已被作废的路线。
            val replaced = if (normalizedMode != NavigationHandoffMode.TRANSIT.name) {
                valid.filter { it.mode != NavigationHandoffMode.TRANSIT.name }
            } else {
                emptyList()
            }
            if (replaced.any { it.handoffId in claimed }) {
                throw HandoffInUseException("已有导航交接正在使用，暂不能创建新的导航交接")
            }
            replaced.forEach { old ->
                valid.remove(old)
                tomb += revoked(old.handoffId, old.requestCode, REVOKED_SUPERSEDED, now)
            }

            // 总量上限：淘汰最旧（按 createdAt，同刻按 requestCode），跳过占用中的条目。
            while (valid.size >= MAX_VALID) {
                val oldest = valid
                    .filter { it.handoffId !in claimed }
                    .minWithOrNull(compareBy({ it.createdAtEpochMs }, { it.requestCode }))
                    ?: throw HandoffInUseException("导航交接均在使用中，暂不能创建新的导航交接")
                valid.remove(oldest)
                tomb += revoked(oldest.handoffId, oldest.requestCode, REVOKED_SUPERSEDED, now)
            }

            val trimmedTombstones = trimTombstones(tomb, now)
            val reservedCodes = buildSet {
                valid.forEach { add(it.requestCode) }
                trimmedTombstones.forEach { if (it.requestCode > 0) add(it.requestCode) }
            }
            val requestCode = allocateRequestCode(state.nextRequestCode, reservedCodes)
            val handoff = NavigationHandoff(
                handoffId = idFactory(),
                requestCode = requestCode,
                routePlanId = routePlanId.trim(),
                schemeIndex = schemeIndex,
                mode = normalizedMode,
                engineRouteId = engineRouteId?.trim(),
                createdAtEpochMs = now,
                expiresAtEpochMs = expiresAt,
            )
            valid += handoff
            writeState(
                HandoffStateDto(
                    version = VERSION,
                    nextRequestCode = nextCodeAfter(requestCode, reservedCodes + requestCode),
                    entries = valid.map { it.toDto(processNonce) },
                    tombstones = trimmedTombstones,
                ),
            )
            // 写盘成功后才同步占用标记：被替换/淘汰的交接撤销占用，其余保留占用。
            claimed.retainAll(valid.map { it.handoffId }.toSet())
            locallyConsumed.removeAll(reconciledIds)
            corruptionReported = false
            handoff
        }
    }

    override suspend fun peek(handoffId: String): HandoffLookup = withContext(Dispatchers.IO) {
        mutex.withLock { lookup(handoffId) }
    }

    override suspend fun claim(handoffId: String): HandoffLookup {
        val id = normalizedId(handoffId) ?: return HandoffLookup.NotFound
        var acquired = false
        return try {
            withContext(Dispatchers.IO) {
                mutex.withLock {
                    val result = lookup(id)
                    if (result is HandoffLookup.Valid) {
                        if (id in claimed) return@withLock HandoffLookup.Consumed
                        claimed += id
                        acquired = true
                    }
                    result
                }
            }
        } catch (cancel: CancellationException) {
            // 取得占用后返回途中被取消：释放本次占用，避免留下无人负责的占用标记。
            if (acquired) {
                withContext(NonCancellable) {
                    mutex.withLock { claimed.remove(id) }
                }
            }
            throw cancel
        }
    }

    override suspend fun release(handoffId: String): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val id = normalizedId(handoffId) ?: return@withLock false
            if (!claimed.remove(id)) return@withLock false
            val now = clock()
            val state = readState()
            resolve(id, state, now) is HandoffLookup.Valid
        }
    }

    override suspend fun commit(handoffId: String): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val id = normalizedId(handoffId) ?: return@withLock false
            val now = clock()
            val state = readState()
            val target = state.entries.firstOrNull { it.handoffId == id }
            if (target == null || !isUsable(target, now)) {
                claimed.remove(id)
                locallyConsumed.remove(id)
                pruneQuietly(state, now)
                return@withLock false
            }
            val remaining = state.entries.filter { isUsable(it, now) && it.handoffId != id }
            val tomb = trimTombstones(
                state.tombstones.filter { it.handoffId != id } +
                    revoked(id, target.requestCode, REVOKED_CONSUMED, now),
                now,
            )
            try {
                writeState(state.copy(entries = remaining, tombstones = tomb, version = VERSION))
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                // 导航已启动不可回滚：写盘失败不得继续占住旧交接而阻塞后续创建；改为释放占用并
                // 在进程内标记已消费，读取/占用按已使用拒绝，后续成功落盘时补写已使用墓碑。
                claimed.remove(id)
                locallyConsumed += id
                throw error
            }
            claimed.remove(id)
            locallyConsumed.remove(id)
            true
        }
    }

    override suspend fun invalidate(handoffId: String): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val id = normalizedId(handoffId) ?: return@withLock false
            val now = clock()
            val (state, reconciledIds) = withLocalConsumed(readState(), now)
            val target = state.entries.firstOrNull { it.handoffId == id }
            if (target == null || !isUsable(target, now)) {
                claimed.remove(id)
                if (reconciledIds.isNotEmpty() && persistQuietly(state)) {
                    locallyConsumed.removeAll(reconciledIds)
                }
                return@withLock false
            }
            val remaining = state.entries.filter { it.handoffId != id }
            val tomb = trimTombstones(
                state.tombstones.filter { it.handoffId != id } +
                    revoked(id, target.requestCode, REVOKED_CONSUMED, now),
                now,
            )
            try {
                writeState(state.copy(entries = remaining, tombstones = tomb, version = VERSION))
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                // 作废未落盘：撤销占用并保留有效条目，让同一交接仍可重试而不是永久占用。
                claimed.remove(id)
                throw error
            }
            claimed.remove(id)
            locallyConsumed.remove(id)
            locallyConsumed.removeAll(reconciledIds)
            true
        }
    }

    override suspend fun clear() = withContext(Dispatchers.IO) {
        mutex.withLock {
            val target = file
            val tmp = File(dir, "$FILE_NAME.tmp")
            val backup = backupFile
            val targetGone = !target.exists() || target.delete()
            val tmpGone = !tmp.exists() || tmp.delete()
            val backupGone = !backup.exists() || backup.delete()
            if (!targetGone || !tmpGone || !backupGone) throw IOException("无法删除导航交接文件")
            claimed.clear()
            locallyConsumed.clear()
            corruptionReported = false
        }
    }

    // ---------------- 内部实现 ----------------

    private fun lookup(handoffId: String): HandoffLookup {
        val id = normalizedId(handoffId) ?: return HandoffLookup.NotFound
        val now = clock()
        val (state, reconciledIds) = withLocalConsumed(readState(), now)
        val result = resolve(id, state, now)
        val retained = state.entries.filter { isUsable(it, now) }
        val tombstones = trimTombstones(state.tombstones, now)
        if (reconciledIds.isNotEmpty() ||
            retained.size != state.entries.size ||
            tombstones != state.tombstones
        ) {
            claimed.retainAll(retained.map { it.handoffId }.toSet())
            if (persistQuietly(state.copy(entries = retained, tombstones = tombstones, version = VERSION))) {
                locallyConsumed.removeAll(reconciledIds)
            }
        }
        return result
    }

    private fun resolve(id: String, state: HandoffStateDto, now: Long): HandoffLookup {
        val raw = state.entries.firstOrNull { it.handoffId == id }
        // 墓碑同样受 TOMBSTONE_TTL_MS 约束：超过保留时长的旧 id 统一按 NotFound 处理，
        // 与 persistQuietly 修剪后的第二次查询结果一致。
        val tomb = state.tombstones
            .filter { it.handoffId == id && isTombstoneAlive(it, now) }
            .maxByOrNull { it.atEpochMs }

        return when {
            raw != null && raw.processNonce != processNonce -> HandoffLookup.Expired
            raw != null && raw.expiresAtEpochMs <= now -> HandoffLookup.Expired
            raw != null && id in locallyConsumed -> HandoffLookup.Consumed
            raw != null -> HandoffLookup.Valid(raw.toModel())
            tomb != null && tomb.processNonce != processNonce -> HandoffLookup.Expired
            tomb != null && tomb.reason == REVOKED_SUPERSEDED -> HandoffLookup.Superseded
            tomb != null -> HandoffLookup.Consumed
            else -> HandoffLookup.NotFound
        }
    }

    private fun pruneQuietly(state: HandoffStateDto, now: Long) {
        val retained = state.entries.filter { isUsable(it, now) }
        val tombstones = trimTombstones(state.tombstones, now)
        if (retained.size != state.entries.size || tombstones != state.tombstones) {
            claimed.retainAll(retained.map { it.handoffId }.toSet())
            persistQuietly(state.copy(entries = retained, tombstones = tombstones, version = VERSION))
        }
    }

    private fun isUsable(entry: HandoffDto, now: Long): Boolean =
        entry.processNonce == processNonce && entry.expiresAtEpochMs > now

    private fun normalizedId(raw: String?): String? {
        val id = raw?.trim().orEmpty()
        if (id.isEmpty() || id.length > MAX_ID_LENGTH || id.any { it.isISOControl() }) return null
        return id
    }

    private fun requireShape(value: String?, field: String) {
        val text = value?.trim().orEmpty()
        require(text.isNotEmpty()) { "$field 不能为空" }
        require(text.length <= MAX_ID_LENGTH) { "$field 过长" }
        require(text.none { it.isISOControl() }) { "$field 含非法字符" }
    }

    private fun revoked(handoffId: String, requestCode: Int, reason: String, now: Long) = TombstoneDto(
        handoffId = handoffId,
        requestCode = requestCode,
        reason = reason,
        atEpochMs = now,
        processNonce = processNonce,
    )

    private fun isTombstoneAlive(tombstone: TombstoneDto, now: Long): Boolean =
        now - tombstone.atEpochMs <= TOMBSTONE_TTL_MS

    private fun trimTombstones(list: List<TombstoneDto>, now: Long): List<TombstoneDto> {
        val alive = list
            .filter { isTombstoneAlive(it, now) }
            .sortedByDescending { it.atEpochMs }
            .distinctBy { it.handoffId }
            .take(MAX_TOMBSTONES)
        return alive
    }

    private fun freshState(): HandoffStateDto =
        HandoffStateDto(
            version = VERSION,
            nextRequestCode = maxOf(freshStartCode(), codeFloor),
        )

    private fun acceptState(state: HandoffStateDto): HandoffStateDto {
        val normalized = if (state.nextRequestCode < codeFloor) {
            state.copy(nextRequestCode = codeFloor)
        } else {
            state
        }
        if (normalized.generation > knownGeneration) knownGeneration = normalized.generation
        if (normalized.nextRequestCode > codeFloor) codeFloor = normalized.nextRequestCode
        return normalized
    }

    /**
     * 备份只有在代次不低于本进程已见/已写代次时才可能用于恢复；比主文件更旧的 `.bak`
     * 是陈旧副本，恢复它会复活已替换/已消费的旧交接并回退计数器。
     */
    private fun readableBackupState(): HandoffStateDto? {
        if (!backupFile.isFile) return null
        val (state, _) = parseStateFile(backupFile)
        if (state == null || state.generation < knownGeneration) return null
        return state
    }

    /**
     * 把本进程已启动但提交落盘失败的交接并入状态：条目移出有效集合并补已使用墓碑，
     * 后续成功落盘时持久化，避免占着容量或复活旧交接。
     */
    private fun withLocalConsumed(
        state: HandoffStateDto,
        now: Long,
    ): Pair<HandoffStateDto, Set<String>> {
        if (locallyConsumed.isEmpty()) return state to emptySet()
        val present = state.entries.map { it.handoffId }.toSet()
        locallyConsumed.retainAll(present)
        if (locallyConsumed.isEmpty()) return state to emptySet()
        val consumed = state.entries.filter { it.handoffId in locallyConsumed && isUsable(it, now) }
        if (consumed.isEmpty()) return state to emptySet()
        val ids = consumed.map { it.handoffId }.toSet()
        val entries = state.entries.filter { it.handoffId !in ids }
        val tombstones = trimTombstones(
            state.tombstones.filter { it.handoffId !in ids } +
                consumed.map { revoked(it.handoffId, it.requestCode, REVOKED_CONSUMED, now) },
            now,
        )
        return state.copy(entries = entries, tombstones = tombstones) to ids
    }

    /**
     * 读取主文件；主文件缺失或损坏而 `.bak` 可解析且代次不陈旧时先从备份恢复状态再返回，
     * 避免上次替换还原失败留下的唯一副本被当成空状态覆盖或删除。
     */
    private fun readState(): HandoffStateDto {
        if (!file.isFile) {
            if (backupFile.isFile) {
                val (backupState, backupError) = parseStateFile(backupFile)
                if (backupState != null && backupState.generation >= knownGeneration) {
                    recoverBackupToMain(replaceCorrupt = false)
                    return acceptState(backupState)
                }
                if (backupState != null) {
                    // 主文件缺失且只剩陈旧备份：丢弃而不是复活旧交接。
                    deleteBackupBestEffort()
                    claimed.clear()
                    locallyConsumed.clear()
                    return freshState()
                }
                reportCorruption(backupError ?: IllegalStateException("导航交接备份不可读"))
                return freshState()
            }
            claimed.clear()
            return freshState()
        }
        val (mainState, mainError) = parseStateFile(file)
        if (mainState != null) {
            val accepted = acceptState(mainState)
            // 主文件有效时备份不再可用于恢复（也可能是更旧状态的残留），主动清理；
            // 清理失败时由代次校验保证陈旧备份不会被采用。
            cleanupBackupWhileMainValid()
            return accepted
        }
        val backupState = readableBackupState()
        if (backupState != null) {
            recoverBackupToMain(replaceCorrupt = true)
            return acceptState(backupState)
        }
        reportCorruption(mainError ?: IllegalStateException("导航交接文件不可读"))
        return freshState()
    }

    private fun cleanupBackupWhileMainValid() {
        if (backupFile.isFile) deleteBackupBestEffort()
    }

    private fun deleteBackupBestEffort() {
        val backup = backupFile
        if (!backup.exists()) return
        if (runCatching { backup.delete() }.getOrDefault(false)) return
        if (!backupCleanupFailureReported) {
            backupCleanupFailureReported = true
            runCatching { onCorrupt("导航交接旧备份无法清理，已按代次忽略陈旧备份") }
        }
    }

    private fun parseStateFile(source: File): Pair<HandoffStateDto?, Exception?> {
        if (!source.isFile) return null to null
        val text = try {
            source.readText(Charsets.UTF_8)
        } catch (error: Exception) {
            return null to error
        }
        return try {
            val dto = json.decodeFromString<HandoffStateDto>(text)
            if (dto.version != VERSION) throw IllegalStateException("不支持的文件版本：${dto.version}")
            // 计数器异常时换一个随机起点：文件丢失/损坏后不会与旧进程的 PendingIntent 撞码。
            val normalized = if (dto.nextRequestCode <= 0) {
                dto.copy(nextRequestCode = freshStartCode())
            } else {
                dto
            }
            normalized to null
        } catch (error: Exception) {
            null to error
        }
    }

    /**
     * 把 `.bak` 恢复为主文件。主文件缺失时直接移动/复制恢复；主文件损坏时仅在
     * [replaceCorrupt] 为 true 且备份可解析后替换。恢复失败保留备份，不删除旧数据副本。
     */
    private fun recoverBackupToMain(replaceCorrupt: Boolean): Boolean {
        val backup = backupFile
        if (!backup.isFile) return false
        if (file.exists()) {
            if (!replaceCorrupt) return false
            if (file.isDirectory) return false
            if (!file.delete()) return false
        }
        if (backup.renameTo(file)) return true
        val copied = runCatching {
            java.nio.file.Files.copy(
                backup.toPath(),
                file.toPath(),
                java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                java.nio.file.StandardCopyOption.COPY_ATTRIBUTES,
            )
            true
        }.getOrDefault(false)
        if (copied) deleteBackupBestEffort()
        return copied
    }

    /**
     * 计数器缺失或回绕时的随机起点：文件被删除/损坏或计数到顶后，旧的 `PendingIntent`
     * （同一 requestCode + 同组件同 action）不会因为从 1 重新计数而被更新成新交接。
     * 新一段内仍单调递增。
     */
    private fun freshStartCode(): Int = freshCodeFactory()

    /**
     * 分配本次交接的 requestCode：候选值与仍保留的 entries/tombstones 请求码冲突时向后避让，
     * 到顶则改用随机起点重抽，避免复用仍可能被旧 PendingIntent 占用的码。
     */
    private fun allocateRequestCode(candidate: Int, reserved: Set<Int>): Int {
        var code = candidate.coerceIn(FIRST_REQUEST_CODE, Int.MAX_VALUE)
        while (code in reserved) {
            if (code >= Int.MAX_VALUE) return freshStartCodeAvoiding(reserved)
            code += 1
        }
        return code
    }

    /** 本次分配后的下一个候选码：非回绕时单调加一并避开保留集合，到顶后换随机起点重抽。 */
    private fun nextCodeAfter(current: Int, reserved: Set<Int>): Int {
        if (current < Int.MAX_VALUE) {
            var next = current + 1
            while (true) {
                if (next !in reserved) return next
                if (next >= Int.MAX_VALUE) return freshStartCodeAvoiding(reserved)
                next += 1
            }
        }
        return freshStartCodeAvoiding(reserved)
    }

    /** 随机起点不落进仍保留的请求码集合；重抽多次仍冲突时从随机点顺序避让。 */
    private fun freshStartCodeAvoiding(reserved: Set<Int>): Int {
        repeat(FRESH_CODE_DRAW_ATTEMPTS) {
            val candidate = freshStartCode()
            if (candidate in FIRST_REQUEST_CODE until Int.MAX_VALUE && candidate !in reserved) {
                return candidate
            }
        }
        var candidate = freshStartCode().coerceIn(FIRST_REQUEST_CODE, Int.MAX_VALUE - 1)
        while (candidate in reserved) {
            candidate = if (candidate >= Int.MAX_VALUE - 1) FIRST_REQUEST_CODE else candidate + 1
        }
        return candidate
    }

    /**
     * 主文件与备份都不可解析时丢弃重建；若主文件损坏但备份可解析，先恢复备份而不是删除。
     * 恢复备份失败时保留备份现场，只清理临时文件并记录一次损坏。
     */
    private fun reportCorruption(error: Exception) {
        val backupState = readableBackupState()
        if (backupState != null) {
            if (recoverBackupToMain(replaceCorrupt = true)) {
                acceptState(backupState)
                return
            }
            runCatching { File(dir, "$FILE_NAME.tmp").delete() }
            if (!corruptionReported) {
                corruptionReported = true
                runCatching {
                    onCorrupt("导航交接文件损坏，已保留可恢复备份：${error.javaClass.simpleName}")
                }
            }
            return
        }
        claimed.clear()
        locallyConsumed.clear()
        runCatching { if (file.exists()) file.delete() }
        runCatching { File(dir, "$FILE_NAME.tmp").delete() }
        deleteBackupBestEffort()
        if (!corruptionReported) {
            corruptionReported = true
            runCatching { onCorrupt("导航交接文件损坏，已丢弃重建：${error.javaClass.simpleName}") }
        }
    }

    private fun writeState(state: HandoffStateDto) {
        if (!dir.exists() && !dir.mkdirs()) throw IOException("无法创建导航交接目录")
        if (backupFile.isFile) {
            val mainUsable = file.isFile && parseStateFile(file).first != null
            if (!mainUsable) {
                if (readableBackupState() != null) {
                    if (!recoverBackupToMain(replaceCorrupt = true)) {
                        throw IOException("导航交接备份无法恢复，已保留备份并中止写入")
                    }
                } else {
                    deleteBackupBestEffort()
                }
            }
        }
        val stamped = state.copy(generation = maxOf(state.generation, knownGeneration) + 1)
        try {
            fileWriter.write(file, json.encodeToString(stamped))
        } catch (error: Exception) {
            // 写入失败保留 `.bak`：它可能是旧数据的唯一完整副本，由后续读取/写入前恢复处理。
            runCatching { File(dir, "$FILE_NAME.tmp").delete() }
            throw error
        }
        if (stamped.generation > knownGeneration) knownGeneration = stamped.generation
        // 写入成功后同步 requestCode 下界：正常单调递增时抬高下界；计数到顶回绕进入新一段时
        // 随新起点重置，重新读取时不会把回绕值夹回旧高位。
        codeFloor = stamped.nextRequestCode
        // 写入成功后主文件已是最新状态，备份不再需要；清理失败时由代次校验拒绝其用于恢复。
        deleteBackupBestEffort()
    }

    private fun persistQuietly(state: HandoffStateDto): Boolean =
        runCatching { writeState(state) }.isSuccess

    companion object {
        const val FILE_NAME = "navigation_handoffs.json"
        const val VERSION = 1

        const val TTL_MS: Long = NavigationHandoffRepository.TTL_MS
        const val MAX_VALID: Int = NavigationHandoffRepository.MAX_VALID
        const val MAX_TOMBSTONES: Int = NavigationHandoffRepository.MAX_TOMBSTONES
        const val TOMBSTONE_TTL_MS: Long = NavigationHandoffRepository.TOMBSTONE_TTL_MS
        const val MAX_ID_LENGTH: Int = NavigationHandoffRepository.MAX_ID_LENGTH
        const val FIRST_REQUEST_CODE: Int = NavigationHandoffRepository.FIRST_REQUEST_CODE

        const val REVOKED_SUPERSEDED = "SUPERSEDED"
        const val REVOKED_CONSUMED = "CONSUMED"

        private const val FRESH_CODE_DRAW_ATTEMPTS = 16

        private val MODES = setOf(
            NavigationHandoffMode.DRIVING.name,
            NavigationHandoffMode.WALKING.name,
            NavigationHandoffMode.BIKING.name,
            NavigationHandoffMode.TRANSIT.name,
        )
    }
}

/** 原子写边界：默认临时文件 + rename；单测可注入「写到一半失败」的实现。 */
interface HandoffFileWriter {
    fun write(target: File, text: String)
}

/**
 * 默认原子写：临时文件 + 替换目标。
 *
 * 目标存在且平台不支持直接 rename 覆盖时，先把旧文件移入 `.bak` 再移入新文件；
 * 失败则还原旧文件，还原成功才清理备份。还原也失败时保留 `.bak` 旧内容交给后续恢复，
 * 不删除旧数据的唯一副本。
 */
object AtomicHandoffFileWriter : HandoffFileWriter {
    override fun write(target: File, text: String) {
        val parent = target.parentFile ?: throw IOException("导航交接路径缺少父目录")
        if (!parent.exists() && !parent.mkdirs()) throw IOException("无法创建导航交接目录")
        val tmp = File(parent, target.name + ".tmp")
        try {
            FileOutputStream(tmp).use { out ->
                out.write(text.toByteArray(Charsets.UTF_8))
                out.flush()
                out.fd.sync()
            }
            if (!replace(tmp, target)) throw IOException("无法写入导航交接文件")
        } finally {
            runCatching { if (tmp.exists()) tmp.delete() }
        }
    }

    internal fun replace(
        tmp: File,
        target: File,
        restoreByCopy: (File, File) -> Boolean = ::copyFileReplacing,
        move: (File, File) -> Boolean = { from, to -> from.renameTo(to) },
    ): Boolean {
        val parent = target.parentFile ?: return false
        val backup = File(parent, target.name + ".bak")
        if (!target.exists() && backup.exists()) {
            if (!restore(backup, target, restoreByCopy, move)) return false
        }
        if (!target.exists()) {
            if (!move(tmp, target)) return false
            runCatching { if (backup.exists()) backup.delete() }
            return true
        }
        if (move(tmp, target)) {
            runCatching { if (backup.exists()) backup.delete() }
            return true
        }
        if (backup.exists() && !backup.delete()) return false
        if (!move(target, backup)) return false
        if (move(tmp, target)) {
            runCatching { if (backup.exists()) backup.delete() }
            return true
        }
        if (restore(backup, target, restoreByCopy, move)) {
            runCatching { if (backup.exists()) backup.delete() }
        }
        return false
    }

    private fun restore(
        backup: File,
        target: File,
        restoreByCopy: (File, File) -> Boolean,
        move: (File, File) -> Boolean,
    ): Boolean {
        if (move(backup, target)) return true
        if (!restoreByCopy(backup, target)) return false
        return target.isFile
    }

    private fun copyFileReplacing(from: File, to: File): Boolean = runCatching {
        java.nio.file.Files.copy(
            from.toPath(),
            to.toPath(),
            java.nio.file.StandardCopyOption.REPLACE_EXISTING,
            java.nio.file.StandardCopyOption.COPY_ATTRIBUTES,
        )
        true
    }.getOrDefault(false)
}

// ---------------- 落盘 DTO ----------------

@Serializable
private data class HandoffStateDto(
    val version: Int,
    val nextRequestCode: Int = NavigationHandoffStore.FIRST_REQUEST_CODE,
    val entries: List<HandoffDto> = emptyList(),
    val tombstones: List<TombstoneDto> = emptyList(),
    val generation: Long = 0L,
)

@Serializable
private data class HandoffDto(
    val handoffId: String,
    val requestCode: Int,
    val routePlanId: String,
    val schemeIndex: Int,
    val mode: String,
    val engineRouteId: String?,
    val createdAtEpochMs: Long,
    val expiresAtEpochMs: Long,
    val processNonce: String,
) {
    fun toModel() = NavigationHandoff(
        handoffId = handoffId,
        requestCode = requestCode,
        routePlanId = routePlanId,
        schemeIndex = schemeIndex,
        mode = mode,
        engineRouteId = engineRouteId,
        createdAtEpochMs = createdAtEpochMs,
        expiresAtEpochMs = expiresAtEpochMs,
    )
}

private fun NavigationHandoff.toDto(processNonce: String) = HandoffDto(
    handoffId = handoffId,
    requestCode = requestCode,
    routePlanId = routePlanId,
    schemeIndex = schemeIndex,
    mode = mode,
    engineRouteId = engineRouteId,
    createdAtEpochMs = createdAtEpochMs,
    expiresAtEpochMs = expiresAtEpochMs,
    processNonce = processNonce,
)

@Serializable
private data class TombstoneDto(
    val handoffId: String,
    val reason: String,
    val atEpochMs: Long,
    val processNonce: String,
    val requestCode: Int = 0,
)
