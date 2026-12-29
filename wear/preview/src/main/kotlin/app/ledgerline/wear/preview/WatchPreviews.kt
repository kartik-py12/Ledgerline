package app.ledgerline.wear.preview

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.ledgerline.core.CaptureMode
import app.ledgerline.core.Direction
import app.ledgerline.core.Evidence
import app.ledgerline.core.Source
import app.ledgerline.core.CaptureState
import app.ledgerline.core.category.Categories
import app.ledgerline.core.sample.SampleData
import app.ledgerline.core.time.plusDays
import app.ledgerline.sync.AffordReply
import app.ledgerline.sync.AskFailure
import app.ledgerline.sync.AskReply
import app.ledgerline.sync.AskStatus
import app.ledgerline.sync.HubState
import app.ledgerline.sync.InsightDto
import app.ledgerline.sync.MacDto
import app.ledgerline.sync.RecentDto
import app.ledgerline.sync.TodayDto
import app.ledgerline.sync.WatchMapper
import app.ledgerline.wear.face.AffordFace
import app.ledgerline.wear.face.AskFace
import app.ledgerline.wear.face.CaptureHeader
import app.ledgerline.wear.face.Dot
import app.ledgerline.wear.face.GoalItem
import app.ledgerline.wear.face.InsightItem
import app.ledgerline.wear.face.ListHeader
import app.ledgerline.wear.face.ListTitle
import app.ledgerline.wear.face.LocalWatchFonts
import app.ledgerline.wear.face.QuickAddDoneFace
import app.ledgerline.wear.face.QuickAddFace
import app.ledgerline.wear.face.RecentDetailFace
import app.ledgerline.wear.face.RecentLineItem
import app.ledgerline.wear.face.Ring
import app.ledgerline.wear.face.SettingRow
import app.ledgerline.wear.face.SmallChip
import app.ledgerline.wear.face.T
import app.ledgerline.wear.face.TodayFace
import app.ledgerline.wear.face.VSpace
import app.ledgerline.wear.face.WatchChip
import app.ledgerline.wear.face.WatchColors
import app.ledgerline.wear.face.WatchFonts
import app.ledgerline.wear.face.WatchType
import app.ledgerline.wear.face.WishItem
import app.ledgerline.wear.logic.AffordState
import app.ledgerline.wear.logic.AskMachine
import app.ledgerline.wear.logic.AskState
import app.ledgerline.wear.logic.CaptureStatusModel
import app.ledgerline.wear.logic.ComplicationModel
import app.ledgerline.wear.logic.GoalsModel
import app.ledgerline.wear.logic.MacStatusModel
import app.ledgerline.wear.logic.QuickAddModel
import app.ledgerline.wear.logic.QuickAddQueue
import app.ledgerline.wear.logic.RecentLine
import app.ledgerline.wear.logic.RecentModel
import app.ledgerline.wear.logic.TileModel
import app.ledgerline.wear.logic.TodayModel
import app.ledgerline.wear.logic.WatchFormat

/** One preview: a file id and its content, drawn on a round 450x450 face. */
class WatchPreview(val id: String, val title: String, val content: @Composable () -> Unit)

/**
 * Sample watch state built the way the phone builds it: SampleData -> LedgerBook -> WatchMapper ->
 * DTOs, then the watch's own logic models. All data is synthetic.
 */
object PreviewData {
    private val month = SampleData.month()
    private val book = month.book()
    val now: Long = month.now
    val fmt = WatchFormat.IST

    val today: TodayDto = WatchMapper.today(
        book.today(now), month.captureState, now, MacDto(HubState.CONNECTED_LAN, lastInsightAt = now - 40 * 60_000),
        accounts = book.store.accounts(), defaultAccountId = SampleData.SLICE,
    )
    val recent: RecentDto = WatchMapper.recent(book.ledger.transactions(), now, book.moneyInputs().categories, book.store.accounts())
    val goals = WatchMapper.goals(book.store.goals(), book.wishlistPlan(now), month.today, now)
    val afford: AffordReply = book.wishlistPlan(now).firstOrNull { it.answer.lane == app.ledgerline.core.goals.Lane.PLAN }
        ?.let { WatchMapper.afford(it.answer, "r1", now) }
        ?: WatchMapper.afford(book.canIAfford("Smart glasses", 44_300_00, now), "r1", now)
    val categoryNames = Categories.defaults.associate { it.id to it.name }

    fun todayUi(dto: TodayDto = today, reachable: Boolean = true, pending: Long = 0, pendingCount: Int = 0, at: Long = now) =
        TodayModel.of(dto, at, reachable, pending, pendingCount, fmt)

