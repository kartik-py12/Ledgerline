package app.ledgerline.android.logic

import app.ledgerline.core.Account
import app.ledgerline.core.Category
import app.ledgerline.core.Evidence
import app.ledgerline.core.Source
import app.ledgerline.core.Transaction
import app.ledgerline.core.TxnStatus
import app.ledgerline.sync.PaymentNotificationContract
import app.ledgerline.sync.WatchMapper

/**
 * Decides which new payments get the "new payment" notification that Wear OS bridges to the watch,
 * and what it says (PaymentNotificationContract is the checklist). Pure; the Android notifier only
 * renders [Alert]s.
 *
 * Rules: only payments captured by the phone (not a watch quick add, contract item 7, and not one the
 * owner typed in the app); only ones that happened recently (a ledger rebuild or the first load never
 * floods the watch); a failed payment is not news. Payments within the contract's group window
 * collapse into one summary.
 */
class PaymentAlerts(private val recentMs: Long = 30 * 60_000L) {
    data class Alert(
        val txnId: String,
        val title: String,
        val text: String,
        val vibration: LongArray,
        val choices: List<PaymentNotificationContract.Choice>,
        val at: Long,
    )

    data class Batch(val alerts: List<Alert>, val summary: String?)

    private var known: Set<String>? = null
    private var lastAt: Long? = null
    private var groupCount = 0
    private var groupTotal = 0L

    /**
     * Call after every ledger refresh with all transactions and their evidence. The first call only
     * learns what exists. [leftTodayPaise] is today's allowance after these payments.
     */
    @Synchronized
    fun update(
        txns: List<Transaction>,
        evidenceOf: (String) -> List<Evidence>,
        leftTodayPaise: Long,
        accounts: List<Account>,
        categories: List<Category>,
        now: Long,
    ): Batch {
        val ids = txns.map { it.id }.toSet()
        val before = known
        known = ids
        if (before == null) return Batch(emptyList(), null)
        val fresh = txns.filter { t ->
            t.id !in before && t.status != TxnStatus.FAILED && now - t.occurredAt in 0..recentMs && capturedByPhone(evidenceOf(t.id))
        }.sortedBy { it.occurredAt }
        if (fresh.isEmpty()) return Batch(emptyList(), null)
        val alerts = fresh.map { t ->
            val account = accounts.firstOrNull { it.id == t.accountId }?.let { WatchMapper.shortName(it) }
            Alert(
                txnId = t.id,
                title = PaymentNotificationContract.title(t.amountPaise, t.counterparty?.let { ReplicaMapper.merchantName(it) }),
                text = PaymentNotificationContract.text(account, leftTodayPaise),
                vibration = PaymentNotificationContract.vibration(leftTodayPaise),
                choices = PaymentNotificationContract.categoryChoices(categories, listOfNotNull(t.categoryId)),
                at = t.occurredAt,
            )
        }
        // A running group: payments within the window of the previous one join it (contract item 6).
        if (PaymentNotificationContract.joinsGroup(lastAt, fresh.first().occurredAt)) {
            groupCount += fresh.size; groupTotal += fresh.sumOf { it.amountPaise }
        } else {
            groupCount = fresh.size; groupTotal = fresh.sumOf { it.amountPaise }
        }
        lastAt = fresh.last().occurredAt
        val summary = if (groupCount > 1) PaymentNotificationContract.groupSummary(groupCount, groupTotal) else null
        return Batch(alerts, summary)
    }

    companion object {
        /**
         * True when at least one sighting came from capture (screen, notification, mail, statement).
         * Watch quick adds and payments typed in the app are MANUAL only, so they never alert.
         */
        fun capturedByPhone(evidence: List<Evidence>): Boolean = evidence.any { it.source != Source.MANUAL }
    }
}
