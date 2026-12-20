package com.visualzyzy.chuxingdazi.ui.search

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.visualzyzy.chuxingdazi.data.tencent.SuggestionItem
import com.visualzyzy.chuxingdazi.data.tencent.SuggestionSearcher
import com.visualzyzy.chuxingdazi.data.db.entity.CategoryEntity
import com.visualzyzy.chuxingdazi.data.db.entity.ListEntity
import com.visualzyzy.chuxingdazi.data.db.entity.PlaceEntity
import com.visualzyzy.chuxingdazi.data.prefs.Prefs
import com.visualzyzy.chuxingdazi.data.repo.CategoryRepository
import com.visualzyzy.chuxingdazi.data.repo.CategoryTemplateException
import com.visualzyzy.chuxingdazi.data.repo.DuplicatePlaceException
import com.visualzyzy.chuxingdazi.data.repo.ListRepository
import com.visualzyzy.chuxingdazi.data.repo.NameConflictException
import com.visualzyzy.chuxingdazi.data.repo.PlaceRepository
import com.visualzyzy.chuxingdazi.ui.filter.observeListFilterMembership
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

data class SearchResultRow(
    val item: SuggestionItem,
    val inLibrary: Boolean,
    val nearMiss: Boolean = false,
    val sameNameInResults: Boolean = false,
) {
    val hasCoords: Boolean get() = item.lat != null && item.lng != null
}

