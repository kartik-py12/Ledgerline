package app.ledgerline.core

import app.ledgerline.core.category.Categories
import kotlinx.serialization.Serializable

/** Field names a user can edit on a transaction; they appear in [Transaction.userEditedFields]. */
object TxnFields {
    const val CATEGORY = "categoryId"
    const val COUNTERPARTY = "counterparty"
    const val NOTE = "note"
    const val GOAL = "goalId"
    const val SPLIT = "splitId"
    const val ACCOUNT = "accountId"
    /**
     * The owner's answer to "did this go through?" on a pending payment: "CONFIRMED" or "FAILED"
     * (null hands the status back to the evidence). A later reversal still wins.
     */
    const val STATUS = "status"
    /** Set when the user confirmed a transaction that was flagged for review. */
    const val REVIEWED = "needsReview"

    val editable: Set<String> = setOf(CATEGORY, COUNTERPARTY, NOTE, GOAL, SPLIT, ACCOUNT, STATUS)

    /** Values the owner may give [STATUS]. */
    val statusValues: Set<String> = setOf(TxnStatus.CONFIRMED.name, TxnStatus.FAILED.name)
}

/**
 * A user edit, pinned to the anchor evidence of the transaction it was made on, so it survives
 * re-matching and rebuilds. Edits apply in [seq] order; a null value clears the field.
 */
@Serializable
data class TxnEdit(
    val anchorEvidenceId: String,
    val seq: Long,
    val changes: Map<String, String?> = emptyMap(),
    /** Evidence the user saw when confirming; later low-score evidence raises review again. */
    val reviewedEvidenceIds: Set<String> = emptySet(),
    val at: Long = 0,
)

/** Assigns categories to transactions the user has not categorised. */
fun interface Categorizer {
    fun categorize(direction: Direction, counterparty: String?, vpa: String?): String?

    companion object {
        val None: Categorizer = Categorizer { _, _, _ -> null }
    }
}

/**
 * A transaction id, given once and kept: [evidenceId] founded transaction [txnId] (the [seq]-th id
 * this ledger handed out). A transaction keeps the id of the earliest-seen founder among its evidence, so
 * a later merge, a dedup swap or a rebuild never renames it; a split hands the founder's id to the
 * part that still holds the founder and gives the other part an id of its own.
 */
@Serializable
data class TxnIdentity(val evidenceId: String, val txnId: String, val seq: Long)

/** Rows changed since the last [Ledger.drainChanges]: what a store must write. */
data class LedgerChanges(
    val upserted: List<Transaction>,
    val removedIds: List<String>,
    /** Ids handed out (or moved to a replacement copy of their evidence) since the last drain: persist them. */
    val identities: List<TxnIdentity> = emptyList(),
    /** Evidence ids whose identity row moved to another evidence id: delete them. */
    val removedIdentities: List<String> = emptyList(),
) {
    val isEmpty: Boolean get() = upserted.isEmpty() && removedIds.isEmpty() && identities.isEmpty() && removedIdentities.isEmpty()
}

/**
 * The ledger: evidence in, transactions out. Implements the spec's [Matcher].
 *
 * Every change re-clusters only the affected component with [MatchEngine], which depends only on the
 * set of evidence, so the clusters never depend on arrival order and [rebuild] always agrees with
 * incremental ingest. Transaction ids are stable ([TxnIdentity]): a new transaction is named
 * `txn_<anchor evidence id>` (anchor = earliest seen) and keeps that name for good; pass the
 * persisted identities to [rebuild] to get the same ids back.
 */
