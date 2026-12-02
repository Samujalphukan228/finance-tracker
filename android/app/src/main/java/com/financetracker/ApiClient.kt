package com.financetracker

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant

object ApiClient {
    data class RemoteTransaction(
        val id: String,
        val amountPaise: Long,
        val occurredAt: Long,
        val reason: String,
    )

    /// Downloads every transaction from the backend. Returns null when the
    /// backend is unreachable or not configured.
    fun fetchTransactions(context: Context): List<RemoteTransaction>? {
        val base = Prefs.backendUrl(context).trimEnd('/')
        if (base.isEmpty()) return null

        val connection = (URL("$base/transactions").openConnection() as HttpURLConnection)
            .apply {
                requestMethod = "GET"
                connectTimeout = 10_000
                readTimeout = 10_000
                setRequestProperty("Accept", "application/json")
                val token = Prefs.token(context)
                if (token.isNotEmpty()) setRequestProperty("X-Device-Token", token)
            }
        return try {
            if (connection.responseCode !in 200..299) return null
            val body = connection.inputStream.bufferedReader().use { it.readText() }
            val array = JSONArray(body)
            val result = mutableListOf<RemoteTransaction>()
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                val id = item.optString("id")
                val amount = item.optDouble("amount", Double.NaN)
                if (id.isBlank() || amount.isNaN()) continue
                result.add(
                    RemoteTransaction(
                        id = id,
                        amountPaise = Math.round(amount * 100.0),
                        occurredAt = parseTime(item.optString("date")) ?: 0L,
                        reason = item.optString("reason"),
                    ),
                )
            }
            result
        } catch (_: Exception) {
            null
        } finally {
            connection.disconnect()
        }
    }

    private fun parseTime(value: String): Long? {
        if (value.isBlank()) return null
        return try {
            java.time.OffsetDateTime.parse(value).toInstant().toEpochMilli()
        } catch (_: Exception) {
            try {
                Instant.parse(value).toEpochMilli()
            } catch (_: Exception) {
                null
            }
        }
    }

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
