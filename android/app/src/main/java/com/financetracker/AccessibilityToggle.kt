package com.financetracker

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings

/// Android lets an accessibility service switch *itself* off
/// (`disableSelf`) but not back on. Turning it back on needs
/// WRITE_SECURE_SETTINGS, granted once from a PC:
///
///     adb shell pm grant com.financetracker android.permission.WRITE_SECURE_SETTINGS
///
/// With that granted, the payment notification re-arms the reader
/// automatically after every payment. Without it the app still records the
/// payment, but the user has to toggle the service in Settings.
object AccessibilityToggle {

    fun isEnabled(context: Context): Boolean {
        val enabled = Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
        ) ?: return false
        val ours = component(context).flattenToString()
        return enabled.split(':').any { it.equals(ours, ignoreCase = true) }
    }

    fun canEnable(context: Context): Boolean =
        context.checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS) ==
            PackageManager.PERMISSION_GRANTED

    fun enable(context: Context): Boolean {
        if (isEnabled(context)) return true
        if (!canEnable(context)) return false
        return try {
            val resolver = context.contentResolver
            val ours = component(context).flattenToString()
            val current = Settings.Secure.getString(
                resolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            ).orEmpty()
            val services = current.split(':')
                .filter { it.isNotBlank() }
                .toMutableList()
            if (services.none { it.equals(ours, ignoreCase = true) }) {
                services.add(ours)
            }
            Settings.Secure.putString(
                resolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                services.joinToString(":"),
            )
            Settings.Secure.putInt(resolver, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
            isEnabled(context)
        } catch (_: SecurityException) {
            false
        }
    }

    private fun component(context: Context): ComponentName =
        ComponentName(context, PaymentAccessibilityService::class.java)
}
