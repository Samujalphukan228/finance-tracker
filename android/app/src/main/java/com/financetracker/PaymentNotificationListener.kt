package com.financetracker

import android.app.Notification
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import java.util.UUID

/// Watches payment confirmations. The payment app posts a notification after a
/// successful payment; that notification is the trigger for the purpose popup.
///
/// Accessibility is intentionally not used: UPI apps refuse to complete a
/// payment while a third-party accessibility service is enabled.
class PaymentNotificationListener : NotificationListenerService() {

    private val handler = Handler(Looper.getMainLooper())
    private var overlay: PurposeOverlay? = null

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val sbn = sbn ?: return
        val pkg = sbn.packageName ?: return
        if (pkg !in PaymentApps.TARGET_PACKAGES) return

        val extras = sbn.notification?.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()

        val parsed = PaymentParser.parseNotification(title, text, bigText) ?: return
        Prefs.setLastNotification(this, parsed.raw)
        if (!parsed.success && !parsed.failed) return

        val fingerprint = listOf(
            pkg,
            sbn.id.toString(),
            sbn.postTime.toString(),
            title.orEmpty(),
            text.orEmpty(),
            bigText.orEmpty(),
        ).joinToString("|")
        if (fingerprint == Prefs.lastNotificationFingerprint(this)) return
        Prefs.setLastNotificationFingerprint(this, fingerprint)

        val amount = parsed.amountPaise
        val db = Db(this)
        try {
            val now = System.currentTimeMillis()
            if (parsed.failed) {
                if (amount != null) {
                    val pending = db.findNear(
                        amount,
                        now - 15 * 60_000,
                        now + 60_000,
                        PaymentStatus.PENDING,
                    )
                    if (pending != null) {
                        db.updateStatus(pending.clientId, PaymentStatus.FAILED)
                    }
                }
                return
            }

            if (amount == null) return

            val pending = db.findNear(
                amount,
                now - 15 * 60_000,
                now + 60_000,
                PaymentStatus.PENDING,
            )
            val payment: Payment
            if (pending != null) {
                db.updateStatus(pending.clientId, PaymentStatus.COMPLETED)
                payment = pending.copy(status = PaymentStatus.COMPLETED)
            } else {
                val recent = db.findNear(
                    amount,
                    now - 10_000,
                    now + 5_000,
                    PaymentStatus.COMPLETED,
                )
                if (recent != null) return

                payment = Payment(
                    clientId = UUID.randomUUID().toString(),
                    amountPaise = amount,
                    payee = parsed.payee ?: "Unknown",
                    purpose = "",
                    occurredAt = now,
                    status = PaymentStatus.COMPLETED,
                    source = PaymentApps.sourceFor(pkg),
                    synced = false,
                )
                db.insert(payment)
            }
            SyncManager.sync(this)
            handler.post { promptPurpose(payment) }
        } finally {
            db.close()
        }
    }

    private fun promptPurpose(payment: Payment) {
        if (payment.purpose.isNotBlank()) return
        if (!Settings.canDrawOverlays(this)) return

        val purposeOverlay = overlay ?: PurposeOverlay(this).also { overlay = it }
        purposeOverlay.show(
            amountPaise = payment.amountPaise,
            payee = payment.payee,
            onSave = { purpose -> savePurpose(payment.clientId, purpose) },
            onSkip = {},
        )
    }

    private fun savePurpose(clientId: String, purpose: String) {
        val db = Db(this)
        try {
            db.updatePurpose(clientId, purpose)
        } finally {
            db.close()
        }
        SyncManager.sync(this)
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        overlay?.hide()
        super.onDestroy()
    }
}
