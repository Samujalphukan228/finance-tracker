package com.financetracker

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

object Prefs {
    private const val FILE = "finance_prefs"
    private const val KEY_BACKEND = "backend_url"
    private const val KEY_TOKEN = "device_token"
    private const val KEY_LAST_NOTIFICATION = "last_notification"
    private const val KEY_LAST_NOTIFICATION_FP = "last_notification_fp"
    private const val KEY_CRASH = "last_crash"
    private const val KEY_LAST_SYNC = "last_sync"
    private const val KEY_LAST_PARSE = "last_parse"
    private const val KEY_LISTENER_STATE = "listener_state"
    private const val KEY_LISTENER_SINCE = "listener_since"
    private const val KEY_SEEN_COUNT = "seen_count"
    private const val KEY_CALLBACK_COUNT = "callback_count"
    private const val KEY_LAST_CALLBACK_AT = "last_callback_at"
    private const val KEY_RECENT_NOTIFICATIONS = "recent_notifications"
    private const val KEY_SEEN_PACKAGES = "seen_packages"
    private const val KEY_SHADE_PACKAGES = "shade_packages"

    private fun sp(context: Context) =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun backendUrl(context: Context): String =
        normalizeUrl(sp(context).getString(KEY_BACKEND, "") ?: "")

    fun setBackendUrl(context: Context, value: String) {
        sp(context).edit().putString(KEY_BACKEND, normalizeUrl(value)).apply()
    }

    /// Accepts "host/api/v1" and adds the scheme, so a URL pasted without
    /// https:// still works. Local addresses get http, everything else https.
    private fun normalizeUrl(value: String): String {
        var url = value.trim()
        if (url.isEmpty()) return ""
        if (!url.startsWith("http://", ignoreCase = true) &&
            !url.startsWith("https://", ignoreCase = true)
        ) {
            val host = url.substringBefore('/')
            val local = host.startsWith("localhost", ignoreCase = true) ||
                host.firstOrNull()?.isDigit() == true
            url = (if (local) "http://" else "https://") + url
        }
        return url.trimEnd('/')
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

    /// Stack trace of the last uncaught crash, for the debug section.
    fun crash(context: Context): String =
        sp(context).getString(KEY_CRASH, "") ?: ""

    fun setCrash(context: Context, value: String) {
        sp(context).edit().putString(KEY_CRASH, value).apply()
    }

    /// Result of the last backend download attempt, shown in the app.
    fun lastSync(context: Context): String =
        sp(context).getString(KEY_LAST_SYNC, "") ?: ""

    fun setLastSync(context: Context, value: String) {
        sp(context).edit().putString(KEY_LAST_SYNC, value.take(500)).apply()
    }

    /// Result of the last payment-notification parse, shown in the app.
    fun lastParse(context: Context): String =
        sp(context).getString(KEY_LAST_PARSE, "") ?: ""

    fun setLastParse(context: Context, value: String) {
        sp(context).edit().putString(KEY_LAST_PARSE, value.take(300)).apply()
    }

    fun listenerState(context: Context): String =
        sp(context).getString(KEY_LISTENER_STATE, "") ?: ""

    fun listenerSince(context: Context): Long =
        sp(context).getLong(KEY_LISTENER_SINCE, 0L)

    fun setListenerState(context: Context, state: String, at: Long) {
        sp(context).edit()
            .putString(KEY_LISTENER_STATE, state)
            .putLong(KEY_LISTENER_SINCE, at)
            .apply()
    }

    /// Number of notifications seen since the listener connected. Proves the
    /// listener is alive even when no payment notification arrives.
    fun seenCount(context: Context): Int = sp(context).getInt(KEY_SEEN_COUNT, 0)

    fun setSeenCount(context: Context, value: Int) {
        sp(context).edit().putInt(KEY_SEEN_COUNT, value).apply()
    }

    /// How many notification callbacks the listener has received, and when the
    /// last one arrived. Distinguishes "callback never fired" from "callback
    /// fired but the app ignored it".
    fun callbackCount(context: Context): Int = sp(context).getInt(KEY_CALLBACK_COUNT, 0)

    fun setCallbackCount(context: Context, value: Int) {
        sp(context).edit().putInt(KEY_CALLBACK_COUNT, value).apply()
    }

    fun lastCallbackAt(context: Context): Long = sp(context).getLong(KEY_LAST_CALLBACK_AT, 0L)

    fun setLastCallbackAt(context: Context, value: Long) {
        sp(context).edit().putLong(KEY_LAST_CALLBACK_AT, value).apply()
    }

    /// The last few notifications received from a payment app, newest first.
    /// Kept so the diagnostics report shows the raw text even when several
    /// notifications arrive in a row. A notification that is still in the shade
    /// is seen on every scan; `post_time` keeps it from being added twice.
    fun recentNotifications(context: Context): JSONArray = try {
        JSONArray(sp(context).getString(KEY_RECENT_NOTIFICATIONS, "[]") ?: "[]")
    } catch (_: Exception) {
        JSONArray()
    }

    fun addRecentNotification(context: Context, entry: JSONObject) {
        val current = recentNotifications(context)
        val next = JSONArray().put(entry)
        val packageName = entry.optString("package")
        val postTime = entry.optLong("post_time", 0L)
        for (index in 0 until current.length()) {
            val existing = current.optJSONObject(index) ?: continue
            val duplicate = postTime > 0 &&
                existing.optLong("post_time", -1L) == postTime &&
                existing.optString("package") == packageName
            if (duplicate) continue
            if (next.length() >= 5) continue
            next.put(existing)
        }
        sp(context).edit()
            .putString(KEY_RECENT_NOTIFICATIONS, next.toString())
            .apply()
    }

    /// Notifications received by the listener, counted per app (package name
    /// only). Shows whether the listener receives live callbacks at all and from
    /// which apps, without storing any other app's text.
    fun seenPackages(context: Context): JSONObject = try {
        JSONObject(sp(context).getString(KEY_SEEN_PACKAGES, "{}") ?: "{}")
    } catch (_: Exception) {
        JSONObject()
    }

    fun recordSeenPackage(context: Context, packageName: String) {
        val counts = seenPackages(context)
        counts.put(packageName, counts.optInt(packageName, 0) + 1)
        sp(context).edit().putString(KEY_SEEN_PACKAGES, counts.toString()).apply()
    }

    /// Packages of the notifications found in the shade on the last scan.
    fun shadePackages(context: Context): JSONObject = try {
        JSONObject(sp(context).getString(KEY_SHADE_PACKAGES, "{}") ?: "{}")
    } catch (_: Exception) {
        JSONObject()
    }

    fun setShadePackages(context: Context, value: JSONObject) {
        sp(context).edit().putString(KEY_SHADE_PACKAGES, value.toString()).apply()
    }
}
