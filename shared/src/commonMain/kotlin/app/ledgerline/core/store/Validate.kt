package app.ledgerline.core.store

import app.ledgerline.core.Account
import app.ledgerline.core.AccountKind
import app.ledgerline.core.AccountResolver
import app.ledgerline.core.Category
import app.ledgerline.core.Names
import app.ledgerline.core.goals.Goal
import app.ledgerline.core.money.Schedule
import kotlinx.datetime.LocalDate
import kotlinx.datetime.isoDayNumber
import kotlinx.datetime.number

/** The checks behind [LedgerBook]'s validated writes. Messages are short and say what to fix. */
internal object Validate {
    /** ₹1,000 crore: anything above is a typo, and keeps every sum far from overflow. */
    const val MAX_PAISE: Long = 1_000_000_000_000L
    const val MAX_NAME = 60

    private val LAST4 = Regex("^[0-9]{4}$")
    private val VPA = Regex("^[a-z0-9._-]{2,64}@[a-z][a-z0-9.-]{1,32}$")

    fun name(field: String, v: String, what: String): Problem? = when {
        v.isBlank() -> Problem(field, "Give the $what a name.")
        v.trim().length > MAX_NAME -> Problem(field, "Keep the name under $MAX_NAME characters.")
        else -> null
    }

    fun amount(field: String, v: Long, what: String, allowZero: Boolean = false): Problem? = when {
        v < 0 || (!allowZero && v == 0L) -> Problem(field, "The $what must be more than ₹0.")
        v > MAX_PAISE -> Problem(field, "That $what looks too large.")
        else -> null
    }

    fun account(d: AccountDraft, live: List<Account>, editingId: String?): List<Problem> {
        val out = ArrayList<Problem>()
        name("name", d.name, "account")?.let(out::add)
        val others = live.filter { it.id != editingId }
        if (d.name.isNotBlank() && others.any { it.name.trim().equals(d.name.trim(), ignoreCase = true) }) out += Problem("name", "You already have an account called ${d.name.trim()}.")
        val l4 = d.last4?.trim()?.ifEmpty { null }
        if (l4 != null && !LAST4.matches(l4)) out += Problem("last4", "Use the last 4 digits only, like 1234.")
        if (l4 != null && others.any { it.last4 == l4 }) out += Problem("last4", "Another account already ends in $l4.")
        val what = if (d.kind == AccountKind.CARD) "amount owed" else "balance"
        if (kotlin.math.abs(d.balancePaise) > MAX_PAISE) out += Problem("balancePaise", "That $what looks too large.")
        if (d.balancePaise < 0 && d.kind != AccountKind.BANK) {
            out += Problem("balancePaise", if (d.kind == AccountKind.CARD) "Enter what you owe on the card as a positive amount." else "A ${d.kind.name.lowercase()} balance can't be below ₹0.")
        }
        if (d.aliases.any { it.trim().length > MAX_NAME }) out += Problem("aliases", "Keep other names under $MAX_NAME characters.")
        return out
    }

    /** What is stored: a card's amount owed is a negative balance. */
    fun storedBalance(d: AccountDraft): Long = if (d.kind == AccountKind.CARD) -d.balancePaise else d.balancePaise

    fun cleanAliases(a: List<String>): List<String> = a.map { it.trim() }.filter { it.isNotEmpty() }.distinctBy { it.lowercase() }

    fun income(d: IncomeDraft, today: LocalDate, accounts: List<Account>): List<Problem> {
        val out = ArrayList<Problem>()
        amount("amountPaise", d.amountPaise, "income")?.let(out::add)
        if (d.name.trim().length > MAX_NAME) out += Problem("name", "Keep the name under $MAX_NAME characters.")
        if (d.nextDate < today) out += Problem("nextDate", "The next date can't be in the past.")
        if (d.accountId != null && accounts.none { it.id == d.accountId && !it.archived }) out += Problem("accountId", "That account no longer exists.")
        return out
    }

