package app.ledgerline.ui.screens.forms

import app.ledgerline.core.AccountKind
import app.ledgerline.core.MoneyFormat
import app.ledgerline.core.money.Schedule
import app.ledgerline.core.time.plusDays
import app.ledgerline.ui.Fmt
import app.ledgerline.ui.data.LedgerRepository
import kotlinx.datetime.LocalDate
import kotlinx.datetime.number

/*
 * The money facts the owner types in: accounts, income, bills, goals and wishes. One set of drafts,
 * rules and words for first-run setup (onboarding) and every management sheet, so a field reads and
 * fails the same way wherever it appears. Drafts hold the text as typed; [FormRules] turns it into
 * paise and dates or field errors; [FormHost] saves through [LedgerRepository].
 */

data class AccountDraft(val id: String? = null, val name: String = "", val kind: String = "bank", val opening: String = "", val last4: String = "")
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
    val BILL_SCHEDULES = listOf("monthly", "weekly", "once")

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

    fun scheduleOf(s: Schedule?): String = when (s) { is Schedule.Weekly -> "weekly"; is Schedule.Once -> "once"; else -> "monthly" }

    /** The next date a schedule falls on, for prefilling an edit. */
    fun nextOf(s: Schedule?, today: LocalDate): LocalDate? = s?.next(today)

    fun kindOf(k: AccountKind): String = k.name.lowercase()
}

/**
 * Holds the one open form sheet of a screen and saves it. [changed] asks the host presenter to rebuild;
 * [done] gets the toast line after a save or delete.
 */
class FormHost(private val repo: LedgerRepository, private val changed: () -> Unit, private val done: (String) -> Unit = {}) : FormActions {
    var state: FormState? = null
        private set

    private fun today(): LocalDate = repo.today().date
    private fun accountChoices() = repo.accounts().filterNot { it.archived }.map { it.id to it.name }

    fun openAccount(id: String? = null, kind: String = "bank", name: String = "") {
        val a = id?.let { i -> repo.accounts().firstOrNull { it.id == i } }
        state = FormState.Account(
            if (a == null) AccountDraft(kind = kind, name = name)
            else AccountDraft(a.id, a.name, FormRules.kindOf(a.kind), FormRules.amountText(if (a.kind == AccountKind.CARD) -a.openingBalancePaise else a.openingBalancePaise), a.last4 ?: ""),
        )
        changed()
    }

    fun openIncome() {
        val i = repo.inputs().incomes.minByOrNull { it.schedule.next(today()) ?: today().plusDays(9999) }
        val sched = when { i == null -> "monthly"; repo.inputs().incomes.size > 1 -> "biweekly"; else -> FormRules.scheduleOf(i.schedule) }
        state = FormState.Income(
            IncomeDraft(i?.let { FormRules.amountText(it.amountPaise) } ?: "", sched, FormRules.dateText(i?.schedule?.next(today()))),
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

    override fun saveForm() {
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
        val toast = when (f) {
            is FormState.Account -> {
                val d = f.d
                val raw = FormRules.parseAmount(d.opening, allowNegative = true) ?: 0L
                // A card's opening is what you owe: typed as a positive amount, stored as a negative balance.
                val opening = if (d.kind == "card") -kotlin.math.abs(raw) else raw
                val last4 = d.last4.trim().ifEmpty { null }
                if (d.id == null) { repo.addAccount(d.name.trim(), d.kind, opening, last4); "Added ${d.name.trim()}" }
                else { repo.updateAccount(d.id, d.name.trim(), d.kind, opening, last4); "Saved ${d.name.trim()}" }
            }
            is FormState.Income -> {
                val amount = FormRules.parseAmount(f.d.amount)!!
                val next = FormRules.parseDate(f.d.nextDate, today)!!
                repo.setIncome(amount, f.d.schedule, next.toString())
                "Income set: ${Fmt.whole(amount)}, next on ${Fmt.shortDate(next)}"
            }
            is FormState.Bill -> {
                val d = f.d
                val amount = FormRules.parseAmount(d.amount)!!
                val next = FormRules.parseDate(d.nextDate, today)!!.toString()
                if (d.id == null) { repo.addBill(d.name.trim(), amount, d.schedule, next, d.accountId); "Added ${d.name.trim()}" }
                else { repo.updateBill(d.id, d.name.trim(), amount, d.schedule, next, d.accountId); "Saved ${d.name.trim()}" }
            }
            is FormState.Goal -> {
                val d = f.d
                val target = FormRules.parseAmount(d.target)!!
                val date = d.date.takeIf { it.isNotBlank() }?.let { FormRules.parseDate(it, today) }?.toString()
                val reason = d.reason.trim().ifEmpty { null }
                if (d.id == null) { repo.addGoal(d.name.trim(), target, date, reason); "Added ${d.name.trim()}" }
                else { repo.updateGoal(d.id, d.name.trim(), target, date, reason); "Saved ${d.name.trim()}" }
            }
            is FormState.Wish -> {
                val d = f.d
                val price = FormRules.parseAmount(d.price)!!
                val link = d.link.trim().ifEmpty { null }
                if (d.id == null) { repo.addWish(d.name.trim(), price, d.want, d.goalId, link); "Added ${d.name.trim()} to your wishlist" }
                else { repo.updateWish(d.id, d.name.trim(), price, d.want, d.goalId, link); "Saved ${d.name.trim()}" }
            }
            is FormState.Balance -> {
                val id = f.d.accountId!!
                val a = repo.accounts().first { it.id == id }
                val says = FormRules.parseAmount(f.d.says, allowNegative = true)!!
                val now = repo.balances()[id] ?: 0L
                // Balances are opening + every payment seen, so moving the opening by the gap makes them agree.
                repo.updateAccount(a.id, a.name, FormRules.kindOf(a.kind), a.openingBalancePaise + (says - now), a.last4)
                "${a.name} now shows ${Fmt.money(says)}"
            }
        }
        state = null
        done(toast)
        changed()
    }

    override fun deleteForm() {
        val toast = when (val f = state) {
            is FormState.Account -> f.d.id?.let { repo.deleteAccount(it); "Removed ${f.d.name.trim()}. Its past payments stay." }
            is FormState.Bill -> f.d.id?.let { repo.removeBill(it); "Removed ${f.d.name.trim()}" }
            else -> null
        } ?: return
        state = null
        done(toast)
        changed()
    }

    override fun markFormWishBought() {
        val f = state as? FormState.Wish ?: return
        val id = f.d.id ?: return
        repo.markWishBought(id)
        state = null
        done("Marked ${f.d.name.trim()} bought")
        changed()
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
