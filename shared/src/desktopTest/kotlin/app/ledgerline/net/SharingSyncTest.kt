package app.ledgerline.net

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The group sync reads with changedAfter = the largest changeSeq seen, page by page, deletes included. */
class SharingSyncTest {
    private class Rows {
        var seq = 0L
        val expenses = LinkedHashMap<String, Pair<Long, Boolean>>() // id -> (changeSeq, deleted)
        val settlements = LinkedHashMap<String, Pair<Long, Boolean>>()
        val queries = mutableListOf<String>()
        fun addExpense(id: String) { expenses[id] = ++seq to false }
        fun deleteExpense(id: String) { expenses[id] = ++seq to true }
        fun addSettlement(id: String) { settlements[id] = ++seq to false }
    }

    private fun expense(id: String, seq: Long, deleted: Boolean) =
        """{"id":"$id","groupId":"g1","payerMemberId":"m_me","totalPaise":30000,"description":"Dinner","date":"2026-12-27","splitType":"equal",
            "shares":[{"memberId":"m_me","sharePaise":15000},{"memberId":"m_asha","sharePaise":15000}],"changeSeq":$seq${if (deleted) ",\"deletedAt\":\"2026-12-28T00:00:00Z\"" else ""}}"""

    private fun settlement(id: String, seq: Long) =
        """{"id":"$id","groupId":"g1","fromMemberId":"m_asha","toMemberId":"m_me","amountPaise":15000,"method":"upi","date":"2026-12-28","changeSeq":$seq}"""

    private fun client(rows: Rows) = SharingClient(
        "https://sharing.test",
        MockEngine { req ->
            val after = req.url.parameters["changedAfter"]!!.toLong()
            val limit = req.url.parameters["limit"]!!.toInt()
            rows.queries += "${req.url.encodedPath}?$after"
            val body = when (req.url.encodedPath) {
                "/groups/g1/expenses" -> rows.expenses.entries.filter { it.value.first > after }.sortedBy { it.value.first }.take(limit)
                    .joinToString(",", "[", "]") { expense(it.key, it.value.first, it.value.second) }
                else -> rows.settlements.entries.filter { it.value.first > after }.sortedBy { it.value.first }.take(limit)
                    .joinToString(",", "[", "]") { settlement(it.key, it.value.first) }
            }
            respond(body, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
        },
        MemorySharingTokenStore(SharingTokens("acc", Long.MAX_VALUE, "ref", "u1")),
        now = { 0L },
    )

    @Test fun aBigGroupIsReadInFullThenOnlyWhatChanged() = runTest {
        val rows = Rows()
        repeat(450) { rows.addExpense("e$it") }
        rows.addSettlement("s1")
        val c = client(rows)
        val first = c.sync("g1")
        assertEquals(450, first.expenses.size, "past the old 50-row first page")
        assertEquals(1, first.settlements.size)
        assertEquals(listOf("/groups/g1/expenses?0", "/groups/g1/expenses?200", "/groups/g1/expenses?400", "/groups/g1/settlements?0"), rows.queries)

        rows.queries.clear()
        rows.deleteExpense("e3")
        rows.addExpense("e450")
        val second = c.sync("g1", first)
        assertEquals(listOf("/groups/g1/expenses?450", "/groups/g1/settlements?451"), rows.queries, "each cursor is the largest changeSeq seen in its own list")
        assertTrue("e3" !in second.expenses && "e450" in second.expenses)
        assertEquals(450, second.expenses.size)
        assertEquals(453L, second.expenseSeq)
    }
}
