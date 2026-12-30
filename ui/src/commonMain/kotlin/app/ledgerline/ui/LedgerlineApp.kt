package app.ledgerline.ui

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import app.ledgerline.ui.components.AppFrame
import app.ledgerline.ui.components.Tab
import app.ledgerline.ui.data.InsightCard
import app.ledgerline.ui.data.LedgerRepository
import app.ledgerline.ui.data.Permission
import app.ledgerline.ui.data.UpiRequest
import app.ledgerline.ui.nav.Navigator
import app.ledgerline.ui.nav.Route
import app.ledgerline.ui.screens.accounts.AccountsActions
import app.ledgerline.ui.screens.accounts.AccountsPresenter
import app.ledgerline.ui.screens.accounts.AccountsScreen
import app.ledgerline.ui.screens.ask.AskPresenter
import app.ledgerline.ui.screens.ask.AskSheet
import app.ledgerline.ui.screens.bills.BillsActions
import app.ledgerline.ui.screens.bills.BillsPresenter
import app.ledgerline.ui.screens.bills.BillsScreen
import app.ledgerline.ui.screens.capture.CapturePresenter
import app.ledgerline.ui.screens.capture.CaptureScreen
import app.ledgerline.ui.screens.detail.TxnDetailPresenter
import app.ledgerline.ui.screens.detail.TxnDetailScreen
import app.ledgerline.ui.screens.goals.GoalsPresenter
import app.ledgerline.ui.screens.goals.GoalsScreen
import app.ledgerline.ui.screens.insights.InsightsPresenter
import app.ledgerline.ui.screens.insights.InsightsScreen
import app.ledgerline.ui.screens.onboarding.OnboardingPresenter
import app.ledgerline.ui.screens.onboarding.OnboardingScreen
import app.ledgerline.ui.screens.onboarding.OnboardingStep
import app.ledgerline.ui.screens.settings.SettingsPresenter
import app.ledgerline.ui.screens.settings.SettingsScreen
import app.ledgerline.ui.screens.shared.GroupPresenter
import app.ledgerline.ui.screens.shared.GroupScreen
import app.ledgerline.ui.screens.shared.SharedPresenter
import app.ledgerline.ui.screens.shared.SharedScreen
import app.ledgerline.ui.screens.timeline.TimelinePresenter
import app.ledgerline.ui.screens.timeline.TimelineScreen
import app.ledgerline.ui.screens.timeline.TimelineUiState
import app.ledgerline.ui.screens.today.TodayPresenter
import app.ledgerline.ui.screens.today.TodayScreen
import app.ledgerline.ui.screens.today.TodayUiState
import app.ledgerline.ui.state.Chips
import app.ledgerline.ui.theme.LedgerMotion
import app.ledgerline.ui.theme.LedgerTheme
import app.ledgerline.ui.data.DataState
import app.ledgerline.ui.screens.data.DataProblemScreen

/**
 * What only the platform can do. The Android app implements it (Intent.ACTION_VIEW on the upi:// link
 * via a chooser, the share sheet, ClipboardManager, Settings intents, StatusBarManager.requestAddTileService,
 * TextToSpeech); previews and tests use [NoPlatform].
 */
interface Platform {
    /** Hands the payment to a UPI app; true when one accepted it. Ledgerline never moves money. */
    fun openUpi(request: UpiRequest): Boolean = false
    fun share(text: String) {}
    fun copy(text: String) {}
    fun openSettings(permission: Permission) {}
    fun requestAddTile() {}
    /** Bank mode: screen reading really off ([on]) or on again; opens Accessibility settings when only the owner can. */
    fun setBankMode(on: Boolean) {}
    fun requestAddBankTile() {}
    /** The system's time picker; minutes after midnight. */
    fun pickTime(minuteOfDay: Int, onPicked: (Int) -> Unit) {}
    /** Says [text] aloud, then calls [onDone] (also when speech is off or fails). */
    fun speak(text: String, onDone: () -> Unit) { onDone() }
    fun stopSpeaking() {}
    /** Starts the speech recogniser for the Ask sheet; results go to [listener] until [stopListening] or [cancelListening]. */
    fun startListening(listener: SpeechListener) {}
    /** The owner tapped Done. True when [SpeechListener.onEnd] follows with the last words; false when there is nothing to wait for. */
    fun stopListening(): Boolean = false
    fun cancelListening() {}
    fun exit() {}
}

