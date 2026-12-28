package app.ledgerline.android.logic

import java.math.BigDecimal
import java.net.URI
import java.net.URLDecoder

/**
 * Checks a settle-up link before it is handed to a UPI app: `upi://pay`, a payee address, INR,
 * a positive amount, and only the standard parameters. Pure (java.net.URI) so it is unit tested.
 */
object UpiLink {
    private val ALLOWED = setOf("pa", "pn", "am", "tn", "cu", "tr", "mc")

    /** Null when the link is acceptable, otherwise why not. */
    fun problem(url: String): String? {
        val u = runCatching { URI(url.trim()) }.getOrNull() ?: return "not a link"
        if (!u.scheme.equals("upi", ignoreCase = true)) return "not a UPI payment link"
        val ssp = u.rawSchemeSpecificPart ?: return "not a UPI payment link"
        if (!ssp.startsWith("//pay?") && !ssp.startsWith("pay?")) return "not a UPI payment link"
        val q = ssp.substringAfter('?').split('&').filter { it.isNotEmpty() }.associate {
            URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('=', ""), "UTF-8")
        }
        if (q.keys.any { it !in ALLOWED }) return "unexpected parameter"
        if (q["pa"].isNullOrBlank() || '@' !in q.getValue("pa")) return "no payee"
        q["cu"]?.let { if (it != "INR") return "not rupees" }
        q["am"]?.let { a -> val v = a.toBigDecimalOrNull() ?: return "bad amount"; if (v <= BigDecimal.ZERO) return "bad amount" }
        return null
    }
}
