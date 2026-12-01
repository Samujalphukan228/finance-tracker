package com.financetracker

import android.content.Context
import org.json.JSONObject
import java.math.BigDecimal
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant

object ApiClient {
    fun setWallet(context: Context, amount: String): Boolean {
        val base = Prefs.backendUrl(context).trimEnd('/')
        if (base.isEmpty()) return false

        val amountValue = amount.toDoubleOrNull() ?: return false
        val body = JSONObject().apply { put("amount", amountValue) }.toString()
        val connection = (URL("$base/wallet").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 10_000
            readTimeout = 10_000
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            val token = Prefs.token(context)
            if (token.isNotEmpty()) setRequestProperty("X-Device-Token", token)
        }
        return try {
            connection.outputStream.use {
                it.write(body.toByteArray(Charsets.UTF_8))
            }
            connection.responseCode in 200..299
        } catch (_: Exception) {
            false
        } finally {
            connection.disconnect()
        }
    }

    fun postTransaction(context: Context, payment: Payment): Boolean {
        val base = Prefs.backendUrl(context).trimEnd('/')
        if (base.isEmpty()) return false

        val url = URL("$base/device/transactions")
        val amount = BigDecimal(payment.amountPaise)
            .movePointLeft(2)
            .toPlainString()
        val date = Instant.ofEpochMilli(payment.occurredAt).toString()
        val reason = buildString {
            if (payment.purpose.isNotBlank()) append(payment.purpose)
            if (payment.payee.isNotBlank() && payment.payee != "Unknown") {
                if (isNotEmpty()) append(" — ")
                append(payment.payee)
            }
            if (isEmpty()) append("Payment")
        }

        val body = JSONObject().apply {
            put("client_id", payment.clientId)
            put("amount", amount)
            put("date", date)
            put("reason", reason)
        }.toString()

        val connection = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 10_000
            readTimeout = 10_000
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            val token = Prefs.token(context)
            if (token.isNotEmpty()) setRequestProperty("X-Device-Token", token)
        }

        return try {
            connection.outputStream.use {
                it.write(body.toByteArray(Charsets.UTF_8))
            }
            connection.responseCode in 200..299
        } catch (_: Exception) {
            false
        } finally {
            connection.disconnect()
        }
    }
}
