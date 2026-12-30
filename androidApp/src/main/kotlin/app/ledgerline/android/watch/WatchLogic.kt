package app.ledgerline.android.watch

import app.ledgerline.android.logic.HubBridge
import app.ledgerline.android.logic.LedgerWriter
import app.ledgerline.android.logic.Payees
import app.ledgerline.core.CaptureState
import app.ledgerline.core.IngestResult
import app.ledgerline.core.category.Categories
import app.ledgerline.core.store.LedgerBook
import app.ledgerline.hub.AskEvent
import app.ledgerline.hub.AskFrom
import app.ledgerline.hub.AskMode
import app.ledgerline.sync.AffordRequest
import app.ledgerline.sync.AskCancel
import app.ledgerline.sync.AskReply
import app.ledgerline.sync.AskRequest
import app.ledgerline.sync.AskStatus
import app.ledgerline.sync.CapturePauseRequest
import app.ledgerline.sync.CaptureReply
import app.ledgerline.sync.CaptureResumeRequest
import app.ledgerline.sync.InsightsDto
import app.ledgerline.sync.MacDto
import app.ledgerline.sync.QuickAddReply
import app.ledgerline.sync.QuickAddRequest
import app.ledgerline.sync.QuickAddStatus
import app.ledgerline.sync.WatchCodec
import app.ledgerline.sync.WatchMapper
import app.ledgerline.sync.WatchPaths
import kotlinx.coroutines.flow.Flow

/*
 * Phone side of the watch contract (wear/CONTRACT.md). Every DTO, path, codec and mapping comes
 * from app.ledgerline.sync in :shared, the same code the watch app uses; nothing here defines wire
 * formats. Pure Kotlin: the Data Layer classes (DataLayer.kt) only move the bytes.
 */

/** Builds the four DataItems from the ledger, the capture switch and the hub. */
object WatchPayloads {
    /** Transactions as the watch may see them: opaque ids and scrubbed payees. */
    fun forWatch(txns: List<app.ledgerline.core.Transaction>, idOf: (String) -> String): List<app.ledgerline.core.Transaction> =
        txns.map { t -> t.copy(id = idOf(t.id), counterparty = Payees.scrub(t.counterparty)) }

    /** Transactions that started as a watch quick add (the watch marks them on its Recent list). */
    fun watchTxnIds(book: LedgerBook): Set<String> =
        book.ledger.evidence().filter(WatchMapper::isWatchEvidence).mapNotNull { book.ledger.transactionForEvidence(it.id)?.id }.toSet()

    /**
     * [idOf] gives the id the watch sees for a ledger id: the phone passes the replica's keyed hash,
     * because ledger ids derive from source references (a UTR can be brute-forced back from them).
     * Payees go through [Payees.scrub], the same scrub as the notification and the Mac (review finding 17).
     */
    fun all(book: LedgerBook, capture: CaptureState, mac: MacDto, insights: InsightsDto, now: Long, idOf: (String) -> String = { it }): Map<String, ByteArray> {
        val ledgerTxns = book.ledger.transactions()
        val txns = forWatch(ledgerTxns, idOf)
        val peers = ledgerTxns.mapNotNull { t -> book.ledger.transferPeer(t.id)?.let { idOf(t.id) to idOf(it) } }.toMap()
        val accounts = book.store.accounts()
        val categories = book.store.categories().ifEmpty { Categories.defaults }
        val today = book.today(now)
        return linkedMapOf(
            WatchPaths.TODAY to WatchCodec.encodeToday(
                WatchMapper.today(
                    today, capture, now, mac, txns.count { it.needsReview }, accounts, book.store.moneySettings().defaultAccountId,
                    // The watch drops its local copy of a quick add once the phone's /today counts it.
                    reflectedQuickAdds = WatchMapper.reflectedQuickAdds(book.ledger.evidence(), now),
                ),
            ),
            WatchPaths.RECENT to WatchCodec.encodeRecent(WatchMapper.recent(txns, now, categories, accounts, watchTxnIds(book).map(idOf).toSet(), transferPeer = peers::get)),
            WatchPaths.GOALS to WatchCodec.encodeGoals(WatchMapper.goals(book.store.goals(), book.wishlistPlan(now), today.date, now)),
            WatchPaths.INSIGHTS to WatchCodec.encodeInsights(insights),
        )
    }
}

/** What the watch can ask the phone to do. Implemented by the app ([app.ledgerline.android.logic.AppController]); faked in tests. */
interface WatchActions {
    fun pauseCapture(minutes: Int)
    fun resumeCapture()
    fun captureState(now: Long): CaptureState
    /** Asks the Mac; [id] lets a later `/ledgerline/ask/cancel` reach the same ask. */
    fun ask(text: String, mode: AskMode, from: AskFrom, lang: String?, id: String): Flow<AskEvent>
    fun cancelAsk(id: String)
    /** Keeps a question for when the Mac is back (TTL 6 h); its answer is posted as a notification. Returns false when full. */
    fun holdAsk(text: String, from: AskFrom, lang: String?): Boolean = false
    /** Republish every DataItem (the watch opened with stale data). */
    suspend fun republish()
    /** A quick add from the watch was saved; republish `/today` so the ring moves. */
    suspend fun onQuickAdd(txnId: String?) = republish()
}

/**
 * Handles one message from the watch and sends the replies to the asking node on
 * [WatchPaths.replyPathFor] (`<request>/reply`, capture requests on `/ledgerline/capture/reply`).
 * Pure: the WearableListenerService passes bytes in and ships bytes out. Malformed input gets no reply.
 */
