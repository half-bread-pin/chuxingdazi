package com.visualzyzy.chuxingdazi.a11y.compose

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import com.visualzyzy.chuxingdazi.ui.common.PlaceSearchBar
import com.visualzyzy.chuxingdazi.ui.common.PlaceSearchBarsSection
import org.junit.Rule
import org.junit.Test

class PlaceSearchBarsSemanticsTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun editableFieldAndIndependentSearchBarButtonsInBothTrees() {
        setSearchBars()
        val search = hasContentDescription("按名称或地址搜索") and hasSetTextAction()
        val add = hasContentDescription("添加搜索栏")
        val button = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)

        for (unmerged in listOf(false, true)) {
            compose.onNode(search, useUnmergedTree = unmerged).assertIsEnabled()
            compose.onNode(add and button, useUnmergedTree = unmerged)
                .assertIsEnabled()
                .assertHasClickAction()
        }
        compose.onNode(search).performSemanticsAction(SemanticsActions.OnClick).assertIsFocused()
        compose.onNode(search).performTextReplacement("虚构星桥展馆")
        compose.onNode(search).assertTextEquals("虚构星桥展馆")
        compose.onNode(add and button).performSemanticsAction(SemanticsActions.OnClick)

        val remove = hasContentDescription("移除搜索栏 2")
        compose.onNode(remove and button).assertHasClickAction()
        compose.onNode(remove, useUnmergedTree = true).assertExists()
        compose.onNode(button and hasClickAction() and hasAnyDescendant(remove), useUnmergedTree = true)
            .assertIsEnabled()
        compose.onNode(remove and button).performSemanticsAction(SemanticsActions.OnClick)
        compose.onNode(remove).assertDoesNotExist()
        compose.onNode(search).assertTextEquals("虚构星桥展馆")
    }

    @Test
    fun regionFilterHasSeparateDialogAndCanClose() {
        setSearchBars()
        compose.onNodeWithContentDescription("添加搜索栏").performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithText("点此筛选地区").performSemanticsAction(SemanticsActions.OnClick)
        compose.onNode(isDialog()).assertExists()
        compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, "筛选地区"))
            .assertExists()
        compose.onNodeWithContentDescription("关闭").assertHasClickAction()
            .performSemanticsAction(SemanticsActions.OnClick)
        compose.onNode(isDialog()).assertDoesNotExist()
        compose.onNodeWithText("点此筛选地区").assertHasClickAction()
    }

    private fun setSearchBars() {
        compose.setContent {
            var bars by remember { mutableStateOf(listOf(PlaceSearchBar())) }
            MaterialTheme {
                PlaceSearchBarsSection(
                    bars = bars,
                    onBarsChange = { bars = it },
                    categories = emptyList(),
                    markedProvinces = emptyList(),
                )
            }
        }
    }
}
