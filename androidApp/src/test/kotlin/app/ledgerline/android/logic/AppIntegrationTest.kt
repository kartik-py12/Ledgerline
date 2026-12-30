package app.ledgerline.android.logic

import app.ledgerline.core.Direction
import app.ledgerline.core.Evidence
import app.ledgerline.core.Source
import app.ledgerline.core.TxnFields
import app.ledgerline.core.category.Categories
import app.ledgerline.core.sample.SampleData
import app.ledgerline.hub.AskFrom
import app.ledgerline.hub.HubStatus
import app.ledgerline.hub.HubUiState
import app.ledgerline.hub.InsightCard
import app.ledgerline.sync.MacDto
import app.ledgerline.sync.WatchCodec
import app.ledgerline.sync.WatchMapper
import app.ledgerline.ui.data.AskOutcome
import app.ledgerline.ui.data.InsightKind
import app.ledgerline.ui.screens.shared.GroupPresenter
import app.ledgerline.ui.screens.shared.GroupUiState
import app.ledgerline.ui.screens.today.TodayPresenter
import app.ledgerline.ui.screens.today.TodayUiState
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import app.ledgerline.sync.HubState as WatchHubState
import app.ledgerline.ui.data.HubState as UiHubState

class AppIntegrationTest {
    private val month = SampleData.month()
    private val rig = TestRig(month.book(), month.now)

    @After fun tearDown() = rig.close()

    // ---- one source of truth for the 19 hub states -------------------------------------------------

    @Test fun hubStateMapsAreTotalAndKeepTheWireNames() {
        assertEquals(19, HubUiState.entries.size)
        assertEquals(19, UiHubState.entries.size)
        assertEquals(20, WatchHubState.entries.size) // + unknown, for old watches reading new states
        for (s in HubUiState.entries) {
            assertEquals(s.wire, HubBridge.uiState(s).wire)
            val json = WatchCodec.encode(MacDto.serializer(), MacDto(state = HubBridge.watchState(s))).decodeToString()
            assertTrue("watch wire for ${s.wire}: $json", json.contains("\"state\":\"${s.wire}\""))
        }
        // And back: every state the screens can show comes from exactly one hub state.
        assertEquals(UiHubState.entries.toSet(), HubUiState.entries.map(HubBridge::uiState).toSet())
        // The capability to ask agrees where both sides define it.
        for (s in HubUiState.entries) if (s.canAsk) assertTrue(s.wire, HubBridge.uiState(s).canAnswer)
    }

    @Test fun insightCardsMapKindsConfidenceAndStaleness() {
        val now = 10_000_000_000L
        val fresh = InsightCard("i1", kind = "trend", title = "Food is warm", body = "b", confidence = "high", createdAt = now - 3_600_000, ttlHours = 24)
        val old = fresh.copy(id = "i2", kind = "mystery", confidence = "low", createdAt = now - 30 * 3_600_000L)
        val a = HubBridge.uiInsight(fresh, now)
        val b = HubBridge.uiInsight(old, now)
        assertEquals(InsightKind.TREND, a.kind)
        assertFalse(a.stale)
        assertEquals(InsightKind.TIP, b.kind)
        assertTrue(b.stale)
        assertTrue(HubBridge.uiInsight(fresh.copy(basedOnSeq = 5), now, ledgerSeq = 9).stale)
        val w = HubBridge.watchInsights(listOf(fresh, old), now)
        assertEquals(listOf(false, true), w.cards.map { it.stale })
    }

    // ---- the repository the phone UI reads ---------------------------------------------------------

