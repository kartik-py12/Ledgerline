package app.ledgerline.ui.screens.goals

import app.ledgerline.core.store.GoalDraft
import app.ledgerline.core.store.SaveResult
import app.ledgerline.core.store.WishDraft as CoreWishDraft
import kotlinx.coroutines.launch

import app.ledgerline.ui.screens.forms.FormActions
import app.ledgerline.ui.screens.forms.FormHost
import app.ledgerline.ui.screens.forms.FormState
import app.ledgerline.ui.screens.forms.WishDraft
import app.ledgerline.ui.state.AffordCopy

import app.ledgerline.core.goals.AffordAnswer
import app.ledgerline.core.goals.Lane
import app.ledgerline.core.money.WinKind
import app.ledgerline.ui.Fmt
import app.ledgerline.ui.data.LedgerRepository
import app.ledgerline.ui.state.Presenter
import kotlinx.coroutines.CoroutineScope

data class GoalRow(
    val id: String,
    val name: String,
    val savedPaise: Long,
    val targetPaise: Long,
    val fraction: Float,
    val line: String,
    val milestoneAt: Float?,
    val reached: Boolean,
    val behind: String?,
    val dailyPaise: Long,
)

data class WishRow(
    val id: String,
    val name: String,
    val pricePaise: Long,
    val want: Int,
    val lane: Lane,
    val reason: String,
    /** PLAN: "₹260 a day → yours by 18 May". */
    val planLine: String?,
)

data class SetAsideLine(val totalPaise: Long, val parts: List<Pair<String, Long>>, val done: Boolean)

data class AffordForm(val name: String = "", val priceText: String = "", val answer: AffordAnswer? = null)

enum class GoalsSheet { None, Goal, Add }

sealed interface GoalsUiState {
    data object Loading : GoalsUiState
    data class Error(val message: String) : GoalsUiState
    data class Content(
        val setAside: SetAsideLine?,
        val goals: List<GoalRow>,
        val lane: Lane,
        val laneCounts: Map<Lane, Int>,
        val wishes: List<WishRow>,
        val afford: AffordForm,
        val sheet: GoalsSheet = GoalsSheet.None,
        val sheetGoal: GoalRow? = null,
        val sheetHistory: List<Pair<String, Long>> = emptyList(),
        val toast: String? = null,
        val form: FormState? = null,
        /** The verdict and words for the afford answer, from the shared [AffordCopy]. */
        val affordVerdict: String? = null,
        val affordReason: String? = null,
    ) : GoalsUiState
}

interface GoalsActions : FormActions {
    fun setLane(l: Lane) {}
    fun openGoal(id: String) {}
    fun closeSheet() {}
    fun openAdd() {}
    fun setAsideNow(goalId: String, paise: Long) {}
    fun editAfford(name: String, priceText: String) {}
    fun checkAfford() {}
    fun startPlan(wishId: String) {}
    fun markBought(wishId: String) {}
    fun addAffordToWishlist() {}
    fun editGoal(goalId: String) {}
    fun addGoal() {}
    fun addWish() {}
    fun editWish(wishId: String) {}
    fun notNow(wishId: String) {}
}

class GoalsPresenter(repo: LedgerRepository, scope: CoroutineScope) : Presenter<GoalsUiState>(repo, scope, GoalsUiState.Loading), GoalsActions {
    private var lane: Lane? = null
    private var afford = AffordForm()
    private var sheet = GoalsSheet.None
    private var sheetGoalId: String? = null
    private var toast: String? = null
    private var hidden = setOf<String>()
    val forms = FormHost(repo, scope, ::refresh) { toast = it }

    override fun errorState(e: Throwable) = GoalsUiState.Error(e.message ?: "Couldn't load goals")

    override fun build(): GoalsUiState {
        val today = repo.today()
        val daily = today.saveBreakdown.associate { it.goalId to it.dailyPaise }
        val milestones = today.wins.filter { it.kind == WinKind.GOAL_MILESTONE }.associate { w -> w.refId to Regex("(\\d+)%").find(w.message)?.groupValues?.get(1)?.toIntOrNull() }
        val goals = repo.goals().map { g ->
            val d = daily[g.id] ?: 0L
            val passed = milestones[g.id]
            val parts = buildList {
                add(g.targetDate?.let { "By ${Fmt.shortDate(it)}" + if (it.year != today.date.year) " ${it.year}" else "" } ?: "No date")
                add(if (d > 0) "${Fmt.money(d)} a day" else "adds when there's room")
                if (passed != null) add("passed $passed% today") else g.reason?.let { add("‘$it’") }
            }
            GoalRow(g.id, g.name, g.savedPaise, g.targetPaise, Fmt.percent(g.savedPaise, g.targetPaise) / 100f, parts.joinToString(" · "), passed?.div(100f), g.isFunded, null, d)
        }
        val plans = repo.wishPlans().filterNot { it.wish.id in hidden }
        val counts = Lane.entries.associateWith { l -> plans.count { it.answer.lane == l } }
        val selected = lane ?: Lane.entries.firstOrNull { (counts[it] ?: 0) > 0 } ?: Lane.BUY_NOW
        val firstPlan = plans.firstOrNull { it.answer.lane == Lane.PLAN }
        val wishes = plans.filter { it.answer.lane == selected }.map { p ->
            val a = p.answer
            val standalone = if (a.lane == Lane.SOMEDAY) repo.canIAfford(p.wish.name, p.wish.pricePaise) else null
            val reason = AffordCopy.reason(a, today.safeToSpendTodayPaise, today.date, standalone, firstPlan?.answer, firstPlan?.wish?.name)
            WishRow(p.wish.id, p.wish.name, p.wish.pricePaise, p.wish.wantLevel, a.lane, reason, AffordCopy.planLine(a))
        }
        val setAside = if (today.saveTodayPaise > 0) SetAsideLine(today.saveTodayPaise, today.saveBreakdown.map { it.name.substringBefore(' ') to it.dailyPaise }, today.saveMet) else null
        val sg = goals.firstOrNull { it.id == sheetGoalId }
        val history = if (sg != null) repo.inputs().contributions.filter { it.goalId == sg.id }.sortedByDescending { it.at }.take(8).map { "${Fmt.shortDate(Fmt.date(it.at))} · ${it.note ?: "Set aside"}" to it.amountPaise } else emptyList()
        val aa = afford.answer
        return GoalsUiState.Content(setAside, goals, selected, counts, wishes, afford, sheet, sg, history, toast, forms.state,
            aa?.let { AffordCopy.verdict(it.lane) }, aa?.let { AffordCopy.reason(it, today.safeToSpendTodayPaise, today.date, it, firstPlan?.answer, firstPlan?.wish?.name) })
    }

