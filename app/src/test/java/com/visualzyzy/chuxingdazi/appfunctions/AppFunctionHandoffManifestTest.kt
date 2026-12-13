package com.visualzyzy.chuxingdazi.appfunctions

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.w3c.dom.Element

/**
 * 导航交接的 manifest 契约：跳板必须不可导出，导航页也不能为了省事被改成导出。
 * 直接解析源 manifest，避免依赖合并产物路径。
 */
class AppFunctionHandoffManifestTest {

    private fun manifest(): Element {
        val candidates = listOf(
            File("src/main/AndroidManifest.xml"),
            File("app/src/main/AndroidManifest.xml"),
        )
        val file = candidates.firstOrNull { it.isFile }
            ?: error("找不到 AndroidManifest.xml，工作目录=${File(".").absolutePath}")
        return DocumentBuilderFactory.newInstance()
            .newDocumentBuilder()
            .parse(file)
            .documentElement
    }

    private fun activity(element: Element, name: String): Element? {
        val nodes = element.getElementsByTagName("activity")
        for (i in 0 until nodes.length) {
            val node = nodes.item(i) as? Element ?: continue
            if (node.getAttribute("android:name") == name) return node
        }
        return null
    }

    @Test
    fun `交接跳板不可导出且用 singleTop 防重复实例`() {
        val element = activity(manifest(), ".ui.navi.AppFunctionHandoffActivity")
        assertNotNull("manifest 必须声明 AppFunctionHandoffActivity", element)
        assertEquals("false", element!!.getAttribute("android:exported"))
        assertEquals("singleTop", element.getAttribute("android:launchMode"))
    }

    @Test
    fun `导航页保持不可导出`() {
        val root = manifest()
        listOf(".ui.navi.NavGuideActivity", ".ui.navi.BusGuideActivity").forEach { name ->
            val element = activity(root, name)
            assertNotNull("manifest 必须声明 $name", element)
            assertEquals("$name 不得导出", "false", element!!.getAttribute("android:exported"))
        }
    }
}
