package app.ledgerline.core

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/** Seeded randomized tests: order independence, rebuild equality and structural invariants. */
class MatcherPropertyTest {

    private val payees = listOf(
        "Chai Wala" to "chai.wala@okaxis",
        "Samosa Corner" to "samosa.corner@ybl",
        "Kirana Store" to "kirana.store@paytm",
        "Asha Verma" to "asha.verma@okicici",
        "Metro Card" to "metro.recharge@axl",
    )
    private val amounts = listOf(2_000L, 4_500L, 20_000L, 20_000L, 99_900L)

    /** A random month of payments, each seen by 1..4 sources, some failed, some reversed, some duplicates. */
    private fun scenario(seed: Long, payments: Int = 25): List<Evidence> {
        val r = Random(seed)
        val out = ArrayList<Evidence>()
        var utrSeq = 400_000_000_000L + seed % 1000 * 1000
        for (p in 0 until payments) {
            val (name, vpa) = payees[r.nextInt(payees.size)]
            val amount = amounts[r.nextInt(amounts.size)]
            val dir = if (r.nextInt(6) == 0) Direction.CREDIT else Direction.DEBIT
            // Payments cluster on few days so near-identical payments collide often.
            val at = T0 + r.nextInt(4) * DAY + r.nextInt(30) * MIN
            val failed = r.nextInt(10) == 0
            val utr = (utrSeq++).toString()
            val acct = if (r.nextBoolean()) "slice" else "sbi"
            val acctEmail = if (acct == "slice") "XX1234" else "A/c XX5678"
            val status = if (failed) TxnStatus.FAILED else TxnStatus.CONFIRMED
            val app = listOf("phonepe", "gpay", "paytm")[r.nextInt(3)]
            if (r.nextInt(4) != 0) out += ev("p$p-a11y", Source.ACCESSIBILITY, at, amount, dir, cp = name.uppercase(), vpa = vpa, app = app, status = status, utr = if (r.nextInt(3) == 0) utr else null)
            if (r.nextInt(3) != 0) out += ev("p$p-notif", Source.NOTIFICATION, at + r.nextInt(20) * SEC, amount, dir, cp = name, app = app, status = status, acct = acct)
            if (r.nextInt(2) == 0) out += ev("p$p-gmail", Source.GMAIL, at + r.nextInt(5) * MIN, amount, dir, cp = vpa, utr = if (r.nextBoolean()) utr else null, acct = acctEmail, status = status, seen = at + 40 * MIN)
            if (!failed && r.nextInt(3) == 0) out += ev("p$p-aa", Source.ACCOUNT_AGGREGATOR, at + r.nextInt(2) * DAY, amount, dir, cp = "UPI/$utr/${name.uppercase()}", utr = utr, acct = acctEmail, seen = at + 2 * DAY)
            if (!failed && r.nextInt(12) == 0) out += ev("p$p-rev", Source.GMAIL, at + 2 * DAY, amount, dir, utr = utr, status = TxnStatus.REVERSED, ref = "rev-$p", seen = at + 2 * DAY)
            if (r.nextInt(8) == 0 && out.isNotEmpty()) {
                // A re-delivered copy of a sighting: same (source, sourceRef), new id, seen later.
                val orig = out[r.nextInt(out.size)]
                out += orig.copy(id = orig.id + "-dup", seenAt = orig.seenAt + r.nextInt(1, 100) * SEC)
            }
            if (out.isEmpty()) out += ev("p$p-manual", Source.MANUAL, at, amount, dir, cp = name)
        }
        return out
    }

    private fun incremental(evidence: List<Evidence>): Ledger = Ledger(testAccounts).also { l -> evidence.forEach { l.ingest(it) } }

    /** The ledger without its ids: which evidence forms which payment, and everything derived from that. */
    private fun Ledger.shape(): List<Transaction> = transactions().map { it.copy(id = "") }.sortedBy { it.evidenceIds.first() }

    @Test
    fun incrementalIngestIsOrderIndependent() {
        for (seed in 1L..40L) {
            val evidence = scenario(seed)
            val reference = incremental(evidence).shape()
            for (k in 1..5) {
                val shuffled = evidence.shuffledWith(seed * 100 + k)
                val got = incremental(shuffled).shape()
                if (got != reference) fail("seed $seed shuffle $k differs:\n$reference\n---\n$got")
            }
        }
    }

