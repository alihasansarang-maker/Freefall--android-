package com.freefall.android

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

data class IndexedUiNode(
    val index: Int,
    val label: String,
    val className: String,
    val clickable: Boolean,
    val editable: Boolean,
    val bounds: Rect,
    val node: AccessibilityNodeInfo
)

class FreefallAccessibilityService : AccessibilityService() {

    private var lastNodes: List<IndexedUiNode> = emptyList()

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // On-demand tree snapshots are taken before each planner turn
    }

    override fun onInterrupt() {
        // Required override
    }

    override fun onDestroy() {
        instance = null
        super.onDestroy()
    }

    /**
     * Builds a compact numbered list of visible interactive elements (similar to Freefall desktop).
     */
    fun captureUiSnapshot(): Pair<String, List<IndexedUiNode>> {
        val root = rootInActiveWindow ?: return Pair("", emptyList())
        val collected = mutableListOf<IndexedUiNode>()
        var idx = 1

        fun walk(node: AccessibilityNodeInfo?) {
            if (node == null || collected.size >= 45) return
            val label = sequenceOf(
                node.text?.toString(),
                node.contentDescription?.toString(),
                node.hintText?.toString()
            ).firstOrNull { !it.isNullOrBlank() }?.trim().orEmpty()

            val rect = Rect()
            node.getBoundsInScreen(rect)
            val isVisible = rect.width() > 8 && rect.height() > 8 && rect.left >= -20 && rect.top >= -20
            val interactive = node.isClickable || node.isEditable || node.isCheckable

            if (isVisible && (interactive || label.isNotBlank())) {
                // Skip password values so sensitive text is never sent to cloud models
                val safeLabel = if (node.isPassword) "[PASSWORD FIELD]" else label.take(60)
                if (safeLabel.isNotBlank() || node.isEditable) {
                    collected.add(
                        IndexedUiNode(
                            index = idx++,
                            label = safeLabel.ifBlank { "input" },
                            className = node.className?.toString()?.substringAfterLast('.') ?: "View",
                            clickable = node.isClickable,
                            editable = node.isEditable,
                            bounds = rect,
                            node = node
                        )
                    )
                }
            }

            for (i in 0 until node.childCount) {
                walk(node.getChild(i))
            }
        }

        walk(root)
        lastNodes = collected

        val textSummary = collected.joinToString("\n") { n ->
            val flags = buildList {
                if (n.clickable) add("tap")
                if (n.editable) add("edit")
            }.joinToString(",")
            "[${n.index}] \"${n.label}\" (${n.className}${if (flags.isNotEmpty()) ":$flags" else ""}) @(${n.bounds.centerX()},${n.bounds.centerY()})"
        }
        return Pair(textSummary, collected)
    }

    fun getNodeLabel(nodeIndex: Int?): String? {
        if (nodeIndex == null) return null
        return lastNodes.firstOrNull { it.index == nodeIndex }?.label
    }

    fun execute(action: AgentAction): Boolean {
        return when (action.type) {
            "tap" -> performTap(action)
            "type" -> performType(action)
            "scroll" -> performScroll(action.direction ?: "down")
            "back" -> performGlobalAction(GLOBAL_ACTION_BACK)
            "home" -> performGlobalAction(GLOBAL_ACTION_HOME)
            "recents" -> performGlobalAction(GLOBAL_ACTION_RECENTS)
            "wait" -> true
            else -> false
        }
    }

    private fun performTap(action: AgentAction): Boolean {
        val indexed = action.nodeIndex?.let { idx -> lastNodes.firstOrNull { it.index == idx } }
        if (indexed != null && indexed.clickable) {
            if (indexed.node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                return true
            }
        }
        val tx = (action.x ?: indexed?.bounds?.centerX()) ?: return false
        val ty = (action.y ?: indexed?.bounds?.centerY()) ?: return false
        return dispatchTapGesture(tx.toFloat(), ty.toFloat())
    }

    private fun performType(action: AgentAction): Boolean {
        val text = action.text ?: return false
        val indexed = action.nodeIndex?.let { idx -> lastNodes.firstOrNull { it.index == idx } }
        val targetNode = indexed?.node ?: rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        if (targetNode != null) {
            targetNode.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            }
            if (targetNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
                return true
            }
        }
        return false
    }

    private fun performScroll(direction: String): Boolean {
        val dm = resources.displayMetrics
        val cx = dm.widthPixels / 2f
        val cy = dm.heightPixels / 2f
        val dy = dm.heightPixels * 0.28f
        val dx = dm.widthPixels * 0.30f

        val path = Path()
        when (direction.lowercase()) {
            "down" -> {
                path.moveTo(cx, cy + dy)
                path.lineTo(cx, cy - dy)
            }
            "up" -> {
                path.moveTo(cx, cy - dy)
                path.lineTo(cx, cy + dy)
            }
            "left" -> {
                path.moveTo(cx + dx, cy)
                path.lineTo(cx - dx, cy)
            }
            "right" -> {
                path.moveTo(cx - dx, cy)
                path.lineTo(cx + dx, cy)
            }
            else -> return false
        }

        val stroke = GestureDescription.StrokeDescription(path, 0, 320)
        return dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
    }

    private fun dispatchTapGesture(x: Float, y: Float): Boolean {
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0, 60)
        return dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
    }

    companion object {
        @Volatile
        var instance: FreefallAccessibilityService? = null
            private set

        fun isEnabled(): Boolean = instance != null
    }
}
