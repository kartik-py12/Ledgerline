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
    fun accounts(): List<Account>
    fun balances(): Map<String, Long>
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
    // The Android app implements these over its LedgerBook; FakeRepository implements them for previews
    // and tests. Defaults throw so an app that hasn't wired one yet fails loudly instead of silently
    // dropping what the owner typed. Amounts are paise; dates are ISO yyyy-mm-dd in the owner's zone;
    // schedule is "monthly" | "weekly" | "biweekly" (anchored on nextDateIso).

    /** kind: "bank" | "wallet" | "cash" | "card" (lowercase AccountKind). Cards are not spendable. */
    fun addAccount(name: String, kind: String, openingPaise: Long, last4: String?): Unit = throw NotImplementedError("app")
    fun updateAccount(id: String, name: String, kind: String, openingPaise: Long, last4: String?): Unit = throw NotImplementedError("app")
    /** Archives the account: its past payments stay, it drops out of balances and pickers. */
    fun deleteAccount(id: String): Unit = throw NotImplementedError("app")

    /** Sets the main income (replaces the one before it). */
    fun setIncome(amountPaise: Long, schedule: String, nextDateIso: String): Unit = throw NotImplementedError("app")

    fun addBill(name: String, amountPaise: Long, schedule: String, nextDateIso: String, accountId: String?): Unit = throw NotImplementedError("app")
    fun updateBill(id: String, name: String, amountPaise: Long, schedule: String, nextDateIso: String, accountId: String?): Unit = throw NotImplementedError("app")
    fun removeBill(id: String): Unit = throw NotImplementedError("app")

    fun addGoal(name: String, targetPaise: Long, dateIso: String?, reason: String?): Unit = throw NotImplementedError("app")
    /** Keeps what is already saved. */
    fun updateGoal(id: String, name: String, targetPaise: Long, dateIso: String?, reason: String?): Unit = throw NotImplementedError("app")

    /** wantLevel 1..5. */
    fun addWish(name: String, pricePaise: Long, wantLevel: Int, goalId: String?, link: String?): Unit = throw NotImplementedError("app")
    fun updateWish(id: String, name: String, pricePaise: Long, wantLevel: Int, goalId: String?, link: String?): Unit = throw NotImplementedError("app")
    /** Takes the wish out of planning (kept in history). */
    fun markWishBought(id: String): Unit = throw NotImplementedError("app")

    /** Undoes [separate]: the evidence may match its payment again. No-op until the app wires it. */
    fun unseparate(evidenceId: String) {}

    /**
     * Undo for a quick add: removes the manual payment [txnId] the owner just added. Not part of the
     * money-facts list above; the Ask sheet offers Undo only where [quickAddUndoable] says the app wired it.
     */
    val quickAddUndoable: Boolean get() = false
    fun removeQuickAdd(txnId: String) {}

    /** Asks the assistant; [onStage] reports progress while the Mac works. */
    suspend fun ask(question: String, onStage: (AskStage) -> Unit): AskOutcome
}
