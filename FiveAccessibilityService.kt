import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

class FiveAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: FiveAccessibilityService? = null
    }

    private val nodeCache = HashMap<String, AccessibilityNodeInfo>()

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Screen content is read on demand when FIVE requests it
    }

    override fun onInterrupt() {
        // Required override
    }

    override fun onDestroy() {
        super.onDestroy()
        nodeCache.clear()
        if (instance == this) instance = null
    }

    fun getUiTree(maxNodes: Int = 80, includeBounds: Boolean = true): Map<String, Any> {
        val root = rootInActiveWindow
            ?: return mapOf("ok" to false, "message" to "No active window", "nodes" to emptyList<Any>())

        nodeCache.clear()
        val nodes = ArrayList>()
        val hashBuilder = StringBuilder()
        val pkgName = root.packageName?.toString().orEmpty()
        val appLabel = try {
            val ai = packageManager.getApplicationInfo(pkgName, 0)
            packageManager.getApplicationLabel(ai).toString()
        } catch (_: Exception) {
            pkgName
        }

        collectUiNodes(root, nodes, hashBuilder, maxNodes.coerceIn(10, 160), includeBounds)
        val screenHash = hashBuilder.toString().hashCode().toUInt().toString(16)

        return mapOf(
            "ok" to true,
            "packageName" to pkgName,
            "appLabel" to appLabel,
            "screenHash" to screenHash,
            "nodes" to nodes
        )
    }

    private fun collectUiNodes(
        node: AccessibilityNodeInfo?,
        out: MutableList>,
        hashBuilder: StringBuilder,
        maxNodes: Int,
        includeBounds: Boolean
    ) {
        if (node == null || out.size >= maxNodes) return

        val rawText = node.text?.toString()?.trim().orEmpty()
        val rawDesc = node.contentDescription?.toString()?.trim().orEmpty()
        val viewId = node.viewIdResourceName?.substringAfterLast("/")?.orEmpty().orEmpty()
        val isPwd = node.isPassword
        val isInteractive = node.isClickable || node.isEditable || node.isScrollable || node.isCheckable
        val hasLabel = rawText.isNotEmpty() || rawDesc.isNotEmpty()

        if (isInteractive || hasLabel) {
            val rect = Rect()
            node.getBoundsInScreen(rect)
            if (rect.width() > 4 && rect.height() > 4) {
                val id = "n${out.size + 1}"
                nodeCache[id] = node

                val safeText = if (isPwd && rawText.isNotEmpty()) "[REDACTED]" else rawText
                val role = node.className?.toString()?.substringAfterLast(".")?.orEmpty() ?: "View"

                val entry = LinkedHashMap<String, Any>()
                entry["id"] = id
                entry["index"] = out.size
                if (safeText.isNotEmpty()) entry["text"] = safeText.take(120)
                if (rawDesc.isNotEmpty()) entry["desc"] = rawDesc.take(120)
                if (viewId.isNotEmpty()) entry["viewId"] = viewId
                entry["role"] = role
                if (includeBounds) {
                    entry["bounds"] = listOf(rect.left, rect.top, rect.right, rect.bottom)
                }
                entry["clickable"] = node.isClickable
                entry["editable"] = node.isEditable
                entry["scrollable"] = node.isScrollable
                if (node.isCheckable) entry["checked"] = node.isChecked
                if (isPwd) entry["isPassword"] = true

                out.add(entry)
                hashBuilder.append(safeText).append('|').append(rawDesc).append('|')
                    .append(rect.left).append(',').append(rect.top).append(';')
            }
        }

        for (i in 0 until node.childCount) {
            if (out.size >= maxNodes) break
            collectUiNodes(node.getChild(i), out, hashBuilder, maxNodes, includeBounds)
        }
    }

    fun tapNode(nodeId: String): Boolean {
        val node = nodeCache[nodeId] ?: return false
        if (clickNodeOrParent(node)) return true
        val rect = Rect()
        node.getBoundsInScreen(rect)
        if (rect.width() > 0 && rect.height() > 0) {
            return tapCoords(rect.exactCenterX(), rect.exactCenterY())
        }
        return false
    }

    fun longPressNode(nodeId: String, durationMs: Long = 650L): Boolean {
        val node = nodeCache[nodeId] ?: return false
        if (node.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)) return true
        val rect = Rect()
        node.getBoundsInScreen(rect)
        if (rect.width() > 0 && rect.height() > 0) {
            return dispatchLineGesture(
                rect.exactCenterX(),
                rect.exactCenterY(),
                rect.exactCenterX(),
                rect.exactCenterY(),
                durationMs.coerceIn(450L, 1500L)
            )
        }
        return false
    }

    fun typeInNode(nodeId: String, text: String, clearFirst: Boolean = true): Boolean {
        val node = nodeCache[nodeId] ?: return typeTextIntoFocusedOrInput(text)
        node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        if (clearFirst) {
            val clearArgs = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "")
            }
            node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, clearArgs)
        }
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        return node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    fun tapCoords(x: Float, y: Float): Boolean {
        return dispatchLineGesture(x, y, x, y, 60L)
    }

    fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long = 320L): Boolean {
        return dispatchLineGesture(x1, y1, x2, y2, durationMs.coerceIn(100L, 1500L))
    }

    fun swipeDirection(direction: String): Boolean {
        val dm = resources.displayMetrics
        val w = dm.widthPixels.toFloat()
        val h = dm.heightPixels.toFloat()
        val cx = w * 0.5f
        val cy = h * 0.5f
        return when (direction.lowercase().trim()) {
            "up" -> swipe(cx, h * 0.78f, cx, h * 0.22f, 280L)       // Next Reel / Scroll down
            "down" -> swipe(cx, h * 0.25f, cx, h * 0.78f, 280L)     // Prev Reel / Scroll up
            "left" -> swipe(w * 0.85f, cy, w * 0.15f, cy, 260L)     // Swipe left
            "right" -> swipe(w * 0.15f, cy, w * 0.85f, cy, 260L)    // Swipe right
            else -> false
        }
    }

    private fun dispatchLineGesture(
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        durationMs: Long
    ): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false
        val path = Path().apply {
            moveTo(x1.coerceAtLeast(1f), y1.coerceAtLeast(1f))
            lineTo(x2.coerceAtLeast(1f), y2.coerceAtLeast(1f))
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGesture(gesture, null, null)
    }

    fun readScreenText(): String {
        val root = rootInActiveWindow ?: return ""
        val items = LinkedHashSet<String>()
        collectText(root, items, 120)
        return items.joinToString("\n")
    }

    private fun collectText(node: AccessibilityNodeInfo?, out: MutableSet<String>, limit: Int) {
        if (node == null || out.size >= limit) return
        if (!node.isPassword) {
            val t = node.text?.toString()?.trim()
            if (!t.isNullOrEmpty()) out.add(t)
        }
        val d = node.contentDescription?.toString()?.trim()
        if (!d.isNullOrEmpty()) out.add(d)
        for (i in 0 until node.childCount) {
            if (out.size >= limit) break
            collectText(node.getChild(i), out, limit)
        }
    }

    fun clickNthItem(oneBasedIndex: Int): Boolean {
        if (oneBasedIndex < 1) return false
        val root = rootInActiveWindow ?: return false
        val candidates = ArrayList<AccessibilityNodeInfo>()

        val listNode = findBestScrollableList(root)
        if (listNode != null) {
            for (i in 0 until listNode.childCount) {
                val child = listNode.getChild(i) ?: continue
                val rect = Rect()
                child.getBoundsInScreen(rect)
                if (rect.height() >= 80 && hasVisibleText(child)) {
                    candidates.add(child)
                }
            }
        }

        if (candidates.size < oneBasedIndex) {
            candidates.clear()
            collectClickableRows(root, candidates)
        }

        val target = candidates.getOrNull(oneBasedIndex - 1) ?: return false
        return clickNodeOrParent(target)
    }

    private fun findBestScrollableList(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (node == null) return null
        var best: AccessibilityNodeInfo? = null
        if (node.isScrollable && node.childCount >= 2) {
            best = node
        }
        for (i in 0 until node.childCount) {
            val sub = findBestScrollableList(node.getChild(i))
            if (sub != null && (best == null || sub.childCount > best.childCount)) {
                best = sub
            }
        }
        return best
    }

    private fun collectClickableRows(node: AccessibilityNodeInfo?, out: MutableList<AccessibilityNodeInfo>) {
        if (node == null) return
        if (node.isClickable) {
            val rect = Rect()
            node.getBoundsInScreen(rect)
            if (rect.height() >= 90 && rect.width() >= 200 && hasVisibleText(node)) {
                out.add(node)
                return
            }
        }
        for (i in 0 until node.childCount) {
            collectClickableRows(node.getChild(i), out)
        }
    }

    private fun hasVisibleText(node: AccessibilityNodeInfo?): Boolean {
        if (node == null) return false
        if (!node.text.isNullOrBlank() || !node.contentDescription.isNullOrBlank()) return true
        for (i in 0 until node.childCount) {
            if (hasVisibleText(node.getChild(i))) return true
        }
        return false
    }

    fun clickByText(target: String): Boolean {
        val query = target.trim().lowercase()
        if (query.isEmpty()) return false
        val root = rootInActiveWindow ?: return false
        val match = findNodeByText(root, query, exact = true)
            ?: findNodeByText(root, query, exact = false)
            ?: return false
        return clickNodeOrParent(match)
    }

    private fun findNodeByText(
        node: AccessibilityNodeInfo?,
        query: String,
        exact: Boolean
    ): AccessibilityNodeInfo? {
        if (node == null) return null
        val t = node.text?.toString()?.trim()?.lowercase()
        val d = node.contentDescription?.toString()?.trim()?.lowercase()
        val hit = if (exact) {
            t == query || d == query
        } else {
            (t != null && t.contains(query)) || (d != null && d.contains(query))
        }
        if (hit) return node
        for (i in 0 until node.childCount) {
            val found = findNodeByText(node.getChild(i), query, exact)
            if (found != null) return found
        }
        return null
    }

    private fun clickNodeOrParent(node: AccessibilityNodeInfo?): Boolean {
        var cur = node
        var depth = 0
        while (cur != null && depth < 6) {
            if (cur.isClickable) {
                return cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }
            cur = cur.parent
            depth++
        }
        return node?.performAction(AccessibilityNodeInfo.ACTION_CLICK) ?: false
    }

    fun clickSendButton(): Boolean {
        val root = rootInActiveWindow ?: return false

        val knownIds = listOf(
            "com.whatsapp:id/send",
            "com.whatsapp.w4b:id/send",
            "org.telegram.messenger:id/chat_send_button",
            "com.instagram.android:id/row_thread_composer_button_send",
            "com.google.android.apps.messaging:id/send_message_button_icon"
        )
        for (id in knownIds) {
            val nodes = root.findAccessibilityNodeInfosByViewId(id)
            if (!nodes.isNullOrEmpty()) {
                if (clickNodeOrParent(nodes.first())) return true
            }
        }

        val exact = findSendNode(root, exact = true) ?: findSendNode(root, exact = false)
        return if (exact != null) clickNodeOrParent(exact) else false
    }

    private fun findSendNode(node: AccessibilityNodeInfo?, exact: Boolean): AccessibilityNodeInfo? {
        if (node == null) return null
        val t = node.text?.toString()?.trim()?.lowercase().orEmpty()
        val d = node.contentDescription?.toString()?.trim()?.lowercase().orEmpty()
        val id = node.viewIdResourceName?.lowercase().orEmpty()
        val isVoice = d.contains("voice") || t.contains("voice")
        val match = if (exact) {
            t == "send" || d == "send" || d == "send message" || d == "send sms"
        } else {
            !isVoice && (t.contains("send") || d.contains("send") || id.contains("send"))
        }
        if (match && (node.isClickable || node.parent?.isClickable == true)) {
            return node
        }
        for (i in 0 until node.childCount) {
            val found = findSendNode(node.getChild(i), exact)
            if (found != null) return found
        }
        return null
    }

    fun typeTextIntoFocusedOrInput(value: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val target = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            ?: findEditable(root)
            ?: return false
        target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value)
        }
        return target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    private fun findEditable(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (node == null) return null
        if (node.isEditable) return node
        for (i in 0 until node.childCount) {
            val found = findEditable(node.getChild(i))
            if (found != null) return found
        }
        return null
    }

    fun scroll(forward: Boolean): Boolean {
        val root = rootInActiveWindow ?: return false
        val scrollable = findScrollable(root) ?: return false
        val action = if (forward) {
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        } else {
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        }
        return scrollable.performAction(action)
    }

    private fun findScrollable(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (node == null) return null
        if (node.isScrollable) return node
        for (i in 0 until node.childCount) {
            val found = findScrollable(node.getChild(i))
            if (found != null) return found
        }
        return null
    }

    fun performNav(action: String): Boolean {
        return performSystemAction(action)
    }

    fun performSystemAction(action: String): Boolean {
        val global = when (action.lowercase().trim()) {
            "back" -> GLOBAL_ACTION_BACK
            "home" -> GLOBAL_ACTION_HOME
            "recents" -> GLOBAL_ACTION_RECENTS
            "notifications" -> GLOBAL_ACTION_NOTIFICATIONS
            "quick_settings" -> GLOBAL_ACTION_QUICK_SETTINGS
            "screenshot" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                GLOBAL_ACTION_TAKE_SCREENSHOT
            } else {
                return false
            }
            "lock_screen" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                GLOBAL_ACTION_LOCK_SCREEN
            } else {
                return false
            }
            else -> return false
        }
        return performGlobalAction(global)
    }

    fun disableForPayments() {
        nodeCache.clear()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            try {
                disableSelf()
            } catch (_: Exception) {}
        }
        if (instance == this) instance = null
    }
}
