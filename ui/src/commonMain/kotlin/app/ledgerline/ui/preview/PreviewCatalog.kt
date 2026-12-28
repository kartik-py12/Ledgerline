package app.ledgerline.ui.preview

import androidx.compose.runtime.Composable
import app.ledgerline.core.Direction
import app.ledgerline.core.Evidence
import app.ledgerline.core.Source
import app.ledgerline.core.sample.SampleData
import app.ledgerline.ui.components.AppFrame
import app.ledgerline.ui.components.Tab
import app.ledgerline.ui.data.FakeRepository
import app.ledgerline.ui.data.HubState
import app.ledgerline.ui.data.HubStatus
import app.ledgerline.ui.data.Permission
import app.ledgerline.ui.data.PermissionStatus
import app.ledgerline.ui.screens.detail.DetailSheet
import app.ledgerline.ui.screens.detail.TxnDetailActions
import app.ledgerline.ui.screens.detail.TxnDetailPresenter
import app.ledgerline.ui.screens.detail.TxnDetailScreen
import app.ledgerline.ui.screens.detail.TxnDetailUiState
import app.ledgerline.core.TxnStatus
import app.ledgerline.ui.screens.insights.InsightsActions
import app.ledgerline.ui.screens.insights.InsightsPresenter
import app.ledgerline.ui.screens.insights.InsightsScreen
import app.ledgerline.ui.screens.insights.InsightsUiState
import app.ledgerline.ui.screens.insights.Period
import app.ledgerline.ui.screens.goals.GoalsActions
import app.ledgerline.ui.screens.goals.GoalsPresenter
import app.ledgerline.ui.screens.goals.GoalsScreen
import app.ledgerline.ui.screens.goals.GoalsUiState
import app.ledgerline.core.goals.Lane
import app.ledgerline.core.time.plusDays
import app.ledgerline.ui.screens.timeline.TimelineActions
import app.ledgerline.ui.screens.timeline.TimelineFilter
import app.ledgerline.ui.screens.timeline.TimelinePresenter
import app.ledgerline.ui.screens.timeline.TimelineScreen
import app.ledgerline.ui.screens.timeline.TimelineUiState
import app.ledgerline.ui.screens.today.TodayActions
import app.ledgerline.ui.screens.today.TodayPresenter
import app.ledgerline.ui.screens.today.TodayScreen
import app.ledgerline.ui.screens.today.TodaySheet
import app.ledgerline.ui.screens.today.TodayUiState
import app.ledgerline.ui.theme.LedgerMotion
import app.ledgerline.ui.theme.LedgerTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers

/**
 * Screens rendered to docs/screenshots/phone by :desktopPreview (`./gradlew :desktopPreview:renderScreens`).
 * Each entry becomes <id>.png; [screen] groups entries on the contact sheet.
 */
data class PreviewScreen(
    val id: String,
    val screen: String = id.substringBefore('-'),
    val caption: String = id.substringAfter('-').replace('-', ' '),
    val widthDp: Int = 412,
    val heightDp: Int = 915,
    val content: @Composable () -> Unit,
)

/** A scope for presenters that previews refresh by hand (nothing is launched on it). */
internal val PreviewScope = CoroutineScope(Dispatchers.Unconfined)

internal fun repo(hub: HubState = HubState.CONNECTED_LAN, empty: Boolean = false) =
    FakeRepository(hub = HubStatus(hub, lastInsightAt = SampleData.NOW - 18 * 60_000L), empty = empty)

@Composable
internal fun Phone(tab: Tab?, reduced: Boolean = true, toast: String? = null, timelineBadge: Boolean = true, content: @Composable () -> Unit) {
    LedgerTheme(LedgerMotion(reduced = reduced)) {
        AppFrame(tab = tab, timelineBadge = timelineBadge, toast = toast, content = content)
    }
}

private object NoTodayActions : TodayActions

internal fun todayState(r: FakeRepository, setup: (TodayPresenter) -> Unit = {}): TodayUiState =
    TodayPresenter(r, PreviewScope).also { it.refresh(); setup(it) }.state.value

