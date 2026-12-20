package com.visualzyzy.chuxingdazi.ui.filter

import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.visualzyzy.chuxingdazi.data.prefs.FilterState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow

sealed interface ListFilterMembership {
    data object Inactive : ListFilterMembership
    data object Loading : ListFilterMembership
    data object Failed : ListFilterMembership
    data class Ready(val placeIds: Set<String>) : ListFilterMembership

    val hasResults: Boolean get() = this == Inactive || this is Ready
}

internal fun observeListFilterMembership(
    listIds: Set<String>,
    observePlaceIdsInList: (String) -> Flow<Set<String>>,
): Flow<ListFilterMembership> = flow {
    if (listIds.isEmpty()) {
        emit(ListFilterMembership.Inactive)
    } else {
        emit(ListFilterMembership.Loading)
        val relations = listIds.map(observePlaceIdsInList)
        emitAll(combine<Set<String>, ListFilterMembership>(relations) { memberships ->
            ListFilterMembership.Ready(memberships.flatMap { it }.toSet())
        })
    }
}.catch { error ->
    if (error is CancellationException || error !is Exception) throw error
    emit(ListFilterMembership.Failed)
}

@Composable
internal fun rememberListFilterMembership(
    filter: FilterState,
    observeMembership: (Set<String>) -> Flow<ListFilterMembership>,
): Pair<ListFilterMembership, () -> Unit> {
    if (!filter.listFilterEnabled || filter.listIds.isEmpty()) {
        return ListFilterMembership.Inactive to {}
    }

    // 选择或重试变更时立即清空上次的成员数据，等当前查询返回后再显示结果。
    return key(filter.listIds, observeMembership) {
        var attempt by remember { mutableIntStateOf(0) }
        val membership = key(attempt) {
            val relations = remember { observeMembership(filter.listIds) }
            relations.collectAsStateWithLifecycle(ListFilterMembership.Loading).value
        }
        val retry: () -> Unit = { attempt++ }
        membership to retry
    }
}

@Composable
internal fun ListFilterFeedback(
    membership: ListFilterMembership,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val message = when (membership) {
        ListFilterMembership.Loading -> "正在加载清单筛选结果"
        ListFilterMembership.Failed -> "清单筛选结果加载失败"
        else -> return
    }
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = message,
            modifier = Modifier.weight(1f, fill = false).semantics { liveRegion = LiveRegionMode.Polite },
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (membership == ListFilterMembership.Failed) {
            TextButton(onClick = onRetry) { Text("重试") }
        }
    }
}