@HiltViewModel
class SearchViewModel @Inject constructor(
    private val placeRepository: PlaceRepository,
    private val listRepository: ListRepository,
    private val categoryRepository: CategoryRepository,
    private val regionHealer: com.visualzyzy.chuxingdazi.data.repo.RegionHealer,
    @ApplicationContext private val appContext: Context,
) : ViewModel() {

    private val searcher = SuggestionSearcher(appContext)
    internal var requestSuggestions: (String, String?, (List<SuggestionItem>?) -> Unit) -> (() -> Unit) =
        searcher::search

    val categories: StateFlow<List<CategoryEntity>> =
        categoryRepository.observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val allLists: StateFlow<List<ListEntity>> =
        listRepository.observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    internal fun observeListMembership(listIds: Set<String>) =
        observeListFilterMembership(listIds, listRepository::observePlaceIdsInList)

    // 第六轮（2026-11-06）：S05b 详情页地图也要显示已有点位标记（按 S04 筛选设置，与主界面同一份数据）
    val places: StateFlow<List<PlaceEntity>> =
        placeRepository.observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    // 第七轮（2026-11-06）：S04「按照地区筛选」数据源（省份表 / 省份-城市记录表，DB 聚合实时流）
    val provinceCounts: StateFlow<List<com.visualzyzy.chuxingdazi.data.db.dao.RegionCountRow>> =
        placeRepository.observeProvinceCounts()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val provinceCityCounts: StateFlow<List<com.visualzyzy.chuxingdazi.data.db.dao.RegionCityCountRow>> =
        placeRepository.observeProvinceCityCounts()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** 第十六轮：S04「地区未知」胶囊数量（region 信息不全的点位）。 */
    val unknownRegionCount: StateFlow<Int> =
        placeRepository.observeUnknownRegionCount()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    val recentSearches: StateFlow<List<String>> =
        Prefs.recentSearches(appContext).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    var query by androidx.compose.runtime.mutableStateOf("")
        private set

    private val _rows = MutableStateFlow<List<SearchResultRow>?>(null)
    val rows: StateFlow<List<SearchResultRow>?> = _rows.asStateFlow()
    private val _searching = MutableStateFlow(false)
    val searching: StateFlow<Boolean> = _searching.asStateFlow()
    private val _requestRejected = MutableStateFlow(false)
    val requestRejected: StateFlow<Boolean> = _requestRejected.asStateFlow()
    private val _city = MutableStateFlow<String?>(null)
    val city: StateFlow<String?> = _city.asStateFlow()
    // 2026-11-19：多选/批量添加已按用户定调移除（勾选集合/批量入库随之删除）

    private var searchJob: Job? = null
    private var historyJob: Job? = null
    private var cityChosen = false
    private val _pointSave = MutableStateFlow<Pair<String, SearchPointSave>?>(null)
    internal val pointSave = _pointSave.asStateFlow()

    init {
        viewModelScope.launch {
            val stored = Prefs.lastCity(appContext).first()
            if (!cityChosen) applyCity(stored)
        }
    }

    fun onQueryChange(value: String) {
        query = value
        historyJob?.cancel()
        val keyword = value.trim()
        if (keyword.isNotEmpty()) {
            historyJob = viewModelScope.launch {
                delay(300)
                Prefs.addRecentSearch(appContext, keyword)
            }
        }
        search(keyword)
    }

    private fun search(keyword: String) {
        searchJob?.cancel()
        _rows.value = null
        _requestRejected.value = false
        _searching.value = keyword.isNotEmpty()
        if (keyword.isEmpty()) return
        val requestedCity = _city.value
        searchJob = viewModelScope.launch {
            delay(300)
            val result = try {
                val items = withTimeoutOrNull(30_000) {
                    awaitSearchResults { callback -> requestSuggestions(keyword, requestedCity, callback) }
                }
                val sameName = items.orEmpty().filter { it.lat != null && it.lng != null }
                    .groupBy { it.name.trim() }.filterValues { matches ->
                        matches.distinctBy { it.uid ?: Triple(it.lat, it.lng, it.address) }.size > 1
                    }.keys
                items?.map { item ->
                    val existing = findExisting(item)
                    val lat = item.lat
                    val lng = item.lng
                    val near = existing == null && lat != null && lng != null &&
                        placeRepository.findVeryClosePlace(lat, lng) != null
                    SearchResultRow(item, existing != null, near, item.name.trim() in sameName)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            ensureActive()
            _rows.value = result
            _requestRejected.value = result == null
            _searching.value = false
        }
    }

    fun retry() = search(query.trim())

    /** P67（2026-11-04）第四轮：清空全部最近搜索（搜索页小垃圾桶「确认」）。 */
    fun clearRecentSearches() {
        viewModelScope.launch { Prefs.clearRecentSearches(appContext) }
    }

    fun clearQuery() = onQueryChange("")

    internal fun addSingle(
        draftId: String,
        item: SuggestionItem,
        categoryId: String,
        listIds: Set<String>,
        customName: String = "",
        note: String = "",
        iconKey: String? = null,
        fieldValuesJson: String = "{}",
        customSchemaJson: String = "[]",
        confirmedSimilarIds: Set<String> = emptySet(),
    ) {
        val lat = item.lat ?: return
        val lng = item.lng ?: return
        val now = System.currentTimeMillis()
        val place = PlaceEntity(
            id = draftId,
            name = effectivePlaceName(customName, item.name),
            address = item.address ?: listOfNotNull(item.city, item.district).joinToString("").ifBlank { null },
            lat = lat,
            lng = lng,
            categoryId = categoryId,
            iconKey = iconKey?.takeIf { it.isNotBlank() },
            color = null,
            note = note.trim().takeIf { it.isNotBlank() },
            fieldValues = fieldValuesJson,
            customSchema = customSchemaJson,
            source = PlaceEntity.SOURCE_SEARCH,
            poiUid = item.uid?.takeIf { it.isNotBlank() },
            province = item.province?.takeIf { it.isNotBlank() },
            city = item.city?.takeIf { it.isNotBlank() },
            visited = false,
            createdAt = now,
            updatedAt = now,
        )
        savePoint(draftId) {
            // 草稿标识跨重试复用，写入点位后只继续补清单关系。
            val saved = placeRepository.getById(draftId) ?: run {
                val lookup = lookupPlace(item, place.name)
                lookup.existing?.let { existing ->
                    return@savePoint SearchPointSave.Existing(
                        place = existing,
                        checkedName = place.name,
                        reason = lookup.reason ?: DuplicateReason.OriginalName,
                    )
                }
                if (lookup.similar.any { it.id !in confirmedSimilarIds }) {
                    return@savePoint SearchPointSave.ConfirmSimilar(lookup.similar)
                }
                val created = try {
                    placeRepository.add(place)
                } catch (e: DuplicatePlaceException) {
                    val existing = findExisting(item, place.name)
                    if (existing != null) {
                        return@savePoint SearchPointSave.Existing(
                            place = existing.place,
                            checkedName = place.name,
                            reason = existing.reason,
                        )
                    }
                    throw e
                }
                viewModelScope.launch {
                    try {
                        regionHealer.markDirty()
                        regionHealer.kick()
                        if (created.province.isNullOrBlank()) regionHealer.healPlacesNow(listOf(created))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // 地区补全独立于点位和清单保存。
                    }
                }
                created
            }
            finishMemberships(saved, listIds)
        }
    }

    internal fun retryMemberships(draftId: String, saved: SearchPointSave.Saved) {
        if (_pointSave.value != (draftId to saved) || saved.complete) return
        val pending = saved.memberships.filterValues { it != ListMembership.SAVED }.keys
        savePoint(draftId) {
            val place = placeRepository.getById(saved.place.id)
                ?: return@savePoint SearchPointSave.Failed("点位已被移除，请重新核对后再操作")
            // 已完成的清单由后续编辑接管，重试不能恢复后来移出的成员。
            val retried = finishMemberships(place, pending)
            retried.copy(memberships = saved.memberships + retried.memberships)
        }
    }

    internal fun dismissSaveMessage(draftId: String) {
        val current = _pointSave.value ?: return
        if (current.first == draftId && current.second is SearchPointSave.ConfirmSimilar) {
            _pointSave.value = null
        }
    }

    private fun savePoint(draftId: String, write: suspend () -> SearchPointSave) {
        if (_pointSave.value?.second == SearchPointSave.Saving) return
        val previous = _pointSave.value?.takeIf { it.first == draftId }?.second
        _pointSave.value = draftId to SearchPointSave.Saving
        viewModelScope.launch {
            val result = try {
                write()
            } catch (e: CancellationException) {
                throw e
            } catch (e: CategoryTemplateException) {
                SearchPointSave.Failed(e.message ?: "模板字段与点位自定义字段冲突，请更换分类")
            } catch (_: Exception) {
                if (previous is SearchPointSave.Saved) {
                    previous.copy(memberships = previous.memberships.mapValues { (_, status) ->
                        if (status == ListMembership.SAVED) status else ListMembership.UNVERIFIED
                    })
                } else {
                    SearchPointSave.Failed("未能核实保存结果，请重试")
                }
            }
            _pointSave.value = draftId to result
        }
    }

    private suspend fun finishMemberships(place: PlaceEntity, listIds: Set<String>): SearchPointSave.Saved =
        SearchPointSave.Saved(
            place,
            checkListMemberships(listIds, { listRepository.isPlaceInList(place.id, it) }) {
                listRepository.addPlace(place.id, it)
            },
        )

    internal suspend fun lookupPlace(
        item: SuggestionItem,
        name: String = effectivePlaceName("", item.name),
    ): PlaceLookup {
        val existing = findExisting(item, name)
        if (existing != null) {
            return PlaceLookup(existing = existing.place, reason = existing.reason)
        }
        val lat = item.lat ?: return PlaceLookup()
        val lng = item.lng ?: return PlaceLookup()
        val near = placeRepository.findVeryClosePlace(lat, lng)
        val sameName = placeRepository.getAll().filter {
            it.name.trim().equals(name.trim(), ignoreCase = true) ||
                it.name.trim().equals(item.name.trim(), ignoreCase = true)
        }
        return PlaceLookup(similar = (listOfNotNull(near) + sameName).distinctBy { it.id })
    }

    private data class ExistingMatch(val place: PlaceEntity, val reason: DuplicateReason)

    private suspend fun findExisting(
        item: SuggestionItem,
        name: String = effectivePlaceName("", item.name),
    ): ExistingMatch? {
        val uid = item.uid?.takeIf { it.isNotBlank() }
        if (uid != null) {
            placeRepository.findByPoiUid(uid)?.let { return ExistingMatch(it, DuplicateReason.PoiUid) }
        }
        val lat = item.lat ?: return null
        val lng = item.lng ?: return null
        val originalName = effectivePlaceName("", item.name)
        placeRepository.findNearbyDuplicate(originalName, lat, lng)
            ?.let { return ExistingMatch(it, DuplicateReason.OriginalName) }
        if (name != originalName) {
            placeRepository.findNearbyDuplicate(name, lat, lng)
                ?.let { return ExistingMatch(it, DuplicateReason.CustomName) }
        }
        return null
    }

    fun saveCity(cityName: String) {
        cityChosen = true
        applyCity(cityName)
        viewModelScope.launch {
            Prefs.saveLastCity(appContext, cityName)
        }
    }

    private fun applyCity(cityName: String?) {
        if (_city.value == cityName) return
        _city.value = cityName
        if (query.isNotBlank()) search(query.trim())
    }

    /** @return null = 名称冲突 */
    suspend fun createList(name: String): ListEntity? = try {
        listRepository.create(name, null)
    } catch (e: NameConflictException) {
        null
    }

    /** 第十一轮：S05b 添加浮层内「＋新建分类」（与 S06/PickPlaceViewModel 同语义）。@return null = 名称冲突 */
    suspend fun createCategory(name: String, iconKey: String, color: String): CategoryEntity? = try {
        categoryRepository.create(name, iconKey, color)
    } catch (e: NameConflictException) {
        null
    }
}
