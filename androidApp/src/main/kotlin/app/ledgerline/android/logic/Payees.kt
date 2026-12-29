package app.ledgerline.android.logic

import app.ledgerline.core.Category
import app.ledgerline.core.CategoryKind
import app.ledgerline.core.Names
import app.ledgerline.core.Transaction
import app.ledgerline.core.category.Categories
import app.ledgerline.hub.replica.Minimiser

/**
 * The one payee minimiser for everything that leaves the ledger (review findings 16 and 17):
 * the watch's Recent rows, the new-payment notification (which bridges to the watch) and the Mac
 * replica all use [scrub], so one payee reads the same everywhere and no surface leaks an
 * identifier another one hides. The Mac additionally never gets a friend's name: [forMac] turns a
 * person into a stable pseudonym ("Person 3fa2") in the replica's personLabel.
 */
object Payees {
    /** Display name with identifiers removed first (UPI ids, masked accounts, long digit runs, their labels); null when nothing readable is left. */
    fun scrub(counterparty: String?): String? {
        val scrubbed = counterparty?.let(Minimiser::redact)?.replace("[redacted]", " ")
            ?.replace(LABELS, " ") ?: return null
        return Names.display(scrubbed)?.let { Minimiser.line(it, 40) }
    }

    /** What the Mac gets for a payee: a merchant name, or for a person only a pseudonym. */
    data class ForMac(val merchant: String?, val personLabel: String?)

    /** [pseudonym] maps a normalised name to stable opaque text (the replica's keyed hash). */
    fun forMac(t: Transaction, category: Category?, pseudonym: (String) -> String): ForMac {
        val name = scrub(t.counterparty)
        if (!isPerson(t, category, name)) return ForMac(name, null)
        val key = Names.normalise(name ?: t.vpa ?: return ForMac(null, null))
        return ForMac(null, "Person " + pseudonym("person:$key").filter { it.isLetterOrDigit() }.takeLast(4))
    }

    /**
     * A payment to or from a person rather than a business: the People or a transfer category, or,
     * uncategorised, a UPI payment whose payee reads like a personal name (two or three words of
     * letters, no business word) and whose UPI id has no merchant marker. Errs toward "person": a
     * shop mistaken for a person only loses its name on the Mac.
     */
    fun isPerson(t: Transaction, category: Category?, scrubbedName: String? = scrub(t.counterparty)): Boolean {
        if (category != null) {
            if (category.id == Categories.PEOPLE || category.kind == CategoryKind.TRANSFER) return true
            if (category.id != Categories.OTHER) return false
        }
        val vpa = t.vpa?.lowercase() ?: return false
        val local = vpa.substringBefore('@')
        if (MERCHANT_VPA.any { local.contains(it) } || local.count { it.isDigit() } >= 6) return false
        val words = scrubbedName?.split(' ')?.filter { it.isNotBlank() } ?: return true // only a UPI id: treat as a person
        if (words.size !in 1..3 || words.any { w -> w.any { !it.isLetter() && it != '.' } }) return false
        return words.none { it.lowercase().trimEnd('.') in BUSINESS_WORDS }
    }

    private val LABELS = Regex("\\b(a/c|a/c no\\.?|acct|account|ref|ref no\\.?|utr|rrn|txn id|upi ref)\\b", RegexOption.IGNORE_CASE)

    private val MERCHANT_VPA = listOf("paytmqr", "bharatpe", "merchant", "store", "shop", "razorpay", "payu", "biz", "billdesk", "cashfree")

    private val BUSINESS_WORDS = setOf(
        "shack", "cafe", "café", "store", "stores", "mart", "shop", "shoppe", "foods", "food", "kitchen", "restaurant", "hotel", "dhaba",
        "enterprises", "enterprise", "traders", "trading", "services", "service", "pvt", "ltd", "llp", "india", "pharmacy", "medical",
        "medicals", "chemist", "bakery", "bakers", "sweets", "canteen", "juice", "chai", "tea", "coffee", "salon", "garments", "electronics",
        "mobile", "mobiles", "petrol", "fuel", "station", "agency", "agencies", "centre", "center", "general", "kirana", "supermarket",
        "hub", "point", "corner", "express", "solutions", "technologies", "tech", "studio", "gym", "fitness", "clinic", "hospital",
        "school", "college", "academy", "wala", "wale", "bhandar", "dairy", "fruits", "vegetables", "pan", "paan", "travels", "tours",
        "cabs", "auto", "motors", "books", "stationery", "xerox", "laundry", "bank", "card", "rent", "bill", "recharge",
    )
}
