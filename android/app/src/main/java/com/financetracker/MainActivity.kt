package com.financetracker

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import java.math.BigDecimal
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/// The whole app is the purpose editor: payments are recorded in the
/// background from the payment app's notification, then listed here until a
/// purpose is given. Nothing is posted outside the app.
class MainActivity : AppCompatActivity() {

    private lateinit var statusNotifications: TextView
    private lateinit var statusBattery: TextView
    private lateinit var statusBackend: TextView
    private lateinit var editBackend: EditText
    private lateinit var editToken: EditText
    private lateinit var editBalance: EditText
    private lateinit var lastScreen: TextView
    private lateinit var lastParsed: TextView
    private lateinit var lastCrash: TextView
    private lateinit var paymentsContainer: LinearLayout
    private lateinit var pendingContainer: LinearLayout
    private lateinit var db: Db

    private var lastPull = 0L

    private val timeFormat = SimpleDateFormat("dd MMM, HH:mm", Locale.getDefault())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        db = Db(this)

        statusNotifications = findViewById(R.id.statusNotifications)
        statusBattery = findViewById(R.id.statusBattery)
        statusBackend = findViewById(R.id.statusBackend)
        editBackend = findViewById(R.id.editBackend)
        editToken = findViewById(R.id.editToken)
        editBalance = findViewById(R.id.editBalance)
        lastScreen = findViewById(R.id.lastScreen)
        lastParsed = findViewById(R.id.lastParsed)
        lastCrash = findViewById(R.id.lastCrash)
        paymentsContainer = findViewById(R.id.paymentsContainer)
        pendingContainer = findViewById(R.id.pendingContainer)

        editBackend.setText(Prefs.backendUrl(this))
        editToken.setText(Prefs.token(this))

        findViewById<Button>(R.id.btnNotifications).setOnClickListener {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
        findViewById<Button>(R.id.btnBattery).setOnClickListener {
            requestBatteryExemption()
        }
        findViewById<Button>(R.id.btnSaveConfig).setOnClickListener {
            Prefs.setBackendUrl(this, editBackend.text.toString())
            Prefs.setToken(this, editToken.text.toString())
            val saved = Prefs.backendUrl(this)
            if (saved.isNotEmpty() && !saved.contains("/api/v1")) {
                toast("Saved — but the URL should end with /api/v1")
            } else {
                toast("Saved")
            }
            pullFromBackend(showResult = true)
        }
        findViewById<Button>(R.id.btnTestBackend).setOnClickListener {
            toast("Testing…")
            pullFromBackend(showResult = true)
        }
        findViewById<Button>(R.id.btnSync).setOnClickListener {
            toast("Syncing…")
            pullFromBackend(showResult = true)
        }
        findViewById<Button>(R.id.btnSetBalance).setOnClickListener {
            val amount = editBalance.text.toString().trim()
            if (amount.isEmpty()) {
                toast("Enter a balance first")
                return@setOnClickListener
            }
            toast("Saving…")
            Thread {
                val ok = ApiClient.setWallet(this, amount)
                runOnUiThread {
                    toast(if (ok) "Wallet set to ₹$amount" else "Failed — check backend URL")
                    if (ok) editBalance.setText("")
                }
            }.start()
        }
    }

    override fun onResume() {
        super.onResume()
        rebindNotificationListener()
        PaymentNotificationListener.scanNow()
        refresh()
        // Pull the backend's history on open, so a fresh install still shows
        // everything. Throttled because onResume also fires after dialogs.
        val now = System.currentTimeMillis()
        if (now - lastPull > 10_000) {
            lastPull = now
            pullFromBackend(showResult = false)
        }
    }

