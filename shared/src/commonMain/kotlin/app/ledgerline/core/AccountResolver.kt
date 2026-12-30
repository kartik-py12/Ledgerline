package app.ledgerline.core

/**
 * Resolves free-text account hints from evidence ("XX1234", "A/c *1234", "Slice", "SBI savings")
 * to an [Account.id]. Ambiguous or unknown hints resolve to null (neutral for matching).
 */
class AccountResolver(accounts: List<Account>) {
    private val accounts = accounts.filterNot { it.archived }

    fun resolve(hint: String?): String? {
        if (hint.isNullOrBlank()) return null
        val h = hint.trim().lowercase()
        exact(h)?.let { return it }
        val digits = lastFourDigits(h)
        if (digits != null) {
            val byLast4 = accounts.filter { it.last4 == digits }
            if (byLast4.size == 1) return byLast4[0].id
            if (byLast4.size > 1) return null
        }
        val words = h.split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }.toSet()
        val byWord = accounts.filter { a -> labels(a).any { it in words } }
        return byWord.singleOrNull()?.id
    }

    private fun exact(h: String): String? =
        accounts.filter { a -> labels(a).any { it == h } }.singleOrNull()?.id

    private fun labels(a: Account): List<String> =
        (listOf(a.id, a.name) + a.aliases).map { it.trim().lowercase() }.filter { it.isNotEmpty() }

    private fun lastFourDigits(h: String): String? {
        val m = Regex("(\\d{4})(?!.*\\d)").find(h) ?: return null
        return m.groupValues[1]
    }
}
