package app.ledgerline.core.category

import app.ledgerline.core.Categorizer
import app.ledgerline.core.Category
import app.ledgerline.core.CategoryKind
import app.ledgerline.core.Direction
import app.ledgerline.core.Names
import app.ledgerline.core.Transaction
import kotlinx.serialization.Serializable

/** Built-in categories. Ids are stable; names and emoji are display defaults the owner may change. */
object Categories {
    const val FOOD = "cat_food"
    const val GROCERIES = "cat_groceries"
    const val TRANSPORT = "cat_transport"
    const val SHOPPING = "cat_shopping"
    const val TRAVEL = "cat_travel"
    const val BILLS = "cat_bills"
    const val ENTERTAINMENT = "cat_entertainment"
    const val SUBSCRIPTIONS = "cat_subscriptions"
    const val RENT = "cat_rent"
    const val HEALTH = "cat_health"
    const val EDUCATION = "cat_education"
    const val PEOPLE = "cat_people"
    const val TRANSFER = "cat_transfer"
    const val INCOME = "cat_income"
    const val REFUND = "cat_refund"
    const val SAVINGS = "cat_savings"
    const val OTHER = "cat_other"

    val defaults: List<Category> = listOf(
        Category(FOOD, "Food & drinks", CategoryKind.SPEND, "🍜"),
        Category(GROCERIES, "Groceries", CategoryKind.SPEND, "🥬"),
        Category(TRANSPORT, "Getting around", CategoryKind.SPEND, "🛺"),
        Category(SHOPPING, "Shopping", CategoryKind.SPEND, "🛍️"),
        Category(TRAVEL, "Travel", CategoryKind.SPEND, "🚆"),
        Category(BILLS, "Bills & recharges", CategoryKind.SPEND, "💡"),
        Category(ENTERTAINMENT, "Fun", CategoryKind.SPEND, "🎬"),
        Category(SUBSCRIPTIONS, "Subscriptions", CategoryKind.SPEND, "🔁"),
        Category(RENT, "Rent", CategoryKind.SPEND, "🏠"),
        Category(HEALTH, "Health", CategoryKind.SPEND, "💊"),
        Category(EDUCATION, "Learning", CategoryKind.SPEND, "📚"),
        Category(PEOPLE, "People", CategoryKind.SPEND, "🤝"),
        Category(TRANSFER, "Own transfers", CategoryKind.TRANSFER, "🔄"),
        Category(INCOME, "Income", CategoryKind.INCOME, "💰"),
        Category(REFUND, "Refunds", CategoryKind.INCOME, "↩️"),
        Category(SAVINGS, "Savings", CategoryKind.SAVING, "🌱"),
        Category(OTHER, "Other", CategoryKind.SPEND, "•"),
    )

    fun byId(id: String?): Category? = defaults.firstOrNull { it.id == id }
}

@Serializable
enum class RuleKind {
    /** Exact (normalised) VPA. */
    VPA,

    /** Exact normalised counterparty name. */
    NAME,

    /** Merchant keyword: a token of the name or VPA, or (6+ letters) contained in the joined name. */
    KEYWORD,
}

@Serializable
enum class RuleOrigin { SEED, LEARNED }

/**
 * One category rule. [direction] null applies to both directions.
 * Learned rules always beat seed rules; within an origin VPA beats NAME beats KEYWORD.
 */
@Serializable
data class CategoryRule(
    val id: String,
    val kind: RuleKind,
    val key: String,
    val categoryId: String,
    val direction: Direction? = Direction.DEBIT,
    val origin: RuleOrigin = RuleOrigin.LEARNED,
    val hits: Int = 1,
    val updatedAt: Long = 0,
)

/**
 * Immutable rule book. Implements [Categorizer] so a [app.ledgerline.core.Ledger] can use it directly.
 * [learn] returns a new book; the old one is unchanged.
 */
class CategoryRules(rules: List<CategoryRule> = SeedRules.rules) : Categorizer {
    val rules: List<CategoryRule> = rules.toList()

    private val learnedVpa = HashMap<String, CategoryRule>()
    private val learnedName = HashMap<String, CategoryRule>()
    private val seedVpa = HashMap<String, CategoryRule>()
    private val seedName = HashMap<String, CategoryRule>()
    private val keywords = ArrayList<CategoryRule>()

    init {
        for (r in this.rules) {
            when (r.kind) {
                RuleKind.VPA -> (if (r.origin == RuleOrigin.LEARNED) learnedVpa else seedVpa)[slot(r.direction, r.key)] = r
                RuleKind.NAME -> (if (r.origin == RuleOrigin.LEARNED) learnedName else seedName)[slot(r.direction, r.key)] = r
                RuleKind.KEYWORD -> keywords.add(r)
            }
        }
    }

    override fun categorize(direction: Direction, counterparty: String?, vpa: String?): String? =
        explain(direction, counterparty, vpa)?.categoryId

    /** The rule that decides the category, or null when none applies. */
    fun explain(direction: Direction, counterparty: String?, vpa: String?): CategoryRule? {
        val v = Names.normaliseVpa(vpa)
        val n = Names.normalise(counterparty)
        if (v != null) lookup(learnedVpa, direction, v)?.let { return it }
        if (n.isNotEmpty()) lookup(learnedName, direction, n)?.let { return it }
        if (v != null) lookup(seedVpa, direction, v)?.let { return it }
        if (n.isNotEmpty()) lookup(seedName, direction, n)?.let { return it }
        val tokens = HashSet<String>()
        val compacts = ArrayList<String>()
        for (text in listOf(n, Names.vpaName(v))) {
            if (text.isEmpty()) continue
            tokens.addAll(text.split(' '))
            compacts.add(text.replace(" ", ""))
        }
        if (tokens.isEmpty()) return null
        for (r in keywords) { // list order: most specific first
            if (r.direction != null && r.direction != direction) continue
            if (r.key in tokens) return r
            if (r.key.length >= 6 && compacts.any { r.key in it }) return r
        }
        return null
    }

