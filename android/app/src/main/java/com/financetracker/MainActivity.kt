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

    private lateinit var statusAccessibility: TextView
    private lateinit var statusOverlay: TextView
    private lateinit var statusNotifications: TextView
    private lateinit var statusBattery: TextView
    private lateinit var editBackend: EditText
    private lateinit var editToken: EditText
    private lateinit var editBalance: EditText
    private lateinit var lastScreen: TextView
    private lateinit var lastParsed: TextView
    private lateinit var paymentsContainer: LinearLayout
    private lateinit var db: Db
    private var previewOverlay: PurposeOverlay? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        db = Db(this)

        statusAccessibility = findViewById(R.id.statusAccessibility)
        statusOverlay = findViewById(R.id.statusOverlay)
        statusNotifications = findViewById(R.id.statusNotifications)
        statusBattery = findViewById(R.id.statusBattery)
        editBackend = findViewById(R.id.editBackend)
        editToken = findViewById(R.id.editToken)
        editBalance = findViewById(R.id.editBalance)
        lastScreen = findViewById(R.id.lastScreen)
        lastParsed = findViewById(R.id.lastParsed)
        paymentsContainer = findViewById(R.id.paymentsContainer)

        editBackend.setText(Prefs.backendUrl(this))
        editToken.setText(Prefs.token(this))

        findViewById<Button>(R.id.btnAccessibility).setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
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
        statusAccessibility.text =
            "Accessibility: " + if (isAccessibilityEnabled()) "ON" else "OFF"
        statusOverlay.text =
            "Display over other apps: " + if (Settings.canDrawOverlays(this)) "ON" else "OFF"
        statusNotifications.text =
            "Notification access: " + if (isNotificationListenerEnabled()) "ON" else "OFF"
        statusBattery.text =
            "Battery unrestricted: " + if (isBatteryExempt()) "ON" else "OFF"

        val screen = Prefs.lastScreen(this)
        lastScreen.text = if (screen.isBlank()) {
            "No screen captured yet."
        } else {
            screen
        }

        val parsed = PaymentParser.parseScreen(
            screen.split(" | ").filter { it.isNotBlank() },
        )
        lastParsed.text = if (parsed == null) {
            "Parser: no payment detected in the last screen."
        } else {
            val amount = BigDecimal(parsed.amountPaise)
                .movePointLeft(2)
                .toPlainString()
            "Parser: ₹$amount → ${parsed.payee}"
        }

        renderPayments()
    }

    private fun renderPayments() {
        paymentsContainer.removeAllViews()
        val payments = db.recent(50)
        if (payments.isEmpty()) {
            paymentsContainer.addView(
                TextView(this).apply {
                    text = "No payments yet. Open GPay and the popup will appear."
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
        toast("Preview: this is the popup GPay will trigger")
        overlay.show(
            amountPaise = 45_000,
            payee = "Sharma Store",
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

    private fun isAccessibilityEnabled(): Boolean {
        val enabled = Settings.Secure.getString(
            contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
        ) ?: return false
        val expected = "$packageName/${PaymentAccessibilityService::class.java.name}"
        return enabled.contains(expected)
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
