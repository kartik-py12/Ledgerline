package app.ledgerline.android.logic

import app.ledgerline.net.GroupSyncCache
import app.ledgerline.core.split.SplitIds
import app.ledgerline.core.Transaction
import app.ledgerline.core.split.Expense
import app.ledgerline.core.split.Settlement
import app.ledgerline.core.split.SplitGroup
import app.ledgerline.core.split.SplitMember
import app.ledgerline.core.split.SplitMethod
import app.ledgerline.core.split.Splits
import app.ledgerline.core.time.Days
import app.ledgerline.net.CreateSettlementRequest
import app.ledgerline.net.ExpenseView
import app.ledgerline.net.GroupView
import app.ledgerline.net.SettlementMethod
import app.ledgerline.net.SettlementView
import app.ledgerline.net.ShareTransaction
import app.ledgerline.net.SharingClient
import app.ledgerline.net.SharingOutbox
import app.ledgerline.net.SplitChoice
import app.ledgerline.ui.data.GroupData
import kotlinx.coroutines.CancellationException
import kotlinx.datetime.LocalDate

/**
 * Server groups as the phone screens see them. The UI calls the owner "me"; the server calls them
 * by their member id in each group ([GroupView.myMemberId]). This maps both ways, and keeps the
 * server's own per-member shares (Exact) so balances come out exactly as the server computes them.
 */
object SharingMapper {
    const val ME = "me"

    fun local(view: GroupView, memberId: String): String = if (memberId == view.myMemberId) ME else memberId
    fun remote(view: GroupView, localId: String): String = if (localId == ME) view.myMemberId else localId

    fun group(view: GroupView, expenses: List<ExpenseView>, settlements: List<SettlementView>, days: Days = Days()): GroupData {
        fun at(date: String): Long = runCatching { days.at(LocalDate.parse(date.take(10)), 12) }.getOrDefault(0L)
        val members = view.members.filter { it.active }.sortedBy { it.position }
            .map { SplitMember(local(view, it.id), if (it.id == view.myMemberId) "Me" else it.displayName, isMe = it.id == view.myMemberId) }
        val group = SplitGroup(view.id, view.name, members)
        val ex = expenses.filter { it.deletedAt == null && it.shares.isNotEmpty() }.map { e ->
            val paidBy = if (e.payers.isNotEmpty()) e.payers.associate { local(view, it.memberId) to it.paidPaise }
            else mapOf(local(view, e.payerMemberId ?: view.myMemberId) to e.totalPaise)
            Expense(
                id = e.id, groupId = view.id, description = e.description, totalPaise = e.totalPaise, paidBy = paidBy,
                members = e.shares.map { local(view, it.memberId) },
                method = SplitMethod.Exact(e.shares.associate { local(view, it.memberId) to it.sharePaise }),
                at = at(e.date),
            )
        }
        val st = settlements.filter { it.deletedAt == null }.map { s ->
            Settlement(s.id, view.id, local(view, s.fromMemberId), local(view, s.toMemberId), s.amountPaise, at(s.date))
        }
        // A member who left still counts in old expenses: include everyone the expenses mention.
        val known = members.map { it.id }.toSet()
        val extra = (ex.flatMap { it.members + it.paidBy.keys } + st.flatMap { listOf(it.from, it.to) }).filter { it !in known }.distinct()
            .map { id -> SplitMember(id, view.members.firstOrNull { it.id == id }?.displayName ?: "Former member") }
        val full = group.copy(members = members + extra)
        return GroupData(full, ex, st, Splits.settleUp(full, ex, st))
    }

    /** The payee UPI id (`pa=`) of a server settle-up link, when the link is a valid `upi://pay` link. */
    fun payee(upiUrl: String?): String? {
        if (upiUrl == null || UpiLink.problem(upiUrl) != null) return null
        val query = upiUrl.substringAfter('?', "")
        return query.split('&').firstOrNull { it.startsWith("pa=") }?.substringAfter("pa=")
            ?.let { java.net.URLDecoder.decode(it, "UTF-8") }?.takeIf { '@' in it }
    }

    /** "Split this" with everyone in the group, equally, paid by the owner. */
    fun splitChoice(view: GroupView, categoryName: String?): SplitChoice = SplitChoice(
        groupId = view.id,
        payerMemberId = view.myMemberId,
        memberIds = view.members.filter { it.active }.sortedBy { it.position }.map { it.id },
        categoryName = categoryName,
    )
}

