package com.visualzyzy.chuxingdazi.a11y.compose

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.visualzyzy.chuxingdazi.a11y.nodes.NodeSelector
import com.visualzyzy.chuxingdazi.a11y.nodes.StandardNodes
import com.visualzyzy.chuxingdazi.ui.privacy.PrivacyScreen
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class PrivacySemanticsTest {
    @get:Rule val compose = createComposeRule()

    @Test fun declineDoesNotAgree() = verifyDecision("不同意，退出", expectedAgreements = 0, expectedDeclines = 1)

    @Test fun agreeDoesNotExit() = verifyDecision("同意并继续", expectedAgreements = 1, expectedDeclines = 0)

    @Test fun failedWriteLeavesBothChoicesAvailable() {
        var attempts = 0
        var exits = 0
        compose.setContent {
            MaterialTheme {
                PrivacyScreen(
                    onAgreed = { attempts++; throw java.io.IOException() },
                    onDeclined = { exits++ },
                )
            }
        }
        val agree = hasText("同意并继续") and hasClickAction()
        val decline = hasText("不同意，退出") and hasClickAction()
        compose.onNode(agree).performClick()
        compose.onNode(hasText("保存协议选择失败，请重试或退出")).assertExists()
        compose.onNode(agree).assertIsEnabled()
        compose.onNode(decline).assertIsEnabled().performClick()
        compose.runOnIdle {
            assertEquals(1, attempts)
            assertEquals(1, exits)
        }
    }

    private fun verifyDecision(choice: String, expectedAgreements: Int, expectedDeclines: Int) {
        var agreed = 0
        var declined = 0
        compose.setContent {
            MaterialTheme {
                PrivacyScreen(onAgreed = { agreed++ }, onDeclined = { declined++ })
            }
        }

        val button = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button) and hasClickAction()
        listOf("《腾讯位置服务开放API服务协议》", "《腾讯地图导航sdk隐私协议》", "同意并继续", "不同意，退出")
            .forEach { name ->
                compose.onNode(hasText(name) and button).assertIsEnabled().assertHasClickAction()
                compose.onNode(hasText(name) and hasAnyAncestor(button), useUnmergedTree = true).assertExists()
            }

        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val nodes = StandardNodes(instrumentation.uiAutomation, instrumentation.targetContext.packageName)
        val action = NodeSelector(label = choice)
        nodes.scrollTo("找到隐私决定按钮", action)
        nodes.click("执行隐私决定", action)
        compose.onNode(hasText("同意并继续") and button).assertIsNotEnabled()
        compose.onNode(hasText("不同意，退出") and button).assertIsNotEnabled()
        compose.runOnIdle {
            assertEquals(expectedAgreements, agreed)
            assertEquals(expectedDeclines, declined)
        }
    }
}
