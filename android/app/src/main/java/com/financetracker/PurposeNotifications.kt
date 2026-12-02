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

    fun notifyId(clientId: String): Int = clientId.hashCode()

    fun channelBlocked(context: Context): Boolean {
        val manager =
            context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = manager.getNotificationChannel(CHANNEL_ID) ?: return false
        return channel.importance == NotificationManager.IMPORTANCE_NONE
    }

    fun show(context: Context, payment: Payment) {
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

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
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
            .setContentIntent(open)
            .addAction(replyAction)
            .addAction(chip(context, payment.clientId, "Food"))
            .addAction(chip(context, payment.clientId, "Bills"))
            .build()

        try {
            manager.notify(notifyId(payment.clientId), notification)
            val time = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault())
                .format(java.util.Date())
            Prefs.setLastPrompt(context, "posted $time")
        } catch (e: SecurityException) {
            Prefs.setLastPrompt(context, "error: ${e.message ?: "not allowed"}")
        }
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
}
