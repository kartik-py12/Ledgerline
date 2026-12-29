package app.ledgerline.core

import kotlin.math.abs

/** Tunables for the matcher. Defaults are the spec's values. */
data class MatchConfig(
    /** Fuzzy score at or above which evidence attaches without review. */
    val autoAttach: Double = 0.8,
    /** Fuzzy score at or above which evidence attaches with review; below it a new transaction is made. */
    val reviewFloor: Double = 0.5,
    val realtimeWindowMs: Long = 10 * MINUTE,
    val gmailWindowMs: Long = 60 * MINUTE,
    val manualWindowMs: Long = 60 * MINUTE,
    val statementWindowMs: Long = 3 * DAY,
    /** A REVERSED sighting may land days after the payment it reverses. */
    val reversalWindowMs: Long = 5 * DAY,
    /**
     * When UTRs prove there are more payments than the realtime sightings were folded into,
     * a group of sightings is split at its largest time gap, but only at a gap longer than this.
     */
    val momentSplitGapMs: Long = 60 * SECOND,
    /**
     * How far apart two sightings by the same screen or notification observer may be and still be
     * read as one payment seen again (a re-read screen, a re-posted notification) rather than two.
     */
    val resightWindowMs: Long = 30 * MINUTE,
    /** Score for a same-observer re-sighting with identical content: in the review band, so it counts once and asks. */
    val resightReviewScore: Double = 0.65,
    /** Score for a same-observer sighting that only moves the status on (pending, then success or failure). */
    val resightProgressScore: Double = 0.9,
    /** A debit on one own account and the same amount credited to another within this are one transfer. */
    val transferWindowMs: Long = HOUR,
    /** ...or within this when one leg names the other account ("SBI Card", "Slice"): card payments post late. */
    val namedTransferWindowMs: Long = 3 * DAY,
) {
    fun windowFor(source: Source): Long = when (source) {
        Source.ACCESSIBILITY, Source.NOTIFICATION -> realtimeWindowMs
        Source.GMAIL -> gmailWindowMs
        Source.MANUAL -> manualWindowMs
        Source.ACCOUNT_AGGREGATOR -> statementWindowMs
    }

    val maxWindowMs: Long
        get() = maxOf(realtimeWindowMs, gmailWindowMs, manualWindowMs, statementWindowMs, reversalWindowMs, resightWindowMs)

    companion object {
        const val SECOND: Long = 1000
        const val MINUTE: Long = 60 * SECOND
        const val HOUR: Long = 60 * MINUTE
        const val DAY: Long = 24 * HOUR
    }
}

/** A group of evidence the engine believes is one payment. [scores] holds fuzzy attach scores. */
internal class Cluster(
    val members: MutableList<Evidence>,
    val scores: MutableMap<String, Double> = HashMap(),
    val separated: Boolean = false,
) {
    val utr: String? get() = members.firstNotNullOfOrNull { Names.normaliseUtr(it.utr) }
    val minTime: Long get() = members.minOf { it.occurredAt }
    val maxTime: Long get() = members.maxOf { it.occurredAt }
    val ids: Set<String> get() = members.mapTo(HashSet()) { it.id }
}

internal sealed interface PairCheck {
    data object Conflict : PairCheck
    data object OutOfWindow : PairCheck
    data class Score(val value: Double) : PairCheck
}

/**
 * The deterministic clustering engine. Given a set of evidence it always returns the same clusters,
 * whatever order the evidence arrived in; [Ledger] relies on that for rebuild = incremental ingest.
 *
 * Within a bucket (same direction, amount and currency):
 * 1. Evidence sharing a UTR forms a locked seed. Different UTRs never share a transaction.
 * 2. Evidence without a UTR is folded, in canonical time order, into "moments" by fuzzy score.
 * 3. If UTR seeds outnumber moments, moments are split at their largest gap (> momentSplitGap):
 *    two later UTRs prove two payments.
 * 4. Moments are matched to seeds one-to-one preserving time order (dynamic programming over score),
 *    then leftover moments may still join a compatible seed.
 */
internal class MatchEngine(val config: MatchConfig, val accounts: AccountResolver) {