/** What the platform's speech recogniser reports while the Ask sheet listens. */
interface SpeechListener {
    /** Live transcript: [final] is settled text, [partial] the words still changing; [levels] 0..1 for the waveform. */
    fun onSpeech(final: String, partial: String, levels: List<Float>)
    /** The last words are in, after [Platform.stopListening]: send what was heard. A pause in speech never ends it. */
    fun onEnd()
    /** No permission or no recogniser: back to typing, with what was heard so far in the box. */
    fun onError(message: String)
}

object NoPlatform : Platform

/**
 * The whole phone app: theme, bottom bar + stack navigation, one presenter per screen, the Ask sheet.
 * [reducedMotion] comes from the system animator scale on Android.
 */
@Composable
fun LedgerlineApp(repo: LedgerRepository, platform: Platform = NoPlatform, reducedMotion: Boolean = false, navigator: Navigator = remember { Navigator() }) {
    val scope = rememberCoroutineScope()
    val stack by navigator.stack.collectAsState()
    val askOpen by navigator.overlay.collectAsState()
    val settings = remember(repo.version.collectAsState().value) { repo.settings() }
    val route = stack.last()

    val today = remember { TodayPresenter(repo, scope).also { it.start() } }
    val timeline = remember { TimelinePresenter(repo, scope).also { it.start() } }
    val insights = remember { InsightsPresenter(repo, scope).also { it.start() } }
    val goals = remember { GoalsPresenter(repo, scope).also { it.start() } }
    val shared = remember { SharedPresenter(repo, scope).also { it.start() } }
    val askRef = remember { arrayOfNulls<AskPresenter>(1) }
    val ask = remember {
        AskPresenter(repo, scope) { text -> if (repo.settings().speakAnswers) platform.speak(text) { askRef[0]?.doneSpeaking() } else askRef[0]?.doneSpeaking() }
            .also { askRef[0] = it }
    }
    // The Ask sheet's mic: the platform recogniser feeds the presenter's live transcript.
    val askActions = remember {
        object : app.ledgerline.ui.screens.ask.AskActions by ask {
            override fun close() { platform.cancelListening(); navigator.closeOverlay() }
            override fun startListening() {
                ask.startListening()
                platform.startListening(object : SpeechListener {
                    override fun onSpeech(final: String, partial: String, levels: List<Float>) = ask.onSpeech(final, partial, levels)
                    override fun onEnd() = ask.stopListening()
                    override fun onError(message: String) = ask.listeningFailed()
                })
            }
            override fun stopListening() { if (!platform.stopListening()) ask.stopListening() }
            override fun cancelListening() { platform.cancelListening(); ask.cancelListening() }
            override fun stopSpeaking() { platform.stopSpeaking(); ask.stopSpeaking() }
            override fun copy(text: String) = platform.copy(text)
        }
    }

    // Pushed screens keep one presenter each, so their toasts can rise above the frame like the tabs'.
    val accounts = remember { AccountsPresenter(repo, scope).also { it.start() } }
    val bills = remember { BillsPresenter(repo, scope).also { it.start() } }
    val settingsP = remember { SettingsPresenter(repo, scope).also { it.start() } }
    val capture = remember { CapturePresenter(repo, scope).also { it.start() } }
    val openAskListening = { ask.refresh(); navigator.openOverlay(); askActions.startListening() }

    LedgerTheme(LedgerMotion(reduced = reducedMotion || settings.reducedMotion)) {
        // The writer's Failed state: nothing else can be shown or saved until the ledger opens.
        val dataState = remember(repo.version.collectAsState().value) { repo.dataState() }
        if (dataState == DataState.CANT_OPEN || dataState == DataState.KEY_UNREADABLE) {
            AppFrame(tab = null) { DataProblemScreen(dataState, repo::retryOpenData) }
            return@LedgerTheme
        }
        val todayState by today.state.collectAsState()
        val timelineState by timeline.state.collectAsState()
        val goalsState by goals.state.collectAsState()
        val accountsState by accounts.state.collectAsState()
        val billsState by bills.state.collectAsState()
        val settingsState by settingsP.state.collectAsState()
        val captureState by capture.state.collectAsState()
        val askState by ask.state.collectAsState()
        val badge = (timelineState as? TimelineUiState.Content)?.reviewCount?.let { it > 0 } ?: false
        val tab = (route as? Route.Root)?.tab
        val toast: String? = when (route) {
            is Route.Root -> when (tab) {
                Tab.Today -> (todayState as? TodayUiState.Content)?.toast ?: (todayState as? TodayUiState.Empty)?.toast
                Tab.Timeline -> (timelineState as? TimelineUiState.Content)?.toast
                Tab.Goals -> (goalsState as? app.ledgerline.ui.screens.goals.GoalsUiState.Content)?.toast
                else -> null
            }
            Route.Accounts -> (accountsState as? app.ledgerline.ui.screens.accounts.AccountsUiState.Content)?.toast ?: (accountsState as? app.ledgerline.ui.screens.accounts.AccountsUiState.Empty)?.toast
            Route.Bills -> (billsState as? app.ledgerline.ui.screens.bills.BillsUiState.Content)?.toast
            Route.Settings -> settingsState.toast
            Route.Capture -> (captureState as? app.ledgerline.ui.screens.capture.CaptureUiState.Content)?.toast
            else -> null
        }
        val undo = tab == Tab.Timeline && (timelineState as? TimelineUiState.Content)?.toastUndo == true
        if (toast != null) LaunchedEffect(toast) {
            // design.md 2.12: 4 s, or 8 s when the toast carries an action.
            kotlinx.coroutines.delay(if (undo) 8_000 else 4_000)
            today.clearToast(); timeline.clearToast(); goals.clearToast(); accounts.clearToast(); bills.clearToast(); settingsP.clearToast(); capture.clearToast()
        }
        AppFrame(
            tab = tab,
            onTab = { navigator.switchTab(it) },
            timelineBadge = badge,
            askConnected = Chips.askDotConnected(repo.hub()),
            onAsk = { ask.refresh(); navigator.openOverlay() },
            onAskHold = openAskListening,
            toast = toast,
            toastAction = if (undo) "Undo" else null,
            onToastAction = { timeline.undo() },
            overlay = { if (askOpen) AskSheet(askState, askActions) },
        ) {
            Crossfade(route, animationSpec = tween(if (reducedMotion) 120 else 160), label = "route") { r ->
                when (r) {
                    is Route.Root -> when (r.tab) {
                        Tab.Today -> TodayScreen(todayState, object : app.ledgerline.ui.screens.today.TodayActions by today {
                            override fun openRow(txnId: String) = navigator.push(Route.Txn(txnId))
                            override fun seeAll() = navigator.switchTab(Tab.Timeline)
                            override fun openInsights() = navigator.switchTab(Tab.Insights)
                            override fun openCapture() { today.openSheet(app.ledgerline.ui.screens.today.TodaySheet.None); navigator.push(Route.Capture) }
                            override fun openAccounts() { today.openSheet(app.ledgerline.ui.screens.today.TodaySheet.None); navigator.push(Route.Accounts) }
                            override fun openSettings() { today.openSheet(app.ledgerline.ui.screens.today.TodaySheet.None); navigator.push(Route.Settings) }
                            override fun openMacSettings() { today.openSheet(app.ledgerline.ui.screens.today.TodaySheet.None); navigator.push(Route.Settings) }
                            override fun fixPermissions() = platform.openSettings(Permission.NOTIFICATIONS)
                            override fun addPayment() { ask.refresh(); navigator.openOverlay() }
                        })
                        Tab.Timeline -> TimelineScreen(timelineState, object : app.ledgerline.ui.screens.timeline.TimelineActions by timeline {
                            override fun openRow(txnId: String) = navigator.push(Route.Txn(txnId))
                            override fun checkCapture() = navigator.push(Route.Capture)
                        })
                        Tab.Insights -> InsightsScreen(insights.state.collectAsState().value, object : app.ledgerline.ui.screens.insights.InsightsActions by insights {
                            override fun openCategory(id: String?) { timeline.categoryFilter = id; navigator.switchTab(Tab.Timeline) }
                            override fun askAbout(card: InsightCard) { ask.editInput("Tell me more about: ${card.title}"); navigator.openOverlay() }
                            override fun setUpMac() = navigator.push(Route.Settings)
                        })
                        Tab.Goals -> GoalsScreen(goals.state.collectAsState().value, goals)
                        Tab.Shared -> SharedScreen(shared.state.collectAsState().value, object : app.ledgerline.ui.screens.shared.SharedActions by shared {
                            override fun openGroup(id: String) = navigator.push(Route.Group(id))
                        })
                    }
                    is Route.Txn -> {
                        val p = remember(r.id) { TxnDetailPresenter(repo, scope, r.id).also { it.start() } }
                        TxnDetailScreen(p.state.collectAsState().value, object : app.ledgerline.ui.screens.detail.TxnDetailActions by p {
                            override fun back() { navigator.back() }
                            override fun copy(text: String) = platform.copy(text)
                        })
                    }
                    is Route.Group -> {
                        val p = remember(r.id) { GroupPresenter(repo, scope, r.id, platform::openUpi, platform::share).also { it.start() } }
                        GroupScreen(p.state.collectAsState().value, object : app.ledgerline.ui.screens.shared.GroupActions by p {
                            override fun back() { navigator.back() }
                        })
                    }
                    Route.Accounts -> AccountsScreen(accountsState, object : AccountsActions by accounts { override fun back() { accounts.closeForm(); navigator.back() } })
                    Route.Bills -> BillsScreen(billsState, object : BillsActions by bills { override fun back() { bills.closeForm(); navigator.back() } })
                    Route.Capture -> CaptureScreen(captureState, object : app.ledgerline.ui.screens.capture.CaptureActions by capture {
                        override fun back() { navigator.back() }
                        override fun addTile() = platform.requestAddTile()
                        override fun addBankTile() = platform.requestAddBankTile()
                        override fun bankMode(on: Boolean) = platform.setBankMode(on)
                        override fun fixSource(name: String) = platform.openSettings(when {
                            name.startsWith("Screen") -> Permission.ACCESSIBILITY
                            name.startsWith("Gmail") -> Permission.GMAIL
                            else -> Permission.NOTIFICATIONS
                        })
                    })
                    Route.Settings -> SettingsScreen(settingsState, object : app.ledgerline.ui.screens.settings.SettingsActions by settingsP {
                        override fun back() { settingsP.closeForm(); navigator.back() }
                        override fun open(key: String) = when (key) {
                            "capture", "quiet" -> navigator.push(Route.Capture)
                            "permissions" -> navigator.push(Route.Onboarding)
                            "gmail" -> platform.openSettings(Permission.GMAIL)
                            "bills" -> navigator.push(Route.Bills)
                            "accounts" -> navigator.push(Route.Accounts)
                            "checktime" -> platform.pickTime(repo.settings().balanceCheckMinute, settingsP::setCheckTime)
                            else -> settingsP.open(key)
                        }
                    })
                    Route.Onboarding -> {
                        val p = remember { OnboardingPresenter(OnboardingStep.Welcome, platform::openSettings, repo, scope) }
                        val s = p.state.collectAsState().value
                        OnboardingScreen(s, object : app.ledgerline.ui.screens.onboarding.OnboardingActions by p {
                            override fun next() { if (s.step == OnboardingStep.Done) navigator.replaceAll(Route.Root(Tab.Today)) else p.next() }
                            override fun skip() { navigator.replaceAll(Route.Root(Tab.Today)) }
                            override fun copy(text: String) = platform.copy(text)
                        })
                    }
                }
            }
        }
    }
}