    fun bill(d: BillDraft, today: LocalDate, accounts: List<Account>, categories: List<Category>): List<Problem> {
        val out = ArrayList<Problem>()
        name("name", d.name, "bill")?.let(out::add)
        amount("amountPaise", d.amountPaise, "bill amount")?.let(out::add)
        if (d.cadence == Cadence.ONCE && d.nextDueDate < today) out += Problem("nextDueDate", "A one-off bill can't be due in the past.")
        if (d.accountId != null && accounts.none { it.id == d.accountId && !it.archived }) out += Problem("accountId", "That account no longer exists.")
        if (d.categoryId != null && categories.none { it.id == d.categoryId }) out += Problem("categoryId", "That category no longer exists.")
        val vpa = d.payeeVpa?.trim()?.lowercase()?.ifEmpty { null }
        if (vpa != null && !VPA.matches(vpa)) out += Problem("payeeVpa", "That doesn't look like a UPI id (name@bank).")
        if (d.amountTolerance < 0.0 || d.amountTolerance > 0.5) out += Problem("amountTolerance", "Allow at most 50% either way.")
        // A card's bill is what the card owes; it is already kept aside from the card's balance.
        val cards = accounts.filter { it.kind == AccountKind.CARD && !it.archived }
        if (cards.isNotEmpty()) {
            val r = AccountResolver(cards)
            if (r.resolve(d.payeeName ?: d.name) != null || (vpa != null && r.resolve(Names.vpaName(vpa)) != null)) {
                out += Problem("name", "Card bills are kept aside automatically from what the card owes; no need to add one.")
            }
        }
        return out
    }

    fun goal(d: GoalDraft, today: LocalDate, keepDate: LocalDate? = null): List<Problem> {
        val out = ArrayList<Problem>()
        name("name", d.name, "goal")?.let(out::add)
        amount("targetPaise", d.targetPaise, "target")?.let(out::add)
        // A date already passed may stay on an existing goal; a new or changed one must be ahead.
        if (d.targetDate != null && d.targetDate < today && d.targetDate != keepDate) out += Problem("targetDate", "Pick a date from today on.")
        if (d.priority !in 1..5) out += Problem("priority", "Priority goes from 1 (most important) to 5.")
        if ((d.reason?.length ?: 0) > 280) out += Problem("reason", "Keep the reason under 280 characters.")
        if ((d.emoji?.length ?: 0) > 16) out += Problem("emoji", "Use one emoji.")
        return out
    }

    fun wish(d: WishDraft, goals: List<Goal>): List<Problem> {
        val out = ArrayList<Problem>()
        name("name", d.name, "wish")?.let(out::add)
        amount("pricePaise", d.pricePaise, "price")?.let(out::add)
        if (d.wantLevel !in 1..5) out += Problem("wantLevel", "How much you want it goes from 1 to 5.")
        val link = d.link?.trim()?.ifEmpty { null }
        if (link != null && (link.length > 2000 || !(link.startsWith("https://", true) || link.startsWith("http://", true)))) {
            out += Problem("link", "Use a web link that starts with https://.")
        }
        if (d.goalId != null && goals.none { it.id == d.goalId && !it.archived }) out += Problem("goalId", "That goal no longer exists.")
        return out
    }

    /** The schedule whose next occurrence is [next]. */
    fun schedule(c: Cadence, next: LocalDate): Schedule = when (c) {
        Cadence.MONTHLY -> Schedule.Monthly(next.day)
        Cadence.FORTNIGHTLY -> Schedule.Fortnightly(next)
        Cadence.WEEKLY -> Schedule.Weekly(next.dayOfWeek.isoDayNumber)
        Cadence.YEARLY -> Schedule.Yearly(next.month.number, next.day)
        Cadence.ONCE -> Schedule.Once(next)
    }
}

/** Readable, unique ids: acct_sbi_savings, acct_sbi_savings_2, ... */
internal object Ids {
    fun unique(prefix: String, name: String, taken: Set<String>): String {
        val slug = Names.normalise(name).replace(' ', '_').take(24).ifEmpty { "item" }
        val base = prefix + "_" + slug
        if (base !in taken) return base
        var n = 2
        while ("${base}_$n" in taken) n++
        return "${base}_$n"
    }
}
