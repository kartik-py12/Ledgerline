package app.ledgerline.wear.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.ScalingLazyListScope
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.foundation.rotary.RotaryScrollableDefaults
import androidx.wear.compose.foundation.rotary.rotaryScrollable
import androidx.wear.compose.material3.TimeText
import androidx.wear.compose.navigation.SwipeDismissableNavHost
import androidx.wear.compose.navigation.composable
import androidx.wear.compose.navigation.rememberSwipeDismissableNavController
import app.ledgerline.sync.WishDto
import app.ledgerline.wear.face.ListHeader
import app.ledgerline.wear.face.ListTitle
import app.ledgerline.wear.face.RecentDetailFace
import app.ledgerline.wear.face.RecentLineItem
import app.ledgerline.wear.face.TodayFace
import app.ledgerline.wear.face.WatchChip
import app.ledgerline.wear.face.WatchColors
import app.ledgerline.wear.logic.CaptureStatusModel
import app.ledgerline.wear.logic.MacStatusModel
import app.ledgerline.wear.logic.RecentLine
import app.ledgerline.wear.logic.RecentModel
import app.ledgerline.wear.logic.TodayModel
import app.ledgerline.wear.logic.WatchFormat
import app.ledgerline.wear.logic.WatchStore
import app.ledgerline.wear.platform.Speaker
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

object Routes {
    const val TODAY = "today"
    const val RECENT = "recent"
    const val DETAIL = "detail"
    const val QUICK_ADD = "quickadd"
    const val QUICK_ADD_DONE = "quickadd/done"
    const val GOALS = "goals"
    const val WISHES = "wishes"
    const val AFFORD = "afford"
    const val ASK = "ask"
    const val CAPTURE = "capture"
    const val INSIGHTS = "insights"
    const val SETTINGS = "settings"

    fun fromDeepLink(s: String?): String? = when (s) {
        "quickadd" -> QUICK_ADD
        "ask" -> ASK
        "capture" -> CAPTURE
        "recent" -> RECENT
        else -> null
    }
}

/** Ticks once a second while composed (staleness, timeouts, "as of"). */
@Composable
fun rememberNow(periodMs: Long = 1_000): Long {
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(periodMs) {
        while (true) {
            delay(periodMs)
            now = System.currentTimeMillis()
        }
    }
    return now
}

@Composable
fun WearApp(store: WatchStore, speaker: Speaker, deepLink: String?, onDeepLinkHandled: () -> Unit) {
    val nav = rememberSwipeDismissableNavController()
    var detail by remember { mutableStateOf<RecentLine.Row?>(null) }
    var wish by remember { mutableStateOf<WishDto?>(null) }
    var doneLine by remember { mutableStateOf<Pair<String, String>?>(null) } // confirm line, client id
    val scope = rememberCoroutineScope()

    LaunchedEffect(Unit) {
        store.checkReachable()
        store.refreshIfStale()
        store.flush()
        while (true) {
            delay(15_000)
            store.flushIfDue()
        }
    }
    LaunchedEffect(deepLink) {
        Routes.fromDeepLink(deepLink)?.let { nav.navigate(it) }
        if (deepLink != null) onDeepLinkHandled()
    }

    SwipeDismissableNavHost(navController = nav, startDestination = Routes.TODAY, modifier = Modifier.background(WatchColors.Night)) {
        composable(Routes.TODAY) { TodayScreen(store, go = { nav.navigate(it) }) }
        composable(Routes.RECENT) { RecentScreen(store) { detail = it; nav.navigate(Routes.DETAIL) } }
        composable(Routes.DETAIL) { detail?.let { DetailScreen(it) } }
        composable(Routes.QUICK_ADD) {
            QuickAddScreen(store) { line, clientId ->
                doneLine = line to clientId
                nav.navigate(Routes.QUICK_ADD_DONE) { popUpTo(Routes.TODAY) }
            }
        }
        composable(Routes.QUICK_ADD_DONE) {
            doneLine?.let { (line, id) -> QuickAddDoneScreen(store, line, id) { nav.popBackStack(Routes.TODAY, inclusive = false) } }
        }
        composable(Routes.GOALS) { GoalsScreen(store, onWishes = { nav.navigate(Routes.WISHES) }) }
        composable(Routes.WISHES) { WishesScreen(store, onAskMore = { nav.navigate(Routes.ASK) }) { wish = it; nav.navigate(Routes.AFFORD) } }
        composable(Routes.AFFORD) { wish?.let { AffordScreen(store, it) { nav.popBackStack() } } }
        composable(Routes.ASK) {
            AskScreen(store, speaker, onTodayRoom = { nav.popBackStack(Routes.TODAY, inclusive = false) }, onGoals = { nav.navigate(Routes.GOALS) })
        }
        composable(Routes.CAPTURE) { CaptureScreen(store) }
        composable(Routes.INSIGHTS) { InsightsScreen(store, speaker) }
        composable(Routes.SETTINGS) { SettingsScreen(store, onFlush = { scope.launch { store.flush() } }) }
    }
}

