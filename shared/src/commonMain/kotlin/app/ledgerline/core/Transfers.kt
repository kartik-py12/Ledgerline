package app.ledgerline.core

import kotlin.math.abs

/**
 * Finds moves between the owner's own accounts: a debit on account A and a credit of the same amount
 * on account B (A != B), close in time. Such a pair is one transfer, not spending plus income
 * (SBI to Slice, a savings sweep, paying the SBI Card bill when the card's credit is captured).
 *
 * A shared UTR proves the pair. Two different UPI references prove two payments (money sent to someone
 * who sent it on), so those are never one transfer. Otherwise the legs closest in time go together.
 *
 * Deterministic: depends only on the set of transactions and accounts.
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
        class Candidate(val debit: Transaction, val credit: Transaction, val sameUtr: Boolean, val dt: Long)
        val candidates = ArrayList<Candidate>()
        for (d in debits) for (c in credits[d.amountPaise].orEmpty()) {
            if (c.accountId == d.accountId) continue
            val ud = Names.normaliseUtr(d.utr)
            val uc = Names.normaliseUtr(c.utr)
            val same = ud != null && ud == uc
            if (!same && isUpiRef(ud) && isUpiRef(uc)) continue
            val dt = abs(c.occurredAt - d.occurredAt)
            val named = same || names(resolver, d, c.accountId) || names(resolver, c, d.accountId)
            if (dt > (if (named) namedWindowMs else windowMs)) continue
            candidates += Candidate(d, c, same, dt)
        }
        // Closest first over all of them: an earlier payment must not take the credit of a later one.
        // The sort is stable, so ties keep the canonical order above.
        candidates.sortWith(compareBy({ !it.sameUtr }, { it.dt }))
        val out = HashMap<String, String>()
        for (x in candidates) {
            if (x.debit.id in out || x.credit.id in out) continue
            out[x.debit.id] = x.credit.id
            out[x.credit.id] = x.debit.id
        }
        return out
    }

    /** UPI and IMPS give both banks the same 12-digit reference; other references may differ per bank. */
    private fun isUpiRef(utr: String?): Boolean = utr != null && utr.length == 12 && utr.all { it.isDigit() }

    /** Whether [t]'s counterparty or VPA names the account [accountId] (e.g. a payment to "SBI Card"). */
    private fun names(resolver: AccountResolver, t: Transaction, accountId: String?): Boolean {
        if (accountId == null) return false
        return resolver.resolve(t.counterparty) == accountId || resolver.resolve(Names.vpaName(t.vpa).ifEmpty { null }) == accountId
    }
}
