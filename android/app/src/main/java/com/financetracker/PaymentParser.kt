package com.financetracker

import java.math.RoundingMode

data class ParsedScreen(
    val amountPaise: Long,
    val payee: String,
    val raw: String,
)

data class ParsedNotification(
    val amountPaise: Long?,
    val payee: String?,
    val success: Boolean,
    val failed: Boolean,
    val raw: String,
)

object PaymentParser {
    private val AMOUNT = Regex(
        """(?:₹|Rs\.?|INR)\s*([0-9][0-9,]*(?:\.[0-9]{1,2})?)""",
        RegexOption.IGNORE_CASE,
    )
    private val VPA = Regex("""[A-Za-z0-9._%+-]{2,}@[A-Za-z]{2,}""")
    private val SUCCESS = Regex(
        """(?i)\b(paid|sent|successful|success|completed|debited)\b""",
    )
    private val FAILED = Regex(
        """(?i)\b(failed|declined|cancelled|canceled|unsuccessful|reversed)\b""",
    )
    private val SCREEN_HINT = Regex("""(?i)\b(pay|paying|amount|upi|to)\b""")

    fun parseAmountPaise(text: String): Long? {
        val match = AMOUNT.find(text) ?: return null
        val raw = match.groupValues[1].replace(",", "")
        val value = raw.toBigDecimalOrNull() ?: return null
        return value.movePointRight(2).setScale(0, RoundingMode.HALF_UP).toLong()
    }

    fun parseScreen(texts: List<String>): ParsedScreen? {
        val cleaned = texts.map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
        if (cleaned.isEmpty()) return null

        val joined = cleaned.joinToString(" | ")
        if (FAILED.containsMatchIn(joined)) return null
        if (SUCCESS.containsMatchIn(joined)) return null

        val amount = parseAmountPaise(joined) ?: return null
        if (amount <= 0) return null
        if (!SCREEN_HINT.containsMatchIn(joined)) return null

        val payee = extractPayee(cleaned) ?: "Unknown"
        return ParsedScreen(amount, payee, joined)
    }

    private fun extractPayee(lines: List<String>): String? {
        lines.firstOrNull { VPA.matches(it) }?.let { return it }

        val prefixes = listOf("paying to ", "paying ", "pay to ", "send to ", "to ")
        for (line in lines) {
            val lower = line.lowercase()
            for (prefix in prefixes) {
                if (lower.startsWith(prefix) && line.length > prefix.length) {
                    val value = line.substring(prefix.length).trim()
                    if (value.isNotEmpty()) return value
                }
            }
            val marker = " to "
            val index = lower.indexOf(marker)
            if (index > 0) {
                val value = line.substring(index + marker.length).trim()
                if (value.isNotEmpty() && value.none { it.isDigit() }) return value
            }
        }

        return lines
            .filter { !AMOUNT.containsMatchIn(it) }
            .filter { it.length in 2..40 }
            .filter { it.none { ch -> ch.isDigit() } }
            .maxByOrNull { it.length }
    }

    fun parseNotification(
        title: String?,
        text: String?,
        bigText: String?,
    ): ParsedNotification? {
        val raw = listOfNotNull(title, text, bigText)
            .joinToString(" | ")
            .trim()
        if (raw.isEmpty()) return null

        val failed = FAILED.containsMatchIn(raw)
        val success = SUCCESS.containsMatchIn(raw) && !failed
        val amount = parseAmountPaise(raw)
        val payee = extractNotificationPayee(listOfNotNull(title, text, bigText))
        return ParsedNotification(amount, payee, success, failed, raw)
    }

    private fun extractNotificationPayee(lines: List<String>): String? {
        lines.firstOrNull { VPA.matches(it) }?.let { return it }
        for (line in lines) {
            val lower = line.lowercase()
            val marker = " to "
            val index = lower.indexOf(marker)
            if (index > 0) {
                val value = line.substring(index + marker.length)
                    .trim()
                    .trimEnd('.', ',', '!')
                if (value.isNotEmpty() && value.none { it.isDigit() }) return value
            }
        }
        return null
    }
}
