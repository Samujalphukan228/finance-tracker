package com.financetracker

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat

/// Shows the purpose prompt from a foreground service.
///
/// Phones with aggressive battery managers (Realme/ColorOS, Xiaomi, Vivo)
/// freeze a background app right after it posts a notification and silently
/// drop that notification. A foreground service is exempt from freezing, so
/// the prompt survives and stays in the shade until it is answered.
///
/// The service keeps the prompt notification as its foreground notification,
/// then detaches it when it stops, so the prompt is still there afterwards.
class PurposePromptService : Service() {

    private val handler = Handler(Looper.getMainLooper())

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val clientId = intent?.getStringExtra(EXTRA_CLIENT_ID)
        if (clientId.isNullOrBlank()) {
            stopSelf()
            return START_NOT_STICKY
        }

        val payment = Payment(
            clientId = clientId,
            amountPaise = intent.getLongExtra(EXTRA_AMOUNT, 0L),
            payee = intent.getStringExtra(EXTRA_PAYEE).orEmpty(),
            purpose = "",
            occurredAt = System.currentTimeMillis(),
            status = PaymentStatus.COMPLETED,
            source = "prompt",
            synced = true,
        )

        try {
            ServiceCompat.startForeground(
                this,
                PurposeNotifications.notifyId(clientId),
                PurposeNotifications.buildPrompt(this, payment),
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                } else {
                    0
                },
            )
            val id = PurposeNotifications.notifyId(clientId)
            Prefs.setLastPrompt(
                this,
                "fgs started; allowed=${PurposeNotifications.notificationsAllowed(this)}; " +
                    "channelBlocked=${PurposeNotifications.channelBlocked(this)}; " +
                    PurposeNotifications.activeInfo(this, id),
            )
            // Some ROMs defer the foreground notification. Post it once more
            // shortly after, then record whether the system kept it.
            handler.postDelayed({
                try {
                    NotificationManagerCompat.from(this)
                        .notify(id, PurposeNotifications.buildPrompt(this, payment))
                } catch (_: Throwable) {
                }
                Prefs.setLastPrompt(
                    this,
                    "fgs; allowed=${PurposeNotifications.notificationsAllowed(this)}; " +
                        PurposeNotifications.activeInfo(this, id),
                )
            }, 2500)
        } catch (error: Throwable) {
            Prefs.setLastPrompt(
                this,
                "foreground failed: ${error.javaClass.simpleName}: ${error.message}",
            )
            stopSelf()
            return START_NOT_STICKY
        }

        handler.postDelayed({ stopSelf() }, KEEP_ALIVE_MS)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        try {
            // Detach instead of remove: the prompt must stay in the shade.
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_DETACH)
        } catch (_: Throwable) {
        }
        super.onDestroy()
    }

    companion object {
        private const val EXTRA_CLIENT_ID = "client_id"
        private const val EXTRA_AMOUNT = "amount"
        private const val EXTRA_PAYEE = "payee"
        private const val KEEP_ALIVE_MS = 3 * 60 * 1000L

        /// Returns false when the foreground service cannot be started, so the
        /// caller can fall back to a plain notification.
        fun start(context: Context, payment: Payment): Boolean {
            val intent = Intent(context, PurposePromptService::class.java).apply {
                putExtra(EXTRA_CLIENT_ID, payment.clientId)
                putExtra(EXTRA_AMOUNT, payment.amountPaise)
                putExtra(EXTRA_PAYEE, payment.payee)
            }
            return try {
                ContextCompat.startForegroundService(context, intent)
                true
            } catch (_: Throwable) {
                false
            }
        }

        fun stop(context: Context) {
            try {
                context.stopService(Intent(context, PurposePromptService::class.java))
            } catch (_: Throwable) {
            }
        }
    }
}
