package com.financetracker

import android.accessibilityservice.AccessibilityService
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.util.ArrayDeque
import java.util.UUID

/// Asks for the purpose *before* the payment, on the payment app's own screen.
///
/// UPI apps refuse to complete a payment while a third-party accessibility
/// service is enabled. So as soon as the purpose is captured (or skipped) this
/// service switches itself off: by the time the payment app reaches its PIN
/// screen there is nothing left to detect. The confirmation notification then
/// turns the reader back on (see PaymentNotificationListener and
/// AccessibilityToggle).
class PaymentAccessibilityService : AccessibilityService() {

    private val handler = Handler(Looper.getMainLooper())
    private var overlay: PurposeOverlay? = null
    private var lastKey: String = ""
    private var lastKeyAt: Long = 0L
    private var inspecting = false

    private val inspectRunnable = Runnable { inspectScreen() }

    override fun onServiceConnected() {
        super.onServiceConnected()
        overlay = PurposeOverlay(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val event = event ?: return
        val pkg = event.packageName?.toString() ?: return
        if (pkg !in PaymentApps.TARGET_PACKAGES) return
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            event.eventType != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
        ) {
            return
        }

        handler.removeCallbacks(inspectRunnable)
        handler.postDelayed(inspectRunnable, 900)
    }

    private fun inspectScreen() {
        if (inspecting) return
        val currentOverlay = overlay
        if (currentOverlay != null && currentOverlay.isShowing) return

        val root = rootInActiveWindow ?: return
        inspecting = true
        try {
            val pkg = root.packageName?.toString() ?: ""
            if (pkg !in PaymentApps.TARGET_PACKAGES) return

            val texts = collectTexts(root)
            if (texts.isEmpty()) return
            Prefs.setLastScreen(this, texts.joinToString(" | "))

            val parsed = PaymentParser.parseScreen(texts) ?: return
            val now = System.currentTimeMillis()
            val key = "$pkg|${parsed.payee}|${parsed.amountPaise}"
            if (key == lastKey && now - lastKeyAt < 45_000) return
            lastKey = key
            lastKeyAt = now

            showOverlay(parsed, pkg)
        } finally {
            inspecting = false
        }
    }

    private fun showOverlay(parsed: ParsedScreen, pkg: String) {
        val purposeOverlay = overlay
            ?: PurposeOverlay(this).also { overlay = it }

        purposeOverlay.show(
            title = "Before you pay",
            amountPaise = parsed.amountPaise,
            payee = parsed.payee,
            onSave = { purpose -> recordAndPause(parsed, pkg, purpose) },
            onSkip = { recordAndPause(parsed, pkg, "") },
            onDismiss = { pauseForPayment() },
        )
    }

    /// Saves the payment locally, then turns the reader off for the payment
    /// itself. The notification listener completes the row and re-enables us.
    private fun recordAndPause(parsed: ParsedScreen, pkg: String, purpose: String) {
        val payment = Payment(
            clientId = UUID.randomUUID().toString(),
            amountPaise = parsed.amountPaise,
            payee = parsed.payee,
            purpose = purpose,
            occurredAt = System.currentTimeMillis(),
            status = PaymentStatus.PENDING,
            source = PaymentApps.sourceFor(pkg),
            synced = false,
        )
        val db = Db(this)
        try {
            db.insert(payment)
        } finally {
            db.close()
        }
        pauseForPayment()
    }

    /// Switches the reader off so the payment app sees no accessibility
    /// service at its PIN screen. The confirmation notification re-arms it.
    private fun pauseForPayment() {
        Prefs.setAccessibilityPaused(this, true)
        disableSelf()
    }

    private fun collectTexts(root: AccessibilityNodeInfo): List<String> {
        val result = LinkedHashSet<String>()
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var visited = 0

        while (queue.isNotEmpty() && visited < 400) {
            val node = queue.removeFirst()
            visited++
            if (node.isPassword) continue

            node.text?.toString()?.trim()?.let {
                if (it.isNotEmpty()) result.add(it)
            }
            node.contentDescription?.toString()?.trim()?.let {
                if (it.isNotEmpty()) result.add(it)
            }

            for (index in 0 until node.childCount) {
                node.getChild(index)?.let { queue.add(it) }
            }
        }
        return result.toList()
    }

    override fun onInterrupt() {
        overlay?.hide()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        overlay?.hide()
        super.onDestroy()
    }
}
