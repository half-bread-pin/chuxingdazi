package com.visualzyzy.chuxingdazi.ui.privacy

import android.content.Intent
import android.net.Uri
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.TextButton
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.visualzyzy.chuxingdazi.ui.theme.Primary
import com.visualzyzy.chuxingdazi.ui.theme.PrimaryDark
import com.visualzyzy.chuxingdazi.ui.theme.TextSecondary

private data class TencentAgreement(val name: String, val url: String)

private val TENCENT_AGREEMENTS = listOf(
    TencentAgreement("腾讯位置服务开放API服务协议", "https://lbs.qq.com/userAgreements/agreements/terms"),
    TencentAgreement("腾讯地图导航sdk隐私协议", "https://privacy.qq.com/document/preview/ba5687d1f4054fed8e108645255320f7"),
)

internal const val TENCENT_PRIVACY_TEXT =
    "为提供定位、搜索、地图等能力，本应用使用了腾讯位置服务开放API和腾讯地图导航SDK，" +
        "服务由深圳市腾讯计算机系统有限公司提供，" +
        "将搜集并处理网络类型、设备型号、手机屏幕密度尺寸、操作系统及版本等信息，" +
        "采用SSL协议加密及HTTPS传输加密技术保障安全，采取加密、去标识化等安全措施脱敏处理。"

/** S01 隐私与启动（设计文档 §6 S01）。合规前置：同意之前不得初始化腾讯 SDK。 */
@Composable
fun PrivacyScreen(
    onAgreed: suspend () -> Unit,
    onDeclined: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    var deciding by remember { mutableStateOf(false) }
    var saveFailed by remember { mutableStateOf(false) }

    fun agree() {
        if (deciding) return
        deciding = true
        saveFailed = false
        scope.launch {
            try {
                onAgreed()
            } catch (_: java.io.IOException) {
                deciding = false
                saveFailed = true
            }
        }
    }

    fun decline() {
        if (deciding) return
        deciding = true
        onDeclined()
    }

    Surface(modifier = modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .systemBarsPadding()
                .padding(horizontal = 24.dp)
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(modifier = Modifier.height(56.dp))

            // Logo：82dp 圆角 24dp，青蓝渐变 + 定位针
            Box(
                modifier = Modifier
                    .size(82.dp)
                    .background(
                        brush = Brush.linearGradient(listOf(Primary, PrimaryDark)),
                        shape = RoundedCornerShape(24.dp),
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Text(text = "📍", fontSize = 38.sp, modifier = Modifier.clearAndSetSemantics {})
            }

            Spacer(modifier = Modifier.height(20.dp))
            Text(text = "我的出行搭子", modifier = Modifier.semantics { heading() }, fontSize = 29.sp, fontWeight = FontWeight.Bold)
            Spacer(modifier = Modifier.height(6.dp))
            Text(text = "私人地点簿 · 路线规划器", fontSize = 13.5.sp, color = TextSecondary)

            Spacer(modifier = Modifier.height(32.dp))

            Surface(
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 1.dp,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    PrivacyItem("位置信息", "仅在您使用定位、导航功能时读取当前位置，用于把您放到地图上和规划路线")
                    PrivacyItem("本机存储", "所有点位、清单、行程仅保存在本机，不上传云端，不注册账号")
                    PrivacyItem("第三方地图服务", TENCENT_PRIVACY_TEXT)
                    AgreementLinks(Modifier.padding(start = 16.dp))
                    PrivacyItem("通知与后台运行", "仅在导航期间保持前台运行以播报转向提示，其余时间不常驻")
                }
            }

            Spacer(modifier = Modifier.weight(1f))
            if (saveFailed) {
                Text(
                    "保存协议选择失败，请重试或退出",
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .background(Primary, RoundedCornerShape(14.dp))
                    .clickable(enabled = !deciding, role = Role.Button, onClick = ::agree),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "同意并继续",
                    color = Color.White,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }

            Spacer(modifier = Modifier.height(6.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clickable(enabled = !deciding, role = Role.Button, onClick = ::decline),
                contentAlignment = Alignment.Center,
            ) {
                Text(text = "不同意，退出", fontSize = 14.sp, color = TextSecondary)
            }

            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = "点击「同意并继续」即表示您已阅读并同意以上两份协议。",
                fontSize = 11.sp,
                color = TextSecondary,
            )
            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

@Composable
internal fun AgreementLinks(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var failed by remember { mutableStateOf(false) }
    Column(modifier) {
        TENCENT_AGREEMENTS.forEach { agreement ->
            TextButton(
                modifier = Modifier.heightIn(min = 48.dp),
                onClick = {
                    failed = runCatching {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(agreement.url)))
                    }.isFailure
                },
            ) {
                Text("《${agreement.name}》", textDecoration = TextDecoration.Underline)
            }
        }
        if (failed) {
            Text(
                "没有可用的浏览器，请安装浏览器后重试",
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
    }
}

@Composable
private fun PrivacyItem(title: String, body: String) {
    Row {
        Box(
            modifier = Modifier
                .padding(top = 5.dp)
                .size(6.dp)
                .background(Primary, CircleShape),
        )
        Spacer(modifier = Modifier.size(10.dp))
        Column {
            Text(text = title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            Text(text = body, fontSize = 12.sp, color = TextSecondary, lineHeight = 17.sp)
        }
    }
}
