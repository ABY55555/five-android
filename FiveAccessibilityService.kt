import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

class FiveAccessibilityService : AccessibilityService() {

    private val nodeCache = HashMap< String, AccessibilityNodeInfo >()

    companion object {
        @Volatile
        var instance: FiveAccessibilityService? = null

        fun isRunning(): Boolean = instance != null
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Screen state is queried on demand by FIVE.
    }

    override fun onInterrupt() {
        // No continuous loop to interrupt.
    }

    override fun onDestroy() {
        nodeCache.clear()
        if (instance === this) {
            instance = null
        }
        super.onDestroy()
    }

    fun disableForPayments(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            disableSelf()
            nodeCache.clear()
            instance = null
            true
        } else {
            false
        }
    }

    // ---------- Phase 1: Screen Reading & Basic Controls ----------

    fun readScreenText(maxNodes: Int = 80): String {
        val root = rootInActiveWindow ?: return ""
        val lines = ArrayList< String >()
        collectText(root, lines, maxNodes)
        return lines.joinToString("\n")
    }

    private fun collectText(node: AccessibilityNodeInfo?, out: MutableList< String >, maxNodes: Int) {
        if (node == null || out.size >= maxNodes) return
        val (safeText, safeDesc) = FivePrivacyFilter.sanitizeNodeText(node)
        val text = safeText.trim()
        val desc = safeDesc.trim()
        when {
            text.isNotEmpty() && !text.startsWith("[REDACTED") -> out.add(text)
            desc.isNotEmpty() && !desc.startsWith("[REDACTED") -> out.add(desc)
        }
        for (i in 0 until node.childCount) {
            if (out.size >= maxNodes) break
            collectText(node.getChild(i), out, maxNodes)
        }
    }

    fun clickByText(target: String): Boolean {
        val clean = target.trim()
        if (clean.isEmpty()) return false
        val root = rootInActiveWindow ?: return false
        val match = findNodeByText(root, clean.lowercase()) ?: return false
        val clickable = findClickableAncestor(match) ?: match
        if (clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            val rect = Rect()
            clickable.getBoundsInScreen(rect)
            if (!rect.isEmpty) {
                return tapCoords(rect.exactCenterX(), rect.exactCenterY())
            }
        }
        return false
    }

    private fun findNodeByText(node: AccessibilityNodeInfo?, query: String): AccessibilityNodeInfo? {
        if (node == null) return null
        val text = node.text?.toString()?.trim()?.lowercase().orEmpty()
        val desc = node.contentDescription?.toString()?.trim()?.lowercase().orEmpty()
        if (text == query || desc == query) return node
        if (text.contains(query) || desc.contains(query)) return node
        for (i in 0 until node.childCount) {
            val found = findNodeByText(node.getChild(i), query)
            if (found != null) return found
        }
        return null
    }

    private fun findClickableAncestor(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        var current = node
        var depth = 0
        while (current != null && depth < 6) {
            if (current.isClickable) return current
            current = current.parent
            depth++
        }
        return null
    }

    fun typeTextIntoFocusedOrInput(text: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val target = findEditableNode(root, preferFocused = true)
            ?: findEditableNode(root, preferFocused = false)
            ?: return false
        if (target.isPassword) return false
        target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle()
        args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        return target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    private fun findEditableNode(node: AccessibilityNodeInfo?, preferFocused: Boolean): AccessibilityNodeInfo? {
        if (node == null) return null
        val isInput = node.isEditable || node.className?.toString()?.contains("EditText") == true
        if (isInput && (!preferFocused || node.isFocused || node.isAccessibilityFocused)) {
            return node
        }
        for (i in 0 until node.childCount) {
            val found = findEditableNode(node.getChild(i), preferFocused)
            if (found != null) return found
        }
        return null
    }

    fun scroll(forward: Boolean): Boolean {
        return scroll(if (forward) "down" else "up")
    }

    fun scroll(direction: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val scrollable = findScrollableNode(root)
        val action = when (direction.trim().lowercase()) {
            "up", "prev", "previous", "backward", "back" -> AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            else -> AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        }
        if (scrollable != null && scrollable.performAction(action)) return true
        return swipeDirection(direction)
    }

    private fun findScrollableNode(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (node == null) return null
        if (node.isScrollable) return node
        for (i in 0 until node.childCount) {
            val found = findScrollableNode(node.getChild(i))
            if (found != null) return found
        }
        return null
    }

    fun performNav(action: String): Boolean {
        return when (action.trim().lowercase()) {
            "back" -> performGlobalAction(GLOBAL_ACTION_BACK)
            "home" -> performGlobalAction(GLOBAL_ACTION_HOME)
            "recents", "recent", "overview" -> performGlobalAction(GLOBAL_ACTION_RECENTS)
            "notifications", "notification" -> performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
            "quick_settings", "quicksettings" -> performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
            "power", "power_dialog" -> performGlobalAction(GLOBAL_ACTION_POWER_DIALOG)
            "lock", "lock_screen" -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
                } else {
                    false
                }
            }
            "screenshot" -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    performGlobalAction(GLOBAL_ACTION_TAKE_SCREENSHOT)
                } else {
                    false
                }
            }
            else -> false
        }
    }

    fun performSystemAction(action: String): Boolean {
        return performNav(action)
    }

    fun systemAction(action: String): Boolean {
        return performNav(action)
    }

    // ---------- Phase 2.5: Overlay Helpers ----------

    fun clickNthItem(index: Int): Boolean {
        if (index <= 0) return false
        val root = rootInActiveWindow ?: return false
        val items = ArrayList< AccessibilityNodeInfo >()
        collectClickableItems(root, items)
        if (index > items.size) return false
        val target = items[index - 1]
        return target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    private fun collectClickableItems(node: AccessibilityNodeInfo?, out: MutableList< AccessibilityNodeInfo >) {
        if (node == null || out.size >= 40) return
        val rect = Rect()
        node.getBoundsInScreen(rect)
        if (node.isClickable && node.isVisibleToUser && rect.width() > 80 && rect.height() > 50) {
            out.add(node)
        }
        for (i in 0 until node.childCount) {
            if (out.size >= 40) break
            collectClickableItems(node.getChild(i), out)
        }
    }

    fun clickSendButton(): Boolean {
        val root = rootInActiveWindow ?: return false
        val sendIds = listOf(
            "com.whatsapp:id/send",
            "com.whatsapp.w4b:id/send",
            "org.telegram.messenger:id/chat_send_button",
            "com.instagram.android:id/row_thread_composer_button_send",
            "com.google.android.apps.messaging:id/send_message_button_icon"
        )
        for (id in sendIds) {
            val matches = root.findAccessibilityNodeInfosByViewId(id)
            if (!matches.isNullOrEmpty()) {
                val btn = matches[0]
                if (btn.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            }
        }
        return clickByText("Send")
    }

    // ---------- Phase B: Universal UI Tree & Gesture Agent ----------

    fun getUiTree(maxNodes: Int = 80, includeBounds: Boolean = true): Map< String, Any? > {
        val root = rootInActiveWindow
        nodeCache.clear()
        val nodes = ArrayList< Map< String, Any? > >()
        val hashBuilder = StringBuilder()

        if (root != null) {
            val pkg = root.packageName?.toString().orEmpty()
            hashBuilder.append(pkg).append('|')
            collectUiNodes(root, nodes, hashBuilder, maxNodes.coerceIn(10, 200), includeBounds)
        }

        val treeHash = Integer.toHexString(hashBuilder.toString().hashCode())
        val result = HashMap< String, Any? >()
        result["packageName"] = root?.packageName?.toString().orEmpty()
        result["treeHash"] = treeHash
        result["nodeCount"] = nodes.size
        result["nodes"] = nodes
        result["timestamp"] = System.currentTimeMillis()
        return result
    }

    private fun collectUiNodes(node: AccessibilityNodeInfo?, out: MutableList< Map< String, Any? > >, hashBuilder: StringBuilder, maxNodes: Int, includeBounds: Boolean) {
        if (node == null || out.size >= maxNodes) return
        if (!node.isVisibleToUser) return

        val (safeText, safeDesc) = FivePrivacyFilter.sanitizeNodeText(node)
        val text = safeText.trim()
        val desc = safeDesc.trim()
        val viewId = node.viewIdResourceName?.trim().orEmpty()
        val cls = node.className?.toString()?.substringAfterLast('.') ?: ""

        val interactive = node.isClickable || node.isLongClickable || node.isEditable || node.isScrollable || node.isCheckable
        val hasLabel = text.isNotEmpty() || desc.isNotEmpty()

        if (interactive || hasLabel) {
            val nodeId = "n${out.size + 1}"
            nodeCache[nodeId] = node

            val entry = HashMap< String, Any? >()
            entry["nodeId"] = nodeId
            entry["class"] = cls
            if (text.isNotEmpty()) entry["text"] = text
            if (desc.isNotEmpty()) entry["contentDescription"] = desc
            if (viewId.isNotEmpty()) entry["viewId"] = viewId
            entry["clickable"] = node.isClickable
            entry["longClickable"] = node.isLongClickable
            entry["editable"] = node.isEditable
            entry["scrollable"] = node.isScrollable
            entry["checked"] = node.isChecked
            entry["selected"] = node.isSelected
            entry["enabled"] = node.isEnabled
            entry["focused"] = node.isFocused
            entry["isPassword"] = node.isPassword

            if (includeBounds) {
                val rect = Rect()
                node.getBoundsInScreen(rect)
                val bounds = HashMap< String, Int >()
                bounds["left"] = rect.left
                bounds["top"] = rect.top
                bounds["right"] = rect.right
                bounds["bottom"] = rect.bottom
                bounds["cx"] = rect.centerX()
                bounds["cy"] = rect.centerY()
                entry["bounds"] = bounds
            }

            out.add(entry)
            hashBuilder.append(cls).append(':').append(text).append(':').append(desc).append(';')
        }

        for (i in 0 until node.childCount) {
            if (out.size >= maxNodes) break
            collectUiNodes(node.getChild(i), out, hashBuilder, maxNodes, includeBounds)
        }
    }

    fun tapNode(nodeId: String): Boolean {
        val node = nodeCache[nodeId] ?: return false
        if (!node.refresh() || !node.isVisibleToUser || !node.isEnabled) return false
        val clickable = findClickableAncestor(node) ?: node
        if (clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            val rect = Rect()
            node.getBoundsInScreen(rect)
            if (!rect.isEmpty) {
                return tapCoords(rect.exactCenterX(), rect.exactCenterY())
            }
        }
        return false
    }

    fun longPressNode(nodeId: String, durationMs: Long = 700L): Boolean {
        val node = nodeCache[nodeId] ?: return false
        if (!node.refresh() || !node.isVisibleToUser || !node.isEnabled) return false
        if (node.isLongClickable && node.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)) {
            return true
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            val rect = Rect()
            node.getBoundsInScreen(rect)
            if (!rect.isEmpty) {
                return dispatchSingleStroke(rect.exactCenterX(), rect.exactCenterY(), rect.exactCenterX(), rect.exactCenterY(), durationMs.coerceIn(400L, 2000L))
            }
        }
        return false
    }

    fun typeInNode(nodeId: String, text: String, clearFirst: Boolean = true): Boolean {
        val node = nodeCache[nodeId] ?: return false
        if (!node.refresh() || !node.isVisibleToUser || !node.isEnabled) return false
        if (node.isPassword) return false
        node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        if (clearFirst) {
            val clearArgs = Bundle()
            clearArgs.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "")
            node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, clearArgs)
        }
        val args = Bundle()
        args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        return node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    fun tapCoords(x: Float, y: Float): Boolean {
        return dispatchSingleStroke(x, y, x, y, 80L)
    }

    fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long = 350L): Boolean {
        return dispatchSingleStroke(x1, y1, x2, y2, durationMs.coerceIn(100L, 1500L))
    }

    fun swipeDirection(direction: String): Boolean {
        val metrics = resources.displayMetrics
        val w = metrics.widthPixels.toFloat()
        val h = metrics.heightPixels.toFloat()
        val cx = w * 0.5f
        val cy = h * 0.5f
        return when (direction.trim().lowercase()) {
            "up" -> swipe(cx, h * 0.78f, cx, h * 0.22f, 320L)
            "down" -> swipe(cx, h * 0.25f, cx, h * 0.78f, 320L)
            "left" -> swipe(w * 0.85f, cy, w * 0.15f, cy, 300L)
            "right" -> swipe(w * 0.15f, cy, w * 0.85f, cy, 300L)
            else -> false
        }
    }

    private fun dispatchSingleStroke(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false
        val path = Path()
        path.moveTo(x1, y1)
        path.lineTo(x2, y2)
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGesture(gesture, null, null)
    }
}
