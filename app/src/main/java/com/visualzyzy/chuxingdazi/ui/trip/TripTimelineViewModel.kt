package com.visualzyzy.chuxingdazi.ui.trip

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.tencent.tencentmap.mapsdk.maps.model.LatLng
import com.visualzyzy.chuxingdazi.data.tencent.RoutePlanner
import com.visualzyzy.chuxingdazi.data.tencent.RouteScheme
import com.visualzyzy.chuxingdazi.data.tencent.TravelMode
import com.visualzyzy.chuxingdazi.data.db.dao.ScheduleWithPlaceRow
import com.visualzyzy.chuxingdazi.data.db.entity.CategoryEntity
import com.visualzyzy.chuxingdazi.data.db.entity.PlaceEntity
import com.visualzyzy.chuxingdazi.data.db.entity.ScheduleEntity
import com.visualzyzy.chuxingdazi.data.db.entity.TrafficLegCacheEntity
import com.visualzyzy.chuxingdazi.data.db.dao.TrafficLegDao
import com.visualzyzy.chuxingdazi.data.db.entity.TripEntity
import com.visualzyzy.chuxingdazi.data.repo.CategoryRepository
import com.visualzyzy.chuxingdazi.data.repo.PackingRepository
import com.visualzyzy.chuxingdazi.data.repo.PlaceRepository
import com.visualzyzy.chuxingdazi.data.repo.ScheduleNotFoundException
import com.visualzyzy.chuxingdazi.data.repo.TripRepository
import com.visualzyzy.chuxingdazi.data.repo.TripScheduleRange
import com.visualzyzy.chuxingdazi.data.repo.VersionConflictException
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.LocalDate
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal data class TripDateChange(
    val tripId: String,
    val tripVersion: Long,
    val start: String,
    val end: String,
    val affected: List<ScheduleWithPlaceRow>,
)

/**
 * S14 行程时间轴。
 * 数据刷新策略：所有写操作走本 VM，写完 suspend 重查一次（schedule 表没有 observe 流，够用且省一条 DAO）。
 */
