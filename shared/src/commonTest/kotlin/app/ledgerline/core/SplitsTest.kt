package app.ledgerline.core

import app.ledgerline.core.split.Expense
import app.ledgerline.core.split.Settlement
import app.ledgerline.core.split.SplitError
import app.ledgerline.core.split.SplitException
import app.ledgerline.core.split.SplitGroup
import app.ledgerline.core.split.SplitMember
import app.ledgerline.core.split.SplitMethod
import app.ledgerline.core.split.Splits
import app.ledgerline.core.split.Transfer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class SplitsTest {

    private fun parts(total: Long, members: List<String>, m: SplitMethod) = Splits.allocate(total, members, m).map { it.paise }

    @Test
    fun equalGivesRemainderToFirstMembers() {
        assertEquals(listOf(334L, 333L, 333L), parts(1000, listOf("a", "b", "c"), SplitMethod.Equal))
        assertEquals(listOf(1L, 1L, 0L), parts(2, listOf("a", "b", "c"), SplitMethod.Equal))
    }

    @Test
    fun memberOrderDecidesWhoGetsTheRemainder() {
        assertEquals(listOf(334L, 333L, 333L), parts(1000, listOf("c", "b", "a"), SplitMethod.Equal))
        assertEquals("c", Splits.allocate(1000, listOf("c", "b", "a"), SplitMethod.Equal).first().memberId)
    }

    @Test
    fun percentAndSharesAndExact() {
        assertEquals(listOf(50000L, 25000L, 24999L), parts(99_999, listOf("a", "b", "c"), SplitMethod.Percent(mapOf("a" to 5000L, "b" to 2500L, "c" to 2500L))))
        assertEquals(listOf(500L, 250L, 250L), parts(1000, listOf("a", "b", "c"), SplitMethod.Shares(mapOf("a" to 2L, "b" to 1L, "c" to 1L))))
        assertEquals(listOf(700L, 300L), parts(1000, listOf("a", "b"), SplitMethod.Exact(mapOf("a" to 700L, "b" to 300L))))
    }

    @Test
    fun errorsHaveStableCodes() {
        fun code(block: () -> Unit) = assertFailsWith<SplitException> { block() }.code
        assertEquals(SplitError.PERCENT_SUM, code { Splits.allocate(100, listOf("a"), SplitMethod.Percent(mapOf("a" to 9999L))) })
        assertEquals(SplitError.EXACT_SUM, code { Splits.allocate(100, listOf("a"), SplitMethod.Exact(mapOf("a" to 99L))) })
        assertEquals(SplitError.ZERO_WEIGHTS, code { Splits.allocate(100, listOf("a"), SplitMethod.Shares(mapOf())) })
        assertEquals(SplitError.EMPTY_MEMBERS, code { Splits.allocate(100, emptyList(), SplitMethod.Equal) })
        assertEquals(SplitError.UNBALANCED, code { Splits.simplify(mapOf("a" to 1L)) })
        assertEquals(SplitError.UNKNOWN_MEMBER, code { Splits.balances(listOf("a"), listOf(Expense.paidByOne("e", "g", "x", 100, "zed", listOf("a")))) })
        assertEquals(SplitError.BAD_PAYERS, code { Splits.balances(listOf("a", "b"), listOf(Expense("e", "g", "x", 100, mapOf("a" to 50L), listOf("a", "b")))) })
    }

    @Test
    fun simplifyCollapsesChains() {
        assertEquals(listOf(Transfer("a", "c", 100)), Splits.simplify(mapOf("a" to -100L, "b" to 0L, "c" to 100L)))
    }

    @Test
    fun settleUpForAGroup() {
        val g = SplitGroup("g1", "Goa trip", listOf(SplitMember("me", "Me", true), SplitMember("asha", "Asha Verma"), SplitMember("ravi", "Ravi Nair")))
        val exps = listOf(
            Expense.paidByOne("e1", "g1", "Dinner", 90_000, "me", g.memberIds),
            Expense.paidByOne("e2", "g1", "Cab", 30_000, "asha", g.memberIds),
            Expense.paidByOne("other", "g2", "Not this group", 99_999, "zzz", listOf("zzz")),
        )
        val s = Splits.settleUp(g, exps, listOf(Settlement("s1", "g1", "ravi", "me", 10_000)))
        assertEquals(mapOf("me" to 40_000L, "asha" to -10_000L, "ravi" to -30_000L), s.balances)
        assertEquals(listOf(Transfer("ravi", "me", 30_000), Transfer("asha", "me", 10_000)), s.transfers)
        assertEquals(120_000, s.totalSpentPaise)
        assertEquals(40_000, Splits.netFor("me", listOf(s)))
    }

    @Test
    fun allocationPropertiesHoldForRandomInputs() {
        val r = Random(42)
        repeat(2000) { iter ->
            val n = r.nextInt(1, 9)
            val members = (0 until n).map { "m$it" }
            val total = when (r.nextInt(4)) { 0 -> r.nextLong(0, 10); 1 -> r.nextLong(0, 100_000); 2 -> r.nextLong(0, 100_000_000); else -> r.nextLong(0, Splits.MAX_TOTAL_PAISE) }
            val method = when (r.nextInt(4)) {
                0 -> SplitMethod.Equal
                1 -> SplitMethod.Shares(members.associateWith { r.nextLong(0, 6) }.let { if (it.values.sum() == 0L) it + (members[0] to 1L) else it })
                2 -> {
                    val cuts = (0 until n - 1).map { r.nextLong(0, 10_001) }.sorted()
                    val bounds = listOf(0L) + cuts + listOf(10_000L)
                    SplitMethod.Percent(members.mapIndexed { i, m -> m to (bounds[i + 1] - bounds[i]) }.toMap())
                }
                else -> {
                    val cuts = (0 until n - 1).map { r.nextLong(0, total + 1) }.sorted()
                    val bounds = listOf(0L) + cuts + listOf(total)
                    SplitMethod.Exact(members.mapIndexed { i, m -> m to (bounds[i + 1] - bounds[i]) }.toMap())
                }
            }
            val p = Splits.allocate(total, members, method)
            assertEquals(members, p.map { it.memberId })
            assertEquals(total, p.sumOf { it.paise }, "iter $iter")
            assertTrue(p.all { it.paise >= 0 })
            val weights: List<Long>? = when (method) {
                SplitMethod.Equal -> members.map { 1L }
                is SplitMethod.Shares -> members.map { method.shares[it] ?: 0 }
                is SplitMethod.Percent -> members.map { method.basisPoints[it] ?: 0 }
                is SplitMethod.Exact -> null
            }
            if (weights != null) {
                val w = weights.sum()
                for (i in members.indices) {
                    val floor = total / w * weights[i] + (total % w) * weights[i] / w
                    assertTrue(p[i].paise - floor in 0..1, "iter $iter: part $i off by more than a paisa")
                    if (weights[i] == 0L) assertEquals(0, p[i].paise)
                }
                // Extra paise go to a prefix of the positive-weight members.
                val extras = members.indices.filter { weights[it] > 0 }.map { i -> p[i].paise - (total / w * weights[i] + (total % w) * weights[i] / w) }
                assertEquals(extras.sortedDescending(), extras, "iter $iter: extras not a prefix")
            }
            if (method == SplitMethod.Equal) assertTrue(p.maxOf { it.paise } - p.minOf { it.paise } <= 1)
        }
    }

    @Test
    fun simplifySettlesRandomGroupsInAtMostNMinusOneTransfers() {
        val r = Random(7)
        repeat(500) { iter ->
            val n = r.nextInt(2, 9)
            val members = (0 until n).map { "u$it" }
            val expenses = (0 until r.nextInt(0, 12)).map { k ->
                val payer = members[r.nextInt(n)]
                val among = members.filter { r.nextBoolean() }.ifEmpty { listOf(members[r.nextInt(n)]) }
                Expense.paidByOne("e$k", "g", "x", r.nextLong(0, 500_000), payer, among)
            }
            val b = Splits.balances(members, expenses)
            assertEquals(0L, b.values.sum())
            val t = Splits.simplify(b, members)
            assertTrue(t.size <= maxOf(0, n - 1), "iter $iter: ${t.size} transfers for $n")
            assertTrue(t.all { it.amountPaise > 0 && it.from != it.to })
            val settled = Splits.balances(members, expenses, t.mapIndexed { i, x -> Settlement("s$i", "g", x.from, x.to, x.amountPaise) })
            assertTrue(settled.values.all { it == 0L }, "iter $iter: not settled $settled")
            // Nobody both pays and receives.
            assertTrue(t.map { it.from }.toSet().intersect(t.map { it.to }.toSet()).isEmpty())
            assertTrue(t.all { abs(b.getValue(it.from)) >= it.amountPaise })
        }
    }

    // ---- shared vectors (docs/vectors/splits.json) --------------------------------------------

    private val vectors: JsonObject = Json.parseToJsonElement(SPLIT_VECTORS_JSON).jsonObject

    private fun method(o: JsonObject): SplitMethod {
        val w = o["weights"]?.jsonObject?.mapValues { it.value.jsonPrimitive.long }
        return when (o["method"]!!.jsonPrimitive.content) {
            "equal" -> SplitMethod.Equal
            "exact" -> SplitMethod.Exact(w!!)
            "percent" -> SplitMethod.Percent(w!!)
            "shares" -> SplitMethod.Shares(w!!)
            else -> error("unknown method")
        }
    }

    private fun strings(o: JsonObject, k: String) = o[k]!!.jsonArray.map { it.jsonPrimitive.content }

    @Test
    fun allocationVectors() {
        val cases = vectors["allocations"]!!.jsonArray
        assertTrue(cases.size >= 25)
        for (c in cases.map { it.jsonObject }) {
            val name = c["name"]!!.jsonPrimitive.content
            val total = c["totalPaise"]!!.jsonPrimitive.long
            val members = strings(c, "members")
            val err = c["expectedError"]?.jsonPrimitive?.content
            if (err != null) {
                val e = assertFailsWith<SplitException>(name) { Splits.allocate(total, members, method(c)) }
                assertEquals(err, e.code.name, name)
            } else {
                val expected = c["expected"]!!.jsonArray.map { it.jsonObject["memberId"]!!.jsonPrimitive.content to it.jsonObject["paise"]!!.jsonPrimitive.long }
                assertEquals(expected, Splits.allocate(total, members, method(c)).map { it.memberId to it.paise }, name)
            }
        }
    }

    @Test
    fun groupVectors() {
        val cases = vectors["groups"]!!.jsonArray
        assertTrue(cases.size >= 8)
        for (c in cases.map { it.jsonObject }) {
            val name = c["name"]!!.jsonPrimitive.content
            val members = strings(c, "members")
            val expenses = c["expenses"]!!.jsonArray.map { it.jsonObject }.map { e ->
                Expense(
                    e["id"]!!.jsonPrimitive.content, "g", e["description"]!!.jsonPrimitive.content, e["totalPaise"]!!.jsonPrimitive.long,
                    e["paidBy"]!!.jsonObject.mapValues { it.value.jsonPrimitive.long }, strings(e, "members"), method(e),
                )
            }
            val settlements = c["settlements"]!!.jsonArray.map { it.jsonObject }.map { s ->
                Settlement(s["id"]!!.jsonPrimitive.content, "g", s["from"]!!.jsonPrimitive.content, s["to"]!!.jsonPrimitive.content, s["amountPaise"]!!.jsonPrimitive.long)
            }
            val b = Splits.balances(members, expenses, settlements)
            assertEquals(c["expectedBalances"]!!.jsonObject.mapValues { it.value.jsonPrimitive.long }, b, name)
            val expected = c["expectedTransfers"]!!.jsonArray.map { it.jsonObject }.map {
                Transfer(it["from"]!!.jsonPrimitive.content, it["to"]!!.jsonPrimitive.content, it["amountPaise"]!!.jsonPrimitive.long)
            }
            assertEquals(expected, Splits.simplify(b, members), name)
        }
    }
}