    fun pair(a: Evidence, b: Evidence): PairCheck {
        if (hardConflict(a, b)) return PairCheck.Conflict
        val window = windowFor(a, b)
        val dt = abs(a.occurredAt - b.occurredAt)
        if (dt > window) return PairCheck.OutOfWindow
        val ratio = dt.toDouble() / window
        val time = 1.0 - ratio * ratio
        val (cp, disagree) = counterpartyScore(a, b)
        val acct = accountScore(a, b)
        val score = 0.5 + 0.2 * time + 0.2 * cp + 0.1 * acct - if (disagree) 0.3 else 0.0
        return PairCheck.Score(score.coerceIn(0.0, 1.0))
    }

    /** The time window for a pair: the wider of the two sources' windows (reversals reach further). */
    fun windowFor(a: Evidence, b: Evidence): Long {
        val reversal = a.status == TxnStatus.REVERSED || b.status == TxnStatus.REVERSED
        return maxOf(
            config.windowFor(a.source), config.windowFor(b.source),
            if (reversal) config.reversalWindowMs else 0L,
        )
    }

    /** Whether two sightings are near enough to be compared at all (and so share a component). */
    fun inWindow(a: Evidence, b: Evidence): Boolean {
        val dt = abs(a.occurredAt - b.occurredAt)
        if (dt <= windowFor(a, b)) return true
        return canResight(a) && observer(a) == observer(b) && dt <= config.resightWindowMs
    }

    private fun hardConflict(a: Evidence, b: Evidence): Boolean {
        if (observer(a) == observer(b)) return true
        return contentConflict(a, b)
    }

    /** Facts that prove two sightings are different payments, whoever saw them. */
    private fun contentConflict(a: Evidence, b: Evidence): Boolean {
        if (a.source == Source.MANUAL && b.source == Source.MANUAL) return true
        if (!statusCompatible(a.status, b.status)) return true
        val ua = Names.normaliseUtr(a.utr)
        val ub = Names.normaliseUtr(b.utr)
        if (ua != null && ub != null && ua != ub) return true
        val aa = accounts.resolve(a.accountHint)
        val ab = accounts.resolve(b.accountHint)
        return aa != null && ab != null && aa != ab
    }

    fun observer(e: Evidence): String = e.source.name + "|" + (e.app?.lowercase() ?: "")

    /**
     * Screens and notifications can show one payment more than once (a re-read result screen, a
     * re-posted or updated notification). Emails and statement lines are one per payment, and every
     * manual entry is the owner saying "another payment".
     */
    fun canResight(e: Evidence): Boolean = e.source == Source.ACCESSIBILITY || e.source == Source.NOTIFICATION

    /**
     * Score for reading [b] as [a] seen again by the same observer, or null when the two must be
     * different payments: a different UTR, account, payee or amount, an incompatible status, or
     * too far apart. A status that only moves on (pending, then success) is the same payment with
     * confidence; identical content is real ambiguity, so it lands in the review band.
     */
    fun resightScore(a: Evidence, b: Evidence): Double? {
        if (!canResight(a) || observer(a) != observer(b)) return null
        if (contentConflict(a, b)) return null
        if (a.amountPaise != b.amountPaise || a.direction != b.direction) return null
        if (abs(a.occurredAt - b.occurredAt) > config.resightWindowMs) return null
        val va = Names.normaliseVpa(a.vpa)
        val vb = Names.normaliseVpa(b.vpa)
        if (va != null && vb != null && va != vb) return null
        val na = Names.normalise(a.counterpartyRaw)
        val nb = Names.normalise(b.counterpartyRaw)
        if (na.isNotEmpty() && nb.isNotEmpty() && Names.similarity(na, nb) < 0.8) return null
        // A VPA on one side and a name on the other must not disagree either.
        if (va != null && vb == null && nb.isNotEmpty() && Names.similarity(Names.vpaName(va), nb) < 0.2 && na.isEmpty()) return null
        if (vb != null && va == null && na.isNotEmpty() && Names.similarity(na, Names.vpaName(vb)) < 0.2 && nb.isEmpty()) return null
        val progress = (a.status == TxnStatus.PENDING) != (b.status == TxnStatus.PENDING)
        return if (progress) config.resightProgressScore else config.resightReviewScore
    }

