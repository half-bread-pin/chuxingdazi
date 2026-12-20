package com.visualzyzy.chuxingdazi.ui.markers

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.visualzyzy.chuxingdazi.data.db.entity.PlaceEntity
import com.visualzyzy.chuxingdazi.ui.common.PlaceSearchBar
import com.visualzyzy.chuxingdazi.ui.common.PlaceSearchMode
import com.visualzyzy.chuxingdazi.ui.theme.Primary

/**
 * P76（2026-11-05）S29 标记管理：设置 → 点位显示 → 标记管理。
 * 全库标记列表（按分类图标/颜色渲染 + 搜索过滤）。**不含新增标记**。
 *
 * 字段模板升级（2026-11-21 用户定调）：点标记行**不再弹底部编辑面板**，改为进入 S08
 * 编辑点位页（onEditPlace → 路由 s08?placeId=…）。原面板的改名/换分类/图标/清单/已到访/
 * 删除能力全部由 S08 承接（S08 已补图标行/已到访开关/删除行），本页回归纯列表。
 */
@Composable
fun MarkerManageScreen(
    onClose: () -> Unit,
    onEditPlace: (placeId: String) -> Unit,
    viewModel: MarkerManageViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val placesState by viewModel.placesState.collectAsStateWithLifecycle()
    val places = (placesState as? MarkerPlacesState.Loaded)?.places.orEmpty()
    val categories by viewModel.categories.collectAsStateWithLifecycle()
    val message by viewModel.message.collectAsStateWithLifecycle()

    var searchBars by rememberSaveable(stateSaver = markerSearchBarsSaver) {
        mutableStateOf(listOf(PlaceSearchBar()))
    }

    val categoriesById = remember(categories) { categories.associateBy { it.id } }

    LaunchedEffect(message) {
        message?.let {
            android.widget.Toast.makeText(context, it, android.widget.Toast.LENGTH_LONG).show()
            viewModel.consumeMessage()
        }
    }

    val filtered = remember(places, categories, searchBars) {
        com.visualzyzy.chuxingdazi.ui.common.filterPlacesBySearchBars(
            places = places,
            bars = searchBars,
        )
    }
    // 弹层 B「已有标记的省份」：库里已有的省份（按出现顺序去重）
    val markedProvinces = remember(places) {
        places.mapNotNull { it.province?.takeIf { p -> p.isNotBlank() } }.distinct()
    }

    Box(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Column(modifier = Modifier.fillMaxSize().statusBarsPadding()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onClose) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回设置")
                }
                Column(modifier = Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = "标记管理",
                        fontSize = 17.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.semantics { heading() },
                    )
                    Text(
                        text = "删除会同时从清单与行程移除",
                        fontSize = 10.5.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(modifier = Modifier.width(48.dp))
            }
            com.visualzyzy.chuxingdazi.ui.common.PlaceSearchBarsSection(
                bars = searchBars,
                onBarsChange = { searchBars = it },
                categories = categories,
                markedProvinces = markedProvinces,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            )
            val filtering = searchBars.any { it.isActive }
            Text(
                text = when (placesState) {
                    MarkerPlacesState.Loading -> "正在读取标记…"
                    MarkerPlacesState.Failed -> "无法读取标记"
                    is MarkerPlacesState.Loaded -> if (filtering) {
                        "找到 ${filtered.size} 个标记"
                    } else {
                        "共 ${places.size} 个标记"
                    }
                },
                modifier = Modifier
                    .padding(horizontal = 16.dp, vertical = 4.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                items(filtered, key = { it.id }) { place ->
                    val category = categoriesById[place.categoryId]
                    Surface(
                        shape = RoundedCornerShape(15.dp),
                        color = MaterialTheme.colorScheme.surface,
                        tonalElevation = 1.dp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(role = Role.Button, onClickLabel = "打开点位") { onEditPlace(place.id) },
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(parseMarkerColor(category?.color)),
                                contentAlignment = Alignment.Center,
                            ) {
                                MarkerCategoryIcon(category?.iconKey, 20.dp)
                            }
                            Spacer(modifier = Modifier.width(11.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = place.name,
                                        fontSize = 14.5.sp,
                                        fontWeight = FontWeight(600),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false),
                                    )
                                    if (place.visited) {
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(
                                            text = "已到访",
                                            fontSize = 9.5.sp,
                                            color = Primary,
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(4.dp))
                                                .background(Primary.copy(alpha = 0.1f))
                                                .padding(horizontal = 5.dp, vertical = 2.dp),
                                        )
                                    }
                                }
                                Text(
                                    text = listOfNotNull(
                                        category?.name ?: "未知分类",
                                        regionLabel(place),
                                    ).joinToString(" · "),
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = place.address?.takeIf { it.isNotBlank() } ?: "暂无地址",
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = null,
                                modifier = Modifier
                                    .size(18.dp)
                                    .rotate(180f),
                                tint = MaterialTheme.colorScheme.outline,
                            )
                        }
                    }
                }
                if (placesState == MarkerPlacesState.Failed) {
                    item {
                        TextButton(onClick = viewModel::retryPlaces) { Text("重新读取标记") }
                    }
                }
                if (placesState is MarkerPlacesState.Loaded && filtered.isEmpty()) {
                    item {
                        Text(
                            text = if (filtering) {
                                "没有匹配当前搜索条件的标记"
                            } else {
                                "还没有标记。回到主地图用「＋」添加。"
                            },
                            fontSize = 12.5.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 24.dp),
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.navigationBarsPadding())
        }
    }
}

