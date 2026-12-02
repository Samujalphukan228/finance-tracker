package com.financetracker

import android.app.Application
import android.util.Log

/// Records the last crash locally so it can be read from the app's debug
/// section on phones where pulling a logcat is inconvenient.
class FinanceApp : Application() {

    override fun onCreate() {
        super.onCreate()
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                Prefs.setCrash(this, Log.getStackTraceString(error).take(4000))
            } catch (_: Throwable) {
            }
            previous?.uncaughtException(thread, error)
        }
    }
}
