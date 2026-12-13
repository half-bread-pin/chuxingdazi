package com.visualzyzy.chuxingdazi.data.appfunctions.domain

import com.visualzyzy.chuxingdazi.data.appfunctions.common.AppFunctionFailure
import com.visualzyzy.chuxingdazi.data.appfunctions.common.AppFunctionWriteGate
import com.visualzyzy.chuxingdazi.data.appfunctions.common.CanonicalParams
import com.visualzyzy.chuxingdazi.data.appfunctions.common.ConfirmationBinding
import com.visualzyzy.chuxingdazi.data.appfunctions.common.ConfirmationResult
import com.visualzyzy.chuxingdazi.data.appfunctions.common.ConfirmationStore
import com.visualzyzy.chuxingdazi.data.appfunctions.common.Paging
import com.visualzyzy.chuxingdazi.data.appfunctions.common.RequestLedger
import com.visualzyzy.chuxingdazi.data.appfunctions.model.AddPackingItemParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.AddPackingItemResult
import com.visualzyzy.chuxingdazi.data.appfunctions.model.AddPlacesToTripParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.AddPlacesToTripResult
import com.visualzyzy.chuxingdazi.data.appfunctions.model.CancelScheduleSegmentParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.CancelScheduleSegmentResult
import com.visualzyzy.chuxingdazi.data.appfunctions.model.CreateTripParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.CreateTripResult
import com.visualzyzy.chuxingdazi.data.appfunctions.model.GetPackingItemsParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.GetTripDetailsParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.GetTripsParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.PackingItemSummary
import com.visualzyzy.chuxingdazi.data.appfunctions.model.PackingPage
import com.visualzyzy.chuxingdazi.data.appfunctions.model.RemovePlaceFromTripParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.RemovePlaceFromTripResult
import com.visualzyzy.chuxingdazi.data.appfunctions.model.RescheduleSegmentParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.RescheduleSegmentResult
import com.visualzyzy.chuxingdazi.data.appfunctions.model.ScheduleSegmentParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.ScheduleSegmentResult
import com.visualzyzy.chuxingdazi.data.appfunctions.model.ScheduleSnapshot
import com.visualzyzy.chuxingdazi.data.appfunctions.model.ScheduleSummary
import com.visualzyzy.chuxingdazi.data.appfunctions.model.SetPackingItemDoneParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.SetPackingItemDoneResult
import com.visualzyzy.chuxingdazi.data.appfunctions.model.TripDaySchedules
import com.visualzyzy.chuxingdazi.data.appfunctions.model.TripDetails
import com.visualzyzy.chuxingdazi.data.appfunctions.model.TripPage
import com.visualzyzy.chuxingdazi.data.appfunctions.model.TripPlaceSummary
import com.visualzyzy.chuxingdazi.data.appfunctions.model.TripSummary
import com.visualzyzy.chuxingdazi.data.appfunctions.model.UpdateTripParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.UpdateTripResult
import com.visualzyzy.chuxingdazi.data.db.dao.PackingCountRow
import com.visualzyzy.chuxingdazi.data.db.dao.ScheduleWithPlaceRow
import com.visualzyzy.chuxingdazi.data.db.entity.PackingItemEntity
import com.visualzyzy.chuxingdazi.data.db.entity.PlaceEntity
import com.visualzyzy.chuxingdazi.data.db.entity.ScheduleEntity
import com.visualzyzy.chuxingdazi.data.db.entity.TripEntity
import com.visualzyzy.chuxingdazi.data.repo.InvalidScheduleException
import com.visualzyzy.chuxingdazi.data.repo.PACKING_NAME_MAX_WIDTH
import com.visualzyzy.chuxingdazi.data.repo.PackingRepository
import com.visualzyzy.chuxingdazi.data.repo.PlaceRepository
import com.visualzyzy.chuxingdazi.data.repo.ScheduleRepository
import com.visualzyzy.chuxingdazi.data.repo.TripRepository
import com.visualzyzy.chuxingdazi.data.repo.TripScheduleRange
import com.visualzyzy.chuxingdazi.data.repo.VersionConflictException
import java.security.MessageDigest
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeParseException
import java.time.temporal.ChronoUnit
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.yield
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive

/**
 * 行程本体域的应用服务：行程列表/创建/详情、批量加入点位、移出点位与改行程。
 *
 * 约定与既有域一致：
 * - 不引用 `androidx.appfunctions` 类型，也不标 `@RequiresApi(36)`；只抛内部
 *   [AppFunctionFailure]，由入口薄层映射为官方异常；
 * - 创建型（`createTrip`）由 [RequestLedger.execute] 内部持写闸门，账本与行程/成员同事务；
 * - 非账本写入（`updateTrip` / `addPlacesToTrip` / `removePlaceFromTrip`）由本服务显式进入
 *   [AppFunctionWriteGate]，再调用 P3.5 的 `*Versioned` 方法（它们内部同事务做版本比对与写入，
 *   不自己取闸门）；
 * - 危险操作（改日期把安排挤出行程、移出有安排的点位）走两阶段确认：第一次只算影响并签发
 *   2 分钟一次性 token，带 token 重调时在**同一道闸门内** `consume → 重查版本与影响 → 写入`。
 *
 * token 绑定内容（[ConfirmationBinding]）：
 * - `functionName` + `targetId`（行程 id；移出点位另由参数摘要覆盖 placeId）
 * - `paramsDigest`：生效参数的规范化摘要
 * - `versions`：行程聚合版本、受影响段数、受影响各段 `(scheduleId, updatedAt)` 的稳定哈希
 *
 * 因此预览后若行程聚合版本变了，确认调用先返回 `CONFLICT`（重新读取后再改）；
 * 若行程版本未变、仅段数或任一段版本变了，旧 token 匹配失败，返回 `REQUIRES_CONFIRMATION`，
 * 必须重新预览。
 */
