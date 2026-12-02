package com.financetracker

import android.app.Notification
import android.os.Handler
import android.os.Looper
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import java.util.UUID

/// Watches payment confirmations and asks for the purpose with a notification.
///
/// Notifications live outside the payment app, so GPay/PhonePe/Paytm cannot
/// treat this app as a security risk, and the prompt works even if the app is
/// closed. No accessibility service is used anywhere.
class PaymentNotificationListener : NotificationListenerService() {

    private val handler = Handler(Looper.getMainLooper())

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

            // A row saved by an older build before the payment still counts.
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
            if (payment.purpose.isBlank()) {
                // Post synchronously: on aggressive OEMs the service can be
                // frozen the moment onNotificationPosted returns.
                PurposeNotifications.show(this, payment)
            }
        } finally {
            db.close()
        }
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
}