@HiltViewModel
class TripTimelineViewModel @Inject constructor(
    private val tripRepository: TripRepository,
    private val placeRepository: PlaceRepository,
    private val trafficLegDao: TrafficLegDao,
    categoryRepository: CategoryRepository,
    private val packingRepository: PackingRepository,
    @dagger.hilt.android.qualifiers.ApplicationContext private val appContext: android.content.Context,
) : ViewModel() {

    val trip = MutableStateFlow<TripEntity?>(null)
    val schedules = MutableStateFlow<List<ScheduleWithPlaceRow>>(emptyList())
    val pendingPlaces = MutableStateFlow<List<PlaceEntity>>(emptyList())
    val tripPlaces = MutableStateFlow<List<PlaceEntity>>(emptyList())

    /** 全部点位（S25「＋添加」候选池，屏层过滤已在行程的）。 */
    val allPlaces: StateFlow<List<PlaceEntity>?> = placeRepository.observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    val categoriesById: StateFlow<Map<String, CategoryEntity>> = categoryRepository.observeAll()
        .map { list -> list.associateBy { it.id } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    /** S14 顶栏物资清单入口计数（响应式 Room Flow，清单页写入后返回即最新）。 */
    fun packingCountFlow(tripId: String): Flow<com.visualzyzy.chuxingdazi.data.db.dao.PackingCountRow> =
        packingRepository.observeCount(tripId)

    // ---------- 交通腿（用户点击计算，结果缓存于 traffic_leg_cache） ----------

    /** 缓存 key = "fromId_toId_MODE"。 */
    fun legKey(fromPlaceId: String, toPlaceId: String, mode: String) = "${fromPlaceId}_${toPlaceId}_$mode"

    val legCache: StateFlow<Map<String, TrafficLegCacheEntity>> = trafficLegDao.observeAll()
        .map { list -> list.associateBy { it.id } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    private val _computingLegs = MutableStateFlow<Set<String>>(emptySet())
    val computingLegs: StateFlow<Set<String>> = _computingLegs.asStateFlow()

    /**
     * 一次性提示（计算失败等），屏层收了 Toast。
     * 缓冲 Channel：无订阅者时保留最近事件，之后订阅仍能收到；
     * 订阅者消费后即移除，不会向新订阅者重放旧提示。
     * 缓冲满时丢弃最旧事件（DROP_OLDEST），发送不挂起，不会卡住算路清理或写锁。
     */
    private val _legEvents = Channel<String>(
        capacity = Channel.BUFFERED,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val legEvents = _legEvents.receiveAsFlow()

    /**
     * 写入失败的一次性提示。版本冲突说明数据刚被 AppFunctions/另一处改过，
     * 提示用户重试（随后 [refresh] 已把界面刷到最新状态），不静默吞掉。
     * 缓冲 Channel 保留最近事件供界面重建/收集前发出的事件；缓冲满时丢弃最旧事件（DROP_OLDEST），
     * 发送不挂起，不会持写锁等待消费而导致后续写操作卡死。
     */
    private val _writeEvents = Channel<String>(
        capacity = Channel.BUFFERED,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val writeEvents = _writeEvents.receiveAsFlow()

    /** 单段算路入口：单测可替换以验证取消传播与异常降级。 */
    internal var planLeg: suspend (TravelMode, LatLng, LatLng) -> RouteScheme? = { mode, from, to ->
        RoutePlanner.planLeg(
            context = appContext,
            mode = mode,
            from = from,
            to = to,
            city = "全国",
        )
    }

    /**
     * 调腾讯检索按所选方式算一段（结果按当前时刻/当前路况；公交不支持传出发时间）。
     * 失败提示经 [legEvents] 发送，缓冲满时丢弃最旧事件，不会挂起计算流程与清理计算中标记。
     */
    fun computeLeg(from: PlaceEntity, to: PlaceEntity, mode: TravelMode) {
        val key = legKey(from.id, to.id, mode.name)
        if (key in _computingLegs.value) return
        _computingLegs.value = _computingLegs.value + key
        viewModelScope.launch {
            try {
                val scheme = try {
                    planLeg(mode, LatLng(from.lat, from.lng), LatLng(to.lat, to.lng))
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (error: Exception) {
                    null
                }
                if (scheme != null) {
                    trafficLegDao.upsert(
                        TrafficLegCacheEntity(
                            id = key,
                            fromPlaceId = from.id,
                            toPlaceId = to.id,
                            mode = mode.name,
                            minutes = (scheme.durationSec / 60).coerceAtLeast(1),
                            distanceM = scheme.distanceM,
                            createdAt = System.currentTimeMillis(),
                        ),
                    )
                } else {
                    _legEvents.send("未能计算路线，请检查网络后重试")
                }
            } finally {
                _computingLegs.value = _computingLegs.value - key
            }
        }
    }

    /** 用户手动填写用时（去百度地图 App 按实际时刻查完回来填；不覆盖自动查询结果，存 MANUAL 档）。 */
    fun saveManualLeg(from: PlaceEntity, to: PlaceEntity, minutes: Int) {
        if (minutes <= 0) return
        viewModelScope.launch {
            trafficLegDao.upsert(
                TrafficLegCacheEntity(
                    id = legKey(from.id, to.id, "MANUAL"),
                    fromPlaceId = from.id,
                    toPlaceId = to.id,
                    mode = "MANUAL",
                    minutes = minutes,
                    distanceM = 0,
                    createdAt = System.currentTimeMillis(),
                ),
            )
        }
    }

    /** 清除这一对点位的全部交通腿结果（各方式 + 手填）。 */
    fun clearLeg(fromPlaceId: String, toPlaceId: String) {
        viewModelScope.launch {
            (TravelMode.entries.map { it.name } + "MANUAL").forEach { mode ->
                trafficLegDao.delete(legKey(fromPlaceId, toPlaceId, mode))
            }
        }
    }

    private var tripId: String = ""

    /**
     * 时间轴写操作串行化：读完最新状态再算目标时间与前置版本，写完刷新状态流后才释放。
     * 写操作中的提示发送采用丢弃最旧事件语义，事件缓冲满不会持锁挂起。
     */
    private val writeMutex = Mutex()

    private fun launchWrite(block: suspend () -> Unit) {
        viewModelScope.launch {
            writeMutex.withLock { block() }
        }
    }

    private suspend fun refreshNow() {
        val id = tripId
        if (id.isBlank()) return
        trip.value = tripRepository.getById(id)
        schedules.value = tripRepository.schedulesForTrip(id)
        pendingPlaces.value = tripRepository.unscheduledPlaces(id)
        tripPlaces.value = tripRepository.placesForTrip(id)
    }

    fun load(id: String) {
        if (tripId == id && trip.value != null) return
        tripId = id
        refresh()
    }

    fun refresh() {
        if (tripId.isBlank()) return
        launchWrite { refreshNow() }
    }

    /** S25「＋添加」：把点位库里的点位加入本行程（进待安排池）。 */
    fun addPlacesToTrip(placeIds: List<String>, onDone: ((String?) -> Unit)? = null) {
        if (placeIds.isEmpty()) return
        launchWrite {
            val error = try {
                // 关系幂等：全部已存在时不写库、不推进聚合版本。
                tripRepository.addPlacesVersioned(tripId, placeIds)
                null
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (e: Exception) {
                writeFailureText(e)
            }
            refreshAfterWrite()
            if (onDone != null) onDone(error) else if (error != null) _writeEvents.send(error)
        }
    }

    /**
     * 上移/下移：与时间序相邻的安排交换开始时间，各自保持原时长。
     * 只有同一天内的相邻段可交换；相邻段在另一天时不写库，只在 [writeEvents] 给出提示。
     * 当前无 UI 调用入口，保留供后续恢复。
     * @param direction -1=上移（更早），+1=下移（更晚）
     */
    fun moveSchedule(scheduleId: String, direction: Int) {
        launchWrite {
            val rows = schedules.value.sortedBy {
                TripTime.absMinutes(TripTime.dayOffset(TripTime.tripStart(trip.value?.startDate), it.schedule.planDate), it.schedule.startMin)
            }
            val idx = rows.indexOfFirst { it.schedule.id == scheduleId }
            val target = idx + direction
            if (idx < 0 || target !in rows.indices) return@launchWrite
            val cur = rows[idx].schedule
            val other = rows[target].schedule
            // 同日才交换：把对方的开始时间借过来，各自保持原时长；跨天相邻段直接说明原因。
            if (cur.planDate != other.planDate) {
                _writeEvents.send("跨天的相邻安排不能直接交换")
                return@launchWrite
            }
            val curDuration = cur.endMin - cur.startMin
            val otherDuration = other.endMin - other.startMin
            // 同一事务交换两段开始时间：任一版本过期则两段都不写，不会留下半交换。
            val curTarget = cur.copy(startMin = other.startMin, endMin = other.startMin + curDuration)
            val otherTarget = other.copy(startMin = cur.startMin, endMin = cur.startMin + otherDuration)
            try {
                tripRepository.swapScheduleStarts(curTarget, cur.updatedAt, otherTarget, other.updatedAt)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (e: Exception) {
                _writeEvents.send(writeFailureText(e))
            }
            refreshNow()
        }
    }

    /**
     * 色块拖拽/卡片按钮 → 整段平移（15 分钟吸附由 UI 算好）。跨 0 点时换算 plan_date。
     * 所有入口统一走带行程日期区间校验与版本校验的写入；未传期望版本时以写锁内当前读到的最新版本为期望。
     * 成功后的移动反馈与是否显式传入期望版本无关。
     */
    fun shiftSchedule(scheduleId: String, deltaMin: Int, expectedScheduleUpdatedAt: Long? = null) {
        if (deltaMin == 0) return
        launchWrite {
            val current = schedules.value.firstOrNull { it.schedule.id == scheduleId }?.schedule
            if (current == null) {
                if (expectedScheduleUpdatedAt != null) _writeEvents.send("这段安排已被取消")
                return@launchWrite
            }
            val currentDate = runCatching { LocalDate.parse(current.planDate) }.getOrNull()
            if (currentDate == null) {
                _writeEvents.send("安排日期无法解析，无法移动")
                return@launchWrite
            }
            val shiftedStart = current.startMin + deltaMin
            val dayDelta = Math.floorDiv(shiftedStart, TripTime.MIN_PER_DAY)
            val newStart = Math.floorMod(shiftedStart, TripTime.MIN_PER_DAY)
            val newDate = currentDate.plusDays(dayDelta.toLong())
            val target = current.copy(
                planDate = newDate.toString(),
                startMin = newStart,
                endMin = newStart + (current.endMin - current.startMin),
            )
            try {
                tripRepository.shiftScheduleWithinTripVersioned(
                    target,
                    expectedScheduleUpdatedAt ?: current.updatedAt,
                )
                _writeEvents.send("已移动至 ${scheduleRangeText(target)}")
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (e: Exception) {
                _writeEvents.send(writeFailureText(e))
            }
            refreshAfterWrite()
        }
    }

    /**
     * 拖色块上下边缘改时间：edge 0=上边缘改开始（结束保持），1=下边缘改结束（开始保持）。
     * 最短时长可为 0 分钟（开始=结束）；拖拽 15 分钟吸附不变。
     * 改开始跨 0 点时换算 plan_date，改结束保持与 shiftSchedule 相同的 endMin 直加约定。
     */
    fun resizeSchedule(scheduleId: String, edge: Int, deltaMin: Int) {
        if (deltaMin == 0) return
        launchWrite {
            val row = schedules.value.firstOrNull { it.schedule.id == scheduleId } ?: return@launchWrite
            val sch = row.schedule
            val tripStart = TripTime.tripStart(trip.value?.startDate)
            val dayOffset = runCatching { TripTime.dayOffset(tripStart, sch.planDate) }.getOrNull()
            if (dayOffset == null) {
                _writeEvents.send("安排日期无法解析，无法调整时间")
                return@launchWrite
            }
            if (edge == 0) {
                val absStart = TripTime.absMinutes(dayOffset, sch.startMin) + deltaMin
                val absEnd = TripTime.absMinutes(dayOffset, sch.endMin)
                if (absStart < 0 || absEnd - absStart < 0) return@launchWrite
                val (newDayOffset, newStartMin) = TripTime.splitAbs(absStart)
                // 上边缘跨零点改 planDate 时，结束时刻按绝对值保持不变，endMin 换算到新 planDate 基准。
                val newEndMin = absEnd - newDayOffset * TripTime.MIN_PER_DAY
                if (newEndMin < newStartMin) return@launchWrite
                try {
                    tripRepository.shiftScheduleWithinTripVersioned(
                        sch.copy(
                            planDate = tripStart.plusDays(newDayOffset.toLong()).toString(),
                            startMin = newStartMin,
                            endMin = newEndMin,
                        ),
                        sch.updatedAt,
                    )
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (e: Exception) {
                    _writeEvents.send(writeFailureText(e))
                }
            } else {
                val newEnd = sch.endMin + deltaMin
                if (newEnd < sch.startMin) return@launchWrite
                try {
                    tripRepository.shiftScheduleWithinTripVersioned(
                        sch.copy(endMin = newEnd),
                        sch.updatedAt,
                    )
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (e: Exception) {
                    _writeEvents.send(writeFailureText(e))
                }
            }
            refreshNow()
        }
    }

    /** S15「移出时间轴」：只删这一段，不动点位。 */
    fun removeSchedule(scheduleId: String, expectedScheduleUpdatedAt: Long, onDone: ((String?) -> Unit)? = null) {
        launchWrite {
            val error = try {
                tripRepository.deleteScheduleVersioned(scheduleId, expectedScheduleUpdatedAt)
                null
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: ScheduleNotFoundException) {
                "这段安排已被取消"
            } catch (e: Exception) {
                writeFailureText(e)
            }
            refreshAfterWrite()
            if (onDone != null) onDone(error) else if (error != null) _writeEvents.send(error)
        }
    }

    /** 编辑使用打开面板时的安排版本，新建传 null。 */
    fun saveSchedule(
        schedule: ScheduleEntity,
        expectedScheduleUpdatedAt: Long?,
        onDone: (Boolean, String?) -> Unit,
    ) {
        launchWrite {
            val failureMessage = try {
                if (expectedScheduleUpdatedAt == null) {
                    val expected = trip.value?.takeIf { it.id == schedule.tripId }?.updatedAt
                        ?: tripRepository.getById(schedule.tripId)?.updatedAt
                        ?: error("行程不存在")
                    tripRepository.addScheduleVersioned(schedule, expected)
                } else {
                    tripRepository.updateScheduleVersioned(schedule, expectedScheduleUpdatedAt)
                }
                null
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: ScheduleNotFoundException) {
                "这段安排已被取消，请关闭面板"
            } catch (e: VersionConflictException) {
                if (expectedScheduleUpdatedAt != null) {
                    "这段安排已被修改，请关闭面板后重新打开"
                } else {
                    writeFailureText(e)
                }
            } catch (e: Exception) {
                writeFailureText(e)
            }
            refreshAfterWrite()
            onDone(failureMessage == null, failureMessage)
        }
    }

    internal fun previewTripDates(start: LocalDate, end: LocalDate, onDone: (Result<TripDateChange>) -> Unit) {
        val id = tripId
        launchWrite {
            val result = try {
                require(!end.isBefore(start)) { "结束日期不能早于开始日期" }
                val current = tripRepository.getById(id) ?: error("行程不存在")
                val startDate = start.toString()
                val endDate = end.toString()
                val affected = if (current.startDate == startDate && current.endDate == endDate) {
                    emptyList()
                } else {
                    tripRepository.schedulesForTrip(id).filter {
                        TripScheduleRange.fitsWithin(it.schedule, startDate, endDate) == false
                    }
                }
                Result.success(TripDateChange(id, current.updatedAt, startDate, endDate, affected))
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                Result.failure(error)
            }
            onDone(result)
        }
    }

    internal fun confirmTripDates(preview: TripDateChange, onDone: (Result<Int>) -> Unit) {
        launchWrite {
            val result = try {
                require(preview.tripId == tripId) { "行程已切换，请重新选择日期" }
                val saved = tripRepository.updateTripVersioned(
                    tripId = preview.tripId,
                    expectedUpdatedAt = preview.tripVersion,
                    newName = null,
                    startDate = preview.start,
                    endDate = preview.end,
                )
                Result.success(saved.removedSchedules)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: VersionConflictException) {
                Result.failure(IllegalStateException("行程或安排已变化，请重新选择日期并核对影响"))
            } catch (error: Exception) {
                Result.failure(error)
            }
            refreshAfterWrite()
            onDone(result)
        }
    }

    private suspend fun refreshAfterWrite() {
        try {
            refreshNow()
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            _writeEvents.send("时间轴刷新失败，请重新进入行程")
        }
    }

    /**
     * 「选定这几天」——为未定日期（或任意）行程显式设置起止日期。
     * 区间外的安排随改日期移回待安排（repo 同事务删除），removed>0 时经 onRemoved 回调给屏层弹
     * Toast 说明（安排静默消失会让人困惑）。
     *
     * expectedUpdatedAt 取串行写锁内看到的最新行程版本（之前成功写入已在锁内刷新状态流）；
     * 没有加载过就从库里现读一次再立即写入。真正并发时（AppFunctions 或另一次操作抢先）
     * 会返回冲突并刷新界面，由用户重试。
     */
    fun setTripDates(startDate: String, endDate: String, onRemoved: ((Int) -> Unit)? = null) {
        val id = tripId
        if (id.isBlank()) return
        launchWrite {
            val expected = trip.value?.updatedAt ?: tripRepository.getById(id)?.updatedAt
            if (expected == null) return@launchWrite
            try {
                val result = tripRepository.updateTripVersioned(
                    tripId = id,
                    expectedUpdatedAt = expected,
                    newName = null,
                    startDate = startDate,
                    endDate = endDate,
                )
                refreshNow()
                onRemoved?.invoke(result.removedSchedules)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (e: VersionConflictException) {
                _writeEvents.send("行程刚被其他操作修改，日期没有改成功，请重试")
                refreshNow()
            } catch (e: Exception) {
                _writeEvents.send(writeFailureText(e))
                refreshNow()
            }
        }
    }

    /** 写入失败的提示文案：冲突单独说明，其余沿用异常消息，避免把冲突说成“保存失败”。 */
    private fun writeFailureText(error: Throwable): String = when (error) {
        is VersionConflictException -> "数据刚被其他操作修改，本次没有保存，请重试"
        else -> error.message ?: "保存失败"
    }

    /**
     * 「按这天走」——某天的安排数：
     * plan_date ≤ d 且跨天段（end_min-1）/1440 天后仍 ≥ d 的都算覆盖到 d。
     */
    fun schedulesOnDay(date: String): List<ScheduleWithPlaceRow> {
        val d = runCatching { java.time.LocalDate.parse(date) }.getOrNull() ?: return emptyList()
        return schedules.value.filter { row ->
            val pd = runCatching { java.time.LocalDate.parse(row.schedule.planDate) }.getOrNull() ?: return@filter false
            val endD = pd.plusDays(((row.schedule.endMin - 1) / 1440).toLong())
            !pd.isAfter(d) && !endD.isBefore(d)
        }
    }

    fun toggleVisited(place: PlaceEntity) {
        launchWrite {
            val current = placeRepository.getById(place.id)
            if (current == null) {
                _writeEvents.send("点位已被删除，到访状态没有保存")
                refreshNow()
                return@launchWrite
            }
            // 读当前版本后立即带版本写入（同进程串行交互）；被抢先时只提示，不覆盖
            val now = System.currentTimeMillis()
            val target = !current.visited
            try {
                placeRepository.updateVersioned(place.id, current.updatedAt) {
                    it.copy(visited = target, visitedAt = if (target) now else null)
                }
            } catch (e: VersionConflictException) {
                _writeEvents.send("点位刚被其他操作修改，到访状态没有保存，请重试")
            } catch (e: IllegalArgumentException) {
                _writeEvents.send("点位已被删除，到访状态没有保存")
            }
            refreshNow()
        }
    }

    /** S15 新建一段的默认时间（分类常用时段，event 读 field_values）。 */
    fun defaultTimesFor(place: PlaceEntity, category: CategoryEntity?, tripStart: LocalDate): Pair<Int, Int> {
        // 1) 活动类 field_values 里已有 startAt/endAt → 优先用
        place.fieldValues?.let { json ->
            val parsed = parseEventTimes(json)
            if (parsed != null) return parsed
        }
        // 2) 分类常用时段
        val start = when {
            category?.name?.contains("美食") == true || category?.name?.contains("餐") == true -> 11 * 60 + 30
            category?.name?.contains("住宿") == true || category?.name?.contains("酒店") == true -> 20 * 60
            else -> 9 * 60
        }
        return Pair(start, start + 120)
    }

    private fun parseEventTimes(json: String): Pair<Int, Int>? {
        return try {
            val obj = kotlinx.serialization.json.Json.parseToJsonElement(json)
                as? kotlinx.serialization.json.JsonObject ?: return null
            val start = obj["startAt"]?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }
            val end = obj["endAt"]?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }
            val startMin = timeToMinutes(start) ?: return null
            val endMin = timeToMinutes(end) ?: (startMin + 120)
            Pair(startMin, maxOf(endMin, startMin + 15))
        } catch (e: Exception) {
            null
        }
    }

    private fun timeToMinutes(text: String?): Int? {
        if (text.isNullOrBlank()) return null
        val m = Regex("(\\d{1,2}):(\\d{2})").find(text) ?: return null
        val h = m.groupValues[1].toInt()
        val min = m.groupValues[2].toInt()
        if (h !in 0..23 || min !in 0..59) return null
        return h * 60 + min
    }
}
