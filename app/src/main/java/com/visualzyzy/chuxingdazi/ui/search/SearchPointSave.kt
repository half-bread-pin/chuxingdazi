package com.visualzyzy.chuxingdazi.ui.search

import com.visualzyzy.chuxingdazi.data.db.entity.PlaceEntity
import com.visualzyzy.chuxingdazi.data.tencent.SuggestionItem
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine

/** 名称判定统一入口：自定义名称优先，空名称回退原名，原名也空时回退占位名称。 */
internal fun effectivePlaceName(customName: String, itemName: String): String =
    customName.trim().ifBlank { itemName.trim().ifBlank { "未命名地点" } }

internal enum class DuplicateReason {
    PoiUid,
    OriginalName,
    CustomName,
}

internal data class PlaceLookup(
    val existing: PlaceEntity? = null,
    val reason: DuplicateReason? = null,
    val similar: List<PlaceEntity> = emptyList(),
)

internal enum class ListMembership(val label: String) {
    SAVED("已加入"),
    MISSING("未加入"),
    UNVERIFIED("尚未核实"),
}

internal sealed interface SearchPointSave {
    data object Saving : SearchPointSave
    data class Existing(
        val place: PlaceEntity,
        val checkedName: String,
        val reason: DuplicateReason,
    ) : SearchPointSave
    data class ConfirmSimilar(val places: List<PlaceEntity>) : SearchPointSave
    data class Failed(val message: String) : SearchPointSave
    data class Saved(
        val place: PlaceEntity,
        val memberships: Map<String, ListMembership>,
    ) : SearchPointSave {
        val complete: Boolean get() = memberships.values.all { it == ListMembership.SAVED }
    }
}

/**
 * 旧的重复结论是否仍适用于当前草稿的有效名称。
 * 自定义名称命中只在有效名称未变时生效；POI/原名命中与名称无关，改名仍须阻止重复提交。
 */
internal fun SearchPointSave.Existing.appliesTo(currentName: String): Boolean =
    currentName == checkedName || reason != DuplicateReason.CustomName

internal suspend fun checkListMemberships(
    listIds: Set<String>,
    contains: suspend (String) -> Boolean,
    add: suspend (String) -> Unit,
): Map<String, ListMembership> = listIds.associateWith { listId ->
    try {
        if (contains(listId)) {
            ListMembership.SAVED
        } else {
            try {
                add(listId)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // 写入报错也可能已经提交，统一重读实际归属。
            }
            if (contains(listId)) ListMembership.SAVED else ListMembership.MISSING
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        ListMembership.UNVERIFIED
    }
}

internal suspend fun awaitSearchResults(
    request: ((List<SuggestionItem>?) -> Unit) -> (() -> Unit),
): List<SuggestionItem>? = suspendCancellableCoroutine { continuation ->
    val cancel = request { continuation.resume(it) }
    continuation.invokeOnCancellation { cancel() }
}
