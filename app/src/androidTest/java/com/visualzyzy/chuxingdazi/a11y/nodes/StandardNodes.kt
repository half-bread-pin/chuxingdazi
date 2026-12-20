package com.visualzyzy.chuxingdazi.a11y.nodes

import android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK
import android.app.UiAutomation
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE
import android.view.accessibility.AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS
import android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK
import android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
import android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
import android.view.accessibility.AccessibilityNodeInfo.ACTION_SET_TEXT
import java.util.concurrent.TimeoutException

data class NodeSelector(
    val label: String? = null,
    val text: String? = null,
    val className: String? = null,
    val editable: Boolean? = null,
    val scrollable: Boolean? = null,
    val enabled: Boolean? = null,
    val checkable: Boolean? = null,
    val checked: Boolean? = null,
    val selected: Boolean? = null,
    val paneTitle: String? = null,
    val labelPattern: Regex? = null,
) {
    internal fun matches(info: AccessibilityNodeInfo): Boolean {
        val nameMatches = label == null || label == info.contentDescription?.toString() ||
            label == info.text?.toString() ||
            (Build.VERSION.SDK_INT >= 26 && label == info.hintText?.toString())
        return info.isVisibleToUser && !info.isPassword && nameMatches &&
            (labelPattern == null || listOfNotNull(info.text, info.contentDescription).any(labelPattern::containsMatchIn)) &&
            (text == null || text == info.text?.toString()) &&
            (className == null || className == info.className?.toString()) &&
            (editable == null || editable == info.isEditable) &&
            (scrollable == null || scrollable == info.isScrollable) &&
            (enabled == null || enabled == info.isEnabled) &&
            (checkable == null || checkable == info.isCheckable) &&
            (checked == null || (info.isCheckable && checked == info.isChecked)) &&
            (selected == null || selected == info.isSelected) &&
            (paneTitle == null || (Build.VERSION.SDK_INT >= 28 && paneTitle == info.paneTitle?.toString()))
    }
}