    private fun statusCompatible(a: TxnStatus, b: TxnStatus): Boolean {
        if (a == TxnStatus.PENDING || b == TxnStatus.PENDING) return true
        if (a == b) return true
        val pair = setOf(a, b)
        return pair == setOf(TxnStatus.CONFIRMED, TxnStatus.REVERSED)
    }

    /** Returns (similarity 0..1 with 0.5 meaning unknown, explicit disagreement). */
    private fun counterpartyScore(a: Evidence, b: Evidence): Pair<Double, Boolean> {
        val va = Names.normaliseVpa(a.vpa)
        val vb = Names.normaliseVpa(b.vpa)
        if (va != null && vb != null) return if (va == vb) 1.0 to false else 0.0 to true
        val na = Names.normalise(a.counterpartyRaw).ifEmpty { Names.vpaName(va) }
        val nb = Names.normalise(b.counterpartyRaw).ifEmpty { Names.vpaName(vb) }
        if (na.isEmpty() || nb.isEmpty()) return 0.5 to false
        var sim = Names.similarity(na, nb)
        // A VPA local part on one side can still vouch for a name on the other.
        if (va != null) sim = maxOf(sim, Names.similarity(Names.vpaName(va), nb))
        if (vb != null) sim = maxOf(sim, Names.similarity(na, Names.vpaName(vb)))
        return sim to (sim < 0.2)
    }

    private fun accountScore(a: Evidence, b: Evidence): Double {
        val aa = accounts.resolve(a.accountHint)
        val ab = accounts.resolve(b.accountHint)
        return if (aa != null && ab != null) 1.0 else 0.5 // mismatch is a hard conflict
    }

    /** Score of [e] against [c]: null when any member conflicts or none is in window. */
    fun clusterScore(e: Evidence, c: Cluster): Double? {
        var best: Double? = null
        for (m in c.members) {
            when (val p = pair(e, m)) {
                PairCheck.Conflict -> return null
                PairCheck.OutOfWindow -> {}
                is PairCheck.Score -> if (best == null || p.value > best) best = p.value
            }
        }
        return best
    }

    /** Score linking two clusters: null on any conflict or when no pair is in window. */
    fun linkScore(a: Cluster, b: Cluster): Double? {
        var best: Double? = null
        for (x in a.members) for (y in b.members) {
            when (val p = pair(x, y)) {
                PairCheck.Conflict -> return null
                PairCheck.OutOfWindow -> {}
                is PairCheck.Score -> if (best == null || p.value > best) best = p.value
            }
        }
        return best
    }

    /** Splits a bucket into independent components: evidence linked by window reach or a shared UTR. */
    fun components(bucket: List<Evidence>): List<List<Evidence>> {
        if (bucket.isEmpty()) return emptyList()
        val sorted = bucket.sortedWith(CANONICAL)
        val parent = IntArray(sorted.size) { it }
        fun find(x: Int): Int {
            var r = x
            while (parent[r] != r) r = parent[r]
            var y = x
            while (parent[y] != r) { val n = parent[y]; parent[y] = r; y = n }
            return r
        }
        fun union(a: Int, b: Int) {
            val ra = find(a); val rb = find(b)
            if (ra != rb) { if (ra < rb) parent[rb] = ra else parent[ra] = rb }
        }
        val maxW = config.maxWindowMs
        for (i in sorted.indices) {
            var j = i + 1
            while (j < sorted.size && sorted[j].occurredAt - sorted[i].occurredAt <= maxW) {
                if (inWindow(sorted[i], sorted[j])) union(i, j)
                j++
            }
        }
        val byUtr = HashMap<String, Int>()
        for (i in sorted.indices) {
            val u = Names.normaliseUtr(sorted[i].utr) ?: continue
            val prev = byUtr[u]
            if (prev == null) byUtr[u] = i else union(prev, i)
        }
        val groups = LinkedHashMap<Int, MutableList<Evidence>>()
        for (i in sorted.indices) groups.getOrPut(find(i)) { ArrayList() }.add(sorted[i])
        return groups.values.toList()
    }

