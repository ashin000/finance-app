package com.payvoice.ai.finance

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TransactionParserTest {

    private val gpay = "com.google.android.apps.nbu.paisa.user"
    private val sms = "com.google.android.apps.messaging"
    private val hdfcApp = "com.snapwork.hdfc"

    // ------------------------------------------------------------- true positives

    @Test
    fun `parses a bank debit SMS`() {
        val result = TransactionParser.parse(
            "AX-HDFCBK",
            "Rs.450.00 debited from A/c XX1234 on 25-12-25 to VPA swiggy@ybl. UPI Ref 512345678901.",
            sms
        )
        assertNotNull(result)
        assertEquals(450.0, result!!.amount, 0.001)
        assertEquals("Expense", result.type)
    }

    @Test
    fun `parses a bank credit SMS`() {
        val result = TransactionParser.parse(
            "VM-SBIINB-S",
            "Dear Customer, INR 25,000.00 credited to your A/c XXXXX4567 on 01-12-25 by NEFT Ref 998877.",
            sms
        )
        assertNotNull(result)
        assertEquals(25000.0, result!!.amount, 0.001)
        assertEquals("Income", result.type)
    }

    @Test
    fun `parses a UPI app payment without account markers`() {
        val result = TransactionParser.parse("Google Pay", "You paid ₹200 to Ramesh Stores", gpay)
        assertNotNull(result)
        assertEquals(200.0, result!!.amount, 0.001)
        assertEquals("Expense", result.type)
        assertEquals("Ramesh Stores", result.receiver)
    }

    @Test
    fun `treats money sent to you as income`() {
        val result = TransactionParser.parse("PhonePe", "Suresh Kumar paid you ₹1,500", "com.phonepe.app")
        assertNotNull(result)
        assertEquals(1500.0, result!!.amount, 0.001)
        assertEquals("Income", result.type)
    }

    @Test
    fun `picks the transacted amount and not the balance`() {
        val result = TransactionParser.parse(
            "AX-SBIUPI",
            "Rs.120.50 debited from A/c XX9876 on 20-12-25. Avl Bal Rs.45,300.25. Ref 4455667788.",
            sms
        )
        assertNotNull(result)
        assertEquals(120.50, result!!.amount, 0.001)
    }

    @Test
    fun `ignores the phone number in the payee position`() {
        val result = TransactionParser.parse(
            "AX-ICICIB",
            "INR 300.00 debited from Ac XX4321 for UPI to 9876543210. Ref No 223344556677.",
            sms
        )
        assertNotNull(result)
        assertEquals(300.0, result!!.amount, 0.001)
    }

    @Test
    fun `records a card purchase`() {
        val result = TransactionParser.parse(
            "HDFC Bank",
            "Rs.2,499.00 spent on your HDFC Bank Card ending 1234 at AMAZON on 24-12-25. Txn id 7788990011.",
            hdfcApp
        )
        assertNotNull(result)
        assertEquals(2499.0, result!!.amount, 0.001)
        assertEquals("Expense", result.type)
        assertEquals("HDFC", result.bank)
    }

    // ------------------------------------------------------------ false positives

    @Test
    fun `ignores a personal message that mentions money`() {
        assertNull(
            TransactionParser.parse("+91 98765 43210", "bro I paid Rs 500 for the tickets, send it back", sms)
        )
    }

    @Test
    fun `ignores a message from a saved contact`() {
        assertNull(TransactionParser.parse("Ravi-Office", "I sent you Rs 2000 just now", sms))
    }

    @Test
    fun `ignores a bare phone number notification`() {
        assertNull(TransactionParser.parse("9876543210", "9876543210 sent 5000", sms))
    }

    @Test
    fun `ignores an OTP message`() {
        assertNull(
            TransactionParser.parse(
                "AX-HDFCBK",
                "123456 is the OTP for your transaction of Rs.5000 on A/c XX1234. Ref 9988.",
                sms
            )
        )
    }

    @Test
    fun `ignores a promotional cashback offer`() {
        assertNull(
            TransactionParser.parse(
                "VM-PAYTM",
                "Get cashback up to Rs 500 on your next recharge. Use code SAVE500.",
                "net.one97.paytm"
            )
        )
    }

    @Test
    fun `ignores a chance-to-win cashback message`() {
        assertNull(
            TransactionParser.parse(
                "VM-PAYTM",
                "You have a chance to get a cashback of Rs.100 on your UPI payment!",
                "net.one97.paytm"
            )
        )
    }

    @Test
    fun `ignores cashback offers that read like a credit`() {
        // No "up to"/"chance to" wording, and the amount sits right beside "cashback" -
        // exactly the shape of a genuine credit, so the offer wording has to carry the call.
        assertNull(
            TransactionParser.parse("Paytm", "Get a cashback of Rs.100 on your next UPI payment", "net.one97.paytm")
        )
        assertNull(
            TransactionParser.parse("PhonePe", "Flat ₹100 cashback on orders above ₹500", "com.phonepe.app")
        )
        assertNull(
            TransactionParser.parse("Google Pay", "Win ₹500 cashback this weekend", gpay)
        )
        assertNull(
            TransactionParser.parse(
                "AX-HDFCBK",
                "Dear Customer, your A/c XX1234 is eligible for a cashback of Rs.500. Ref CB9981.",
                sms
            )
        )
    }

    @Test
    fun `still records a cashback that was actually paid`() {
        val fromBank = TransactionParser.parse(
            "AX-HDFCBK",
            "Cashback of Rs.50.00 credited to your A/c XX1234 on 20-12-25. Ref 778899.",
            sms
        )
        assertNotNull(fromBank)
        assertEquals(50.0, fromBank!!.amount, 0.001)
        assertEquals("Cashback", fromBank.type)

        val fromApp = TransactionParser.parse("Google Pay", "₹25 cashback received for your payment to Swiggy", gpay)
        assertNotNull(fromApp)
        assertEquals(25.0, fromApp!!.amount, 0.001)
        assertEquals("Cashback", fromApp.type)
    }

    @Test
    fun `does not treat a payee name as marketing`() {
        // "Free" appears after the amount, where payee names live - not a call to action.
        val result = TransactionParser.parse("Google Pay", "You paid ₹300 to Free Bird Cafe", gpay)
        assertNotNull(result)
        assertEquals(300.0, result!!.amount, 0.001)
    }

    @Test
    fun `ignores a balance-only alert`() {
        assertNull(
            TransactionParser.parse(
                "AX-SBIINB",
                "Your A/c XX1234 available balance is Rs.12,345.67 as on 25-12-25.",
                sms
            )
        )
    }

    @Test
    fun `ignores a failed payment`() {
        assertNull(TransactionParser.parse("Google Pay", "Your payment of ₹999 to Flipkart failed", gpay))
    }

    @Test
    fun `ignores a collect request`() {
        assertNull(TransactionParser.parse("PhonePe", "Anil has requested ₹750 from you", "com.phonepe.app"))
    }

    @Test
    fun `ignores reward points`() {
        assertNull(
            TransactionParser.parse(
                "AX-HDFCBK",
                "You have received 250 reward points on your card XX1234.",
                sms
            )
        )
    }

    @Test
    fun `ignores notifications from unrelated apps`() {
        assertNull(TransactionParser.parse("Swiggy", "Your order worth ₹450 is on the way", "in.swiggy.android"))
        assertNull(TransactionParser.parse("WhatsApp", "Ravi: I paid ₹500", "com.whatsapp"))
    }

    @Test
    fun `ignores a future-dated salary promise`() {
        assertNull(
            TransactionParser.parse(
                "AX-HDFCBK",
                "Your salary of Rs.50,000 will be credited to A/c XX1234 on 01-01-26. Ref 112233.",
                sms
            )
        )
    }

    // ------------------------------------------------------------------ helpers

    @Test
    fun `only trusts DLT headers and named banks as SMS senders`() {
        assertTrue(TransactionParser.isTrustedSmsSender("AX-HDFCBK"))
        assertTrue(TransactionParser.isTrustedSmsSender("VM-SBIINB-S"))
        assertTrue(TransactionParser.isTrustedSmsSender("Canara Bank"))
        assertFalse(TransactionParser.isTrustedSmsSender("+919876543210"))
        assertFalse(TransactionParser.isTrustedSmsSender("9876543210"))
        assertFalse(TransactionParser.isTrustedSmsSender("Ravi-Office"))
        assertFalse(TransactionParser.isTrustedSmsSender("Amma"))
        assertFalse(TransactionParser.isTrustedSmsSender(null))
    }

    @Test
    fun `classifies packages`() {
        assertEquals(TransactionParser.Channel.UPI_APP, TransactionParser.channelFor(gpay))
        assertEquals(TransactionParser.Channel.SMS, TransactionParser.channelFor(sms))
        assertEquals(TransactionParser.Channel.BANK_APP, TransactionParser.channelFor(hdfcApp))
        assertEquals(TransactionParser.Channel.UNSUPPORTED, TransactionParser.channelFor("com.whatsapp"))
        assertEquals(TransactionParser.Channel.UNSUPPORTED, TransactionParser.channelFor("com.king.candycrush"))
    }
}
