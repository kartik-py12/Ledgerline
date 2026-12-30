package app.ledgerline.ui.data

import app.ledgerline.core.Account
import app.ledgerline.core.CaptureState
import app.ledgerline.core.Category
import app.ledgerline.core.Evidence
import app.ledgerline.core.Transaction
import app.ledgerline.core.goals.AffordAnswer
import app.ledgerline.core.goals.Goal
import app.ledgerline.core.goals.WishPlan
import app.ledgerline.core.money.MoneyInputs
import app.ledgerline.core.money.MoneyModel
import app.ledgerline.core.money.TodayView
import app.ledgerline.core.split.Expense
import app.ledgerline.core.split.GroupSummary
import app.ledgerline.core.split.Settlement
import app.ledgerline.core.split.SplitGroup
import app.ledgerline.parse.health.HealthReport
import app.ledgerline.core.goals.Wish
import app.ledgerline.core.money.Bill
import app.ledgerline.core.money.Income
import app.ledgerline.core.store.AccountDraft
import app.ledgerline.core.store.BalanceCheck
import app.ledgerline.core.store.BillDraft
import app.ledgerline.core.store.GoalDraft
import app.ledgerline.core.store.IncomeDraft
import app.ledgerline.core.store.Problem
import app.ledgerline.core.store.SaveResult
import app.ledgerline.core.store.WishDraft
import kotlinx.coroutines.flow.StateFlow

/** One shared group with everything its screens need. */
data class GroupData(
    val group: SplitGroup,
    val expenses: List<Expense>,
    val settlements: List<Settlement>,
    val summary: GroupSummary,
    /** Member id to UPI id, for the settle-up hand-off. Synthetic in previews. */
    val vpas: Map<String, String> = emptyMap(),
)

/** Where a capture source stands, for the capture status screen. */
data class SourceHealth(
    val key: String,
    val lastSeenAt: Long?,
    val evidenceToday: Int,
    val stale: Boolean,
    val permissionGranted: Boolean,
)

/** A parser rule whose app probably changed its screen or wording. */
data class RuleAlert(val ruleId: String, val app: String, val misses: Int, val window: Int)

data class CaptureStatus(
    val state: CaptureState,
    val sources: List<SourceHealth>,
    val ruleAlerts: List<RuleAlert>,
    val report: HealthReport?,
    /** Payments captured today across sources. */
    val capturedToday: Int,
    /** Something about capture the owner should know, in one sentence. */
    val note: String? = null,
    /** The owner turned screen reading off for a bank app. */
    val bankMode: Boolean = false,
)

/** The item an afford answer is about. [onList]: already on the wishlist. */
data class WishRef(val name: String, val pricePaise: Long, val onList: Boolean, val dailyPaise: Long? = null, val readyByIso: String? = null)

enum class AskStage { READING_LEDGER, SEARCHING_WEB, WRITING }

sealed interface AskOutcome {
    /** A finished answer: [speech] is what the phone says aloud, [display] the card text. */
    data class Answer(
        val question: String,
        val speech: String,
        val display: String,
        val numbers: List<InsightNumber>,
        val fromMac: Boolean,
        val asOf: Long,
        val webChecked: Boolean = true,
        /** Caps verdict stamp ("PLAN FOR IT"), the same words as the Goals afford result. */
        val verdict: String? = null,
        /** The one figure the answer turns on; drawn highlighted ("₹261 a day"). Defaults to numbers.first(). */
        val keyFigure: InsightNumber? = null,
        /** Set when the answer is about buying something, so the sheet can offer the wishlist actions. */
        val wish: WishRef? = null,
    ) : AskOutcome

    /** Parsed on the phone with no AI ("250 chai from Slice"). */
    data class QuickAdded(val question: String, val amountPaise: Long, val what: String, val account: String?, val txnId: String) : AskOutcome

    /** Held until the Mac is reachable; the answer will arrive as a notification. */
    data class Held(val question: String, val state: HubState) : AskOutcome

    data class Failed(val question: String, val message: String) : AskOutcome
}

/**
 * Everything the phone screens read and do. Reads are synchronous snapshots (the Android app keeps
 * an in-memory [app.ledgerline.core.store.LedgerBook] warm); [version] bumps after every change so
 * presenters know to rebuild. Writes never move money: settling up hands a [UpiRequest] to a UPI app.
 */
interface LedgerRepository {
    val version: StateFlow<Long>
    val model: MoneyModel

    fun now(): Long
    fun inputs(): MoneyInputs
    fun today(): TodayView
    fun transactions(): List<Transaction>
    fun transaction(id: String): Transaction?
    fun evidenceOf(txnId: String): List<Evidence>
    /** The other half of a move between the owner's own accounts (Ledger.transferPeer). */
    fun transferPeer(txnId: String): String? = null
    fun accounts(): List<Account>
    fun balances(): Map<String, Long>
    /** What each account's own app last showed (LedgerBook.balanceChecks). */
    fun balanceChecks(): Map<String, BalanceCheck> = emptyMap()
    /** Accounts whose app showed a different balance than the payments add up to (LedgerBook.balanceGaps). */
    fun balanceGaps(): Map<String, Long> = emptyMap()
    fun categories(): List<Category>
    fun goals(): List<Goal>
    fun wishPlans(): List<WishPlan>
    fun canIAfford(name: String, pricePaise: Long): AffordAnswer
    fun groups(): List<GroupData>
    fun capture(): CaptureStatus
    fun hub(): HubStatus
    fun insights(): List<InsightCard>
    fun permissions(): List<PermissionStatus>
    fun settings(): AppSettings

