package com.financetracker

import android.content.Context

object Prefs {
    private const val FILE = "finance_prefs"
    private const val KEY_BACKEND = "backend_url"
    private const val KEY_TOKEN = "device_token"
    private const val KEY_LAST_SCREEN = "last_screen"
    private const val KEY_LAST_NOTIFICATION = "last_notification"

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

    fun lastScreen(context: Context): String =
        sp(context).getString(KEY_LAST_SCREEN, "") ?: ""

    fun setLastScreen(context: Context, value: String) {
        sp(context).edit().putString(KEY_LAST_SCREEN, value.take(4000)).apply()
    }

    fun lastNotification(context: Context): String =
        sp(context).getString(KEY_LAST_NOTIFICATION, "") ?: ""

    fun setLastNotification(context: Context, value: String) {
        sp(context).edit().putString(KEY_LAST_NOTIFICATION, value.take(2000)).apply()
    }
}
