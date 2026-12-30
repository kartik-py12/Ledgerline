package app.ledgerline.core

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Where a sighting of money movement came from. */
@Serializable
enum class Source { ACCESSIBILITY, NOTIFICATION, GMAIL, ACCOUNT_AGGREGATOR, MANUAL }

@Serializable
enum class Direction { DEBIT, CREDIT }

@Serializable
enum class TxnStatus { PENDING, CONFIRMED, FAILED, REVERSED }

/**
 * One sighting of a money movement. Immutable; the ledger is always rebuildable from evidence.
 * Money is paise, time is epoch millis UTC. `(source, sourceRef)` is unique.
 */
@Serializable
data class Evidence(
    val id: String,
    val source: Source,
    val sourceRef: String,
    val direction: Direction,
    val amountPaise: Long,
    val currency: String = "INR",
    val accountHint: String?,
    val counterpartyRaw: String?,
    val vpa: String?,
    val utr: String?,
    val occurredAt: Long,
    val seenAt: Long,
    val status: TxnStatus = TxnStatus.CONFIRMED,
    /** Package or app name that produced it (e.g. "slice", "phonepe"). */
    val app: String? = null,
    val rawExcerpt: String? = null,
    val parserVersion: String,
)

/** Ends [Evidence.parserVersion] when the parser wasn't sure (kept in the version so stored evidence needs no new column). */
const val DOUBT_MARK = "?"

/** A sighting its parser wasn't sure about. On its own it needs the owner's look; a sure sighting of the same payment settles it. */
val Evidence.doubtful: Boolean get() = parserVersion.endsWith(DOUBT_MARK)

/** A ledger row: one real-world payment, folded from one or more pieces of evidence. */
@Serializable
data class Transaction(
    val id: String,
    val direction: Direction,
    val amountPaise: Long,
    val accountId: String?,
    val counterparty: String?,
    val vpa: String?,
    val categoryId: String?,
    val occurredAt: Long,
    val utr: String?,
    val status: TxnStatus,
    val confidence: Double,
    val evidenceIds: List<String>,
    val needsReview: Boolean,
    val splitId: String? = null,
    val goalId: String? = null,
    val note: String? = null,
    val userEditedFields: Set<String> = emptySet(),
) {
    /** True when this row counts toward balances and totals (failed and reversed never do). */
    val countsInTotals: Boolean get() = status == TxnStatus.CONFIRMED || status == TxnStatus.PENDING
}

@Serializable
enum class AccountKind { BANK, CARD, WALLET, CASH }

/**
 * A money account the owner holds. [last4] and [aliases] let the matcher resolve evidence account hints
 * such as "XX1234", "A/c *1234", "Slice" or "SBI".
 */
@Serializable
data class Account(
    val id: String,
    val name: String,
    val kind: AccountKind = AccountKind.BANK,
    val last4: String? = null,
    val aliases: List<String> = emptyList(),
    val openingBalancePaise: Long = 0,
    /** Transactions at or after this instant move the balance; earlier ones are already in the opening balance. */
    val openingAt: Long = 0,
    /** Whether this account's balance is money the owner may spend from (credit cards: false). */
    val spendable: Boolean = true,
    val archived: Boolean = false,
)

/** A known payee or payer, used for display names and category rules. */
@Serializable
data class Counterparty(
    val id: String,
    val displayName: String,
    val vpa: String? = null,
    val aliases: List<String> = emptyList(),
    val categoryId: String? = null,
    val isPerson: Boolean = false,
)

@Serializable
enum class CategoryKind { SPEND, INCOME, TRANSFER, SAVING }

@Serializable
data class Category(
    val id: String,
    val name: String,
    val kind: CategoryKind = CategoryKind.SPEND,
    val emoji: String? = null,
    /** Optional monthly budget in paise, used for "category under budget" wins. */
    val monthlyBudgetPaise: Long? = null,
)

/** Capture switch: on, paused until a time, or off. */
@Serializable
sealed interface CaptureMode {
    @Serializable @SerialName("on")
    data object On : CaptureMode

    @Serializable @SerialName("paused")
    data class PausedUntil(val untilMillis: Long) : CaptureMode

    @Serializable @SerialName("off")
    data object Off : CaptureMode
}

/** Capture state plus the per-app quiet list (apps the owner never wants read). */
@Serializable
data class CaptureState(
    val mode: CaptureMode = CaptureMode.On,
    val quietApps: Set<String> = emptySet(),
) {
    /** A pause that has run out reads as [CaptureMode.On]. */
    fun effectiveMode(now: Long): CaptureMode = when (val m = mode) {
        is CaptureMode.PausedUntil -> if (now >= m.untilMillis) CaptureMode.On else m
        else -> m
    }

    fun isCapturing(app: String?, now: Long): Boolean {
        if (effectiveMode(now) != CaptureMode.On) return false
        return app == null || quietApps.none { it.equals(app, ignoreCase = true) }
    }

    fun pause(now: Long, durationMillis: Long): CaptureState {
        require(durationMillis > 0) { "pause duration must be positive" }
        return copy(mode = CaptureMode.PausedUntil(now + durationMillis))
    }

    fun resume(): CaptureState = copy(mode = CaptureMode.On)
    fun turnOff(): CaptureState = copy(mode = CaptureMode.Off)
    fun quiet(app: String): CaptureState = copy(quietApps = quietApps + app.lowercase())
    fun unquiet(app: String): CaptureState = copy(quietApps = quietApps.filterNot { it.equals(app, true) }.toSet())
}

/** What the matcher did with one piece of evidence. */
sealed interface IngestResult {
    /** Same (source, sourceRef) or id already present; nothing changed. */
    data class Duplicate(val existingEvidenceId: String) : IngestResult

    /** Folded into an existing transaction. [locked] when the transaction carries a UTR. */
    data class Attached(val txnId: String, val locked: Boolean) : IngestResult

    /** Folded in with a fuzzy score in the review band; the transaction needs review. */
    data class AttachedNeedsReview(val txnId: String, val score: Double) : IngestResult

    data class Created(val txnId: String) : IngestResult

    /**
     * The new evidence pulled an earlier transaction apart (typically a second, different UTR).
     * [txnId] holds the new evidence; [movedEvidenceIds] left [fromTxnId] for it.
     */
    data class Split(val txnId: String, val fromTxnId: String, val movedEvidenceIds: List<String>) : IngestResult
}

/** The spec's matcher entry point; [Ledger] implements it. */
interface Matcher {
    fun ingest(e: Evidence): IngestResult
}