    @Test
    fun idsNeverChangeOnceGivenWhateverArrivesLater() {
        for (seed in 80L..100L) {
            val evidence = scenario(seed).shuffledWith(seed)
            val l = Ledger(testAccounts)
            val idOf = HashMap<String, String>() // founder evidence -> id it founded
            for (e in evidence) {
                l.ingest(e)
                for (id in l.identities()) {
                    val prev = idOf.put(id.evidenceId, id.txnId)
                    if (prev != null) assertEquals(prev, id.txnId, "seed $seed: id of ${id.evidenceId} changed")
                }
                // Every live transaction is named by one of its own founders, and every id ever given still resolves.
                for (t in l.transactions()) assertTrue(l.identities().any { it.txnId == t.id && it.evidenceId in t.evidenceIds }, "seed $seed ${t.id}")
                for (id in l.identities()) {
                    val r = l.resolve(id.txnId)
                    if (l.evidence().any { it.id == id.evidenceId }) assertTrue(r != null && id.evidenceId in r.evidenceIds, "seed $seed: ${id.txnId} lost")
                }
            }
        }
    }

    @Test
    fun rebuildEqualsIncrementalIngest() {
        for (seed in 100L..140L) {
            val evidence = scenario(seed)
            val l = incremental(evidence.shuffledWith(seed))
            val inc = l.fingerprint()
            val rebuilt = Ledger.rebuild(evidence, testAccounts, identities = l.identities()).fingerprint()
            assertEquals(inc, rebuilt, "seed $seed")
            val rebuiltShuffled = Ledger.rebuild(evidence.shuffledWith(seed + 7), testAccounts, identities = l.identities().shuffledWith(seed)).fingerprint()
            assertEquals(inc, rebuiltShuffled, "seed $seed (shuffled rebuild)")
            // Without the stored ids the payments are the same; only names may differ.
            assertEquals(l.shape(), Ledger.rebuild(evidence.shuffledWith(seed + 3), testAccounts).shape(), "seed $seed (fresh rebuild)")
        }
    }

    @Test
    fun rebuildWithEditsAndSeparationsEqualsIncremental() {
        for (seed in 200L..225L) {
            val evidence = scenario(seed)
            val l = incremental(evidence)
            val r = Random(seed)
            val txns = l.transactions()
            repeat(4) {
                val t = txns[r.nextInt(txns.size)]
                l.transaction(t.id)?.let { cur -> l.edit(cur.id, mapOf(TxnFields.NOTE to "note-$it", TxnFields.CATEGORY to "cat_$it")) }
            }
            val multi = l.transactions().filter { it.evidenceIds.size > 1 }
            if (multi.isNotEmpty()) l.separate(multi[r.nextInt(multi.size)].evidenceIds.last())
            l.transactions().firstOrNull { it.needsReview }?.let { l.confirm(it.id) }

            val rebuilt = Ledger.rebuild(evidence.shuffledWith(seed), testAccounts, l.edits(), l.separatedEvidence(), identities = l.identities())
            assertEquals(l.fingerprint(), rebuilt.fingerprint(), "seed $seed")
        }
    }

