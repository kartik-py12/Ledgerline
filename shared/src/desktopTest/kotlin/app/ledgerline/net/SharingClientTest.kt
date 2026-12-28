package app.ledgerline.net

import app.ledgerline.core.Direction
import app.ledgerline.core.Transaction
import app.ledgerline.core.TxnStatus
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A tiny in-memory stand-in for the sharing server, enough for the client's contract. */
private class FakeServer {
    var clock = 1_766_900_000_000L
    var accessSeq = 0
    var refreshSeq = 0
    var validAccess = mutableSetOf<String>()
    var validRefresh = mutableSetOf<String>()
    var refreshCalls = 0
    var offline = false
    var failNext: Pair<Int, String>? = null
    val requests = mutableListOf<HttpRequestData>()
    val bodies = mutableListOf<String>()
    val expenses = LinkedHashMap<String, String>() // id -> body
    val json = Json { ignoreUnknownKeys = true }

    private fun pair(): String {
        val a = "acc${++accessSeq}"; val r = "ref${++refreshSeq}"
        validAccess += a; validRefresh += r
        return """{"accessToken":"$a","accessTokenExpiresIn":900,"refreshToken":"$r","refreshTokenExpiresAt":"2027-01-27T00:00:00Z"}"""
    }

    private val me = """{"id":"u1","name":"Asha Verma","email":null,"avatarUrl":null,"upiVpa":null,"upiVisible":false,"createdAt":"2026-12-01T00:00:00Z"}"""

    fun MockRequestHandleScope.handle(req: HttpRequestData): HttpResponseData {
        if (offline) throw java.io.IOException("no route to host")
        requests += req
        val body = (req.body as? TextContent)?.text ?: ""
        bodies += body
        fun ok(s: String, code: HttpStatusCode = HttpStatusCode.OK) = respond(s, code, headersOf(HttpHeaders.ContentType, "application/json"))
        fun err(code: Int, c: String) = ok("""{"statusCode":$code,"code":"$c","message":"$c"}""", HttpStatusCode.fromValue(code))
        val path = req.url.encodedPath
        failNext?.let { (code, c) -> failNext = null; return err(code, c) }
        when {
            path == "/auth/google" -> return ok("""{"user":$me,"created":true,"tokens":${pair()}}""")
            path == "/auth/refresh" -> {
                refreshCalls++
                val r = json.parseToJsonElement(body).jsonObject["refreshToken"]!!.jsonPrimitive.content
                if (!validRefresh.remove(r)) { validRefresh.clear(); validAccess.clear(); return err(401, "unauthorized") }
                return ok(pair())
            }
            path.startsWith("/invites/") && req.method == HttpMethod.Get ->
                return ok("""{"kind":"group","inviterName":"Asha","groupName":"Goa trip","placeholderName":"Ravi","expiresAt":"2027-01-04T00:00:00Z","valid":true}""")
        }
        val auth = req.headers[HttpHeaders.Authorization]?.removePrefix("Bearer ")
        if (auth == null || auth !in validAccess) return err(401, "unauthorized")
        return when {
            path == "/me" -> ok(me)
            path == "/groups/g1/expenses" && req.method == HttpMethod.Post -> {
                val id = json.parseToJsonElement(body).jsonObject["id"]!!.jsonPrimitive.content
                val prev = expenses[id]
                if (prev != null && prev != body) return err(409, "idempotency_conflict")
                expenses[id] = body
                ok("""{"id":"$id","groupId":"g1","payerMemberId":"m1","payers":[{"memberId":"m1","paidPaise":120000}],"totalPaise":120000,"description":"x","date":"2026-12-28","splitType":"equal","shares":[],"version":1}""", HttpStatusCode.Created)
            }
            path == "/groups" && req.method == HttpMethod.Post -> ok("""{"id":"g1","name":"Goa","myMemberId":"m1"}""", HttpStatusCode.Created)
            path == "/groups/g1/expenses/e1" && req.method == HttpMethod.Patch -> err(409, "version_conflict")
            path == "/groups/g1/settle-up" -> ok("""{"upiUrl":"upi://pay?pa=ravi.k@okicici&pn=Ravi&am=450.00&tn=Goa&cu=INR","fromMemberId":"m1","toMemberId":"m2","payeeName":"Ravi","amountPaise":45000,"note":"Goa","instructions":"Pay with your UPI app"}""")
            path == "/groups/g1/balances" -> ok("""{"groupId":"g1","simplified":true,"members":[{"memberId":"m1","displayName":"Me","netPaise":-45000}],"transfers":[{"fromMemberId":"m1","toMemberId":"m2","amountPaise":45000}],"pairwise":[]}""")
            else -> err(404, "not_found")
        }
    }
}

class SharingClientTest {
    private val server = FakeServer()
    private val tokens = MemorySharingTokenStore()
    private val engine = MockEngine { req -> with(server) { handle(req) } }
    private val client = SharingClient("https://share.example.test/", engine, tokens, now = { server.clock })

