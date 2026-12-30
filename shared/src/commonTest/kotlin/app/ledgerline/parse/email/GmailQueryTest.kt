package app.ledgerline.parse.email

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GmailQueryTest {
    @Test fun buildsQuery() = assertEquals(
        "from:(alerts@bank.example OR slice.example) newer_than:2d -in:chats",
        GmailQuery.build(listOf("alerts@bank.example", "Slice.example"), 2),
    )
    @Test fun injectionDropped() = assertEquals(
        "from:(bank.example) newer_than:1d -in:chats",
        GmailQuery.build(listOf("bank.example", "x OR in:anywhere", "\"quoted\"", "a) OR (b"), 1),
    )
    @Test fun emptyAllowlistNoQuery() = assertNull(GmailQuery.build(listOf(" ", "bad token"), 3))
    @Test fun daysClamped() = assertTrue(GmailQuery.build(listOf("bank.example"), 9999)!!.contains("newer_than:365d"))
    @Test fun addressFromHeader() = assertEquals("alerts@sbi.co.in", GmailQuery.addressOf("SBI Alerts <Alerts@SBI.co.in>"))
    @Test fun domainCoversSubdomain() = assertTrue(GmailQuery.senderAllowed("x <cbs@alerts.sbi.co.in>", listOf("sbi.co.in")))
    @Test fun lookalikeDomainRejected() = assertFalse(GmailQuery.senderAllowed("x <alerts@notsbi.co.in>", listOf("sbi.co.in")))
    @Test fun suffixTrickRejected() = assertFalse(GmailQuery.senderAllowed("x <alerts@sbi.co.in.evil.example>", listOf("sbi.co.in")))
    @Test fun exactAddressOnly() = assertFalse(GmailQuery.senderAllowed("other@bank.example", listOf("alerts@bank.example")))

    @Test fun everyBankDomainIsRead() {
        assertTrue(GmailQuery.senderAllowed("slice <noreply@slice.bank.in>"))
        assertTrue(GmailQuery.senderAllowed("SBI <alerts@mail.sbi.bank.in>"))
        assertFalse(GmailQuery.senderAllowed("x <a@slicebank.in>"))
        assertFalse(GmailQuery.senderAllowed("x <a@bank.in.example>"))
    }
}
