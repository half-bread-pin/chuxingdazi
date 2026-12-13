package com.visualzyzy.chuxingdazi.data.appfunctions.domain

import com.visualzyzy.chuxingdazi.data.appfunctions.common.AppFunctionFailure
import com.visualzyzy.chuxingdazi.data.appfunctions.common.AppFunctionWriteGate
import com.visualzyzy.chuxingdazi.data.appfunctions.common.CanonicalParams
import com.visualzyzy.chuxingdazi.data.appfunctions.common.Paging
import com.visualzyzy.chuxingdazi.data.appfunctions.common.RequestLedger
import com.visualzyzy.chuxingdazi.data.appfunctions.model.AddPlaceParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.AddPlaceResult
import com.visualzyzy.chuxingdazi.data.appfunctions.model.GetPlaceDetailsParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.GetPlacesParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.ListRefSummary
import com.visualzyzy.chuxingdazi.data.appfunctions.model.PlaceCandidate
import com.visualzyzy.chuxingdazi.data.appfunctions.model.PlaceDetails
import com.visualzyzy.chuxingdazi.data.appfunctions.model.PlaceFieldValue
import com.visualzyzy.chuxingdazi.data.appfunctions.model.PlacePage
import com.visualzyzy.chuxingdazi.data.appfunctions.model.PlaceSchedule
import com.visualzyzy.chuxingdazi.data.appfunctions.model.PlaceSummary
import com.visualzyzy.chuxingdazi.data.appfunctions.model.ReverseGeocodeParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.ReverseGeocodeResult
import com.visualzyzy.chuxingdazi.data.appfunctions.model.SearchPlacesParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.SearchPlacesResult
import com.visualzyzy.chuxingdazi.data.appfunctions.model.UpdatePlaceParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.UpdatePlaceResult
import com.visualzyzy.chuxingdazi.data.common.NameWidth
import com.visualzyzy.chuxingdazi.data.db.entity.CategoryEntity
import com.visualzyzy.chuxingdazi.data.db.entity.PlaceEntity
import com.visualzyzy.chuxingdazi.data.model.FieldDef
import com.visualzyzy.chuxingdazi.data.model.FieldSchemaCodec
import com.visualzyzy.chuxingdazi.data.model.FieldValuesCodec
import com.visualzyzy.chuxingdazi.data.model.excludingCustomFieldKeys
import com.visualzyzy.chuxingdazi.data.repo.BuiltinIds
import com.visualzyzy.chuxingdazi.data.repo.CategoryRepository
import com.visualzyzy.chuxingdazi.data.repo.CategoryTemplateException
import com.visualzyzy.chuxingdazi.data.repo.DuplicatePlaceException
import com.visualzyzy.chuxingdazi.data.repo.ListRepository
import com.visualzyzy.chuxingdazi.data.repo.PlaceRepository
import com.visualzyzy.chuxingdazi.data.repo.TripRepository
import com.visualzyzy.chuxingdazi.data.repo.VersionConflictException
import com.visualzyzy.chuxingdazi.data.tencent.SuggestionItem
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeParseException
import java.util.UUID
import javax.inject.Inject
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive

/**
 * 点位与地理域的应用服务：搜索、创建、分页读取、详情、版本化修改与逆地理。
 *
 * 约定与清单域一致：
 * - 不引用 `androidx.appfunctions` 类型，也不标 `@RequiresApi(36)`；只抛内部
 *   [AppFunctionFailure]，由入口薄层映射为官方异常；
 * - 名称统一走 [CanonicalParams.normalizeName]（trim + 40 汉字宽截断 + 回传 truncated）；
 * - 创建型（`addPlace`）由 [RequestLedger.execute] 内部持写闸门，查重/插入/关系/账本同一事务；
 * - 非账本写入（`updatePlace`）由本服务显式进入 [AppFunctionWriteGate]；
 * - `searchPlaces` 的回调式上游用 `suspendCancellableCoroutine` + 超时包装，失败不压成空结果。
 */
