package com.visualzyzy.chuxingdazi.ui.navi

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.visualzyzy.chuxingdazi.ui.theme.ChuxingdaziTheme

internal fun ComponentActivity.showGuideWaiting(title: String, onExit: () -> Unit) =
    showGuideStatus(title, onExit = onExit)

/** 引擎异常只说明影响和返回路径，不展示可能含有定位或鉴权信息的 SDK 原始消息。 */
internal fun ComponentActivity.showGuideFailure(title: String, onExit: () -> Unit) =
    showGuideStatus(title, "导航引擎未能启动。请返回路线重试，或选择其他导航方式。", onExit)

private fun ComponentActivity.showGuideStatus(title: String, message: String? = null, onExit: () -> Unit) {
    if (isFinishing || isDestroyed) return
    setContent {
        ChuxingdaziTheme {
            Surface {
                Column(
                    modifier = Modifier.fillMaxSize().systemBarsPadding().verticalScroll(rememberScrollState())
                        .padding(24.dp).semantics { paneTitle = title },
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
                    if (message != null) Text(message)
                    Button(onClick = onExit) { Text("返回路线") }
                }
            }
        }
    }
}
