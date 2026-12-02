package com.financetracker

import android.app.Notification
import android.content.ComponentName
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import java.math.BigDecimal
import java.util.UUID

/// Watches payment confirmations, records them, and syncs them to the backend.
///
/// It only *reads* the payment app's notification: nothing is drawn over the
/// payment app and no notification is posted, so GPay/PhonePe/Paytm cannot
/// treat this app as a security risk. The purpose is entered in the app.
///
/// Every step is recorded in Prefs so the app can show where a payment stopped:
/// listener connected, notification seen, parser result.
class PaymentNotificationListener : NotificationListenerService() {

    override fun onListenerConnected() {
        super.onListenerConnected()
        Prefs.setListenerState(this, "connected", System.currentTimeMillis())
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        Prefs.setListenerState(this, "disconnected", System.currentTimeMillis())
        try {
            requestRebind(ComponentName(this, PaymentNotificationListener::class.java))
        } catch (_: Throwable) {
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val sbn = sbn ?: return
        val pkg = sbn.packageName ?: return

        // Proof that the listener is alive at all, even if the payment app
        // notification never arrives.
        Prefs.setSeenCount(this, Prefs.seenCount(this) + 1)

        if (pkg !in PaymentApps.TARGET_PACKAGES) return

        val extras = sbn.notification?.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()

        Prefs.setLastNotification(
            this,
            buildString {
                append(pkg)
                append("\ntitle: ")
                append(title.orEmpty())
                append("\ntext: ")
                append(text.orEmpty())
                if (!bigText.isNullOrBlank()) {
                    append("\nbig: ")
                    append(bigText)
                }
            },
        )

        val parsed = PaymentParser.parseNotification(title, text, bigText)
        if (parsed == null) {
            Prefs.setLastParse(this, "notification seen, but no amount recognised")
            return
        }
        if (parsed.amountPaise == null) {
            Prefs.setLastParse(this, "notification seen, no amount found")
            return
        }

        val amountText = BigDecimal(parsed.amountPaise).movePointLeft(2).toPlainString()
        Prefs.setLastParse(
            this,
            buildString {
                append("₹")
                append(amountText)
                append(" → ")
                append(parsed.payee ?: "unknown payee")
                append(" (")
                append(
                    when {
                        parsed.failed -> "failed"
                        parsed.success -> "success"
                        else -> "ignored"
                    },
                )
                append(")")
            },
        )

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
            // No prompt is posted here: the purpose is entered in the app, in
            // the "Needs a purpose" section at the top.
        } finally {
            db.close()
        }
    }
}
