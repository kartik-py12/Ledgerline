package app.ledgerline.wear.logic

import app.ledgerline.core.category.Categories
import app.ledgerline.sync.AccountChoiceDto
import app.ledgerline.sync.QuickAddRequest
import app.ledgerline.sync.RecentDto
import app.ledgerline.sync.WatchDirection
import kotlin.random.Random

/** A one-tap pick on Quick add: sets the category and, for a payee, the note. */
data class QuickPick(val label: String, val categoryId: String, val note: String?)

object QuickAddModel {
    /** Shown when history is thin (design.md §4.3: "Chai", "Canteen", "Cab", "Groceries"). */
    val DEFAULT_PICKS: List<QuickPick> = listOf(
        QuickPick("Chai", Categories.FOOD, "Chai"),
        QuickPick("Canteen", Categories.FOOD, "Canteen"),
        QuickPick("Cab", Categories.TRANSPORT, "Cab"),
        QuickPick("Groceries", Categories.GROCERIES, null),
    )

    /** Quick add is for small everyday spends: at most this many picks (one bezel row)... */
    const val MAX_PICKS: Int = 4
    /** ...and a payee only becomes a pick when it is small-ticket... */
    const val SMALL_TICKET_MAX_PAISE: Long = 500_00
    /** ...and recurring (a one-off big merchant is never a quick pick: ui-review.md finding 29). */
    const val MIN_REPEATS: Int = 2

    /**
     * Picks from history first: payees paid at least [MIN_REPEATS] times, every time for at most
     * [SMALL_TICKET_MAX_PAISE], that have a category, most frequent first (ties by most recent); then
     * the defaults, without repeating a label, at most [max].
     */
    fun picks(recent: RecentDto?, max: Int = MAX_PICKS): List<QuickPick> {
        val debits = recent?.items.orEmpty().filter { it.direction == WatchDirection.DEBIT && it.category != null && !it.counterparty.isNullOrBlank() }
        val fromHistory = debits.groupBy { RecentModel.titleCase(it.counterparty!!) }
            .filterValues { rows -> rows.size >= MIN_REPEATS && rows.all { it.amount <= SMALL_TICKET_MAX_PAISE } }
            .entries.sortedWith(compareByDescending<Map.Entry<String, List<app.ledgerline.sync.TxnDto>>> { it.value.size }.thenByDescending { e -> e.value.maxOf { it.time } })
            .map { (name, rows) -> QuickPick(shortLabel(name), rows.first().category!!, name) }
        return (fromHistory.take(max - 1) + DEFAULT_PICKS).distinctBy { it.label.lowercase() }.take(max)
    }

    private fun shortLabel(name: String): String = if (name.length <= 12) name else name.split(' ').first().take(12)

    /** Accounts the toggle cycles through; with none known the phone's default is used. */
    fun accounts(fromToday: List<AccountChoiceDto>): List<AccountChoiceDto?> = if (fromToday.isEmpty()) listOf(null) else fromToday

    fun nextAccount(current: AccountChoiceDto?, all: List<AccountChoiceDto>): AccountChoiceDto? {
        if (all.isEmpty()) return null
        val i = all.indexOfFirst { it.id == current?.id }
        return all[(i + 1).mod(all.size)]
    }

    /** The account chip reads as a source, not a payee: "from Slice". */
    fun accountLabel(a: AccountChoiceDto?): String = "from " + (a?.name ?: "default")

    /** A client id unique enough for one owner's watch: time plus 48 random bits. */
    fun newClientId(now: Long, random: Random = Random.Default): String =
        "w" + now.toString(36) + "-" + random.nextLong(0, 1L shl 48).toString(36).padStart(10, '0')

    fun request(clientId: String, rupees: Long, pick: QuickPick?, account: AccountChoiceDto?, now: Long, note: String? = null): QuickAddRequest =
        QuickAddRequest(
            clientId = clientId,
            amount = rupees * 100,
            direction = WatchDirection.DEBIT,
            category = pick?.categoryId,
            account = account?.id,
            note = (note ?: pick?.note)?.trim()?.take(60)?.takeIf { it.isNotEmpty() },
            createdAt = now,
        )

