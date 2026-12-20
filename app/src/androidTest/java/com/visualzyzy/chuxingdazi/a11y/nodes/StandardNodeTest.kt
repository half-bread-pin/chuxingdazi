package com.visualzyzy.chuxingdazi.a11y.nodes

import android.content.ActivityNotFoundException
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assume.assumeTrue
import org.json.JSONObject

abstract class StandardNodeTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val arguments get() = InstrumentationRegistry.getArguments()

    protected val sampleSet get() = arguments.getString("sampleSet")
    private val samples by lazy {
        val key = sampleSet ?: return@lazy null
        require(key.matches(Regex("T(?:0[1-9]|1[0-6])")))
        val context = instrumentation.targetContext
        check(context.packageName == BLACKBOX_PACKAGE) { "预置样本需要独立黑盒测试包" }
        val pm = context.packageManager
        val installed = pm.getApplicationInfo(APP_PACKAGE, 0)
        check(pm.getApplicationLabel(installed).toString() == "出行搭子·虚构数据") {
            "虚构样本只能用于隔离的内存库安装包"
        }
        val json = context.assets.open("samples.json").bufferedReader().use { it.readText() }
        JSONObject(json).getJSONObject(key)
    }

    protected val nodes by lazy { StandardNodes(instrumentation.uiAutomation, APP_PACKAGE) }

    protected fun requireFictionalFixtures() {
        val fixtureData = arguments.getString("fixtureData")
        if (instrumentation.targetContext.packageName == APP_PACKAGE && fixtureData == null) {
            assumeTrue("标准节点流程需要预置虚构样本", false)
        }
        check(fixtureData == "fictional") { "标准节点流程需要预置虚构样本" }
    }

    protected fun fixtureArg(key: String): String = (arguments.getString(key) ?: samples?.optString(key))?.takeIf { it.isNotBlank() }
        ?: throw AssertionError("缺少测试样本参数 $key")

    protected fun requireSampleSet(key: String) {
        check(sampleSet == key) { "本项测试需要指定 sampleSet=$key" }
        checkNotNull(samples)
    }

    protected fun launchApp() {
        if (sampleSet != null) checkNotNull(samples)
        val context = instrumentation.targetContext
        val launcher = context.packageManager.getLaunchIntentForPackage(APP_PACKAGE)
            ?: throw AssertionError("启动应用：未找到已安装的候选包入口")
        try {
            // 建立标准无障碍连接后，再从系统启动入口打开应用。
            instrumentation.uiAutomation
            context.startActivity(launcher)
        } catch (_: ActivityNotFoundException) {
            throw AssertionError("启动应用：未找到已安装的候选包入口")
        }
    }

    private companion object {
        const val APP_PACKAGE = "com.visualzyzy.chuxingdazi"
        const val BLACKBOX_PACKAGE = "com.visualzyzy.chuxingdazi.accessibilitytest"
    }
}
