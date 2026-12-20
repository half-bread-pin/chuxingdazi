package com.visualzyzy.chuxingdazi.a11y.compose

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.visualzyzy.chuxingdazi.data.prefs.FilterState
import com.visualzyzy.chuxingdazi.ui.filter.FilterPanel
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class FilterPanelSemanticsTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun expansionSelectionAndSizeHaveSeparateActions() {
        var toggleCount = 0
        compose.setContent {
            var filter by remember { mutableStateOf(FilterState(markerSizePercent = 99)) }
            MaterialTheme {
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    FilterPanel(
                        filter = filter,
                        containerHeightPx = constraints.maxHeight,
                        visiblePlaces = emptyList(),
                        categoryInfo = emptyMap(),
                        placesEmpty = false,
                        panelHeightPx = {},
                        onClose = {},
                        onPlaceClick = {},
                        onShowMarkersChange = { filter = filter.copy(showMarkers = it) },
                        onShowMarkersBlocked = {},
                        onStyleChange = { filter = filter.copy(markerStyle = it) },
                        onShowLabelsChange = {},
                        onClusterModeChange = {},
                        onUnvisitedOnlyChange = {
                            toggleCount++
                            filter = filter.copy(unvisitedOnly = it)
                        },
                        onMarkerSizeChange = { filter = filter.copy(markerSizePercent = it) },
                        onToggleCategoryHidden = {},
                        onClearHidden = {},
                        onHideAll = {},
                    )
                }
            }
        }
        compose.onNodeWithText("展开至全屏").performClick()
        compose.onNodeWithText("当前显示 · 0 个标记").performScrollTo()
        compose.onNodeWithText("圆点").performScrollTo().performClick().assertIsSelected()
        val unvisited = compose.onNodeWithText("只看未到访")
        unvisited.performScrollTo().assertIsOff().performClick().assertIsOn()
        compose.runOnIdle { assertEquals(1, toggleCount) }
        compose.onNodeWithContentDescription("增大标记").performScrollTo().performClick().assertIsNotEnabled()
        compose.onNodeWithText("100%").assertExists()
        compose.onNodeWithContentDescription("减小标记").performClick()
        compose.onNodeWithText("99%").assertExists()
        compose.onNodeWithText("收起").performClick()
        compose.onNodeWithText("当前显示 · 0 个标记").assertDoesNotExist()
    }
}
