package com.visualzyzy.chuxingdazi.ui.category

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.TextButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.visualzyzy.chuxingdazi.data.db.entity.CategoryEntity
import com.visualzyzy.chuxingdazi.data.model.ColorMath
import com.visualzyzy.chuxingdazi.data.repo.CategoryRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import com.visualzyzy.chuxingdazi.data.repo.VersionConflictException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

internal data class ColorPickerState(
    val loading: Boolean = true,
    val category: CategoryEntity? = null,
    val saving: Boolean = false,
    val error: String? = null,
    val outdated: Boolean = false,
)

@HiltViewModel
class ColorPickerViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val categoryRepository: CategoryRepository,
) : ViewModel() {

    val categoryId: String = savedStateHandle.get<String>("categoryId").orEmpty()
    val isDraft: Boolean = savedStateHandle.get<String>("draft") == "1"
    val draftInitialHex: String = savedStateHandle.get<String>("initial").orEmpty()
    private val expectedVersion = savedStateHandle.get<Long>("version") ?: 0L

    val allCategories: StateFlow<List<CategoryEntity>> =
        categoryRepository.observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _state = MutableStateFlow(ColorPickerState(loading = !isDraft))
    internal val state = _state.asStateFlow()
    private var loadStarted = false

    init {
        if (!isDraft) loadCategory()
    }

    fun loadCategory() {
        if (isDraft || loadStarted || _state.value.saving || _state.value.outdated) return
        loadStarted = true
        _state.value = ColorPickerState()
        viewModelScope.launch {
            _state.value = try {
                val category = categoryRepository.getById(categoryId)
                when {
                    category == null -> ColorPickerState(loading = false, error = "分类已不存在", outdated = true)
                    expectedVersion > 0 && category.updatedAt != expectedVersion -> ColorPickerState(
                        loading = false,
                        error = "分类已被其他操作修改，请返回分类管理并重新打开",
                        outdated = true,
                    )
                    else -> ColorPickerState(loading = false, category = category)
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                ColorPickerState(loading = false, error = "分类颜色读取失败，请重试")
            } finally {
                loadStarted = false
            }
        }
    }

    fun saveColor(colorHex: String, onSaved: (String) -> Unit) {
        val current = _state.value
        if (current.loading || current.saving || current.outdated) return
        if (isDraft) {
            _state.value = current.copy(saving = true)
            onSaved(colorHex)
            return
        }
        val baseline = current.category ?: return
        _state.value = current.copy(saving = true, error = null)
        viewModelScope.launch {
            try {
                categoryRepository.updateCategoryVersioned(
                    categoryId = baseline.id,
                    expectedUpdatedAt = baseline.updatedAt,
                    name = null,
                    iconKey = null,
                    color = colorHex,
                    schema = null,
                )
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: VersionConflictException) {
                _state.value = current.copy(error = "分类刚被其他操作修改，颜色未保存。请返回并重新打开", outdated = true)
                return@launch
            } catch (_: IllegalArgumentException) {
                _state.value = current.copy(error = "分类可能已删除，颜色未保存。请返回并核对", outdated = true)
                return@launch
            } catch (_: Exception) {
                _state.value = current.copy(error = "颜色保存失败，请重试")
                return@launch
            }
            onSaved(colorHex)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ColorPickerScreen(
    onClose: () -> Unit,
    onDraftColor: (String) -> Unit = {},
) {
    val viewModel: ColorPickerViewModel = hiltViewModel()
    val allCategories by viewModel.allCategories.collectAsStateWithLifecycle()
    val state by viewModel.state.collectAsStateWithLifecycle()
    val self = state.category
    val ready = viewModel.isDraft || self != null
    val editable = ready && !state.saving && !state.outdated

    var hue by rememberSaveable { mutableStateOf(0f) }
    var sat by rememberSaveable { mutableStateOf(0.75f) }
    var value by rememberSaveable { mutableStateOf(0.8f) }
    var argb by rememberSaveable { mutableStateOf(0xFFCC3333.toInt()) }
    var initialized by rememberSaveable { mutableStateOf(false) }
    var pendingRed by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingGreen by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingBlue by rememberSaveable { mutableStateOf<String?>(null) }

    fun setRgb(newArgb: Int) {
        val hsv = FloatArray(3)
        android.graphics.Color.colorToHSV(newArgb, hsv)
        hue = hsv[0]
        sat = hsv[1]
        value = hsv[2]
        argb = newArgb
    }

    val initialHex = if (viewModel.isDraft) viewModel.draftInitialHex else self?.color
    LaunchedEffect(ready, initialHex) {
        if (ready && !initialized) {
            ColorMath.parseOrNull(initialHex.orEmpty())?.let(::setRgb)
            initialized = true
        }
    }

    fun applyHsv() {
        pendingRed = null
        pendingGreen = null
        pendingBlue = null
        argb = android.graphics.Color.HSVToColor(floatArrayOf(hue, sat, value))
    }

    val currentColor = Color(argb)
    val currentHex = ColorMath.hexOf(argb)
    val conflict = if (ready) allCategories.firstOrNull { other ->
        other.id != viewModel.categoryId &&
            ColorMath.parseOrNull(other.color)?.let { ColorMath.deltaE00(argb, it) < 4.5 } == true
    } else null
    val contrast = ColorMath.whiteContrastRatio(argb)
    val validRgb = pendingRed == null && pendingGreen == null && pendingBlue == null

    androidx.activity.compose.BackHandler(state.saving) {}
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onClose, enabled = !state.saving) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
            }
            Text(
                text = "选择颜色",
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                modifier = Modifier.weight(1f).semantics { heading() },
            )
            TextButton(
                enabled = editable && initialized && validRgb,
                onClick = { viewModel.saveColor(currentHex, onDraftColor) },
            ) {
                Text(when {
                    state.saving -> "保存中…"
                    viewModel.isDraft -> "应用到草稿"
                    else -> "保存颜色"
                })
            }
        }
        Column(
            modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
        ) {
            Text(
                text = if (viewModel.isDraft) "颜色先应用到分类草稿，创建或保存分类后生效。"
                    else "保存颜色后立即生效，关闭分类编辑也会保留新颜色。",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val error = state.error
            if (state.loading || error != null) {
                Text(
                    text = error ?: "正在读取分类颜色…",
                    modifier = Modifier.padding(vertical = 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
                    color = if (error == null) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                )
                if (!state.loading && !state.outdated && !ready) {
                    TextButton(onClick = viewModel::loadCategory) { Text("重新读取") }
                }
            }
            if (!ready || !initialized) return@Column
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier.size(66.dp).clip(RoundedCornerShape(16.dp)).background(currentColor),
                    contentAlignment = Alignment.Center,
                ) {
                    CategoryIconTinted(self?.iconKey ?: "other_point", Color.White, 32.dp)
                }
                Spacer(Modifier.width(14.dp))
                Text("当前色值 $currentHex", fontSize = 17.sp, fontWeight = FontWeight(650))
            }
            Spacer(Modifier.height(16.dp))
            SvPanel(
                hue = hue,
                sat = sat,
                value = value,
                enabled = editable,
                onSatValChange = { saturation, brightness ->
                    sat = saturation
                    value = brightness
                    applyHsv()
                },
                modifier = Modifier.fillMaxWidth().height(172.dp).clip(RoundedCornerShape(13.dp)),
            )
            Spacer(Modifier.height(12.dp))
            HueBar(
                hue = hue,
                enabled = editable,
                onHueChange = {
                    hue = it
                    applyHsv()
                },
                modifier = Modifier.fillMaxWidth().height(18.dp).clip(RoundedCornerShape(9.dp)),
            )
            Spacer(Modifier.height(14.dp))

            val r = android.graphics.Color.red(argb)
            val g = android.graphics.Color.green(argb)
            val b = android.graphics.Color.blue(argb)
            Text("RGB 分量（0–255）")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                RgbBox("R 红", r, pendingRed, editable, Modifier.weight(1f)) { input, component ->
                    pendingRed = input
                    if (component != null) setRgb(android.graphics.Color.rgb(component, g, b))
                }
                RgbBox("G 绿", g, pendingGreen, editable, Modifier.weight(1f)) { input, component ->
                    pendingGreen = input
                    if (component != null) setRgb(android.graphics.Color.rgb(r, component, b))
                }
                RgbBox("B 蓝", b, pendingBlue, editable, Modifier.weight(1f)) { input, component ->
                    pendingBlue = input
                    if (component != null) setRgb(android.graphics.Color.rgb(r, g, component))
                }
            }

            if (!validRgb) {
                Text("请输入 0–255 的 RGB 分量", color = MaterialTheme.colorScheme.error)
            }
            if (contrast < 2.0) {
                Text(
                    "这个颜色在户外强光下可能看不清",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.tertiary,
                    modifier = Modifier.padding(top = 10.dp),
                )
            }
            if (conflict != null) {
                Surface(
                    shape = RoundedCornerShape(11.dp),
                    color = MaterialTheme.colorScheme.tertiaryContainer,
                    modifier = Modifier.fillMaxWidth().padding(top = 10.dp).semantics { liveRegion = LiveRegionMode.Polite },
                ) {
                    Text(
                        "与「${conflict.name}」的背景色 ${conflict.color} 接近，仍可保存",
                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                        modifier = Modifier.padding(12.dp),
                    )
                }
            }

            Spacer(Modifier.height(12.dp))
            Text("已被使用的颜色", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(6.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                allCategories.filter { it.id != viewModel.categoryId }.forEach { other ->
                    Box(
                        modifier = Modifier.size(24.dp).background(parseCategoryColorSafe(other.color), CircleShape)
                            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape)
                            .semantics { contentDescription = "${other.name} ${other.color}" },
                    )
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun RgbBox(
    label: String,
    component: Int,
    pendingText: String?,
    enabled: Boolean,
    modifier: Modifier,
    onInput: (String?, Int?) -> Unit,
) {
    OutlinedTextField(
        value = pendingText ?: component.toString(),
        onValueChange = { input ->
            val valid = input.toIntOrNull()?.takeIf { it in 0..255 }
            onInput(if (valid == null) input else null, valid)
        },
        enabled = enabled,
        isError = pendingText != null,
        label = { Text(label) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        shape = RoundedCornerShape(11.dp),
        modifier = modifier,
    )
}

/** 二维 SV 面板：横轴饱和度 0→1，纵轴明度 1→0。 */
@Composable
private fun SvPanel(
    hue: Float,
    sat: Float,
    value: Float,
    enabled: Boolean,
    onSatValChange: (Float, Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    var panelWidth by remember { mutableStateOf(1f) }
    var panelHeight by remember { mutableStateOf(1f) }

    fun colorAt(s: Float, v: Float): Color =
        Color(android.graphics.Color.HSVToColor(floatArrayOf(hue, s, v)))

        Box(
            modifier = modifier
                .onGloballyPositioned {
                    panelWidth = it.size.width.toFloat().coerceAtLeast(1f)
                    panelHeight = it.size.height.toFloat().coerceAtLeast(1f)
                }
                .background(
                    Brush.horizontalGradient(
                        List(13) { i -> colorAt(i / 12f, 1f) },
                    ),
                ),
    ) {
        // 明度渐变（黑 0→顶 1）覆盖
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        listOf(Color.Transparent, Color.White, Color.Black),
                        startY = 0f,
                        endY = panelHeight,
                    ),
                ),
        )
        // 当前点
        Box(
            modifier = Modifier
                .size(18.dp)
                .offset(x = with(LocalDensity.current) { (sat * panelWidth).toDp() - 9.dp })
                .offset(y = with(LocalDensity.current) { ((1 - value) * panelHeight).toDp() - 9.dp })
                .border(2.5.dp, Color.White, CircleShape)
                .border(0.5.dp, Color(0x88000000), CircleShape),
        )
        Box(
            modifier = Modifier
                .fillMaxSize()
                // 点击和拖动分别监听，以保留两种操作方式。
                .pointerInput(hue, enabled) {
                    if (!enabled) return@pointerInput
                    detectTapGestures { pos ->
                        val s = (pos.x / size.width).coerceIn(0f, 1f)
                        val v = 1f - (pos.y / size.height).coerceIn(0f, 1f)
                        onSatValChange(s, v)
                    }
                }
                .pointerInput(hue, enabled) {
                    if (!enabled) return@pointerInput
                    detectDragGestures(
                        onDragStart = { pos ->
                            val s = (pos.x / size.width).coerceIn(0f, 1f)
                            val v = 1f - (pos.y / size.height).coerceIn(0f, 1f)
                            onSatValChange(s, v)
                        },
                        onDrag = { change, _ ->
                            change.consume()
                            val s = (change.position.x / size.width).coerceIn(0f, 1f)
                            val v = 1f - (change.position.y / size.height).coerceIn(0f, 1f)
                            onSatValChange(s, v)
                        },
                    )
                },
        )
    }
}

/** 色相条：0–360° 七段渐变 + 当前色相游标。 */
@Composable
private fun HueBar(
    hue: Float,
    enabled: Boolean,
    onHueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    var barWidth by remember { mutableStateOf(1f) }
    Box(
        modifier = modifier
            .onGloballyPositioned { barWidth = it.size.width.toFloat().coerceAtLeast(1f) }
            .background(
                Brush.horizontalGradient(
                    List(13) { i ->
                        Color(android.graphics.Color.HSVToColor(floatArrayOf(i / 12f * 360f, 1f, 1f)))
                    },
                ),
            )
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                detectTapGestures { pos ->
                    onHueChange((pos.x / size.width * 360f).coerceIn(0f, 360f))
                }
            }
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                detectDragGestures(
                    onDragStart = { pos -> onHueChange((pos.x / size.width * 360f).coerceIn(0f, 360f)) },
                    onDrag = { change, _ ->
                        change.consume()
                        onHueChange((change.position.x / size.width * 360f).coerceIn(0f, 360f))
                    },
                )
            },
    ) {
        Box(
            modifier = Modifier
                .size(width = 8.dp, height = 26.dp)
                .offset(x = with(LocalDensity.current) { (hue / 360f * barWidth).toDp() - 4.dp })
                .offset(y = with(LocalDensity.current) { ((-4).dp) })
                .clip(RoundedCornerShape(2.dp))
                .border(2.dp, Color.White, RoundedCornerShape(2.dp)),
        )
    }
}

@Composable
private fun CategoryIconTinted(iconKey: String, tint: Color, size: androidx.compose.ui.unit.Dp) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val id = remember(iconKey) {
        context.resources.getIdentifier("ic_cat_$iconKey", "drawable", context.packageName)
    }
    if (id != 0) {
        androidx.compose.foundation.Image(
            painter = androidx.compose.ui.res.painterResource(id),
            contentDescription = null,
            colorFilter = androidx.compose.ui.graphics.ColorFilter.tint(tint),
            modifier = Modifier.size(size),
        )
    }
}

private fun parseCategoryColorSafe(hex: String?): Color =
    runCatching { Color(android.graphics.Color.parseColor(hex ?: "#64748B")) }.getOrDefault(Color(0xFF64748B))
