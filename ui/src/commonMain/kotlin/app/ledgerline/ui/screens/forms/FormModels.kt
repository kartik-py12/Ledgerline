package app.ledgerline.ui.screens.forms

import app.ledgerline.core.AccountKind
import app.ledgerline.core.MoneyFormat
import app.ledgerline.core.money.Schedule
import app.ledgerline.core.store.Cadence
import app.ledgerline.core.store.SaveResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import app.ledgerline.core.time.plusDays
import app.ledgerline.ui.Fmt
import app.ledgerline.ui.data.LedgerRepository
import kotlinx.datetime.LocalDate
import kotlinx.datetime.number
import app.ledgerline.core.store.AccountDraft as CoreAccountDraft
import app.ledgerline.core.store.BillDraft as CoreBillDraft
import app.ledgerline.core.store.GoalDraft as CoreGoalDraft
import app.ledgerline.core.store.IncomeDraft as CoreIncomeDraft
import app.ledgerline.core.store.WishDraft as CoreWishDraft

/*
 * The money facts the owner types in: accounts, income, bills, goals and wishes. One set of drafts,
 * rules and words for first-run setup (onboarding) and every management sheet, so a field reads and
 * fails the same way wherever it appears. Drafts hold the text as typed; [FormRules] turns it into
 * paise and dates or field errors; [FormHost] saves through [LedgerRepository].
 */

/** [setAside]: a savings pot or deposit whose money is not for spending. Cards are never spendable, so it says nothing about them. */
data class AccountDraft(val id: String? = null, val name: String = "", val kind: String = "bank", val opening: String = "", val last4: String = "", val setAside: Boolean = false)
data class IncomeDraft(val amount: String = "", val schedule: String = "monthly", val nextDate: String = "")
data class BillDraft(val id: String? = null, val name: String = "", val amount: String = "", val schedule: String = "monthly", val nextDate: String = "", val accountId: String? = null)
data class GoalDraft(val id: String? = null, val name: String = "", val target: String = "", val date: String = "", val reason: String = "")
data class WishDraft(val id: String? = null, val name: String = "", val price: String = "", val want: Int = 3, val goalId: String? = null, val link: String = "")
data class BalanceDraft(val accountId: String? = null, val says: String = "")

/** An open form sheet: the draft, its field errors (field key to message) and what the sheet needs to show. */
sealed interface FormState {
    val errors: Map<String, String>

    data class Account(val d: AccountDraft, override val errors: Map<String, String> = emptyMap()) : FormState
    data class Income(val d: IncomeDraft, override val errors: Map<String, String> = emptyMap(), val today: LocalDate) : FormState
    data class Bill(val d: BillDraft, override val errors: Map<String, String> = emptyMap(), val accounts: List<Pair<String, String>> = emptyList(), val today: LocalDate) : FormState
    data class Goal(val d: GoalDraft, override val errors: Map<String, String> = emptyMap(), val savedPaise: Long = 0, val today: LocalDate) : FormState
    data class Wish(val d: WishDraft, override val errors: Map<String, String> = emptyMap(), val goals: List<Pair<String, String>> = emptyList()) : FormState
    /** "Fix a balance": what the bank app says now; the opening balance moves so the balance matches. */
    data class Balance(val d: BalanceDraft, override val errors: Map<String, String> = emptyMap(), val accounts: List<Triple<String, String, Long>> = emptyList()) : FormState
}

/** What every screen that hosts a form sheet forwards. */
interface FormActions {
    fun editForm(f: FormState) {}
    fun saveForm() {}
    fun deleteForm() {}
    fun closeForm() {}
    /** Wish sheet: take it off the plan as bought. */
    fun markFormWishBought() {}
}

object FormRules {
    val KINDS = listOf("bank", "wallet", "cash", "card")
    val SCHEDULES = listOf("monthly", "weekly", "biweekly")
    val BILL_SCHEDULES = listOf("monthly", "biweekly", "weekly", "once")

    /** Errors map key for what the ledger refused that belongs to no one field. */
    const val FORM_ERROR = "form"