    /**
     * Learns from the owner setting [categoryId] on a payment: a VPA rule when the VPA is known and a
     * name rule when the counterparty name is known. Rules are direction-specific (paying a friend and
     * being paid back by them are different). Re-learning the same key moves it to the new category.
     */
    fun learn(direction: Direction, counterparty: String?, vpa: String?, categoryId: String, at: Long = 0): CategoryRules {
        val v = Names.normaliseVpa(vpa)
        val n = Names.normalise(counterparty)
        if (v == null && n.isEmpty()) return this
        val next = rules.toMutableList()
        fun upsert(kind: RuleKind, key: String) {
            val id = ruleId(kind, direction, key)
            val i = next.indexOfFirst { it.id == id }
            if (i < 0) {
                next.add(CategoryRule(id, kind, key, categoryId, direction, RuleOrigin.LEARNED, 1, at))
            } else {
                val old = next[i]
                next[i] = old.copy(categoryId = categoryId, hits = if (old.categoryId == categoryId) old.hits + 1 else 1, updatedAt = at)
            }
        }
        if (v != null) upsert(RuleKind.VPA, v)
        if (n.isNotEmpty()) upsert(RuleKind.NAME, n)
        return CategoryRules(next)
    }

    /** Learns from a user category edit on a transaction (ignores clearing the category). */
    fun learnFrom(txn: Transaction, categoryId: String?, at: Long = 0): CategoryRules =
        if (categoryId == null) this else learn(txn.direction, txn.counterparty, txn.vpa, categoryId, at)

    fun forget(ruleId: String): CategoryRules = CategoryRules(rules.filterNot { it.id == ruleId })

    fun learned(): List<CategoryRule> = rules.filter { it.origin == RuleOrigin.LEARNED }

    private fun lookup(map: Map<String, CategoryRule>, direction: Direction, key: String): CategoryRule? =
        map[slot(direction, key)] ?: map[slot(null, key)]

    companion object {
        private fun slot(direction: Direction?, key: String) = (direction?.name ?: "ANY") + "|" + key

        fun ruleId(kind: RuleKind, direction: Direction?, key: String): String =
            "rule_" + kind.name.lowercase() + "_" + (direction?.name?.lowercase() ?: "any") + "_" + key.replace(' ', '_')

        /** Learned rules from storage on top of the seed rules. */
        fun withLearned(learned: List<CategoryRule>): CategoryRules = CategoryRules(SeedRules.rules + learned)
    }
}

/** Seed rules for common Indian merchants. Order matters: more specific keywords come first. */
object SeedRules {
    private fun kw(categoryId: String, vararg keys: String, direction: Direction? = Direction.DEBIT): List<CategoryRule> =
        keys.map { k ->
            CategoryRule(CategoryRules.ruleId(RuleKind.KEYWORD, direction, k), RuleKind.KEYWORD, k, categoryId, direction, RuleOrigin.SEED, 0, 0)
        }

    val rules: List<CategoryRule> = listOf(
        // Moving money between the owner's own accounts, paying a credit card bill or loading a wallet
        // is not spending (the card swipes already were). Names are normalised first, so "Credit Card
        // Payment" reads "credit card" and "CRED" pays come from cred.club VPAs.
        kw(Categories.TRANSFER, "creditcard", "sbicard", "sbicards", "cardbill", "cred", "selftransfer", "ownaccount", "addmoney", "walletload"),
        // Specific sub-brands before their parents.
        kw(Categories.GROCERIES, "instamart", "swiggyinstamart", "amazonfresh", "jiomart", "bigbasket", "bbnow", "blinkit", "grofers", "zepto", "zeptonow", "zeptomarketplace", "dmart"),
        kw(Categories.SUBSCRIPTIONS, "netflix", "primevideo", "amazonprime", "hotstar", "jiohotstar", "spotify", "youtubepremium"),
        kw(Categories.FOOD, "swiggy", "zomato", "eatsure", "dominos", "zomatoonline"),
        kw(Categories.TRANSPORT, "uber", "ubertrip", "uberindia", "uberrides", "ola", "olacabs", "olamoney", "rapido", "fastag"),
        kw(Categories.TRAVEL, "irctc", "irctcuts", "irctcipay", "makemytrip", "goibibo", "redbus", "indigo", "ixigo"),
        kw(Categories.BILLS, "jio", "jioprepaid", "jiopostpaid", "jiofiber", "myjio", "reliancejio", "airtel", "bhartiairtel", "airtelprepaid", "vodafone", "bsnl", "electricity", "bescom", "tatapower"),
        kw(Categories.ENTERTAINMENT, "bookmyshow", "pvr", "inox"),
        kw(Categories.SHOPPING, "amazon", "amazonpay", "amzn", "flipkart", "myntra", "ajio", "meesho", "nykaa"),
        kw(Categories.HEALTH, "pharmeasy", "netmeds", "apollo", "practo", "tata1mg"),
        kw(Categories.INCOME, "stipend", "salary", "payroll", direction = Direction.CREDIT),
        kw(Categories.REFUND, "refund", "reversal", "cashback", direction = Direction.CREDIT),
    ).flatten()
}
