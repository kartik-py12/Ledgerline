package app.ledgerline.android.watch

import app.ledgerline.android.logic.LedgerWriter
import app.ledgerline.android.logic.ReplicaMapper
import app.ledgerline.core.Direction
import app.ledgerline.core.Evidence
import app.ledgerline.core.Source
import app.ledgerline.core.TxnStatus
import app.ledgerline.core.store.LedgerBook
import app.ledgerline.hub.AskEvent
import app.ledgerline.hub.AskFrom
import app.ledgerline.hub.AskMode
import app.ledgerline.hub.HubStatus
import app.ledgerline.hub.HubUiState
import app.ledgerline.hub.InsightCard
import kotlinx.coroutines.flow.Flow

/** The capture switch as the watch sees it; from the capture module's state store. */
data class CaptureView(val paused: Boolean, val pausedUntil: Long?, val off: Boolean = false) {
    val wire: String get() = when { off -> "off"; paused -> "paused"; else -> "on" }
}

/** Builds every watch payload from the ledger and the hub state. Pure; the Android sender just ships the bytes. */
object WatchPayloads {
    fun all(book: LedgerBook, capture: CaptureView, hub: HubStatus, insights: List<InsightCard>, now: Long): Map<String, ByteArray> {
        val today = book.today(now)
        val categories = book.store.categories().associate { it.id to it.name }
        val goals = book.store.goals()
        val daily = today.saveBreakdown.associate { it.goalId to it.dailyPaise }
        return linkedMapOf(
            WatchPaths.TODAY to WatchCodec.encode(
                WatchToday.serializer(),
                WatchToday(
                    safeToSpendPaise = today.safeToSpendTodayPaise, spentPaise = today.spentTodayPaise, leftPaise = today.leftTodayPaise,
                    savePaise = today.saveTodayPaise, savedPaise = today.savedTodayPaise, streakDays = today.streakDays,
                    captureState = capture.wire, pausedUntil = capture.pausedUntil, win = today.wins.firstOrNull()?.message, asOf = now,
                ),
            ),
            WatchPaths.RECENT to WatchCodec.encode(
                WatchRecent.serializer(),
                WatchRecent(
                    txns = book.ledger.transactions().sortedByDescending { it.occurredAt }.take(10).map { t ->
                        WatchTxn(
                            id = t.id, amountPaise = t.amountPaise, direction = if (t.direction == Direction.CREDIT) "credit" else "debit",
                            merchant = ReplicaMapper.merchantName(t.counterparty), category = t.categoryId?.let { categories[it] }, at = t.occurredAt,
                            status = t.status.name.lowercase(), needsReview = t.needsReview,
                        )
                    },
                    asOf = now,
                ),
            ),
            WatchPaths.GOALS to WatchCodec.encode(
                WatchGoals.serializer(),
                WatchGoals(
                    goals = goals.map { WatchGoal(it.id, it.name, it.targetPaise, it.savedPaise, daily[it.id], it.targetDate?.toString()) },
                    wishes = book.wishlistPlan(now).map { p ->
                        WatchWish(p.wish.id, p.wish.name, p.wish.pricePaise, p.answer.lane.name, p.answer.dailySetAsidePaise, p.answer.readyBy?.toString())
                    },
                    asOf = now,
                ),
            ),
            WatchPaths.INSIGHTS to WatchCodec.encode(
                WatchInsights.serializer(),
                WatchInsights(cards = insights.take(5).map { WatchInsight(it.id, it.title, it.body, it.speech) }, asOf = now),
            ),
            WatchPaths.HUB to hub(hub, now),
        )
    }

    fun hub(hub: HubStatus, now: Long): ByteArray = WatchCodec.encode(
        WatchHub.serializer(),
        WatchHub(state = hub.state.wire, text = hub.watch, until = hub.until, canAsk = hub.state.canAsk, asOf = now),
    )
}

/** What the watch can ask the phone to do. Implemented by the app; faked in tests. */
interface WatchActions {
    fun pauseCapture(minutes: Int)
    fun resumeCapture()
    fun ask(text: String, mode: AskMode, from: AskFrom, lang: String?): Flow<AskEvent>
    fun hubStatus(): HubStatus
}

/**
 * Handles one message from the watch and produces the replies to send back to the asking node
 * (request path + "/result"). Pure: the WearableListenerService passes bytes in and ships bytes out.
 */
