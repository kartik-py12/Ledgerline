package app.ledgerline.parse.common

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RedactorTest {
    @Test fun otpMessageNeverStored() = assertNull(Redactor.excerpt("482913 is your OTP for txn of Rs 500 at MEGA MART. Do not share."))

    @Test fun safetyFooterDroppedButTransactionKept() {
        val ex = Redactor.excerpt("Rs.1,299.00 spent on SBI Card ending 4321 at MEGA MART. Never share your OTP or CVV with anyone.")
        assertTrue(ex != null && ex.contains("1,299.00") && ex.contains("MEGA MART"), "got $ex")
        assertFalse(ex.contains("OTP", ignoreCase = true) || ex.contains("CVV"))
    }

    @Test fun longNumbersMasked() {
        val ex = Redactor.excerpt("Debited from account 12345678901234 to 9876543210")!!
        assertTrue("XX1234" in ex && "XX3210" in ex && "12345678901234" !in ex, ex)
    }

    @Test fun utrKept() = assertTrue("412345678901" in Redactor.excerpt("UTR 412345678901")!!)

    @Test fun cardNumberMasked() {
        val ex = Redactor.excerpt("Card 4111 1111 1111 4321 used")!!
        assertTrue("XX4321" in ex && "4111" !in ex, ex)
    }

    @Test fun balanceDropped() {
        val ex = Redactor.excerpt("A/c XX1234 debited Rs 150. Avl Bal Rs 12,345.67")!!
        assertFalse("12,345.67" in ex, ex)
    }

    @Test fun capped() = assertEquals(Redactor.MAX, Redactor.excerpt("a".repeat(500))!!.length)

    @Test fun blankIsNull() = assertNull(Redactor.excerpt("   "))

    @Test fun pinWordIsSecret() = assertTrue(Redactor.containsSecret("Enter UPI PIN"))
}
