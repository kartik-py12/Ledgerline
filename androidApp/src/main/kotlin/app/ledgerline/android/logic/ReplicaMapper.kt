package app.ledgerline.android.logic

import app.ledgerline.core.AccountKind
import app.ledgerline.core.Direction
import app.ledgerline.core.Transaction
import app.ledgerline.core.TxnStatus
import app.ledgerline.core.goals.Planner
import app.ledgerline.core.store.LedgerBook
import app.ledgerline.hub.WhatIfResult
import app.ledgerline.hub.replica.PlanBill
import app.ledgerline.hub.replica.ReplicaAccount
import app.ledgerline.hub.replica.ReplicaGoal
import app.ledgerline.hub.replica.ReplicaMonthAgg
import app.ledgerline.hub.replica.ReplicaPlan
import app.ledgerline.hub.replica.ReplicaSnapshot
import app.ledgerline.hub.replica.ReplicaTransaction
import app.ledgerline.hub.replica.ReplicaWish
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.number
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Builds the minimised replica (hub-architecture.md section 9) from the phone's ledger.
 *
 * - Transaction ids are replaced by keyed hashes. The ledger's own ids derive from evidence
 *   fingerprints, which can be brute-forced back to a UTR; the Mac gets HMAC(installKey, id)
 *   instead, stable across syncs so updates and deletes line up. [ReplicaResult.txnIdOf] maps them
 *   back when an insight card refers to a transaction.
 * - The payee shown is a display name built from the counterparty after identifiers were removed
 *   (a raw "chai.wala@okaxis" would otherwise turn into the words "Chai Wala Okaxis"), by
 *   [Payees.scrub], the same scrub the watch and the payment notification use. A person (a friend
 *   paid over UPI) never goes by name: only a stable pseudonym in personLabel ([Payees.forMac]).
 * - Nothing from Transaction.vpa, utr, accountId (beyond the account's nickname), evidenceIds or
 *   note is read.
 * - 18 months in detail; older months go as per-category monthly totals.
 */
class ReplicaMapper(
    /**
     * Read on first use, not at app start: the key is unwrapped from the Keystore, and a Keystore
     * hiccup must fail a sync (retried later), not the process (review finding 4). Never regenerated here.
     */
    installKey: () -> ByteArray,
    private val zone: TimeZone = TimeZone.of(app.ledgerline.core.time.Days.DEFAULT_ZONE),
    private val detailDays: Int = 548,
) {
    constructor(installKey: ByteArray, zone: TimeZone = TimeZone.of(app.ledgerline.core.time.Days.DEFAULT_ZONE), detailDays: Int = 548) :
        this({ installKey }, zone, detailDays)

    // lazy rethrows and tries again on the next use when the provider throws.
    private val installKey: ByteArray by lazy(installKey)

    private val days = app.ledgerline.core.time.Days(zone)

    data class ReplicaResult(val snapshot: ReplicaSnapshot, val txnIdOf: Map<String, String>)

    fun opaqueTxnId(ledgerId: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(installKey, "HmacSHA256"))
        val h = mac.doFinal(ledgerId.toByteArray(Charsets.UTF_8))
        return "t_" + h.take(10).joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    fun map(book: LedgerBook, now: Long): ReplicaResult {
        val inputs = book.moneyInputs()
        val today = book.model.today(inputs, now)
        val pace = book.model.savingsPace(inputs, now)
        val categories = inputs.categories.associateBy { it.id }
        val accounts = inputs.accounts.filterNot { it.archived }
        val accountNames = accounts.associate { it.id to it.name }
        val cutoff = now - detailDays * 86_400_000L

        val back = HashMap<String, String>()
        val recent = mutableListOf<ReplicaTransaction>()
        val old = mutableListOf<Transaction>()
        for (t in book.ledger.transactions()) {
            if (t.occurredAt < cutoff) { old += t; continue }
            val id = opaqueTxnId(t.id)
            back[id] = t.id
            val payee = Payees.forMac(t, t.categoryId?.let { categories[it] }, ::opaqueTxnId)
            recent += ReplicaTransaction(
                id = id,
                ts = t.occurredAt,
                amountPaise = t.amountPaise,
                direction = if (t.direction == Direction.CREDIT) "credit" else "debit",
                status = when (t.status) {
                    TxnStatus.CONFIRMED -> "success"
                    TxnStatus.PENDING -> "pending"
                    TxnStatus.FAILED, TxnStatus.REVERSED -> "failed"
                },
                accountAlias = t.accountId?.let { accountNames[it] },
                category = t.categoryId?.let { categories[it]?.name },
                merchant = payee.merchant,
                personLabel = payee.personLabel,
                method = if (t.vpa != null) "upi" else null,
                confidence = t.confidence,
                splitId = t.splitId,
            )
        }

        val balances = book.model.balances(inputs, now)
        val wishPlans = book.wishlistPlan(now).associateBy { it.wish.id }
        val dailyByGoal = today.saveBreakdown.associate { it.goalId to it.dailyPaise }

        val snapshot = ReplicaSnapshot(
            transactions = recent,
            goals = inputs.goals.map { g ->
                ReplicaGoal(
                    id = g.id, name = g.name, targetPaise = g.targetPaise, savedPaise = g.savedPaise,
                    targetDate = g.targetDate?.let(::startOf), priority = g.priority.coerceIn(0, 100), reason = g.reason,
                    dailySetAsidePaise = dailyByGoal[g.id],
                )
            },
            wishes = book.store.wishes().filter { it.boughtTxnId == null }.map { w ->
                val plan = wishPlans[w.id]?.answer
                ReplicaWish(
                    id = w.id, name = w.name, pricePaise = w.pricePaise, wantLevel = w.wantLevel, goalId = w.goalId, link = w.link,
                    lane = plan?.lane?.name, planDailyPaise = plan?.dailySetAsidePaise, planByDate = plan?.readyBy?.let(::startOf),
                )
            },
            accounts = accounts.map { a ->
                ReplicaAccount(
                    id = a.id, alias = a.name,
                    kind = when (a.kind) { AccountKind.BANK -> "bank"; AccountKind.CARD -> "card"; AccountKind.WALLET -> "wallet"; AccountKind.CASH -> "cash" },
                    balancePaise = balances[a.id], asOf = now,
                )
            },
            monthAggs = monthAggs(old, categories.mapValues { it.value.name }),
            plan = ReplicaPlan(
                asOf = now,
                safeToSpendTodayPaise = today.safeToSpendTodayPaise,
                saveTodayPaise = today.saveTodayPaise,
                spentTodayPaise = today.spentTodayPaise.coerceAtLeast(0),
                freeCashAfterBillsPaise = today.freeCashPaise,
                bufferPaise = today.bufferPaise.coerceAtLeast(0),
                nextIncomeAt = today.nextIncome?.date?.let(::startOf),
                streakDays = today.streakDays,
                buyNowMaxPaise = today.freeCashNowPaise.coerceAtLeast(0),
                somedayAbovePaise = (today.freeCashNowPaise.coerceAtLeast(0) + pace.perDayPaise.coerceAtLeast(0) * Planner.SOMEDAY_DAYS),
                dailySavePacePaise = pace.perDayPaise.coerceAtLeast(0),
                bills = today.billsBeforeIncome.map { PlanBill(it.name, it.amountPaise, startOf(it.dueDate)) },
                smallWins = today.wins.map { it.message },
            ),
        )
        return ReplicaResult(snapshot, back)
    }

    /** The worker's what-if, answered by the phone's own planner (one plan engine). */
    fun whatIf(book: LedgerBook, amountPaise: Long, byDate: Long?, now: Long): WhatIfResult {
        val inputs = book.moneyInputs()
        val today = book.model.today(inputs, now)
        val target = byDate?.let { days.dateOf(it) }
        val a = Planner.canIAfford("this", amountPaise, today, book.model.savingsPace(inputs, now), targetDate = target)
        return WhatIfResult(
            amountPaise = amountPaise,
            lane = a.lane.name,
            dailySetAsidePaise = a.dailySetAsidePaise,
            byDate = a.readyBy?.let(::startOf),
            freeCashAfterPaise = today.freeCashNowPaise - amountPaise,
            keepsBuffer = today.freeCashNowPaise - amountPaise >= 0,
        )
    }

    private fun startOf(d: LocalDate): Long = d.atStartOfDayIn(zone).toEpochMilliseconds()

    private fun monthAggs(old: List<Transaction>, catNames: Map<String, String>): List<ReplicaMonthAgg> {
        data class Acc(var debit: Long = 0, var credit: Long = 0, var count: Int = 0)
        val m = sortedMapOf<Pair<String, String>, Acc>(compareBy({ it.first }, { it.second }))
        for (t in old) {
            if (!t.countsInTotals) continue
            val dt = days.dateOf(t.occurredAt)
            val month = "%04d-%02d".format(dt.year, dt.month.number)
            val cat = t.categoryId?.let { catNames[it] } ?: "Uncategorised"
            val a = m.getOrPut(month to cat) { Acc() }
            if (t.direction == Direction.DEBIT) a.debit += t.amountPaise else a.credit += t.amountPaise
            a.count++
        }
        return m.map { (k, a) -> ReplicaMonthAgg("m_${k.first}_${opaqueTxnId(k.second).takeLast(8)}", k.first, k.second, a.debit, a.credit, a.count) }
    }

    companion object {
        /** Display name with identifiers removed first; null when nothing readable is left. Same as [Payees.scrub]. */
        fun merchantName(counterparty: String?): String? = Payees.scrub(counterparty)
    }
}
