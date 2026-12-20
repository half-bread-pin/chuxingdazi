package com.visualzyzy.chuxingdazi.a11y.nodes

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assume.assumeTrue
import org.junit.Test

/** 首启入口可识别并可操作，选择权保留给本人。 */
class FirstRunControlsNodeTest : StandardNodeTest() {
    @Test fun bothAgreementsAndBothChoicesAreSeparateActions() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("firstRun") == "unanswered")
        launchApp()
        for (label in listOf(
            "《腾讯位置服务开放API服务协议》",
            "《腾讯地图导航sdk隐私协议》",
            "同意并继续",
            "不同意，退出",
        )) {
            val target = NodeSelector(label = label)
            nodes.scrollTo("找到首启入口「$label」", target)
            nodes.awaitRow("确认「$label」具备标准点击动作", target)
        }
    }
}