/**
 * The sharing side of the phone: a cache of the owner's groups for the screens, and the two writes
 * the UI makes (split a captured payment, record a settle-up). Writes go through [SharingOutbox], so
 * they survive being offline and are idempotent; only scrubbed fields leave the phone
 * ([ShareTransaction]). Absent (null client) when no sharing server is configured.
 */
class SharingBridge(
    private val client: SharingClient?,
    private val outbox: SharingOutbox?,
    private val newId: () -> String,
    /**
     * A per-install secret (at least 16 characters) for the shared expense's client id
     * ([SplitIds.clientExpenseId]): the same payment in the same group always gets the same id, so a
     * retry or a double tap can't share it twice, and the id says nothing about the payment.
     */
    private val installSalt: () -> String,
    private val days: Days = Days(),
    private val log: (String) -> Unit = {},
    private val onChange: () -> Unit = {},
) {
    sealed interface ShareResult {
        /** [expenseId] is the new shared expense's client id (null for a settlement). */
        data class Queued(val sent: Boolean, val expenseId: String? = null) : ShareResult
        data class Refused(val reason: String) : ShareResult
    }

    @Volatile var groups: List<GroupData> = emptyList()
        private set
    @Volatile private var views: Map<String, GroupView> = emptyMap()
    /** Per group: what was synced and the changeSeq cursors, so a refresh reads only what changed. */
    private val caches = java.util.concurrent.ConcurrentHashMap<String, GroupSyncCache>()

    val enabled: Boolean get() = client != null && outbox != null

    /** Re-reads groups, expenses and settlements. Quietly keeps the last copy when offline or signed out. */
    suspend fun refresh() {
        val c = client ?: return
        if (!c.isSignedIn) return
        try {
            val vs = c.groups().map { c.group(it.id) }
            groups = vs.map { v ->
                val cache = c.sync(v.id, caches[v.id] ?: GroupSyncCache()).also { caches[v.id] = it }
                val g = SharingMapper.group(v, cache.expenses.values.toList(), cache.settlements.values.toList(), days)
                g.copy(vpas = payeeVpas(c, v, g))
            }
            views = vs.associateBy { it.id }
            onChange()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("sharing refresh failed: ${e::class.simpleName}")
        }
    }

    /**
     * The UPI ids the owner needs to settle up from the group screen: for each member the owner owes
     * and who shared their UPI id with the group, the server's settle-up link names it (`pa=`). Only
     * links that pass [UpiLink] are used; a member without one gets no Pay button target.
     */
    private suspend fun payeeVpas(c: SharingClient, v: GroupView, g: GroupData): Map<String, String> =
        g.summary.transfers.filter { it.from == SharingMapper.ME }.mapNotNull { tr ->
            val remote = SharingMapper.remote(v, tr.to)
            if (v.members.none { it.id == remote && it.upiAvailable }) return@mapNotNull null
            val link = try { c.settleUpLink(v.id, remote, tr.amountPaise).upiUrl } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
            SharingMapper.payee(link)?.let { tr.to to it }
        }.toMap()

    /** Queues the shared expense for [txn] in [groupId] and tries to send it. */
    suspend fun share(txn: Transaction, groupId: String, categoryName: String?): ShareResult {
        val ob = outbox ?: return ShareResult.Refused("Sharing isn't set up")
        val view = views[groupId] ?: return ShareResult.Refused("That group isn't loaded yet")
        return try {
            val req = ShareTransaction.request(txn, SharingMapper.splitChoice(view, categoryName), { SplitIds.clientExpenseId(txn.id, groupId, installSalt()) }, days.zone)
            ob.createExpense(groupId, req)
            val report = ob.flush()
            refresh()
            ShareResult.Queued(sent = report.stoppedOn == null, expenseId = req.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: IllegalArgumentException) {
            ShareResult.Refused(e.message ?: "Can't split this")
        }
    }

    /** Records a settle-up (UPI or cash) between two local member ids. */
    suspend fun settle(groupId: String, from: String, to: String, amountPaise: Long, cash: Boolean = false): ShareResult {
        val ob = outbox ?: return ShareResult.Refused("Sharing isn't set up")
        val view = views[groupId] ?: return ShareResult.Refused("That group isn't loaded yet")
        val req = CreateSettlementRequest(
            id = newId(), fromMemberId = SharingMapper.remote(view, from), toMemberId = SharingMapper.remote(view, to),
            amountPaise = amountPaise, method = if (cash) SettlementMethod.CASH else SettlementMethod.UPI,
        )
        ob.createSettlement(groupId, req)
        val report = ob.flush()
        refresh()
        return ShareResult.Queued(sent = report.stoppedOn == null)
    }
}
