package app.ledgerline.parse.reader

import app.ledgerline.parse.common.Patterns

/**
 * A text with its identifiers replaced by placeholders, plus what they stood for. Only [text] is
 * sent to the Mac; [originals] stays on the phone and puts the real values back into the answer.
 */
data class RedactedText(val text: String, val originals: Map<String, String>) {
    /** [quote] with the placeholders it contains replaced by the real values. */
    fun restore(quote: String): String = PLACEHOLDER.replace(quote) { originals[it.value] ?: it.value }

    private companion object {
        val PLACEHOLDER = Regex("""\[(?:MAIL|UPI|NUM|CODE)[0-9]+]""")
    }
}

/**
 * Hides what identifies people or accounts, or could be a secret, before a text leaves the phone:
 * email addresses, UPI ids, phone numbers, card and account numbers (including partly masked ones
 * that show more than the last four), any run of 9+ digits (UTRs), and codes near a one-time-code
 * or PIN word. Names, amounts, dates and a masked last four stay, because they are what is read.
 */
object ReaderRedactor {
    /** What the worker accepts in one text. */
    const val MAX_CHARS = 6000

    private val LINK = Regex("""\bhttps?://\S+""", RegexOption.IGNORE_CASE)
    // C0/C1 controls (not the line break), zero-width and bidi characters; the worker drops the same ones.
    private val CONTROL = Regex("[\\u0000-\\u0009\\u000b-\\u001f\\u007f-\\u009f\\u200b-\\u200f\\u202a-\\u202e\\u2066-\\u2069\\ufeff]")
    private val MAIL = Regex("""[A-Za-z0-9._%+\-]+@[A-Za-z0-9\-]+(?:\.[A-Za-z0-9\-]+)*\.[A-Za-z]{2,}""")
    private val VPA = Regex("""[A-Za-z0-9][A-Za-z0-9.\-_]*@[A-Za-z][A-Za-z0-9]+""")
    private val PHONE = Regex("""(?<![0-9.,])(?:\+?91[\s\-]?)?[6-9][0-9]{4}[\s\-]?[0-9]{5}(?![0-9])""")
    private val GROUPED = Regex("""(?<![0-9])[0-9]{4}(?:[ \-][0-9]{4}){2,}(?:[ \-]?[0-9]{1,4})?(?![0-9])""")
    private val HALF_MASKED = Regex("""(?<![0-9])[0-9]{2,8}[Xx*•]{2,}[0-9]{2,8}|(?<=[Xx*•]{2})[ \-]?[0-9]{5,8}(?![0-9])""")
    private val LONG = Regex("""[0-9]{9,}""")
    private val SECRET_WORD = Regex("""\b(?:OTP|one[\s\-]?time|pass(?:word|code)|verification\s+code|security\s+code|login\s+code|(?:UPI\s*)?M?PIN|CVV)\b""", RegexOption.IGNORE_CASE)
    private val CODE = Regex("""(?<![0-9.,Xx*•])(?:[0-9]{4,8}|[0-9]{3}[ \-][0-9]{3})(?![0-9]|[.,][0-9])""")
    private val CURRENCY_BEFORE = Regex("""(?:₹|Rs\.?|INR)\s*$""", RegexOption.IGNORE_CASE)
    private const val SECRET_REACH = 60

    /** The text as it is quoted against: no control characters or links, single spaces within a line. */
    fun clean(raw: String): String = raw.replace("\r\n", "\n").replace('\r', '\n').replace(CONTROL, " ").replace(LINK, " ")
        .lines().map { it.replace(Regex("""[ \t\u00A0]+"""), " ").trim() }.filter { it.isNotEmpty() }.joinToString("\n")

    fun redact(cleaned: String): RedactedText {
        val originals = LinkedHashMap<String, String>()
        val byValue = HashMap<String, String>()
        fun hide(kind: String, value: String): String = byValue.getOrPut("$kind|$value") {
            "[$kind${originals.size + 1}]".also { originals[it] = value }
        }
        var s = cleaned
        s = MAIL.replace(s) { hide("MAIL", it.value) }
        s = VPA.replace(s) { hide("UPI", it.value) }
        s = GROUPED.replace(s) { hide("NUM", it.value) }
        s = PHONE.replace(s) { hide("NUM", it.value) }
        s = LONG.replace(s) { hide("NUM", it.value) }
        s = HALF_MASKED.replace(s) { hide("NUM", it.value) }
        val near = SECRET_WORD.findAll(s).map { (it.range.first - SECRET_REACH)..(it.range.last + SECRET_REACH) }.toList()
        if (near.isNotEmpty()) {
            val before = s
            s = CODE.replace(s) { m ->
                val money = CURRENCY_BEFORE.containsMatchIn(before.substring(0, m.range.first))
                if (!money && near.any { m.range.first in it }) hide("CODE", m.value) else m.value
            }
        }
        return RedactedText(s.take(MAX_CHARS), originals)
    }

    /** Whether a UPI id, long number or phone number is still in [text] (tests, and a last check before sending). */
    fun leaks(text: String): Boolean = Patterns.VPA.containsMatchIn(text) || LONG.containsMatchIn(text) || PHONE.containsMatchIn(text)
}
