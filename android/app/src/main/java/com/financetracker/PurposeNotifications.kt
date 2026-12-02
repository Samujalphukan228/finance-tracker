package com.financetracker

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.RemoteInput
import java.math.BigDecimal
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/// Asks for the payment purpose with a notification instead of an overlay.
/// Notifications never touch the payment app, so GPay/PhonePe/Paytm cannot
/// block a payment because of them, and they work even if the app is closed.
object PurposeNotifications {

    const val CHANNEL_ID = "purpose"
    const val EXTRA_CLIENT_ID = "client_id"
    const val EXTRA_PURPOSE = "purpose"
    const val EXTRA_REPLY = "reply"
    const val ACTION_CHIP = "com.financetracker.action.PURPOSE_CHIP"
    const val ACTION_REPLY = "com.financetracker.action.PURPOSE_REPLY"

    fun createChannel(context: Context) {
        val manager =
            context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Payment purpose",
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = "Asks what a payment was for"
            setShowBadge(true)
        }
        manager.createNotificationChannel(channel)
    }

    fun notifyId(clientId: String): Int = (clientId.hashCode() and 0x7fffffff).coerceAtLeast(1)

    /// Whether the system actually holds our notification right now. Some OEMs
    /// accept a notification, report success, and still keep it out of the
    /// shade; this tells the two cases apart.
    fun activeInfo(context: Context, id: Int): String {
        return try {
            val manager =
                context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val active = manager.activeNotifications
            val found = active.any { it.id == id }
            "in shade: ${if (found) "YES" else "NO"} (${active.size} active)"
        } catch (error: Throwable) {
            "in shade: unknown (${error.javaClass.simpleName})"
        }
    }

    fun notificationsAllowed(context: Context): Boolean =
        NotificationManagerCompat.from(context).areNotificationsEnabled()

    fun channelBlocked(context: Context): Boolean {
        val manager =
            context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = manager.getNotificationChannel(CHANNEL_ID) ?: return false
        return channel.importance == NotificationManager.IMPORTANCE_NONE
    }

    /// Posts the purpose prompt. The prompt is shown from a foreground service
    /// so that phones which freeze or silence background apps cannot drop it;
    /// if the service cannot start (older Android / blocked), it falls back to
    /// a plain notification.
    fun show(context: Context, payment: Payment) {
        createChannel(context)
        if (!notificationsAllowed(context)) {
            Prefs.setLastPrompt(context, "skipped: notifications are OFF for this app")
            return
        }
        if (channelBlocked(context)) {
            Prefs.setLastPrompt(context, "skipped: \"Payment purpose\" channel is blocked")
            return
        }
        try {
            if (PurposePromptService.start(context, payment)) {
                Prefs.setLastPrompt(context, "foreground prompt starting ${time()}")
                return
            }
        } catch (error: Throwable) {
            Prefs.setLastPrompt(
                context,
                "service failed: ${error.javaClass.simpleName}: ${error.message}",
            )
        }
        showDirect(context, payment)
    }

    private fun showDirect(context: Context, payment: Payment) {
        try {
            showInner(context, payment)
        } catch (error: Throwable) {
            Prefs.setLastPrompt(
                context,
                "crash: ${error.javaClass.simpleName}: ${error.message}",
            )
            Prefs.setCrash(context, Log.getStackTraceString(error).take(4000))
        }
    }

    private fun showInner(context: Context, payment: Payment) {
        val manager = NotificationManagerCompat.from(context)
        if (!manager.areNotificationsEnabled()) {
            Prefs.setLastPrompt(context, "skipped: notifications are OFF for this app")
            return
        }
        createChannel(context)
        if (channelBlocked(context)) {
            Prefs.setLastPrompt(context, "skipped: \"Payment purpose\" channel is blocked")
            return
        }

        try {
            val id = notifyId(payment.clientId)
            manager.notify(id, buildPrompt(context, payment))
            Prefs.setLastPrompt(context, "posted ${time()}, ${activeInfo(context, id)}")
        } catch (e: SecurityException) {
            Prefs.setLastPrompt(context, "error: ${e.message ?: "not allowed"}")
        }
    }

    /// Builds the "what was this for?" notification: inline reply plus quick
    /// chips, opening the app when the body is tapped.
    fun buildPrompt(context: Context, payment: Payment): android.app.Notification {
        createChannel(context)
        val amount = BigDecimal(payment.amountPaise).movePointLeft(2).toPlainString()
        val target = if (payment.payee.isBlank()) "" else " to ${payment.payee}"

        val replyIntent = Intent(context, PurposeReceiver::class.java).apply {
            action = ACTION_REPLY
            putExtra(EXTRA_CLIENT_ID, payment.clientId)
        }
        val replyPending = PendingIntent.getBroadcast(
            context,
            payment.clientId.hashCode(),
            replyIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
        )
        val remoteInput = RemoteInput.Builder(EXTRA_REPLY)
            .setLabel("Purpose (e.g. groceries)")
            .build()
        val replyAction = NotificationCompat.Action.Builder(
            R.drawable.ic_notification,
            "Type purpose",
            replyPending,
        )
            .addRemoteInput(remoteInput)
            .setAllowGeneratedReplies(true)
            .build()

        val open = PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        return NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("₹$amount$target")
            .setContentText("What was this payment for?")
            .setStyle(
                NotificationCompat.BigTextStyle()
                    .bigText("What was this payment for? Tap Type purpose, or pick one below."),
            )
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setAutoCancel(true)
            .setOngoing(true)
            .setOnlyAlertOnce(false)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(open)
            .addAction(replyAction)
            .addAction(chip(context, payment.clientId, "Food"))
            .addAction(chip(context, payment.clientId, "Bills"))
            .build()
    }

    private fun chip(context: Context, clientId: String, label: String): NotificationCompat.Action {
        val intent = Intent(context, PurposeReceiver::class.java).apply {
            action = ACTION_CHIP
            putExtra(EXTRA_CLIENT_ID, clientId)
            putExtra(EXTRA_PURPOSE, label)
        }
        val pending = PendingIntent.getBroadcast(
            context,
            (clientId + label).hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Action.Builder(0, label, pending).build()
    }

    /// Replaces the ask with a confirmation. RemoteInput needs the notification
    /// to be updated after a reply, otherwise the shade keeps a spinner.
    fun showSaved(context: Context, payment: Payment, purpose: String) {
        createChannel(context)
        val amount = BigDecimal(payment.amountPaise).movePointLeft(2).toPlainString()
        val target = if (payment.payee.isBlank()) "" else " to ${payment.payee}"
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("₹$amount$target")
            .setContentText(
                if (purpose.isBlank()) "Saved without a purpose" else "Saved: $purpose",
            )
            .setAutoCancel(true)
            .build()
        try {
            NotificationManagerCompat.from(context)
                .notify(notifyId(payment.clientId), notification)
        } catch (_: SecurityException) {
        }
    }

    fun cancel(context: Context, clientId: String) {
        NotificationManagerCompat.from(context).cancel(notifyId(clientId))
    }

    private fun time(): String =
        SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
}
