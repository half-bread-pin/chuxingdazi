package com.visualzyzy.chuxingdazi.data.navi

import com.tencent.tencentmap.mapsdk.maps.model.LatLng
import com.visualzyzy.chuxingdazi.data.tencent.RouteScheme
import com.visualzyzy.chuxingdazi.data.tencent.RouteStepInfo
import com.visualzyzy.chuxingdazi.data.tencent.RouteStepKind
import com.visualzyzy.chuxingdazi.data.tencent.StationLite
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

/** 从快照恢复出的导航会话：[pending] 的 waypoints 是**剩余**途经点，段号从 0 计。 */
internal data class BusGuideSnapshot(
    val pending: PendingBusGuide,
    val index: Int,
    val degradedLegContinues: Boolean,
    val savedAt: Long,
    /** 坐过站检测窗关闭的墙钟时刻；null=无窗口（手动切段/已过期/旧版本快照）。 */
    val overshotWindowEndEpochMs: Long? = null,
)

/**
 * 公交导航会话快照（单文件 JSON，整份覆盖写）：
 * - 段号与它指向的 steps 表在同一份文件里，断链/重算改写步骤表后不会指回旧段；
 * - 目录由调用方给（生产 = noBackupFilesDir，系统不备份；单测 = 临时目录）；
 * - 版本、有效期、结构校验都在 [load] 内判定，任一不符即删除文件返回 null；
 * - 写入走临时文件 + rename 替换，写失败保留旧文件（保证 load 读到的要么是旧快照要么是新快照）。
 */
internal class BusGuidePendingStore(
    private val dir: File,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    fun save(
        pending: PendingBusGuide,
        index: Int,
        degradedLegContinues: Boolean,
        overshotWindowEndEpochMs: Long? = null,
    ): Boolean {
        val dto = SnapshotDto(
            version = VERSION,
            savedAt = clock(),
            originName = pending.originName,
            dest = pending.dest.toDto(),
            waypoints = pending.waypoints.map { it.toDto() },
            index = index,
            degradedLegContinues = degradedLegContinues,
            overshotWindowEndEpochMs = overshotWindowEndEpochMs,
            scheme = pending.scheme.toDto(),
        )
        val text = runCatching { json.encodeToString(dto) }.getOrNull() ?: return false
        val target = File(dir, FILE_NAME)
        val tmp = File(dir, "$FILE_NAME.tmp")
        return runCatching {
            dir.mkdirs()
            tmp.writeText(text, Charsets.UTF_8)
            replace(tmp, target)
        }.getOrElse {
            runCatching { tmp.delete() }
            false
        }
    }

    fun load(): BusGuideSnapshot? {
        val file = File(dir, FILE_NAME)
        if (!file.isFile) return null
        val snapshot = runCatching {
            val dto = json.decodeFromString<SnapshotDto>(file.readText(Charsets.UTF_8))
            if (!dto.isLoadable(clock())) null else dto.toSnapshot()
        }.getOrNull()
        if (snapshot == null) clear()
        return snapshot
    }

    fun clear() {
        runCatching { File(dir, FILE_NAME).delete() }
        runCatching { File(dir, "$FILE_NAME.tmp").delete() }
    }

    /**
     * 同一目录内替换：Android/Linux 的 rename 可原子覆盖已存在目标；Windows（单测环境）
     * 不允许覆盖，退化为「删旧 → 改名」。
     */
    private fun replace(tmp: File, target: File): Boolean {
        if (tmp.renameTo(target)) return true
        if (target.exists() && target.delete() && tmp.renameTo(target)) return true
        return false
    }

    private fun SnapshotDto.isLoadable(now: Long): Boolean {
        if (version != VERSION) return false
        if (now - savedAt > MAX_AGE_MS) return false
        if (scheme.steps.isEmpty()) return false
        return index in scheme.steps.indices
    }

    companion object {
        const val FILE_NAME = "bus_guide_pending.json"
        const val VERSION = 1
        const val MAX_AGE_MS = 60 * 60 * 1000L
    }
}

// ---- 落盘 DTO（不复用生产模型；坐标统一转数字对，腾讯 LatLng 不可序列化）----

private val json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

@Serializable
private data class SnapshotDto(
    val version: Int,
    val savedAt: Long,
    val originName: String,
    val dest: NodeDto,
    val waypoints: List<NodeDto>,
    val index: Int,
    val degradedLegContinues: Boolean,
    // 旧快照没有该字段 → 解码为 null（恢复时不重建坐过站窗，保守处理）
    val overshotWindowEndEpochMs: Long? = null,
    val scheme: SchemeDto,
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
    val trafficLevels: List<Int>,
    val transitLegFailures: List<Int>,
    val steps: List<StepDto>,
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
    val stations: List<StationDto>,
    val runningStatus: Int?,
    val mergedTitles: List<String>,
    val degraded: Boolean,
    val boardExit: String?,
    val alightExit: String?,
)

// ---- DTO ↔ 模型 ----

private fun LatLng.toDto() = CoordDto(lat = latitude, lng = longitude)

private fun CoordDto.toLatLng() = LatLng(lat, lng)

private fun NodeLite.toDto() = NodeDto(name = name, lat = lat, lng = lng)

private fun NodeDto.toNode() = NodeLite(name = name, lat = lat, lng = lng)

private fun StationLite.toDto() = StationDto(name = name, lat = lat, lng = lng)

private fun StationDto.toStation() = StationLite(name = name, lat = lat, lng = lng)

private fun RouteScheme.toDto() = SchemeDto(
    durationSec = durationSec,
    distanceM = distanceM,
    lightNum = lightNum,
    points = points.map { it.toDto() },
    trafficLevels = trafficLevels,
    transitLegFailures = transitLegFailures,
    steps = steps.map { it.toDto() },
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

private fun SnapshotDto.toSnapshot() = BusGuideSnapshot(
    pending = PendingBusGuide(
        scheme = scheme.toModel(),
        originName = originName,
        dest = dest.toNode(),
        waypoints = waypoints.map { it.toNode() },
    ),
    index = index,
    degradedLegContinues = degradedLegContinues,
    savedAt = savedAt,
    overshotWindowEndEpochMs = overshotWindowEndEpochMs,
)