    @Test fun repositoryServesTheLedgerAndPresentersRenderIt() = runBlocking {
        rig.start()
        val book = month.book()
        assertEquals(book.ledger.transactions().size, rig.repo.transactions().size)
        assertEquals(book.today(month.now).safeToSpendTodayPaise, rig.repo.today().safeToSpendTodayPaise)
        assertEquals(book.canIAfford("Glasses", 4_430_000, month.now).lane, rig.repo.canIAfford("Glasses", 4_430_000).lane)
        assertEquals(book.wishlistPlan(month.now).map { it.wish.id }, rig.repo.wishPlans().map { it.wish.id })
        val t = rig.repo.transactions().first()
        assertEquals(book.ledger.evidenceOf(t.id).map { it.id }.toSet(), rig.repo.evidenceOf(t.id).map { it.id }.toSet())

        val today = TodayPresenter(rig.repo, rig.scope).also { it.start() }
        rig.until("Today renders") { today.state.value is TodayUiState.Content }
        assertEquals(book.today(month.now).safeToSpendTodayPaise, (today.state.value as TodayUiState.Content).safePaise)

        // Unpaired: the screens say so, and an ask fails without touching the network.
        assertEquals(UiHubState.NOT_SET_UP, rig.repo.hub().state)
        assertEquals("Test Mac", rig.repo.hub().macName)
        val out = rig.repo.ask("How is food this month?") { }
        assertTrue(out is AskOutcome.Failed)
    }

    @Test fun repositoryWritesGoThroughTheWriterAndShowUp() = runBlocking {
        rig.start()
        val t = rig.repo.transactions().first { it.direction == Direction.DEBIT && it.categoryId != Categories.HEALTH }
        val v = rig.repo.version.value
        rig.repo.edit(t.id, mapOf(TxnFields.CATEGORY to Categories.HEALTH))
        rig.until("edit visible") { rig.repo.transaction(t.id)?.categoryId == Categories.HEALTH }
        assertTrue(rig.repo.version.value > v)

        val goal = rig.repo.goals().first()
        rig.repo.contribute(goal.id, 50_000)
        rig.until("contribution visible") { rig.repo.goals().first { it.id == goal.id }.savedPaise == goal.savedPaise + 50_000L }

        rig.repo.pauseCapture(30 * 60_000L)
        assertTrue(rig.repo.capture().state.effectiveMode(rig.now) is app.ledgerline.core.CaptureMode.PausedUntil)
        rig.repo.resumeCapture()

        val s = rig.repo.settings()
        rig.repo.updateSettings(s.copy(speakAnswers = false, safetyBufferPaise = 3_000_00))
        assertFalse(rig.env.prefs.speakAnswers)
        rig.until("buffer saved") { rig.repo.inputs().settings.safetyBufferPaise == 3_000_00L }
    }

    @Test fun quickAddFromTheAskBarIsAManualPaymentNoAi() = runBlocking {
        rig.start()
        val before = rig.repo.transactions().size
        val out = rig.repo.ask("₹137 chai") { }
        assertTrue(out is AskOutcome.QuickAdded)
        out as AskOutcome.QuickAdded
        assertEquals(13_700, out.amountPaise)
        rig.until("quick add visible") { rig.repo.transactions().size == before + 1 }
        assertEquals(Source.MANUAL, rig.repo.evidenceOf(out.txnId).single().source)
    }

    @Test fun turnOffMacAiRecordsTheSwitch() = runBlocking {
        rig.start()
        rig.repo.turnOffMacAi()
        rig.until("switch saved") { rig.env.aiOff }
    }

    // ---- sharing: "split this" goes through ShareTransaction + SharingOutbox ------------------------

