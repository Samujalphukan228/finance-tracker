package com.financetracker

import android.content.Context

object Prefs {
    private const val FILE = "finance_prefs"
    private const val KEY_BACKEND = "backend_url"
    private const val KEY_TOKEN = "device_token"
    private const val KEY_LAST_NOTIFICATION = "last_notification"
    private const val KEY_LAST_NOTIFICATION_FP = "last_notification_fp"
    private const val KEY_LAST_PROMPT = "last_prompt"
    private const val KEY_CRASH = "last_crash"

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

    /// Outcome of the last attempt to show the purpose notification.
    fun lastPrompt(context: Context): String =
        sp(context).getString(KEY_LAST_PROMPT, "") ?: ""

    fun setLastPrompt(context: Context, value: String) {
        sp(context).edit().putString(KEY_LAST_PROMPT, value.take(300)).apply()
    }

    /// Stack trace of the last uncaught crash, for the debug section.
    fun crash(context: Context): String =
        sp(context).getString(KEY_CRASH, "") ?: ""

    fun setCrash(context: Context, value: String) {
        sp(context).edit().putString(KEY_CRASH, value).apply()
    }
}
