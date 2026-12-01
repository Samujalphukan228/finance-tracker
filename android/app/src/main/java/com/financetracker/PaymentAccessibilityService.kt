package com.financetracker

import android.accessibilityservice.AccessibilityService
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.util.ArrayDeque
import java.util.UUID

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
        if (pkg !in TARGET_PACKAGES) return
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
            if (pkg !in TARGET_PACKAGES) return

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
            amountPaise = parsed.amountPaise,
            payee = parsed.payee,
            onSave = { purpose -> savePayment(parsed, pkg, purpose) },
            onSkip = { savePayment(parsed, pkg, "") },
        )
    }

    private fun savePayment(parsed: ParsedScreen, pkg: String, purpose: String) {
        val payment = Payment(
            clientId = UUID.randomUUID().toString(),
            amountPaise = parsed.amountPaise,
            payee = parsed.payee,
            purpose = purpose,
            occurredAt = System.currentTimeMillis(),
            status = PaymentStatus.PENDING,
            source = sourceFor(pkg),
            synced = false,
        )
        val db = Db(this)
        try {
            db.insert(payment)
        } finally {
            db.close()
        }
        SyncManager.sync(this)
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

    private fun sourceFor(pkg: String): String = when (pkg) {
        "com.google.android.apps.nbu.paisa.user" -> "gpay"
        "com.phonepe.app" -> "phonepe"
        "net.one97.paytm" -> "paytm"
        else -> "android"
    }

    override fun onInterrupt() {
        overlay?.hide()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        overlay?.hide()
        super.onDestroy()
    }

    companion object {
        val TARGET_PACKAGES = setOf(
            "com.google.android.apps.nbu.paisa.user", // Google Pay (India)
            "com.phonepe.app",                          // PhonePe
            "net.one97.paytm",                          // Paytm
        )
    }
}
