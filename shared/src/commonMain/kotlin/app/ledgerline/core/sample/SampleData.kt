package app.ledgerline.core.sample

import app.ledgerline.core.Account
import app.ledgerline.core.AccountKind
import app.ledgerline.core.CaptureState
import app.ledgerline.core.Category
import app.ledgerline.core.Direction
import app.ledgerline.core.Evidence
import app.ledgerline.core.Source
import app.ledgerline.core.TxnFields
import app.ledgerline.core.TxnStatus
import app.ledgerline.core.category.Categories
import app.ledgerline.core.goals.Goal
import app.ledgerline.core.goals.GoalContribution
import app.ledgerline.core.goals.Wish
import app.ledgerline.core.money.Bill
import app.ledgerline.core.money.Income
import app.ledgerline.core.money.MoneyInputs
import app.ledgerline.core.money.MoneyModel
import app.ledgerline.core.money.MoneySettings
import app.ledgerline.core.money.Schedule
import app.ledgerline.core.split.Expense
import app.ledgerline.core.split.Settlement
import app.ledgerline.core.split.SplitGroup
import app.ledgerline.core.split.SplitMember
import app.ledgerline.core.store.InMemoryLedgerStore
import app.ledgerline.core.store.LedgerBook
import app.ledgerline.core.store.LedgerStore
import app.ledgerline.core.time.Days
import app.ledgerline.core.time.plusDays
import kotlinx.datetime.LocalDate
import kotlin.random.Random

/** A user edit the sample applies after ingest, addressed by an evidence id of the transaction. */
data class SampleEdit(val evidenceId: String, val changes: Map<String, String?>)

/** Everything in the synthetic month. All names, VPAs, UTRs and account numbers are made up. */
data class SampleMonth(
    val now: Long,
    val today: LocalDate,
    val accounts: List<Account>,
    val categories: List<Category>,
    val evidence: List<Evidence>,
    val edits: List<SampleEdit>,
    val bills: List<Bill>,
    val incomes: List<Income>,
    val goals: List<Goal>,
    val contributions: List<GoalContribution>,
    val wishes: List<Wish>,
    val group: SplitGroup,
    val expenses: List<Expense>,
    val settlements: List<Settlement>,
    /** The capture switch as the sample shows it (the capture module stores the real one). */
    val captureState: CaptureState,
    val settings: MoneySettings,
) {
    /** Writes the month into [store] and opens a [LedgerBook] on it (edits applied, rules learned). */
    fun book(store: LedgerStore = InMemoryLedgerStore()): LedgerBook {
        store.inTransaction {
            accounts.forEach { store.upsertAccount(it) }
            categories.forEach { store.upsertCategory(it) }
            bills.forEach { store.upsertBill(it) }
            incomes.forEach { store.upsertIncome(it) }
            goals.forEach { store.upsertGoal(it) }
            contributions.forEach { store.insertContribution(it) }
            wishes.forEach { store.upsertWish(it) }
            store.setMoneySettings(settings)
        }
        val book = LedgerBook(store)
        book.ingestAll(evidence)
        for ((i, e) in edits.withIndex()) {
            val t = book.ledger.transactionForEvidence(e.evidenceId) ?: continue
            book.edit(t.id, e.changes, at = now - (edits.size - i) * 60_000L)
        }
        return book
    }

    fun moneyInputs(book: LedgerBook = book()): MoneyInputs = book.moneyInputs()
}

/**
 * A deterministic synthetic month (21 Nov to 20 Dec 2026, "now" is 20 Dec 19:30 IST) for UI
 * previews, screenshots and tests: Slice and SBI accounts, everyday UPI to made-up shops, a stipend,
 * rent, autopay bills, a split dinner, a declined card payment and its retry, a reversal, a refund,
 * goals with a running save streak, and a wishlist.
 */
object SampleData {
    val days = Days.IST
    val TODAY: LocalDate = LocalDate(2026, 12, 20)
    val NOW: Long = days.at(TODAY, 19, 30)
    private val START: LocalDate = LocalDate(2026, 11, 21)

    const val SLICE = "acc_slice"
    const val SBI = "acc_sbi"
    /** A credit card: what it owes is kept aside like a bill (never money to spend). */
    const val CARD = "acc_card"