class PlaceAppOperations @Inject constructor(
    private val placeRepository: PlaceRepository,
    private val listRepository: ListRepository,
    private val categoryRepository: CategoryRepository,
    private val tripRepository: TripRepository,
    private val ledger: RequestLedger,
    private val regionRefresher: PlaceRegionRefresher,
    private val suggestionGateway: PlaceSuggestionGateway,
    private val reverseGeocodeGateway: ReverseGeocodeGateway,
) {

    /**
     * 关键词联想搜索：只搜不入库。坐标缺失或非法的候选保留但 `selectable=false`。
     *
     * 上游回调 `null`（请求被拒/网络/服务异常）与超时都抛内部 `INTERNAL`，
     * 不返回空列表冒充「无结果」。
     */
    suspend fun searchPlaces(params: SearchPlacesParams): SearchPlacesResult {
        val keyword = params.keyword?.trim().orEmpty()
        if (keyword.isEmpty()) {
            throw AppFunctionFailure.invalidArgument("keyword 不能为空；请传入非空搜索关键词")
        }
        val limit = resolveSearchLimit(params.limit)
        val city = params.city?.trim().takeUnless { it.isNullOrEmpty() } ?: "全国"

        val upstream = try {
            withTimeout(SEARCH_TIMEOUT_MS) { awaitSuggestions(keyword, city) }
        } catch (timeout: TimeoutCancellationException) {
            throw AppFunctionFailure.internal("地点搜索超时，请稍后重试", timeout)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Exception) {
            throw AppFunctionFailure.internal("地点搜索失败，请检查网络后重试", error)
        } ?: throw AppFunctionFailure.internal("地点搜索失败，请检查网络后重试")

        val candidates = upstream.mapNotNull { it.toCandidate() }
        val page = candidates.take(limit)
        return SearchPlacesResult(
            items = page,
            total = candidates.size,
            truncated = candidates.size > limit,
        )
    }

    /**
     * 新建点位，可同时放进若干清单。
     *
     * 同一账本事务内完成：分类/清单存在性 → 5 米同名查重 → 插点位 → 写清单关系 → 写账本；
     * 任一步失败整体回滚。区域自愈（`markDirty` / `kick`）只在事务提交后、且非重放时触发。
     */
    suspend fun addPlace(params: AddPlaceParams): AddPlaceResult {
        val requestId = params.requestId?.trim().orEmpty()
        if (requestId.isEmpty()) {
            throw AppFunctionFailure.invalidArgument("requestId 不能为空；同一次创建的重试复用同一 requestId，新建另一个对象才换新值")
        }
        val normalized = CanonicalParams.normalizeName(params.name.orEmpty(), label = "点位名称")
        val lat = requireLatitude(params.lat)
        val lng = requireLongitude(params.lng)
        val address = optionalTextWithin(params.address, MAX_ADDRESS_WIDTH, "address")
        val poiUid = optionalText(params.poiUid)?.also {
            if (it.length > MAX_POI_UID_LENGTH) {
                throw AppFunctionFailure.invalidArgument("poiUid 超过 $MAX_POI_UID_LENGTH 个字符；请缩短后重试")
            }
        }
        val note = optionalTextWithin(params.note, MAX_NOTE_WIDTH, "note")
        val categoryId = optionalText(params.categoryId) ?: BuiltinIds.OTHER
        val listIds = CanonicalParams.canonicalSet(params.listIds.orEmpty())

        val digest = CanonicalParams.digestOf(
            "name" to JsonPrimitive(normalized.value),
            "lat" to JsonPrimitive(lat),
            "lng" to JsonPrimitive(lng),
            "address" to CanonicalParams.nullableText(address),
            "categoryId" to JsonPrimitive(categoryId),
            "poiUid" to CanonicalParams.nullableText(poiUid),
            "note" to CanonicalParams.nullableText(note),
            "listIds" to CanonicalParams.stringsJson(listIds),
        )

        val outcome = ledger.execute(
            functionName = FUNCTION_ADD_PLACE,
            requestId = requestId,
            paramsDigest = digest,
            serializer = AddPlaceResult.serializer(),
        ) {
            val category = categoryRepository.getById(categoryId)
                ?: throw AppFunctionFailure.elementNotFound("分类不存在；请先调用 getCategories 确认 categoryId 是否最新（可能已被删除）")
            listIds.forEach { listId ->
                if (listRepository.getById(listId) == null) {
                    throw AppFunctionFailure.elementNotFound("清单不存在；请先调用 getLists 确认 listId 是否最新（可能已被删除）")
                }
            }
            placeRepository.findNearbyDuplicate(normalized.value, lat, lng)?.let {
                throw AppFunctionFailure.elementAlreadyExists("5 米内已存在同名点位；请更换名称或坐标后重试")
            }

            val now = System.currentTimeMillis()
            val entity = PlaceEntity(
                id = UUID.randomUUID().toString(),
                name = normalized.value,
                address = address,
                lat = lat,
                lng = lng,
                categoryId = categoryId,
                iconKey = null,
                color = null,
                note = note,
                fieldValues = "{}",
                source = PlaceEntity.SOURCE_MANUAL,
                poiUid = poiUid,
                visited = false,
                visitedAt = null,
                createdAt = now,
                updatedAt = now,
            )
            val saved = try {
                placeRepository.add(entity)
            } catch (duplicate: DuplicatePlaceException) {
                throw AppFunctionFailure.elementAlreadyExists("已存在同名且坐标相同的点位；请更换名称或坐标后重试")
            }
            listIds.forEach { listId -> listRepository.addPlace(saved.id, listId) }

            AddPlaceResult(
                place = saved.toSummary(category.name),
                nameTruncated = normalized.truncated,
                listIds = listIds,
            )
        }

        if (!outcome.replayed) {
            // 事务已提交；区域回填是后台优化，失败不应把已成功的创建改判为失败。
            try {
                regionRefresher.markDirty()
                regionRefresher.kick()
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                // 自愈失败留待下一次 kick 重试（markDirty 已尽力写入）。
            }
        }
        return outcome.value
    }

    /**
     * 分页查询点位摘要；多个过滤条件取交集。
     *
     * 过滤、排序（`createdAt DESC, id ASC`）与分页全部下推到 SQL，页行与总数同一次读事务取回；
     * 分类名仍按当前页行的 `categoryId` 从分类表映射（分类表很小）。关键词的大小写折叠由
     * 运行时 SQLite 的 `LIKE` 决定（标准 SQLite 只折叠 ASCII，启用 ICU 的构建折叠更多字母），
     * 不保证与 Kotlin `ignoreCase` 完全一致；中文无大小写，结果不变。
     */
    suspend fun getPlaces(params: GetPlacesParams): PlacePage {
        val request = Paging.resolve(params.offset, params.limit)
        val listId = optionalText(params.listId)
        val categoryId = optionalText(params.categoryId)
        val keyword = optionalText(params.nameKeyword)

        val categories = categoryRepository.getAll().associateBy { it.id }
        if (listId != null) {
            listRepository.getById(listId) ?: throw AppFunctionFailure.elementNotFound("清单不存在；请先调用 getLists 确认 listId 是否最新（可能已被删除）")
        }
        if (categoryId != null && !categories.containsKey(categoryId)) {
            throw AppFunctionFailure.elementNotFound("分类不存在；请先调用 getCategories 确认 categoryId 是否最新（可能已被删除）")
        }

        val page = placeRepository.queryPage(
            categoryId = categoryId,
            visited = params.visited,
            nameKeyword = keyword,
            listId = listId,
            offset = request.offset,
            limit = request.limit,
        )
        return PlacePage(
            items = page.items.map { it.toSummary(categoryDisplayName(categories[it.categoryId])) },
            total = page.total,
            offset = request.offset,
            limit = request.limit,
            hasMore = request.offset + page.items.size < page.total,
        )
    }

    /**
     * 点位完整详情。`scheduleScope` 的 `UPCOMING` 只保留结束时间不早于当前时刻的安排
     * （含进行中段）；时间基准取调用时刻一次。
     */
    suspend fun getPlaceDetails(params: GetPlaceDetailsParams): PlaceDetails {
        val placeId = requireId(params.placeId, "点位 placeId")
        val scope = optionalText(params.scheduleScope)?.uppercase() ?: SCHEDULE_UPCOMING
        if (scope != SCHEDULE_UPCOMING && scope != SCHEDULE_ALL) {
            throw AppFunctionFailure.invalidArgument("scheduleScope 只能是 UPCOMING 或 ALL；请传其中之一（省略取 UPCOMING）")
        }
        val place = placeRepository.getById(placeId)
            ?: throw AppFunctionFailure.elementNotFound("点位不存在；请先调用 getPlaces 查看点位是否仍在（可能已被删除）")
        return buildDetails(place, includePast = scope == SCHEDULE_ALL)
    }

    /**
     * 版本化修改点位的名称、备注、分类与到访状态。
     *
     * 坐标、图标、自定义字段值与清单集合本版不开放。`SetFieldText` 三态：
     * 外层缺省 = 不改，`{"value": null}` = 清空，`{"value": "x"}` = 设为。
     * 与当前值完全相同时返回 `APPLIED` 且不推进版本。
     */
    suspend fun updatePlace(params: UpdatePlaceParams): UpdatePlaceResult {
        val placeId = requireId(params.placeId, "点位 placeId")
        val expected = params.expectedUpdatedAt
        if (expected == null || expected <= 0) {
            throw AppFunctionFailure.invalidArgument("expectedUpdatedAt 必须是正数；请先调用 getPlaceDetails 读取最新 updatedAt 后原样回传，不要传 0 或自造")
        }
        val nameProvided = params.name != null
        val noteProvided = params.note != null
        val visitedProvided = params.visited != null
        val categoryId = optionalText(params.categoryId)
        val categoryProvided = categoryId != null
        if (!nameProvided && !noteProvided && !categoryProvided && !visitedProvided) {
            throw AppFunctionFailure.invalidArgument("至少提供一个可修改字段；请提供 name、note、categoryId、visited 至少一项")
        }
        val normalizedName = if (nameProvided) {
            CanonicalParams.normalizeName(params.name.orEmpty(), label = "点位名称")
        } else {
            null
        }
        val noteValue = if (noteProvided) {
            optionalTextWithin(params.note?.value, MAX_NOTE_WIDTH, "note")
        } else {
            null
        }

        val nameTruncated = normalizedName?.truncated == true
        return AppFunctionWriteGate.withWriteAccess {
            regionRefresher.inTransaction {
                // 存在性（点位、目标分类）先于版本校验；读取、版本比对与「无变化」判定在同一事务内完成，
                // 并发更新在事务内表现为版本冲突，不会返回过期的 APPLIED。
                placeRepository.getById(placeId)
                    ?: throw AppFunctionFailure.elementNotFound("点位不存在；请先调用 getPlaceDetails 确认 placeId 是否最新（可能已被删除）")
                if (categoryId != null) {
                    categoryRepository.getById(categoryId)
                        ?: throw AppFunctionFailure.elementNotFound("分类不存在；请先调用 getCategories 确认 categoryId 是否最新（可能已被删除）")
                }

                try {
                    val updated = placeRepository.updateVersioned(placeId, expected) { entity ->
                        val nextName = normalizedName?.value ?: entity.name
                        val nextNote = if (noteProvided) noteValue else entity.note
                        val nextCategoryId = categoryId ?: entity.categoryId
                        val nextVisited = params.visited ?: entity.visited
                        val unchanged = nextName == entity.name &&
                            nextNote == entity.note &&
                            nextCategoryId == entity.categoryId &&
                            nextVisited == entity.visited
                        if (unchanged) throw UnchangedPlaceException(entity)
                        val stamp = System.currentTimeMillis()
                        val nextVisitedAt = when {
                            !visitedProvided -> entity.visitedAt
                            !nextVisited -> null
                            !entity.visited || entity.visitedAt == null -> stamp
                            else -> entity.visitedAt
                        }
                        entity.copy(
                            name = nextName,
                            note = nextNote,
                            categoryId = nextCategoryId,
                            visited = nextVisited,
                            visitedAt = nextVisitedAt,
                        )
                    }
                    UpdatePlaceResult(
                        status = STATUS_APPLIED,
                        place = buildDetails(updated, includePast = false),
                        currentUpdatedAt = updated.updatedAt,
                        nameTruncated = nameTruncated,
                    )
                } catch (unchanged: UnchangedPlaceException) {
                    UpdatePlaceResult(
                        status = STATUS_APPLIED,
                        place = buildDetails(unchanged.entity, includePast = false),
                        currentUpdatedAt = unchanged.entity.updatedAt,
                        nameTruncated = nameTruncated,
                    )
                } catch (conflict: VersionConflictException) {
                    val latest = placeRepository.getById(placeId)
                        ?: throw AppFunctionFailure.elementNotFound("点位不存在；请先调用 getPlaceDetails 确认 placeId 是否最新（可能已被删除）")
                    UpdatePlaceResult(
                        status = STATUS_CONFLICT,
                        place = buildDetails(latest, includePast = false),
                        currentUpdatedAt = latest.updatedAt,
                        nameTruncated = nameTruncated,
                    )
                } catch (duplicate: DuplicatePlaceException) {
                    if (categoryId != null && categoryRepository.getById(categoryId) == null) {
                        throw AppFunctionFailure.elementNotFound("分类不存在；请先调用 getCategories 确认 categoryId 是否最新（可能已被删除）")
                    }
                    throw AppFunctionFailure.elementAlreadyExists(
                        duplicate.message?.takeIf { it.isNotBlank() }
                            ?: "已存在同名且坐标相同的点位；请更换名称或坐标后重试",
                    )
                } catch (conflict: CategoryTemplateException) {
                    throw AppFunctionFailure.invalidArgument(conflict.message.orEmpty())
                } catch (illegal: IllegalArgumentException) {
                    throw AppFunctionFailure.elementNotFound("点位不存在或已被删除；请先调用 getPlaceDetails 确认 placeId 是否最新")
                }
            }
        }
    }

    /**
     * GCJ02 逆地理。上游返回 `null`（失败）时抛内部 `INTERNAL`，不当作「无地址」成功；
     * 上游回调无响应超过 8 秒按超时返回内部错误，不永久挂起。
     */
    suspend fun reverseGeocode(params: ReverseGeocodeParams): ReverseGeocodeResult {
        val lat = requireLatitude(params.lat)
        val lng = requireLongitude(params.lng)
        val info = try {
            withTimeout(REVERSE_GEOCODE_TIMEOUT_MS) { reverseGeocodeGateway.reverse(lat, lng) }
        } catch (timeout: TimeoutCancellationException) {
            throw AppFunctionFailure.internal("逆地理编码超时，请检查网络后重试", timeout)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Exception) {
            throw AppFunctionFailure.internal("逆地理编码失败，请检查网络后重试", error)
        } ?: throw AppFunctionFailure.internal("逆地理编码失败，请检查网络后重试")
        if (info.address.isBlank() && info.semantic.isBlank()) {
            throw AppFunctionFailure.internal("逆地理编码失败，请检查网络后重试")
        }

        return ReverseGeocodeResult(
            address = info.address.ifBlank { info.semantic },
            semantic = info.semantic,
            poiName = info.poiName,
            province = info.province,
            city = info.city,
            district = info.district,
        )
    }

    // ---------------- 内部实现 ----------------

    private suspend fun awaitSuggestions(keyword: String, city: String): List<SuggestionItem>? =
        suspendCancellableCoroutine { continuation ->
            val handle = suggestionGateway.searchCancellable(keyword, city) { result ->
                if (continuation.isActive) continuation.resume(result)
            }
            continuation.invokeOnCancellation { handle.cancel() }
        }

    /** 分类行缺失（脏数据/旧备份导入）时统一回退为「未知分类」，列表与详情共用。 */
    private fun categoryDisplayName(category: CategoryEntity?): String = category?.name ?: "未知分类"

    private suspend fun buildDetails(place: PlaceEntity, includePast: Boolean): PlaceDetails {
        val category = categoryRepository.getById(place.categoryId)
        val values = FieldValuesCodec.decode(place.fieldValues)
        val customFields = FieldSchemaCodec.decode(place.customSchema)
        val schema = FieldSchemaCodec.decode(category?.fieldSchema ?: "[]").excludingCustomFieldKeys(customFields) +
            customFields

        val lists = placeRepository.listsOfPlace(place.id)
            .map { ListRefSummary(listId = it.id, name = it.name, colorHex = it.color) }

        val now = LocalDateTime.now()
        val allSchedules = tripRepository.schedulesForPlace(place.id)
            .map { it.toPlaceSchedule() }
            .filter { includePast || !it.endAt.isBefore(now) }
            .sortedWith(SCHEDULE_ORDER)
        val schedules = allSchedules.take(MAX_SCHEDULES)

        return PlaceDetails(
            place = place.toSummary(categoryDisplayName(category)),
            note = place.note,
            lists = lists,
            fields = schema.map { def -> def.toFieldValue(values[def.key]) },
            schedules = schedules,
            schedulesTotal = allSchedules.size,
            schedulesTruncated = allSchedules.size > MAX_SCHEDULES,
        )
    }

    private fun requireId(value: String?, field: String): String {
        val trimmed = value?.trim().orEmpty()
        if (trimmed.isEmpty()) {
            throw AppFunctionFailure.invalidArgument("$field 不能为空；请传入有效 id")
        }
        return trimmed
    }

    /** 坐标必填且成对；非有限数或越界都按非法参数处理。 */
    private fun requireLatitude(value: Double?): Double {
        val latitude = value ?: throw AppFunctionFailure.invalidArgument("坐标必须成对提供；请同时提供 lat 和 lng")
        if (!latitude.isFinite() || latitude < -90.0 || latitude > 90.0) {
            throw AppFunctionFailure.invalidArgument("纬度必须是 -90 到 90 之间的有限数")
        }
        return latitude
    }

    private fun requireLongitude(value: Double?): Double {
        val longitude = value ?: throw AppFunctionFailure.invalidArgument("坐标必须成对提供；请同时提供 lat 和 lng")
        if (!longitude.isFinite() || longitude < -180.0 || longitude > 180.0) {
            throw AppFunctionFailure.invalidArgument("经度必须是 -180 到 180 之间的有限数")
        }
        return longitude
    }

    /** 可选文本：trim 后为空视为未提供。 */
    private fun optionalText(value: String?): String? =
        value?.trim()?.takeIf { it.isNotEmpty() }

    /**
     * 带宽度上限的可选文本：超过 [maxWidth] 个汉字宽直接拒绝。
     * 不截断——名称截断有 `nameTruncated` 回传，备注/地址被悄悄截掉一截调用方无从得知。
     */
    private fun optionalTextWithin(value: String?, maxWidth: Float, field: String): String? {
        val text = optionalText(value)
        if (text != null && NameWidth.widthOf(text) > maxWidth) {
            throw AppFunctionFailure.invalidArgument("$field 超过 ${maxWidth.toInt()} 个汉字宽；请缩短后重试")
        }
        return text
    }

    private fun resolveSearchLimit(limit: Int?): Int {
        if (limit == null || limit == 0) return DEFAULT_SEARCH_LIMIT
        if (limit < 0) {
            throw AppFunctionFailure.invalidArgument("limit 不能为负数；请传 1 到 20 之间的整数（省略或 0 取 20）")
        }
        if (limit > MAX_SEARCH_LIMIT) {
            throw AppFunctionFailure.limitExceeded("limit 最大为 $MAX_SEARCH_LIMIT；请把 limit 降到不超过 $MAX_SEARCH_LIMIT 后重试（省略取 20）")
        }
        return limit
    }

    /** 上游候选的坐标只有有限且落在 GCJ02 合法范围时才算可用；无名称的上游行不是有效候选。 */
    private fun SuggestionItem.toCandidate(): PlaceCandidate? {
        if (name.isBlank()) return null
        val usableLat = lat?.takeIf { it.isFinite() && it in -90.0..90.0 }
        val usableLng = lng?.takeIf { it.isFinite() && it in -180.0..180.0 }
        val selectable = usableLat != null && usableLng != null
        return PlaceCandidate(
            name = name,
            address = optionalText(address),
            city = optionalText(city),
            district = optionalText(district),
            tag = optionalText(tag),
            poiUid = optionalText(uid),
            lat = if (selectable) usableLat else null,
            lng = if (selectable) usableLng else null,
            selectable = selectable,
        )
    }

    private fun com.visualzyzy.chuxingdazi.data.db.dao.ScheduleWithTripRow.toPlaceSchedule(): PlaceSchedule {
        val date = try {
            LocalDate.parse(schedule.planDate)
        } catch (error: DateTimeParseException) {
            throw AppFunctionFailure.internal("点位安排的日期格式非法", error)
        }
        val startOfDay = date.atStartOfDay()
        return PlaceSchedule(
            scheduleId = schedule.id,
            tripId = schedule.tripId,
            tripName = tripName,
            startAt = startOfDay.plusMinutes(schedule.startMin.toLong()),
            endAt = startOfDay.plusMinutes(schedule.endMin.toLong()),
            updatedAt = schedule.updatedAt,
        )
    }

    private fun FieldDef.toFieldValue(element: JsonElement?): PlaceFieldValue =
        PlaceFieldValue(
            key = key,
            label = label,
            type = type.name,
            valueText = renderFieldValue(element),
        )

    private fun renderFieldValue(element: JsonElement?): String? = when (element) {
        null, JsonNull -> null
        is JsonPrimitive -> element.content.takeIf { it.isNotBlank() }
        else -> element.toString()
    }

    /** 事务内判定为无变化：抛出让仓储事务回滚（不写入、不推进版本），外层按 APPLIED 返回。 */
    private class UnchangedPlaceException(val entity: PlaceEntity) : Exception()

    private companion object {
        const val FUNCTION_ADD_PLACE = "addPlace"
        const val DEFAULT_SEARCH_LIMIT = 20
        const val MAX_SEARCH_LIMIT = 20
        const val SEARCH_TIMEOUT_MS = 8_000L
        const val REVERSE_GEOCODE_TIMEOUT_MS = 8_000L
        const val MAX_SCHEDULES = 200

        /** 备注的宽度上限（单位 = 中文汉字）；超出返回参数非法，不截断。 */
        const val MAX_NOTE_WIDTH = 500f

        /** 地址的宽度上限（单位 = 中文汉字）；超出返回参数非法，不截断。 */
        const val MAX_ADDRESS_WIDTH = 200f

        /** 地图 POI 标识的字符数上限；超出返回参数非法，不截断。 */
        const val MAX_POI_UID_LENGTH = 128

        const val SCHEDULE_UPCOMING = "UPCOMING"
        const val SCHEDULE_ALL = "ALL"

        const val STATUS_APPLIED = "APPLIED"
        const val STATUS_CONFLICT = "CONFLICT"

        val SCHEDULE_ORDER: Comparator<PlaceSchedule> = compareBy<PlaceSchedule> { it.startAt }
            .thenBy { it.scheduleId }
    }
}

/** 点位实体到函数模型：分类名由调用方按当前分类表提供。 */
internal fun PlaceEntity.toSummary(categoryName: String): PlaceSummary =
    PlaceSummary(
        placeId = id,
        name = name,
        address = address,
        categoryId = categoryId,
        categoryName = categoryName,
        lat = lat,
        lng = lng,
        visited = visited,
        visitedAt = visitedAt,
        updatedAt = updatedAt,
    )