    /**
     * Over budget exactly as the phone's "today-over" render: a ₹350 Swiggy payment a minute after
     * NOW (ui PreviewCatalog), through the same book and WatchMapper, so watch and phone show one figure.
     */
    val overToday: TodayDto = run {
        val b = month.book()
        val at = now + 60_000L
        b.ingest(Evidence("preview-Swiggy-$at", Source.ACCESSIBILITY, "a11y:slice:preview:$at", Direction.DEBIT, 350_00, "INR", null, "SWIGGY", "swiggy.sample@ybl", null, at, at, app = "slice", parserVersion = "preview"))
        WatchMapper.today(b.today(at), month.captureState, at, today.macState, accounts = b.store.accounts(), defaultAccountId = SampleData.SLICE)
    }

    /** When the Mac's AI resumes: the phone's Ask sheet fixture (ui PreviewCatalog.hub: tomorrow 4:30 PM). */
    val hubResumeAt: Long = SampleData.days.at(SampleData.TODAY.plusDays(1), 16, 30)

    /** Yesterday as the ledger has it (the phone's timeline reads the same book). */
    val yesterday = book.today(SampleData.days.at(SampleData.TODAY.plusDays(-1), 23, 59))

    /** The Mac's daily digest card, worded from [yesterday]'s figures rather than typed in. */
    val yesterdayDigest: InsightDto = run {
        val spent = yesterday.spentTodayPaise
        val body = if (spent == 0L) "No spend yesterday. ${fmt.whole(yesterday.safeToSpendTodayPaise)} of room stayed in your plan."
        else {
            val under = yesterday.safeToSpendTodayPaise - spent
            "${fmt.amount(spent)} spent, " + if (under >= 0) "${fmt.amount(under)} under your plan." else "${fmt.amount(-under)} over your plan."
        }
        InsightDto("i1", "digest", "Yesterday", body, null, now - 3_600_000, now - 3_600_000)
    }
    val pausedCapture = WatchMapper.capture(CaptureState(CaptureMode.PausedUntil(now + 60 * 60_000)), now)

    val queue: QuickAddQueue = QuickAddQueue().enqueue(
        QuickAddModel.request("w-preview", 30, QuickAddModel.DEFAULT_PICKS[0], today.accounts.firstOrNull(), now), now - 60_000,
    ).release(now).attempted("w-preview", now - 30_000, delivered = false)
}

@Composable
fun RoundFace(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize().clip(CircleShape).background(WatchColors.Night)) { content() }
}

/** A list screen as the watch shows it when scrolled to the top. */
@Composable
fun PreviewList(title: String? = null, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxSize().padding(start = 22.dp, end = 22.dp, top = 30.dp), verticalArrangement = Arrangement.spacedBy(4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        title?.let { Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { T(it, WatchType.title().copy(textAlign = TextAlign.Center)) } }
        content()
    }
}

object WatchPreviewCatalog {
    private val d = PreviewData
    private val fmt = d.fmt