    @Test
    fun structuralInvariantsHold() {
        for (seed in 300L..360L) {
            val evidence = scenario(seed, payments = 30)
            val l = incremental(evidence.shuffledWith(seed))
            val txns = l.transactions()
            val seen = HashSet<String>()
            for (t in txns) {
                val members = l.evidenceOf(t.id)
                assertEquals(t.evidenceIds.toSet(), members.map { it.id }.toSet(), "seed $seed ${t.id}")
                for (m in members) {
                    assertTrue(seen.add(m.id), "evidence ${m.id} in two transactions (seed $seed)")
                    assertEquals(t.amountPaise, m.amountPaise)
                    assertEquals(t.direction, m.direction)
                }
                val utrs = members.mapNotNull { Names.normaliseUtr(it.utr) }.toSet()
                assertTrue(utrs.size <= 1, "two UTRs in ${t.id} (seed $seed): $utrs")
                // Emails, statements and manual entries report a payment once; a reversal is a separate event and may
                // share it. Only screens and notifications may see one payment again (re-sightings).
                val observers = members.filter { it.status != TxnStatus.REVERSED && it.source !in setOf(Source.ACCESSIBILITY, Source.NOTIFICATION) }
                    .map { it.source.name + "|" + (it.app ?: "") }
                assertEquals(observers.size, observers.toSet().size, "one observer twice in ${t.id} (seed $seed)")
                if (t.status == TxnStatus.FAILED) assertTrue(members.all { it.status == TxnStatus.FAILED || it.status == TxnStatus.PENDING })
                assertTrue(t.confidence in setOf(0.7, 0.9, 1.0))
                if (t.evidenceIds.size == 1) assertEquals(0.7, t.confidence)
                assertTrue(l.identities().any { it.txnId == t.id && it.evidenceId in t.evidenceIds }, "seed $seed: ${t.id} not named by its own founder")
            }
            // Every unique (source, sourceRef) is present exactly once.
            val keys = evidence.map { it.source to it.sourceRef }.toSet()
            assertEquals(keys.size, seen.size, "seed $seed")
        }
    }

    @Test
    fun failedAndReversedNeverCountInTotals() {
        for (seed in 400L..430L) {
            val l = incremental(scenario(seed))
            for (t in l.transactions()) {
                val counts = t.countsInTotals
                if (t.status == TxnStatus.FAILED || t.status == TxnStatus.REVERSED) assertTrue(!counts)
            }
            // A ledger that only saw failed evidence has nothing in totals.
            val onlyFailed = scenario(seed).map { it.copy(status = TxnStatus.FAILED) }
            val lf = Ledger.rebuild(onlyFailed, testAccounts)
            assertTrue(lf.transactions().none { it.countsInTotals }, "seed $seed")
        }
    }

    @Test
    fun ingestingTwiceIsIdempotent() {
        for (seed in 500L..520L) {
            val evidence = scenario(seed)
            val l = incremental(evidence)
            val before = l.fingerprint()
            l.drainChanges()
            for (e in evidence.shuffledWith(seed)) {
                val r = l.ingest(e)
                assertTrue(r is IngestResult.Duplicate, "seed $seed: $r")
            }
            assertEquals(before, l.fingerprint())
            assertTrue(l.drainChanges().isEmpty, "seed $seed: re-ingest reported changes")
        }
    }

    @Test
    fun drainedChangesReplayToTheSameTable() {
        for (seed in 600L..630L) {
            val evidence = scenario(seed).shuffledWith(seed)
            val l = Ledger(testAccounts)
            val mirror = HashMap<String, Transaction>()
            for ((i, e) in evidence.withIndex()) {
                l.ingest(e)
                if (i % 3 == 0 || i == evidence.lastIndex) {
                    val c = l.drainChanges()
                    c.removedIds.forEach { mirror.remove(it) }
                    c.upserted.forEach { mirror[it.id] = it }
                }
            }
            assertEquals(l.fingerprint(), mirror.values.sortedBy { it.id }, "seed $seed")
        }
    }

    @Test
    fun nearIdenticalPaymentsWithUtrsResolveToOnePerUtr() {
        for (seed in 700L..760L) {
            val r = Random(seed)
            val n = r.nextInt(2, 5)
            val evidence = ArrayList<Evidence>()
            for (i in 0 until n) {
                val at = T0 + i * (2 * MIN + r.nextInt(120) * SEC)
                val src = if (r.nextBoolean()) Source.ACCESSIBILITY else Source.NOTIFICATION
                evidence += ev("rt$i", src, at, cp = "Chai Wala", app = "phonepe")
                evidence += ev("g$i", Source.GMAIL, at + 10 * SEC, utr = (410_000_000_000L + i).toString(), cp = "chai.wala@okaxis", seen = at + 45 * MIN)
            }
            for (k in 0..3) {
                val l = incremental(evidence.shuffledWith(seed * 10 + k))
                assertEquals(n, l.transactions().size, "seed $seed order $k")
                for (i in 0 until n) assertEquals(l.transactionForEvidence("rt$i")!!.id, l.transactionForEvidence("g$i")!!.id, "seed $seed: rt$i with g$i")
            }
        }
    }
}
