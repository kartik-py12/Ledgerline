package app.ledgerline.core

import kotlin.math.abs

/**
 * Finds moves between the owner's own accounts: a debit on account A and a credit of the same amount
 * on account B (A != B), close in time. Such a pair is one transfer, not spending plus income
 * (SBI to Slice, a savings sweep, paying the SBI Card bill when the card's credit is captured).
 *
 * Deterministic: depends only on the set of transactions and accounts. Debits are taken in
 * (time, first evidence) order and each takes the nearest free credit.
 */
object Transfers {
    fun pair(
        txns: Collection<Transaction>,
        accounts: List<Account>,
        windowMs: Long,
        namedWindowMs: Long,
    ): Map<String, String> {
        val live = accounts.filterNot { it.archived }.associateBy { it.id }
        if (live.size < 2) return emptyMap()
        val resolver = AccountResolver(accounts)
        fun eligible(t: Transaction) = t.countsInTotals && t.accountId in live && TxnFields.CATEGORY !in t.userEditedFields
        val order = compareBy<Transaction>({ it.occurredAt }, { it.evidenceIds.firstOrNull() ?: it.id })
        val debits = txns.filter { it.direction == Direction.DEBIT && eligible(it) }.sortedWith(order)
        val credits = txns.filter { it.direction == Direction.CREDIT && eligible(it) }
            .groupBy { it.amountPaise }.mapValues { (_, v) -> v.sortedWith(order) }
        val used = HashSet<String>()
        val out = HashMap<String, String>()
        for (d in debits) {
            var best: Transaction? = null
            var bestDt = Long.MAX_VALUE
            for (c in credits[d.amountPaise].orEmpty()) {
                if (c.id in used || c.accountId == d.accountId) continue
                val dt = abs(c.occurredAt - d.occurredAt)
                val named = names(resolver, d, c.accountId) || names(resolver, c, d.accountId)
                if (dt > (if (named) namedWindowMs else windowMs)) continue
                if (dt < bestDt) { best = c; bestDt = dt }
            }
            if (best != null) { used.add(best.id); out[d.id] = best.id; out[best.id] = d.id }
        }
        return out
    }

    /** Whether [t]'s counterparty or VPA names the account [accountId] (e.g. a payment to "SBI Card"). */
    private fun names(resolver: AccountResolver, t: Transaction, accountId: String?): Boolean {
        if (accountId == null) return false
        return resolver.resolve(t.counterparty) == accountId || resolver.resolve(Names.vpaName(t.vpa).ifEmpty { null }) == accountId
    }
}