class TripAppOperations @Inject constructor(
    private val tripRepository: TripRepository,
    private val placeRepository: PlaceRepository,
    private val packingRepository: PackingRepository,
    private val scheduleRepository: ScheduleRepository,
    private val ledger: RequestLedger,
    private val confirmationStore: ConfirmationStore,
) {

    /**
     * 分页返回行程摘要。
     *
     * 排序（`createdAt ASC, id ASC`）与点位数、安排数、物资已备/总数都在 SQL 内一次取回，
     * 页行与总数同一次读事务读取。
     */
    suspend fun getTrips(params: GetTripsParams): TripPage {
        val request = Paging.resolve(params.offset, params.limit)
        val page = tripRepository.pageWithCounts(request.offset, request.limit)
        val items = page.items.map { row ->
            row.trip.toSummary(
                placeCount = row.placeCount,
                scheduleCount = row.scheduleCount,
                packingDone = row.packingDone,
                packingTotal = row.packingTotal,
            )
        }
        return TripPage(
            items = items,
            total = page.total,
            offset = request.offset,
            limit = request.limit,
            hasMore = request.offset + items.size < page.total,
        )
    }

    /**
     * 新建行程（可带初始点位）。
     *
     * 同一 `requestId` + 同参数重放首次结果，不重复建行程；同 `requestId` + 不同参数按参数
     * 冲突拒绝。点位存在性预检、行程插入、成员关系与账本都在同一个事务内，任一步失败整体回滚。
     */
    suspend fun createTrip(params: CreateTripParams): CreateTripResult {
        val requestId = params.requestId?.trim().orEmpty()
        if (requestId.isEmpty()) {
            throw AppFunctionFailure.invalidArgument("requestId 不能为空；同一次创建的重试复用同一 requestId，新建另一个对象才换新值")
        }
        val normalized = CanonicalParams.normalizeName(params.name.orEmpty(), TRIP_NAME_MAX_WIDTH, label = "行程名称")
        val startDate = params.startDate
        val endDate = params.endDate
        if ((startDate == null) != (endDate == null)) {
            throw AppFunctionFailure.invalidArgument("startDate 与 endDate 必须同时提供或同时省略")
        }
        if (startDate != null && endDate != null && endDate.isBefore(startDate)) {
            throw AppFunctionFailure.invalidArgument("结束日期不能早于开始日期；请调整 endDate 不早于 startDate")
        }
        val initialPlaceIds = CanonicalParams.canonicalSet(params.initialPlaceIds.orEmpty())
        val digest = CanonicalParams.digestOf(
            "name" to JsonPrimitive(normalized.value),
            "startDate" to CanonicalParams.nullableText(startDate?.toString()),
            "endDate" to CanonicalParams.nullableText(endDate?.toString()),
            "initialPlaceIds" to CanonicalParams.stringsJson(initialPlaceIds),
        )

        val outcome = ledger.execute(
            functionName = FUNCTION_CREATE_TRIP,
            requestId = requestId,
            paramsDigest = digest,
            serializer = CreateTripResult.serializer(),
        ) {
            initialPlaceIds.forEach { placeId ->
                if (placeRepository.getById(placeId) == null) {
                    throw AppFunctionFailure.elementNotFound("点位不存在：$placeId；请先调用 getPlaceDetails 确认 placeId 是否最新（可能已被删除）")
                }
            }
            val trip = tripRepository.create(
                name = normalized.value,
                startDate = startDate?.toString(),
                endDate = endDate?.toString(),
                initialPlaceIds = initialPlaceIds,
            )
            CreateTripResult(
                trip = trip.toSummary(
                    placeCount = initialPlaceIds.size,
                    scheduleCount = 0,
                    packingDone = 0,
                    packingTotal = 0,
                ),
                nameTruncated = normalized.truncated,
            )
        }
        return outcome.value
    }

    /**
     * 行程完整详情：行程摘要、全部点位、按开始日分组的安排、待安排池。
     *
     * 跨天段换算成绝对起止日期时间；安排最多返回 500 段，超出时 `scheduleTruncated=true`，
     * `scheduleTotal` 仍是截断前的总数。同时返回聚合版本与每段版本，供后续写入使用。
     */
    suspend fun getTripDetails(params: GetTripDetailsParams): TripDetails {
        val tripId = requireId(params.tripId, "行程 tripId")
        val trip = tripRepository.getById(tripId)
            ?: throw AppFunctionFailure.elementNotFound("行程不存在；请先调用 getTrips 确认 tripId 是否最新（可能已被删除）")
        val places = tripRepository.placesForTrip(tripId)
        val addedAt = tripRepository.membersForTrip(tripId).associate { it.placeId to it.addedAt }

        val allSchedules = tripRepository.schedulesForTrip(tripId)
            .map { it.toScheduleSummary() }
            .sortedWith(SCHEDULE_ORDER)
        val retained = allSchedules.take(MAX_DETAIL_SCHEDULES)
        val days = retained
            .groupBy { it.startAt.toLocalDate() }
            .toSortedMap()
            .map { (day, segments) -> TripDaySchedules(day = day, segments = segments) }

        val unscheduled = tripRepository.unscheduledPlaces(tripId)
            .sortedWith(placeOrder(addedAt))
            .map { it.toTripPlaceSummary(addedAt[it.id] ?: 0L) }
        val packing = packingRepository.observeCount(tripId).first()

        return TripDetails(
            trip = trip.toSummary(
                placeCount = places.size,
                scheduleCount = allSchedules.size,
                packingDone = packing.done,
                packingTotal = packing.total,
            ),
            places = places.sortedWith(placeOrder(addedAt)).map {
                it.toTripPlaceSummary(addedAt[it.id] ?: 0L)
            },
            days = days,
            unscheduled = unscheduled,
            scheduleTotal = allSchedules.size,
            scheduleTruncated = allSchedules.size > MAX_DETAIL_SCHEDULES,
        )
    }

    /**
     * 修改行程名称和/或日期，带行程聚合版本前置条件。
     *
     * 危险变更 = 提供的日期区间会让现有安排不能完整落在区间内（任一端伸出即算）。第一次不带 token
     * 只计算影响、不写库，返回 `REQUIRES_CONFIRMATION` 与 2 分钟一次性 token；带 token 重调时在同一道写
     * 闸门内 `consume → 重查版本与影响 → 写入`，任一绑定项变化都重新要求预览。影响为 0 时
     * 不需要 token、直接执行。名称/日期与当前值相同时视为幂等，不推进版本。
     */
    suspend fun updateTrip(params: UpdateTripParams): UpdateTripResult {
        val tripId = requireId(params.tripId, "行程 tripId")
        val expected = params.expectedUpdatedAt ?: 0L
        if (expected <= 0) {
            throw AppFunctionFailure.invalidArgument("expectedUpdatedAt 必须是正数；请先调用 getTripDetails 读取最新 updatedAt 后原样回传，不要传 0 或自造")
        }
        if (params.name == null && params.dateRange == null) {
            throw AppFunctionFailure.invalidArgument("至少提供 name 或 dateRange；请至少传入其中一项")
        }
        val normalized = params.name?.let {
            CanonicalParams.normalizeName(it, TRIP_NAME_MAX_WIDTH, label = "行程名称")
        }
        val dates = params.dateRange?.let {
            val start = it.startDate
                ?: throw AppFunctionFailure.invalidArgument("dateRange 必须同时提供 startDate 与 endDate；请补齐另一侧")
            val end = it.endDate
                ?: throw AppFunctionFailure.invalidArgument("dateRange 必须同时提供 startDate 与 endDate；请补齐另一侧")
            if (end.isBefore(start)) {
                throw AppFunctionFailure.invalidArgument("结束日期不能早于开始日期；请调整 endDate 不早于 startDate")
            }
            start.toString() to end.toString()
        }
        val digest = CanonicalParams.digestOf(
            "name" to (normalized?.value?.let { JsonPrimitive(it) } ?: JsonNull),
            "startDate" to CanonicalParams.nullableText(dates?.first),
            "endDate" to CanonicalParams.nullableText(dates?.second),
        )
        val token = params.confirmationToken?.trim()?.takeIf { it.isNotEmpty() }
        val nameTruncated = normalized?.truncated == true

        return AppFunctionWriteGate.withWriteAccess {
            val current = tripRepository.getById(tripId)
                ?: throw AppFunctionFailure.elementNotFound("行程不存在；请先调用 getTrips 确认 tripId 是否最新（可能已被删除）")
            if (current.updatedAt != expected) {
                return@withWriteAccess conflictUpdate(current, nameTruncated)
            }

            val affected = outOfRange(tripId, current, dates)
            if (affected.isEmpty()) {
                // 影响为 0：不需要确认，直接进入版本化写入（幂等无变化由仓储层处理）。
                return@withWriteAccess applyUpdate(tripId, expected, normalized?.value, dates, 0, nameTruncated)
            }

            if (token == null) {
                return@withWriteAccess previewUpdate(
                    tripId = tripId,
                    digest = digest,
                    current = current,
                    affected = affected,
                    nameTruncated = nameTruncated,
                )
            }

            val binding = bindingFor(FUNCTION_UPDATE_TRIP, tripId, digest, current.updatedAt, affected)
            if (confirmationStore.consume(token, binding) != ConfirmationResult.CONSUMED) {
                return@withWriteAccess repreviewUpdate(
                    tripId = tripId,
                    expected = expected,
                    digest = digest,
                    normalizedName = normalized?.value,
                    dates = dates,
                    nameTruncated = nameTruncated,
                )
            }
            try {
                val write = tripRepository.updateTripVersioned(
                    tripId = tripId,
                    expectedUpdatedAt = expected,
                    newName = normalized?.value,
                    startDate = dates?.first,
                    endDate = dates?.second,
                )
                UpdateTripResult(
                    status = STATUS_APPLIED,
                    trip = summaryFor(write.trip),
                    affectedSegments = affected.size,
                    movedBackToUnscheduled = write.removedSchedules,
                    confirmationToken = null,
                    nameTruncated = nameTruncated,
                )
            } catch (conflict: VersionConflictException) {
                // 已消费 token 后版本被并发改动：按契约重新要求预览，不盲执行。
                repreviewUpdate(
                    tripId = tripId,
                    expected = expected,
                    digest = digest,
                    normalizedName = normalized?.value,
                    dates = dates,
                    nameTruncated = nameTruncated,
                )
            } catch (illegal: IllegalArgumentException) {
                throw AppFunctionFailure.elementNotFound("行程不存在或已被删除；请先调用 getTrips 确认 tripId 是否最新")
            }
        }
    }

    /**
     * 把已有点位批量加入行程（只建成员关系，不排时间）。
     *
     * 行程与全部点位必须在同一事务内存在，否则整体失败；实际新增 > 0 才推进聚合版本，
     * 全部已存在时不写库、版本不推进。
     */
    suspend fun addPlacesToTrip(params: AddPlacesToTripParams): AddPlacesToTripResult {
        val tripId = requireId(params.tripId, "行程 tripId")
        val placeIds = CanonicalParams.canonicalSet(params.placeIds.orEmpty())
        if (placeIds.size > MAX_BATCH_PLACES) {
            throw AppFunctionFailure.limitExceeded("一次最多加入 $MAX_BATCH_PLACES 个点位；请减少到 $MAX_BATCH_PLACES 个以内重试")
        }

        return AppFunctionWriteGate.withWriteAccess {
            val (added, trip) = try {
                tripRepository.addPlacesVersioned(tripId, placeIds)
            } catch (illegal: IllegalArgumentException) {
                throw AppFunctionFailure.elementNotFound(
                    illegal.message?.takeIf { it.isNotBlank() }
                        ?: "行程或点位不存在；请先调用 getTrips、getPlaces 确认 id 是否最新（可能已被删除）",
                )
            }
            AddPlacesToTripResult(
                tripId = tripId,
                added = added,
                alreadyPresent = placeIds.size - added,
                tripUpdatedAt = trip.updatedAt,
            )
        }
    }

    /**
     * **危险操作**：把点位移出行程会级联删除该点位在本行程里的全部安排（点位本身与其它行程
     * 的安排不受影响），不可撤回。
     *
     * `expectedUpdatedAt` 是行程聚合版本。该点位在本行程里有安排时，第一次调用只返回
     * `REQUIRES_CONFIRMATION` 与将删除的段数，不写库；带 token 重调时在同一道写闸门内
     * `consume → 重查版本/成员/影响 → 写入`。没有安排时直接执行。点位本就不在该行程里时
     * 返回 `ALREADY_ABSENT`，不做任何修改（幂等重调）。
     */
    suspend fun removePlaceFromTrip(params: RemovePlaceFromTripParams): RemovePlaceFromTripResult {
        val tripId = requireId(params.tripId, "行程 tripId")
        val placeId = requireId(params.placeId, "点位 placeId")
        val expected = params.expectedUpdatedAt ?: 0L
        if (expected <= 0) {
            throw AppFunctionFailure.invalidArgument("expectedUpdatedAt 必须是正数；请先调用 getTripDetails 读取最新 updatedAt 后原样回传，不要传 0 或自造")
        }
        val digest = CanonicalParams.digestOf(
            "tripId" to JsonPrimitive(tripId),
            "placeId" to JsonPrimitive(placeId),
        )
        val token = params.confirmationToken?.trim()?.takeIf { it.isNotEmpty() }

        return AppFunctionWriteGate.withWriteAccess {
            val trip = tripRepository.getById(tripId)
                ?: throw AppFunctionFailure.elementNotFound("行程不存在；请先调用 getTrips 确认 tripId 是否最新（可能已被删除）")
            placeRepository.getById(placeId)
                ?: throw AppFunctionFailure.elementNotFound("点位不存在；请先调用 getPlaceDetails 确认 placeId 是否最新（可能已被删除）")

            if (!isMember(tripId, placeId)) {
                return@withWriteAccess RemovePlaceFromTripResult(
                    status = STATUS_ALREADY_ABSENT,
                    tripId = tripId,
                    placeId = placeId,
                    removedSchedules = 0,
                    tripUpdatedAt = trip.updatedAt,
                    confirmationToken = null,
                )
            }
            if (trip.updatedAt != expected) {
                return@withWriteAccess removeConflict(tripId, placeId, trip)
            }

            val affected = schedulesOfPlace(tripId, placeId)
            if (affected.isEmpty()) {
                return@withWriteAccess applyRemoveWithoutConflict(tripId, placeId, expected)
            }
            if (token == null) {
                return@withWriteAccess previewRemove(tripId, placeId, digest, trip, affected)
            }

            val binding = bindingFor(FUNCTION_REMOVE_PLACE, tripId, digest, trip.updatedAt, affected)
            if (confirmationStore.consume(token, binding) != ConfirmationResult.CONSUMED) {
                return@withWriteAccess repreviewRemove(tripId, placeId, expected, digest)
            }
            try {
                applyRemove(tripId, placeId, expected)
            } catch (conflict: VersionConflictException) {
                repreviewRemove(tripId, placeId, expected, digest)
            }
        }
    }

    // ---------------- 安排域（#19/#20/#21） ----------------

    /**
     * 给行程里已存在的点位排一段开始/结束日期时间。
     *
     * 时间规则：整分（秒/纳秒为 0）、0 分钟合法、可跨天、单段最长 30 天、不做 15 分钟吸附；
     * 不修改行程日期。与已有安排重叠、或超出行程日期区间，只作为 `warnings` 提示，不阻止
     * 写入。创建型：`requestId` + 账本 + schedule + 行程聚合版本在同一事务内。
     *
     * 并发版本冲突时整个账本事务已回滚（业务与账本行均无残留），复用同一 `requestId`
     * 与参数重试是幂等的：最多尝试 [SCHEDULE_CONFLICT_MAX_ATTEMPTS] 次，耗尽后按 3000
     * 返回并提示可复用同一 `requestId` 重试。
     */
    suspend fun scheduleSegment(params: ScheduleSegmentParams): ScheduleSegmentResult {
        val requestId = params.requestId?.trim().orEmpty()
        if (requestId.isEmpty()) {
            throw AppFunctionFailure.invalidArgument("requestId 不能为空；同一次创建的重试复用同一 requestId，新建另一个对象才换新值")
        }
        val tripId = requireId(params.tripId, "行程 tripId")
        val placeId = requireId(params.placeId, "点位 placeId")
        val time = requireSegmentTime(
            startDate = params.startDate,
            startTime = params.startTime,
            endDate = params.endDate,
            endTime = params.endTime,
        )
        val digest = CanonicalParams.digestOf(
            "tripId" to JsonPrimitive(tripId),
            "placeId" to JsonPrimitive(placeId),
            "planDate" to JsonPrimitive(time.planDate),
            "startMin" to JsonPrimitive(time.startMin),
            "endMin" to JsonPrimitive(time.endMin),
        )

        var attempt = 0
        while (true) {
            attempt++
            try {
                val outcome = ledger.execute(
                    functionName = FUNCTION_SCHEDULE_SEGMENT,
                    requestId = requestId,
                    paramsDigest = digest,
                    serializer = ScheduleSegmentResult.serializer(),
                ) {
                    val trip = tripRepository.getById(tripId)
                        ?: throw AppFunctionFailure.elementNotFound("行程不存在；请先调用 getTrips 确认 tripId 是否最新（可能已被删除）")
                    val place = placeRepository.getById(placeId)
                        ?: throw AppFunctionFailure.elementNotFound("点位不存在；请先调用 getPlaceDetails 确认 placeId 是否最新（可能已被删除）")
                    if (!isMember(tripId, placeId)) {
                        throw AppFunctionFailure.invalidArgument("点位必须先加入行程，才能为它安排时间；请先调用 addPlacesToTrip")
                    }

                    val existing = tripRepository.schedulesForTrip(tripId).map { it.schedule }
                    val warnings = warningList(trip, existing, time)
                    val now = System.currentTimeMillis()
                    val entity = ScheduleEntity(
                        id = UUID.randomUUID().toString(),
                        tripId = tripId,
                        placeId = placeId,
                        planDate = time.planDate,
                        startMin = time.startMin,
                        endMin = time.endMin,
                        sortHint = 0,
                        createdAt = now,
                        updatedAt = now,
                    )
                    val (saved, tripUpdatedAt) = try {
                        // 与上方读取同一账本事务/写闸门：expected 取事务内读到的行程聚合版本；
                        // 版本不匹配时抛出冲突让事务整体回滚，由外层有界重试。
                        tripRepository.addScheduleVersioned(entity, trip.updatedAt)
                    } catch (invalid: InvalidScheduleException) {
                        throw AppFunctionFailure.invalidArgument(invalid.message ?: "安排时间区间非法")
                    }
                    ScheduleSegmentResult(
                        segment = saved.toScheduleSummary(place.name),
                        warnings = warnings,
                        tripUpdatedAt = tripUpdatedAt,
                    )
                }
                return outcome.value
            } catch (conflict: VersionConflictException) {
                if (attempt >= SCHEDULE_CONFLICT_MAX_ATTEMPTS) {
                    throw AppFunctionFailure.internal(
                        "行程刚被其他操作修改，请稍后重试；可复用同一 requestId 重试",
                        conflict,
                    )
                }
                yield()
            }
        }
    }

    /**
     * 修改一段已有安排的时间，保持原行程与原点位不变。
     *
     * `expectedUpdatedAt` 是该段 schedule 版本；同值视为无变化（两个版本都不推进）；成功时
     * 同时推进该段版本与行程聚合版本。时间规则与警示计算与 [scheduleSegment] 共用同一套。
     */
    suspend fun rescheduleSegment(params: RescheduleSegmentParams): RescheduleSegmentResult {
        val scheduleId = requireId(params.scheduleId, "安排 scheduleId")
        val expected = params.expectedUpdatedAt ?: 0L
        if (expected <= 0) {
            throw AppFunctionFailure.invalidArgument("expectedUpdatedAt 必须是正数；请先调用 getTripDetails 读取最新 updatedAt 后原样回传，不要传 0 或自造")
        }
        val time = requireSegmentTime(
            startDate = params.startDate,
            startTime = params.startTime,
            endDate = params.endDate,
            endTime = params.endTime,
        )

        return AppFunctionWriteGate.withWriteAccess {
            val current = scheduleRepository.byId(scheduleId)
                ?: throw AppFunctionFailure.elementNotFound("安排不存在；请先调用 getTripDetails 确认 scheduleId 是否最新（可能已被删除）")
            val trip = tripRepository.getById(current.tripId)
                ?: throw AppFunctionFailure.elementNotFound("行程不存在；请先调用 getTrips 确认 tripId 是否最新（可能已被删除）")
            val placeName = placeRepository.getById(current.placeId)?.name.orEmpty()

            if (current.updatedAt != expected) {
                return@withWriteAccess RescheduleSegmentResult(
                    status = STATUS_CONFLICT,
                    segment = current.toScheduleSummary(placeName),
                    warnings = emptyList(),
                    tripUpdatedAt = trip.updatedAt,
                )
            }

            val siblingSegments = tripRepository.schedulesForTrip(current.tripId)
                .map { it.schedule }
                .filter { it.id != scheduleId }
            val warnings = warningList(trip, siblingSegments, time)
            val candidate = current.copy(
                planDate = time.planDate,
                startMin = time.startMin,
                endMin = time.endMin,
                // sortHint 不变：本函数只改时间，不改同刻先后。
                sortHint = current.sortHint,
            )
            try {
                val (saved, tripUpdatedAt) = tripRepository.updateScheduleVersioned(candidate, expected)
                RescheduleSegmentResult(
                    status = STATUS_APPLIED,
                    segment = saved.toScheduleSummary(placeName),
                    warnings = warnings,
                    tripUpdatedAt = tripUpdatedAt,
                )
            } catch (conflict: VersionConflictException) {
                conflictReschedule(scheduleId, trip.id)
            } catch (illegal: IllegalArgumentException) {
                throw AppFunctionFailure.elementNotFound("安排不存在或已被删除；请先调用 getTripDetails 确认 scheduleId 是否最新")
            } catch (invalid: InvalidScheduleException) {
                throw AppFunctionFailure.invalidArgument(invalid.message ?: "安排时间区间非法")
            }
        }
    }

    /**
     * **危险操作**：从时间轴移除一段安排，只删这一段，不删点位、不移出行程关系，不可撤回。
     *
     * 本操作**总是**两阶段：第一次不带 token 只返回 `REQUIRES_CONFIRMATION` 与该段快照，
     * 不写库；带 token 时在同一道写闸门内 `consume → 重查版本 → 删除`。token 绑定段版本
     * 与行程聚合版本，二者任一变化都必须重新预览。
     */
    suspend fun cancelScheduleSegment(params: CancelScheduleSegmentParams): CancelScheduleSegmentResult {
        val scheduleId = requireId(params.scheduleId, "安排 scheduleId")
        val expected = params.expectedUpdatedAt ?: 0L
        if (expected <= 0) {
            throw AppFunctionFailure.invalidArgument("expectedUpdatedAt 必须是正数；请先调用 getTripDetails 读取最新 updatedAt 后原样回传，不要传 0 或自造")
        }
        val digest = CanonicalParams.digestOf("scheduleId" to JsonPrimitive(scheduleId))
        val token = params.confirmationToken?.trim()?.takeIf { it.isNotEmpty() }

        return AppFunctionWriteGate.withWriteAccess {
            val current = scheduleRepository.byId(scheduleId)
                ?: throw AppFunctionFailure.elementNotFound("安排不存在；请先调用 getTripDetails 确认 scheduleId 是否最新（可能已被删除）")
            val trip = tripRepository.getById(current.tripId)
                ?: throw AppFunctionFailure.elementNotFound("行程不存在；请先调用 getTrips 确认 tripId 是否最新（可能已被删除）")

            if (current.updatedAt != expected) {
                return@withWriteAccess cancelConflict(trip)
            }
            if (token == null) {
                return@withWriteAccess previewCancel(scheduleId, current, trip, digest)
            }

            val binding = cancelBinding(digest, current, trip)
            if (confirmationStore.consume(token, binding) != ConfirmationResult.CONSUMED) {
                return@withWriteAccess repreviewCancel(scheduleId, expected, digest)
            }
            try {
                val (deleted, tripUpdatedAt) = tripRepository.deleteScheduleVersioned(scheduleId, expected)
                CancelScheduleSegmentResult(
                    status = STATUS_APPLIED,
                    cancelled = deleted.toSnapshot(trip.name, placeNameOf(deleted.placeId)),
                    affectedSegments = 1,
                    tripUpdatedAt = tripUpdatedAt,
                    confirmationToken = null,
                )
            } catch (conflict: VersionConflictException) {
                repreviewCancel(scheduleId, expected, digest)
            } catch (illegal: IllegalArgumentException) {
                throw AppFunctionFailure.elementNotFound("安排不存在或已被删除；请先调用 getTripDetails 确认 scheduleId 是否最新")
            }
        }
    }

    // ---------------- 物资域（#25/#26/#27） ----------------

    /**
     * 分页查询某行程的物资清单，可按全部/未完成/已完成筛选。
     *
     * 全量统计、筛选后条目和续页信息基于同一份物资快照。
     */
    suspend fun getPackingItems(params: GetPackingItemsParams): PackingPage {
        val tripId = requireId(params.tripId, "行程 tripId")
        val filter = parsePackingFilter(params.filter)
        val request = Paging.resolve(params.offset, params.limit)
        tripRepository.getById(tripId)
            ?: throw AppFunctionFailure.elementNotFound("行程不存在；请先调用 getTrips 确认 tripId 是否最新（可能已被删除）")

        val all = packingRepository.items(tripId).sortedWith(PACKING_ORDER)
        val filtered = when (filter) {
            PackingFilter.ALL -> all
            PackingFilter.PENDING -> all.filter { !it.isDone }
            PackingFilter.DONE -> all.filter { it.isDone }
        }
        val slice = Paging.slice(filtered, request)
        return PackingPage(
            items = slice.items.map { it.toSummary() },
            total = all.size,
            done = all.count { it.isDone },
            filteredTotal = filtered.size,
            offset = slice.offset,
            limit = slice.limit,
            hasMore = slice.hasMore,
        )
    }

    /**
     * 给行程追加一条物资（默认未完成，排在清单末尾）。
     *
     * 行程必须存在；名称 trim 后为空 → 参数错误；超 100 汉字宽截断并回传 `nameTruncated`。
     * `requestId` 为必填，账本与插入同事务。
     */
    suspend fun addPackingItem(params: AddPackingItemParams): AddPackingItemResult {
        val requestId = params.requestId?.trim().orEmpty()
        if (requestId.isEmpty()) {
            throw AppFunctionFailure.invalidArgument("requestId 不能为空；同一次创建的重试复用同一 requestId，新建另一个对象才换新值")
        }
        val tripId = requireId(params.tripId, "行程 tripId")
        val normalized = CanonicalParams.normalizeName(params.rawName.orEmpty(), PACKING_NAME_MAX_WIDTH, label = "物资名称")
        val digest = CanonicalParams.digestOf(
            "tripId" to JsonPrimitive(tripId),
            "name" to JsonPrimitive(normalized.value),
        )

        val outcome = ledger.execute(
            functionName = FUNCTION_ADD_PACKING_ITEM,
            requestId = requestId,
            paramsDigest = digest,
            serializer = AddPackingItemResult.serializer(),
        ) {
            tripRepository.getById(tripId)
                ?: throw AppFunctionFailure.elementNotFound("行程不存在；请先调用 getTrips 确认 tripId 是否最新（可能已被删除）")
            val item = packingRepository.addItem(tripId, normalized.value)
                ?: throw AppFunctionFailure.invalidArgument("物资名称 trim 后不能为空，请提供非空名称")
            val counts = packingRepository.countNow(tripId)
            AddPackingItemResult(
                item = item.toSummary(),
                nameTruncated = normalized.truncated,
                done = counts.done,
                total = counts.total,
            )
        }
        return outcome.value
    }

    /**
     * 勾选/取消勾选某条物资，带该条版本前置条件。
     *
     * 先确认物资属于该行程（不存在或属于其它行程一律报不存在，不泄露跨行程存在性）；
     * `done` 必须显式给出。设置成与当前相同状态时幂等：返回 `APPLIED`，版本不推进。
     */
    suspend fun setPackingItemDone(params: SetPackingItemDoneParams): SetPackingItemDoneResult {
        val tripId = requireId(params.tripId, "行程 tripId")
        val itemId = requireId(params.itemId, "物资 itemId")
        val expected = params.expectedUpdatedAt ?: 0L
        if (expected <= 0) {
            throw AppFunctionFailure.invalidArgument("expectedUpdatedAt 必须是正数；请先调用 getPackingItems 读取最新 updatedAt 后原样回传，不要传 0 或自造")
        }
        val done = params.done
            ?: throw AppFunctionFailure.invalidArgument("done 必须显式给出（true 或 false）")

        return AppFunctionWriteGate.withWriteAccess {
            tripRepository.getById(tripId)
                ?: throw AppFunctionFailure.elementNotFound("行程不存在；请先调用 getTrips 确认 tripId 是否最新（可能已被删除）")
            val current = packingItemInTrip(tripId, itemId)

            if (current.updatedAt != expected) {
                return@withWriteAccess SetPackingItemDoneResult(
                    status = STATUS_CONFLICT,
                    item = current.toSummary(),
                    currentUpdatedAt = current.updatedAt,
                )
            }
            try {
                val updated = packingRepository.setDoneVersioned(itemId, expected, done)
                SetPackingItemDoneResult(
                    status = STATUS_APPLIED,
                    item = updated.toSummary(),
                    currentUpdatedAt = updated.updatedAt,
                )
            } catch (conflict: VersionConflictException) {
                val latest = packingItemInTrip(tripId, itemId)
                SetPackingItemDoneResult(
                    status = STATUS_CONFLICT,
                    item = latest.toSummary(),
                    currentUpdatedAt = latest.updatedAt,
                )
            } catch (illegal: IllegalArgumentException) {
                throw AppFunctionFailure.elementNotFound("物资不存在或不属于该行程；请先调用 getPackingItems 确认 itemId 仍属于该行程")
            }
        }
    }

    // ---------------- 内部实现 ----------------

    /** 按 id 取一条物资并确认它属于该行程；不存在或属于其它行程一律报不存在，不泄露跨行程存在性。 */
    private suspend fun packingItemInTrip(tripId: String, itemId: String): PackingItemEntity {
        val item = packingRepository.getById(itemId)
        if (item == null || item.tripId != tripId) {
            throw AppFunctionFailure.elementNotFound("物资不存在或不属于该行程；请先调用 getPackingItems 确认 itemId 仍属于该行程")
        }
        return item
    }

    /** 不能完整落在新区间内的安排；日期与当前一致时不算危险变更（与 `updateTripVersioned` 的判定一致）。 */
    private suspend fun outOfRange(
        tripId: String,
        current: TripEntity,
        dates: Pair<String, String>?,
    ): List<ScheduleEntity> {
        if (dates == null) return emptyList()
        if (dates.first == current.startDate && dates.second == current.endDate) return emptyList()
        return tripRepository.outOfRangeSchedules(tripId, dates.first, dates.second)
    }

    private suspend fun applyUpdate(
        tripId: String,
        expected: Long,
        newName: String?,
        dates: Pair<String, String>?,
        affectedSegments: Int,
        nameTruncated: Boolean,
    ): UpdateTripResult = try {
        val write = tripRepository.updateTripVersioned(
            tripId = tripId,
            expectedUpdatedAt = expected,
            newName = newName,
            startDate = dates?.first,
            endDate = dates?.second,
        )
        UpdateTripResult(
            status = STATUS_APPLIED,
            trip = summaryFor(write.trip),
            affectedSegments = affectedSegments,
            movedBackToUnscheduled = write.removedSchedules,
            confirmationToken = null,
            nameTruncated = nameTruncated,
        )
    } catch (conflict: VersionConflictException) {
        val latest = tripRepository.getById(tripId)
            ?: throw AppFunctionFailure.elementNotFound("行程不存在；请先调用 getTrips 确认 tripId 是否最新（可能已被删除）")
        conflictUpdate(latest, nameTruncated)
    } catch (illegal: IllegalArgumentException) {
        throw AppFunctionFailure.elementNotFound("行程不存在或已被删除；请先调用 getTrips 确认 tripId 是否最新")
    }

    private suspend fun previewUpdate(
        tripId: String,
        digest: String,
        current: TripEntity,
        affected: List<ScheduleEntity>,
        nameTruncated: Boolean,
    ): UpdateTripResult {
        val issued = confirmationStore.issue(
            bindingFor(FUNCTION_UPDATE_TRIP, tripId, digest, current.updatedAt, affected),
        )
        return UpdateTripResult(
            status = STATUS_REQUIRES_CONFIRMATION,
            trip = summaryFor(current),
            affectedSegments = affected.size,
            movedBackToUnscheduled = 0,
            confirmationToken = issued,
            nameTruncated = nameTruncated,
        )
    }

    /**
     * token 不匹配/过期/已用，或已消费后版本冲突：按当前真实状态重算。
     *
     * - 行程版本已偏离本次请求的 `expected`：返回 `CONFLICT` 要求重新读取；
     * - 影响仍 > 0：签发绑定当前状态的新 token，重新要求确认；
     * - 影响已为 0：版本仍匹配则直接执行。
     */
    private suspend fun repreviewUpdate(
        tripId: String,
        expected: Long,
        digest: String,
        normalizedName: String?,
        dates: Pair<String, String>?,
        nameTruncated: Boolean,
    ): UpdateTripResult {
        val fresh = tripRepository.getById(tripId)
            ?: throw AppFunctionFailure.elementNotFound("行程不存在；请先调用 getTrips 确认 tripId 是否最新（可能已被删除）")
        if (fresh.updatedAt != expected) return conflictUpdate(fresh, nameTruncated)
        val affected = outOfRange(tripId, fresh, dates)
        if (affected.isEmpty()) {
            return applyUpdate(tripId, expected, normalizedName, dates, 0, nameTruncated)
        }
        return previewUpdate(tripId, digest, fresh, affected, nameTruncated)
    }

    private suspend fun conflictUpdate(trip: TripEntity, nameTruncated: Boolean): UpdateTripResult =
        UpdateTripResult(
            status = STATUS_CONFLICT,
            trip = summaryFor(trip),
            affectedSegments = 0,
            movedBackToUnscheduled = 0,
            confirmationToken = null,
            nameTruncated = nameTruncated,
        )

    private suspend fun applyRemove(
        tripId: String,
        placeId: String,
        expected: Long,
    ): RemovePlaceFromTripResult {
        val (removed, trip) = try {
            tripRepository.removePlaceVersioned(tripId, placeId, expected)
        } catch (illegal: IllegalArgumentException) {
            // 事务内发现行已消失或已不是成员：行程还在就按幂等语义返回，不写任何数据。
            val latest = tripRepository.getById(tripId)
                ?: throw AppFunctionFailure.elementNotFound("行程不存在；请先调用 getTrips 确认 tripId 是否最新（可能已被删除）")
            return RemovePlaceFromTripResult(
                status = STATUS_ALREADY_ABSENT,
                tripId = tripId,
                placeId = placeId,
                removedSchedules = 0,
                tripUpdatedAt = latest.updatedAt,
                confirmationToken = null,
            )
        }
        return RemovePlaceFromTripResult(
            status = STATUS_APPLIED,
            tripId = tripId,
            placeId = placeId,
            removedSchedules = removed,
            tripUpdatedAt = trip.updatedAt,
            confirmationToken = null,
        )
    }

    /** 无危险（无安排）路径的移出：版本在事务内被并发改动时返回 `CONFLICT`，不盲写。 */
    private suspend fun applyRemoveWithoutConflict(
        tripId: String,
        placeId: String,
        expected: Long,
    ): RemovePlaceFromTripResult = try {
        applyRemove(tripId, placeId, expected)
    } catch (conflict: VersionConflictException) {
        val latest = tripRepository.getById(tripId)
            ?: throw AppFunctionFailure.elementNotFound("行程不存在；请先调用 getTrips 确认 tripId 是否最新（可能已被删除）")
        removeConflict(tripId, placeId, latest)
    }

    private suspend fun previewRemove(
        tripId: String,
        placeId: String,
        digest: String,
        current: TripEntity,
        affected: List<ScheduleEntity>,
    ): RemovePlaceFromTripResult {
        val issued = confirmationStore.issue(
            bindingFor(FUNCTION_REMOVE_PLACE, tripId, digest, current.updatedAt, affected),
        )
        return RemovePlaceFromTripResult(
            status = STATUS_REQUIRES_CONFIRMATION,
            tripId = tripId,
            placeId = placeId,
            removedSchedules = affected.size,
            tripUpdatedAt = current.updatedAt,
            confirmationToken = issued,
        )
    }

    private suspend fun repreviewRemove(
        tripId: String,
        placeId: String,
        expected: Long,
        digest: String,
    ): RemovePlaceFromTripResult {
        val fresh = tripRepository.getById(tripId)
            ?: throw AppFunctionFailure.elementNotFound("行程不存在；请先调用 getTrips 确认 tripId 是否最新（可能已被删除）")
        if (!isMember(tripId, placeId)) {
            return RemovePlaceFromTripResult(
                status = STATUS_ALREADY_ABSENT,
                tripId = tripId,
                placeId = placeId,
                removedSchedules = 0,
                tripUpdatedAt = fresh.updatedAt,
                confirmationToken = null,
            )
        }
        if (fresh.updatedAt != expected) return removeConflict(tripId, placeId, fresh)
        val affected = schedulesOfPlace(tripId, placeId)
        if (affected.isEmpty()) {
            return applyRemoveWithoutConflict(tripId, placeId, expected)
        }
        return previewRemove(tripId, placeId, digest, fresh, affected)
    }

    private fun removeConflict(
        tripId: String,
        placeId: String,
        trip: TripEntity,
    ): RemovePlaceFromTripResult = RemovePlaceFromTripResult(
        status = STATUS_CONFLICT,
        tripId = tripId,
        placeId = placeId,
        removedSchedules = 0,
        tripUpdatedAt = trip.updatedAt,
        confirmationToken = null,
    )

    private suspend fun isMember(tripId: String, placeId: String): Boolean =
        tripRepository.isPlaceInTrip(tripId, placeId)

    private suspend fun schedulesOfPlace(tripId: String, placeId: String): List<ScheduleEntity> =
        tripRepository.schedulesForTripPlace(tripId, placeId)

    // ---------------- 安排时间换算与警示 ----------------

    /** 一段安排的规范化时间：计划日 + 当天开始的分钟区间（`endMin` 可 ≥1440 表示跨天）。 */
    private data class SegmentTime(val planDate: String, val startMin: Int, val endMin: Int)

    /**
     * 把「日期 + 时刻」换成落库口径。
     *
     * - 时刻必须整分：秒/纳秒非 0 直接拒绝（不做 15 分钟吸附）；
     * - `endDate` 不得早于 `startDate`；同一天时结束时刻不得早于开始时刻；
     * - 0 分钟合法（`endMin == startMin`）；
     * - 单段最长 30 天（43200 分钟），按「结束日 - 开始日」的天数先挡住溢出的极端输入。
     */
    private fun requireSegmentTime(
        startDate: LocalDate?,
        startTime: LocalTime?,
        endDate: LocalDate?,
        endTime: LocalTime?,
    ): SegmentTime {
        if (startDate == null || startTime == null || endDate == null || endTime == null) {
            throw AppFunctionFailure.invalidArgument(
                "startDate、startTime、endDate、endTime 必须全部提供；请补齐缺少的字段",
            )
        }
        requireWholeMinute(startTime, "startTime")
        requireWholeMinute(endTime, "endTime")

        val days = ChronoUnit.DAYS.between(startDate, endDate)
        if (days < 0) {
            throw AppFunctionFailure.invalidArgument("结束时间不能早于开始时间；请调整结束时间后重试")
        }
        if (days > MAX_SEGMENT_DAYS) {
            throw AppFunctionFailure.invalidArgument("单段安排最长 $MAX_SEGMENT_DAYS 天；请缩短到 $MAX_SEGMENT_DAYS 天以内重试")
        }
        val startMin = startTime.hour * 60 + startTime.minute
        val endMin = (days * 1440L + endTime.hour * 60L + endTime.minute).toInt()
        if (endMin < startMin) {
            throw AppFunctionFailure.invalidArgument("结束时间不能早于开始时间；请调整结束时间后重试")
        }
        if (endMin > startMin + MAX_SEGMENT_MINUTES) {
            throw AppFunctionFailure.invalidArgument("单段安排最长 $MAX_SEGMENT_DAYS 天；请缩短到 $MAX_SEGMENT_DAYS 天以内重试")
        }
        return SegmentTime(planDate = startDate.toString(), startMin = startMin, endMin = endMin)
    }

    private fun requireWholeMinute(time: LocalTime, field: String) {
        if (time.second != 0 || time.nano != 0) {
            throw AppFunctionFailure.invalidArgument("$field 必须整分（秒与纳秒为 0）；请把秒与纳秒设为 0")
        }
    }

    /**
     * 只读提示：与其它安排重叠的段数、是否超出行程日期区间（任一端伸出即算）。
     *
     * 重叠按半开区间 `[start, end)` 判定；0 分钟段与其它段都不算重叠（空区间）。
     * 区间外判定直接复用 [TripScheduleRange.fitsWithin]，与改日期的删除规则同一套。
     */
    private fun warningList(
        trip: TripEntity,
        others: List<ScheduleEntity>,
        time: SegmentTime,
    ): List<String> {
        val warnings = mutableListOf<String>()
        val start = segmentStart(time.planDate, time.startMin)
        val length = time.endMin - time.startMin
        if (start != null && length > 0) {
            val overlapping = others.count { other ->
                val otherStart = segmentStart(other.planDate, other.startMin) ?: return@count false
                val otherLength = other.endMin - other.startMin
                otherLength > 0 && start < otherStart + otherLength && otherStart < start + length
            }
            if (overlapping > 0) warnings += "与 $overlapping 段安排重叠"
        }

        val tripStart = trip.startDate
        val tripEnd = trip.endDate
        if (tripStart != null && tripEnd != null) {
            val candidate = ScheduleEntity(
                id = "",
                tripId = trip.id,
                placeId = "",
                planDate = time.planDate,
                startMin = time.startMin,
                endMin = time.endMin,
                createdAt = 0,
                updatedAt = 0,
            )
            if (TripScheduleRange.fitsWithin(candidate, tripStart, tripEnd) == false) {
                warnings += "超出行程日期区间"
            }
        }
        return warnings
    }

    /** 计划的绝对起始分钟；日期脏数据返回 null（跳过它的重叠判断，不因提示失败阻断写入）。 */
    private fun segmentStart(planDate: String, startMin: Int): Long? = try {
        LocalDate.parse(planDate).toEpochDay() * 1440L + startMin
    } catch (_: DateTimeParseException) {
        null
    }

    private suspend fun conflictReschedule(scheduleId: String, tripId: String): RescheduleSegmentResult {
        val latest = scheduleRepository.byId(scheduleId)
            ?: throw AppFunctionFailure.elementNotFound("安排不存在；请先调用 getTripDetails 确认 scheduleId 是否最新（可能已被删除）")
        val trip = tripRepository.getById(tripId)
            ?: throw AppFunctionFailure.elementNotFound("行程不存在；请先调用 getTrips 确认 tripId 是否最新（可能已被删除）")
        return RescheduleSegmentResult(
            status = STATUS_CONFLICT,
            segment = latest.toScheduleSummary(placeNameOf(latest.placeId)),
            warnings = emptyList(),
            tripUpdatedAt = trip.updatedAt,
        )
    }

    // ---------------- 取消安排的确认流程 ----------------

    /**
     * 取消 token 绑定：函数 + 段 id + 参数摘要 + 段版本 + 行程聚合版本。
     *
     * 段版本单独绑定（不能只绑行程版本）：绕过 AI 直接改段不会推进行程版本，只有绑段版本
     * 才能发现这类改动并让旧 token 失效。
     */
    private fun cancelBinding(
        digest: String,
        current: ScheduleEntity,
        trip: TripEntity,
    ): ConfirmationBinding = ConfirmationBinding(
        functionName = FUNCTION_CANCEL_SCHEDULE,
        targetId = current.id,
        paramsDigest = digest,
        versions = linkedMapOf(
            VERSION_KEY_SCHEDULE to current.updatedAt,
            VERSION_KEY_TRIP to trip.updatedAt,
        ),
    )

    private suspend fun previewCancel(
        scheduleId: String,
        current: ScheduleEntity,
        trip: TripEntity,
        digest: String,
    ): CancelScheduleSegmentResult {
        val issued = confirmationStore.issue(cancelBinding(digest, current, trip))
        return CancelScheduleSegmentResult(
            status = STATUS_REQUIRES_CONFIRMATION,
            cancelled = current.toSnapshot(trip.name, placeNameOf(current.placeId)),
            affectedSegments = 1,
            tripUpdatedAt = trip.updatedAt,
            confirmationToken = issued,
        )
    }

    /**
     * token 不匹配/过期/已用，或已消费后版本冲突：按当前真实状态重算。
     *
     * - 段已不存在 → 报不存在（不再签发 token）；
     * - 段版本与调用方 `expectedUpdatedAt` 不一致 → `CONFLICT`；
     * - 否则签发绑定当前状态的新 token，重新要求确认（旧 token 逻辑作废）。
     */
    private suspend fun repreviewCancel(
        scheduleId: String,
        expected: Long,
        digest: String,
    ): CancelScheduleSegmentResult {
        val fresh = scheduleRepository.byId(scheduleId)
            ?: throw AppFunctionFailure.elementNotFound("安排不存在；请先调用 getTripDetails 确认 scheduleId 是否最新（可能已被删除）")
        val trip = tripRepository.getById(fresh.tripId)
            ?: throw AppFunctionFailure.elementNotFound("行程不存在；请先调用 getTrips 确认 tripId 是否最新（可能已被删除）")
        if (fresh.updatedAt != expected) return cancelConflict(trip)
        return previewCancel(scheduleId, fresh, trip, digest)
    }

    private fun cancelConflict(trip: TripEntity): CancelScheduleSegmentResult =
        CancelScheduleSegmentResult(
            status = STATUS_CONFLICT,
            cancelled = null,
            affectedSegments = 1,
            tripUpdatedAt = trip.updatedAt,
            confirmationToken = null,
        )

    private suspend fun placeNameOf(placeId: String): String =
        placeRepository.getById(placeId)?.name.orEmpty()

    // ---------------- 物资辅助 ----------------

    private fun parsePackingFilter(raw: String?): PackingFilter {
        val value = raw?.trim().orEmpty()
        if (value.isEmpty()) return PackingFilter.ALL
        return when (value.uppercase()) {
            "ALL" -> PackingFilter.ALL
            "PENDING" -> PackingFilter.PENDING
            "DONE" -> PackingFilter.DONE
            else -> throw AppFunctionFailure.invalidArgument(
                "filter 只能是 ALL、PENDING 或 DONE（省略取 ALL）",
            )
        }
    }

    private fun PackingItemEntity.toSummary(): PackingItemSummary = PackingItemSummary(
        itemId = id,
        name = name,
        done = isDone,
        sortOrder = sortOrder,
        updatedAt = updatedAt,
    )

    // ---------------- 实体到摘要的适配 ----------------

    private fun ScheduleEntity.toScheduleSummary(placeName: String): ScheduleSummary {
        val startOfDay = scheduleStartOfDay()
        return ScheduleSummary(
            scheduleId = id,
            tripId = tripId,
            placeId = placeId,
            placeName = placeName,
            startAt = startOfDay.plusMinutes(startMin.toLong()),
            endAt = startOfDay.plusMinutes(endMin.toLong()),
            updatedAt = updatedAt,
        )
    }

    private fun ScheduleEntity.toSnapshot(tripName: String, placeName: String): ScheduleSnapshot {
        val startOfDay = scheduleStartOfDay()
        return ScheduleSnapshot(
            scheduleId = id,
            tripId = tripId,
            tripName = tripName,
            placeId = placeId,
            placeName = placeName,
            startAt = startOfDay.plusMinutes(startMin.toLong()),
            endAt = startOfDay.plusMinutes(endMin.toLong()),
        )
    }

    private fun ScheduleEntity.scheduleStartOfDay() = try {
        LocalDate.parse(planDate).atStartOfDay()
    } catch (error: DateTimeParseException) {
        throw AppFunctionFailure.internal("行程安排的日期格式非法", error)
    }

    /** 行程摘要 + 三组计数（用于改行程返回的信封）。 */
    private suspend fun summaryFor(trip: TripEntity): TripSummary {
        val placeCount = tripRepository.membersForTrip(trip.id).size
        val scheduleCount = tripRepository.schedulesForTrip(trip.id).size
        val packing = packingRepository.observeCount(trip.id).first()
        return trip.toSummary(placeCount, scheduleCount, packing.done, packing.total)
    }

    /**
     * 确认 token 的版本绑定：行程聚合版本 + 受影响段数 + 各段 `(scheduleId, updatedAt)` 的稳定哈希。
     *
     * 段按 id 排序后拼接，保证同一组段在任意顺序下得到同一哈希；哈希取 SHA-256 前 8 字节。
     */
    private fun bindingFor(
        functionName: String,
        targetId: String,
        paramsDigest: String,
        tripUpdatedAt: Long,
        affected: List<ScheduleEntity>,
    ): ConfirmationBinding {
        val ordered = affected.sortedBy { it.id }
        val signature = ordered.joinToString("&") { "${it.id}:${it.updatedAt}" }
        return ConfirmationBinding(
            functionName = functionName,
            targetId = targetId,
            paramsDigest = paramsDigest,
            versions = linkedMapOf(
                VERSION_KEY_TRIP to tripUpdatedAt,
                VERSION_KEY_SEGMENT_COUNT to ordered.size.toLong(),
                VERSION_KEY_SEGMENT_HASH to stableHash(signature),
            ),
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

    private fun requireId(value: String?, field: String): String {
        val trimmed = value?.trim().orEmpty()
        if (trimmed.isEmpty()) {
            throw AppFunctionFailure.invalidArgument("$field 不能为空；请传入有效 id")
        }
        return trimmed
    }

    private fun placeOrder(addedAt: Map<String, Long>): Comparator<PlaceEntity> =
        compareBy<PlaceEntity>({ addedAt[it.id] ?: Long.MAX_VALUE }, { it.id })

    private fun TripEntity.toSummary(
        placeCount: Int,
        scheduleCount: Int,
        packingDone: Int,
        packingTotal: Int,
    ): TripSummary = TripSummary(
        tripId = id,
        name = name,
        startDate = parseStoredDate(startDate),
        endDate = parseStoredDate(endDate),
        placeCount = placeCount,
        scheduleCount = scheduleCount,
        packingDone = packingDone,
        packingTotal = packingTotal,
        updatedAt = updatedAt,
    )

    private fun parseStoredDate(value: String?): LocalDate? {
        if (value == null) return null
        return try {
            LocalDate.parse(value)
        } catch (error: DateTimeParseException) {
            throw AppFunctionFailure.internal("行程日期格式非法", error)
        }
    }

    private fun PlaceEntity.toTripPlaceSummary(joinAt: Long): TripPlaceSummary = TripPlaceSummary(
        placeId = id,
        name = name,
        categoryId = categoryId,
        lat = lat,
        lng = lng,
        addedAt = joinAt,
    )

    private fun ScheduleWithPlaceRow.toScheduleSummary(): ScheduleSummary {
        val date = try {
            LocalDate.parse(schedule.planDate)
        } catch (error: DateTimeParseException) {
            throw AppFunctionFailure.internal("行程安排的日期格式非法", error)
        }
        val startOfDay = date.atStartOfDay()
        return ScheduleSummary(
            scheduleId = schedule.id,
            tripId = schedule.tripId,
            placeId = schedule.placeId,
            placeName = placeName,
            startAt = startOfDay.plusMinutes(schedule.startMin.toLong()),
            endAt = startOfDay.plusMinutes(schedule.endMin.toLong()),
            updatedAt = schedule.updatedAt,
        )
    }

    private enum class PackingFilter { ALL, PENDING, DONE }

    private companion object {
        const val FUNCTION_CREATE_TRIP = "createTrip"
        const val FUNCTION_UPDATE_TRIP = "updateTrip"
        const val FUNCTION_REMOVE_PLACE = "removePlaceFromTrip"
        const val FUNCTION_SCHEDULE_SEGMENT = "scheduleSegment"
        const val FUNCTION_CANCEL_SCHEDULE = "cancelScheduleSegment"
        const val FUNCTION_ADD_PACKING_ITEM = "addPackingItem"

        /** 行程名称宽度上限（单位 = 中文汉字，与 UI 的 TRIP_NAME_MAX_WIDTH 口径一致）。 */
        const val TRIP_NAME_MAX_WIDTH = 20f

        const val MAX_BATCH_PLACES = 200
        const val MAX_DETAIL_SCHEDULES = 500

        /** `scheduleSegment` 遇到版本冲突时整个账本事务重试的最大总尝试次数（含首次）。 */
        const val SCHEDULE_CONFLICT_MAX_ATTEMPTS = 3

        /** 单段安排最长天数与对应分钟数（契约：`endMin <= startMin + 43200`）。 */
        const val MAX_SEGMENT_DAYS = 30L
        const val MAX_SEGMENT_MINUTES = 43200

        const val STATUS_APPLIED = "APPLIED"
        const val STATUS_CONFLICT = "CONFLICT"
        const val STATUS_REQUIRES_CONFIRMATION = "REQUIRES_CONFIRMATION"
        const val STATUS_ALREADY_ABSENT = "ALREADY_ABSENT"

        const val VERSION_KEY_TRIP = "trip"
        const val VERSION_KEY_SCHEDULE = "schedule"
        const val VERSION_KEY_SEGMENT_COUNT = "segments"
        const val VERSION_KEY_SEGMENT_HASH = "segmentsHash"

        val SCHEDULE_ORDER: Comparator<ScheduleSummary> =
            compareBy<ScheduleSummary> { it.startAt }.thenBy { it.scheduleId }

        /** 物资稳定排序：顺序值 → 创建时间 → id 兜底唯一（对齐 `PackingDao.observeForTrip`）。 */
        val PACKING_ORDER: Comparator<PackingItemEntity> =
            compareBy<PackingItemEntity> { it.sortOrder }
                .thenBy { it.createdAt }
                .thenBy { it.id }
    }
}
