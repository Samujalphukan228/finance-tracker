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

class MainActivity : AppCompatActivity() {

    private lateinit var statusOverlay: TextView
    private lateinit var statusNotifications: TextView
    private lateinit var statusBattery: TextView
    private lateinit var statusAccessibility: TextView
    private lateinit var editBackend: EditText
    private lateinit var editToken: EditText
    private lateinit var editBalance: EditText
    private lateinit var lastScreen: TextView
    private lateinit var lastParsed: TextView
    private lateinit var lastAccessibilityScreen: TextView
    private lateinit var paymentsContainer: LinearLayout
    private lateinit var db: Db
    private var previewOverlay: PurposeOverlay? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        db = Db(this)

        statusOverlay = findViewById(R.id.statusOverlay)
        statusNotifications = findViewById(R.id.statusNotifications)
        statusBattery = findViewById(R.id.statusBattery)
        statusAccessibility = findViewById(R.id.statusAccessibility)
        editBackend = findViewById(R.id.editBackend)
        editToken = findViewById(R.id.editToken)
        editBalance = findViewById(R.id.editBalance)
        lastScreen = findViewById(R.id.lastScreen)
        lastParsed = findViewById(R.id.lastParsed)
        lastAccessibilityScreen = findViewById(R.id.lastAccessibilityScreen)
        paymentsContainer = findViewById(R.id.paymentsContainer)

        editBackend.setText(Prefs.backendUrl(this))
        editToken.setText(Prefs.token(this))

        findViewById<Button>(R.id.btnOverlay).setOnClickListener {
            if (Settings.canDrawOverlays(this)) {
                toast("Already allowed")
            } else {
                startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:$packageName"),
                    ),
                )
            }
        }
        findViewById<Button>(R.id.btnNotifications).setOnClickListener {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
        findViewById<Button>(R.id.btnBattery).setOnClickListener {
            requestBatteryExemption()
        }
        findViewById<Button>(R.id.btnAccessibility).setOnClickListener {
            if (!AccessibilityToggle.isEnabled(this) && AccessibilityToggle.enable(this)) {
                Prefs.setAccessibilityPaused(this, false)
                toast("Payment screen reader re-enabled")
                refresh()
            } else {
                if (!AccessibilityToggle.canEnable(this)) {
                    toast("Toggle Finance Tracker on in the list")
                }
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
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
        findViewById<Button>(R.id.btnPreviewPopup).setOnClickListener {
            previewPopup()
        }
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        db.expirePending(System.currentTimeMillis() - 60 * 60 * 1000)
        statusOverlay.text =
            "Display over other apps: " + if (Settings.canDrawOverlays(this)) "ON" else "OFF"
        statusNotifications.text =
            "Notification access: " + if (isNotificationListenerEnabled()) "ON" else "OFF"
        statusBattery.text =
            "Battery unrestricted: " + if (isBatteryExempt()) "ON" else "OFF"

        // If a payment left the reader off and the notification never came,
        // re-arm it when the app is opened.
        if (Prefs.accessibilityPaused(this) && !AccessibilityToggle.isEnabled(this)) {
            if (AccessibilityToggle.enable(this)) {
                Prefs.setAccessibilityPaused(this, false)
            }
        }
        val readerOn = AccessibilityToggle.isEnabled(this)
        statusAccessibility.text = buildString {
            append("Payment screen reader: ")
            append(
                when {
                    readerOn -> "ON"
                    Prefs.accessibilityPaused(this@MainActivity) ->
                        "PAUSED — waiting for your payment"
                    else -> "OFF"
                },
            )
            if (!readerOn) {
                append("\nAuto re-arm: ")
                append(
                    if (AccessibilityToggle.canEnable(this@MainActivity)) {
                        "ready"
                    } else {
                        "needs the adb grant shown below"
                    },
                )
            }
        }

        lastAccessibilityScreen.text = Prefs.lastScreen(this).ifBlank {
            "No payment screen captured yet."
        }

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

        renderPayments()
    }

    private fun renderPayments() {
        paymentsContainer.removeAllViews()
        val payments = db.recent(50)
        if (payments.isEmpty()) {
            paymentsContainer.addView(
                TextView(this).apply {
                    text = "No payments yet. Pay with GPay/PhonePe and the purpose popup appears on the payment screen."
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

    private fun previewPopup() {
        if (!Settings.canDrawOverlays(this)) {
            toast("Allow display over other apps first")
            return
        }
        val overlay = previewOverlay ?: PurposeOverlay(this).also { previewOverlay = it }
        toast("Preview: this is the popup shown before you pay")
        overlay.show(
            amountPaise = 45_000,
            payee = "Sharma Store",
            title = "Before you pay",
            onSave = { purpose ->
                toast(if (purpose.isBlank()) "Saved without a purpose" else "Saved: $purpose")
            },
            onSkip = { toast("Skipped") },
        )
    }

    private fun requestBatteryExemption() {        val power = getSystemService(Context.POWER_SERVICE) as PowerManager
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
        previewOverlay?.hide()
        db.close()
        super.onDestroy()
    }
}