    override fun setLane(l: Lane) { lane = l; refresh() }
    override fun openGoal(id: String) { sheetGoalId = id; sheet = GoalsSheet.Goal; refresh() }
    override fun openAdd() { sheet = GoalsSheet.Add; refresh() }
    override fun closeSheet() { sheet = GoalsSheet.None; refresh() }
    override fun setAsideNow(goalId: String, paise: Long) {
        repo.contribute(goalId, paise); sheet = GoalsSheet.None
        toast = "Set aside ${Fmt.money(paise)}"; refresh()
    }
    override fun editAfford(name: String, priceText: String) { afford = afford.copy(name = name, priceText = priceText, answer = null); refresh() }
    override fun checkAfford() {
        val price = parseRupees(afford.priceText) ?: return
        afford = afford.copy(answer = repo.canIAfford(afford.name.ifBlank { "It" }, price)); refresh()
    }
    /** "Start setting aside": a goal for the wish with the plan's date; the wish is linked to it. */
    override fun startPlan(wishId: String) {
        val p = repo.wishPlans().firstOrNull { it.wish.id == wishId } ?: return
        scope.launch {
            val goal = repo.addGoal(GoalDraft(p.wish.name, p.wish.pricePaise, p.answer.readyBy, FormHost.nextPriority(repo)))
            toast = when (goal) {
                is SaveResult.Ok -> {
                    repo.updateWish(p.wish.id, CoreWishDraft(p.wish.name, p.wish.pricePaise, p.wish.wantLevel, p.wish.link, goal.value.id))
                    "Started: ${p.answer.dailySetAsidePaise?.let { "${Fmt.whole(it)} a day for " } ?: ""}${p.wish.name.lowercase()}"
                }
                is SaveResult.Invalid -> goal.message
            }
            refresh()
        }
    }

    override fun markBought(wishId: String) {
        val name = repo.wishPlans().firstOrNull { it.wish.id == wishId }?.wish?.name ?: return
        scope.launch {
            toast = when (val r = repo.markWishBought(wishId)) { is SaveResult.Ok -> "Marked $name bought"; is SaveResult.Invalid -> r.message }
            refresh()
        }
    }

    override fun notNow(wishId: String) { hidden = hidden + wishId; toast = "Hidden until you open Goals again"; refresh() }
    override fun addGoal() { sheet = GoalsSheet.None; forms.openGoal() }
    override fun addWish() { sheet = GoalsSheet.None; forms.openWish() }
    override fun editGoal(goalId: String) { sheet = GoalsSheet.None; forms.openGoal(goalId) }
    override fun editWish(wishId: String) = forms.openWish(wishId)
    override fun addAffordToWishlist() {
        val price = parseRupees(afford.priceText) ?: return
        forms.openWish(prefill = WishDraft(name = afford.name.trim(), price = app.ledgerline.ui.screens.forms.FormRules.amountText(price)))
    }
    override fun editForm(f: FormState) = forms.editForm(f)
    override fun saveForm() = forms.saveForm()
    override fun deleteForm() = forms.deleteForm()
    override fun closeForm() = forms.closeForm()
    override fun markFormWishBought() = forms.markFormWishBought()
    fun clearToast() { toast = null; refresh() }

    companion object {
        /** "44,300" / "₹1,200.50" -> paise; null when it isn't a positive amount. */
        fun parseRupees(text: String): Long? {
            val clean = text.replace("₹", "").replace(",", "").trim()
            if (clean.isEmpty()) return null
            val whole = clean.substringBefore('.').toLongOrNull() ?: return null
            val frac = clean.substringAfter('.', "").take(2).padEnd(2, '0').let { if (it.isEmpty()) 0 else it.toLongOrNull() ?: return null }
            val p = whole * 100 + frac
            return if (p > 0) p else null
        }
    }
}
