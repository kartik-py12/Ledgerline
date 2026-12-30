package app.ledgerline.parse.email

import app.ledgerline.parse.text.TextResult
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

class GmailPayloadTest {
    // "Your A/C XXXXX1234 has a credit by transfer of Rs 100.00 on 28/12/26 by RAVI KUMAR." base64url, no padding
    private val plainB64 = "WW91ciBBL0MgWFhYWFgxMjM0IGhhcyBhIGNyZWRpdCBieSB0cmFuc2ZlciBvZiBScyAxMDAuMDAgb24gMjgvMTIvMjYgYnkgUkFWSSBLVU1BUi4"

    private val message = """
      {"id":"18c0ffee00000002","threadId":"t1","historyId":"777","internalDate":"1798436700000",
       "payload":{"mimeType":"multipart/alternative","headers":[
          {"name":"From","value":"SBI Alerts <alerts@sbi.co.in>"},{"name":"Subject","value":"Credit alert"}],
        "parts":[
          {"mimeType":"text/plain","filename":"","body":{"size":10,"data":"$plainB64"}},
          {"mimeType":"application/pdf","filename":"statement.pdf","body":{"attachmentId":"att1"}}]}}
    """.trimIndent()

    @Test fun decodesFullMessage() {
        val m = GmailPayload.decodeMessage(message)!!
        assertEquals("18c0ffee00000002", m.id)
        assertEquals("Credit alert", m.subject)
        assertEquals(1_798_436_700_000L, m.internalDate)
        assertEquals("Your A/C XXXXX1234 has a credit by transfer of Rs 100.00 on 28/12/26 by RAVI KUMAR.", m.bodyText)
    }

    @Test fun decodedMessageParses() {
        val r = EmailParser().parse(GmailPayload.decodeMessage(message)!!)
        assertEquals("RAVI KUMAR", assertIs<TextResult.Matched>(r).items.single().evidence.counterpartyRaw)
    }

    @Test fun badJsonIsNull() = assertNull(GmailPayload.decodeMessage("{oops"))
    @Test fun missingIdIsNull() = assertNull(GmailPayload.decodeMessage("""{"internalDate":"1"}"""))

    @Test fun listAndToken() = assertEquals(listOf("a", "b") to "tok",
        GmailPayload.decodeList("""{"messages":[{"id":"a","threadId":"x"},{"id":"b"}],"nextPageToken":"tok"}"""))

    @Test fun historyAddedIds() {
        val h = GmailPayload.decodeHistory("""{"history":[{"id":"1","messagesAdded":[{"message":{"id":"m1"}},{"message":{"id":"m2"}}]},{"id":"2","messagesAdded":[{"message":{"id":"m1"}}]}],"historyId":"900"}""")
        assertEquals(listOf("m1", "m2"), h.addedIds); assertEquals("900", h.historyId); assertNull(h.nextPageToken)
    }

    @Test fun base64Padded() = assertEquals("hi?", GmailPayload.decodeBase64Url("aGk_"))
    @Test fun base64StandardAlphabetAccepted() = assertEquals("hi?", GmailPayload.decodeBase64Url("aGk/"))
}