    private fun txn() = Transaction(
        id = "txn_7f3a", direction = Direction.DEBIT, amountPaise = 120_000, accountId = "acc_sbi",
        counterparty = "BEACH SHACK GOA chai.wala@okaxis Ref 123456789012", vpa = "chai.wala@okaxis", categoryId = "food",
        occurredAt = 1_798_475_400_000, // 2026-12-28 22:00 IST (16:30 UTC)
        utr = "612345678901", status = TxnStatus.CONFIRMED, confidence = 1.0, evidenceIds = listOf("ev1", "ev2"),
        needsReview = false, note = "my private note",
    )

    @Test fun signInStoresTokensAndCallsCarryTheBearer() = runTest {
        val v = client.signInWithGoogle("google-id-token", inviteToken = "inv123")
        assertEquals("Asha Verma", v.user.name)
        assertEquals("acc1", tokens.tokens!!.accessToken)
        assertEquals(server.clock + 900_000, tokens.tokens!!.accessExpiresAt)
        assertTrue(server.bodies.first().contains("\"inviteToken\":\"inv123\""))
        client.me()
        assertEquals("Bearer acc1", server.requests.last().headers[HttpHeaders.Authorization])
    }

    @Test fun refreshesBeforeExpiryOnceForConcurrentCalls() = runTest {
        client.signInWithGoogle("t")
        server.clock += 880_000 // 20 s left: under the 30 s margin
        val results = (1..5).map { async { client.me() } }.awaitAll()
        assertEquals(5, results.size)
        assertEquals(1, server.refreshCalls)
        assertEquals("acc2", tokens.tokens!!.accessToken)
        assertEquals("ref2", tokens.tokens!!.refreshToken)
    }

    @Test fun a401IsRetriedOnceAfterARefresh() = runTest {
        client.signInWithGoogle("t")
        server.validAccess.clear() // server-side expiry
        assertEquals("u1", client.me().id)
        assertEquals(1, server.refreshCalls)
    }

    @Test fun revokedSessionNeedsSignInAgainAndDropsTokens() = runTest {
        client.signInWithGoogle("t")
        server.validAccess.clear(); server.validRefresh.clear()
        assertFailsWith<SignInRequiredException> { client.me() }
        assertNull(tokens.tokens)
        assertFalse(client.isSignedIn)
    }

    @Test fun splitThisTransactionSendsNoLedgerIdentifiers() = runTest {
        client.signInWithGoogle("t")
        val req = ShareTransaction.request(txn(), SplitChoice("g1", "m1", listOf("m1", "m2", "m3"), categoryName = "Food"), newId = { "0b9f6c1e-1c1a-4a59-9c39-6f1b2a3c4d5e" })
        client.createExpense("g1", req)
        val body = server.bodies.last()
        val o = Json.parseToJsonElement(body).jsonObject
        assertEquals(setOf("id", "payerMemberId", "totalPaise", "description", "category", "date", "splitType", "shares"), o.keys)
        listOf("txn_7f3a", "612345678901", "chai.wala", "okaxis", "123456789012", "acc_sbi", "ev1", "private note", "utr", "vpa", "Chai", "Wala").forEach {
            assertFalse(body.contains(it), "body leaks $it: $body")
        }
        assertEquals("2026-12-28", o["date"]!!.jsonPrimitive.content)
        assertEquals("Beach Shack Goa", o["description"]!!.jsonPrimitive.content)
        assertEquals("equal", o["splitType"]!!.jsonPrimitive.content)
        assertEquals("""[{"memberId":"m1"},{"memberId":"m2"},{"memberId":"m3"}]""", o["shares"].toString())
    }

    @Test fun textWithIdentifiersNeverLeavesThePhone() = runTest {
        client.signInWithGoogle("t")
        val before = server.requests.size
        val bad = CreateExpenseRequest("e9", "m1", null, 100, "pay ravi.k@okicici", null, "2026-12-28", SplitType.EQUAL, listOf(ShareInput("m1")))
        assertFailsWith<SharingPrivacy.PrivacyException> { client.createExpense("g1", bad) }
        assertFailsWith<SharingPrivacy.PrivacyException> { client.createExpense("g1", bad.copy(description = "ref 1234 5678 9012")) }
        assertFailsWith<SharingPrivacy.PrivacyException> { client.createExpense("g1", bad.copy(description = "from A/c XX1234")) }
        assertEquals(before, server.requests.size)
        assertFailsWith<IllegalArgumentException> {
            ShareTransaction.request(txn().copy(direction = Direction.CREDIT), SplitChoice("g1", "m1", listOf("m1")), { "x" })
        }
    }

