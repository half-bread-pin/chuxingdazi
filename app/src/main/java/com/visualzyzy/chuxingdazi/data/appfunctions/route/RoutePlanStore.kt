package com.visualzyzy.chuxingdazi.data.appfunctions.route

import com.tencent.tencentmap.mapsdk.maps.model.LatLng
import com.visualzyzy.chuxingdazi.data.tencent.RouteScheme
import com.visualzyzy.chuxingdazi.data.tencent.RouteStepInfo
import com.visualzyzy.chuxingdazi.data.tencent.RouteStepKind
import com.visualzyzy.chuxingdazi.data.tencent.StationLite
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** 规范化后的端点：名称来自已存点位或坐标文本，坐标一律 GCJ02。 */
data class StoredRouteNode(
    val name: String,
    val lat: Double,
    val lng: Double,
)

/**
 * 规范化后的算路请求：`PlaceRef` 已经解析成真实坐标与名称，城市与出发时刻都是本次生效值。
 *
 * 保存它是为了让准备导航时能还原「用户到底要求了什么」，而不必再读一次点位。
 */
data class StoredRouteRequest(
    val mode: String,
    val origin: StoredRouteNode,
    val destination: StoredRouteNode,
    val wayPoints: List<StoredRouteNode>,
    val city: String?,
    /** 仅公交非空；已在本边界把 `Instant` 转成秒级时间戳。 */
    val departureEpochSec: Long?,
)

/**
 * 一份已落盘的算路结果：包含完整方案（含坐标几何）与只读警示。
 *
 * [schemes] 是 `RoutePlanner` 的原始模型，准备导航（#23）可直接复用；对外函数只返回
 * 不含几何的摘要，几何仅停留在应用私有文件里。
 */
data class StoredRoutePlan(
    val routePlanId: String,
    val createdAtEpochMs: Long,
    val expiresAtEpochMs: Long,
    val mode: String,
    val request: StoredRouteRequest,
    val schemes: List<RouteScheme>,
    val warnings: List<String>,
)

/**
 * 原子写边界：默认实现写同目录临时文件后 rename 覆盖目标。
 *
 * 抽成接口只为单测能注入「写到一半失败」的实现，验证失败时旧文件仍是完整可读的。
 */
interface RoutePlanFileWriter {
    fun write(target: File, text: String)
}

/** 算路期间路线方案被清空或文件被丢弃重建，旧世代方案不得再落盘。 */
class RoutePlanGenerationChangedException :
    Exception("路线方案在算路期间已被清空，请重新规划")

/** 默认原子写：临时文件 + rename；目标存在且直接替换失败时先备份旧文件再替换，失败时还原。 */
object AtomicRoutePlanFileWriter : RoutePlanFileWriter {

    override fun write(target: File, text: String) {
        val parent = target.parentFile ?: throw IOException("路线方案路径缺少父目录")
        if (!parent.exists() && !parent.mkdirs()) throw IOException("无法创建路线方案目录")
        val tmp = File(parent, target.name + ".tmp")
        try {
            FileOutputStream(tmp).use { out ->
                out.write(text.toByteArray(Charsets.UTF_8))
                out.flush()
                out.fd.sync()
            }
            if (!replace(tmp, target)) throw IOException("无法写入路线方案文件")
        } finally {
            runCatching { if (tmp.exists()) tmp.delete() }
        }
    }

