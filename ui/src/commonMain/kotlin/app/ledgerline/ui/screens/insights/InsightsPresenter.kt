package app.ledgerline.ui.screens.insights

import app.ledgerline.core.Direction
import app.ledgerline.core.category.Categories
import app.ledgerline.core.money.MoneyModel
import app.ledgerline.core.time.daysTo
import app.ledgerline.core.time.firstOfMonth
import app.ledgerline.core.time.lengthOfMonth
import app.ledgerline.core.time.plusDays
import app.ledgerline.ui.Fmt
import app.ledgerline.ui.data.HubState
import app.ledgerline.ui.data.InsightCard
import app.ledgerline.ui.data.LedgerRepository
import app.ledgerline.ui.state.ChipModel
import app.ledgerline.ui.state.Chips
import app.ledgerline.ui.state.Presenter
import app.ledgerline.ui.state.RowContext
import kotlinx.coroutines.CoroutineScope

enum class Period { Week, Month }

data class Bar(val label: String, val paise: Long)
data class CategoryLine(val id: String?, val name: String, val paise: Long, val budgetPaise: Long?, val note: String?, val good: Boolean, val alert: Boolean)
data class Place(val name: String, val visits: Int, val paise: Long)

/** What the "From your Mac" section shows. */
sealed interface MacSection {
    data class Cards(val cards: List<InsightCard>, val asOf: Long?, val basedOn: Int) : MacSection
    data object NotSetUp : MacSection
    data object Off : MacSection
}

sealed interface InsightsUiState {
    data object Loading : InsightsUiState
    data class Error(val message: String) : InsightsUiState
    data class Content(
        val period: Period,
        val kicker: String,
        val totalPaise: Long,
        val totalNote: String?,
        val compareTitle: String,
        val bars: List<Bar>,
        val categories: List<CategoryLine>,
        val places: List<Place>,
        val macChip: ChipModel?,
        val mac: MacSection,
        val emptyNote: String?,
        /** Counted payments in the period (0: the empty state, no hero). */
        val count: Int = 0,
    ) : InsightsUiState
}

interface InsightsActions {
    fun setPeriod(p: Period) {}
    fun openCategory(id: String?) {}
    fun askAbout(card: InsightCard) {}
    fun setUpMac() {}
}

class InsightsPresenter(repo: LedgerRepository, scope: CoroutineScope) : Presenter<InsightsUiState>(repo, scope, InsightsUiState.Loading), InsightsActions {
    private var period = Period.Month
    override fun errorState(e: Throwable) = InsightsUiState.Error(e.message ?: "Couldn't work out insights")

    override fun build(): InsightsUiState {
        val ctx = RowContext(repo)
        val today = repo.today().date
        val days = repo.model.days
        val from = if (period == Period.Month) today.firstOfMonth() else today.plusDays(-6)
        val lo = days.startOf(from)
        val hi = days.endOf(today)
        val inRange = repo.transactions().filter { it.occurredAt in lo until hi && it.direction == Direction.DEBIT && it.countsInTotals }
        val out = inRange.filter { t -> ctx.categories[t.categoryId]?.kind.let { it == null || it.name == "SPEND" } && t.goalId == null }
        val total = out.sumOf { it.amountPaise }
        val rent = out.filter { it.categoryId == Categories.RENT }.sumOf { it.amountPaise }
        val dayToDay = out.filter { ctx.isDayToDay(it) && it.categoryId != Categories.RENT }
        val elapsed = from.daysTo(today) + 1

        val bars: List<Bar>
        val compareTitle: String
        if (period == Period.Month) {
            val mid = from.plusDays(9)
            val a = dayToDay.filter { Fmt.date(it.occurredAt) <= mid }.sumOf { it.amountPaise }
            val b = dayToDay.filter { Fmt.date(it.occurredAt) > mid }.sumOf { it.amountPaise }
            bars = listOf(Bar(Fmt.range("1", "10 ${Fmt.shortDate(from).substringAfter(' ')}"), a), Bar(Fmt.range("11", "${today.day} ${Fmt.shortDate(today).substringAfter(' ')}"), b))
            compareTitle = "First and second ten days"
        } else {
            bars = (0..6).map { i -> val d = from.plusDays(i); Bar(Fmt.dayDate(d).substringBefore(' '), dayToDay.filter { Fmt.date(it.occurredAt) == d }.sumOf { it.amountPaise }) }
            compareTitle = "Day by day"
        }

        val byCat = out.groupBy { it.categoryId ?: if (it.splitId != null) "split:${it.splitId}" else null }
        val len = today.lengthOfMonth()
        val cats = byCat.map { (id, list) ->
            val cat = ctx.categories[id]
            val paise = list.sumOf { it.amountPaise }
            val split = list.firstOrNull { it.splitId != null }
            val budget = cat?.monthlyBudgetPaise?.takeIf { period == Period.Month }
            val underPace = budget != null && paise * len <= budget * elapsed
            val name = when {
                cat != null -> cat.name
                split != null -> "Split dinner (${ctx.displayName(split).substringBefore(' ')} ${ctx.displayName(split).split(' ').getOrNull(1) ?: ""})".replace(" )", ")")
                else -> "Needs a category"
            }
            val note = when {
                split != null && cat == null -> ctx.row(split).tagLine?.substringAfter("· ")
                budget != null -> if (underPace) "under pace" else "ahead of pace"
                else -> null
            }
            CategoryLine(id?.takeUnless { it.startsWith("split:") }, name, paise, budget, note, underPace, cat == null && split == null)
        }.sortedWith(compareBy<CategoryLine> { it.alert }.thenByDescending { it.paise })

        val places = out.filter { it.categoryId != Categories.RENT && !ctx.isPerson(it.counterparty) }
            .groupBy { ctx.displayName(it) }.map { (n, l) -> Place(n, l.size, l.sumOf { it.amountPaise }) }
            .sortedWith(compareByDescending<Place> { it.visits }.thenByDescending { it.paise }).take(4)

        val hub = repo.hub()
        val mac = when (hub.state) {
            HubState.NOT_SET_UP, HubState.REVOKED -> MacSection.NotSetUp
            HubState.OFF -> MacSection.Off
            else -> {
                val cards = repo.insights()
                MacSection.Cards(cards, cards.filterNot { it.stale }.maxOfOrNull { it.asOf }, repo.transactions().count { it.occurredAt >= days.startOf(today.firstOfMonth()) })
            }
        }
        val kicker = if (period == Period.Month) "${MoneyModel.monthName(today).uppercase()} SO FAR · $elapsed DAYS" else "LAST 7 DAYS"
        return InsightsUiState.Content(
            period = period,
            kicker = kicker,
            totalPaise = total,
            totalNote = if (rent > 0) "${Fmt.whole(total - rent)} without rent" else null,
            compareTitle = compareTitle,
            bars = bars,
            categories = cats,
            places = places,
            macChip = Chips.hub(hub),
            mac = mac,
            emptyNote = if (out.size in 1..2) "Only ${out.size} ${if (out.size == 1) "payment" else "payments"} so far this ${if (period == Period.Month) "month" else "week"}. Check back in a few days for patterns." else null,
            count = out.size,
        )
    }

    override fun setPeriod(p: Period) { period = p; refresh() }
}
