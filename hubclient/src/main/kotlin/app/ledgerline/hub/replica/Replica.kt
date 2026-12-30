package app.ledgerline.hub.replica

import app.ledgerline.hub.Ledgerline
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/**
 * The replica the Mac's worker keeps (hub-architecture.md section 9 "Sent"; worker
 * `src/replica/schema.ts`): the owner's whole ledger, with names, UPI ids, references and notes, because
 * the assistant that reads it is theirs alone. Field names and limits match the worker's zod schemas.
 *
 * Never sent, and impossible to express here: PINs, passwords, one-time codes, and raw notification,
 * screen or mail text. [Minimiser] keeps every text to one capped line, and [Minimiser.assertClean]
 * refuses to emit a forbidden key, belt and braces.
 *
 * Money is integer paise; time is epoch millis UTC (transactions at minute precision).
 */
object ReplicaEntity {
    const val TRANSACTION = "transaction"
    const val GOAL = "goal"
    const val WISH = "wish"
    const val ACCOUNT = "account"
    const val POCKET = "pocket"
    const val SPLIT_BALANCE = "split_balance"
    const val MONTH_AGG = "month_agg"
    const val CATEGORY = "category"
    val ALL = listOf(ACCOUNT, POCKET, GOAL, WISH, SPLIT_BALANCE, MONTH_AGG, CATEGORY, TRANSACTION)
}

@Serializable
data class ReplicaTransaction(
    /** Keyed hash of the ledger's id. */
    val id: String,
    val ts: Long,
    val amountPaise: Long,
    /** "debit" or "credit" */
    val direction: String,
    /** "success", "failed" or "pending" */
    val status: String = "success",
    val accountAlias: String? = null,
    val category: String? = null,
    val merchant: String? = null,
    val merchantKind: String? = null,
    val personLabel: String? = null,
    val method: String? = null,
    val tags: List<String> = emptyList(),
    val confidence: Double = 0.7,
    val splitId: String? = null,
    val goalId: String? = null,
    val upiId: String? = null,
    /** The bank's reference (UTR/RRN). */
    val reference: String? = null,
    val note: String? = null,
    /** Where it was seen: "SMS", "GMAIL", "ACCESSIBILITY", ... */
    val seenIn: List<String> = emptyList(),
    val needsReview: Boolean = false,
)

@Serializable
data class ReplicaGoal(
    val id: String,
    val name: String,
    val targetPaise: Long,
    val savedPaise: Long = 0,
    val targetDate: Long? = null,
    val priority: Int = 0,
    val reason: String? = null,
    val dailySetAsidePaise: Long? = null,
)

@Serializable
data class ReplicaWish(
    val id: String,
    val name: String,
    val pricePaise: Long,
    val wantLevel: Int = 3,
    val goalId: String? = null,
    /** https links only; anything else is dropped by the worker too. */
    val link: String? = null,
    /** BUY_NOW, PLAN or SOMEDAY from the phone's planner. */
    val lane: String? = null,
    val planDailyPaise: Long? = null,
    val planByDate: Long? = null,
)

@Serializable
data class ReplicaAccount(
    val id: String,
    /** "Slice", "SBI": a nickname, never a number. */
    val alias: String,
    /** bank, card, wallet, credit_line or cash */
    val kind: String = "bank",
    val balancePaise: Long? = null,
    val asOf: Long? = null,
    val last4: String? = null,
)

/** [kind]: SPEND, INCOME, TRANSFER or SAVING. */
@Serializable data class ReplicaCategory(val id: String, val name: String, val kind: String = "SPEND", val monthlyBudgetPaise: Long? = null)

@Serializable data class ReplicaPocket(val id: String, val name: String, val balancePaise: Long)

/** Positive: they owe the owner. Negative: the owner owes them. */
@Serializable data class ReplicaSplitBalance(val id: String, val personLabel: String, val netPaise: Long)

