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
import app.ledgerline.ui.screens.accounts.AccountsActions
import app.ledgerline.ui.screens.accounts.AccountsPresenter
import app.ledgerline.ui.screens.accounts.AccountsScreen
import app.ledgerline.ui.screens.accounts.AccountsUiState
import app.ledgerline.ui.screens.shared.GroupActions
import app.ledgerline.ui.screens.shared.GroupPresenter
import app.ledgerline.ui.screens.shared.GroupScreen
import app.ledgerline.ui.screens.shared.GroupUiState
import app.ledgerline.ui.screens.shared.SharedActions
import app.ledgerline.ui.screens.shared.SharedPresenter
import app.ledgerline.ui.screens.shared.SharedScreen
import app.ledgerline.ui.screens.shared.SharedUiState
import app.ledgerline.ui.screens.capture.CaptureActions
import app.ledgerline.ui.screens.capture.CapturePresenter
import app.ledgerline.ui.screens.capture.CaptureScreen
import app.ledgerline.ui.screens.ask.AskActions
import app.ledgerline.ui.screens.ask.AskPresenter
import app.ledgerline.ui.screens.ask.AskSheet
import app.ledgerline.ui.screens.ask.AskUiState
import app.ledgerline.ui.screens.settings.SettingsActions
import app.ledgerline.ui.screens.settings.SettingsPresenter
import app.ledgerline.ui.screens.settings.SettingsScreen
import app.ledgerline.ui.screens.onboarding.OnboardingActions
import app.ledgerline.ui.screens.onboarding.OnboardingPresenter
import app.ledgerline.ui.screens.onboarding.OnboardingScreen
import app.ledgerline.ui.screens.onboarding.OnboardingStep
import app.ledgerline.ui.data.ForgetReceipt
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
internal fun Phone(tab: Tab?, reduced: Boolean = true, toast: String? = null, timelineBadge: Boolean = true, askConnected: Boolean = true, content: @Composable () -> Unit) {
    LedgerTheme(LedgerMotion(reduced = reduced)) {
        AppFrame(tab = tab, timelineBadge = timelineBadge, toast = toast, askConnected = askConnected, content = content)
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
    val screens: List<PreviewScreen> by lazy { withLower(today() + timeline() + detail() + insights() + goals() + accounts() + shared() + capture() + ask() + settings() + onboarding()) }

    /** Screens whose lower half matters get a second shot scrolled to the end ("-lower"). */
    private val lowerOf = setOf("today-content", "detail-content", "detail-split", "insights-month", "goals-content", "goals-afford-answer", "accounts-content", "group-flat", "capture-on", "settings-content")

    private fun withLower(list: List<PreviewScreen>): List<PreviewScreen> = list.flatMap { p ->
        if (p.id !in lowerOf) listOf(p) else listOf(p, p.copy(id = p.id + "-lower", caption = p.caption + " (scrolled)") {
            androidx.compose.runtime.CompositionLocalProvider(app.ledgerline.ui.components.LocalInitialScroll provides 100_000) { p.content() }
        })
    }

    private fun todayEntry(id: String, toast: String? = null, state: () -> TodayUiState) =
        PreviewScreen(id) { val s = state(); Phone(Tab.Today, toast = toast ?: (s as? TodayUiState.Content)?.toast, timelineBadge = !id.endsWith("empty"), askConnected = !id.endsWith("mac-asleep")) { TodayScreen(s, NoTodayActions) } }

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
        PreviewScreen(id) { val s = state(); Phone(Tab.Timeline, toast = (s as? TimelineUiState.Content)?.toast, timelineBadge = ((s as? TimelineUiState.Content)?.reviewCount ?: 0) > 0) { TimelineScreen(s, NoTimeline) } }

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
        PreviewScreen(id) { val s = state(); Phone(Tab.Insights, timelineBadge = !id.endsWith("empty"), askConnected = !(id.endsWith("asleep") || id.endsWith("limited") || id.endsWith("set-up"))) { InsightsScreen(s, NoInsights) } }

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
        PreviewScreen(id) { val s = state(); Phone(Tab.Goals, toast = (s as? GoalsUiState.Content)?.toast, timelineBadge = !id.endsWith("empty")) { GoalsScreen(s, NoGoals) } }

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

    private object NoAccounts : AccountsActions
    private object NoShared : SharedActions
    private object NoGroup : GroupActions
    private object NoCapture : CaptureActions
    private object NoAsk : AskActions
    private object NoSettings : SettingsActions
    private object NoOnboarding : OnboardingActions

    private fun accounts(): List<PreviewScreen> = listOf(
        PreviewScreen("accounts-content") { val s = AccountsPresenter(repo(), PreviewScope).also { it.refresh() }.state.value; Phone(null) { AccountsScreen(s, NoAccounts) } },
        PreviewScreen("accounts-mismatch") {
            val s = AccountsPresenter(repo(), PreviewScope, "SBI looks ₹450 off from your last statement.").also { it.refresh() }.state.value
            Phone(null) { AccountsScreen(s, NoAccounts) }
        },
        PreviewScreen("accounts-loading") { Phone(null) { AccountsScreen(AccountsUiState.Loading, NoAccounts) } },
        PreviewScreen("accounts-empty") { Phone(null) { AccountsScreen(AccountsUiState.Empty(), NoAccounts) } },
    )

    private fun group(id: String, setup: (GroupPresenter, FakeRepository) -> Unit = { _, _ -> }): GroupUiState {
        val r = repo()
        return GroupPresenter(r, PreviewScope, id).also { it.refresh(); setup(it, r) }.state.value
    }

    private fun groupEntry(id: String, state: () -> GroupUiState) =
        PreviewScreen(id) { val s = state(); Phone(null, toast = (s as? GroupUiState.Content)?.toast) { GroupScreen(s, NoGroup) } }

    private fun shared(): List<PreviewScreen> = listOf(
        PreviewScreen("shared-content") { val s = SharedPresenter(repo(), PreviewScope).also { it.refresh() }.state.value; Phone(Tab.Shared) { SharedScreen(s, NoShared) } },
        PreviewScreen("shared-empty") { val s = SharedPresenter(repo(empty = true), PreviewScope).also { it.refresh() }.state.value; Phone(Tab.Shared, timelineBadge = false) { SharedScreen(s, NoShared) } },
        PreviewScreen("shared-loading") { Phone(Tab.Shared) { SharedScreen(SharedUiState.Loading, NoShared) } },
        groupEntry("group-flat") { group("group_flat") },
        groupEntry("group-goa-you-owe") { group("group_goa") },
        groupEntry("group-settle-pay") { group("group_goa") { p, _ -> (p.state.value as GroupUiState.Content).transfers.first { it.mine }.let(p::openSettle) } },
        groupEntry("group-settle-returned") { group("group_goa") { p, _ -> (p.state.value as GroupUiState.Content).transfers.first { it.mine }.let(p::openSettle); p.payWithUpi() } },
        groupEntry("group-settle-seen") {
            group("group_goa") { p, r ->
                val tr = (p.state.value as GroupUiState.Content).transfers.first { it.mine }
                p.openSettle(tr); p.payWithUpi()
                r.setNow(SampleData.NOW + 3 * 60_000)
                r.simulateIncoming(chaiAt(3, tr.amountPaise / 100, "Ravi Nair", "ravi.nair@okaxis"))
                p.refresh()
            }
        },
        groupEntry("group-settle-mark") { group("group_flat") { p, _ -> (p.state.value as GroupUiState.Content).transfers.first().let(p::openSettle) } },
    )

    private fun captureEntry(id: String, r: () -> FakeRepository) = PreviewScreen(id) {
        val p = CapturePresenter(r(), PreviewScope).also { it.refresh() }
        Phone(null) { CaptureScreen(p.state.value, NoCapture) }
    }

    private fun capture(): List<PreviewScreen> = listOf(
        captureEntry("capture-on") { repo() },
        captureEntry("capture-paused") { repo().also { it.pauseCapture(60 * 60_000L) } },
        captureEntry("capture-degraded") { repo().also { it.setPermissions(Permission.entries.map { p -> PermissionStatus(p, p != Permission.NOTIFICATIONS) }) } },
    )

    /** Ask renders as its sheet over Today, as on the phone. */
    private fun askEntry(id: String, hub: HubStatus = HubStatus(HubState.CONNECTED_LAN, lastInsightAt = SampleData.NOW - 18 * 60_000L), delay: Long = 0, setup: (AskPresenter) -> Unit = {}) =
        PreviewScreen(id) {
            val r = FakeRepository(hub = hub, stageDelayMillis = delay)
            val today = todayState(r)
            val p = AskPresenter(r, PreviewScope).also { it.refresh(); setup(it) }
            val s: AskUiState = p.state.value
            LedgerTheme(LedgerMotion(reduced = true)) {
                AppFrame(tab = Tab.Today, showAsk = false, overlay = { AskSheet(s, NoAsk) }) { TodayScreen(today, NoTodayActions) }
            }
        }

    private val levels = listOf(0.2f, 0.35f, 0.6f, 0.8f, 0.5f, 0.3f, 0.55f, 0.9f, 0.7f, 0.4f, 0.25f, 0.5f, 0.75f, 0.95f, 0.6f, 0.35f, 0.2f, 0.45f, 0.7f, 0.5f, 0.3f, 0.15f, 0.1f, 0.08f)

    private fun hub(state: HubState) = HubStatus(state, lastInsightAt = SampleData.NOW - 18 * 60_000L, pendingChanges = 42, queueLength = 1,
        resumeAt = SampleData.days.at(SampleData.TODAY.plusDays(1), 16, 30), receipt = ForgetReceipt(12, 3_250_000, SampleData.NOW - 2 * 86_400_000L))

    private fun ask(): List<PreviewScreen> = listOf(
        askEntry("ask-idle"),
        askEntry("ask-listening") { it.startListening(); it.onSpeech("Can I buy the smart glasses", "right now", levels) },
        askEntry("ask-listening-on-phone", hub(HubState.DEGRADED_VOICE)) { it.startListening(); it.onSpeech("How's food", "this month", levels) },
        askEntry("ask-thinking", delay = 600_000) { it.send("Can I buy the smart glasses right now?"); it.tick(4) },
        askEntry("ask-answer") { it.send("Can I buy the smart glasses right now?") },
        askEntry("ask-answer-spoken") { it.send("Can I buy the smart glasses right now?"); it.toggleSpoken(1) },
        askEntry("ask-answer-no-web", hub(HubState.DEGRADED_WEB)) { it.send("Can I buy the smart glasses right now?") },
        askEntry("ask-quick-add") { it.send("250 chai from Slice") },
        askEntry("ask-away-queued", hub(HubState.AWAY_LAN_ONLY)) { it.send("Can I buy the smart glasses right now?") },
    ) + HubState.entries.map { st ->
        askEntry("ask-hub-${st.wire.replace('_', '-')}", hub(st), delay = if (st in setOf(HubState.AGENT_STARTING, HubState.BUSY, HubState.SYNCING, HubState.CONNECTING)) 600_000 else 0) { p ->
            if (st in setOf(HubState.AGENT_STARTING, HubState.BUSY, HubState.SYNCING, HubState.CONNECTING)) { p.send("How much did food cost this week?"); p.tick(2) }
        }
    }

    private fun settings(): List<PreviewScreen> = listOf(
        PreviewScreen("settings-content") { val s = SettingsPresenter(repo(), PreviewScope).also { it.refresh() }.state.value; Phone(null) { SettingsScreen(s, NoSettings) } },
        PreviewScreen("settings-turn-off-mac") { val s = SettingsPresenter(repo(), PreviewScope).also { it.refresh(); it.open("turnoff") }.state.value; Phone(null) { SettingsScreen(s, NoSettings) } },
        PreviewScreen("settings-receipt") { val s = SettingsPresenter(repo(), PreviewScope).also { it.refresh(); it.confirmTurnOff() }.state.value; Phone(null) { SettingsScreen(s, NoSettings) } },
    )

    private fun onboardingEntry(id: String, step: OnboardingStep, setup: (OnboardingPresenter) -> Unit = {}) = PreviewScreen(id) {
        val s = OnboardingPresenter(step).also(setup).state.value
        Phone(null, timelineBadge = false) { OnboardingScreen(s, NoOnboarding) }
    }

    private fun onboarding(): List<PreviewScreen> = listOf(
        onboardingEntry("onboarding-1-welcome", OnboardingStep.Welcome),
        onboardingEntry("onboarding-2-income", OnboardingStep.Income),
        onboardingEntry("onboarding-3-accessibility", OnboardingStep.Accessibility),
        onboardingEntry("onboarding-3-accessibility-on", OnboardingStep.Accessibility) { it.onPermissionResult(Permission.ACCESSIBILITY, true) },
        onboardingEntry("onboarding-4-notifications-denied", OnboardingStep.Notifications) { it.onPermissionResult(Permission.NOTIFICATIONS, false) },
        onboardingEntry("onboarding-5-battery", OnboardingStep.Battery),
        onboardingEntry("onboarding-6-gmail", OnboardingStep.Gmail),
        onboardingEntry("onboarding-6-pair", OnboardingStep.Pair),
        onboardingEntry("onboarding-6-paired", OnboardingStep.Pair) { it.onPaired("Kartik's MacBook Air") },
        onboardingEntry("onboarding-7-done", OnboardingStep.Done) { it.onPermissionResult(Permission.ACCESSIBILITY, true); it.onPermissionResult(Permission.BATTERY, true) },
    )
}