class StandardNodes internal constructor(
    private val automation: UiAutomation,
    private val packageName: String,
    private val settleContent: () -> Unit = {},
) {
    fun awaitVisible(
        step: String,
        selector: NodeSelector,
        within: NodeSelector? = null,
        timeoutMs: Long = NODE_TIMEOUT_MS,
    ) {
        await(step, within, timeoutMs) { tree -> unique(step, tree.filter { selector.matches(it.info) }) != null }
    }

    fun awaitAbsent(step: String, selector: NodeSelector, within: NodeSelector? = null) {
        await(step, within) { tree -> tree.none { selector.matches(it.info) } }
    }

    fun visibleNow(step: String, selector: NodeSelector): Boolean =
        withActiveTree(step, null) { tree -> unique(step, tree.filter { selector.matches(it.info) }) != null }

    fun awaitOrder(step: String, vararg selectors: NodeSelector, within: NodeSelector? = null) {
        require(selectors.size >= 2)
        await(step, within) { tree ->
            val positions = selectors.map { selector ->
                val node = unique(step, tree.filter { selector.matches(it.info) }) ?: return@await false
                tree.indexOf(node)
            }
            positions.zipWithNext().all { (a, b) -> a < b }
        }
    }

    fun scrollTo(
        step: String,
        selector: NodeSelector,
        container: NodeSelector = NodeSelector(scrollable = true),
        backward: Boolean = false,
        maxScrolls: Int = 12,
    ) {
        val action = if (backward) ACTION_SCROLL_BACKWARD else ACTION_SCROLL_FORWARD
        awaitInPages(step, container, action, maxScrolls) { tree ->
            unique(step, tree.filter { selector.matches(it.info) })?.let { true }
        }
    }

    fun click(step: String, selector: NodeSelector, within: NodeSelector? = null) {
        clickRow(step, selector, within = within)
    }

    /** 只返回同一可点击行内唯一匹配的可见文本，供联网结果跨页核对。 */
    fun readRowText(step: String, anchor: NodeSelector, field: NodeSelector, timeoutMs: Long = NODE_TIMEOUT_MS): String {
        var value: String? = null
        await(step, null, timeoutMs) { tree ->
            val target = row(step, tree, arrayOf(anchor, field)) ?: return@await false
            val match = unique(step, tree.filter { node ->
                field.matches(node.info) && node.lineage().any { it === target }
            })
            value = match?.info?.text?.toString()?.takeIf { it.isNotBlank() }
            value != null
        }
        return checkNotNull(value)
    }

    /** 已选单选项可能不再接受点击，按选项归属核对其可见内容。 */
    fun readOptionText(step: String, anchor: NodeSelector, field: NodeSelector, checked: Boolean): String {
        val group = NodeSelector(checkable = true, checked = checked)
        var value: String? = null
        await(step, null) { tree ->
            val candidates = tree.filter { anchor.matches(it.info) }.mapNotNull { node ->
                node.lineage().firstOrNull { it.info.isCheckable }
            }.distinct()
            val target = unique(step, candidates)?.takeIf { group.matches(it.info) } ?: return@await false
            val text = unique(step, tree.filter { node ->
                field.matches(node.info) && node.lineage().firstOrNull { it.info.isCheckable } === target
            })
            value = text?.info?.text?.toString()?.takeIf { it.isNotBlank() }
            value != null
        }
        return checkNotNull(value)
    }

    fun awaitGroup(
        step: String,
        group: NodeSelector,
        vararg fields: NodeSelector,
        timeoutMs: Long = NODE_TIMEOUT_MS,
    ) {
        require(fields.isNotEmpty())
        await(step, null, timeoutMs) { tree ->
            val matches = tree.filter { candidate ->
                group.matches(candidate.info) && fields.all { field ->
                    tree.any { node -> field.matches(node.info) && node.lineage().any { it === candidate } }
                }
            }
            unique(step, matches) != null
        }
    }

    fun awaitRow(
        step: String,
        vararg fields: NodeSelector,
        within: NodeSelector? = null,
        clickActionLabel: String? = null,
    ) {
        require(fields.isNotEmpty())
        await(step, within) { nodes ->
            val info = row(step, nodes, fields)?.info ?: return@await false
            info.isEnabled && info.actionList.any { action ->
                action.id == ACTION_CLICK && (clickActionLabel == null || action.label?.toString() == clickActionLabel)
            }
        }
    }

    fun checked(
        step: String,
        label: String,
        scrollIn: NodeSelector? = null,
        maxScrolls: Int = 4,
        expected: Boolean? = null,
    ): Boolean {
        val state = NodeSelector(checkable = true)
        val visibleLabel = NodeSelector(label = label)
        var result: Boolean? = null
        awaitInPages(step, scrollIn, ACTION_SCROLL_FORWARD, maxScrolls) { tree ->
            val group = tree.filter { visibleLabel.matches(it.info) }.mapNotNull { node ->
                node.lineage().firstOrNull { state.matches(it.info) }
            }.distinct()
            val target = unique(step, group) ?: return@awaitInPages null
            result = target.info.isChecked
            expected == null || result == expected
        }
        return checkNotNull(result)
    }

    fun clickRow(step: String, vararg fields: NodeSelector, within: NodeSelector? = null) {
        require(fields.isNotEmpty())
        await(step, within) { nodes -> perform(step, row(step, nodes, fields), ACTION_CLICK) }
    }

    fun focusRowForAccessibility(step: String, vararg fields: NodeSelector) {
        require(fields.isNotEmpty())
        await(step, null) { tree ->
            val target = row(step, tree, fields) ?: return@await false
            target.info.isAccessibilityFocused || perform(step, target, ACTION_ACCESSIBILITY_FOCUS)
        }
    }

    fun awaitAccessibilityFocusedRow(step: String, vararg fields: NodeSelector) {
        require(fields.isNotEmpty())
        await(step, null) { tree -> row(step, tree, fields)?.info?.isAccessibilityFocused == true }
    }

    fun setText(step: String, selector: NodeSelector, value: String, within: NodeSelector? = null) {
        val args = Bundle().apply { putCharSequence(ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value) }
        await(step, within) { tree ->
            val field = unique(step, tree.filter { it.info.isEditable && selector.matches(it.info) })
            perform(step, field, ACTION_SET_TEXT, args)
        }
    }

    private fun inputForLabel(step: String, tree: List<TreeNode>, label: String): TreeNode? {
        val named = NodeSelector(label = label)
        val editable = NodeSelector(editable = true)
        return unique(step, tree.filter { named.matches(it.info) }.mapNotNull { node ->
            node.lineage().firstOrNull { editable.matches(it.info) }
        }.distinct())
    }

    fun setTextForLabel(step: String, label: String, value: String) {
        val args = Bundle().apply { putCharSequence(ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value) }
        await(step, null) { tree -> perform(step, inputForLabel(step, tree, label), ACTION_SET_TEXT, args) }
    }

    fun awaitTextForLabel(step: String, label: String, value: String) {
        await(step, null) { tree -> inputForLabel(step, tree, label)?.info?.text?.toString() == value }
    }

    fun scrollForward(step: String, container: NodeSelector, within: NodeSelector? = null) =
        scroll(step, container, within, ACTION_SCROLL_FORWARD)

    fun scrollBackward(step: String, container: NodeSelector, within: NodeSelector? = null) =
        scroll(step, container, within, ACTION_SCROLL_BACKWARD)

    fun back(step: String) {
        await(step, within = null) {
            if (!automation.performGlobalAction(GLOBAL_ACTION_BACK)) {
                throw AssertionError("$step：系统拒绝返回动作")
            }
            true
        }
    }

    private fun scroll(step: String, container: NodeSelector, within: NodeSelector?, action: Int) {
        await(step, within) { tree ->
            val target = unique(step, tree.filter { it.info.isScrollable && container.matches(it.info) })
            perform(step, target, action)
        }
    }

    private fun awaitInPages(
        step: String,
        container: NodeSelector?,
        action: Int,
        maxScrolls: Int,
        match: (List<TreeNode>) -> Boolean?,
    ) {
        require(maxScrolls >= 0)
        var previousPage: List<VisibleNode>? = null
        var lastScrollAt = 0L
        repeat(maxScrolls + 1) { attempt ->
            var found = false
            await(step, null) { tree ->
                val matches = match(tree)
                if (matches != null) {
                    found = matches
                    return@await matches
                }
                if (container == null || attempt == maxScrolls ||
                    SystemClock.uptimeMillis() - lastScrollAt < EVENT_WAIT_MS
                ) return@await false
                val target = unique(step, tree.filter { it.info.isScrollable && container.matches(it.info) })
                    ?: return@await false
                val page = tree.asSequence()
                    .filter { it.info.isVisibleToUser && it.lineage().any { ancestor -> ancestor === target } }
                    .map { VisibleNode(it.info.className?.toString(), it.info.text?.toString(), it.info.contentDescription?.toString()) }
                    .toList()
                if (page == previousPage || !perform(step, target, action)) return@await false
                previousPage = page
                lastScrollAt = SystemClock.uptimeMillis()
                true
            }
            if (found) return
        }
    }

    private fun row(step: String, tree: List<TreeNode>, fields: Array<out NodeSelector>): TreeNode? {
        val scope = tree.toSet()
        val candidates = fields.map { selector ->
            tree.mapNotNull { node ->
                if (selector.matches(node.info)) {
                    node.lineage().takeWhile { it in scope }.firstOrNull {
                        it.info.isVisibleToUser && (it.info.isClickable || it.info.supports(ACTION_CLICK))
                    }
                } else {
                    null
                }
            }.toSet()
        }.reduce { common, matches -> common intersect matches }
        return unique(step, candidates.toList())
    }

    private fun perform(step: String, node: TreeNode?, action: Int, args: Bundle? = null): Boolean {
        if (node == null || !node.info.isEnabled || !node.info.supports(action)) return false
        if (!node.info.performAction(action, args)) {
            throw AssertionError("$step：标准动作未被接受")
        }
        return true
    }

    private fun unique(step: String, nodes: List<TreeNode>): TreeNode? = when (nodes.size) {
        0 -> null
        1 -> nodes.single()
        else -> throw AssertionError("$step：可见目标不唯一")
    }

    @Suppress("DEPRECATION")
    private fun await(
        step: String,
        within: NodeSelector?,
        timeoutMs: Long = NODE_TIMEOUT_MS,
        condition: (List<TreeNode>) -> Boolean,
    ) {
        require(timeoutMs > 0)
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        do {
            if (withActiveTree(step, within, condition)) return
            val remaining = deadline - SystemClock.uptimeMillis()
            if (remaining <= 0) break
            try {
                val event = automation.executeAndWaitForEvent({}, { event ->
                    event.packageName?.toString() == packageName ||
                        event.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED
                }, minOf(remaining, EVENT_WAIT_MS))
                if (Build.VERSION.SDK_INT < 33) event.recycle()
            } catch (_: TimeoutException) { }
        } while (true)
        throw AssertionError("$step：超时，活动窗口中未满足步骤条件")
    }

    @Suppress("DEPRECATION")
    private fun withActiveTree(
        step: String,
        within: NodeSelector?,
        condition: (List<TreeNode>) -> Boolean,
    ): Boolean {
        settleContent()
        val refreshNodes = Build.VERSION.SDK_INT < 34 || !automation.clearCache()
        val root = automation.rootInActiveWindow ?: return false
        val acquired = mutableListOf<AccessibilityNodeInfo>()
        val tree = mutableListOf<TreeNode>()
        fun visit(info: AccessibilityNodeInfo, parent: TreeNode?): Boolean {
            acquired += info
            if (info.packageName?.toString() != packageName) return true
            if (refreshNodes && !info.refresh()) return false
            val node = TreeNode(info, parent)
            tree += node
            repeat(info.childCount) { index ->
                val child = info.getChild(index) ?: return@repeat
                if (!visit(child, node)) return false
            }
            return true
        }

        return try {
            if (!visit(root, null) || tree.isEmpty()) return false
            if (within == null) return condition(tree)
            val scope = unique(step, tree.filter { within.matches(it.info) }) ?: return false
            condition(tree.filter { node -> node.lineage().any { it === scope } })
        } finally {
            if (Build.VERSION.SDK_INT < 33) acquired.forEach { it.recycle() }
        }
    }

    private class TreeNode(val info: AccessibilityNodeInfo, val parent: TreeNode?) {
        fun lineage(): Sequence<TreeNode> = generateSequence(this) { it.parent }
    }

    private data class VisibleNode(val className: String?, val text: String?, val description: String?)

    private fun AccessibilityNodeInfo.supports(action: Int) = actionList.any { it.id == action }

    private companion object {
        const val NODE_TIMEOUT_MS = 5_000L
        const val EVENT_WAIT_MS = 250L
    }
}
