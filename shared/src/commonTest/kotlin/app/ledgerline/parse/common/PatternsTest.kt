package app.ledgerline.parse.common

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PatternsTest {
    @Test fun vpaFound() = assertEquals("chai.wala@okaxis", Patterns.vpa("Paid to chai.wala@okaxis via UPI"))
    @Test fun vpaLowercased() = assertEquals("asha.verma@oksbi", Patterns.vpa("ASHA.VERMA@OKSBI"))
    @Test fun emailIsNotVpa() = assertNull(Patterns.vpa("write to support@bank.example.com"))
    @Test fun vpaWithDigits() = assertEquals("9876500000@ybl", Patterns.vpa("to 9876500000@ybl"))
    @Test fun utrTwelveDigits() = assertEquals("412345678901", Patterns.utr("Refno 412345678901."))
    @Test fun thirteenDigitsIsNotUtr() = assertNull(Patterns.utr("ref 4123456789012"))
    @Test fun elevenDigitsIsNotUtr() = assertNull(Patterns.utr("ref 41234567890"))
    @Test fun last4AfterMask() = assertEquals("1234", Patterns.LAST4.find("A/c XX1234 debited")?.groupValues?.get(1))
    @Test fun last4AfterStars() = assertEquals("4321", Patterns.LAST4.find("card ****4321")?.groupValues?.get(1))
    @Test fun last4Ending() = assertEquals("4321", Patterns.LAST4.find("Credit Card ending 4321")?.groupValues?.get(1))
}
