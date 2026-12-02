package com.financetracker

import android.content.Context

object Prefs {
    private const val FILE = "finance_prefs"
    private const val KEY_BACKEND = "backend_url"
    private const val KEY_TOKEN = "device_token"
    private const val KEY_LAST_NOTIFICATION = "last_notification"
    private const val KEY_LAST_NOTIFICATION_FP = "last_notification_fp"
    private const val KEY_LAST_SCREEN = "last_screen"
    private const val KEY_ACCESSIBILITY_PAUSED = "accessibility_paused"

    private fun sp(context: Context) =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun backendUrl(context: Context): String =
        sp(context).getString(KEY_BACKEND, "") ?: ""

    fun setBackendUrl(context: Context, value: String) {
        sp(context).edit().putString(KEY_BACKEND, value.trim()).apply()
    }

    fun token(context: Context): String =
        sp(context).getString(KEY_TOKEN, "") ?: ""

    fun setToken(context: Context, value: String) {
        sp(context).edit().putString(KEY_TOKEN, value.trim()).apply()
    }

    fun lastNotification(context: Context): String =
        sp(context).getString(KEY_LAST_NOTIFICATION, "") ?: ""

    fun setLastNotification(context: Context, value: String) {
        sp(context).edit().putString(KEY_LAST_NOTIFICATION, value.take(2000)).apply()
    }

    /// Identity of the last notification we processed. Payment apps repost the
    /// same notification several times; this lets us skip the repeats without
    /// ignoring a second payment of the same amount.
    fun lastNotificationFingerprint(context: Context): String =
        sp(context).getString(KEY_LAST_NOTIFICATION_FP, "") ?: ""

    fun setLastNotificationFingerprint(context: Context, value: String) {
        sp(context).edit().putString(KEY_LAST_NOTIFICATION_FP, value.take(500)).apply()
    }

    /// Text seen on the last payment-app screen the accessibility reader parsed.
    fun lastScreen(context: Context): String =
        sp(context).getString(KEY_LAST_SCREEN, "") ?: ""

    fun setLastScreen(context: Context, value: String) {
        sp(context).edit().putString(KEY_LAST_SCREEN, value.take(2000)).apply()
    }

    /// True while the payment-screen reader has switched itself off for a
    /// payment and is waiting to be turned back on.
    fun accessibilityPaused(context: Context): Boolean =
        sp(context).getBoolean(KEY_ACCESSIBILITY_PAUSED, false)

    fun setAccessibilityPaused(context: Context, value: Boolean) {
        sp(context).edit().putBoolean(KEY_ACCESSIBILITY_PAUSED, value).apply()
    }
}