class WatchMessageHandler(
    private val writer: LedgerWriter,
    private val actions: WatchActions,
    private val now: () -> Long,
    /** The watch's id for a ledger id (the same function [WatchPayloads.all] is given), for QuickAddReply.txnId. */
    private val idOf: (String) -> String = { it },
) {
    suspend fun handle(path: String, data: ByteArray, reply: suspend (path: String, bytes: ByteArray) -> Unit) {
        val out = WatchPaths.replyPathFor(path)
        when (path) {
            WatchPaths.QUICK_ADD -> {
                val q = WatchCodec.decodeOrNull(QuickAddRequest.serializer(), data) ?: return
                val r = quickAdd(q)
                reply(out, WatchCodec.encodeMessage(out, QuickAddReply.serializer(), r.copy(txnId = r.txnId?.let { runCatching { idOf(it) }.getOrNull() })))
                if (r.status == QuickAddStatus.SAVED) actions.onQuickAdd(r.txnId)
            }
            WatchPaths.CAPTURE_PAUSE -> {
                val p = WatchCodec.decodeOrNull(CapturePauseRequest.serializer(), data) ?: CapturePauseRequest()
                // The capture switch caps a pause at 24 h; "until resumed" uses the longest pause it allows.
                actions.pauseCapture(if (p.untilResumed) MAX_PAUSE_MINUTES else p.minutes.coerceIn(1, MAX_PAUSE_MINUTES))
                captureReply(p.requestId, out, reply)
            }
            WatchPaths.CAPTURE_RESUME -> {
                val r = WatchCodec.decodeOrNull(CaptureResumeRequest.serializer(), data) ?: CaptureResumeRequest()
                actions.resumeCapture()
                captureReply(r.requestId, out, reply)
            }
            WatchPaths.AFFORD -> {
                val a = WatchCodec.decodeOrNull(AffordRequest.serializer(), data) ?: return
                if (a.price <= 0) return
                val ans = writer.read { it.canIAfford(a.item.ifBlank { "this" }.take(60), a.price, now()) }
                reply(out, WatchCodec.encodeMessage(out, app.ledgerline.sync.AffordReply.serializer(), WatchMapper.afford(ans, a.requestId, now())))
            }
            WatchPaths.ASK -> {
                val q = WatchCodec.decodeOrNull(AskRequest.serializer(), data) ?: return
                if (q.text.isBlank()) return
                var final: AskReply? = null
                actions.ask(q.text.take(500), AskMode.VOICE, AskFrom.WATCH, q.lang, askId(q.requestId)).collect { ev ->
                    var r = HubBridge.askReply(q.requestId, ev)
                    if (ev is AskEvent.Failed && q.queueIfAway && HubBridge.holdable(ev.code) && actions.holdAsk(q.text, AskFrom.WATCH, q.lang)) {
                        r = r.copy(queuedForLater = true)
                    }
                    if (r.status == AskStatus.ANSWER || r.status == AskStatus.FAILED) final = r
                    reply(out, WatchCodec.encodeMessage(out, AskReply.serializer(), r))
                }
                if (final == null) reply(out, WatchCodec.encodeMessage(out, AskReply.serializer(), AskReply(requestId = q.requestId, status = AskStatus.FAILED, failure = app.ledgerline.sync.AskFailure.PHONE_ERROR)))
            }
            WatchPaths.ASK_CANCEL -> {
                val c = WatchCodec.decodeOrNull(AskCancel.serializer(), data) ?: return
                actions.cancelAsk(askId(c.requestId))
            }
            WatchPaths.REFRESH -> actions.republish()
        }
    }

    private suspend fun captureReply(requestId: String, out: String, reply: suspend (String, ByteArray) -> Unit) {
        val dto = WatchMapper.capture(actions.captureState(now()), now())
        reply(out, WatchCodec.encodeMessage(out, CaptureReply.serializer(), CaptureReply(requestId = requestId, captureState = dto)))
    }

    /** Validate, ingest `(MANUAL, "watch:<clientId>")`, then apply the category/account edits (wear/CONTRACT.md). */
    private suspend fun quickAdd(q: QuickAddRequest): QuickAddReply = try {
        writer.write { b ->
            val accounts = b.store.accounts().filterNot { it.archived }.map { it.id }.toSet()
            val categories = b.store.categories().ifEmpty { Categories.defaults }.map { it.id }.toSet()
            val problem = WatchMapper.validate(q, accounts, categories)
            if (problem != null) return@write QuickAddReply(clientId = q.clientId, status = QuickAddStatus.REJECTED, message = problem)
            val e = WatchMapper.quickAddEvidence(q, now())
            val r = b.ingest(e)
            val txnId = b.ledger.transactionForEvidence(e.id)?.id
                ?: (r as? IngestResult.Duplicate)?.let { d -> b.ledger.transactionForEvidence(d.existingEvidenceId)?.id }
            if (r is IngestResult.Duplicate) return@write QuickAddReply(clientId = q.clientId, status = QuickAddStatus.DUPLICATE, txnId = txnId)
            val edits = WatchMapper.quickAddEdits(q)
            if (txnId != null && edits.isNotEmpty()) b.edit(txnId, edits, now())
            QuickAddReply(clientId = q.clientId, status = QuickAddStatus.SAVED, txnId = txnId)
        }
    } catch (e: Exception) {
        QuickAddReply(clientId = q.clientId, status = QuickAddStatus.REJECTED, message = "Couldn't save on the phone")
    }

    companion object {
        const val MAX_PAUSE_MINUTES = 24 * 60

        /** Hub ask id for a watch request id, so a cancel finds it. */
        fun askId(requestId: String): String = "w" + requestId.filter { it.isLetterOrDigit() || it == '-' || it == '_' }.take(40)
    }
}