    val all: List<WatchPreview> = listOf(
        WatchPreview("watch-01-today-preview", "Today ring") { TodayFace(d.todayUi()) },
        WatchPreview("watch-02-today-over-preview", "Today, over budget") { TodayFace(d.todayUi(d.overToday)) },
        WatchPreview("watch-03-today-stale-preview", "Today, phone away (stale)") {
            TodayFace(d.todayUi(d.today.copy(captureState = d.pausedCapture), reachable = false, at = d.now + 95 * 60_000))
        },
        WatchPreview("watch-04-today-loading-preview", "Today, first run") { TodayFace(d.todayUi(TodayDto())) },
        WatchPreview("watch-05-menu-preview", "App list (swipe up)") {
            PreviewList {
                val mac = MacStatusModel.of(d.today.macState, d.now)
                WatchChip("Recent", secondary = "Today · ${fmt.amount(d.today.spent)}", secondaryMono = true)
                WatchChip("Quick add", primary = true)
                WatchChip("Goals", secondary = "Can I buy it?")
                WatchChip("Ask", secondary = mac.label)
                WatchChip("Capture", secondary = CaptureStatusModel.of(d.today.captureState, d.now).word)
            }
        },
        WatchPreview("watch-06-recent-preview", "Recent") {
            PreviewList { RecentModel.lines(d.recent, emptyList(), d.now, fmt, d.categoryNames, d.today.spent).take(5).forEach { RecentLineItem(it) } }
        },
        WatchPreview("watch-07-recent-detail-preview", "Payment detail") {
            val row = RecentModel.lines(d.recent, emptyList(), d.now, fmt, d.categoryNames, d.today.spent).filterIsInstance<RecentLine.Row>().first()
            PreviewList { RecentDetailFace(row) }
        },
        WatchPreview("watch-08-quickadd-preview", "Quick add (bezel)") {
            val picks = QuickAddModel.picks(d.recent)
            QuickAddFace(fmt.hero(30_00), picks, picks.first(), QuickAddModel.accountLabel(d.today.accounts.firstOrNull()), "Turn the bezel, ₹1 a click", onSay = {})
        },
        WatchPreview("watch-09-quickadd-offline-preview", "Quick add saved offline") {
            QuickAddDoneFace(
                QuickAddModel.confirmLine(30, QuickAddModel.DEFAULT_PICKS[0], d.today.accounts.firstOrNull()),
                "Saved on watch · will sync when your phone is near", onUndo = {},
            )
        },
        WatchPreview("watch-10-recent-waiting-preview", "Recent with a queued quick add") {
            PreviewList { RecentModel.lines(d.recent, d.queue.items, d.now, fmt, d.categoryNames, d.today.spent + d.queue.pendingSpentPaise).take(4).forEach { RecentLineItem(it) } }
        },
        WatchPreview("watch-11-goals-preview", "Goals") {
            PreviewList("Goals") {
                GoalsModel.goals(d.goals, fmt).take(3).forEach { GoalItem(it) }
                WatchChip("Can I buy it?", primary = true)
            }
        },
        WatchPreview("watch-12-wishes-preview", "Can I buy it? (wishlist)") {
            PreviewList("Can I buy it?") { GoalsModel.wishes(d.goals, fmt).take(4).forEach { WishItem(it) } }
        },
        WatchPreview("watch-13-afford-preview", "Can I buy it? answer") {
            PreviewList { AffordFace(AffordState.Answer(d.afford), fmt = fmt) }
        },
        WatchPreview("watch-14-ask-preview", "Ask (push to talk)") {
            PreviewList { AskFace(AskMachine.initial(d.today.macState, d.now), MacStatusModel.of(d.today.macState, d.now)) }
        },
        WatchPreview("watch-15-ask-thinking-preview", "Ask, thinking on the Mac") {
            PreviewList {
                AskFace(AskState.Waiting("q1", "Can I get the smart glasses this month?", "Checking prices", d.now, d.now), MacStatusModel.of(d.today.macState, d.now), phase = 1)
            }
        },
        WatchPreview("watch-16-ask-answer-preview", "Ask, answer (spoken too)") {
            val reply = AskReply(
                requestId = "q1", status = AskStatus.ANSWER, title = "Food this week",
                speech = "You've spent about ₹1,400 on food this week, ₹300 under your usual.",
                lines = listOf("This week ₹1,412", "Usual ₹1,720"),
            )
            PreviewList { AskFace(AskState.Answered("q1", "How much on food this week?", reply, reply.speech), MacStatusModel.of(d.today.macState, d.now)) }
        },
        WatchPreview("watch-17-ask-asleep-preview", "Ask, Mac asleep") {
            PreviewList {
                AskFace(AskMachine.failure("What's my biggest spend this month?", AskFailure.MAC_ASLEEP, null, false, d.now), MacStatusModel.of(MacDto(HubState.MAC_UNREACHABLE), d.now), onAskLater = {}, onTodayRoom = {}, onGoals = {})
            }
        },
        WatchPreview("watch-18-ask-limit-preview", "Ask, usage limit") {
            val mac = MacDto(HubState.USAGE_LIMITED, until = d.hubResumeAt)
            PreviewList { AskFace(AskMachine.preflight(mac, d.now)!!, MacStatusModel.of(mac, d.now), onTodayRoom = {}, onGoals = {}) }
        },
        WatchPreview("watch-19-capture-preview", "Capture paused") {
            PreviewList {
                CaptureHeader(CaptureStatusModel.of(d.pausedCapture, d.now), sending = false)
                WatchChip("Resume now", primary = true)
                WatchChip("Pause 1 more hour")
            }
        },
        WatchPreview("watch-20-insights-preview", "Insights from the Mac") {
            PreviewList("Insights") {
                listOf(
                    d.yesterdayDigest,
                    InsightDto("i2", "wish", "Earbuds price", "Down 6% this week at the shop you saved.", null, d.now - 86_400_000, d.now - 86_400_000, stale = true),
                ).forEach { InsightItem(it.title, it.body, fmt.asOf(it.asOf, d.now), it.stale) }
            }
        },
        WatchPreview("watch-21-settings-preview", "Settings") {
            PreviewList("Settings") {
                SettingRow("Phone", "Connected")
                SettingRow("Speak answers", "On")
                SettingRow("Data", fmt.asOf(d.today.asOf, d.now), mono = true)
                SettingRow("Waiting to sync", "0 quick adds", mono = true)
            }
        },
        WatchPreview("watch-22-tile-preview", "Tile: Ledgerline today") { TilePreview() },
        WatchPreview("watch-23-complication-preview", "Complications on a watch face: RANGED_VALUE (left) and SHORT_TEXT (right)") { ComplicationPreview() },
    )