    fun confirm(txnId: String)
    fun separate(evidenceId: String)
    fun edit(txnId: String, changes: Map<String, String?>)
    fun addToGoal(txnId: String, goalId: String)
    /** Takes the payment off whatever goal it was put toward (LedgerBook.removeFromGoal). Idempotent. */
    fun removeFromGoal(txnId: String) {}
    fun contribute(goalId: String, amountPaise: Long)
    fun pauseCapture(durationMillis: Long)
    fun resumeCapture()
    fun setQuiet(app: String, quiet: Boolean)
    fun recordSettlement(groupId: String, from: String, to: String, amountPaise: Long)
    fun updateSettings(s: AppSettings)
    fun setHubState(status: HubStatus)

    /**
     * "Split this" with everyone in [groupId]. The Android app sends a scrubbed shared expense through
     * the sharing server's outbox (net.ShareTransaction + SharingOutbox) and links it to the payment;
     * previews only note it on the payment.
     */
    fun shareToGroup(txnId: String, groupId: String) {
        edit(txnId, mapOf(app.ledgerline.core.TxnFields.NOTE to "Split with ${groups().firstOrNull { it.group.id == groupId }?.group?.name}"))
    }

    /**
     * Turns Mac AI off: the Mac deletes its copy and answers with a receipt ([HubStatus.receipt]).
     * Previews answer at once with a made-up receipt; the app asks the hub and shows OFF when it replies.
     */
    fun turnOffMacAi() {
        setHubState(HubStatus(HubState.OFF, receipt = ForgetReceipt(12, 3_250_000, now() + 10 * 60_000L)))
    }

    // ---- Money facts the owner enters (first-run setup and the management forms) ----
    // Core's validated LedgerBook writes. Each returns what was saved or, as SaveResult.Invalid, the
    // problems by draft field so a form can show them under the right field; nothing is written then.
    // Suspend: the Android app runs them on its single ledger writer. Defaults fail loudly (an app that
    // hasn't wired one must not silently drop what the owner typed).

    /** For a card, [AccountDraft.balancePaise] is what is owed now, as a positive amount. */
    suspend fun addAccount(d: AccountDraft): SaveResult<Account> = notWired()
    /** A changed balance means "this is the balance now"; earlier payments stop moving it. */
    suspend fun updateAccount(id: String, d: AccountDraft): SaveResult<Account> = notWired()
    /** Removes the account; one that payments still name is archived (its history stays). */
    suspend fun deleteAccount(id: String): SaveResult<Unit> = notWired()

    /** Sets the main income (replaces the one before it). */
    suspend fun setIncome(d: IncomeDraft): SaveResult<Income> = notWired()

    suspend fun addBill(d: BillDraft): SaveResult<Bill> = notWired()
    suspend fun updateBill(id: String, d: BillDraft): SaveResult<Bill> = notWired()
    suspend fun removeBill(id: String): SaveResult<Unit> = notWired()

    suspend fun addGoal(d: GoalDraft): SaveResult<Goal> = notWired()
    /** Keeps what is already saved. */
    suspend fun updateGoal(id: String, d: GoalDraft): SaveResult<Goal> = notWired()

    suspend fun addWish(d: WishDraft): SaveResult<Wish> = notWired()
    suspend fun updateWish(id: String, d: WishDraft): SaveResult<Wish> = notWired()
    /** Takes the wish out of planning (kept in history); [txnId] is the payment that bought it, when known. */
    suspend fun markWishBought(id: String, txnId: String? = null): SaveResult<Wish> = notWired()

    /** Undoes [separate]: the evidence may match its payment again. No-op until the app wires it. */
    fun unseparate(evidenceId: String) {}

    /**
     * Undo for a quick add: takes back the manual payment [txnId] the owner just added
     * (LedgerBook.removeManual). The Ask sheet offers Undo only where [quickAddUndoable] says the app wired it.
     */
    val quickAddUndoable: Boolean get() = false
    suspend fun removeQuickAdd(txnId: String): SaveResult<Unit> = notWired()

    /** Whether the ledger opened (the app's writer state); previews are always READY. */
    fun dataState(): DataState = DataState.READY
    /** Try opening the ledger again after [DataState.CANT_OPEN] or [DataState.KEY_UNREADABLE]. */
    fun retryOpenData() {}

    /** Turns Mac AI back on after it was turned off (the Mac gets a fresh copy on the next sync). */
    fun turnOnMacAi() { setHubState(HubStatus(HubState.CONNECTED_LAN)) }

    /** Asks the assistant; [onStage] reports progress while the Mac works. */
    suspend fun ask(question: String, onStage: (AskStage) -> Unit): AskOutcome
}

/** What a repository answers for a write it hasn't wired: refused with a reason, never dropped. */
fun notWired(): SaveResult<Nothing> = SaveResult.Invalid(listOf(Problem("form", "This can't be saved in this build yet.")))