    /** Clusters one component. Output order is canonical (by first member). */
    fun cluster(component: List<Evidence>, separated: Set<String>): List<Cluster> {
        val sorted = component.sortedWith(CANONICAL)
        val out = ArrayList<Cluster>()
        val rest = ArrayList<Evidence>()
        for (e in sorted) {
            if (e.id in separated) out.add(Cluster(mutableListOf(e), separated = true)) else rest.add(e)
        }
        val seeds = rest.filter { Names.normaliseUtr(it.utr) != null }
            .groupBy { Names.normaliseUtr(it.utr)!! }
            .values.map { Cluster(it.sortedWith(CANONICAL).toMutableList()) }
            .sortedWith(compareBy<Cluster>({ it.minTime }, { it.members.first().id }))
        val loose = rest.filter { Names.normaliseUtr(it.utr) == null }
        val moments = formMoments(loose)
        val joined = if (seeds.isEmpty()) moments else matchToSeeds(seeds, splitMoments(moments, seeds.size))
        out.addAll(foldResightings(joined))
        return out.sortedWith(compareBy<Cluster>({ it.members.minWith(CANONICAL).occurredAt }, { it.members.minWith(CANONICAL).id }))
    }

    /**
     * A cluster seen by one screen or notification observer only, that repeats a sighting by that
     * same observer in another cluster, is the same payment seen again: fold it in. A cluster that
     * two observers both saw twice stays apart (two payments). Processing is in canonical order, so
     * the result depends only on the set of clusters.
     */
    private fun foldResightings(input: List<Cluster>): List<Cluster> {
        val list = input.sortedWith(compareBy<Cluster>({ it.minTime }, { it.members.minWith(CANONICAL).id })).toMutableList()
        var changed = true
        while (changed) {
            changed = false
            for (c in list) {
                if (c.separated) continue
                val obs = c.members.mapTo(HashSet()) { observer(it) }
                if (obs.size != 1 || !canResight(c.members.first())) continue
                var best: Cluster? = null
                var bestScore = -1.0
                var bestGap = Long.MAX_VALUE
                for (p in list) {
                    if (p === c || p.separated) continue
                    val s = foldScore(c, p) ?: continue
                    val gap = abs(p.minTime - c.minTime)
                    if (s > bestScore || (s == bestScore && gap < bestGap)) { best = p; bestScore = s; bestGap = gap }
                }
                if (best != null) {
                    // Both sightings of the pair carry the score: the question is "one payment or two?".
                    val obsKey = obs.single()
                    for (y in best.members) if (observer(y) == obsKey) best.scores[y.id] = minOf(best.scores[y.id] ?: 1.0, bestScore)
                    for (e in c.members) { best.members.add(e); best.scores[e.id] = minOf(c.scores[e.id] ?: 1.0, bestScore) }
                    best.members.sortWith(CANONICAL)
                    list.remove(c)
                    changed = true
                    break
                }
            }
        }
        return list
    }

    /** Score for folding single-observer [c] into [p], or null. [p] must hold a sighting by the same observer. */
    private fun foldScore(c: Cluster, p: Cluster): Double? {
        var best: Double? = null
        for (x in c.members) for (y in p.members) {
            if (observer(x) == observer(y)) {
                val s = resightScore(x, y) ?: return null
                best = minOf(best ?: s, s)
            } else if (contentConflict(x, y)) {
                return null
            }
        }
        return best
    }

    private fun formMoments(loose: List<Evidence>): MutableList<Cluster> {
        val moments = ArrayList<Cluster>()
        for (e in loose) { // canonical (time) order
            var best: Cluster? = null
            var bestScore = -1.0
            for (c in moments) {
                if (e.occurredAt - c.maxTime > config.maxWindowMs) continue
                val s = clusterScore(e, c) ?: continue
                if (s >= config.reviewFloor && s > bestScore) { best = c; bestScore = s }
            }
            if (best == null) moments.add(Cluster(mutableListOf(e)))
            else { best.members.add(e); best.scores[e.id] = bestScore }
        }
        return moments
    }