    fun kindLabel(k: String) = when (k) { "bank" -> "Bank"; "wallet" -> "Wallet"; "cash" -> "Cash"; "card" -> "Credit card"; else -> k }
    fun scheduleLabel(s: String) = when (s) { "monthly" -> "Monthly"; "weekly" -> "Weekly"; "biweekly" -> "Every 2 weeks"; "once" -> "Once"; else -> s }

    /** "25,000" / "₹1,200.50" / "-500" / "25k" / "1.5 lakh" -> paise; null when it isn't an amount. */
    fun parseAmount(text: String, allowNegative: Boolean = false): Long? {
        var clean = text.replace("₹", "").replace(",", "").replace(" ", "").trim().lowercase()
        if (clean.isEmpty()) return null
        // "25k" and "1.5l" / "1.5 lakh", the way amounts are said in India.
        val mult = when { clean.endsWith("lakh") -> { clean = clean.removeSuffix("lakh"); 100_000L }; clean.endsWith("l") -> { clean = clean.dropLast(1); 100_000L }; clean.endsWith("k") -> { clean = clean.dropLast(1); 1_000L }; else -> 1L }
        var sign = 1L
        if (clean.startsWith("-") || clean.startsWith(Fmt.MINUS)) { if (!allowNegative) return null; sign = -1; clean = clean.drop(1) }
        if (clean.count { it == '.' } > 1 || clean.any { !it.isDigit() && it != '.' } || clean == ".") return null
        val whole = clean.substringBefore('.').ifEmpty { "0" }
        val frac = clean.substringAfter('.', "")
        if (frac.length > 2 || whole.length > 11) return null
        if (mult > 1) {
            // Scale before rounding: 1.5k is ₹1,500, 1.25l is ₹1,25,000.
            if (frac.length > 2) return null
            return sign * (whole.toLong() * 100 * mult + frac.padEnd(2, '0').toLong() * mult)
        }
        return sign * (whole.toLong() * 100 + frac.padEnd(2, '0').ifEmpty { "00" }.toLong())
    }

    private val MONTHS = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")

    /**
     * Dates as people type them: "18 May", "18 May 2027", "2027-05-18", "18/5/2027", "18-05-2027".
     * Without a year it is the next such day on or after [today].
     */
    fun parseDate(text: String, today: LocalDate): LocalDate? {
        val s = text.trim().lowercase().replace(",", " ").replace(Regex("\\s+"), " ")
        if (s.isEmpty()) return null
        Regex("^(\\d{4})-(\\d{1,2})-(\\d{1,2})$").find(s)?.let { m -> return date(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt()) }
        Regex("^(\\d{1,2})[/.-](\\d{1,2})(?:[/.-](\\d{2,4}))?$").find(s)?.let { m ->
            val y = m.groupValues[3].takeIf { it.isNotEmpty() }?.toInt()?.let { if (it < 100) 2000 + it else it }
            return withYear(m.groupValues[1].toInt(), m.groupValues[2].toInt(), y, today)
        }
        Regex("^(\\d{1,2})(?:st|nd|rd|th)? ([a-z]+)(?: (\\d{4}))?$").find(s)?.let { m ->
            val mi = MONTHS.indexOfFirst { m.groupValues[2].startsWith(it) } + 1
            if (mi == 0) return null
            return withYear(m.groupValues[1].toInt(), mi, m.groupValues[3].takeIf { it.isNotEmpty() }?.toInt(), today)
        }
        Regex("^([a-z]+) (\\d{1,2})(?:st|nd|rd|th)?(?: (\\d{4}))?$").find(s)?.let { m ->
            val mi = MONTHS.indexOfFirst { m.groupValues[1].startsWith(it) } + 1
            if (mi == 0) return null
            return withYear(m.groupValues[2].toInt(), mi, m.groupValues[3].takeIf { it.isNotEmpty() }?.toInt(), today)
        }
        return null
    }

    private fun date(y: Int, m: Int, d: Int): LocalDate? = try { LocalDate(y, m, d) } catch (e: IllegalArgumentException) { null }

    private fun withYear(d: Int, m: Int, y: Int?, today: LocalDate): LocalDate? {
        if (y != null) return date(y, m, d)
        val here = date(today.year, m, d) ?: return null
        return if (here >= today) here else date(today.year + 1, m, d)
    }