    /**
     * The Mac's latest price check on the glasses (the wish's price is already this): one record for
     * the phone's wishlist, Ask and Insights card and the watch, so every screen quotes one price.
     */
    const val PRICE_CHECK_WISH = "wish_glasses"
    const val PRICE_CHECK_PAISE = 41_600_00L
    const val PRICE_BEFORE_PAISE = 44_300_00L
    val PRICE_CHECK_AT: Long = days.at(TODAY, 16, 30)

    /** When the Mac's AI is back in the usage-limited previews (phone chip, Ask sheet and watch): 9:30 PM tonight. */
    val AI_RESUMES_AT: Long = days.at(TODAY, 21, 30)

    private data class Shop(val name: String, val vpa: String, val min: Int, val max: Int, val weight: Int)

    private val shops = listOf(
        Shop("Chai Point Corner", "chai.corner@okaxis", 20, 50, 7),
        Shop("Sharma Kirana Store", "sharma.kirana@paytm", 60, 300, 3),
        Shop("Swiggy", "swiggy.sample@ybl", 150, 380, 2),
        Shop("Zomato", "zomato.sample@ybl", 160, 360, 1),
        Shop("Uber", "uber.sample@axisbank", 80, 240, 2),
        Shop("Ola", "olacabs.sample@ybl", 70, 200, 1),
        Shop("Blinkit", "blinkit.sample@hdfcbank", 120, 420, 2),
        Shop("Zepto", "zepto.sample@ybl", 100, 380, 1),
        Shop("Campus Canteen", "campus.canteen@okicici", 40, 120, 5),
        Shop("Photocopy Hub", "photocopy.hub@okaxis", 10, 60, 1),
    )

