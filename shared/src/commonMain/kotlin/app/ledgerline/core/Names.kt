package app.ledgerline.core

/**
 * Name normalisation and similarity used by the matcher and category rules.
 * Pure and deterministic; the same functions must give the same answers on every platform.
 */
object Names {
    private val noise = setOf(
        "pvt", "private", "ltd", "limited", "llp", "inc", "co", "the", "and",
        "india", "in", "upi", "payment", "payments", "paid", "pay", "to", "from", "by",
        "mr", "mrs", "ms", "shri", "smt", "via", "ref", "txn", "order", "online", "www", "com",
    )

    /** Lowercase, non-alphanumerics to spaces, digit-only tokens and noise words dropped, single spaces. */
    fun normalise(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        val sb = StringBuilder(raw.length)
        for (ch in raw.lowercase()) sb.append(if (ch.isLetterOrDigit()) ch else ' ')
        return sb.toString().split(' ')
            .filter { it.isNotEmpty() && it !in noise && !it.all(Char::isDigit) }
            .joinToString(" ")
    }

    /** Local part of a VPA as a name ("chai.wala@okaxis" -> "chai wala"). */
    fun vpaName(vpa: String?): String = normalise(vpa?.substringBefore('@'))

    fun normaliseVpa(vpa: String?): String? = vpa?.trim()?.lowercase()?.takeIf { it.isNotEmpty() && '@' in it }

    fun normaliseUtr(utr: String?): String? =
        utr?.filter { it.isLetterOrDigit() }?.uppercase()?.takeIf { it.length >= 6 }

    /**
     * Similarity of two already-normalised names in 0..1: the larger of token overlap
     * (prefix-tolerant, over the shorter name) and the Dice coefficient of character bigrams
     * with spaces removed. Empty input gives 0.
     */
    fun similarity(a: String, b: String): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        if (a == b) return 1.0
        val ca = a.replace(" ", "")
        val cb = b.replace(" ", "")
        if (ca == cb) return 1.0
        val ta = a.split(' ')
        val tb = b.split(' ')
        val (short, long) = if (ta.size <= tb.size) ta to tb else tb to ta
        val hits = short.count { s -> long.any { l -> tokensMatch(s, l) } }
        val overlap = hits.toDouble() / short.size
        return maxOf(overlap, dice(ca, cb))
    }

    private fun tokensMatch(a: String, b: String): Boolean =
        a == b || (minOf(a.length, b.length) >= 4 && (a.startsWith(b) || b.startsWith(a)))

    private fun dice(a: String, b: String): Double {
        if (a.length < 2 || b.length < 2) return if (a == b) 1.0 else 0.0
        val counts = HashMap<String, Int>()
        for (i in 0 until a.length - 1) counts.merge(a.substring(i, i + 2), 1, Int::plus)
        var inter = 0
        for (i in 0 until b.length - 1) {
            val g = b.substring(i, i + 2)
            val c = counts[g] ?: 0
            if (c > 0) { inter++; counts[g] = c - 1 }
        }
        return 2.0 * inter / ((a.length - 1) + (b.length - 1))
    }

    /** Display form: the normalised name in title case ("CHAI WALA STORE" -> "Chai Wala Store"). */
    fun display(raw: String?): String? {
        val n = normalise(raw)
        if (n.isEmpty()) return raw?.trim()?.takeIf { it.isNotEmpty() }
        return n.split(' ').joinToString(" ") { t -> t.replaceFirstChar { it.uppercaseChar() } }
    }
}

private fun <K> HashMap<K, Int>.merge(key: K, value: Int, f: (Int, Int) -> Int) {
    val old = this[key]
    this[key] = if (old == null) value else f(old, value)
}
