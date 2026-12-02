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

    /// Outcome of a download attempt, with a human-readable detail line that
    /// the app shows so a wrong URL or token is obvious.
    data class RemoteFetch(
        val transactions: List<RemoteTransaction>?,
        val detail: String,
    )

    /// Downloads every transaction from the backend.
    fun fetchTransactions(context: Context): RemoteFetch {
        val base = Prefs.backendUrl(context).trimEnd('/')
        if (base.isEmpty()) {
            return RemoteFetch(null, "no backend URL saved")
        }
        val url = "$base/transactions"
        val connection = try {
            (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 10_000
                readTimeout = 10_000
                setRequestProperty("Accept", "application/json")
                val token = Prefs.token(context)
                if (token.isNotEmpty()) setRequestProperty("X-Device-Token", token)
            }
        } catch (error: Exception) {
            return RemoteFetch(null, "$url → ${error.javaClass.simpleName}")
        }
        return try {
            val code = connection.responseCode
            if (code !in 200..299) {
                val hint = when (code) {
                    401, 403 -> " — token wrong or missing"
                    404 -> " — URL must end with /api/v1"
                    else -> ""
                }
                return RemoteFetch(null, "GET $url → HTTP $code$hint")
            }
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
            RemoteFetch(result, "GET $url → HTTP $code, ${result.size} transactions")
        } catch (error: Exception) {
            RemoteFetch(
                null,
                "GET $url → ${error.javaClass.simpleName}: ${error.message.orEmpty()}",
            )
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

    /// Uploads a diagnostic report. Returns true when the backend stored it.
    fun postDiagnostics(context: Context, report: JSONObject): Boolean {
        val base = Prefs.backendUrl(context).trimEnd('/')
        if (base.isEmpty()) return false

        val connection = try {
            (URL("$base/diagnostics").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 10_000
                readTimeout = 10_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                val token = Prefs.token(context)
                if (token.isNotEmpty()) setRequestProperty("X-Device-Token", token)
            }
        } catch (_: Exception) {
            return false
        }
        return try {
            connection.outputStream.use {
                it.write(report.toString().toByteArray(Charsets.UTF_8))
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
