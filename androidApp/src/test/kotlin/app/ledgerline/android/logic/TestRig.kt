package app.ledgerline.android.logic

import app.ledgerline.core.CaptureMode
import app.ledgerline.core.CaptureState
import app.ledgerline.core.store.LedgerBook
import app.ledgerline.hub.HubSettings
import app.ledgerline.hub.LedgerlineHubClient
import app.ledgerline.hub.MemoryCredentialStore
import app.ledgerline.hub.replica.MemoryReplicaStateStore
import app.ledgerline.net.MemoryOutboxStore
import app.ledgerline.net.MemorySharingTokenStore
import app.ledgerline.net.SharingClient
import app.ledgerline.net.SharingOutbox
import app.ledgerline.net.SharingTokens
import app.ledgerline.parse.health.HealthState
import app.ledgerline.ui.data.Permission
import app.ledgerline.ui.data.PermissionStatus
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/** In-memory capture switch for tests (the app's is the capture module's SharedPreferences store). */
class FakeCapture(var clock: () -> Long) : CaptureControl {
    private var pausedUntil: Long? = null
    val quiet = mutableSetOf<String>()
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    override fun state(now: Long) = CaptureState(mode = pausedUntil?.takeIf { now < it }?.let { CaptureMode.PausedUntil(it) } ?: CaptureMode.On, quietApps = quiet.toSet())
    override fun health() = HealthState()
    override fun pause(minutes: Int) { pausedUntil = clock() + minutes * 60_000L; listeners.forEach { it() } }
    override fun resume() { pausedUntil = null; listeners.forEach { it() } }
    override fun setQuiet(app: String, quiet: Boolean) { if (quiet) this.quiet += app else this.quiet -= app; listeners.forEach { it() } }
    override fun onChange(listener: () -> Unit) { listeners += listener }
}

class FakeEnv : PhoneEnv {
    var prefs = PhonePrefs()
    var aiOff = false
    var perms = Permission.entries.map { PermissionStatus(it, granted = it != Permission.GMAIL) }
    override fun permissions() = perms
    override fun prefs() = prefs
    override fun savePrefs(p: PhonePrefs) { prefs = p }
    override fun watchConnected() = true
    override fun macName() = "Test Mac"
    override fun setMacAiOff(off: Boolean) { aiOff = off }
}

/**
 * A tiny stand-in for the sharing server: one group "g1" (owner m_me, Asha m_asha, Ravi m_ravi),
 * expenses and settlements kept in memory, every request body recorded.
 */
class FakeSharingServer(ashaPaidFirst: Boolean = false) {
    val bodies = CopyOnWriteArrayList<Pair<String, String>>() // path to body of each write
    private val expenses = CopyOnWriteArrayList<String>().also {
        // Asha paid ₹900 for groceries, split three ways: the owner owes her ₹300.
        if (ashaPaidFirst) it += """{"id":"e0","groupId":"g1","payerMemberId":"m_asha","totalPaise":90000,"description":"Groceries","date":"2026-12-27","splitType":"equal",
            "shares":[{"memberId":"m_me","sharePaise":30000},{"memberId":"m_asha","sharePaise":30000},{"memberId":"m_ravi","sharePaise":30000}]}"""
    }
    private val settlements = CopyOnWriteArrayList<String>()
    private val group = """{"id":"g1","name":"Flat","myMemberId":"m_me","members":[
        {"id":"m_me","displayName":"Kay Test","position":0},
        {"id":"m_asha","displayName":"Asha Verma","position":1,"upiAvailable":true},
        {"id":"m_ravi","displayName":"Ravi Nair","position":2}]}"""

    /** Requests that asked for changes after a cursor other than 0 (the phone's incremental syncs). */
    val incremental = CopyOnWriteArrayList<String>()

    private fun changed(rows: List<String>, after: String?): String {
        val from = after?.toLong() ?: 0L
        if (from > 0) incremental += after!!
        return rows.withIndex().filter { it.index + 1 > from }.joinToString(",", "[", "]") { (i, r) -> r.trimEnd().removeSuffix("}") + ",\"changeSeq\":${i + 1}}" }
    }

