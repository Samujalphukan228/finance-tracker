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

    /// Words that appear after "to" in notification boilerplate, not payees.
    private val PAYEE_STOPWORDS = setOf(
        "view",
        "view details",
        "view transaction",
        "details",
        "tap to view",
        "know more",
        "pay",
        "pay now",
        "send",
        "receive",
        "success",
        "successful",
        "completed",
        "google pay",
        "phonepe",
        "paytm",
    )

    /// Screens that show money but are not a payment (home screen, balance).
    private val BLOCKED_SCREENS = listOf(
        "available balance",
        "account balance",
        "bank balance",
        "check balance",
        "rewards",
        "cashback",
        "offers",
        "referral",
    )

    /// Labels the accessibility tree exposes that are never a payee name.
    private val UI_LABELS = setOf(
        "pay",
        "paying",
        "pay again",
        "amount",
        "enter amount",
        "add a note",
        "add note",
        "note",
        "description",
        "banking name",
        "google pay",
        "scan",
        "scan any qr",
        "scan any qr code",
        "tap to pay",
        "send money",
        "send",
        "receive",
        "check balance",
        "view all",
        "rewards",
        "offers",
        "history",
        "help",
        "settings",
        "back",
        "cancel",
        "share",
        "bank account",
        "accounts",
        "updates",
        "change",
        "self transfer",
        "mobile recharge",
        "pay anyone",
        "to",
    )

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
        val lower = joined.lowercase()
        if (FAILED.containsMatchIn(joined)) return null
        if (SUCCESS.containsMatchIn(joined)) return null
        if (BLOCKED_SCREENS.any { lower.contains(it) }) return null

        val amount = parseAmountPaise(joined) ?: return null
        if (amount <= 0) return null
        if (!SCREEN_HINT.containsMatchIn(joined)) return null

        // Requiring a payee avoids popping up on GPay's home/balance screens.
        val payee = extractPayee(cleaned) ?: return null
        return ParsedScreen(amount, payee, joined)
    }

    private fun payeeCandidate(value: String): String? {
        val trimmed = value.trim().trimEnd('.', ',', '!', ':', '-', ' ')
        if (trimmed.length !in 2..60) return null
        if (trimmed.any { it.isDigit() }) return null
        if (trimmed.lowercase() in UI_LABELS) return null
        return trimmed
    }

    private fun extractPayee(lines: List<String>): String? {
        lines.firstOrNull { VPA.matches(it) }?.let { return it }

        val prefixes = listOf("paying to ", "paying ", "pay to ", "send to ", "to ")
        for (line in lines) {
            val lower = line.lowercase()
            for (prefix in prefixes) {
                if (lower.startsWith(prefix) && line.length > prefix.length) {
                    payeeCandidate(line.substring(prefix.length))?.let { return it }
                }
            }
            val marker = " to "
            val index = lower.indexOf(marker)
            if (index > 0) {
                payeeCandidate(line.substring(index + marker.length))?.let { return it }
            }
        }

        return lines
            .filterNot { AMOUNT.containsMatchIn(it) }
            .mapNotNull { payeeCandidate(it) }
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

        val candidates = mutableListOf<String>()
        for (line in lines) {
            val lower = line.lowercase()
            var index = lower.indexOf(" to ")
            while (index >= 0) {
                var value = line.substring(index + 4)
                for (stop in listOf(" Tap to ", " tap to ", ". ", ", ")) {
                    val cut = value.indexOf(stop, ignoreCase = true)
                    if (cut >= 0) value = value.substring(0, cut)
                }
                value = value.trim().trimEnd('.', ',', '!')
                if (value.length in 2..60 && value.none { it.isDigit() }) {
                    candidates.add(value)
                }
                index = lower.indexOf(" to ", index + 4)
            }
        }

        return candidates
            .filterNot { it.lowercase() in PAYEE_STOPWORDS }
            .filterNot { it.lowercase().startsWith("view ") }
            .maxByOrNull { it.length }
    }

    /// Splits the backend's `reason` field back into (purpose, payee).
    ///
    /// The app sends `purpose — payee`, `payee`, or `Payment` when it has
    /// neither, so a payment pulled back from the backend keeps its purpose.
    fun splitReason(reason: String): Pair<String, String> {
        val cleaned = reason.trim()
        if (cleaned.isEmpty() || cleaned.equals("Payment", ignoreCase = true)) {
            return "" to ""
        }
        val marker = " — "
        val index = cleaned.indexOf(marker)
        if (index < 0) return "" to cleaned
        val purpose = cleaned.substring(0, index).trim()
        val payee = cleaned.substring(index + marker.length).trim()
        return purpose to payee
    }
}
