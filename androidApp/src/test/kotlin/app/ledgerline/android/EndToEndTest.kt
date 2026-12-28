package app.ledgerline.android

import app.ledgerline.android.logic.HubBridge
import app.ledgerline.android.logic.PaymentAlerts
import app.ledgerline.android.logic.ReplicaMapper
import app.ledgerline.android.logic.TestRig
import app.ledgerline.android.watch.WatchPayloads
import app.ledgerline.core.Account
import app.ledgerline.core.Direction
import app.ledgerline.core.Source
import app.ledgerline.core.goals.Goal
import app.ledgerline.core.store.InMemoryLedgerStore
import app.ledgerline.core.store.LedgerBook
import app.ledgerline.hub.HubStatus
import app.ledgerline.hub.HubUiState
import app.ledgerline.parse.ParsedEvidence
import app.ledgerline.parse.email.EmailMessage
import app.ledgerline.parse.email.EmailParser
import app.ledgerline.parse.notification.NotificationParser
import app.ledgerline.parse.notification.NotificationText
import app.ledgerline.parse.text.TextResult
import app.ledgerline.parse.text.TextTemplateEngine
import app.ledgerline.sync.InsightsDto
import app.ledgerline.sync.RecentDto
import app.ledgerline.sync.WatchCodec
import app.ledgerline.sync.WatchPaths
import app.ledgerline.ui.screens.detail.TxnDetailPresenter
import app.ledgerline.ui.screens.detail.TxnDetailUiState
import app.ledgerline.ui.screens.timeline.TimelinePresenter
import app.ledgerline.ui.screens.timeline.TimelineUiState
import app.ledgerline.ui.screens.today.TodayPresenter
import app.ledgerline.ui.screens.today.TodayUiState
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * One payment, all the way through, with synthetic fixtures: a bank SMS and the bank's alert email
 * for the same ₹150 UPI payment (plus an unrelated ₹4,500 transfer by email) go through the real
 * parsers, the capture sink (LedgerWriter), the matcher, the phone UI presenters, the watch DTOs and
 * the replica sent to the Mac; the replica is checked against the hub worker's own minimiser rules,
 * read from hub-worker/src (so the Kotlin and TypeScript sides cannot drift apart silently).
 */
class EndToEndTest {
    private val t0 = TextTemplateEngine.FIXTURE_SEEN_AT // 2026-12-28 10:45 IST
    private val chaiUtr = "412345678901"
    private val ashaUtr = "412345678905"
    private val sms = "Dear UPI user A/C X1234 debited by 150.0 on date 28Dec26 trf to CHAI WALA Refno $chaiUtr. If not u? call your bank. -SBI"
    private fun alertHtml(amount: String, utr: String, name: String, vpa: String) = """
        <html><body><table><tr><td>Dear Customer,</td></tr>
        <tr><td>Your A/C XXXXX1234 has a debit by transfer of Rs&nbsp;$amount on 28/12/26. Info: UPI/DR/$utr/$name/SBIN/$vpa. Avl Bal Rs 10,000.00</td></tr>
        </table></body></html>
    """.trimIndent()

    private val book = LedgerBook(InMemoryLedgerStore()).also { b ->
        b.upsertAccount(Account("acc_sbi", "SBI Savings", last4 = "1234", aliases = listOf("sbi"), openingBalancePaise = 60_000_00, openingAt = t0 - 30 * 86_400_000L))
        b.store.upsertGoal(Goal("goal_goa", "Goa trip", targetPaise = 15_000_00, savedPaise = 2_000_00))
    }
    private val rig = TestRig(book, t0 + 5 * 60_000L, withSharing = false)

    @After fun tearDown() = rig.close()

    private fun parsed(r: TextResult): List<ParsedEvidence> = (r as? TextResult.Matched)?.items ?: throw AssertionError("not parsed: $r")