    @Test fun splitThisSendsAScrubbedExpenseAndLinksThePaymentLocally() = runBlocking {
        rig.start()
        val groups = rig.repo.groups()
        assertEquals(listOf("g1"), groups.map { it.group.id })
        assertTrue(groups.single().group.members.single { it.isMe }.id == SharingMapper.ME)

        val t = rig.repo.transactions().first { it.direction == Direction.DEBIT && it.utr != null && it.vpa != null && it.splitId == null }
        rig.repo.shareToGroup(t.id, "g1")
        rig.until("payment linked to the shared expense") { rig.repo.transaction(t.id)?.splitId != null }

        val (path, body) = rig.server.bodies.single()
        assertEquals("/groups/g1/expenses", path)
        assertTrue(body, body.contains("\"totalPaise\":${t.amountPaise}"))
        assertTrue(body.contains("\"payerMemberId\":\"m_me\""))
        // Nothing that identifies the payment leaves the phone.
        assertFalse("UTR leaked", body.contains(t.utr!!))
        assertFalse("VPA leaked", body.contains(t.vpa!!))
        assertFalse("txn id leaked", body.contains(t.id))
        assertFalse(Regex("\\d{9,}").containsMatchIn(body.replace(Regex("\"totalPaise\":\\d+"), "")))

        // The group now has the expense, with the owner's share, and the payment detail can find it.
        val g = rig.repo.groups().single()
        val e = g.expenses.single()
        assertEquals(rig.repo.transaction(t.id)!!.splitId, e.id)
        assertEquals("the expense id is the per-install one for (payment, group)",
            app.ledgerline.core.split.SplitIds.clientExpenseId(t.id, "g1", "test-install-salt-0123456789"), e.id)
        // A second tap shares nothing twice.
        rig.repo.shareToGroup(t.id, "g1")
        rig.writer.read { }
        assertEquals(1, rig.server.bodies.count { it.first == "/groups/g1/expenses" })
        assertEquals(t.amountPaise, e.paidBy[SharingMapper.ME])
        val myShare = t.amountPaise - 2 * (t.amountPaise / 3) // the fake server gives the owner the remainder
        assertEquals("the others owe the owner their shares", t.amountPaise - myShare, g.summary.balances.getValue(SharingMapper.ME))
    }

    @Test fun settleUpFromTheGroupScreenGoesToTheServer() = runBlocking {
        rig.start()
        val t = rig.repo.transactions().first { it.direction == Direction.DEBIT }
        rig.repo.shareToGroup(t.id, "g1")
        rig.until("expense shared") { rig.repo.groups().single().expenses.isNotEmpty() }
        val p = GroupPresenter(rig.repo, rig.scope, "g1").also { it.start() }
        rig.until("group renders") { p.state.value is GroupUiState.Content }
        val transfer = (p.state.value as GroupUiState.Content).transfers.first { it.toMe }
        rig.repo.recordSettlement("g1", transfer.from, transfer.to, transfer.amountPaise)
        rig.until("settlement sent") { rig.server.bodies.any { it.first == "/groups/g1/settlements" } }
        val body = rig.server.bodies.last().second
        assertTrue(body, body.contains("\"toMemberId\":\"m_me\"")) // "me" goes back to the server's member id
        assertTrue(body.contains("\"method\":\"upi\""))
    }

    @Test fun settleUpHandsTheServersUpiIdToTheOwnersUpiApp() = runBlocking {
        TestRig(month.book(), month.now, ashaPaidFirst = true).use { r ->
            r.start()
            val g = r.repo.groups().single()
            assertEquals("asha.verma@okicici", g.vpas["m_asha"]) // from the server's settle-up link
            assertNull(g.vpas["m_ravi"]) // Ravi shared no UPI id
            var handed: app.ledgerline.ui.data.UpiRequest? = null
            val p = GroupPresenter(r.repo, r.scope, "g1", launchUpi = { handed = it; true }).also { it.start() }
            r.until("group renders") { p.state.value is GroupUiState.Content }
            val owe = (p.state.value as GroupUiState.Content).transfers.single { it.mine }
            p.openSettle(owe)
            p.payWithUpi()
            assertEquals("asha.verma@okicici", handed?.payeeVpa)
            assertEquals(300_00L, handed?.amountPaise)
            assertNull(UpiLink.problem(handed!!.deepLink())) // the link the platform opens passes the app's own check
        }
        assertNull(SharingMapper.payee("https://evil.example/pay?pa=x@y"))
        assertNull(SharingMapper.payee("upi://pay?pa=x@y&evil=1"))
    }

    // ---- watch quick adds, notifications, held asks -------------------------------------------------

