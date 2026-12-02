package com.financetracker

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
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
import androidx.core.app.NotificationManagerCompat
import java.math.BigDecimal
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var statusNotifications: TextView
    private lateinit var statusAppNotifications: TextView
    private lateinit var statusBattery: TextView
    private lateinit var editBackend: EditText
    private lateinit var editToken: EditText
    private lateinit var editBalance: EditText
    private lateinit var lastScreen: TextView
    private lateinit var lastParsed: TextView
    private lateinit var lastPrompt: TextView
    private lateinit var lastCrash: TextView
    private lateinit var paymentsContainer: LinearLayout
    private lateinit var pendingContainer: LinearLayout
    private lateinit var db: Db

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        db = Db(this)
        PurposeNotifications.createChannel(this)

        statusNotifications = findViewById(R.id.statusNotifications)
        statusAppNotifications = findViewById(R.id.statusAppNotifications)
        statusBattery = findViewById(R.id.statusBattery)
        editBackend = findViewById(R.id.editBackend)
        editToken = findViewById(R.id.editToken)
        editBalance = findViewById(R.id.editBalance)
        lastScreen = findViewById(R.id.lastScreen)
        lastParsed = findViewById(R.id.lastParsed)
        lastPrompt = findViewById(R.id.lastPrompt)
        lastCrash = findViewById(R.id.lastCrash)
        paymentsContainer = findViewById(R.id.paymentsContainer)
        pendingContainer = findViewById(R.id.pendingContainer)

        editBackend.setText(Prefs.backendUrl(this))
        editToken.setText(Prefs.token(this))

        findViewById<Button>(R.id.btnNotifications).setOnClickListener {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
        findViewById<Button>(R.id.btnAppNotifications).setOnClickListener {
            requestAppNotificationPermission()
        }
        findViewById<Button>(R.id.btnTestPurpose).setOnClickListener {
            val fake = Payment(
                clientId = "test-${System.currentTimeMillis()}",
                amountPaise = 100,
                payee = "Test Shop",
                purpose = "",
                occurredAt = System.currentTimeMillis(),
                status = PaymentStatus.COMPLETED,
                source = "test",
                synced = true,
            )
            PurposeNotifications.show(this, fake)
            toast("Test purpose notification sent")
            paymentsContainer.postDelayed({ refresh() }, 800)
        }
        findViewById<Button>(R.id.btnBattery).setOnClickListener {
            requestBatteryExemption()
        }
        findViewById<Button>(R.id.btnSaveConfig).setOnClickListener {
            Prefs.setBackendUrl(this, editBackend.text.toString())
            Prefs.setToken(this, editToken.text.toString())
            toast("Saved")
        }
        findViewById<Button>(R.id.btnSync).setOnClickListener {
            SyncManager.sync(this)
            toast("Syncing…")
            paymentsContainer.postDelayed({ refresh() }, 1500)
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
        refresh()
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
        statusNotifications.text =
            "Payment notification access: " +
            if (isNotificationListenerEnabled()) "ON" else "OFF"
        statusAppNotifications.text = buildString {
            append("App notifications: ")
            append(
                if (NotificationManagerCompat.from(this@MainActivity)
                        .areNotificationsEnabled()
                ) {
                    "ON"
                } else {
                    "OFF — purpose prompts cannot appear"
                },
            )
            append("\nPurpose channel: ")
            append(
                when {
                    PurposeNotifications.channelBlocked(this@MainActivity) -> "BLOCKED"
                    else -> "ON"
                },
            )
            append("\nActive notifications: ")
            append(
                try {
                    val manager = getSystemService(Context.NOTIFICATION_SERVICE)
                        as android.app.NotificationManager
                    manager.activeNotifications.size.toString()
                } catch (_: Throwable) {
                    "unknown"
                },
            )
        }
        statusBattery.text =
            "Battery unrestricted: " + if (isBatteryExempt()) "ON" else "OFF"

        val notification = Prefs.lastNotification(this)
        lastScreen.text = if (notification.isBlank()) {
            "No payment notification captured yet."
        } else {
            notification
        }

        val parsed = PaymentParser.parseNotification(notification, null, null)
        lastParsed.text = when {
            notification.isBlank() -> "Parser: waiting for a payment notification."
            parsed == null -> "Parser: no payment notification captured yet."
            parsed.amountPaise == null -> "Parser: notification seen, no amount recognised."
            else -> {
                val amount = BigDecimal(parsed.amountPaise)
                    .movePointLeft(2)
                    .toPlainString()
                val state = when {
                    parsed.failed -> "failed"
                    parsed.success -> "success"
                    else -> "ignored"
                }
                "Parser: ₹$amount → ${parsed.payee ?: "unknown payee"} ($state)"
            }
        }

        lastPrompt.text = "Purpose prompt: " + Prefs.lastPrompt(this).ifBlank {
            "not attempted yet"
        }

        lastCrash.text = Prefs.crash(this).ifBlank { "No crash recorded." }

        renderPendingPurposes()
        renderPayments()
    }

    /// Always-available fallback: payments still missing a purpose are listed
    /// at the top of the app with one-tap chips, so a purpose can never be lost
    /// even if the phone hides the notification.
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
                    "1 payment needs a purpose"
                } else {
                    "${pending.size} payments need a purpose"
                }
                textSize = 16f
                setTextColor(0xFF101828.toInt())
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setPadding(0, 16, 0, 4)
            },
        )
        for (payment in pending.take(5)) {
            val amount = BigDecimal(payment.amountPaise).movePointLeft(2).toPlainString()
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, 8, 0, 8)
            }
            card.addView(
                TextView(this).apply {
                    text = "₹$amount to ${payment.payee} — what was this for?"
                    textSize = 14f
                    setTextColor(0xFF344054.toInt())
                },
            )
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            for (label in listOf("Food", "Travel", "Bills")) {
                row.addView(
                    Button(this).apply {
                        text = label
                        isAllCaps = false
                        setOnClickListener {
                            db.updatePurpose(payment.clientId, label)
                            SyncManager.sync(this@MainActivity)
                            toast("Saved: $label")
                            refresh()
                        }
                    },
                )
            }
            row.addView(
                Button(this).apply {
                    text = "Other…"
                    isAllCaps = false
                    setOnClickListener { editPurpose(payment) }
                },
            )
            card.addView(row)
            pendingContainer.addView(card)
        }
    }

    private fun renderPayments() {
        paymentsContainer.removeAllViews()
        val payments = db.recent(50)
        if (payments.isEmpty()) {
            paymentsContainer.addView(
                TextView(this).apply {
                    text = "No payments yet. Pay with GPay/PhonePe and reply to the purpose notification."
                    setPadding(0, 12, 0, 12)
                    setTextColor(0xFF667085.toInt())
                },
            )
            return
        }

        val formatter = SimpleDateFormat("dd MMM, HH:mm", Locale.getDefault())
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
                append(formatter.format(Date(payment.occurredAt)))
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

    private fun requestAppNotificationPermission() {
        val granted = Build.VERSION.SDK_INT < 33 ||
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        if (!granted) {
            requestPermissions(
                arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                REQUEST_NOTIFICATIONS,
            )
        } else {
            startActivity(
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, packageName),
            )
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_NOTIFICATIONS) refresh()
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

    companion object {
        private const val REQUEST_NOTIFICATIONS = 1001
    }
}
