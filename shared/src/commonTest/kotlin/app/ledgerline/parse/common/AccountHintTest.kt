package app.ledgerline.parse.common

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AccountHintTest {
    @Test fun bankAndMask() = assertEquals("SBI XX1234", AccountHint.normalise("State Bank of India XX1234"))
    @Test fun dotsMask() = assertEquals("SBI XX1234", AccountHint.normalise("State Bank of India ••1234"))
    @Test fun cardEnding() = assertEquals("SBI Card XX4321", AccountHint.normalise("SBI Credit Card ending 4321"))
    @Test fun digitsOnlyUsesContext() = assertEquals("SBI XX1234", AccountHint.normalise("XXXXXXX1234", context = "Dear SBI customer"))
    @Test fun fallbackWhenNoDigits() = assertEquals("Slice", AccountHint.normalise("slice UPI", fallback = null))
    @Test fun defaultUsed() = assertEquals("SBI XX1234", AccountHint.normalise("XXXXXXX1234", fallback = "SBI"))
    @Test fun nothing() = assertNull(AccountHint.normalise(null))
}