    @Test fun newCapturedPaymentsAlertButWatchQuickAddsDoNot() {
        val alerts = PaymentAlerts()
        val book = month.book()
        val cats = Categories.defaults
        fun run(at: Long) = alerts.update(book.ledger.transactions(), book.ledger::evidenceOf, 26_059, book.store.accounts(), cats, at)
        assertTrue(run(month.now).alerts.isEmpty()) // first call only learns what exists

        val t0 = month.now + 60_000
        book.ingest(Evidence("ev_n1", Source.NOTIFICATION, "n_test_1", Direction.DEBIT, 3_000, "INR", "XX1234", "CHAI POINT chai.point@okaxis", "chai.point@okaxis", "412345678999", t0, t0, app = "sbi", parserVersion = "test"))
        val b1 = run(t0 + 1_000)
        val a = b1.alerts.single()
        assertEquals("₹30 · Chai Point", a.title)
        assertTrue(a.text, a.text.endsWith("₹260.59 left today"))
        assertNull(b1.summary)
        assertFalse(a.title.contains("@"))

        // A watch quick add is the owner's own entry: no notification back to the watch.
        val q = app.ledgerline.sync.QuickAddRequest(clientId = "w1", amount = 4_321, createdAt = t0 + 2_000)
        book.ingest(WatchMapper.quickAddEvidence(q, t0 + 2_000))
        assertTrue(run(t0 + 3_000).alerts.isEmpty())

        // A second captured payment within 5 minutes joins a group summary.
        book.ingest(Evidence("ev_n2", Source.NOTIFICATION, "n_test_2", Direction.DEBIT, 5_000, "INR", "XX1234", "AUTO STAND", null, null, t0 + 120_000, t0 + 120_000, app = "sbi", parserVersion = "test"))
        val b2 = run(t0 + 121_000)
        assertEquals(1, b2.alerts.size)
        assertEquals("2 payments · ₹80", b2.summary)
    }

    @Test fun heldAsksKeepSixHoursDedupeAndCap() {
        var now = 0L
        val h = HeldAsks({ now }, max = 2)
        assertTrue(h.add("Can I buy the glasses?", AskFrom.WATCH, null))
        assertTrue(h.add("can i buy the glasses?", AskFrom.PHONE, null)) // same question, kept once
        assertTrue(h.add("How is food?", AskFrom.PHONE, null))
        assertFalse(h.add("Third", AskFrom.PHONE, null))
        assertEquals(2, h.size())
        now = 6 * 3_600_000L
        assertEquals(0, h.size())
        assertNull(h.next())
    }

    @Test fun captureMappingAgreesWithTheCaptureModule() {
        val mod = app.ledgerline.capture.core.CaptureState(pausedUntil = 5_000, quietPackages = setOf("com.PhonePe.app"))
        val core = CaptureMapping.toCore(mod, now = 1_000)
        assertEquals(app.ledgerline.core.CaptureMode.PausedUntil(5_000), core.mode)
        assertFalse(core.isCapturing("com.phonepe.app", 6_000)) // quiet stays quiet after the pause
        assertEquals(app.ledgerline.core.CaptureMode.On, CaptureMapping.toCore(mod, now = 5_000).mode)
    }

    @Test fun askFailuresMapToTheWatchContract() {
        assertEquals(app.ledgerline.sync.AskFailure.MAC_ASLEEP, HubBridge.failure("mac_unreachable"))
        assertEquals(app.ledgerline.sync.AskFailure.AWAY, HubBridge.failure("away_lan_only"))
        assertEquals(app.ledgerline.sync.AskFailure.USAGE_LIMITED, HubBridge.failure("usage_limited"))
        assertTrue(HubBridge.holdable("away_lan_only"))
        assertFalse(HubBridge.holdable("auth_needed"))
        val status = HubBridge.uiStatus(HubStatus.of(HubUiState.BUSY, 0, queue = 2), "Mac", null)
        assertEquals(UiHubState.BUSY, status.state)
        assertEquals(2, status.queueLength)
        assertNotNull(HubBridge.mac(HubStatus.of(HubUiState.USAGE_LIMITED, 0, until = 99), null).until)
    }
}
