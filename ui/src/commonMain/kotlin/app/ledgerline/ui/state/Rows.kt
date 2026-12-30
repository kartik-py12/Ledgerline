package app.ledgerline.ui.state

import app.ledgerline.core.Account
import app.ledgerline.core.Category
import app.ledgerline.core.CategoryKind
import app.ledgerline.core.Direction
import app.ledgerline.core.Names
import app.ledgerline.core.Source
import app.ledgerline.core.Transaction
import app.ledgerline.core.TxnStatus
import app.ledgerline.core.category.Categories
import app.ledgerline.core.money.Bill
import app.ledgerline.core.split.Splits
import app.ledgerline.ui.Fmt
import app.ledgerline.ui.data.GroupData
import app.ledgerline.ui.data.LedgerRepository

/** One ledger row as the screens draw it (design.md 2.2). Plain data; no store access in components. */
data class RowModel(
    val txnId: String,
    val title: String,
    /** "9:43 AM · Food & drinks · Slice". */
    val meta: String,
    /** True when the category is missing and [meta] carries "Needs a category". */
    val needsCategory: Boolean,
    val amountPaise: Long,
    val credit: Boolean,
    /** Failed or reversed: drawn struck through in ink3 with [statusTag] under it. */
    val struck: Boolean,
    val statusTag: String?,
    /** Source letters (S N E B M), in the order they were seen. */
    val sources: List<Char>,
    val confidence: Double,
    val needsReview: Boolean,
    /** Optional third line ("Split 4 ways · your share ₹600"). */
    val tagLine: String?,
    /** Stamp text: initials, or a mono mark ("⇄" own transfer, "↺" refund, "!" failed). */
    val stamp: String,
    val stampMono: Boolean,
    val person: Boolean,
    val occurredAt: Long,
    val countsAsSpend: Boolean,
    /** Money moved between your own accounts: ink2, "⇄", no "+", left out of In and Out. */
    val ownTransfer: Boolean = false,
)

/** Lookups shared by every row in one build. */
class RowContext(val repo: LedgerRepository) {
    val categories: Map<String, Category> = repo.categories().associateBy { it.id }
    val accounts: Map<String, Account> = repo.accounts().associateBy { it.id }
    private val inputs = repo.inputs()
    val bills: List<Bill> = inputs.bills
    val billIds: Set<String> = repo.model.billPaymentIds(inputs)
    val groups: List<GroupData> = repo.groups()
    val today = repo.today().date
    private val people: Set<String> = (groups.flatMap { g -> g.group.members.filterNot { it.isMe }.map { Names.normalise(it.name) } } +
        bills.filter { it.categoryId == Categories.RENT }.mapNotNull { it.payeeName?.let(Names::normalise) }).toSet()

    fun accountShort(id: String?): String? {
        val a = accounts[id] ?: return null
        return when {
            a.name.startsWith("SBI Savings") -> "SBI"
            else -> a.name.substringBefore(' ').ifEmpty { a.name }
        }
    }

    fun isPerson(name: String?): Boolean = name != null && Names.normalise(name) in people

    fun isDayToDay(t: Transaction): Boolean = repo.model.isDayToDaySpend(t, inputs, billIds)

    fun isOwnTransfer(t: Transaction): Boolean = categories[t.categoryId]?.kind == CategoryKind.TRANSFER

    /**
     * [txns] with every own-account transfer once: where both halves are listed, the one that received
     * goes and [row] draws the one that sent as "Slice to SBI". A half that needs a look stays visible.
     */
    fun foldTransfers(txns: List<Transaction>): List<Transaction> {
        val byId = txns.associateBy { it.id }
        return txns.filterNot { t -> t.direction == Direction.CREDIT && !t.needsReview && repo.transferPeer(t.id)?.let(byId::get)?.needsReview == false }
    }

    /** The received half of the transfer [t] sent, or null. */
    fun receivedHalf(t: Transaction): Transaction? =
        if (t.direction == Direction.DEBIT) repo.transferPeer(t.id)?.let(repo::transaction) else null

    /** Rows for a list of payments, one per transfer. */
    fun rows(txns: List<Transaction>): List<RowModel> {
        val ids = txns.mapTo(HashSet()) { it.id }
        val folded = foldTransfers(txns)
        val kept = folded.mapTo(HashSet()) { it.id }
        return folded.map { t ->
            val other = receivedHalf(t)?.takeIf { it.id in ids && it.id !in kept }
            if (other == null) row(t) else transferRow(t, other)
        }
    }

    private fun transferRow(sent: Transaction, received: Transaction): RowModel {
        val r = row(sent)
        val from = accountShort(sent.accountId)
        val to = accountShort(received.accountId)
        val seen = (repo.evidenceOf(sent.id) + repo.evidenceOf(received.id)).sortedBy { it.seenAt }.map { letter(it.source) }.distinct()
        return r.copy(
            title = if (from != null && to != null) "$from to $to" else r.title,
            meta = listOfNotNull(Fmt.time(sent.occurredAt), categories[sent.categoryId]?.name).joinToString(" · "),
            sources = seen,
            person = false,
        )
    }