    @Test fun errorsCarryTheServerCode() = runTest {
        client.signInWithGoogle("t")
        val e = assertFailsWith<SharingApiException> { client.updateExpense("g1", "e1", UpdateExpenseRequest(version = 1, description = "Dinner")) }
        assertEquals(409, e.status)
        assertEquals("version_conflict", e.code)
        assertFalse(e.retryable)
    }

    @Test fun settleUpLinkAndBalances() = runTest {
        client.signInWithGoogle("t")
        val link = client.settleUpLink("g1", toMemberId = "m2", amountPaise = 45_000, note = "Goa")
        assertTrue(link.upiUrl.startsWith("upi://pay?"))
        val q = server.requests.last().url.parameters
        assertEquals("m2", q["toMemberId"]); assertEquals("45000", q["amountPaise"]); assertEquals("Goa", q["note"])
        assertEquals(-45_000, client.balances("g1").members.single().netPaise)
    }

    @Test fun invitePreviewNeedsNoSignIn() = runTest {
        val p = client.previewInvite("tok_abc")
        assertEquals("Goa trip", p.groupName)
        assertNull(server.requests.last().headers[HttpHeaders.Authorization])
    }

    @Test fun profileCanClearTheUpiIdExplicitly() = runTest {
        client.signInWithGoogle("t")
        runCatching { client.updateMe(clearUpi = true, upiVisible = false) }
        assertEquals("""{"upiVpa":null,"upiVisible":false}""", server.bodies.last())
    }
}

class SharingOutboxTest {
    private val server = FakeServer()
    private val tokens = MemorySharingTokenStore()
    private val engine = MockEngine { req -> with(server) { handle(req) } }
    private val client = SharingClient("https://share.example.test", engine, tokens, now = { server.clock })
    private var n = 0
    private val store = MemoryOutboxStore()
    private val outbox = SharingOutbox(client, store, now = { server.clock }, newId = { "op${++n}" })

    private fun expense(id: String, desc: String = "Dinner") =
        CreateExpenseRequest(id, "m1", null, 120_000, desc, null, "2026-12-28", SplitType.EQUAL, listOf(ShareInput("m1"), ShareInput("m2")))

    @Test fun offlineWritesWaitAndGoOutInOrderWhenOnline() = runTest {
        client.signInWithGoogle("t")
        server.offline = true
        outbox.createGroup(CreateGroupRequest("g1", "Goa"))
        outbox.createExpense("g1", expense("e-1"))
        outbox.createExpense("g1", expense("e-1")) // double tap: still one write
        outbox.createExpense("g1", expense("e-2", "Cab"))
        val r1 = outbox.flush()
        assertEquals("offline", r1.stoppedOn)
        assertEquals(3, r1.remaining)
        assertEquals(1, store.items.first().attempts)

        server.offline = false
        val r2 = outbox.flush()
        assertNull(r2.stoppedOn)
        assertEquals(listOf("group.create", "expense.create", "expense.create"), r2.sent.map { it.kind })
        assertEquals(0, r2.remaining)
        assertEquals(setOf("e-1", "e-2"), server.expenses.keys)
    }

    @Test fun retryAfterALostResponseIsIdempotent() = runTest {
        client.signInWithGoogle("t")
        outbox.createExpense("g1", expense("e-7"))
        // The first send reached the server but the phone never saw the answer.
        client.createExpense("g1", expense("e-7"))
        val r = outbox.flush()
        assertEquals(1, r.sent.size)
        assertEquals(1, server.expenses.size)
    }

    @Test fun serverErrorsStopDefiniteRefusalsDrop() = runTest {
        client.signInWithGoogle("t")
        outbox.createExpense("g1", expense("e-a"))
        outbox.createExpense("g1", expense("e-b"))
        server.failNext = 503 to "unavailable"
        val r1 = outbox.flush()
        assertEquals("server_503", r1.stoppedOn)
        assertEquals(2, r1.remaining)
        server.failNext = 422 to "exact_sum"
        val r2 = outbox.flush()
        assertEquals("exact_sum", r2.dropped.single().code)
        assertEquals("e-a", r2.dropped.single().write.id)
        assertEquals(listOf("e-b"), r2.sent.map { it.id })
    }

    @Test fun signedOutKeepsTheQueue() = runTest {
        outbox.createExpense("g1", expense("e-z"))
        val r = outbox.flush()
        assertEquals("sign_in", r.stoppedOn)
        assertEquals(1, r.remaining)
    }

    @Test fun queueRefusesIdentifierText() = runTest {
        assertFailsWith<SharingPrivacy.PrivacyException> { outbox.createExpense("g1", expense("e-q", "to chai.wala@okaxis")) }
        assertTrue(store.items.isEmpty())
        val persisted = Json.encodeToString(PendingWrite.serializer(), outbox.createExpense("g1", expense("e-ok")))
        assertTrue(Json.parseToJsonElement(persisted).jsonObject["body"] is JsonObject)
    }
}
