package com.financetracker

import android.app.Notification
import android.content.ComponentName
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import org.json.JSONObject
import java.math.BigDecimal
import java.util.UUID

/// Watches payment confirmations, records them, and syncs them to the backend.
///
/// It only *reads* the payment app's notification: nothing is drawn over the
/// payment app and no notification is posted, so GPay/PhonePe/Paytm cannot
/// treat this app as a security risk. The purpose is entered in the app.
///
/// Every step is recorded in Prefs so the app can show where a payment stopped:
/// listener connected, notification seen, parser result. The last few
/// notifications from a payment app are kept and uploaded with the diagnostics
/// report, so the raw text is available even if the parser rejected it.
class PaymentNotificationListener : NotificationListenerService() {

    override fun onCreate() {
        super.onCreate()
        instance = this
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        instance = this
        Prefs.setListenerState(this, "connected", System.currentTimeMillis())
        // A payment may have arrived while Android had not bound us yet (the
        // notification listener is dropped when the app is killed). Scan what
        // is still in the shade so those payments are not lost.
        scanActive()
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
        Prefs.setSeenCount(this, Prefs.seenCount(this) + 1)
        handle(sbn)
    }

    /// Processes the notifications currently shown by the system. Used when the
    /// listener reconnects and when the app is opened, so a payment whose
    /// callback was missed is still recorded as long as its notification is
    /// still in the shade.
    fun scanActive() {
        val active = try {
            activeNotifications
        } catch (_: Throwable) {
            null
        } ?: return
        for (sbn in active) {
            try {
                handle(sbn)
            } catch (_: Throwable) {
            }
        }
    }

    private fun handle(sbn: StatusBarNotification) {
        val pkg = sbn.packageName ?: return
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
        val verdict = when {
            parsed == null -> "notification seen, but no amount recognised"
            parsed.amountPaise == null -> "notification seen, no amount found"
            else -> buildString {
                append("₹")
                append(BigDecimal(parsed.amountPaise).movePointLeft(2).toPlainString())
                append(" → ")
                append(parsed.payee ?: "unknown payee")
                append(
                    when {
                        parsed.failed -> " (failed)"
                        parsed.success -> " (success)"
                        else -> " (ignored)"
                    },
                )
            }
        }
        Prefs.setLastParse(this, verdict)
        Prefs.addRecentNotification(
            this,
            JSONObject().apply {
                put("at", System.currentTimeMillis())
                put("package", pkg)
                put("title", title.orEmpty().take(300))
                put("text", text.orEmpty().take(500))
                put("big", bigText.orEmpty().take(500))
                put("verdict", verdict)
            },
        )

        if (parsed == null || parsed.amountPaise == null) return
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
                val pending = db.findNear(
                    amount,
                    now - 15 * 60_000,
                    now + 60_000,
                    PaymentStatus.PENDING,
                )
                if (pending != null) {
                    db.updateStatus(pending.clientId, PaymentStatus.FAILED)
                }
                return
            }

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

    companion object {
        /// Set while the system has us bound, so the app can ask for a scan when
        /// it is opened without waiting for a rebind.
        @Volatile
        private var instance: PaymentNotificationListener? = null

        fun scanNow() {
            try {
                instance?.scanActive()
            } catch (_: Throwable) {
            }
        }
    }
}