class Ledger(
    accounts: List<Account> = emptyList(),
    val config: MatchConfig = MatchConfig(),
    private var categorizer: Categorizer = Categorizer.None,
) : Matcher {
    private var accountList = accounts.toList()
    private var resolver = AccountResolver(accounts)
    private var engine = MatchEngine(config, resolver)

    private var suggestions: Map<String, String> = emptyMap()
    private val evidenceById = HashMap<String, Evidence>()
    private val evidenceByKey = HashMap<String, Evidence>()
    private val buckets = HashMap<String, MutableList<Evidence>>()
    private val clusters = HashMap<String, Cluster>() // txnId -> cluster
    private val txnOfEvidence = HashMap<String, String>()
    private val txns = HashMap<String, Transaction>()
    private val editsByEvidence = HashMap<String, MutableList<TxnEdit>>()
    private val allEdits = ArrayList<TxnEdit>()
    private val separated = HashSet<String>()
    private val identities = HashMap<String, TxnIdentity>() // founder evidence id -> identity
    private val founderOfTxn = HashMap<String, String>() // txn id -> founder evidence id
    private var identitySeq = 0L
    private val newIdentities = LinkedHashMap<String, TxnIdentity>()
    private val removedIdentityKeys = LinkedHashSet<String>()
    /** Own-account transfers: each leg's txn id -> the other leg's. */
    private var transferPeers: Map<String, String> = emptyMap()

    /** Transaction ids touched since the last [drainChanges]. */
    private val dirty = LinkedHashSet<String>()
    /** The table as the consumer last saw it through [drainChanges]. */
    private val drained = HashMap<String, Transaction>()

    // ---- reads -------------------------------------------------------------------------------

    /** All transactions, newest first. */
    fun transactions(): List<Transaction> =
        txns.values.sortedWith(compareByDescending<Transaction> { it.occurredAt }.thenBy { it.id })

    fun transaction(id: String): Transaction? = txns[id]

    fun transactionForEvidence(evidenceId: String): Transaction? = txnOfEvidence[evidenceId]?.let { txns[it] }

    /**
     * The transaction an outside reference (a notification, a contribution, a bought wish) means:
     * [txnId] itself, or, if that id was merged into another transaction, the one that now holds
     * the evidence that founded it.
     */
    fun resolve(txnId: String): Transaction? =
        txns[txnId] ?: founderOfTxn[txnId]?.let { transactionForEvidence(it) }

    /**
     * For a move between two of the owner's own accounts (a debit on one, the same amount credited to
     * another soon after), the other leg's transaction id. Both legs are categorised as own
     * transfers, so neither counts as spending or income.
     */
    fun transferPeer(txnId: String): String? = transferPeers[txnId]

    /** Every id handed out so far (persist through [drainChanges]). */
    fun identities(): List<TxnIdentity> = identities.values.sortedBy { it.seq }

    fun evidence(): List<Evidence> = evidenceById.values.sortedWith(MatchEngine.CANONICAL)

    fun evidenceOf(txnId: String): List<Evidence> = clusters[txnId]?.members?.toList() ?: emptyList()

    /** The copy of the evidence with this (source, sourceRef) that the ledger keeps (earliest seen). */
    fun canonicalEvidence(source: Source, sourceRef: String): Evidence? = evidenceByKey[source.name + "\u0000" + sourceRef]

    fun edits(): List<TxnEdit> = allEdits.toList()

    fun separatedEvidence(): Set<String> = separated.toSet()

    /** Returns and clears the transactions changed since the previous call. */
    fun drainChanges(): LedgerChanges {
        val upserts = ArrayList<Transaction>()
        val removals = ArrayList<String>()
        for (id in dirty) {
            val now = txns[id]
            val before = drained[id]
            if (now == null) {
                if (before != null) { removals.add(id); drained.remove(id) }
            } else if (now != before) {
                upserts.add(now); drained[id] = now
            }
        }
        dirty.clear()
        val ids = newIdentities.values.toList()
        val gone = removedIdentityKeys.toList()
        newIdentities.clear(); removedIdentityKeys.clear()
        return LedgerChanges(upserts, removals, ids, gone)
    }

    // ---- writes ------------------------------------------------------------------------------

    override fun ingest(e: Evidence): IngestResult {
        require(e.amountPaise >= 0) { "amountPaise must not be negative" }
        val existing = evidenceByKey[key(e)] ?: evidenceById[e.id]
        if (existing != null) {
            // Keep the canonical copy (earliest seen) so the result never depends on arrival order.
            if (existing.id != e.id && key(existing) == key(e) && DEDUP.compare(e, existing) < 0) {
                removeEvidence(existing)
                addEvidence(e)
                moveIdentity(existing.id, e.id)
                recluster(bucketKey(existing), existing)
                recluster(bucketKey(e), e)
                refreshTransfers()
                return IngestResult.Duplicate(e.id)
            }
            return IngestResult.Duplicate(existing.id)
        }
        addEvidence(e)
        val before = HashMap(clusters)
        val after = recluster(bucketKey(e), e)
        val r = describe(e, before, after)
        refreshTransfers()
        return r
    }

    fun ingestAll(evidence: Iterable<Evidence>): List<IngestResult> = evidence.map { ingest(it) }

    /** Applies a user edit to the transaction. Fields not in [TxnFields.editable] are rejected. */
    fun edit(txnId: String, changes: Map<String, String?>, at: Long = 0): Transaction {
        require(changes.keys.all { it in TxnFields.editable }) { "not editable: ${changes.keys - TxnFields.editable}" }
        changes[TxnFields.STATUS]?.let { require(it in TxnFields.statusValues) { "status must be one of ${TxnFields.statusValues}" } }
        val cluster = clusters[txnId] ?: throw NoSuchElementException("no transaction $txnId")
        addEdit(TxnEdit(anchor(cluster).id, nextSeq(), changes, emptySet(), at))
        rematerialize(txnId)
        refreshTransfers()
        return txns.getValue(txnId)
    }

    /** The user confirms a transaction in review: the current evidence set is accepted as one payment. */
    fun confirm(txnId: String, at: Long = 0): Transaction {
        val cluster = clusters[txnId] ?: throw NoSuchElementException("no transaction $txnId")
        addEdit(TxnEdit(anchor(cluster).id, nextSeq(), emptyMap(), cluster.ids, at))
        return rematerialize(txnId)
    }

    /** The user says this evidence is a payment of its own. Returns its transaction. */
    fun separate(evidenceId: String): Transaction {
        val e = evidenceById[evidenceId] ?: throw NoSuchElementException("no evidence $evidenceId")
        separated.add(evidenceId)
        recluster(bucketKey(e), e)
        refreshTransfers()
        return transactionForEvidence(evidenceId)!!
    }

    fun unseparate(evidenceId: String) {
        val e = evidenceById[evidenceId] ?: return
        if (separated.remove(evidenceId)) { recluster(bucketKey(e), e); refreshTransfers() }
    }

    /**
     * Takes evidence back out of the ledger (only for evidence the owner typed in; [LedgerBook.removeManual]
     * enforces that). Its transaction goes if nothing else holds it up; if other evidence shares it, the
     * transaction stays with that evidence and keeps its id. Returns false for unknown evidence.
     */
    fun retract(evidenceId: String): Boolean {
        val e = evidenceById[evidenceId] ?: return false
        val rest = txnOfEvidence[evidenceId]?.let { clusters[it] }?.members?.filter { it.id != evidenceId }.orEmpty()
        removeEvidence(e)
        separated.remove(evidenceId)
        // The id stays with what is left of the payment: hand the founder's identity to the next anchor.
        if (evidenceId in identities && rest.isNotEmpty() && rest.none { it.id in identities }) moveIdentity(evidenceId, rest.minWith(ANCHOR).id)
        recluster(bucketKey(e), rest.firstOrNull() ?: e)
        refreshTransfers()
        return true
    }

    /**
     * Categories the assistant chose for payments nothing else sorts ([suggested]: txn id to category id).
     * The owner's edit and every rule come first; a payment they cover ignores its suggestion.
     */
    fun suggest(suggested: Map<String, String>) {
        suggestions = suggested
        for (id in clusters.keys.toList()) rematerialize(id)
    }

    /** Replaces the categorizer (e.g. after rules learned something) and re-derives categories. */
    fun recategorize(newCategorizer: Categorizer = categorizer) {
        categorizer = newCategorizer
        for (id in clusters.keys.toList()) rematerialize(id)
    }

    /** Replaces the account list and re-matches everything (account hints feed the matcher). */
    fun updateAccounts(accounts: List<Account>) {
        accountList = accounts.toList()
        resolver = AccountResolver(accounts)
        engine = MatchEngine(config, resolver)
        for (k in buckets.keys.toList()) reclusterBucket(k)
        refreshTransfers()
    }

    /** Re-pairs own-account transfers over the whole table and re-derives the legs whose pairing changed. */
    private fun refreshTransfers() {
        val next = Transfers.pair(txns.values, accountList, config.transferWindowMs, config.namedTransferWindowMs)
        if (next == transferPeers) return
        val changed = (next.keys + transferPeers.keys).filter { next[it] != transferPeers[it] }
        transferPeers = next
        for (id in changed) if (id in clusters) rematerialize(id)
    }

    // ---- internals ---------------------------------------------------------------------------

    private fun addEvidence(e: Evidence) {
        evidenceById[e.id] = e
        evidenceByKey[key(e)] = e
        buckets.getOrPut(bucketKey(e)) { ArrayList() }.add(e)
    }

    private fun removeEvidence(e: Evidence) {
        evidenceById.remove(e.id)
        evidenceByKey.remove(key(e))
        buckets[bucketKey(e)]?.remove(e)
        txnOfEvidence.remove(e.id)?.let { tid ->
            clusters[tid]?.let { c -> c.members.removeAll { it.id == e.id } }
        }
    }

    /** The copy of an evidence that replaced another takes over its identity, so the id stays. */
    private fun moveIdentity(fromEvidenceId: String, toEvidenceId: String) {
        val id = identities.remove(fromEvidenceId) ?: return
        val moved = id.copy(evidenceId = toEvidenceId)
        identities[toEvidenceId] = moved
        founderOfTxn[moved.txnId] = toEvidenceId
        newIdentities.remove(fromEvidenceId)
        newIdentities[toEvidenceId] = moved
        removedIdentityKeys.add(fromEvidenceId)
        removedIdentityKeys.remove(toEvidenceId)
    }

    private fun restoreIdentity(id: TxnIdentity) {
        identities[id.evidenceId] = id
        founderOfTxn[id.txnId] = id.evidenceId
        if (id.seq > identitySeq) identitySeq = id.seq
    }

    private fun addEdit(edit: TxnEdit) {
        allEdits.add(edit)
        editsByEvidence.getOrPut(edit.anchorEvidenceId) { ArrayList() }.add(edit)
    }

    private fun nextSeq(): Long = (allEdits.maxOfOrNull { it.seq } ?: 0L) + 1

    /** Re-clusters the component of [around] in [bucketKey]; returns the clusters now covering it. */
    private fun recluster(bucketKey: String, around: Evidence): List<Cluster> {
        val bucket = buckets[bucketKey].orEmpty()
        val components = engine.components(bucket)
        val comp = components.firstOrNull { c -> c.any { it.id == around.id } }
        // Clusters that held any evidence that was in this neighbourhood before (including removed ones).
        val touchedIds = HashSet<String>()
        comp?.forEach { touchedIds.add(it.id) }
        touchedIds.add(around.id)
        val oldTxnIds = touchedIds.mapNotNull { txnOfEvidence[it] }.toSet() +
            clusters.filterValues { c -> c.members.any { it.id in touchedIds } || c.members.isEmpty() }.keys
        for (tid in oldTxnIds) dropCluster(tid)
        if (comp == null) return emptyList()
        val fresh = engine.cluster(comp, separated)
        for (c in fresh) installCluster(c)
        return fresh
    }

    private fun reclusterBucket(bucketKey: String) {
        val bucket = buckets[bucketKey].orEmpty()
        val ids = bucket.mapTo(HashSet()) { it.id }
        clusters.filterValues { c -> c.members.any { it.id in ids } }.keys.toList().forEach { dropCluster(it) }
        for (comp in engine.components(bucket)) for (c in engine.cluster(comp, separated)) installCluster(c)
    }

    private fun dropCluster(txnId: String) {
        val c = clusters.remove(txnId) ?: return
        for (m in c.members) if (txnOfEvidence[m.id] == txnId) txnOfEvidence.remove(m.id)
        txns.remove(txnId)
        dirty.add(txnId)
    }

    private fun installCluster(c: Cluster) {
        val id = txnId(c)
        clusters[id] = c
        for (m in c.members) txnOfEvidence[m.id] = id
        txns[id] = materialize(id, c)
        dirty.add(id)
    }

    private fun rematerialize(txnId: String): Transaction {
        val c = clusters.getValue(txnId)
        val t = materialize(txnId, c)
        if (txns[txnId] != t) { txns[txnId] = t; dirty.add(txnId) }
        return t
    }

    private fun describe(e: Evidence, before: Map<String, Cluster>, after: List<Cluster>): IngestResult {
        val mine = after.first { c -> c.members.any { it.id == e.id } }
        val myId = txnId(mine)
        val newClusterOf = HashMap<String, String>()
        for (c in after) { val id = txnId(c); for (m in c.members) newClusterOf[m.id] = id }
        val afterIds = after.flatMapTo(HashSet()) { c -> c.members.map { it.id } }
        for ((oldId, old) in before.entries.sortedBy { it.key }) {
            val members = old.members.filter { it.id in afterIds }
            if (members.isEmpty()) continue
            val targets = members.map { newClusterOf.getValue(it.id) }.toSet()
            if (targets.size > 1) {
                val moved = members.filter { newClusterOf[it.id] == myId }.map { it.id }
                return IngestResult.Split(myId, oldId, moved)
            }
        }
        if (mine.members.size == 1) return IngestResult.Created(myId)
        if (Names.normaliseUtr(e.utr) != null) return IngestResult.Attached(myId, locked = true)
        val score = mine.scores[e.id]
        if (score != null && score < config.autoAttach) return IngestResult.AttachedNeedsReview(myId, score)
        return IngestResult.Attached(myId, locked = mine.utr != null)
    }

    private fun materialize(id: String, c: Cluster): Transaction {
        val members = c.members
        val first = members.first()
        val status = when {
            members.any { it.status == TxnStatus.REVERSED } -> TxnStatus.REVERSED
            members.any { it.status == TxnStatus.CONFIRMED } -> TxnStatus.CONFIRMED
            members.any { it.status == TxnStatus.FAILED } -> TxnStatus.FAILED
            else -> TxnStatus.PENDING
        }
        val observers = members.map { engine.observer(it) }.toSet()
        val utrObservers = members.filter { Names.normaliseUtr(it.utr) != null }.map { engine.observer(it) }.toSet()
        val confidence = when {
            utrObservers.size >= 2 -> 1.0
            observers.size >= 2 -> 0.9
            else -> 0.7
        }
        val edits = members.flatMap { editsByEvidence[it.id].orEmpty() }.sortedBy { it.seq }
        val reviewed = edits.flatMapTo(HashSet()) { it.reviewedEvidenceIds }
        val unsureMatch = !c.separated && members.any { m ->
            val s = c.scores[m.id]
            s != null && s < config.autoAttach && m.id !in reviewed
        }
        val needsReview = unsureMatch || (members.all { it.doubtful } && members.none { it.id in reviewed })
        val counterparty = pick(members, COUNTERPARTY_ORDER) { it.counterpartyRaw?.trim()?.takeIf(String::isNotEmpty) }
        val vpa = pick(members, VPA_ORDER) { Names.normaliseVpa(it.vpa) }
        val accountId = pick(members, ACCOUNT_ORDER) { resolver.resolve(it.accountHint) }
        val timeSource = TIME_ORDER.first { s -> members.any { it.source == s } }
        val occurredAt = members.filter { it.source == timeSource }.minOf { it.occurredAt }

        var t = Transaction(
            id = id, direction = first.direction, amountPaise = first.amountPaise, accountId = accountId,
            counterparty = counterparty, vpa = vpa, categoryId = null, occurredAt = occurredAt,
            utr = c.utr, status = status, confidence = confidence,
            evidenceIds = members.sortedWith(MatchEngine.CANONICAL).map { it.id },
            needsReview = needsReview,
        )
        val edited = LinkedHashSet<String>()
        for (ed in edits) {
            for ((field, value) in ed.changes) {
                edited.add(field)
                t = when (field) {
                    TxnFields.CATEGORY -> t.copy(categoryId = value)
                    TxnFields.COUNTERPARTY -> t.copy(counterparty = value)
                    TxnFields.NOTE -> t.copy(note = value)
                    TxnFields.GOAL -> t.copy(goalId = value)
                    TxnFields.SPLIT -> t.copy(splitId = value)
                    TxnFields.ACCOUNT -> t.copy(accountId = value)
                    TxnFields.STATUS -> when {
                        status == TxnStatus.REVERSED -> t // a reversal that arrived later outranks the owner's answer
                        value == null -> t.copy(status = status)
                        else -> t.copy(status = TxnStatus.valueOf(value))
                    }
                    else -> t
                }
            }
            if (ed.reviewedEvidenceIds.isNotEmpty()) edited.add(TxnFields.REVIEWED)
        }
        if (TxnFields.CATEGORY !in edited) {
            val own = id in transferPeers
            t = t.copy(categoryId = if (own) Categories.TRANSFER else categorizer.categorize(t.direction, t.counterparty, t.vpa) ?: suggestions[id])
        }
        return t.copy(userEditedFields = edited)
    }

    private fun <T : Any> pick(members: List<Evidence>, order: List<Source>, f: (Evidence) -> T?): T? {
        for (s in order) {
            for (m in members.filter { it.source == s }.sortedWith(MatchEngine.CANONICAL)) f(m)?.let { return it }
        }
        return null
    }

    private fun anchor(c: Cluster): Evidence = c.members.minWith(ANCHOR)

    /**
     * The id founded by the earliest-seen founder among the members (so a merge keeps the older
     * payment's id, as the anchor rule would), or a new id founded by the anchor.
     */
    private fun txnId(c: Cluster): String {
        var best: Evidence? = null
        for (m in c.members) {
            if (m.id !in identities) continue
            if (best == null || ANCHOR.compare(m, best) < 0) best = m
        }
        if (best != null) return identities.getValue(best.id).txnId
        val a = anchor(c)
        var name = "txn_" + a.id
        var n = 2
        while (founderOfTxn[name].let { it != null && it != a.id }) name = "txn_" + a.id + "_" + n++
        val fresh = TxnIdentity(a.id, name, ++identitySeq)
        restoreIdentity(fresh)
        newIdentities[a.id] = fresh
        removedIdentityKeys.remove(a.id)
        return name
    }

    companion object {
        private val ANCHOR = compareBy<Evidence>({ it.seenAt }, { it.id })
        private val DEDUP = compareBy<Evidence>({ it.seenAt }, { it.id })
        private val COUNTERPARTY_ORDER =
            listOf(Source.MANUAL, Source.ACCESSIBILITY, Source.NOTIFICATION, Source.GMAIL, Source.ACCOUNT_AGGREGATOR)
        private val VPA_ORDER =
            listOf(Source.ACCESSIBILITY, Source.NOTIFICATION, Source.GMAIL, Source.ACCOUNT_AGGREGATOR, Source.MANUAL)
        private val ACCOUNT_ORDER =
            listOf(Source.ACCOUNT_AGGREGATOR, Source.GMAIL, Source.NOTIFICATION, Source.ACCESSIBILITY, Source.MANUAL)
        private val TIME_ORDER =
            listOf(Source.ACCESSIBILITY, Source.NOTIFICATION, Source.MANUAL, Source.GMAIL, Source.ACCOUNT_AGGREGATOR)

        private fun key(e: Evidence) = e.source.name + "\u0000" + e.sourceRef
        private fun bucketKey(e: Evidence) = "${e.direction}|${e.amountPaise}|${e.currency.uppercase()}"

        /**
         * Builds a ledger from scratch. Equal to ingesting the same evidence one by one in any order
         * (with the same edits and separations).
         */
        fun rebuild(
            evidence: Iterable<Evidence>,
            accounts: List<Account> = emptyList(),
            edits: List<TxnEdit> = emptyList(),
            separated: Set<String> = emptySet(),
            config: MatchConfig = MatchConfig(),
            categorizer: Categorizer = Categorizer.None,
            identities: Collection<TxnIdentity> = emptyList(),
            suggested: Map<String, String> = emptyMap(),
        ): Ledger {
            val l = Ledger(accounts, config, categorizer)
            l.suggestions = suggested
            for (ed in edits.sortedBy { it.seq }) l.addEdit(ed)
            l.separated.addAll(separated)
            for (id in identities) l.restoreIdentity(id)
            for (e in evidence) {
                val existing = l.evidenceByKey[key(e)] ?: l.evidenceById[e.id]
                if (existing == null) { l.addEvidence(e); continue }
                if (existing.id != e.id && key(existing) == key(e) && DEDUP.compare(e, existing) < 0) {
                    l.removeEvidence(existing); l.addEvidence(e); l.moveIdentity(existing.id, e.id)
                }
            }
            // Ids are handed out in canonical order of the anchors, so a fresh rebuild is deterministic.
            for (k in l.buckets.keys.sorted()) l.reclusterBucket(k)
            l.refreshTransfers()
            return l
        }
    }
}
