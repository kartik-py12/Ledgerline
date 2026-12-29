package app.ledgerline.core.split

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * How an amount is divided among members. All weights are integers so the Kotlin app and the
 * TypeScript sharing server get the same paise (shared vectors in docs/vectors/splits.json).
 */
@Serializable
sealed interface SplitMethod {
    /** Everyone listed pays the same. */
    @Serializable @SerialName("equal")
    data object Equal : SplitMethod

    /** Fixed paise per member; must sum to the total. */
    @Serializable @SerialName("exact")
    data class Exact(val amounts: Map<String, Long>) : SplitMethod

    /** Basis points per member (100% = 10000); must sum to exactly 10000. */
    @Serializable @SerialName("percent")
    data class Percent(val basisPoints: Map<String, Long>) : SplitMethod

    /** Integer shares per member (e.g. 2 for a couple); must not all be zero. */
    @Serializable @SerialName("shares")
    data class Shares(val shares: Map<String, Long>) : SplitMethod
}

/** Stable error codes, identical to the server's. */
enum class SplitError {
    EMPTY_MEMBERS, DUPLICATE_MEMBER, NEGATIVE_TOTAL, NEGATIVE_WEIGHT, ZERO_WEIGHTS,
    PERCENT_SUM, EXACT_SUM, UNKNOWN_MEMBER, OVERFLOW, UNBALANCED, BAD_PAYERS,
}

class SplitException(val code: SplitError, message: String = code.name) : IllegalArgumentException(message)

/** One member's part, in member order. */
@Serializable
data class SharePart(val memberId: String, val paise: Long)

/** A debt-settling payment suggested by [Splits.simplify]. */
@Serializable
data class Transfer(val from: String, val to: String, val amountPaise: Long)

@Serializable
data class SplitMember(val id: String, val name: String, val isMe: Boolean = false)

@Serializable
data class SplitGroup(val id: String, val name: String, val members: List<SplitMember>, val createdAt: Long = 0) {
    val memberIds: List<String> get() = members.map { it.id }
}

/**
 * A shared expense. [paidBy] says who put money in (usually one payer for the whole amount);
 * [members] are the people it is split between, in a stable order (the group's order by default).
 */
@Serializable
data class Expense(
    val id: String,
    val groupId: String,
    val description: String,
    val totalPaise: Long,
    val paidBy: Map<String, Long>,
    val members: List<String>,
    val method: SplitMethod = SplitMethod.Equal,
    val at: Long = 0,
    val txnId: String? = null,
) {
    companion object {
        fun paidByOne(id: String, groupId: String, description: String, totalPaise: Long, payer: String, members: List<String>, method: SplitMethod = SplitMethod.Equal, at: Long = 0, txnId: String? = null) =
            Expense(id, groupId, description, totalPaise, mapOf(payer to totalPaise), members, method, at, txnId)
    }
}

/** Money paid directly from one member to another to settle up. */
@Serializable
data class Settlement(val id: String, val groupId: String, val from: String, val to: String, val amountPaise: Long, val at: Long = 0)

object Splits {
    /**
     * Totals above this are rejected so `total * weight` cannot overflow a Long: with shares up to
     * [MAX_SHARE] the product stays below 2^63. It does not stay below 2^53, so the server must (and
     * does) compute with BigInt; a plain JS-number path would be wrong for large share weights.
     */
    const val MAX_TOTAL_PAISE: Long = 100_000_000_000L // ₹100 crore

    /**
     * Divides [totalPaise] among [members] (in that order). Weighted methods take
     * `floor(total * w / W)` each, then give the leftover paise one by one to the first members
     * (in member order) whose weight is above zero, so parts always sum to the total exactly.
     */
    fun allocate(totalPaise: Long, members: List<String>, method: SplitMethod): List<SharePart> {
        if (members.isEmpty()) throw SplitException(SplitError.EMPTY_MEMBERS)
        if (members.toSet().size != members.size) throw SplitException(SplitError.DUPLICATE_MEMBER)
        if (totalPaise < 0) throw SplitException(SplitError.NEGATIVE_TOTAL)
        if (totalPaise > MAX_TOTAL_PAISE) throw SplitException(SplitError.OVERFLOW)
        return when (method) {
            SplitMethod.Equal -> weighted(totalPaise, members, members.map { 1L })
            is SplitMethod.Shares -> weighted(totalPaise, members, weightsFor(members, method.shares, MAX_SHARE))
            is SplitMethod.Percent -> {
                val w = weightsFor(members, method.basisPoints, 10_000)
                if (w.sum() != 10_000L) throw SplitException(SplitError.PERCENT_SUM)
                weighted(totalPaise, members, w)
            }
            is SplitMethod.Exact -> {
                val w = weightsFor(members, method.amounts, MAX_TOTAL_PAISE)
                if (w.sum() != totalPaise) throw SplitException(SplitError.EXACT_SUM)
                members.mapIndexed { i, m -> SharePart(m, w[i]) }
            }
        }
    }

