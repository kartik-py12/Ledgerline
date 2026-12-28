package app.ledgerline.parse.notification

import app.ledgerline.core.Direction
import app.ledgerline.core.Source
import app.ledgerline.core.TxnStatus
import app.ledgerline.parse.text.RejectReason
import app.ledgerline.parse.text.TextResult
import app.ledgerline.parse.text.TextTemplateEngine
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NotificationParserTest {
    private val parser = NotificationParser()
    private val t0 = TextTemplateEngine.FIXTURE_SEEN_AT
    private val samsung = "com.samsung.android.messaging"
    private val google = "com.google.android.apps.messaging"
    private val sbiDebit = "Dear UPI user A/C X1234 debited by 150.0 on date 28Dec26 trf to CHAI WALA Refno 412345678901. If not u? call your bank. -SBI"

    private fun sms(body: String, sender: String = "AD-SBIUPI", pkg: String = samsung, at: Long = t0) =
        parser.parse(NotificationText(pkg, sender, body, postedAt = at))

    private fun evidence(r: TextResult) = assertIs<TextResult.Matched>(r).items.single().evidence

    @Test fun smsEvidenceShape() {
        val e = evidence(sms(sbiDebit))
        assertEquals(Source.NOTIFICATION, e.source)
        assertEquals("notif/sms.sbi.upi@1", e.parserVersion)
        assertEquals(TxnStatus.CONFIRMED, e.status)
        assertEquals("sbi", e.app)
        assertTrue(e.sourceRef.startsWith("n_"))
    }

    @Test fun sameSmsInTwoSmsAppsSameRef() =
        assertEquals(evidence(sms(sbiDebit, pkg = samsung)).sourceRef, evidence(sms(sbiDebit, pkg = google)).sourceRef)

    @Test fun redeliveredNotificationSameRef() =
        assertEquals(evidence(sms(sbiDebit, at = t0)).sourceRef, evidence(sms(sbiDebit, at = t0 + 20_000)).sourceRef)

    @Test fun laterIdenticalTextDifferentRef() =
        assertNotEquals(evidence(sms(sbiDebit, at = t0)).sourceRef, evidence(sms(sbiDebit, at = t0 + 5 * 60_000)).sourceRef)

    @Test fun unknownPackageIgnoredBeforeReading() =
        assertEquals(TextResult.NoTemplate, parser.parse(NotificationText("com.example.chat", "Ravi", sbiDebit, postedAt = t0)))

    @Test fun listenedPackagesIncludeSmsAndUpiApps() {
        val p = parser.packages
        assertTrue(samsung in p && google in p && "com.phonepe.app" in p && "indwin.c3.shareapp" in p)
        assertFalse("com.whatsapp" in p)
    }

    @Test fun otpRejectedAndNotEchoed() {
        val r = sms("482913 is your OTP for UPI txn of Rs 150. Do not share. -SBI", sender = "AD-SBIOTP")
        assertEquals(TextResult.Rejected(RejectReason.OTP), r)
        assertFalse(r.toString().contains("482913"))
    }

    @Test fun otpPhrasedDifferently() =
        assertEquals(TextResult.Rejected(RejectReason.OTP), sms("Use OTP 771204 to approve Rs 2,499.00 at GADGET HUB on your SBI Card", sender = "VM-SBICRD"))

    @Test fun otpForTxnIsPattern() =
        assertEquals(TextResult.Rejected(RejectReason.OTP), sms("OTP for transaction of Rs.899.00 at MEGA MART is 448812. Valid for 3 mins.", sender = "VM-SBICRD"))

    @Test fun safetyFooterDoesNotRejectRealSpend() {
        val e = evidence(sms("Rs.89.00 spent on your SBI Credit Card ending 4321 at CITY METRO on 27/12/26 18:42:10. Never share your OTP or CVV.", sender = "VM-SBICRD"))
        assertEquals(8900L, e.amountPaise)
        val ex = assertNotNull(e.rawExcerpt)
        assertFalse(ex.contains("OTP") || ex.contains("CVV"), ex)
    }

    @Test fun collectRequestRejected() =
        assertEquals(TextResult.Rejected(RejectReason.REQUEST), sms("MEGA MART has requested money from you on UPI. On approving, Rs 999 will be debited."))

    @Test fun preDebitRejected() =
        assertEquals(TextResult.Rejected(RejectReason.UPCOMING), sms("Your A/c XX1234 will be debited Rs 649.00 on 30-12-26 for STREAMFLIX MEDIA e-mandate."))

    @Test fun promoRejected() =
        assertEquals(TextResult.Rejected(RejectReason.PROMO), sms("Congratulations! You are eligible for a pre-approved personal loan of Rs 2,00,000. Apply now.", sender = "AD-SBILON"))

    @Test fun cashbackCreditIsRealCredit() {
        val e = evidence(sms("Rs 50.00 credited to your A/c XX1234 as cashback from MEGA MART offer.", sender = "AX-MEGAMT"))
        assertEquals(Direction.CREDIT, e.direction)
    }

    @Test fun cardDeclinedIsFailed() =
        assertEquals(TxnStatus.FAILED, evidence(sms("Your txn of Rs.5,000.00 on SBI Credit Card ending 4321 at GADGET HUB was declined.", sender = "VM-SBICRD")).status)

    @Test fun balanceDroppedFromExcerpt() {
        val e = evidence(sms("Your A/C XXXXX1234 has credit for NEFT transaction of Rs 45,000.00 on 28/12/26 by ACME TECH PVT LTD. Avl Bal Rs 52,345.10 -SBI", sender = "JD-SBIINB"))
        assertFalse(e.rawExcerpt!!.contains("52,345"))
    }

    @Test fun personalContactCannotTriggerGenericBankTemplate() {
        assertIs<TextResult.NoTemplate>(sms("Rs 500 debited from my account for the cab, send half", sender = "Asha Verma"))
    }

    @Test fun appNotificationSentenceInTitle() {
        val r = parser.parse(NotificationText("com.phonepe.app", "Paid ₹2,000 to Ravi Kumar", "Tap to view details", postedAt = t0))
        assertEquals(200_000L, evidence(r).amountPaise)
    }

    @Test fun bigTextPreferred() {
        val r = parser.parse(NotificationText("com.google.android.apps.nbu.paisa.user", "Google Pay", "You paid ₹150…", bigText = "You paid ₹150 to Chai Wala", postedAt = t0))
        assertEquals("Chai Wala", evidence(r).counterpartyRaw)
    }

    @Test fun emptyTextIgnored() =
        assertEquals(TextResult.NoTemplate, parser.parse(NotificationText(samsung, "AD-SBIUPI", "  ", postedAt = t0)))

    @Test fun vpaPayeeMovesToVpa() {
        val e = evidence(sms("Rs.199.00 debited from A/c XX1234 for UPI AutoPay mandate to musicbox@ybl. UPI Ref 412345678908. -SBI"))
        assertNull(e.counterpartyRaw)
        assertEquals("musicbox@ybl", e.vpa)
    }

    @Test fun unparsedWhenSpecificSenderWordingChanged() {
        val r = sms("SBI: your account ending 1234 saw a payment of one hundred rupees", sender = "VM-SBICRD")
        assertIs<TextResult.Unparsed>(r)
    }
}