    @Test fun captureToLedgerToUiToWatchToMacReplica() = runBlocking {
        rig.start()
        val baseline = PaymentAlerts().also { it.update(emptyList(), { emptyList() }, 0, emptyList(), emptyList(), rig.now) }

        // 1. Capture: what the notification listener and the Gmail worker hand to the EvidenceSink.
        val fromSms = parsed(NotificationParser().parse(NotificationText("com.samsung.android.messaging", "AD-SBIUPI", sms, postedAt = t0)))
        val fromMail = parsed(EmailParser().parse(EmailMessage("m-chai", "SBI Alerts <alerts@sbi.co.in>", "Transaction alert", bodyHtml = alertHtml("150.00", chaiUtr, "CHAI WALA", "chai.wala@okaxis"), internalDate = t0 + 90_000)))
        val transfer = parsed(EmailParser().parse(EmailMessage("m-asha", "SBI Alerts <alerts@sbi.co.in>", "Transaction alert", bodyHtml = alertHtml("4,500.00", ashaUtr, "ASHA VERMA", "asha.verma@oksbi"), internalDate = t0 + 120_000)))
        (fromSms + fromMail + transfer + fromSms /* re-delivered SMS */).forEach { assertTrue(rig.writer.submit(it)) }

        // 2. Ledger: the SMS and the email are one payment, locked by the shared UTR.
        rig.until("both payments in the ledger") { rig.writer.stats.value.received == 4L }
        rig.controller.refresh()
        rig.repo.reload()
        val txns = rig.repo.transactions()
        assertEquals(2, txns.size)
        val chai = txns.single { it.amountPaise == 150_00L }
        assertEquals(Direction.DEBIT, chai.direction)
        assertEquals(chaiUtr, chai.utr)
        assertEquals(setOf(Source.NOTIFICATION, Source.GMAIL), rig.repo.evidenceOf(chai.id).map { it.source }.toSet())
        assertEquals(1.0, chai.confidence, 1e-9)
        assertEquals("acc_sbi", chai.accountId)
        assertEquals(1L, rig.writer.stats.value.duplicates)

        // 3. Phone UI: Today, Timeline and the payment's detail render the captured data.
        val today = TodayPresenter(rig.repo, rig.scope).also { it.start() }
        val timeline = TimelinePresenter(rig.repo, rig.scope).also { it.start() }
        val detail = TxnDetailPresenter(rig.repo, rig.scope, chai.id).also { it.start() }
        rig.until("screens render") { today.state.value is TodayUiState.Content && timeline.state.value is TimelineUiState.Content && detail.state.value is TxnDetailUiState.Content }
        assertTrue((today.state.value as TodayUiState.Content).spentPaise >= 150_00)
        val d = detail.state.value as TxnDetailUiState.Content
        assertTrue(d.facts.any { it.label == "UTR" && it.value == chaiUtr }) // the owner's own phone may show it
        assertTrue(d.facts.single { it.label == "Confidence" }.value, d.facts.single { it.label == "Confidence" }.value.contains("locked by UTR"))
        assertEquals(2, d.evidence.size)

        // 4. Watch: the DataItems carry amounts and names, never the UTR, the VPA or the account number.
        val mac = HubBridge.mac(HubStatus.of(HubUiState.CONNECTED_LAN, rig.now), null)
        val items = rig.writer.read { WatchPayloads.all(it, rig.capture.state(rig.now), mac, InsightsDto(asOf = rig.now), rig.now) }
        val recent = WatchCodec.decode(RecentDto.serializer(), items.getValue(WatchPaths.RECENT))
        assertEquals(listOf(4_500_00L, 150_00L).sorted(), recent.items.map { it.amount }.sorted())
        val watchBytes = items.values.joinToString("\n") { it.decodeToString() }
        for (secret in listOf(chaiUtr, ashaUtr, "chai.wala@okaxis", "asha.verma@oksbi", "X1234", "XXXXX1234")) assertFalse("watch payload leaks $secret", watchBytes.contains(secret))
        // ...and the new-payment notification that Wear OS bridges says it plainly.
        val batch = baseline.update(rig.repo.transactions(), rig.repo::evidenceOf, rig.repo.today().leftTodayPaise, rig.repo.accounts(), rig.repo.categories(), rig.now)
        assertEquals(setOf("₹150 · Chai Wala", "₹4,500 · Asha Verma"), batch.alerts.map { it.title }.toSet())
        assertEquals("2 payments · ₹4,650", batch.summary)

        // 5. Mac replica: passes the hub worker's own minimiser rules.
        val rules = WorkerRules.load()
        val replica = rig.writer.read { ReplicaMapper(ByteArray(32) { 9 }).map(it, rig.now) }.snapshot
        val docs = replica.entities().values.flatMap { it.values } + listOfNotNull(replica.planJson())
        val everything = docs.joinToString("\n")
        for (secret in listOf(chaiUtr, ashaUtr, "chai.wala", "asha.verma@", "1234", chai.id)) assertFalse("replica leaks $secret", everything.contains(secret))
        val keys = mutableListOf<String>(); val texts = mutableListOf<String>()
        fun walk(e: JsonElement, key: String?) {
            when (e) {
                is JsonObject -> e.forEach { (k, v) -> keys += k; walk(v, k) }
                is JsonArray -> e.forEach { walk(it, key) }
                is JsonPrimitive -> if (e.isString && key?.endsWith("id", ignoreCase = true) != true) texts += e.content // ids are opaque keyed hashes
            }
        }
        docs.forEach { walk(it, null) }
        assertTrue("the replica has transactions", replica.transactions.size == 2)
        assertEquals(emptyList<String>(), keys.filter { it in rules.forbiddenKeys })
        for (t in texts) for ((name, re) in rules.patterns) assertFalse("$name matches replica text '$t'", re.containsMatchIn(t))
        assertTrue(replica.transactions.any { it.merchant == "Chai Wala" })
    }

    /** The worker's rules (hub-worker/src/replica/schema.ts FORBIDDEN_KEYS, util/text.ts *_RE), read from the source. */
    private class WorkerRules(val forbiddenKeys: Set<String>, val patterns: Map<String, Regex>) {
        companion object {
            fun load(): WorkerRules {
                val root = generateSequence(File("").absoluteFile) { it.parentFile }.firstOrNull { File(it, "hub-worker/src/util/text.ts").isFile }
                    ?: throw AssertionError("hub-worker sources not found above ${File("").absolutePath}")
                val text = File(root, "hub-worker/src/util/text.ts").readText()
                val patterns = Regex("""export const (VPA_RE|LONG_DIGITS_RE|MASKED_ACCOUNT_RE) = /(.+)/([a-z]*);""").findAll(text).associate { m ->
                    val flags = if ('i' in m.groupValues[3]) setOf(RegexOption.IGNORE_CASE) else emptySet()
                    m.groupValues[1] to Regex(m.groupValues[2], flags)
                }
                check(patterns.size == 3) { "worker patterns changed: ${patterns.keys}" }
                val schema = File(root, "hub-worker/src/replica/schema.ts").readText()
                val block = schema.substringAfter("export const FORBIDDEN_KEYS = new Set([").substringBefore("]);")
                val keys = Regex("\"([^\"]+)\"").findAll(block).map { it.groupValues[1] }.toSet()
                check("utr" in keys && "vpa" in keys) { "worker FORBIDDEN_KEYS changed" }
                return WorkerRules(keys, patterns)
            }
        }
    }
}