internal fun chaiAt(minuteAfterNow: Int, rupees: Long, name: String = "Chai Point Corner", vpa: String = "chai.corner@okaxis"): Evidence {
    val at = SampleData.NOW + minuteAfterNow * 60_000L
    return Evidence("preview-$name-$at", Source.ACCESSIBILITY, "a11y:slice:preview:$at", Direction.DEBIT, rupees * 100, "INR", null, name.uppercase(), vpa, null, at, at, app = "slice", parserVersion = "preview")
}

object PreviewCatalog {
    val screens: List<PreviewScreen> by lazy { today() + timeline() + detail() + insights() + goals() }

    private fun todayEntry(id: String, toast: String? = null, state: () -> TodayUiState) =
        PreviewScreen(id) { val s = state(); Phone(Tab.Today, toast = toast ?: (s as? TodayUiState.Content)?.toast) { TodayScreen(s, NoTodayActions) } }

    private fun today(): List<PreviewScreen> = listOf(
        todayEntry("today-content") { todayState(repo()) },
        todayEntry("today-loading") { TodayUiState.Loading },
        todayEntry("today-empty") { todayState(repo(empty = true)) },
        todayEntry("today-error") { TodayUiState.Error("database is locked") },
        todayEntry("today-new-payment") {
            val r = repo()
            todayState(r) { p -> r.setNow(SampleData.NOW + 60_000); r.simulateIncoming(chaiAt(1, 30)); p.refresh() }
        },
        todayEntry("today-over") {
            val r = repo()
            todayState(r) { p -> r.setNow(SampleData.NOW + 60_000); r.simulateIncoming(chaiAt(1, 350, "Swiggy", "swiggy.sample@ybl")); p.refresh() }
        },
        todayEntry("today-paused") { val r = repo(); r.pauseCapture(60 * 60_000L); todayState(r) },
        todayEntry("today-degraded") {
            val r = repo(); r.setPermissions(Permission.entries.map { PermissionStatus(it, it != Permission.NOTIFICATIONS) }); todayState(r)
        },
        todayEntry("today-mac-asleep") { todayState(repo(HubState.MAC_UNREACHABLE)) },
        todayEntry("today-how-we-got") { todayState(repo()) { it.openSheet(TodaySheet.HowWeGot) } },
        todayEntry("today-save-sheet") { todayState(repo()) { it.openSheet(TodaySheet.SaveBreakdown) } },
        todayEntry("today-profile") { todayState(repo()) { it.openSheet(TodaySheet.Profile) } },
    )

    private object NoTimeline : TimelineActions

    private fun timelineEntry(id: String, state: () -> TimelineUiState) =
        PreviewScreen(id) { val s = state(); Phone(Tab.Timeline, toast = (s as? TimelineUiState.Content)?.toast) { TimelineScreen(s, NoTimeline) } }

    private fun tl(r: FakeRepository = repo(), setup: (TimelinePresenter) -> Unit = {}) =
        TimelinePresenter(r, PreviewScope).also { it.refresh(); setup(it) }.state.value

    private fun timeline(): List<PreviewScreen> = listOf(
        timelineEntry("timeline-content") { tl() },
        timelineEntry("timeline-loading") { TimelineUiState.Loading },
        timelineEntry("timeline-empty") { tl(repo(empty = true)) },
        timelineEntry("timeline-needs-review") { tl { it.setFilter(TimelineFilter.NeedsReview) } },
        timelineEntry("timeline-review-done") { tl { p -> (p.state.value as TimelineUiState.Content).review?.let { p.samePayment(it.txnId) }; p.setFilter(TimelineFilter.NeedsReview) } },
        timelineEntry("timeline-scrolled") { tl { it.setFilter(TimelineFilter.Out) } },
        timelineEntry("timeline-in") { tl { it.setFilter(TimelineFilter.In) } },
        timelineEntry("timeline-search") { tl { it.search("canteen") } },
        timelineEntry("timeline-paused") { val r = repo(); r.pauseCapture(60 * 60_000L); tl(r) },
    )

    private object NoDetail : TxnDetailActions

    /** Finds a sample transaction by payee (and an optional extra test). */
    internal fun txn(r: FakeRepository, payee: String, extra: (app.ledgerline.core.Transaction) -> Boolean = { true }): String =
        r.transactions().first { (it.counterparty ?: "").contains(payee, ignoreCase = true) && extra(it) }.id

