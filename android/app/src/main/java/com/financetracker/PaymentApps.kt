package com.financetracker

/// Payment apps whose confirmation notifications are watched.
object PaymentApps {
    val TARGET_PACKAGES = setOf(
        "com.google.android.apps.nbu.paisa.user", // Google Pay (India)
        "com.phonepe.app",                         // PhonePe
        "net.one97.paytm",                         // Paytm
    )

    fun sourceFor(pkg: String): String = when (pkg) {
        "com.google.android.apps.nbu.paisa.user" -> "gpay"
        "com.phonepe.app" -> "phonepe"
        "net.one97.paytm" -> "paytm"
        else -> "android"
    }
}