@Serializable
data class ReplicaMonthAgg(
    val id: String,
    /** yyyy-MM */
    val month: String,
    val category: String,
    val debitPaise: Long,
    val creditPaise: Long = 0,
    val count: Int = 0,
)

@Serializable data class PlanBill(val name: String, val amountPaise: Long, val dueAt: Long)

/** The phone's deterministic plan block (worker `PlanSchema`); the worker never computes these. */
@Serializable
data class ReplicaPlan(
    val asOf: Long,
    val safeToSpendTodayPaise: Long,
    val saveTodayPaise: Long,
    val spentTodayPaise: Long,
    val freeCashAfterBillsPaise: Long,
    val bufferPaise: Long,
    val nextIncomeAt: Long? = null,
    val streakDays: Int = 0,
    val buyNowMaxPaise: Long? = null,
    val somedayAbovePaise: Long? = null,
    val dailySavePacePaise: Long? = null,
    val bills: List<PlanBill> = emptyList(),
    val smallWins: List<String> = emptyList(),
)

/** Everything the phone wants the Mac to hold right now. Built by the app from its LedgerBook. */
data class ReplicaSnapshot(
    val transactions: List<ReplicaTransaction> = emptyList(),
    val goals: List<ReplicaGoal> = emptyList(),
    val wishes: List<ReplicaWish> = emptyList(),
    val accounts: List<ReplicaAccount> = emptyList(),
    val pockets: List<ReplicaPocket> = emptyList(),
    val splitBalances: List<ReplicaSplitBalance> = emptyList(),
    val monthAggs: List<ReplicaMonthAgg> = emptyList(),
    val plan: ReplicaPlan? = null,
    val categories: List<ReplicaCategory> = emptyList(),
) {
    /** entity -> (id -> minimised JSON), in a stable order. */
    fun entities(): Map<String, Map<String, JsonObject>> {
        fun <T> enc(ser: KSerializer<T>, items: List<T>, clean: (T) -> T, id: (T) -> String) =
            items.map(clean).associate { id(it) to Minimiser.assertClean(Ledgerline.json.encodeToJsonElement(ser, it).jsonObject) }
        return linkedMapOf(
            ReplicaEntity.ACCOUNT to enc(ReplicaAccount.serializer(), accounts, Minimiser::clean) { it.id },
            ReplicaEntity.POCKET to enc(ReplicaPocket.serializer(), pockets, Minimiser::clean) { it.id },
            ReplicaEntity.GOAL to enc(ReplicaGoal.serializer(), goals, Minimiser::clean) { it.id },
            ReplicaEntity.WISH to enc(ReplicaWish.serializer(), wishes, Minimiser::clean) { it.id },
            ReplicaEntity.SPLIT_BALANCE to enc(ReplicaSplitBalance.serializer(), splitBalances, Minimiser::clean) { it.id },
            ReplicaEntity.MONTH_AGG to enc(ReplicaMonthAgg.serializer(), monthAggs, Minimiser::clean) { it.id },
            ReplicaEntity.CATEGORY to enc(ReplicaCategory.serializer(), categories, Minimiser::clean) { it.id },
            ReplicaEntity.TRANSACTION to enc(ReplicaTransaction.serializer(), transactions, Minimiser::clean) { it.id },
        )
    }

    fun planJson(): JsonObject? = plan?.let { Minimiser.assertClean(Ledgerline.json.encodeToJsonElement(ReplicaPlan.serializer(), Minimiser.clean(it)).jsonObject) }
}

/**
 * Keeps what is sent well-formed: one capped line per text without control characters (the worker's
 * `cleanLine`), sane ranges, and no forbidden key.
 */
object Minimiser {
    private const val MINUTE = 60_000L
    private val CONTROL = Regex("[\\u0000-\\u001f\\u007f-\\u009f\\u200b-\\u200f\\u202a-\\u202e\\u2066-\\u2069\\ufeff]")
    private val HTTPS_LINK = Regex("^https://[^\\s@]+$", RegexOption.IGNORE_CASE)