    fun confirmLine(rupees: Long, pick: QuickPick?, account: AccountChoiceDto?, fmt: WatchFormat = WatchFormat.IST): String =
        listOfNotNull("Added ${fmt.amount(rupees * 100)}", pick?.label, account?.name).joinToString(" · ")
}

/**
 * Deterministic parser for "Say it" on Quick add ("250 chai from slice", "₹1,299 flipkart on sbi",
 * "auto 60"), no AI (hub-architecture.md §7: offline quick add).
 */
object SpokenQuickAdd {
    data class Parsed(val rupees: Long, val note: String?, val categoryId: String?, val account: AccountChoiceDto?)

    private val numberWords = mapOf(
        "ten" to 10L, "twenty" to 20L, "thirty" to 30L, "forty" to 40L, "fifty" to 50L, "sixty" to 60L,
        "seventy" to 70L, "eighty" to 80L, "ninety" to 90L, "hundred" to 100L,
    )

    private val keywords: List<Pair<String, String>> = listOf(
        "chai" to Categories.FOOD, "tea" to Categories.FOOD, "coffee" to Categories.FOOD, "canteen" to Categories.FOOD,
        "lunch" to Categories.FOOD, "dinner" to Categories.FOOD, "breakfast" to Categories.FOOD, "snack" to Categories.FOOD,
        "zomato" to Categories.FOOD, "swiggy" to Categories.FOOD, "food" to Categories.FOOD,
        "grocery" to Categories.GROCERIES, "groceries" to Categories.GROCERIES, "vegetables" to Categories.GROCERIES, "milk" to Categories.GROCERIES,
        "cab" to Categories.TRANSPORT, "auto" to Categories.TRANSPORT, "uber" to Categories.TRANSPORT, "ola" to Categories.TRANSPORT,
        "metro" to Categories.TRANSPORT, "bus" to Categories.TRANSPORT, "petrol" to Categories.TRANSPORT, "fuel" to Categories.TRANSPORT,
        "movie" to Categories.ENTERTAINMENT, "recharge" to Categories.BILLS, "medicine" to Categories.HEALTH, "pharmacy" to Categories.HEALTH,
        "book" to Categories.EDUCATION, "books" to Categories.EDUCATION, "shopping" to Categories.SHOPPING, "flipkart" to Categories.SHOPPING,
        "amazon" to Categories.SHOPPING, "train" to Categories.TRAVEL, "flight" to Categories.TRAVEL,
    )

    private val fillers = setOf("rs", "rupees", "rupee", "inr", "for", "from", "on", "via", "by", "using", "with", "paid", "spent", "a", "the", "to", "at", "card", "account")

    fun parse(text: String, accounts: List<AccountChoiceDto>): Parsed? {
        val cleaned = text.lowercase().replace("₹", " ₹ ").replace(Regex("(?<=\\d),(?=\\d)"), "")
        val tokens = cleaned.split(Regex("[^a-z0-9.₹]+")).filter { it.isNotEmpty() && it != "₹" }
        var rupees: Long? = null
        val rest = ArrayList<String>()
        for (t in tokens) {
            val n = t.toDoubleOrNull()
            when {
                rupees == null && n != null && n > 0 -> rupees = n.toLong()
                rupees == null && t in numberWords -> rupees = numberWords.getValue(t)
                else -> rest.add(t)
            }
        }
        val amount = rupees?.takeIf { it in 1..BezelDial.MAX_RUPEES } ?: return null
        val account = accounts.firstOrNull { a -> rest.any { it == a.name.lowercase() || it == a.id.removePrefix("acc_").lowercase() } }
        val accountWords = account?.let { setOf(it.name.lowercase(), it.id.removePrefix("acc_").lowercase()) }.orEmpty()
        val words = rest.filterNot { it in fillers || it in accountWords }
        val category = words.firstNotNullOfOrNull { w -> keywords.firstOrNull { it.first == w }?.second }
        val note = words.joinToString(" ").takeIf { it.isNotBlank() }?.let(RecentModel::titleCase)
        return Parsed(amount, note, category, account)
    }
}
