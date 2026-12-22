import android.accessibilityservice.AccessibilityService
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
        if (instance == this) instance = null
    }

    fun readScreenText(): String {
        val root = rootInActiveWindow ?: return ""
        val items = LinkedHashSet<String>()
        collectText(root, items, 120)
        return items.joinToString("\n")
    }

    private fun collectText(node: AccessibilityNodeInfo?, out: MutableSet<String>, limit: Int) {
        if (node == null || out.size >= limit) return
        val t = node.text?.toString()?.trim()
        if (!t.isNullOrEmpty()) out.add(t)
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
        val global = when (action.lowercase()) {
            "back" -> GLOBAL_ACTION_BACK
            "home" -> GLOBAL_ACTION_HOME
            "recents" -> GLOBAL_ACTION_RECENTS
            "notifications" -> GLOBAL_ACTION_NOTIFICATIONS
            else -> return false
        }
        return performGlobalAction(global)
    }

    fun disableForPayments() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            try {
                disableSelf()
            } catch (_: Exception) {}
        }
        if (instance == this) instance = null
    }
}
