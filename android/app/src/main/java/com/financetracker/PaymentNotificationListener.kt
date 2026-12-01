package com.financetracker

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import java.util.UUID

class PaymentNotificationListener : NotificationListenerService() {

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val sbn = sbn ?: return
        val pkg = sbn.packageName ?: return
        if (pkg !in PaymentAccessibilityService.TARGET_PACKAGES) return

        val extras = sbn.notification?.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()

        val parsed = PaymentParser.parseNotification(title, text, bigText) ?: return
        Prefs.setLastNotification(this, parsed.raw)
        if (!parsed.success && !parsed.failed) return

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
            if (pending != null) {
                db.updateStatus(pending.clientId, PaymentStatus.COMPLETED)
            } else {
                val recent = db.findNear(
                    amount,
                    now - 3 * 60_000,
                    now + 60_000,
                    PaymentStatus.COMPLETED,
                )
                if (recent == null) {
                    db.insert(
                        Payment(
                            clientId = UUID.randomUUID().toString(),
                            amountPaise = amount,
                            payee = parsed.payee ?: "Payment",
                            purpose = "",
                            occurredAt = now,
                            status = PaymentStatus.COMPLETED,
                            source = sourceFor(pkg),
                            synced = false,
                        ),
                    )
                }
            }
            SyncManager.sync(this)
        } finally {
            db.close()
        }
    }

    private fun sourceFor(pkg: String): String = when (pkg) {
        "com.google.android.apps.nbu.paisa.user" -> "gpay"
        "com.phonepe.app" -> "phonepe"
        "net.one97.paytm" -> "paytm"
        else -> "android"
    }
}