    private fun detailEntry(id: String, payee: String, extra: (app.ledgerline.core.Transaction) -> Boolean = { true }, setup: (TxnDetailPresenter) -> Unit = {}) =
        PreviewScreen(id) {
            val r = repo()
            val s = TxnDetailPresenter(r, PreviewScope, txn(r, payee, extra)).also { it.refresh(); setup(it) }.state.value
            Phone(null, toast = (s as? TxnDetailUiState.Content)?.toast) { TxnDetailScreen(s, NoDetail) }
        }

    private fun detail(): List<PreviewScreen> = listOf(
        detailEntry("detail-content", "Campus Canteen", { it.evidenceIds.size >= 3 }),
        detailEntry("detail-needs-review", "Stationery"),
        detailEntry("detail-declined", "Flipkart", { it.status == TxnStatus.FAILED }),
        detailEntry("detail-reversed", "Zepto", { it.status == TxnStatus.REVERSED }),
        detailEntry("detail-split", "Spice Route"),
        detailEntry("detail-credit", "Asha"),
        detailEntry("detail-category-sheet", "Stationery", setup = { it.openSheet(DetailSheet.Category) }),
        detailEntry("detail-goal-sheet", "Campus Canteen", setup = { it.openSheet(DetailSheet.AddToGoal) }),
        detailEntry("detail-split-sheet", "Spice Route", setup = { it.openSheet(DetailSheet.Split) }),
        detailEntry("detail-separate-sheet", "Stationery", setup = { p -> (p.state.value as TxnDetailUiState.Content).evidence.last().let { p.askSeparate(it.evidenceId) } }),
        PreviewScreen("detail-loading") { Phone(null) { TxnDetailScreen(TxnDetailUiState.Loading, NoDetail) } },
    )

    private object NoInsights : InsightsActions
    private object NoGoals : GoalsActions

    private fun insightsEntry(id: String, state: () -> InsightsUiState) =
        PreviewScreen(id) { val s = state(); Phone(Tab.Insights) { InsightsScreen(s, NoInsights) } }

    private fun ins(r: FakeRepository = repo(), setup: (InsightsPresenter) -> Unit = {}) =
        InsightsPresenter(r, PreviewScope).also { it.refresh(); setup(it) }.state.value

    private fun insights(): List<PreviewScreen> = listOf(
        insightsEntry("insights-month") { ins() },
        insightsEntry("insights-week") { ins { it.setPeriod(Period.Week) } },
        insightsEntry("insights-loading") { InsightsUiState.Loading },
        insightsEntry("insights-empty") { ins(repo(empty = true)) },
        insightsEntry("insights-mac-not-set-up") { ins(repo(HubState.NOT_SET_UP)) },
        insightsEntry("insights-mac-asleep") { ins(repo(HubState.MAC_UNREACHABLE)) },
        insightsEntry("insights-usage-limited") {
            val r = repo(); r.setHubState(HubStatus(HubState.USAGE_LIMITED, resumeAt = SampleData.days.at(SampleData.TODAY.plusDays(1), 4, 30), lastInsightAt = SampleData.NOW - 18 * 60_000L)); ins(r)
        },
    )

    private fun goalsEntry(id: String, state: () -> GoalsUiState) =
        PreviewScreen(id) { val s = state(); Phone(Tab.Goals, toast = (s as? GoalsUiState.Content)?.toast) { GoalsScreen(s, NoGoals) } }

    private fun gl(r: FakeRepository = repo(), setup: (GoalsPresenter) -> Unit = {}) =
        GoalsPresenter(r, PreviewScope).also { it.refresh(); setup(it) }.state.value

    private fun goals(): List<PreviewScreen> = listOf(
        goalsEntry("goals-content") { gl() },
        goalsEntry("goals-plan-lane") { gl { it.setLane(Lane.PLAN) } },
        goalsEntry("goals-someday-lane") { gl { it.setLane(Lane.SOMEDAY) } },
        goalsEntry("goals-afford-answer") { gl { it.editAfford("Smart glasses", "44,300"); it.checkAfford() } },
        goalsEntry("goals-afford-buy-now") { gl { it.editAfford("Running shoes", "2,499"); it.checkAfford() } },
        goalsEntry("goals-goal-sheet") { gl { it.openGoal("goal_goa") } },
        goalsEntry("goals-empty") { gl(repo(empty = true)) },
        goalsEntry("goals-loading") { GoalsUiState.Loading },
    )
}

