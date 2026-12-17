package com.example.jarvis

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Hands-free screen control: Back / Home / Recents / Lock / Screenshot, tap a button by its label,
 * type into the focused field, scroll, and press "Send" after JARVIS has prepared a WhatsApp or e-mail.
 * It only ever acts on commands spoken to JARVIS. The user switches it on once in Android Settings.
 */
class JarvisAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: JarvisAccessibilityService? = null
            private set

        fun isEnabled(context: Context): Boolean {
            val me = ComponentName(context, JarvisAccessibilityService::class.java).flattenToString()
            val enabled = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
                ?: return false
            return enabled.split(':').any { it.equals(me, ignoreCase = true) }
        }
    }

    private val main = Handler(Looper.getMainLooper())

    // ---- "press Send when it appears" state
    private var sendPackages: Set<String> = emptySet()
    private var sendDeadline = 0L
    private var sendCallback: ((Boolean) -> Unit)? = null

    override fun onServiceConnected() {
        instance = this
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        instance = null
        main.removeCallbacksAndMessages(null)
        return super.onUnbind(intent)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

    override fun onInterrupt() {}

    // ------------------------------------------------------------------ global actions

    fun global(action: Command.Global): Boolean = when (action) {
        Command.Global.BACK -> performGlobalAction(GLOBAL_ACTION_BACK)
        Command.Global.HOME -> performGlobalAction(GLOBAL_ACTION_HOME)
        Command.Global.RECENTS -> performGlobalAction(GLOBAL_ACTION_RECENTS)
        Command.Global.NOTIFICATIONS -> performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
        Command.Global.QUICK_SETTINGS -> performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
        Command.Global.LOCK ->
            if (Build.VERSION.SDK_INT >= 28) performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN) else false
        Command.Global.SCREENSHOT ->
            if (Build.VERSION.SDK_INT >= 28) performGlobalAction(GLOBAL_ACTION_TAKE_SCREENSHOT) else false
        Command.Global.SCROLL_DOWN -> scroll(true)
        Command.Global.SCROLL_UP -> scroll(false)
    }

    private fun scroll(forward: Boolean): Boolean {
        val root = rootInActiveWindow ?: return false
        val node = findScrollable(root) ?: return false
        return node.performAction(
            if (forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        )
    }

    private fun findScrollable(n: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (n.isScrollable) return n
        for (i in 0 until n.childCount) {
            val c = n.getChild(i) ?: continue
            findScrollable(c)?.let { return it }
        }
        return null
    }

    // ------------------------------------------------------------------ tap / type

    /** Taps the on-screen element whose text or description matches [label]. */
    fun clickByText(label: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val nodes = root.findAccessibilityNodeInfosByText(label)
        for (n in nodes) {
            if (clickNodeOrParent(n)) return true
        }
        return false
    }

    private fun clickNodeOrParent(node: AccessibilityNodeInfo): Boolean {
        var cur: AccessibilityNodeInfo? = node
        var hops = 0
        while (cur != null && hops < 6) {
            if (cur.isClickable && cur.isEnabled && cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            cur = cur.parent
            hops++
        }
        return false
    }

    /** Types into the field that currently has input focus. */
    fun typeText(text: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val field = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return false
        val existing = field.text?.toString().orEmpty()
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, existing + text)
        }
        return field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    // ------------------------------------------------------------------ auto-send

    /**
     * After JARVIS opens WhatsApp/e-mail with a ready-made message, keep looking (up to [timeoutMs])
     * for the Send button in one of [packages] and press it. [callback] gets true if it was pressed.
     */
    fun armSend(packages: Set<String>, timeoutMs: Long, callback: (Boolean) -> Unit) {
        sendPackages = packages
        sendDeadline = SystemClock.elapsedRealtime() + timeoutMs
        sendCallback = callback
        main.removeCallbacks(sendPoll)
        main.postDelayed(sendPoll, 1200)
    }

    private val sendPoll = object : Runnable {
        override fun run() {
            val cb = sendCallback ?: return
            if (SystemClock.elapsedRealtime() > sendDeadline) {
                sendCallback = null
                cb(false)
                return
            }
            if (trySend()) {
                sendCallback = null
                cb(true)
                return
            }
            main.postDelayed(this, 600)
        }
    }

    private fun trySend(): Boolean {
        val root = rootInActiveWindow ?: return false
        val pkg = root.packageName?.toString() ?: return false
        if (sendPackages.isNotEmpty() && pkg !in sendPackages) return false

        // 1) by view id (most reliable for WhatsApp and Gmail)
        for (id in listOf("$pkg:id/send", "$pkg:id/send_button", "$pkg:id/conversation_send_button")) {
            val byId = root.findAccessibilityNodeInfosByViewId(id)
            for (n in byId) if (clickNodeOrParent(n)) return true
        }
        // 2) by label
        for (n in root.findAccessibilityNodeInfosByText("Send")) {
            val label = (n.contentDescription ?: n.text)?.toString().orEmpty()
            if (label.equals("Send", ignoreCase = true) && clickNodeOrParent(n)) return true
        }
        return false
    }
}
