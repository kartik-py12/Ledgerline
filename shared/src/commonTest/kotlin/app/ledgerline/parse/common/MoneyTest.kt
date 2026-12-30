package app.ledgerline.parse.common

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class MoneyTest {
    @Test fun rupeeSymbolWholeNumber() = assertEquals(25_000L, Money.parsePaise("₹250"))
    @Test fun indianGroupingWithPaise() = assertEquals(12_345_650L, Money.parsePaise("₹1,23,456.50"))
    @Test fun westernGrouping() = assertEquals(123_456_700L, Money.parsePaise("1,234,567.00"))
    @Test fun rsDotWithSpace() = assertEquals(123_450L, Money.parsePaise("Rs. 1,234.5"))
    @Test fun rsSlashDash() = assertEquals(50_000L, Money.parsePaise("Rs 500/-"))
    @Test fun inrPrefix() = assertEquals(9_900L, Money.parsePaise("INR 99"))
    @Test fun spaceAfterSymbol() = assertEquals(2_000L, Money.parsePaise("₹ 20"))
    @Test fun drSuffixDropped() = assertEquals(15_000L, Money.parsePaise("150.00 Dr"))
    @Test fun singleDecimalIsTenPaise() = assertEquals(15_010L, Money.parsePaise("150.1"))
    @Test fun zeroRejected() = assertNull(Money.parsePaise("₹0.00"))
    @Test fun threeDecimalsRejected() = assertNull(Money.parsePaise("₹10.555"))
    @Test fun negativeRejected() = assertNull(Money.parsePaise("-₹10"))
    @Test fun wordsRejected() = assertNull(Money.parsePaise("₹abc"))
    @Test fun aboveCapRejected() = assertNull(Money.parsePaise("₹10,00,00,000.01"))
    @Test fun capAccepted() = assertEquals(Money.MAX_PAISE, Money.parsePaise("₹10,00,00,000"))
    @Test fun nullIsNull() = assertNull(Money.parsePaise(null))

    @Test fun findFirstSkipsBareNumbers() =
        assertEquals(49_900L, Money.findFirst("Order 412345 total Rs.499.00 paid"))

    @Test fun findFirstNeedsCurrency() = assertNull(Money.findFirst("UTR 412345678901"))

    @Test fun formatPadsPaise() = assertEquals("₹1234.05", Money.format(123_405L))
}