    private fun pullFromBackend(showResult: Boolean) {
        Thread {
            val reached = SyncManager.syncBlocking(this)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                refresh()
                if (showResult) {
                    val detail = Prefs.lastSync(this)
                    toast(if (reached) "Synced — $detail" else "Failed — $detail")
                }
            }
        }.start()
    }

    /// Ask Android to reconnect the listener if the system dropped it while the
    /// phone was asleep. Harmless when it is already connected.
    private fun rebindNotificationListener() {
        try {
            android.service.notification.NotificationListenerService.requestRebind(
                android.content.ComponentName(this, PaymentNotificationListener::class.java),
            )
        } catch (_: Throwable) {
        }
    }

    private fun refresh() {
        db.expirePending(System.currentTimeMillis() - 60 * 60 * 1000)
        val listenerState = Prefs.listenerState(this)
        val listenerSince = Prefs.listenerSince(this)
        val sinceText = if (listenerSince > 0) {
            SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(listenerSince))
        } else {
            "—"
        }
        statusNotifications.text = buildString {
            append("Payment notification access: ")
            append(if (isNotificationListenerEnabled()) "ON" else "OFF")
            append("\nListener: ")
            append(
                when (listenerState) {
                    "connected" -> "connected since $sinceText"
                    "disconnected" -> "disconnected at $sinceText (reconnecting…)"
                    else -> "not connected yet"
                },
            )
            append("\nLive notifications received: ")
            append(Prefs.callbackCount(this@MainActivity))
            val lastCallback = Prefs.lastCallbackAt(this@MainActivity)
            if (lastCallback > 0) {
                append(" (last ")
                append(
                    SimpleDateFormat("HH:mm:ss", Locale.getDefault())
                        .format(Date(lastCallback)),
                )
                append(")")
            }
        }
        statusBattery.text =
            "Battery unrestricted: " + if (isBatteryExempt()) "ON" else "OFF"
        statusBackend.text = "Backend: " + Prefs.lastSync(this).ifBlank {
            "not contacted yet"
        }

        val notification = Prefs.lastNotification(this)
        lastScreen.text = if (notification.isBlank()) {
            "No notification from GPay / PhonePe / Paytm seen yet."
        } else {
            notification
        }

        lastParsed.text = "Parser: " + Prefs.lastParse(this).ifBlank {
            "no payment notification parsed yet"
        }

        lastCrash.text = Prefs.crash(this).ifBlank { "No crash recorded." }

        renderPendingPurposes()
        renderPayments()
    }

    /// Payments waiting for a purpose, at the very top of the app. This is the
    /// only place a purpose is asked for, so it always works.
    private fun renderPendingPurposes() {
        pendingContainer.removeAllViews()
        val pending = db.recent(50).filter {
            it.purpose.isBlank() && it.status == PaymentStatus.COMPLETED
        }
        if (pending.isEmpty()) {
            pendingContainer.visibility = android.view.View.GONE
            return
        }
        pendingContainer.visibility = android.view.View.VISIBLE

        pendingContainer.addView(
            TextView(this).apply {
                text = if (pending.size == 1) {
                    "Needs a purpose (1)"
                } else {
                    "Needs a purpose (${pending.size})"
                }
                textSize = 18f
                setTextColor(0xFF101828.toInt())
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setPadding(0, 20, 0, 4)
            },
        )

        for (payment in pending.take(10)) {
            val amount = BigDecimal(payment.amountPaise).movePointLeft(2).toPlainString()
            pendingContainer.addView(
                TextView(this).apply {
                    text = "₹$amount to ${payment.payee}  •  " +
                        timeFormat.format(Date(payment.occurredAt))
                    textSize = 14f
                    setTextColor(0xFF344054.toInt())
                    setPadding(0, 10, 0, 2)
                },
            )

            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, 0, 0, 8)
            }
            for (label in listOf("Food", "Travel", "Bills")) {
                row.addView(
                    Button(this).apply {
                        text = label
                        isAllCaps = false
                        layoutParams = LinearLayout.LayoutParams(
                            0,
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                            1f,
                        )
                        setOnClickListener { savePurpose(payment, label) }
                    },
                )
            }
            row.addView(
                Button(this).apply {
                    text = "Other…"
                    isAllCaps = false
                    layoutParams = LinearLayout.LayoutParams(
                        0,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        1f,
                    )
                    setOnClickListener { editPurpose(payment) }
                },
            )
            pendingContainer.addView(row)
        }

        if (pending.size > 10) {
            pendingContainer.addView(
                TextView(this).apply {
                    text = "+${pending.size - 10} more in Recent payments below"
                    textSize = 12f
                    setTextColor(0xFF667085.toInt())
                    setPadding(0, 4, 0, 0)
                },
            )
        }

        pendingContainer.addView(
            TextView(this).apply {
                text = ""
                setPadding(0, 0, 0, 8)
            },
        )
    }

    private fun savePurpose(payment: Payment, purpose: String) {
        db.updatePurpose(payment.clientId, purpose)
        SyncManager.sync(this)
        toast("Saved: $purpose")
        refresh()
    }

    private fun renderPayments() {
        paymentsContainer.removeAllViews()
        val payments = db.recent(50)
        if (payments.isEmpty()) {
            paymentsContainer.addView(
                TextView(this).apply {
                    text = "No payments yet. Pay with GPay / PhonePe / Paytm and the payment appears here."
                    setPadding(0, 12, 0, 12)
                    setTextColor(0xFF667085.toInt())
                },
            )
            return
        }

        for (payment in payments) {
            val amount = BigDecimal(payment.amountPaise)
                .movePointLeft(2)
                .toPlainString()
            val line1 = "₹$amount  •  ${payment.payee}"
            val line2 = buildString {
                append(if (payment.purpose.isBlank()) "(no purpose)" else payment.purpose)
                append("  •  ")
                append(payment.status)
                append("  •  ")
                append(timeFormat.format(Date(payment.occurredAt)))
                if (!payment.synced) append("  •  not synced")
            }
            val view = TextView(this).apply {
                text = "$line1\n$line2"
                textSize = 14f
                setPadding(0, 12, 0, 12)
                setTextColor(0xFF101828.toInt())
                setOnClickListener { editPurpose(payment) }
            }
            paymentsContainer.addView(view)
        }
    }

    private fun editPurpose(payment: Payment) {
        val amount = BigDecimal(payment.amountPaise)
            .movePointLeft(2)
            .toPlainString()
        val input = EditText(this).apply {
            setText(payment.purpose)
            hint = "Purpose"
            inputType = InputType.TYPE_CLASS_TEXT
            setSelection(text.length)
        }
        AlertDialog.Builder(this)
            .setTitle("Purpose for ₹$amount to ${payment.payee}")
            .setView(input)
            .setPositiveButton("Save") { _, _ ->
                db.updatePurpose(payment.clientId, input.text.toString().trim())
                SyncManager.sync(this)
                refresh()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun requestBatteryExemption() {
        val power = getSystemService(Context.POWER_SERVICE) as PowerManager
        if (power.isIgnoringBatteryOptimizations(packageName)) {
            toast("Already unrestricted")
            return
        }
        try {
            startActivity(
                Intent(
                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:$packageName"),
                ),
            )
        } catch (_: Exception) {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }

    private fun isNotificationListenerEnabled(): Boolean {
        val enabled = Settings.Secure.getString(
            contentResolver,
            "enabled_notification_listeners",
        ) ?: return false
        return enabled.contains(packageName)
    }

    private fun isBatteryExempt(): Boolean {
        val power = getSystemService(Context.POWER_SERVICE) as PowerManager
        return power.isIgnoringBatteryOptimizations(packageName)
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    override fun onDestroy() {
        db.close()
        super.onDestroy()
    }
}