    /** Keys that must never appear anywhere in a replica payload (worker `FORBIDDEN_KEYS`). */
    val FORBIDDEN_KEYS = setOf(
        "pin", "upiPin", "password", "otp", "cvv", "rawExcerpt", "raw", "rawText", "notificationText", "screenText",
        "location", "lat", "lng",
    )

    /** One line, control characters removed, at most [max] characters. */
    fun line(s: String?, max: Int): String? {
        if (s == null) return null
        val t = s.replace(CONTROL, " ").replace(Regex("\\s+"), " ").trim()
        if (t.isEmpty()) return null
        return if (t.length > max) t.take(max - 1).trimEnd() + "…" else t
    }

    private fun req(s: String, max: Int) = line(s, max) ?: "?"

    fun minute(ts: Long): Long = Math.floorDiv(ts, MINUTE) * MINUTE

    fun clean(t: ReplicaTransaction) = t.copy(
        ts = minute(t.ts),
        amountPaise = t.amountPaise.coerceAtLeast(0),
        direction = if (t.direction == "credit") "credit" else "debit",
        status = t.status.takeIf { it in setOf("success", "failed", "pending") } ?: "success",
        accountAlias = line(t.accountAlias, 24),
        category = line(t.category, 32),
        merchant = line(t.merchant, 40),
        merchantKind = line(t.merchantKind, 24),
        personLabel = line(t.personLabel, 40),
        method = line(t.method, 16),
        tags = t.tags.mapNotNull { line(it, 24) }.take(8),
        confidence = t.confidence.coerceIn(0.0, 1.0),
        upiId = line(t.upiId, 80),
        reference = line(t.reference, 40),
        note = line(t.note, 200),
        seenIn = t.seenIn.take(12),
    )

    fun clean(g: ReplicaGoal) = g.copy(name = req(g.name, 40), reason = line(g.reason, 120), priority = g.priority.coerceIn(0, 100))
    fun clean(w: ReplicaWish) = w.copy(
        name = req(w.name, 60),
        wantLevel = w.wantLevel.coerceIn(1, 5),
        link = w.link?.takeIf { it.length <= 300 && HTTPS_LINK.matches(it) },
        lane = w.lane?.takeIf { it in setOf("BUY_NOW", "PLAN", "SOMEDAY") },
    )
    fun clean(a: ReplicaAccount) = a.copy(
        alias = req(a.alias, 24),
        kind = a.kind.takeIf { it in setOf("bank", "card", "wallet", "credit_line", "cash") } ?: "bank",
    )
    fun clean(c: ReplicaCategory) = c.copy(name = req(c.name, 32))
    fun clean(p: ReplicaPocket) = p.copy(name = req(p.name, 32))
    fun clean(s: ReplicaSplitBalance) = s.copy(personLabel = req(s.personLabel, 40))
    fun clean(m: ReplicaMonthAgg) = m.copy(category = req(m.category, 32))
    fun clean(p: ReplicaPlan) = p.copy(
        bills = p.bills.take(50).map { it.copy(name = req(it.name, 32)) },
        smallWins = p.smallWins.mapNotNull { line(it, 60) }.take(10),
        streakDays = p.streakDays.coerceIn(0, 10_000),
    )

    /** Throws if a forbidden key appears anywhere in [o]. The DTOs make that impossible; this keeps it so. */
    fun assertClean(o: JsonObject): JsonObject {
        fun walk(e: JsonElement) {
            when (e) {
                is JsonObject -> e.forEach { (k, v) ->
                    check(k !in FORBIDDEN_KEYS) { "replica payload carries forbidden key $k" }
                    walk(v)
                }
                is JsonArray -> e.forEach(::walk)
                is JsonPrimitive -> Unit
            }
        }
        walk(o)
        return o
    }
}