    fun row(t: Transaction, showDate: Boolean = false): RowModel {
        val evidence = repo.evidenceOf(t.id)
        val sources = evidence.sortedBy { it.seenAt }.map { letter(it.source) }.distinct()
        val cat = categories[t.categoryId]
        val title = displayName(t)
        val credit = t.direction == Direction.CREDIT
        val needsCategory = cat == null && !credit && t.status != TxnStatus.FAILED
        val when_ = if (showDate) "${Fmt.shortDate(Fmt.date(t.occurredAt))}, ${Fmt.time(t.occurredAt)}" else Fmt.time(t.occurredAt)
        val catText = when {
            cat != null -> cat.name
            credit -> "Received"
            t.status == TxnStatus.FAILED -> "Not counted"
            else -> "Needs a category"
        }
        val meta = listOfNotNull(when_, catText, accountShort(t.accountId)).joinToString(" · ")
        val struck = t.status == TxnStatus.FAILED || t.status == TxnStatus.REVERSED
        val statusTag = when (t.status) { TxnStatus.FAILED -> "Declined"; TxnStatus.REVERSED -> "Reversed"; TxnStatus.PENDING -> "Pending"; else -> null }
        val (stamp, mono) = when {
            t.status == TxnStatus.FAILED -> "!" to true
            cat?.kind == CategoryKind.TRANSFER -> "⇄" to true
            cat?.id == Categories.REFUND -> "↺" to true
            else -> app.ledgerline.ui.components.initials(title) to false
        }
        return RowModel(
            txnId = t.id, title = title, meta = meta, needsCategory = needsCategory, amountPaise = t.amountPaise, credit = credit,
            struck = struck, statusTag = statusTag, sources = sources, confidence = t.confidence, needsReview = t.needsReview,
            tagLine = tagLine(t), stamp = stamp, stampMono = mono, person = isPerson(title), occurredAt = t.occurredAt,
            countsAsSpend = isDayToDay(t),
            ownTransfer = isOwnTransfer(t),
        )
    }

    fun displayName(t: Transaction): String {
        val raw = t.counterparty ?: t.vpa?.let { Names.display(Names.vpaName(it)) } ?: if (t.direction == Direction.CREDIT) "Money in" else "No payee"
        return titleCase(raw)
    }

    private fun tagLine(t: Transaction): String? {
        if (t.needsReview) {
            val other = repo.evidenceOf(t.id).sortedBy { it.occurredAt }.drop(1).firstOrNull()
            return if (other != null) "Maybe the same as ${Fmt.shortDate(Fmt.date(other.occurredAt))}, ${Fmt.time(other.occurredAt)}" else "Needs a look"
        }
        if (t.status == TxnStatus.REVERSED) {
            val back = repo.evidenceOf(t.id).filter { it.status == TxnStatus.REVERSED }.maxOfOrNull { it.occurredAt }
            return if (back != null) "Money came back ${Fmt.shortDate(Fmt.date(back))}" else "Money came back"
        }
        if (t.status == TxnStatus.FAILED && t.note != null) return t.note
        t.splitId?.let { sid ->
            val g = groups.firstOrNull { gd -> gd.expenses.any { it.id == sid } }
            val e = g?.expenses?.firstOrNull { it.id == sid }
            if (e != null) {
                val share = Splits.allocate(e.totalPaise, e.members, e.method).firstOrNull { it.memberId == "me" }?.paise ?: 0
                return "Split ${e.members.size} ways · your share ${Fmt.whole(share)}"
            }
        }
        if (t.direction == Direction.CREDIT) {
            for (g in groups) {
                val s = g.settlements.firstOrNull { it.to == "me" && it.amountPaise == t.amountPaise && kotlin.math.abs(it.at - t.occurredAt) < 86_400_000L }
                if (s != null) return "Settled up: ${g.group.name}"
            }
        }
        if (t.id in billIds) {
            val bill = bills.firstOrNull { it.isPaidBy(t) }
            val isToday = Fmt.date(t.occurredAt) == today
            return when {
                bill?.autopay == true && isToday -> "Autopay bill · already in today's plan, not counted as spent"
                bill?.autopay == true -> "Autopay bill"
                isToday -> "Bill · counted in today's plan"
                else -> "Bill"
            }
        }
        return null
    }

    companion object {
        fun letter(s: Source): Char = when (s) {
            Source.ACCESSIBILITY -> 'S'
            Source.NOTIFICATION -> 'N'
            Source.GMAIL -> 'E'
            Source.ACCOUNT_AGGREGATOR -> 'B'
            Source.MANUAL -> 'M'
        }

        fun sourceWord(s: Source): String = when (s) {
            Source.ACCESSIBILITY -> "Screen"
            Source.NOTIFICATION -> "Notification"
            Source.GMAIL -> "Email"
            Source.ACCOUNT_AGGREGATOR -> "Bank statement"
            Source.MANUAL -> "Manual"
        }

        /** "CAMPUS CANTEEN" -> "Campus Canteen"; mixed case is kept. */
        fun titleCase(s: String): String {
            if (s.any { it.isLowerCase() }) return s
            return s.lowercase().split(' ').joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }
        }
    }
}

/** Groups rows by local day, newest first, with the day's out total. */
data class DayGroup(val date: kotlinx.datetime.LocalDate, val label: String, val outPaise: Long, val inPaise: Long, val rows: List<RowModel>, val noSpend: Boolean)