    /** "Tue 18 May 2027": shown under a date field so the owner sees how it was read. */
    fun readBack(d: LocalDate, today: LocalDate): String = Fmt.dayDate(d) + if (d.year != today.year) " ${d.year}" else ""

    /** Editing: the date as the field shows it ("18 May 2027"). */
    fun dateText(d: LocalDate?): String = d?.let { "${it.day} ${MONTHS[it.month.number - 1].replaceFirstChar { c -> c.uppercase() }} ${it.year}" } ?: ""

    fun amountText(paise: Long): String = if (paise == 0L) "" else MoneyFormat.rupees(paise).removePrefix("₹")

    // ---- validation: field key to the message shown under that field ----

    fun check(d: AccountDraft): Map<String, String> = buildMap {
        if (d.name.isBlank()) put("name", "Give it a name, like SBI Savings")
        else if (d.name.trim().length > 40) put("name", "Keep the name under 40 letters")
        if (d.kind !in KINDS) put("kind", "Pick what kind of account it is")
        if (d.opening.isNotBlank() && parseAmount(d.opening, allowNegative = true) == null) put("opening", "Type an amount, like 2,500")
        if (d.last4.isNotBlank() && !Regex("^\\d{4}$").matches(d.last4.trim())) put("last4", "Last 4 digits: four numbers, like 1234")
    }

    fun check(d: IncomeDraft, today: LocalDate): Map<String, String> = buildMap {
        val a = parseAmount(d.amount)
        if (a == null || a <= 0) put("amount", "Type how much comes in, like 25,000")
        if (d.schedule !in SCHEDULES) put("schedule", "Pick how often it comes")
        val n = parseDate(d.nextDate, today)
        if (d.nextDate.isBlank()) put("nextDate", "When does the next one land? Like 1 Jan")
        else if (n == null) put("nextDate", "Couldn't read that date. Try 1 Jan or 2027-01-01")
        else if (n < today) put("nextDate", "Pick today or a later date")
    }

    fun check(d: BillDraft, today: LocalDate): Map<String, String> = buildMap {
        if (d.name.isBlank()) put("name", "Name the bill, like Rent or Phone")
        val a = parseAmount(d.amount)
        if (a == null || a <= 0) put("amount", "Type the amount, like 499")
        if (d.schedule !in BILL_SCHEDULES) put("schedule", "Pick how often it's due")
        val n = parseDate(d.nextDate, today)
        if (d.nextDate.isBlank()) put("nextDate", "When is it next due? Like 5 Jan")
        else if (n == null) put("nextDate", "Couldn't read that date. Try 5 Jan or 2027-01-05")
        else if (n < today) put("nextDate", "Pick today or a later date")
    }

    fun check(d: GoalDraft, today: LocalDate): Map<String, String> = buildMap {
        if (d.name.isBlank()) put("name", "What's it for? Like Goa trip")
        val a = parseAmount(d.target)
        if (a == null || a <= 0) put("target", "Type the amount you need, like 15,000")
        if (d.date.isNotBlank()) {
            val n = parseDate(d.date, today)
            if (n == null) put("date", "Couldn't read that date. Try 14 Feb or leave it empty")
            else if (n <= today) put("date", "Pick a date after today, or leave it empty")
        }
        if (d.reason.trim().length > 80) put("reason", "Keep it under 80 letters")
    }

    fun check(d: WishDraft): Map<String, String> = buildMap {
        if (d.name.isBlank()) put("name", "What is it? Like Running shoes")
        val a = parseAmount(d.price)
        if (a == null || a <= 0) put("price", "Type the price, like 3,999")
        if (d.want !in 1..5) put("want", "Pick how much you want it")
        val l = d.link.trim()
        if (l.isNotEmpty() && !(l.startsWith("https://") || l.startsWith("http://"))) put("link", "Paste the full link (https://…) or leave it empty")
    }

    fun check(d: BalanceDraft): Map<String, String> = buildMap {
        if (d.accountId == null) put("account", "Pick the account")
        if (parseAmount(d.says, allowNegative = true) == null) put("says", "Type the balance your bank app shows")
    }

    fun scheduleOf(s: Schedule?): String = when (s) { is Schedule.Weekly -> "weekly"; is Schedule.Fortnightly -> "biweekly"; is Schedule.Once -> "once"; else -> "monthly" }

