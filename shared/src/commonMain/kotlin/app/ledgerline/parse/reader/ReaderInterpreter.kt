package app.ledgerline.parse.reader

import app.ledgerline.core.Account
import app.ledgerline.core.AccountKind
import app.ledgerline.core.AccountResolver
import app.ledgerline.core.Direction
import app.ledgerline.core.Evidence
import app.ledgerline.core.Source
import app.ledgerline.core.TxnStatus
import app.ledgerline.parse.ParsedEvidence
import app.ledgerline.parse.ParserVersion
import app.ledgerline.parse.common.AccountHint
import app.ledgerline.parse.common.Fingerprint
import app.ledgerline.parse.common.IstTime
import app.ledgerline.parse.common.Money
import app.ledgerline.parse.common.Patterns
import app.ledgerline.parse.common.Redactor
import app.ledgerline.parse.common.TextNorm

/**
 * Turns the reader's quotes into Evidence and balance readings. The model decided what each amount
 * means; this checks facts only: the quote is in the text, the amount parses, the account is one
 * the owner has. Anything that doesn't fully hold up is marked doubtful (the owner reviews it) or
 * refused. Deterministic: the same answer always gives the same evidence ids.
 */
class ReaderInterpreter(private val accounts: List<Account>) {
    private val live = accounts.filterNot { it.archived }
    private val resolver = AccountResolver(accounts)

    fun interpret(u: UnreadText, redacted: RedactedText, items: List<ReadItem>): Reading {
        val ctx = Context(u, redacted)
        val evidence = ArrayList<ParsedEvidence>()
        val balances = ArrayList<BalanceReading>()
        var refused = 0
        for (item in items) {
            val q = ctx.check(item)
            when {
                q == null -> refused++
                item.type == "balance" -> ctx.balance(item, q)?.let { balances += it } ?: run { refused++ }
                item.type == "transfer" -> evidence += ctx.transfer(item, q)
                item.type == "payment" -> evidence += ctx.payment(item, q)
                else -> refused++
            }
        }
        // One text never reports the same movement twice (the same id would be a duplicate anyway).
        return Reading(evidence.distinctBy { it.evidence.id }, balances.distinctBy { it.accountId to it.paise }, refused)
    }

    /** An item's quotes with the real identifiers back in, all found in the original text. */
    private class Quotes(
        val paise: Long, val decimals: Boolean, val basis: String, val party: String?, val account: String?,
        val toAccount: String?, val time: String?, val reference: String?, val sure: Boolean,
    )