    /**
     * 替换目标文件。先尝试直接 rename；目标存在且该平台不允许覆盖时，先把旧文件移到备份，
     * 再移动临时文件；失败则还原旧文件，保证旧内容仍完整可读。成功后清理备份。
     *
     * 目标缺失但备份仍在（上次还原也失败）时先尝试恢复备份再替换；恢复失败则返回 false
     * 且保留备份，不丢弃旧数据的唯一副本。还原兜底 `restoreByCopy` 可注入以测试还原失败边界。
     */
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

/**
 * 算路结果的应用私有存储（单个 JSON 文件）。
 *
 * 机制：
 * - 文件放在调用方给的目录（生产 = `noBackupFilesDir`，不进系统备份）；整份 JSON 覆盖写；
 * - 每份结果 30 分钟有效（`createdAt + TTL`），最多保留 10 份，超出按最旧（`createdAt`）
 *   淘汰；读写时先清过期条目；
 * - 进程内 [Mutex] 串行化同一 store 的所有读写，磁盘操作在 IO 调度器上执行；
 * - 写入走 [RoutePlanFileWriter] 的临时文件 + rename，失败不会留下半截 JSON；
 *   目标覆盖失败时旧文件移入 `.bak` 并在失败时还原；还原也失败则保留 `.bak`，后续读取、
 *   清空或再次写入前先恢复/纳入处理，成功写入、清空或损坏重建后清理 `.bak`；
 * - `routePlanId` 由本机生成（默认 UUID），只是句柄、**不是安全凭证**；
 * - 文件损坏/版本不符时丢弃并重建：删除文件（含临时与备份文件）、按「没有结果」处理，
 *   并通过 [onCorrupt] 记录一次（同一实例内不重复刷日志）。
 *
 * 本类不引用 `androidx.appfunctions`，可在 minSdk 24 的 JVM 单测里直接运行。
 */
class RoutePlanStore(
    private val dir: File,
    private val clock: () -> Long = System::currentTimeMillis,
    private val idFactory: () -> String = { UUID.randomUUID().toString() },
    private val onCorrupt: (String) -> Unit = {},
    private val fileWriter: RoutePlanFileWriter = AtomicRoutePlanFileWriter,
) {

    private val mutex = Mutex()
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    /** 损坏只记录一次；成功写入后复位，下一次损坏可以重新记录。 */
    private var corruptionReported = false

    /**
     * 清空/重建代次：每次 [clear] 成功或损坏文件被丢弃重建时递增。
     *
     * 算路发起前记录该值，落盘前在写闸门和本 store 的 [Mutex] 内复核，保证清空已发生后
     * 不会再把清空前的点位几何写回私有存储。
     */
    @Volatile
    var generation: Long = 0L
        private set

    private val file: File get() = File(dir, FILE_NAME)

    private val backupFile: File get() = File(dir, "$FILE_NAME.bak")

    /**
     * 保存一份结果并返回应用生成的句柄。
     *
     * @param expectedGeneration 非空时要求调用方记录的 [generation] 仍等于当前代次，
     *   否则抛 [RoutePlanGenerationChangedException] 且不写盘
     * @throws IllegalArgumentException 请求或方案为空、坐标非法、途经点超过 15 个
     * @throws RoutePlanGenerationChangedException 算路期间发生过清空或文件重建
     * @throws IOException 目录/文件写入失败（不会返回一个读不到的句柄）
     */
    suspend fun save(
        request: StoredRouteRequest,
        schemes: List<RouteScheme>,
        warnings: List<String>,
        expectedGeneration: Long? = null,
    ): StoredRoutePlan = withContext(Dispatchers.IO) {
        mutex.withLock {
            require(schemes.isNotEmpty()) { "方案不能为空" }
            validateRequest(request)
            validateSchemes(schemes)
            if (expectedGeneration != null && expectedGeneration != generation) {
                throw RoutePlanGenerationChangedException()
            }

            val now = clock()
            val retained = pruned(readEntries(), now).toMutableList()
            while (retained.size >= MAX_PLANS) retained.removeAt(0)

            val plan = StoredRoutePlan(
                routePlanId = idFactory(),
                createdAtEpochMs = now,
                expiresAtEpochMs = now + TTL_MS,
                mode = request.mode,
                request = request,
                schemes = schemes,
                warnings = warnings,
            )
            retained.add(plan.toDto())
            writeFile(PlansDto(version = VERSION, entries = retained))
            corruptionReported = false
            plan
        }
    }

    /**
     * 按句柄读取完整结果。句柄为空/超长/含控制字符、已过期、未知或结构非法（字段缺失、
     * 坐标越界、类型名不认得等）的内容一律返回 null（过期与结构非法的条目会被顺手清掉），
     * 由调用方映射为「不存在」。
     *
     * 主文件缺失但 `.bak` 尚存（上次替换还原失败）时先从备份恢复旧结果；主文件损坏而备份
     * 可读时同样恢复备份，避免丢失旧方案。
     *
     * 这里只有结构校验，没有完整性校验：文件存放在应用私有目录，防篡改靠的是目录访问权限。
     */
    suspend fun load(routePlanId: String): StoredRoutePlan? = withContext(Dispatchers.IO) {
        mutex.withLock {
            val id = routePlanId.trim()
            if (id.isEmpty() || id.length > MAX_ID_LENGTH || id.any { it.isISOControl() }) {
                return@withLock null
            }

            val now = clock()
            val all = readEntries()
            val retained = mutableListOf<PlanDto>()
            var hit: PlanDto? = null
            for (entry in all) {
                if (entry.expiresAtEpochMs <= now) continue
                if (!entry.isStructurallyValid()) continue
                if (entry.routePlanId == id) hit = entry
                retained.add(entry)
            }
            if (retained.size != all.size) persistQuietly(retained)

            hit?.toModel()
        }
    }

    /**
     * 删除全部已保存结果（目标文件、临时文件与备份文件一并删除）。
     *
     * 与 [save]/[load] 共用同一把 [Mutex]：清空期间在途写要么整体先于清空
     * 完成（随后被删掉），要么清空完成后才落盘，不会留下可用句柄。
     *
     * @throws IOException 文件存在但删除失败
     */
    suspend fun clear() = withContext(Dispatchers.IO) {
        mutex.withLock {
            val target = file
            val tmp = File(dir, "$FILE_NAME.tmp")
            val backup = backupFile
            // 先推进代次再删文件：即使删除失败，在途旧代次 save 也会被拒绝，避免旧方案回写。
            generation += 1
            val targetGone = !target.exists() || target.delete()
            val tmpGone = !tmp.exists() || tmp.delete()
            val backupGone = !backup.exists() || backup.delete()
            if (!targetGone || !tmpGone || !backupGone) throw IOException("无法删除路线方案文件")
            corruptionReported = false
        }
    }

    // ---------------- 内部实现 ----------------

    private fun pruned(entries: List<PlanDto>, now: Long): List<PlanDto> =
        entries
            .filter { it.expiresAtEpochMs > now }
            .sortedWith(compareBy({ it.createdAtEpochMs }, { it.routePlanId }))

    private fun readEntries(): List<PlanDto> {
        if (!file.isFile && backupFile.isFile) {
            recoverBackupToMain(replaceCorrupt = false)
        }
        val source = when {
            file.isFile -> file
            backupFile.isFile -> backupFile
            else -> return emptyList()
        }
        val (entries, error) = parseSource(source)
        if (entries != null) return entries
        if (source == file && backupFile.isFile) {
            val (backupEntries, _) = parseSource(backupFile)
            if (backupEntries != null) {
                recoverBackupToMain(replaceCorrupt = true)
                return backupEntries
            }
        }
        reportCorruption(error ?: IllegalStateException("路线方案文件不可读"))
        return emptyList()
    }

    private fun parseSource(source: File): Pair<List<PlanDto>?, Exception?> {
        if (!source.isFile) return null to null
        val text = try {
            source.readText(Charsets.UTF_8)
        } catch (error: Exception) {
            return null to error
        }
        return try {
            val dto = json.decodeFromString<PlansDto>(text)
            if (dto.version != VERSION) {
                throw IllegalStateException("不支持的文件版本：${dto.version}")
            }
            dto.entries to null
        } catch (error: Exception) {
            null to error
        }
    }

    /**
     * 把 `.bak` 恢复为主文件。主文件缺失时直接移动/复制恢复；主文件损坏时仅在
     * [replaceCorrupt] 为 true 且备份可读后替换。恢复失败保留备份，不删除旧数据副本。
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
        if (copied) runCatching { if (backup.exists()) backup.delete() }
        return copied
    }

    /** 丢弃损坏文件并记录一次；重建发生在下一次 [save]。 */
    private fun reportCorruption(error: Exception) {
        runCatching { if (file.exists()) file.delete() }
        runCatching { File(dir, "$FILE_NAME.tmp").delete() }
        runCatching { if (backupFile.exists()) backupFile.delete() }
        generation += 1
        if (!corruptionReported) {
            corruptionReported = true
            runCatching { onCorrupt("路线方案文件损坏，已丢弃重建：${error.javaClass.simpleName}") }
        }
    }

    private fun writeFile(state: PlansDto) {
        if (!dir.exists() && !dir.mkdirs()) throw IOException("无法创建路线方案目录")
        if (!file.isFile && backupFile.isFile && !recoverBackupToMain(replaceCorrupt = false) && !file.isFile) {
            throw IOException("路线方案备份无法恢复，已保留备份并中止写入")
        }
        try {
            fileWriter.write(file, json.encodeToString(state))
        } catch (error: Exception) {
            // 写入器可能是注入的测试实现；失败后统一清掉默认临时文件，避免留下半截内容。
            // 保留 .bak：还原失败时它是旧数据的唯一副本。
            runCatching { File(dir, "$FILE_NAME.tmp").delete() }
            throw error
        }
        runCatching { if (backupFile.exists()) backupFile.delete() }
    }

    private fun persistQuietly(entries: List<PlanDto>) {
        runCatching { writeFile(PlansDto(version = VERSION, entries = entries)) }
    }

    private fun validateRequest(request: StoredRouteRequest) {
        require(request.mode in MODES) { "非法出行方式：${request.mode}" }
        validateNode(request.origin)
        validateNode(request.destination)
        require(request.wayPoints.size <= MAX_WAYPOINTS) { "途经点最多 $MAX_WAYPOINTS 个" }
        request.wayPoints.forEach(::validateNode)
    }

    private fun validateNode(node: StoredRouteNode) {
        require(node.name.isNotBlank()) { "端点名称不能为空" }
        require(node.lat.isFinite() && node.lat in -90.0..90.0) { "纬度非法" }
        require(node.lng.isFinite() && node.lng in -180.0..180.0) { "经度非法" }
    }

    /**
     * 方案结构校验：与读取时的 [isStructurallyValid] 复用同一套 `SchemeDto` 规则，
     * 保存前拒绝坐标非法或字段缺失的方案，避免刚返回的句柄在下次 [load] 时被丢弃。
     */
    private fun validateSchemes(schemes: List<RouteScheme>) {
        schemes.forEachIndexed { index, scheme ->
            require(scheme.toDto().isValidShape()) {
                "方案 ${index + 1} 数据非法：坐标越界/非有限或必要字段缺失"
            }
        }
    }

    companion object {
        const val FILE_NAME = "route_plans.json"
        const val VERSION = 1

        /** 句柄有效窗口：30 分钟。 */
        const val TTL_MS: Long = 30L * 60L * 1000L

        /** 最多保留的结果份数。 */
        const val MAX_PLANS = 10

        /** 句柄最大长度（UUID 为 36；留余量但不接受任意长文本）。 */
        const val MAX_ID_LENGTH = 64

        /** 途经点硬上限（与对外契约一致）。 */
        const val MAX_WAYPOINTS = 15

        private val MODES = setOf("DRIVING", "WALKING", "BIKING", "TRANSIT")
    }
}

// ---------------- 落盘 DTO（不复用生产模型；腾讯 LatLng 不可序列化） ----------------

@Serializable
private data class PlansDto(
    val version: Int,
    val entries: List<PlanDto> = emptyList(),
)

@Serializable
private data class PlanDto(
    val routePlanId: String,
    val createdAtEpochMs: Long,
    val expiresAtEpochMs: Long,
    val mode: String,
    val request: RequestDto,
    val schemes: List<SchemeDto>,
    val warnings: List<String> = emptyList(),
)

@Serializable
private data class RequestDto(
    val mode: String,
    val origin: NodeDto,
    val destination: NodeDto,
    val wayPoints: List<NodeDto>,
    val city: String?,
    val departureEpochSec: Long?,
)

@Serializable
private data class CoordDto(val lat: Double, val lng: Double)

@Serializable
private data class NodeDto(val name: String, val lat: Double, val lng: Double)

@Serializable
private data class StationDto(val name: String, val lat: Double, val lng: Double)

@Serializable
private data class SchemeDto(
    val durationSec: Int,
    val distanceM: Int,
    val lightNum: Int?,
    val points: List<CoordDto>,
    val steps: List<StepDto>,
    val trafficLevels: List<Int> = emptyList(),
    val transitLegFailures: List<Int> = emptyList(),
)

@Serializable
private data class StepDto(
    val kind: String,
    val lineTitle: String?,
    val directionText: String?,
    val stationCount: Int?,
    val boardName: String?,
    val alightName: String?,
    val boardLoc: CoordDto?,
    val alightLoc: CoordDto?,
    val instruction: String?,
    val roadName: String?,
    val fareYuan: Double?,
    val distanceM: Int,
    val durationSec: Int,
    val points: List<CoordDto>,
    val stations: List<StationDto> = emptyList(),
    val runningStatus: Int? = null,
    val mergedTitles: List<String> = emptyList(),
    val degraded: Boolean = false,
    val boardExit: String? = null,
    val alightExit: String? = null,
)

// ---- 结构校验 ----

private val knownModes = setOf("DRIVING", "WALKING", "BIKING", "TRANSIT")
private val knownStepKinds = RouteStepKind.entries.map { it.name }.toSet()

private fun PlanDto.isStructurallyValid(): Boolean {
    if (routePlanId.isBlank() || routePlanId.length > RoutePlanStore.MAX_ID_LENGTH) return false
    if (mode !in knownModes) return false
    if (expiresAtEpochMs <= createdAtEpochMs) return false
    if (schemes.isEmpty()) return false
    if (request.mode != mode) return false
    if (!request.origin.isValid() || !request.destination.isValid()) return false
    if (request.wayPoints.size > RoutePlanStore.MAX_WAYPOINTS) return false
    if (!request.wayPoints.all { it.isValid() }) return false
    return schemes.all { it.isValidShape() }
}

private fun SchemeDto.isValidShape(): Boolean =
    points.all { it.isValid() } && steps.all { it.isValidShape() }

private fun StepDto.isValidShape(): Boolean =
    kind in knownStepKinds &&
        points.all { it.isValid() } &&
        (boardLoc == null || boardLoc.isValid()) &&
        (alightLoc == null || alightLoc.isValid()) &&
        stations.all { it.isValid() }

private fun NodeDto.isValid(): Boolean =
    name.isNotBlank() && lat.isFinite() && lat in -90.0..90.0 && lng.isFinite() && lng in -180.0..180.0

private fun CoordDto.isValid(): Boolean = lat.isFinite() && lat in -90.0..90.0 && lng.isFinite() && lng in -180.0..180.0

private fun StationDto.isValid(): Boolean =
    name.isNotBlank() && lat.isFinite() && lat in -90.0..90.0 && lng.isFinite() && lng in -180.0..180.0

// ---- DTO ↔ 模型 ----

private fun StoredRoutePlan.toDto() = PlanDto(
    routePlanId = routePlanId,
    createdAtEpochMs = createdAtEpochMs,
    expiresAtEpochMs = expiresAtEpochMs,
    mode = mode,
    request = request.toDto(),
    schemes = schemes.map { it.toDto() },
    warnings = warnings,
)

private fun StoredRouteRequest.toDto() = RequestDto(
    mode = mode,
    origin = origin.toDto(),
    destination = destination.toDto(),
    wayPoints = wayPoints.map { it.toDto() },
    city = city,
    departureEpochSec = departureEpochSec,
)

private fun StoredRouteNode.toDto() = NodeDto(name = name, lat = lat, lng = lng)

private fun NodeDto.toModel() = StoredRouteNode(name = name, lat = lat, lng = lng)

private fun CoordDto.toLatLng() = LatLng(lat, lng)

private fun LatLng.toDto() = CoordDto(lat = latitude, lng = longitude)

private fun StationLite.toDto() = StationDto(name = name, lat = lat, lng = lng)

private fun RouteScheme.toDto() = SchemeDto(
    durationSec = durationSec,
    distanceM = distanceM,
    lightNum = lightNum,
    points = points.map { it.toDto() },
    steps = steps.map { it.toDto() },
    trafficLevels = trafficLevels,
    transitLegFailures = transitLegFailures,
)

private fun RouteStepInfo.toDto() = StepDto(
    kind = kind.name,
    lineTitle = lineTitle,
    directionText = directionText,
    stationCount = stationCount,
    boardName = boardName,
    alightName = alightName,
    boardLoc = boardLoc?.toDto(),
    alightLoc = alightLoc?.toDto(),
    instruction = instruction,
    roadName = roadName,
    fareYuan = fareYuan,
    distanceM = distanceM,
    durationSec = durationSec,
    points = points.map { it.toDto() },
    stations = stations.map { it.toDto() },
    runningStatus = runningStatus,
    mergedTitles = mergedTitles,
    degraded = degraded,
    boardExit = boardExit,
    alightExit = alightExit,
)

private fun PlanDto.toModel() = StoredRoutePlan(
    routePlanId = routePlanId,
    createdAtEpochMs = createdAtEpochMs,
    expiresAtEpochMs = expiresAtEpochMs,
    mode = mode,
    request = request.toModel(),
    schemes = schemes.map { it.toModel() },
    warnings = warnings,
)

private fun RequestDto.toModel() = StoredRouteRequest(
    mode = mode,
    origin = origin.toModel(),
    destination = destination.toModel(),
    wayPoints = wayPoints.map { it.toModel() },
    city = city,
    departureEpochSec = departureEpochSec,
)

private fun SchemeDto.toModel() = RouteScheme(
    durationSec = durationSec,
    distanceM = distanceM,
    lightNum = lightNum,
    points = points.map { it.toLatLng() },
    steps = steps.map { it.toModel() },
    trafficLevels = trafficLevels,
    transitLegFailures = transitLegFailures,
)

private fun StepDto.toModel() = RouteStepInfo(
    kind = RouteStepKind.valueOf(kind),
    lineTitle = lineTitle,
    directionText = directionText,
    stationCount = stationCount,
    boardName = boardName,
    alightName = alightName,
    boardLoc = boardLoc?.toLatLng(),
    alightLoc = alightLoc?.toLatLng(),
    instruction = instruction,
    roadName = roadName,
    fareYuan = fareYuan,
    distanceM = distanceM,
    durationSec = durationSec,
    points = points.map { it.toLatLng() },
    stations = stations.map { it.toStation() },
    runningStatus = runningStatus,
    mergedTitles = mergedTitles,
    degraded = degraded,
    boardExit = boardExit,
    alightExit = alightExit,
)

private fun StationDto.toStation() = StationLite(name = name, lat = lat, lng = lng)