    /** A Compose mirror of the ProtoLayout tile (the real tile is drawn by the system from LedgerTileService). */
    @Composable
    private fun TilePreview() {
        val t = TileModel.of(d.today, d.now, true)
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            Ring(t.leftFraction, t.overFraction, 8.dp, Modifier.fillMaxSize().padding(6.dp))
            Column(Modifier.fillMaxSize().padding(34.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                T("LEDGERLINE", WatchType.caps())
                VSpace(10.dp)
                T(t.centre, WatchType.hero(if (t.over) WatchColors.Tangerine else WatchColors.Paper).copy(fontSize = 36.sp))
                T(t.caption, WatchType.label())
                VSpace(12.dp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SmallChip("+ Add", selected = true)
                    if (t.askVisible) SmallChip("Ask")
                }
                VSpace(8.dp)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Dot(if (t.paused) WatchColors.Tangerine else WatchColors.Credit)
                    Spacer(Modifier.width(5.dp))
                    T(t.captureLine, WatchType.label(if (t.paused) WatchColors.Tangerine else WatchColors.Paper2))
                }
            }
        }
    }

    /** A plain analog-free face with the two complication types in slots (system-drawn on the watch). */
    @Composable
    private fun ComplicationPreview() {
        val c = ComplicationModel.of(d.today, d.now)
        Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                T("19:30", WatchType.hero(WatchColors.Paper).copy(fontSize = 52.sp, lineHeight = 54.sp, fontFamily = LocalWatchFonts.current.mono))
                T("SUN 20 DEC", WatchType.caps())
                VSpace(14.dp)
                Row(horizontalArrangement = Arrangement.spacedBy(18.dp), verticalAlignment = Alignment.CenterVertically) {
                    // RANGED_VALUE (the slot types are captioned in docs/screenshots/watch/README.md, not drawn)
                    Box(Modifier.size(58.dp), contentAlignment = Alignment.Center) {
                        Canvas(Modifier.fillMaxSize()) {
                            drawArc(WatchColors.Night2, 135f, 270f, false, style = Stroke(5.dp.toPx()))
                            drawArc(WatchColors.Lime, 135f, 270f * (c.value / c.max), false, style = Stroke(5.dp.toPx()))
                        }
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            T(c.text, WatchType.numS(WatchColors.Paper).copy(fontSize = 11.sp))
                            T(c.title, WatchType.label().copy(fontSize = 9.sp))
                        }
                    }
                    // SHORT_TEXT
                    Box(Modifier.size(58.dp).background(WatchColors.Night2, CircleShape), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            T(c.text, WatchType.numS(WatchColors.Paper).copy(fontSize = 12.sp))
                            T(c.title, WatchType.label().copy(fontSize = 9.sp))
                        }
                    }
                }
            }
        }
    }
}

/** Desktop fonts from the same TTFs the watch bundles in res/font. */
fun desktopFonts(fontDir: java.io.File): WatchFonts {
    fun f(name: String, w: androidx.compose.ui.text.font.FontWeight) =
        androidx.compose.ui.text.platform.Font(java.io.File(fontDir, "$name.ttf"), w)
    val fw = androidx.compose.ui.text.font.FontWeight
    return WatchFonts(
        display = androidx.compose.ui.text.font.FontFamily(f("bricolage_600", fw.SemiBold), f("bricolage_700", fw.Bold)),
        body = androidx.compose.ui.text.font.FontFamily(f("instrument_sans_400", fw.Normal), f("instrument_sans_500", fw.Medium), f("instrument_sans_600", fw.SemiBold)),
        mono = androidx.compose.ui.text.font.FontFamily(f("jetbrains_mono_500", fw.Medium), f("jetbrains_mono_600", fw.SemiBold), f("jetbrains_mono_700", fw.Bold)),
    )
}

@Composable
fun PreviewFrame(fonts: WatchFonts, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalWatchFonts provides fonts) {
        Box(Modifier.fillMaxSize()) {
            RoundFace(content)
        }
    }
}