/** A scaling list with the time on top (design.md §4: rotary scrolls every list). */
@Composable
fun WatchList(content: ScalingLazyListScope.() -> Unit) {
    val state = rememberScalingLazyListState()
    Box(Modifier.fillMaxSize().background(WatchColors.Night)) {
        ScalingLazyColumn(
            modifier = Modifier.fillMaxSize(),
            state = state,
            contentPadding = PaddingValues(start = 10.dp, end = 10.dp, top = 28.dp, bottom = 40.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            content = content,
        )
        TimeText()
    }
}

// ================================================================================================
// Today: the ring, then the app list below it (swipe up / turn the bezel)
// ================================================================================================

@Composable
fun TodayScreen(store: WatchStore, go: (String) -> Unit) {
    val now = rememberNow(15_000)
    val today by store.today.collectAsState()
    val queue by store.queue.collectAsState()
    val reachable by store.phoneReachable.collectAsState()
    val insights by store.insights.collectAsState()
    val ui = TodayModel.of(today, now, reachable, queue.pendingSpentPaise, queue.waiting.size)
    val mac = MacStatusModel.of(today?.macState, now)
    val scroll = rememberScrollState()
    val focus = remember { FocusRequester() }
    val screenDp = LocalConfiguration.current.screenHeightDp
    LaunchedEffect(Unit) { focus.requestFocus() }
    val fmt = WatchFormat.IST
    Column(
        Modifier.fillMaxSize().background(WatchColors.Night)
            .rotaryScrollable(RotaryScrollableDefaults.behavior(scroll), focus)
            .verticalScroll(scroll),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        TodayFace(ui, Modifier.height(screenDp.dp), onCentre = { go(Routes.RECENT) }, onCapture = { go(Routes.CAPTURE) })
        Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            queue.rejected.firstOrNull()?.let { r ->
                WatchChip("Not saved: ${fmt.amount(r.request.amount)}", secondary = r.message, onClick = { store.dismissRejected(r.clientId) })
            }
            WatchChip("Recent", secondary = "Today · ${fmt.amount((today?.spent ?: 0) + queue.pendingSpentPaise)}", secondaryMono = true, onClick = { go(Routes.RECENT) })
            WatchChip("Quick add", primary = true, onClick = { go(Routes.QUICK_ADD) })
            WatchChip("Goals", secondary = "Can I buy it?", onClick = { go(Routes.GOALS) })
            if (mac.askVisible) WatchChip("Ask", secondary = mac.label, onClick = { go(Routes.ASK) })
            if (!insights?.cards.isNullOrEmpty()) WatchChip("Insights", secondary = "${insights!!.cards.size} from your Mac", onClick = { go(Routes.INSIGHTS) })
            WatchChip("Capture", secondary = CaptureStatusModel.of(today?.captureState, now).let { listOfNotNull(it.word, it.detail).joinToString(" · ") }, onClick = { go(Routes.CAPTURE) })
            WatchChip("Settings", onClick = { go(Routes.SETTINGS) })
            Box(Modifier.height(48.dp))
        }
    }
}

// ================================================================================================
// Recent
// ================================================================================================

@Composable
fun RecentScreen(store: WatchStore, onRow: (RecentLine.Row) -> Unit) {
    val now = rememberNow(60_000)
    val recent by store.recent.collectAsState()
    val today by store.today.collectAsState()
    val queue by store.queue.collectAsState()
    val names = remember { app.ledgerline.core.category.Categories.defaults.associate { it.id to it.name } }
    val lines = RecentModel.lines(recent, queue.items, now, WatchFormat.IST, names, today?.let { it.spent + queue.pendingSpentPaise })
    WatchList {
        items(lines.size) { i -> RecentLineItem(lines[i], onRow = onRow) }
        recent?.let { r -> item { ListHeader(WatchFormat.IST.asOf(r.asOf, now)) } }
    }
}

@Composable
fun DetailScreen(row: RecentLine.Row) {
    WatchList {
        item { RecentDetailFace(row) }
        if (row.needsReview || row.detail.contains("Needs a category")) {
            item { WatchChip("Open on phone to fix", secondary = "Category and review live on the phone") }
        }
    }
}

// Focus helper for screens that take rotary input without a list.
fun Modifier.rotaryFocus(focus: FocusRequester): Modifier = this.focusRequester(focus).focusable()

@Composable
fun TitleItem(text: String) = ListTitle(text)