class WatchMessageHandler(
    private val writer: LedgerWriter,
    private val actions: WatchActions,
    private val now: () -> Long,
) {
    suspend fun handle(path: String, data: ByteArray, reply: suspend (path: String, bytes: ByteArray) -> Unit) {
        when (path) {
            WatchPaths.QUICK_ADD -> {
                val q = WatchCodec.decode(QuickAdd.serializer(), data) ?: return
                reply(path + WatchPaths.RESULT_SUFFIX, WatchCodec.encode(QuickAddReply.serializer(), quickAdd(q)))
            }
            WatchPaths.PAUSE -> actions.pauseCapture((WatchCodec.decode(PauseRequest.serializer(), data)?.minutes ?: 30).coerceIn(5, 24 * 60))
            WatchPaths.RESUME -> actions.resumeCapture()
            WatchPaths.AFFORD -> {
                val a = WatchCodec.decode(AffordRequest.serializer(), data) ?: return
                if (a.pricePaise <= 0) return
                val ans = writer.read { it.canIAfford(a.itemName ?: "this", a.pricePaise, now()) }
                reply(
                    path + WatchPaths.RESULT_SUFFIX,
                    WatchCodec.encode(
                        AffordReply.serializer(),
                        AffordReply(
                            requestId = a.requestId, lane = ans.lane.name, reason = ans.reason, dailySetAsidePaise = ans.dailySetAsidePaise,
                            readyBy = ans.readyBy?.toString(), safeToSpendAfterPaise = ans.safeToSpendAfterPaise,
                        ),
                    ),
                )
            }
            WatchPaths.ASK -> {
                val q = WatchCodec.decode(AskRequest.serializer(), data) ?: return
                val out = path + WatchPaths.RESULT_SUFFIX
                val mode = if (q.mode == "text") AskMode.TEXT else AskMode.VOICE
                actions.ask(q.text, mode, AskFrom.WATCH, q.lang).collect { ev ->
                    val r = when (ev) {
                        is AskEvent.Queued -> AskReply(requestId = q.requestId, status = "queued")
                        is AskEvent.Progress -> AskReply(requestId = q.requestId, status = "progress", stage = ev.stage)
                        is AskEvent.Answered -> AskReply(
                            requestId = q.requestId, status = "answer", speech = ev.answer.speech,
                            title = ev.answer.display.title, lines = ev.answer.display.lines.take(4),
                        )
                        is AskEvent.Failed -> AskReply(requestId = q.requestId, status = "failed", code = ev.code, text = failureText(ev.code))
                    }
                    reply(out, WatchCodec.encode(AskReply.serializer(), r))
                }
            }
        }
    }

    private suspend fun quickAdd(q: QuickAdd): QuickAddReply {
        if (q.amountPaise <= 0 || q.amountPaise > 100_000_000_000L) return QuickAddReply(requestId = q.requestId, ok = false, error = "amount")
        val at = q.at ?: now()
        val e = Evidence(
            id = "ev_watch_" + q.requestId.filter { it.isLetterOrDigit() || it == '-' }.take(40),
            source = Source.MANUAL,
            sourceRef = "watch:" + q.requestId.take(64),
            direction = if (q.direction == "credit") Direction.CREDIT else Direction.DEBIT,
            amountPaise = q.amountPaise,
            accountHint = null,
            counterpartyRaw = q.note?.take(60),
            vpa = null,
            utr = null,
            occurredAt = at,
            seenAt = now(),
            status = TxnStatus.CONFIRMED,
            app = "watch",
            parserVersion = "manual/watch@1",
        )
        return try {
            val txnId = writer.write { b ->
                val r = b.ingest(e)
                val id = b.ledger.transactions().firstOrNull { e.id in it.evidenceIds }?.id
                if (id != null && q.categoryId != null && r !is app.ledgerline.core.IngestResult.Duplicate) b.edit(id, mapOf(app.ledgerline.core.TxnFields.CATEGORY to q.categoryId), now())
                id
            }
            QuickAddReply(requestId = q.requestId, ok = true, txnId = txnId)
        } catch (ex: Exception) {
            QuickAddReply(requestId = q.requestId, ok = false, error = "write")
        }
    }

    private fun failureText(code: String): String {
        val st = when (code) {
            "not_set_up" -> HubUiState.NOT_SET_UP
            "away_lan_only", "policy_lan_only" -> HubUiState.AWAY_LAN_ONLY
            "mac_unreachable", "disconnected" -> HubUiState.MAC_UNREACHABLE
            "usage_limited" -> HubUiState.USAGE_LIMITED
            "budget_paused" -> HubUiState.BUDGET_PAUSED
            "auth_needed" -> HubUiState.AUTH_NEEDED
            "off" -> HubUiState.OFF
            "version_mismatch" -> HubUiState.VERSION_MISMATCH
            "revoked" -> HubUiState.REVOKED
            else -> null
        }
        return st?.let { HubStatus.fill(it.watch ?: it.phone, null) } ?: "Couldn't answer"
    }
}