    private const val MAX_SHARE: Long = 1_000_000

    private fun weightsFor(members: List<String>, map: Map<String, Long>, max: Long): List<Long> {
        if (map.keys.any { it !in members }) throw SplitException(SplitError.UNKNOWN_MEMBER)
        val w = members.map { map[it] ?: 0L }
        if (w.any { it < 0 }) throw SplitException(SplitError.NEGATIVE_WEIGHT)
        if (w.any { it > max }) throw SplitException(SplitError.OVERFLOW)
        return w
    }

    private fun weighted(total: Long, members: List<String>, w: List<Long>): List<SharePart> {
        val sum = w.sum()
        if (sum <= 0L) throw SplitException(SplitError.ZERO_WEIGHTS)
        val base = LongArray(w.size) { i -> total * w[i] / sum }
        var rem = total - base.sum()
        for (i in w.indices) {
            if (rem == 0L) break
            if (w[i] > 0) { base[i]++; rem-- }
        }
        check(rem == 0L)
        return members.mapIndexed { i, m -> SharePart(m, base[i]) }
    }

    /**
     * Net balance per group member: positive means the group owes them, negative means they owe.
     * Every member of [members] appears (zero if untouched). Balances always sum to zero.
     */
    fun balances(members: List<String>, expenses: List<Expense>, settlements: List<Settlement> = emptyList()): Map<String, Long> {
        if (members.toSet().size != members.size) throw SplitException(SplitError.DUPLICATE_MEMBER)
        val bal = LinkedHashMap<String, Long>()
        members.forEach { bal[it] = 0L }
        fun add(m: String, v: Long) {
            val cur = bal[m] ?: throw SplitException(SplitError.UNKNOWN_MEMBER, "unknown member $m")
            bal[m] = cur + v
        }
        for (e in expenses) {
            if (e.paidBy.isEmpty() || e.paidBy.values.any { it < 0 } || e.paidBy.values.sum() != e.totalPaise) {
                throw SplitException(SplitError.BAD_PAYERS, "payers of ${e.id} must sum to the total")
            }
            for (m in e.members) if (m !in bal) throw SplitException(SplitError.UNKNOWN_MEMBER, "unknown member $m")
            for ((p, v) in e.paidBy) add(p, v)
            for (part in allocate(e.totalPaise, e.members, e.method)) add(part.memberId, -part.paise)
        }
        for (s in settlements) {
            if (s.amountPaise < 0) throw SplitException(SplitError.NEGATIVE_TOTAL)
            add(s.from, s.amountPaise)
            add(s.to, -s.amountPaise)
        }
        return bal
    }

    /**
     * Minimum cash flow: repeatedly the largest debtor pays the largest creditor the smaller of the
     * two amounts. Ties go to the member that comes first in [memberOrder] (the group's order).
     * Gives at most n-1 transfers and settles every balance exactly.
     */
    fun simplify(balances: Map<String, Long>, memberOrder: List<String> = balances.keys.toList()): List<Transfer> {
        if (balances.values.sum() != 0L) throw SplitException(SplitError.UNBALANCED)
        val order = memberOrder + balances.keys.filter { it !in memberOrder }.sorted()
        val bal = LinkedHashMap<String, Long>()
        for (m in order) bal[m] = balances[m] ?: 0L
        val out = ArrayList<Transfer>()
        while (true) {
            var creditor: String? = null
            var debtor: String? = null
            for (m in order) {
                val v = bal.getValue(m)
                if (v > 0 && (creditor == null || v > bal.getValue(creditor))) creditor = m
                if (v < 0 && (debtor == null || v < bal.getValue(debtor))) debtor = m
            }
            if (creditor == null || debtor == null) break
            val amount = minOf(bal.getValue(creditor), -bal.getValue(debtor))
            out.add(Transfer(debtor, creditor, amount))
            bal[creditor] = bal.getValue(creditor) - amount
            bal[debtor] = bal.getValue(debtor) + amount
        }
        return out
    }

    /** Balances and the simplified settle-up plan for a whole group. */
    fun settleUp(group: SplitGroup, expenses: List<Expense>, settlements: List<Settlement> = emptyList()): GroupSummary {
        val ids = group.memberIds
        val own = expenses.filter { it.groupId == group.id }
        val paid = settlements.filter { it.groupId == group.id }
        val b = balances(ids, own, paid)
        return GroupSummary(group.id, b, simplify(b, ids), own.sumOf { it.totalPaise })
    }

    /** What [memberId] is owed (positive) or owes (negative) across groups. */
    fun netFor(memberId: String, summaries: List<GroupSummary>): Long = summaries.sumOf { it.balances[memberId] ?: 0L }
}

@Serializable
data class GroupSummary(val groupId: String, val balances: Map<String, Long>, val transfers: List<Transfer>, val totalSpentPaise: Long)