    fun month(seed: Long = 2026L): SampleMonth {
        val r = Random(seed)
        val ev = ArrayList<Evidence>()
        var utrSeq = 634_500_000_000L
        var n = 0
        fun utr() = (++utrSeq).toString()
        fun t(d: LocalDate, h: Int, m: Int, s: Int = 0) = days.at(d, h, m, s)

        /** One payment seen by a screen read, a notification and sometimes a bank email/statement line. */
        fun payment(
            d: LocalDate, h: Int, m: Int, rupees: Long, name: String, vpa: String?, account: String,
            dir: Direction = Direction.DEBIT, app: String = if (account == SLICE) "slice" else "phonepe",
            status: TxnStatus = TxnStatus.CONFIRMED, screen: Boolean = r.nextInt(5) != 0, email: Boolean = r.nextInt(3) == 0,
            statement: Boolean = r.nextInt(4) == 0, paise: Long = 0,
        ): String {
            val k = "p${++n}"
            val at = t(d, h, m)
            val amount = rupees * 100 + paise
            val u = utr()
            val hint = if (account == SLICE) "Slice XX1234" else "SBI A/c XX5678"
            if (screen) ev += Evidence("$k-a11y", Source.ACCESSIBILITY, "a11y:$app:$at", dir, amount, "INR", null, name.uppercase(), vpa, if (r.nextBoolean()) u else null, at, at + 2_000, status, app, null, "sample-1")
            ev += Evidence("$k-notif", Source.NOTIFICATION, "notif:$app:$k", dir, amount, "INR", hint, name, null, null, at + 6_000, at + 6_000, status, app, null, "sample-1")
            if (email) ev += Evidence("$k-mail", Source.GMAIL, "gmail:$k", dir, amount, "INR", hint.substringAfter(' '), vpa ?: name, null, u, at + 30_000, at + 35 * 60_000, status, "gmail", null, "sample-1")
            // A statement line appears the next morning, so only for days before today.
            if (statement && status == TxnStatus.CONFIRMED && d < TODAY) ev += Evidence("$k-aa", Source.ACCOUNT_AGGREGATOR, "aa:$u", dir, amount, "INR", hint.substringAfter(' '), "UPI/$u/${name.uppercase()}", null, u, days.at(d.plusDays(1), 9), days.at(d.plusDays(1), 9) + 1, status, null, null, "sample-1")
            return k
        }

        // Everyday spending: a few UPI payments most days; 19 Dec is a no-spend day.
        var d = START
        while (d <= TODAY) {
            if (d != LocalDate(2026, 12, 19)) {
                val count = when { d == TODAY -> 2; r.nextInt(4) == 0 -> 1; else -> 1 + r.nextInt(3) }
                var minute = 8 * 60 + r.nextInt(90)
                repeat(count) {
                    val shop = pick(r)
                    val rupees = (shop.min + r.nextInt(shop.max - shop.min + 1)).toLong()
                    // Same draws in the same order as the defaults; today's bank emails have all arrived by "now"
                    // (no statement line can exist yet, so today's payments show their third sighting by mail).
                    payment(d, minute / 60, minute % 60, rupees, shop.name, shop.vpa, if (r.nextBoolean()) SBI else SLICE,
                        screen = r.nextInt(5) != 0, email = r.nextInt(3) == 0 || d == TODAY, statement = r.nextInt(4) == 0)
                    minute += 60 + r.nextInt(150)
                    if (d == TODAY) minute = minOf(minute, 18 * 60 + 40)
                }
            }
            d = d.plusDays(1)
        }

        // Stipend on 1 Dec into SBI (notification + bank email with UTR).
        payment(LocalDate(2026, 12, 1), 10, 5, 25_000, "Acme Labs Stipend", "payroll.acmelabs@okicici", SBI, Direction.CREDIT, app = "yono", screen = false, email = true, statement = true)
        // Top up Slice from SBI on 2 Dec (an own transfer: one debit, one credit).
        val topOut = payment(LocalDate(2026, 12, 2), 9, 0, 6_000, "Slice top-up", null, SBI, app = "yono", screen = false, email = true, statement = true)
        val topIn = payment(LocalDate(2026, 12, 2), 9, 1, 6_000, "Top-up from SBI", null, SLICE, Direction.CREDIT, app = "slice", screen = false, email = false, statement = false)
        // Rent on 5 Dec to the (made-up) landlord.
        val rent = payment(LocalDate(2026, 12, 5), 9, 15, 8_000, "Meera Kapoor", "meera.kapoor@okhdfc", SBI, app = "phonepe", email = true, statement = true)
        // Autopay: Netflix on 15 Dec, Jio recharge on 20 Dec (notification + email only).
        payment(LocalDate(2026, 12, 15), 6, 2, 199, "Netflix", "netflix.sample@hdfcbank", SLICE, app = "slice", screen = false, email = true, statement = false)
        payment(LocalDate(2026, 12, 20), 7, 30, 349, "Reliance Jio", "jio.sample@sbi", SBI, app = "yono", screen = false, email = true, statement = false)
        // Split dinner on 13 Dec, paid on Slice; Asha pays back her share the next day.
        val dinner = payment(LocalDate(2026, 12, 13), 21, 40, 2_400, "Spice Route Restaurant", "spice.route@okaxis", SLICE, app = "slice", email = true, statement = false)
        payment(LocalDate(2026, 12, 14), 11, 5, 600, "Asha Verma", "asha.verma@okicici", SLICE, Direction.CREDIT, app = "slice", email = false, statement = false)
        // Declined card payment on 18 Dec, then a successful retry two minutes later.
        val declined = payment(LocalDate(2026, 12, 18), 20, 10, 1_299, "Flipkart", null, SBI, app = "flipkart", status = TxnStatus.FAILED, screen = false, email = true, statement = false)
        payment(LocalDate(2026, 12, 18), 20, 12, 1_299, "Flipkart", null, SBI, app = "flipkart", screen = false, email = true, statement = true)
        // A UPI payment that failed at the bank and was reversed three days later (same UTR).
        val revAt = t(LocalDate(2026, 12, 9), 13, 20)
        val revUtr = utr()
        ev += Evidence("rev-notif", Source.NOTIFICATION, "notif:gpay:rev", Direction.DEBIT, 450_00, "INR", "SBI A/c XX5678", "Zepto", null, revUtr, revAt, revAt, TxnStatus.CONFIRMED, "gpay", null, "sample-1")
        ev += Evidence("rev-mail", Source.GMAIL, "gmail:rev", Direction.DEBIT, 450_00, "INR", "XX5678", "zepto.sample@ybl", null, revUtr, revAt + 3 * 86_400_000L, revAt + 3 * 86_400_000L, TxnStatus.REVERSED, "gmail", null, "sample-1")
        // A refund credited by Amazon on 16 Dec for an earlier order.
        payment(LocalDate(2026, 11, 28), 18, 0, 899, "Amazon", "amazon.sample@apl", SLICE, app = "amazon", screen = false, email = true, statement = false)
        payment(LocalDate(2026, 12, 16), 12, 0, 899, "Amazon refund", "amazon.sample@apl", SLICE, Direction.CREDIT, app = "amazon", screen = false, email = true, statement = false)
        // One ambiguous pair the owner should look at: a screen read and a bank ping 8 minutes apart, no payee on the ping.
        val amb = t(LocalDate(2026, 12, 17), 17, 0)
        ev += Evidence("amb-a11y", Source.ACCESSIBILITY, "a11y:gpay:amb", Direction.DEBIT, 150_00, "INR", null, "STATIONERY MART", "stationery.mart@okaxis", null, amb, amb, TxnStatus.CONFIRMED, "gpay", null, "sample-1")
        ev += Evidence("amb-notif", Source.NOTIFICATION, "notif:bank:amb", Direction.DEBIT, 150_00, "INR", null, null, null, null, amb + 8 * 60_000, amb + 8 * 60_000, TxnStatus.CONFIRMED, "sbi", null, "sample-1")

        val accounts = listOf(
            Account(SLICE, "Slice", AccountKind.BANK, "1234", listOf("slice"), openingBalancePaise = 1_500_00, openingAt = days.startOf(START)),
            Account(SBI, "SBI Savings", AccountKind.BANK, "5678", listOf("sbi", "yono", "sbi a/c"), openingBalancePaise = 4_000_00, openingAt = days.startOf(START)),
            Account(CARD, "SBI Card", AccountKind.CARD, "9012", listOf("sbi card"), openingBalancePaise = -1_240_00, openingAt = days.startOf(START), spendable = false),
        )
        val categories = Categories.defaults.map {
            when (it.id) {
                Categories.FOOD -> it.copy(monthlyBudgetPaise = 6_000_00)
                Categories.TRANSPORT -> it.copy(monthlyBudgetPaise = 2_000_00)
                Categories.GROCERIES -> it.copy(monthlyBudgetPaise = 3_000_00)
                else -> it
            }
        }
        val bills = listOf(
            Bill("bill_rent", "Rent", 8_000_00, Schedule.Monthly(5), SBI, Categories.RENT, "Meera Kapoor", "meera.kapoor@okhdfc"),
            Bill("bill_netflix", "Netflix", 199_00, Schedule.Monthly(15), SLICE, Categories.SUBSCRIPTIONS, "Netflix", "netflix.sample@hdfcbank", autopay = true),
            Bill("bill_jio", "Jio recharge", 349_00, Schedule.Monthly(20), SBI, Categories.BILLS, "Reliance Jio", "jio.sample@sbi", autopay = true),
        )
        val incomes = listOf(Income("inc_stipend", "Stipend", 25_000_00, Schedule.Monthly(1), SBI, "Acme Labs"))
        val baseGoals = listOf(
            Goal("goal_laptop", "Laptop fund", 90_000_00, 31_000_00, LocalDate(2027, 6, 30), 1, "A laptop of my own for projects", "💻", days.startOf(START)),
            Goal("goal_goa", "Goa trip", 15_000_00, 6_900_00, LocalDate(2027, 2, 14), 2, "Trip with the flatmates", "🏖️", days.startOf(START)),
            Goal("goal_emergency", "Emergency fund", 50_000_00, 12_000_00, null, 3, "Three months of rent", "🛟", days.startOf(START)),
        )
        // A save streak: for the last 9 days (today included) put aside exactly each dated goal's daily need.
        val contributions = ArrayList<GoalContribution>()
        val goals = baseGoals.toMutableList()
        val model = MoneyModel()
        for (back in 8 downTo 0) {
            val day = TODAY.plusDays(-back)
            val inputs = MoneyInputs(accounts, emptyList(), goals = goals, contributions = contributions)
            for (g in model.saveTarget(inputs, day)) {
                val c = GoalContribution("contrib_${day}_${g.goalId}", g.goalId, g.dailyPaise, days.at(day, 21, 0).coerceAtMost(NOW - 60_000), null, "Daily set-aside")
                contributions += c
                val i = goals.indexOfFirst { it.id == g.goalId }
                goals[i] = goals[i].copy(savedPaise = goals[i].savedPaise + c.amountPaise)
            }
        }
        val wishes = listOf(
            Wish(PRICE_CHECK_WISH, "Smart glasses", PRICE_CHECK_PAISE, null, 5, null, days.startOf(START)),
            Wish("wish_keyboard", "Mechanical keyboard", 6_500_00, null, 4, null, days.startOf(START)),
            Wish("wish_shoes", "Running shoes", 3_999_00, null, 3, null, days.startOf(START)),
            Wish("wish_earbuds", "Noise-cancelling earbuds", 12_999_00, null, 4, "goal_goa", days.startOf(START)),
            Wish("wish_scooter", "Electric scooter", 1_10_000_00, null, 2, null, days.startOf(START)),
        )
        val group = SplitGroup("group_flat", "Flat 3B dinners", listOf(
            SplitMember("me", "Me", true), SplitMember("asha", "Asha Verma"), SplitMember("ravi", "Ravi Nair"), SplitMember("neha", "Neha Joshi"),
        ), days.startOf(START))
        val expenses = listOf(
            Expense.paidByOne("exp_dinner", group.id, "Dinner at Spice Route", 2_400_00, "me", group.memberIds, at = t(LocalDate(2026, 12, 13), 21, 40), txnId = "txn_$dinner-a11y"),
            Expense.paidByOne("exp_cab", group.id, "Cab back", 360_00, "ravi", listOf("me", "ravi", "neha"), at = t(LocalDate(2026, 12, 13), 23, 0)),
        )
        val settlements = listOf(Settlement("settle_asha", group.id, "asha", "me", 600_00, t(LocalDate(2026, 12, 14), 11, 5)))
        val edits = listOf(
            SampleEdit("$rent-notif", mapOf(TxnFields.CATEGORY to Categories.RENT, TxnFields.NOTE to "December rent")),
            SampleEdit("$dinner-notif", mapOf(TxnFields.SPLIT to "exp_dinner", TxnFields.NOTE to "Flatmates dinner")),
            SampleEdit("p1-notif", mapOf(TxnFields.CATEGORY to Categories.FOOD)),
            SampleEdit("$declined-notif", mapOf(TxnFields.NOTE to "Card declined, retried")),
            SampleEdit("$topOut-notif", mapOf(TxnFields.CATEGORY to Categories.TRANSFER)),
            SampleEdit("$topIn-notif", mapOf(TxnFields.CATEGORY to Categories.TRANSFER)),
        )
        // Teach "Chai Point Corner" and the canteen as food, so the rest of the month follows.
        val teach = shops.filter { it.name == "Chai Point Corner" || it.name == "Campus Canteen" || it.name == "Sharma Kirana Store" || it.name == "Photocopy Hub" }
            .mapNotNull { s -> ev.firstOrNull { it.counterpartyRaw == s.name && it.source == Source.NOTIFICATION }?.let { e ->
                SampleEdit(e.id, mapOf(TxnFields.CATEGORY to when (s.name) {
                    "Sharma Kirana Store" -> Categories.GROCERIES
                    "Photocopy Hub" -> Categories.EDUCATION
                    else -> Categories.FOOD
                }))
            } }
        return SampleMonth(
            now = NOW, today = TODAY, accounts = accounts, categories = categories, evidence = ev, edits = edits + teach,
            bills = bills, incomes = incomes, goals = goals, contributions = contributions, wishes = wishes,
            group = group, expenses = expenses, settlements = settlements,
            captureState = CaptureState(quietApps = setOf("com.example.notes")),
            settings = MoneySettings(safetyBufferPaise = 2_000_00, goalsEarmarkedInSpendable = false),
        )
    }

    private fun pick(r: Random): Shop {
        val total = shops.sumOf { it.weight }
        var x = r.nextInt(total)
        for (s in shops) { if (x < s.weight) return s; x -= s.weight }
        return shops.last()
    }
}