    /** The form's schedule word as core's cadence ("biweekly" is core's fortnightly). */
    fun cadenceOf(s: String): Cadence = when (s) { "weekly" -> Cadence.WEEKLY; "biweekly" -> Cadence.FORTNIGHTLY; "once" -> Cadence.ONCE; else -> Cadence.MONTHLY }

    fun kindOf(s: String): AccountKind = AccountKind.entries.first { it.name.equals(s, ignoreCase = true) }

    /**
     * Where the ledger's problem for a draft field shows on the form (field key of the sheet); anything
     * without a field of its own shows at the top ([FORM_ERROR]).
     */
    fun fieldOf(f: FormState, coreField: String): String = when (f) {
        is FormState.Account -> when (coreField) { "name", "aliases" -> "name"; "kind" -> "kind"; "balancePaise" -> "opening"; "last4" -> "last4"; else -> FORM_ERROR }
        is FormState.Income -> when (coreField) { "amountPaise" -> "amount"; "nextDate" -> "nextDate"; else -> FORM_ERROR }
        is FormState.Bill -> when (coreField) { "name", "payeeName" -> "name"; "amountPaise" -> "amount"; "nextDueDate" -> "nextDate"; "accountId" -> "account"; else -> FORM_ERROR }
        is FormState.Goal -> when (coreField) { "name" -> "name"; "targetPaise" -> "target"; "targetDate" -> "date"; "reason" -> "reason"; else -> FORM_ERROR }
        is FormState.Wish -> when (coreField) { "name" -> "name"; "pricePaise" -> "price"; "wantLevel" -> "want"; "link" -> "link"; "goalId" -> "goal"; else -> FORM_ERROR }
        is FormState.Balance -> when (coreField) { "balancePaise" -> "says"; else -> FORM_ERROR }
    }

    /** The ledger's refusal as the sheet's field errors (first problem per field). */
    fun errorsOf(f: FormState, r: SaveResult.Invalid): Map<String, String> =
        r.problems.groupBy { fieldOf(f, it.field) }.mapValues { (_, v) -> v.first().message }

    /** The next date a schedule falls on, for prefilling an edit. */
    fun nextOf(s: Schedule?, today: LocalDate): LocalDate? = s?.next(today)

    fun kindOf(k: AccountKind): String = k.name.lowercase()
}

/**
 * Holds the one open form sheet of a screen and saves it through the ledger's validated writes.
 * [changed] asks the host presenter to rebuild; [done] gets the toast line after a save or delete. A
 * save the ledger refuses keeps the sheet open with each problem under its field.
 */