private fun parseMarkerColor(hex: String?): Color =
    runCatching { Color(android.graphics.Color.parseColor(hex ?: "#64748B")) }.getOrDefault(Color(0xFF64748B))

/** R8（第七轮）：省份-城市标签（直辖市省=市时只显示一个；第十六轮：缺失显示「地区未知」不回退坐标）。
 *  遗留 #9（2026-11-18）：去重逻辑统一收敛到 ui/common/RegionLabel.kt 的 regionLabelOf。 */
private fun regionLabel(place: PlaceEntity): String =
    com.visualzyzy.chuxingdazi.ui.common.regionLabelOf(place.province, place.city) ?: "地区未知"

/** 分类矢量图标（与 S09 分类管理同源：ic_cat_<key> drawable，缺失时不渲染）。 */
@Composable
private fun MarkerCategoryIcon(iconKey: String?, size: androidx.compose.ui.unit.Dp) {
    if (iconKey.isNullOrBlank()) return
    val context = LocalContext.current
    val id = remember(iconKey) {
        context.resources.getIdentifier("ic_cat_$iconKey", "drawable", context.packageName)
    }
    if (id != 0) {
        Icon(
            painter = painterResource(id),
            contentDescription = null,
            modifier = Modifier.size(size),
        )
    }
}


private val markerSearchBarsSaver = listSaver<List<PlaceSearchBar>, Any>(
    save = { bars ->
        bars.flatMap { bar ->
            listOf(bar.mode.name, bar.query, ArrayList(bar.categoryIds), ArrayList(bar.regions))
        }
    },
    restore = { values ->
        values.chunked(4).mapNotNull { fields ->
            val mode = (fields.getOrNull(0) as? String)?.let { name ->
                PlaceSearchMode.entries.firstOrNull { it.name == name }
            } ?: return@mapNotNull null
            PlaceSearchBar(
                mode = mode,
                query = fields.getOrNull(1) as? String ?: "",
                categoryIds = (fields.getOrNull(2) as? List<*>)?.filterIsInstance<String>().orEmpty().toSet(),
                regions = (fields.getOrNull(3) as? List<*>)?.filterIsInstance<String>().orEmpty(),
            )
        }.ifEmpty { listOf(PlaceSearchBar()) }
    },
)
