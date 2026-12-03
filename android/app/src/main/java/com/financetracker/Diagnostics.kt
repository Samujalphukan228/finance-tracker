package com.financetracker

import android.content.Context
import android.os.Build
import android.provider.Settings
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/// Builds a small JSON report about the phone's state and uploads it to the
/// backend, so "the app is not recording" can be debugged without the user
/// copying text by hand. It contains notification text from the payment apps
/// (payee names) and payment rows, and goes only to the user's own backend.
object Diagnostics {

    fun notificationAccessEnabled(context: Context): Boolean {
        val enabled = Settings.Secure.getString(
            context.contentResolver,
            "enabled_notification_listeners",
        ) ?: return false
        return enabled.contains(context.packageName)
    }

    fun build(context: Context, db: Db): JSONObject {
        val now = System.currentTimeMillis()
        val recent = db.recent(10)
        return JSONObject().apply {
            put("version", versionName(context))
            put("sdk", Build.VERSION.SDK_INT)
            put("device", "${Build.MANUFACTURER} ${Build.MODEL}")
            put("reported_at", iso(now))
            put("notification_access", notificationAccessEnabled(context))
            put("listener_state", Prefs.listenerState(context))
            put("listener_since", iso(Prefs.listenerSince(context)))
            put("notifications_seen", Prefs.seenCount(context))
            put("callback_count", Prefs.callbackCount(context))
            put("last_callback_at", iso(Prefs.lastCallbackAt(context)))
            put("seen_packages", Prefs.seenPackages(context))
            put("shade_packages", Prefs.shadePackages(context))
            put("last_sync", Prefs.lastSync(context))
            put("last_parse", Prefs.lastParse(context))
            put("last_notification", Prefs.lastNotification(context).take(2000))
            put("recent_notifications", Prefs.recentNotifications(context))
            put("last_crash", Prefs.crash(context).take(1000))
            put("backend_url", Prefs.backendUrl(context))
            put("has_token", Prefs.token(context).isNotEmpty())
            put("total_payments", db.recent(500).size)
            put("unsynced_payments", db.unsynced().size)

            val rows = JSONArray()
            for (payment in recent) {
                rows.put(
                    JSONObject().apply {
                        put("amount_paise", payment.amountPaise)
                        put("payee", payment.payee)
                        put("purpose", payment.purpose)
                        put("status", payment.status)
                        put("source", payment.source)
                        put("synced", payment.synced)
                        put("at", iso(payment.occurredAt))
                    },
                )
            }
            put("recent_payments", rows)
        }
    }

    /// Fire-and-forget upload. Never throws: a failed report must not affect
    /// payment syncing.
    fun upload(context: Context, db: Db) {
        try {
            val report = build(context, db)
            ApiClient.postDiagnostics(context, report)
        } catch (_: Throwable) {
        }
    }

    private fun versionName(context: Context): String = try {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        info.versionName ?: "?"
    } catch (_: Exception) {
        "?"
    }

    private fun iso(millis: Long): String {
        if (millis <= 0) return ""
        return try {
            SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US).format(Date(millis))
        } catch (_: Exception) {
            ""
        }
    }
}