    val engine = MockEngine { req ->
        val path = req.url.encodedPath
        val body = (req.body as? TextContent)?.text ?: ""
        fun ok(s: String, code: HttpStatusCode = HttpStatusCode.OK) = respond(s, code, headersOf(HttpHeaders.ContentType, "application/json"))
        when {
            req.method == HttpMethod.Get && path == "/groups" -> ok("""[{"id":"g1","name":"Flat","memberCount":3,"myMemberId":"m_me"}]""")
            req.method == HttpMethod.Get && path == "/groups/g1" -> ok(group)
            // Rows carry changeSeq = their position + 1; changedAfter skips what the phone has seen.
            req.method == HttpMethod.Get && path == "/groups/g1/expenses" -> ok(changed(expenses, req.url.parameters["changedAfter"]))
            req.method == HttpMethod.Get && path == "/groups/g1/settlements" -> ok(changed(settlements, req.url.parameters["changedAfter"]))
            req.method == HttpMethod.Get && path == "/groups/g1/settle-up" -> {
                val to = req.url.parameters["toMemberId"]
                val amount = req.url.parameters["amountPaise"]?.toLong() ?: 0
                if (to != "m_asha") ok("""{"statusCode":409,"code":"upi_unavailable","message":"no UPI id"}""", HttpStatusCode.Conflict)
                else ok("""{"upiUrl":"upi://pay?pa=asha.verma%40okicici&pn=Asha%20Verma&am=${amount / 100}.${(amount % 100).toString().padStart(2, '0')}&cu=INR&tn=Flat","fromMemberId":"m_me","toMemberId":"m_asha","payeeName":"Asha Verma","amountPaise":$amount}""")
            }
            req.method == HttpMethod.Post && path == "/groups/g1/expenses" -> {
                bodies += path to body
                val o = kotlinx.serialization.json.Json.parseToJsonElement(body).let { it as kotlinx.serialization.json.JsonObject }
                fun s(k: String) = o[k].toString()
                val total = o["totalPaise"].toString().toLong()
                val share = total / 3
                val view = """{"id":${s("id")},"groupId":"g1","payerMemberId":${s("payerMemberId")},"totalPaise":$total,"description":${s("description")},"date":${s("date")},"splitType":"equal",
                    "shares":[{"memberId":"m_me","sharePaise":${total - 2 * share}},{"memberId":"m_asha","sharePaise":$share},{"memberId":"m_ravi","sharePaise":$share}]}"""
                expenses += view
                ok(view, HttpStatusCode.Created)
            }
            req.method == HttpMethod.Post && path == "/groups/g1/settlements" -> {
                bodies += path to body
                val o = kotlinx.serialization.json.Json.parseToJsonElement(body).let { it as kotlinx.serialization.json.JsonObject }
                val view = """{"id":${o["id"]},"groupId":"g1","fromMemberId":${o["fromMemberId"]},"toMemberId":${o["toMemberId"]},"amountPaise":${o["amountPaise"]},"method":${o["method"]},"date":"2026-12-28"}"""
                settlements += view
                ok(view, HttpStatusCode.Created)
            }
            else -> ok("""{"statusCode":404,"code":"not_found","message":"no route"}""", HttpStatusCode.NotFound)
        }
    }
}

/** The app's object graph without Android: real writer, controller, hub client (unpaired), repository and sharing bridge. */
class TestRig(book: LedgerBook, var now: Long, withSharing: Boolean = true, ashaPaidFirst: Boolean = false, macAi: MacAiSwitch = MacAiSwitch { null }, openBook: (() -> LedgerBook)? = null) : AutoCloseable {
    private val exec = Executors.newSingleThreadExecutor()
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val writer = LedgerWriter(openBook ?: { book }, scope, exec.asCoroutineDispatcher())
    val puts = CopyOnWriteArrayList<Pair<String, ByteArray>>()
    val capture = FakeCapture { now }
    val env = FakeEnv()
    val hub = LedgerlineHubClient(scope, MemoryCredentialStore(), MemoryReplicaStateStore(), settings = { HubSettings() }, now = { now })
    val alerts = CopyOnWriteArrayList<PaymentAlerts.Batch>()
    val controller = AppController(scope, writer, hub, ReplicaMapper(ByteArray(32) { 3 }), { p, b -> puts += p to b }, capture, now = { now }, debounceMs = 0, onPayments = { alerts += it })
    val server = FakeSharingServer(ashaPaidFirst)
    private val client = if (withSharing) SharingClient("https://sharing.test", server.engine, MemorySharingTokenStore(SharingTokens("acc", Long.MAX_VALUE, "ref", "u1")), now = { now }) else null
    private var ids = 0
    val outbox = client?.let { SharingOutbox(it, MemoryOutboxStore(), { now }) { "id-${++ids}" } }
    val sharing = SharingBridge(client, outbox, newId = { "exp-${++ids}" }, installSalt = { "test-install-salt-0123456789" })
    var forgetPending = false
    val repo = AppLedgerRepository(scope, writer, controller, capture, sharing, env, macAi = macAi, clock = { now }, forgetPending = { forgetPending })

    suspend fun start() {
        controller.start()
        repo.start()
        writer.read { } // the book is open
        controller.refresh()
        repo.reload()
        sharing.refresh()
    }

    /** Polls until [cond] holds (writes are queued on the writer thread). */
    suspend fun until(what: String, cond: () -> Boolean) {
        try { withTimeout(3_000) { while (!cond()) delay(10) } } catch (e: Exception) { throw AssertionError("timed out waiting for: $what") }
    }

    override fun close() { scope.cancel(); exec.shutdownNow() }
}
