package app.ledgerline.sync

import app.ledgerline.core.CaptureMode
import app.ledgerline.core.CaptureState
import app.ledgerline.core.Direction
import app.ledgerline.core.IngestResult
import app.ledgerline.core.Source
import app.ledgerline.core.TxnFields
import app.ledgerline.core.TxnStatus
import app.ledgerline.core.category.Categories
import app.ledgerline.core.goals.Lane
import app.ledgerline.core.sample.SampleData
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WatchMapperTest {
    private val month = SampleData.month()
    private val book = month.book()
    private val now = month.now

    @Test
    fun todayCarriesTheMoneyModelFigures() {
        val view = book.today(now)
        val dto = WatchMapper.today(view, month.captureState, now, MacDto(HubState.CONNECTED_LAN), needsReview = 2)
        assertEquals(view.date.toString(), dto.date)
        assertEquals(view.safeToSpendTodayPaise, dto.safeToSpend)
        assertEquals(view.spentTodayPaise, dto.spent)
        assertEquals(view.leftTodayPaise, dto.left)
        assertEquals(dto.safeToSpend - dto.spent, dto.left)
        assertEquals(view.saveTodayPaise, dto.saveToday)
        assertEquals(view.savedTodayPaise, dto.savedToday)
        assertEquals(view.streakDays, dto.streak)
        assertEquals(view.wins.firstOrNull()?.message, dto.smallWin)
        assertEquals(view.daysLeft, dto.daysLeft)
        assertEquals(HubState.CONNECTED_LAN, dto.macState.state)
        assertEquals(2, dto.needsReview)
        assertEquals(now, dto.asOf)
        view.nextIncome?.let { assertTrue(dto.nextIncome!!.startsWith(it.name)) }
        // And it survives the wire.
        assertEquals(dto, WatchCodec.decode(TodayDto.serializer(), WatchCodec.encodeToday(dto)))
    }

    @Test
    fun captureStateUsesTheEffectiveMode() {
        assertEquals(CaptureDto(WatchCaptureMode.ON), WatchMapper.capture(CaptureState(), now))
        val paused = CaptureState(CaptureMode.PausedUntil(now + 60_000))
        assertEquals(CaptureDto(WatchCaptureMode.PAUSED, now + 60_000), WatchMapper.capture(paused, now))
        assertEquals(CaptureDto(WatchCaptureMode.ON), WatchMapper.capture(paused, now + 60_000), "an expired pause reads as on")
        assertEquals(CaptureDto(WatchCaptureMode.OFF), WatchMapper.capture(CaptureState(CaptureMode.Off), now))
    }

    @Test
    fun recentIsNewestTenWithNamesAndStatus() {
        val txns = book.ledger.transactions()
        val dto = WatchMapper.recent(txns, now, book.moneyInputs().categories, book.store.accounts())
        assertEquals(10, dto.items.size)
        assertEquals(dto.items.sortedByDescending { it.time }, dto.items)
        val newest = txns.maxBy { it.occurredAt }
        assertEquals(newest.occurredAt, dto.items.first().time)
        assertTrue(dto.items.all { it.direction != WatchDirection.UNKNOWN && it.status != WatchTxnStatus.UNKNOWN })
        assertTrue(dto.items.any { it.account != null }, "account names resolved")
        assertTrue(dto.items.filter { it.category != null }.all { it.categoryName != null })
        assertTrue(WatchCodec.encodeRecent(dto).size < 8_192)
    }

    @Test
    fun recentMarksWatchRowsAndFailedStatus() {
        val txns = book.ledger.transactions()
        val failed = txns.firstOrNull { it.status == TxnStatus.FAILED }
        val ids = setOf(txns.maxBy { it.occurredAt }.id)
        val dto = WatchMapper.recent(txns, now, watchTxnIds = ids, limit = txns.size)
        assertTrue(dto.items.first().fromWatch)
        assertEquals(1, dto.items.count { it.fromWatch })
        if (failed != null) assertEquals(WatchTxnStatus.FAILED, dto.items.first { it.id == failed.id }.status)
    }

    @Test
    fun txnMapsDirectionAndTrimsLongNames() {
        val t = book.ledger.transactions().first().copy(counterparty = "A".repeat(100), direction = Direction.CREDIT, categoryId = Categories.FOOD)
        val d = WatchMapper.txn(t)
        assertEquals(40, d.counterparty!!.length)
        assertEquals(WatchDirection.CREDIT, d.direction)
        assertEquals("🍜", d.emoji)
    }

    @Test
    fun goalsAndWishesFollowThePlanner() {
        val plans = book.wishlistPlan(now)
        val dto = WatchMapper.goals(book.store.goals(), plans, month.today, now)
        assertEquals(book.store.goals().count { !it.archived }, dto.goals.size)
        assertEquals(minOf(5, plans.size), dto.wishes.size)
        // Buy now first, then Plan, then Someday; the planner's order within a lane (WatchGoalsOrderTest).
        val rank = mapOf(Lane.BUY_NOW to 0, Lane.PLAN to 1, Lane.SOMEDAY to 2)
        dto.wishes.zip(plans.sortedBy { rank.getValue(it.answer.lane) }).forEach { (w, p) ->
            assertEquals(p.wish.id, w.id)
            assertEquals(WatchMapper.lane(p.answer.lane), w.lane)
            assertEquals(p.answer.reason, w.reason)
            if (p.answer.lane == Lane.PLAN) {
                assertNotNull(w.dailySetAside)
                assertNotNull(w.readyBy)
            }
        }
        dto.goals.forEach { g -> assertTrue(g.percent in 0..100) }
        assertTrue(dto.goals.zipWithNext().all { (a, b) ->
            val ga = book.store.goals().first { it.id == a.id }
            val gb = book.store.goals().first { it.id == b.id }
            ga.priority <= gb.priority
        })
        assertEquals(dto, WatchCodec.decode(GoalsDto.serializer(), WatchCodec.encodeGoals(dto)))
    }

    @Test
    fun affordAnswerMapsEveryField() {
        val a = book.canIAfford("Earbuds", 2_499_00, now)
        val r = WatchMapper.afford(a, "req-1", now)
        assertEquals("req-1", r.requestId)
        assertEquals(a.itemName, r.item)
        assertEquals(a.pricePaise, r.price)
        assertEquals(WatchMapper.lane(a.lane), r.lane)
        assertEquals(a.reason, r.reason)
        assertEquals(a.safeToSpendBeforePaise, r.safeBefore)
        assertEquals(a.safeToSpendAfterPaise, r.safeAfter)
        assertEquals(a.shortfallPaise, r.shortfall)
        assertEquals(a.readyBy?.toString(), r.readyBy)
        assertTrue(r.ok)
    }

    @Test
    fun accountChoicesPutTheDefaultFirstWithShortNames() {
        val accounts = book.store.accounts()
        val choices = WatchMapper.accountChoices(accounts, defaultAccountId = SampleData.SBI)
        assertEquals(SampleData.SBI, choices.first().id)
        assertTrue(choices.all { it.name.length in 2..10 })
        assertEquals("SBI", choices.first().name)
        val dto = WatchMapper.today(book.today(now), month.captureState, now, accounts = accounts, defaultAccountId = SampleData.SLICE)
        assertEquals(SampleData.SLICE, dto.accounts.first().id)
        assertTrue(WatchMapper.accountChoices(accounts.map { it.copy(archived = true) }).isEmpty())
    }

    // ---- quick add ---------------------------------------------------------------------------

    private val req = QuickAddRequest(clientId = "w-7f3a", amount = 120_00, category = Categories.FOOD, account = SampleData.SLICE, note = "Chai", createdAt = SampleData.NOW + 60_000)

    @Test
    fun quickAddValidation() {
        assertNull(WatchMapper.validate(req))
        assertNotNull(WatchMapper.validate(req.copy(clientId = " ")))
        assertNotNull(WatchMapper.validate(req.copy(amount = 0)))
        assertNotNull(WatchMapper.validate(req.copy(amount = -5)))
        assertNotNull(WatchMapper.validate(req.copy(amount = WatchMapper.QUICK_ADD_MAX_PAISE + 1)))
        assertNotNull(WatchMapper.validate(req.copy(direction = WatchDirection.UNKNOWN)))
        assertNotNull(WatchMapper.validate(req.copy(createdAt = 0)))
        assertNotNull(WatchMapper.validate(req.copy(note = "n".repeat(141))))
        assertNotNull(WatchMapper.validate(req, knownAccounts = setOf("acc_sbi")))
        assertNotNull(WatchMapper.validate(req, knownCategories = setOf("cat_rent")))
        assertNull(WatchMapper.validate(req, knownAccounts = setOf(SampleData.SLICE), knownCategories = setOf(Categories.FOOD)))
        assertFailsWith<IllegalArgumentException> { WatchMapper.quickAddEvidence(req.copy(amount = 0), now) }
    }

    @Test
    fun quickAddBecomesManualEvidenceAndRetriesAreDuplicates() {
        val e = WatchMapper.quickAddEvidence(req, now = req.createdAt + 5_000)
        assertEquals(Source.MANUAL, e.source)
        assertEquals("watch:w-7f3a", e.sourceRef)
        assertEquals(Direction.DEBIT, e.direction)
        assertEquals(120_00, e.amountPaise)
        assertEquals("Chai", e.counterpartyRaw)
        assertTrue(WatchMapper.isWatchEvidence(e))

        val fresh = month.book()
        val first = fresh.ingest(e)
        assertIs<IngestResult.Created>(first)
        val again = fresh.ingest(WatchMapper.quickAddEvidence(req, now = req.createdAt + 90_000))
        assertIs<IngestResult.Duplicate>(again, "a retried send must not double count")

        val txn = fresh.edit(first.txnId, WatchMapper.quickAddEdits(req))
        assertEquals(Categories.FOOD, txn.categoryId)
        assertEquals(SampleData.SLICE, txn.accountId)
        val todayAfter = fresh.today(req.createdAt + 1)
        val todayBefore = month.book().today(req.createdAt + 1)
        assertEquals(todayBefore.spentTodayPaise + 120_00, todayAfter.spentTodayPaise)
    }

    @Test
    fun quickAddCreditAndEdits() {
        val credit = WatchMapper.quickAddEvidence(req.copy(direction = WatchDirection.CREDIT, note = "  "), now)
        assertEquals(Direction.CREDIT, credit.direction)
        assertNull(credit.counterpartyRaw)
        assertEquals(mapOf(TxnFields.CATEGORY to Categories.FOOD, TxnFields.ACCOUNT to SampleData.SLICE), WatchMapper.quickAddEdits(req))
        assertEquals(emptyMap(), WatchMapper.quickAddEdits(req.copy(category = null, account = null)))
    }

    // ---- notification contract ---------------------------------------------------------------

    @Test
    fun categoriseChoicesPutSuggestionsFirstAndMapBack() {
        val choices = PaymentNotificationContract.categoryChoices(suggested = listOf(Categories.GROCERIES, Categories.INCOME, "cat_nope"))
        assertEquals(PaymentNotificationContract.MAX_CHOICES, choices.size)
        assertEquals(Categories.GROCERIES, choices.first().categoryId, "suggested spend category first")
        assertTrue(choices.none { it.categoryId == Categories.INCOME }, "only spend categories")
        assertEquals(choices.size, choices.map { it.categoryId }.toSet().size)
        assertEquals(Categories.GROCERIES, PaymentNotificationContract.categoryIdForChoice(choices.first().label, choices))
        assertEquals(Categories.GROCERIES, PaymentNotificationContract.categoryIdForChoice("groceries", choices))
        assertNull(PaymentNotificationContract.categoryIdForChoice("Rocket fuel", choices))
        assertNull(PaymentNotificationContract.categoryIdForChoice(null, choices))
    }

    @Test
    fun paymentNotificationText() {
        val c = PaymentNotificationContract
        assertEquals("₹30 · Chai Point Corner", c.title(30_00, " Chai Point Corner "))
        assertEquals("₹12.50", c.title(12_50, null))
        assertEquals("Slice · ₹260.59 left today", c.text("Slice", 260_59))
        assertEquals("₹62 over today", c.text(null, -62_00))
        assertTrue(c.vibration(-1).size > c.vibration(1).size, "over allowance buzzes twice")
        assertEquals("3 payments · ₹180", c.groupSummary(3, 180_00))
        assertEquals("1 payment · ₹5", c.groupSummary(1, 5_00))
        assertTrue(c.joinsGroup(1_000, 1_000 + c.GROUP_WINDOW_MS))
        assertTrue(!c.joinsGroup(1_000, 1_001 + c.GROUP_WINDOW_MS))
        assertTrue(!c.joinsGroup(null, 5))
    }
}