    private fun splitMoments(moments: MutableList<Cluster>, seedCount: Int): MutableList<Cluster> {
        val list = moments.toMutableList()
        while (list.size < seedCount) {
            var bestIdx = -1
            var bestGapAt = -1
            var bestGap = config.momentSplitGapMs
            for ((idx, m) in list.withIndex()) {
                if (m.members.size < 2) continue
                val byTime = m.members.sortedWith(CANONICAL)
                for (k in 1 until byTime.size) {
                    val gap = byTime[k].occurredAt - byTime[k - 1].occurredAt
                    if (gap > bestGap) { bestGap = gap; bestIdx = idx; bestGapAt = k }
                }
            }
            if (bestIdx < 0) break
            val byTime = list[bestIdx].members.sortedWith(CANONICAL)
            val left = rescored(byTime.subList(0, bestGapAt))
            val right = rescored(byTime.subList(bestGapAt, byTime.size))
            list.removeAt(bestIdx)
            list.add(left); list.add(right)
            list.sortWith(compareBy<Cluster>({ it.minTime }, { it.members.first().id }))
        }
        return list
    }

    private fun rescored(members: List<Evidence>): Cluster {
        val c = Cluster(mutableListOf(members.first()))
        for (e in members.drop(1)) {
            val s = clusterScore(e, c) ?: config.reviewFloor
            c.members.add(e)
            c.scores[e.id] = s
        }
        return c
    }

    private fun matchToSeeds(seeds: List<Cluster>, momentsIn: List<Cluster>): List<Cluster> {
        val moments = momentsIn.sortedWith(compareBy<Cluster>({ it.minTime }, { it.members.minWith(CANONICAL).id }))
        val n = seeds.size
        val m = moments.size
        val link = Array(n) { i -> arrayOfNulls<Double>(m) }
        for (i in 0 until n) for (j in 0 until m) {
            if (abs(seeds[i].minTime - moments[j].minTime) > 2 * config.maxWindowMs) continue
            val s = linkScore(seeds[i], moments[j]) ?: continue
            if (s >= config.reviewFloor) link[i][j] = s
        }
        // Suffix DP: best total score of an order-preserving one-to-one matching.
        val dp = Array(n + 1) { DoubleArray(m + 1) }
        for (i in n - 1 downTo 0) for (j in m - 1 downTo 0) {
            var v = maxOf(dp[i + 1][j], dp[i][j + 1])
            val l = link[i][j]
            if (l != null) v = maxOf(v, l + dp[i + 1][j + 1])
            dp[i][j] = v
        }
        val result = seeds.map { Cluster(it.members.toMutableList(), it.scores.toMutableMap()) }
        val used = BooleanArray(m)
        var i = 0; var j = 0
        while (i < n && j < m) {
            val l = link[i][j]
            if (l != null && l + dp[i + 1][j + 1] >= dp[i][j]) {
                absorb(result[i], moments[j], l); used[j] = true; i++; j++
            } else if (dp[i + 1][j] >= dp[i][j + 1]) i++ else j++
        }
        val out = ArrayList<Cluster>(result)
        for (k in 0 until m) {
            if (used[k]) continue
            var best: Cluster? = null
            var bestScore = -1.0
            for (c in result) {
                val s = linkScore(c, moments[k]) ?: continue
                if (s >= config.reviewFloor && s > bestScore) { best = c; bestScore = s }
            }
            if (best != null) absorb(best, moments[k], bestScore) else out.add(moments[k])
        }
        return out
    }

    private fun absorb(seed: Cluster, moment: Cluster, link: Double) {
        for (e in moment.members) {
            seed.members.add(e)
            seed.scores[e.id] = minOf(moment.scores[e.id] ?: 1.0, link)
        }
        seed.members.sortWith(CANONICAL)
    }

    companion object {
        /** Canonical evidence order: time, then source, then refs. Defines every tie in the engine. */
        val CANONICAL: Comparator<Evidence> =
            compareBy<Evidence>({ it.occurredAt }, { it.source.ordinal }, { it.sourceRef }, { it.id })
    }
}