class FormHost(
    private val repo: LedgerRepository,
    private val scope: CoroutineScope,
    private val changed: () -> Unit,
    private val done: (String) -> Unit = {},
) : FormActions {
    var state: FormState? = null
        private set

    private fun today(): LocalDate = repo.today().date
    private fun accountChoices() = repo.accounts().filterNot { it.archived }.map { it.id to it.name }

    fun openAccount(id: String? = null, kind: String = "bank", name: String = "") {
        val a = id?.let { i -> repo.accounts().firstOrNull { it.id == i } }
        // "Balance now" is the balance now (opening plus every payment seen since), as the ledger means it.
        val now = a?.let { repo.balances()[it.id] ?: it.openingBalancePaise }
        state = FormState.Account(
            if (a == null) AccountDraft(kind = kind, name = name)
            else AccountDraft(a.id, a.name, FormRules.kindOf(a.kind), FormRules.amountText(if (a.kind == AccountKind.CARD) -now!! else now!!), a.last4 ?: "", setAside = a.kind != AccountKind.CARD && !a.spendable),
        )
        changed()
    }

    fun openIncome() {
        val i = repo.inputs().incomes.minByOrNull { it.schedule.next(today()) ?: today().plusDays(9999) }
        state = FormState.Income(
            IncomeDraft(i?.let { FormRules.amountText(it.amountPaise) } ?: "", i?.let { FormRules.scheduleOf(it.schedule) } ?: "monthly", FormRules.dateText(i?.schedule?.next(today()))),
            today = today(),
        )
        changed()
    }

    fun openBill(id: String? = null) {
        val b = id?.let { i -> repo.inputs().bills.firstOrNull { it.id == i } }
        state = FormState.Bill(
            if (b == null) BillDraft() else BillDraft(b.id, b.name, FormRules.amountText(b.amountPaise), FormRules.scheduleOf(b.schedule), FormRules.dateText(b.schedule.next(today())), b.accountId),
            accounts = accountChoices(), today = today(),
        )
        changed()
    }

    fun openGoal(id: String? = null, prefill: GoalDraft? = null) {
        val g = id?.let { i -> repo.goals().firstOrNull { it.id == i } }
        state = FormState.Goal(
            when {
                g != null -> GoalDraft(g.id, g.name, FormRules.amountText(g.targetPaise), FormRules.dateText(g.targetDate), g.reason ?: "")
                prefill != null -> prefill
                else -> GoalDraft()
            },
            savedPaise = g?.savedPaise ?: 0, today = today(),
        )
        changed()
    }

    fun openWish(id: String? = null, prefill: WishDraft? = null) {
        val w = id?.let { i -> repo.wishPlans().firstOrNull { it.wish.id == i }?.wish }
        state = FormState.Wish(
            when {
                w != null -> WishDraft(w.id, w.name, FormRules.amountText(w.pricePaise), w.wantLevel, w.goalId, w.link ?: "")
                prefill != null -> prefill
                else -> WishDraft()
            },
            goals = repo.goals().map { it.id to it.name },
        )
        changed()
    }

    fun openBalance(accountId: String? = null) {
        val bal = repo.balances()
        val accounts = repo.accounts().filterNot { it.archived || it.kind == AccountKind.CARD }.map { Triple(it.id, it.name, bal[it.id] ?: 0L) }
        state = FormState.Balance(BalanceDraft(accountId ?: accounts.singleOrNull()?.first), accounts = accounts)
        changed()
    }

    override fun editForm(f: FormState) { state = f.withErrors(emptyMap()); changed() }
    override fun closeForm() { state = null; changed() }

    override fun saveForm() = saveForm {}

    /** Saves the open sheet; [onSaved] runs once the ledger has it (not when it is refused). */
    fun saveForm(onSaved: () -> Unit) {
        val f = state ?: return
        val today = today()
        val errors = when (f) {
            is FormState.Account -> FormRules.check(f.d)
            is FormState.Income -> FormRules.check(f.d, today)
            is FormState.Bill -> FormRules.check(f.d, today)
            is FormState.Goal -> FormRules.check(f.d, today)
            is FormState.Wish -> FormRules.check(f.d)
            is FormState.Balance -> FormRules.check(f.d)
        }
        if (errors.isNotEmpty()) { state = f.withErrors(errors); changed(); return }
        scope.launch {
            val (result, toast) = save(f, today)
            finish(f, result, toast)
            if (result is SaveResult.Ok) onSaved()
        }
    }

    /** Writes [f] through the ledger: the result and the toast for when it saved. Text was checked by [FormRules]. */
    private suspend fun save(f: FormState, today: LocalDate): Pair<SaveResult<*>, String> = when (f) {
        is FormState.Account -> {
            val d = f.d
            // A card's figure is what you owe on it, typed and passed as a positive amount.
            val raw = FormRules.parseAmount(d.opening, allowNegative = true) ?: 0L
            val balance = if (d.kind == "card") kotlin.math.abs(raw) else raw
            val old = d.id?.let { i -> repo.accounts().firstOrNull { it.id == i } }
            val draft = CoreAccountDraft(d.name.trim(), FormRules.kindOf(d.kind), balance, d.last4.trim().ifEmpty { null }, aliases = old?.aliases ?: emptyList(),
                spendable = if (d.kind == "card") null else !d.setAside)
            if (d.id == null) repo.addAccount(draft) to "Added ${d.name.trim()}" else repo.updateAccount(d.id, draft) to "Saved ${d.name.trim()}"
        }
        is FormState.Income -> {
            val amount = FormRules.parseAmount(f.d.amount)!!
            val next = FormRules.parseDate(f.d.nextDate, today)!!
            val old = repo.inputs().incomes.firstOrNull()
            repo.setIncome(CoreIncomeDraft(amount, FormRules.cadenceOf(f.d.schedule), next, old?.name ?: "Income", old?.accountId, old?.payerName)) to
                "Income set: ${Fmt.whole(amount)}, next on ${Fmt.shortDate(next)}"
        }
        is FormState.Bill -> {
            val d = f.d
            val old = d.id?.let { i -> repo.inputs().bills.firstOrNull { it.id == i } }
            val draft = CoreBillDraft(d.name.trim(), FormRules.parseAmount(d.amount)!!, FormRules.cadenceOf(d.schedule), FormRules.parseDate(d.nextDate, today)!!,
                autopay = old?.autopay ?: false, payeeName = old?.payeeName, payeeVpa = old?.payeeVpa, accountId = d.accountId, categoryId = old?.categoryId,
                amountTolerance = old?.amountTolerance ?: 0.1)
            if (d.id == null) repo.addBill(draft) to "Added ${d.name.trim()}" else repo.updateBill(d.id, draft) to "Saved ${d.name.trim()}"
        }
        is FormState.Goal -> {
            val d = f.d
            val old = d.id?.let { i -> repo.goals().firstOrNull { it.id == i } }
            val draft = CoreGoalDraft(d.name.trim(), FormRules.parseAmount(d.target)!!, d.date.takeIf { it.isNotBlank() }?.let { FormRules.parseDate(it, today) },
                priority = old?.priority ?: nextPriority(repo), reason = d.reason.trim().ifEmpty { null }, emoji = old?.emoji)
            if (d.id == null) repo.addGoal(draft) to "Added ${d.name.trim()}" else repo.updateGoal(d.id, draft) to "Saved ${d.name.trim()}"
        }
        is FormState.Wish -> {
            val d = f.d
            val draft = CoreWishDraft(d.name.trim(), FormRules.parseAmount(d.price)!!, d.want, d.link.trim().ifEmpty { null }, d.goalId)
            if (d.id == null) repo.addWish(draft) to "Added ${d.name.trim()} to your wishlist" else repo.updateWish(d.id, draft) to "Saved ${d.name.trim()}"
        }
        is FormState.Balance -> {
            val id = f.d.accountId!!
            val a = repo.accounts().first { it.id == id }
            val says = FormRules.parseAmount(f.d.says, allowNegative = true)!!
            // The ledger reads a changed balance as "this is the balance now": no payment is added or changed.
            repo.updateAccount(a.id, CoreAccountDraft(a.name, a.kind, says, a.last4, a.aliases, a.spendable, balanceStated = true)) to "${a.name} now shows ${Fmt.money(says)}"
        }
    }

    private fun finish(f: FormState, r: SaveResult<*>, toast: String) {
        when (r) {
            is SaveResult.Ok -> { if (state === f) state = null; done(toast) }
            is SaveResult.Invalid -> if (state === f) state = f.withErrors(FormRules.errorsOf(f, r))
        }
        changed()
    }

    override fun deleteForm() {
        val f = state ?: return
        scope.launch {
            val (r, toast) = when (f) {
                is FormState.Account -> f.d.id?.let { repo.deleteAccount(it) to "Removed ${f.d.name.trim()}. Its past payments stay." }
                is FormState.Bill -> f.d.id?.let { repo.removeBill(it) to "Removed ${f.d.name.trim()}" }
                else -> null
            } ?: return@launch
            finish(f, r, toast)
        }
    }

    override fun markFormWishBought() {
        val f = state as? FormState.Wish ?: return
        val id = f.d.id ?: return
        scope.launch { finish(f, repo.markWishBought(id), "Marked ${f.d.name.trim()} bought") }
    }

    companion object {
        /** New goals go after the ones there (priority runs 1 = most important .. 5). */
        fun nextPriority(repo: LedgerRepository): Int = ((repo.goals().maxOfOrNull { it.priority } ?: 0) + 1).coerceIn(1, 5)
    }
}

fun FormState.withErrors(e: Map<String, String>): FormState = when (this) {
    is FormState.Account -> copy(errors = e)
    is FormState.Income -> copy(errors = e)
    is FormState.Bill -> copy(errors = e)
    is FormState.Goal -> copy(errors = e)
    is FormState.Wish -> copy(errors = e)
    is FormState.Balance -> copy(errors = e)
}
