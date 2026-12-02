package com.financetracker

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class PaymentParserTest {

    @Test
    fun parsesRupeeAmount() {
        assertEquals(45000L, PaymentParser.parseAmountPaise("₹450"))
    }

    @Test
    fun parsesCommaAndDecimals() {
        assertEquals(123450L, PaymentParser.parseAmountPaise("Rs. 1,234.50"))
    }

    @Test
    fun parsesScreen() {
        val parsed = PaymentParser.parseScreen(
            listOf("Pay", "₹450", "To Sharma Store"),
        )
        assertNotNull(parsed)
        assertEquals(45000L, parsed!!.amountPaise)
        assertEquals("Sharma Store", parsed.payee)
    }

    @Test
    fun ignoresSuccessScreen() {
        assertNull(
            PaymentParser.parseScreen(listOf("Paid ₹450 to Sharma Store")),
        )
    }

    @Test
    fun ignoresBalanceScreen() {
        assertNull(
            PaymentParser.parseScreen(
                listOf("Pay", "₹450", "Available balance", "Check balance"),
            ),
        )
    }

    @Test
    fun ignoresScreenWithoutPayee() {
        assertNull(
            PaymentParser.parseScreen(listOf("Pay", "₹450", "Enter amount")),
        )
    }

    @Test
    fun readsVpaPayee() {
        val parsed = PaymentParser.parseScreen(
            listOf("Pay", "₹100", "sharma@okhdfcbank"),
        )
        assertNotNull(parsed)
        assertEquals("sharma@okhdfcbank", parsed!!.payee)
    }

    @Test
    fun parsesSuccessNotification() {
        val notification = PaymentParser.parseNotification(
            "Google Pay",
            "You paid ₹450 to Sharma Store",
            null,
        )
        assertNotNull(notification)
        assertEquals(45000L, notification!!.amountPaise)
        assertEquals(true, notification.success)
        assertEquals("Sharma Store", notification.payee)
    }

    @Test
    fun parsesFailedNotification() {
        val notification = PaymentParser.parseNotification(
            "Google Pay",
            "Payment of ₹450 to Sharma Store failed",
            null,
        )
        assertNotNull(notification)
        assertEquals(true, notification!!.failed)
        assertEquals(false, notification.success)
    }

    @Test
    fun ignoresTapToViewBoilerplate() {
        val notification = PaymentParser.parseNotification(
            "Google Pay",
            "You paid ₹450 to Sharma Store. Tap to view details.",
            null,
        )
        assertNotNull(notification)
        assertEquals("Sharma Store", notification!!.payee)
    }

    @Test
    fun rejectsViewAsPayee() {
        val notification = PaymentParser.parseNotification(
            "Google Pay",
            "You paid ₹50 to view",
            null,
        )
        assertNotNull(notification)
        assertNull(notification!!.payee)
    }

    @Test
    fun splitsReasonWithPurposeAndPayee() {
        val (purpose, payee) = PaymentParser.splitReason("groceries — Sharma Store")
        assertEquals("groceries", purpose)
        assertEquals("Sharma Store", payee)
    }

    @Test
    fun splitsPayeeOnlyReason() {
        val (purpose, payee) = PaymentParser.splitReason("Sharma Store")
        assertEquals("", purpose)
        assertEquals("Sharma Store", payee)
    }

    @Test
    fun splitsDefaultReasonToNoPurpose() {
        val (purpose, payee) = PaymentParser.splitReason("Payment")
        assertEquals("", purpose)
        assertEquals("", payee)
    }
}