    private inner class Context(val u: UnreadText, val redacted: RedactedText) {
        private val hay = TextNorm.collapse(u.text)
        private val source = ReadSource.of(u.app)
        private val evidenceSource = when (u.kind) {
            ReadKind.EMAIL -> Source.GMAIL
            ReadKind.SCREEN -> Source.ACCESSIBILITY
            ReadKind.NOTIFICATION -> Source.NOTIFICATION
        }
        private var emitted = 0

        fun check(i: ReadItem): Quotes? {
            var lost = false
            fun q(raw: String?): String? {
                if (raw.isNullOrBlank()) return null
                val v = TextNorm.collapse(redacted.restore(raw))
                return if (hay.contains(v)) v else { lost = true; null }
            }
            val amount = q(i.amount)?.takeIf { wholeNumber(hay, it) } ?: return null
            val basis = q(i.basis) ?: return null
            val paise = Money.parseBalance(amount)?.takeIf { it > 0 || i.type == "balance" } ?: return null
            val party = q(i.party)
            val account = q(i.account)
            val toAccount = q(i.toAccount)
            val time = q(i.time)
            val reference = q(i.reference)
            // A picture can turn the rupee sign into a digit: without the sign the amount is a guess.
            val hasSign = Money.AMOUNT_WITH_CURRENCY.containsMatchIn(amount)
            return Quotes(paise, '.' in amount.dropWhile { !it.isDigit() }, basis, party, account, toAccount, time, reference, i.sure && !lost && hasSign)
        }

        fun balance(i: ReadItem, q: Quotes): BalanceReading? {
            if (!q.sure) return null // never overwrite a balance with a guess
            val a = account(q.account, i.accountKind, ownWhenUnnamed = i.accountKind == "main") ?: return null
            if (a.kind == AccountKind.CARD) return null // what a card shows may be its limit or its due
            return BalanceReading(a.id, q.paise, q.decimals, at(q) ?: u.at, source.app)
        }

        fun payment(i: ReadItem, q: Quotes): List<ParsedEvidence> {
            val direction = direction(i)
            val status = status(i)
            val linked = i.accountKind == "linked"
            val hint = AccountHint.normalise(q.account, null, source.ownAccount.takeUnless { linked || i.accountKind == "pot" })
            val vpa = Patterns.vpa(q.party)
            val party = TextNorm.cleanCounterparty(q.party?.takeUnless { vpa != null && it.trim().equals(vpa, ignoreCase = true) })
            val sure = q.sure && direction != null && status != null && timeKnown(q)
            return listOf(evidence(q, direction ?: Direction.DEBIT, status ?: TxnStatus.PENDING, hint, party, vpa, sure, leg = ""))
        }

        /**
         * A move between the owner's own accounts is two sightings, a debit and a credit, which the
         * ledger pairs into one transfer ([app.ledgerline.core.Transfers]). When only one end is
         * known, that end alone is recorded and the owner is asked.
         */
        fun transfer(i: ReadItem, q: Quotes): List<ParsedEvidence> {
            val status = status(i)
            if (status == TxnStatus.FAILED) return emptyList() // nothing moved
            val near = account(q.account, i.accountKind, ownWhenUnnamed = i.accountKind == null || i.accountKind == "main")
            val far = account(q.toAccount, i.toAccountKind, ownWhenUnnamed = i.toAccountKind == "main")
            val out = i.direction != "in"
            val from = if (out) near else far
            val to = if (out) far else near
            val s = status ?: TxnStatus.PENDING
            if (from == null || to == null || from.id == to.id) {
                val known = from ?: to
                val credit = known != null && from == null
                val other = TextNorm.cleanCounterparty(if (credit == out) q.account else q.toAccount)
                return listOf(evidence(q, if (credit) Direction.CREDIT else Direction.DEBIT, s, known?.let(::hintFor), other, null, sure = false, leg = "t"))
            }
            val sure = q.sure && i.direction != null && status != null && timeKnown(q, transfer = true)
            // Each leg names the other account, so a round-up is never taken for a payment of the same amount.
            return listOf(
                evidence(q, Direction.DEBIT, s, hintFor(from), to.name, null, sure, leg = "t"),
                evidence(q, Direction.CREDIT, s, hintFor(to), from.name, null, sure, leg = "t"),
            )
        }

        private fun direction(i: ReadItem) = when (i.direction) { "out" -> Direction.DEBIT; "in" -> Direction.CREDIT; else -> null }
        private fun status(i: ReadItem) = when (i.status) {
            "success" -> TxnStatus.CONFIRMED; "pending" -> TxnStatus.PENDING; "failed" -> TxnStatus.FAILED; else -> null
        }

        private fun at(q: Quotes): Long? = q.time?.let { IstTime.find(it, u.at) }?.takeIf { it <= u.at + CLOCK_SLACK_MS }

        /**
         * A mail or notification is dated by its arrival. A screen isn't: it may show an old payment, so
         * its own time is needed. A round-up shares its screen with the payment, whose time is usually quoted there.
         */
        private fun timeKnown(q: Quotes, transfer: Boolean = false) =
            u.kind != ReadKind.SCREEN || at(q) != null || (transfer && IstTime.find(u.text, u.at) != null)

        private fun evidence(
            q: Quotes, direction: Direction, status: TxnStatus, account: String?, party: String?, vpa: String?, sure: Boolean, leg: String,
        ): ParsedEvidence {
            val when_ = at(q) ?: (if (leg == "t" && u.kind == ReadKind.SCREEN) IstTime.find(u.text, u.at)?.takeIf { it <= u.at + CLOCK_SLACK_MS } else null) ?: u.at
            // A mail or notification names its evidence; a screen is named by what it shows, so re-reading it adds nothing.
            val ref = u.ref?.let { if (emitted == 0) it else "$it#r$emitted" }
                ?: Fingerprint.of(u.app, leg, direction.name, status.name, q.paise.toString(), TextNorm.key(party ?: vpa), TextNorm.key(q.reference), (when_ / 60_000).toString())
            emitted++
            val e = Evidence(
                id = "ev_" + Fingerprint.of(evidenceSource.name, ref), source = evidenceSource, sourceRef = ref,
                direction = direction, amountPaise = q.paise, accountHint = account, counterpartyRaw = party, vpa = vpa,
                utr = Patterns.utr(q.reference), occurredAt = when_, seenAt = u.at, status = status, app = source.app,
                rawExcerpt = Redactor.excerpt(q.basis), parserVersion = ParserVersion.reader(source.app, VERSION, sure),
            )
            return ParsedEvidence(e, if (sure) 0.85 else 0.5, "reader")
        }

        /** The owner's account a quote names. [kind] is the model's judgement; a pot is never taken for the app's own account. */
        private fun account(quote: String?, kind: String?, ownWhenUnnamed: Boolean): Account? {
            val named = quote?.let { resolver.resolve(it) ?: resolver.resolve(AccountHint.normalise(it)) }?.let { id -> live.first { it.id == id } }
            val pots = live.filter { !it.spendable && it.kind != AccountKind.CARD }
            return when (kind) {
                "pot" -> named?.takeIf { it in pots } ?: pots.singleOrNull()
                "main" -> named?.takeIf { it !in pots } ?: own().takeIf { ownWhenUnnamed && !contradicts(quote, it) }
                "linked" -> named?.takeIf { it.id != own()?.id }
                else -> named ?: own().takeIf { ownWhenUnnamed && quote == null }
            }
        }

        private fun own(): Account? = resolver.resolve(source.ownAccount)?.let { id -> live.first { it.id == id } }

        /** The quote shows a last four that isn't this account's. */
        private fun contradicts(quote: String?, a: Account?): Boolean {
            val digits = quote?.let { Patterns.LAST4.find(it)?.groupValues?.get(1) } ?: return false
            return a?.last4 != null && a.last4 != digits
        }

        private fun hintFor(a: Account): String = listOf(a.name, a.id).first { resolver.resolve(it) == a.id || it == a.id }
    }

    companion object {
        const val VERSION = 1
        private const val CLOCK_SLACK_MS = 10 * 60_000L

        /** Whether [amount] stands in [text] as a whole number ("₹2" is not in "₹25"). */
        internal fun wholeNumber(text: String, amount: String): Boolean {
            var i = text.indexOf(amount)
            while (i >= 0) {
                val before = text.substring(0, i)
                val after = text.substring(i + amount.length)
                val cutBefore = amount.first().isDigit() && Regex("""[0-9][.,]?$""").containsMatchIn(before)
                val cutAfter = amount.last().isDigit() && Regex("""^[.,]?[0-9]""").containsMatchIn(after)
                if (!cutBefore && !cutAfter) return true
                i = text.indexOf(amount, i + 1)
            }
            return false
        }
    }
}
