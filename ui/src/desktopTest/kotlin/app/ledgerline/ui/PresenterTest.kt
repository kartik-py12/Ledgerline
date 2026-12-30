package app.ledgerline.ui

import app.ledgerline.core.Direction
import app.ledgerline.core.Evidence
import app.ledgerline.core.Source
import app.ledgerline.core.goals.Lane
import app.ledgerline.core.sample.SampleData
import app.ledgerline.ui.data.FakeRepository
import app.ledgerline.ui.data.HubState
import app.ledgerline.ui.data.HubStatus
import app.ledgerline.ui.data.Permission
import app.ledgerline.ui.data.PermissionStatus
import app.ledgerline.ui.data.UpiRequest
import app.ledgerline.ui.screens.accounts.AccountsPresenter
import app.ledgerline.ui.screens.accounts.AccountsUiState
import app.ledgerline.ui.screens.capture.CapturePresenter
import app.ledgerline.ui.screens.capture.CaptureUiState
import app.ledgerline.ui.screens.capture.PauseChoice
import app.ledgerline.ui.screens.detail.TxnDetailPresenter
import app.ledgerline.ui.screens.detail.TxnDetailUiState
import app.ledgerline.ui.screens.goals.GoalsPresenter
import app.ledgerline.ui.screens.goals.GoalsUiState
import app.ledgerline.ui.screens.insights.InsightsPresenter
import app.ledgerline.ui.screens.insights.InsightsUiState
import app.ledgerline.ui.screens.insights.MacSection
import app.ledgerline.ui.screens.insights.Period
import app.ledgerline.ui.screens.settings.SettingsPresenter
import app.ledgerline.ui.screens.settings.SettingsSheet
import app.ledgerline.ui.screens.shared.GroupPresenter
import app.ledgerline.ui.screens.shared.GroupUiState
import app.ledgerline.ui.screens.shared.SettlePhase
import app.ledgerline.ui.screens.shared.SharedPresenter
import app.ledgerline.ui.screens.shared.SharedUiState
import app.ledgerline.ui.screens.timeline.TimelineFilter
import app.ledgerline.ui.screens.timeline.TimelineItem
import app.ledgerline.ui.screens.timeline.TimelinePresenter
import app.ledgerline.ui.screens.timeline.TimelineUiState
import app.ledgerline.ui.screens.today.TodayPresenter
import app.ledgerline.ui.screens.today.TodaySheet
import app.ledgerline.ui.screens.today.TodayUiState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private val scope = CoroutineScope(Dispatchers.Unconfined)

private fun debit(minAfterNow: Int, rupees: Long, name: String, vpa: String? = null, source: Source = Source.ACCESSIBILITY): Evidence {
    val at = SampleData.NOW + minAfterNow * 60_000L
    return Evidence("t-$name-$at-$source", source, "test:$name:$at:$source", Direction.DEBIT, rupees * 100, "INR", null, name, vpa, null, at, at, app = "slice", parserVersion = "test")
}

class TodayPresenterTest {
    @Test fun contentMatchesTheMoneyModel() {
        val r = FakeRepository()
        val s = assertIs<TodayUiState.Content>(TodayPresenter(r, scope).also { it.refresh() }.state.value)
        val t = r.today()
        assertEquals(t.safeToSpendTodayPaise, s.safePaise)
        assertEquals(t.spentTodayPaise, s.spentPaise)
        assertEquals(t.streakDays, s.streakDays)
        assertTrue(s.rows.isNotEmpty(), "today has payments")
        assertTrue(s.notes.size <= 2)
        assertEquals("SUNDAY 20 DECEMBER", s.header.dateCaps)
        // The how-we-got table ends at the hero number.
        assertEquals(s.safePaise, s.howWeGot.last().paise)
    }

    @Test fun startsLoadingThenFollowsTheRepository() = runTest {
        val r = FakeRepository()
        val p = TodayPresenter(r, CoroutineScope(UnconfinedTestDispatcher(testScheduler)))
        assertEquals(TodayUiState.Loading, p.state.value)
        p.start()
        assertIs<TodayUiState.Content>(p.state.value)
        r.pauseCapture(60 * 60_000L)
        assertNotNull((p.state.value as TodayUiState.Content).header.paused, "a pause shows up without a manual refresh")
    }

    @Test fun newPaymentRaisesAnArrivalAndMovesOnlySpent() {
        val r = FakeRepository()
        val p = TodayPresenter(r, scope).also { it.refresh() }
        val before = p.state.value as TodayUiState.Content
        r.setNow(SampleData.NOW + 60_000)
        r.simulateIncoming(debit(1, 30, "Chai Point Corner", "chai.corner@okaxis"))
        p.refresh()
        val after = p.state.value as TodayUiState.Content
        assertEquals(before.safePaise, after.safePaise, "the hero never moves during the day")
        assertEquals(before.spentPaise + 30_00, after.spentPaise)
        val arrival = assertNotNull(after.arrival)
        assertTrue(arrival.note.startsWith("₹30 at Chai Point Corner"), arrival.note)
        p.dismissArrival()
        assertNull((p.state.value as TodayUiState.Content).arrival)
    }

    @Test fun overspendGivesTomorrowsRoom() {
        val r = FakeRepository()
        val p = TodayPresenter(r, scope).also { it.refresh() }
        r.setNow(SampleData.NOW + 60_000)
        r.simulateIncoming(debit(1, 350, "Swiggy", "swiggy.sample@ybl"))
        p.refresh()
        val s = p.state.value as TodayUiState.Content
        assertTrue(s.overspent)
        assertNotNull(s.tomorrowRoomPaise)
        assertTrue(s.arrival!!.note.contains("over today"))
    }

    @Test fun emptyLedgerWithoutIncomeAsksForIncome() {
        assertIs<TodayUiState.Empty>(TodayPresenter(FakeRepository(empty = true), scope).also { it.refresh() }.state.value)
    }

    @Test fun degradedSourceShowsInTheHeader() {
        val r = FakeRepository()
        r.setPermissions(Permission.entries.map { PermissionStatus(it, it != Permission.NOTIFICATIONS) })
        val s = TodayPresenter(r, scope).also { it.refresh() }.state.value as TodayUiState.Content
        assertEquals("Notifications", s.header.degradedSource)
        assertEquals("Notifications off", s.header.capture.text)
    }

    @Test fun aThrowingRepositoryBecomesAnErrorState() {
        val broken = object : app.ledgerline.ui.data.LedgerRepository by FakeRepository() {
            override fun today() = error("database is locked")
        }
        assertIs<TodayUiState.Error>(TodayPresenter(broken, scope).also { it.refresh() }.state.value)
    }

    @Test fun sheetsOpenAndClose() {
        val p = TodayPresenter(FakeRepository(), scope).also { it.refresh() }
        p.openSheet(TodaySheet.HowWeGot)
        assertEquals(TodaySheet.HowWeGot, (p.state.value as TodayUiState.Content).sheet)
        p.openSheet(TodaySheet.None)
        assertEquals(TodaySheet.None, (p.state.value as TodayUiState.Content).sheet)
    }
}

class TimelinePresenterTest {
    @Test fun aMoveBetweenOwnAccountsIsOneRow() {
        val r = FakeRepository()
        val at = SampleData.NOW + 60_000L
        fun leg(id: String, d: Direction, app: String, source: Source, hint: String) =
            Evidence(id, source, "test:$id", d, 1_00, "INR", hint, "Test Owner", null, null, at, at, app = app, parserVersion = "test")
        r.simulateIncoming(leg("out", Direction.DEBIT, "slice", Source.GMAIL, "slice"))
        r.simulateIncoming(leg("in", Direction.CREDIT, "sbi", Source.NOTIFICATION, "XX5678"))
        r.setNow(SampleData.NOW + 2 * 60_000L)
        val p = TimelinePresenter(r, scope).also { it.refresh() }
        fun rows() = (p.state.value as TimelineUiState.Content).items.filterIsInstance<TimelineItem.Day>().flatMap { it.group.rows }.filter { it.occurredAt == at && it.amountPaise == 1_00L }
        val row = rows().single()
        assertEquals("Slice to SBI", row.title)
        assertTrue(row.ownTransfer && !row.credit)
        assertEquals(setOf('E', 'N'), row.sources.toSet())
        assertEquals(1, (TodayPresenter(r, scope).also { it.refresh() }.state.value as TodayUiState.Content).rows.count { it.amountPaise == 1_00L && it.occurredAt == at })
        // In one account's own list its half stands alone, with the other person's name as the bank gave it.
        p.setAccount(SampleData.SBI)
        assertEquals("Test Owner", rows().single().title)
        assertTrue(rows().single().ownTransfer)
    }

    @Test fun reviewCardAndSamePayment() {
        val r = FakeRepository()
        val p = TimelinePresenter(r, scope).also { it.refresh() }
        val s = p.state.value as TimelineUiState.Content
        val review = assertNotNull(s.review)
        assertEquals(1, s.reviewCount)
        assertEquals(2, review.lines.size)
        assertTrue(review.explanation.contains("8 minutes apart"), review.explanation)
        p.samePayment(review.txnId)
        val after = p.state.value as TimelineUiState.Content
        assertNull(after.review)
        assertEquals(0, after.reviewCount)
        assertNotNull(after.toast)
    }

    @Test fun twoPaymentsSplitsTheRow() {
        val r = FakeRepository()
        val p = TimelinePresenter(r, scope).also { it.refresh() }
        val before = r.transactions().size
        val review = (p.state.value as TimelineUiState.Content).review!!
        p.twoPayments(review.lines.last().evidenceId)
        assertEquals(before + 1, r.transactions().size)
    }

    @Test fun filtersSearchAndNoSpendDays() {
        val p = TimelinePresenter(FakeRepository(), scope).also { it.refresh() }
        val all = p.state.value as TimelineUiState.Content
        val days = all.items.filterIsInstance<TimelineItem.Day>()
        assertEquals("Today", days.first().group.label)
        assertTrue(days.any { it.group.label == "Yesterday" && it.group.noSpend }, "19 Dec is a no-spend day")
        assertTrue(all.items.any { it is TimelineItem.Month }, "a November divider")
        p.setFilter(TimelineFilter.In)
        val inOnly = (p.state.value as TimelineUiState.Content).items.filterIsInstance<TimelineItem.Day>().flatMap { it.group.rows }
        assertTrue(inOnly.isNotEmpty() && inOnly.all { it.credit })
        p.setFilter(TimelineFilter.All)
        p.search("canteen")
        val found = (p.state.value as TimelineUiState.Content).items.filterIsInstance<TimelineItem.Day>().flatMap { it.group.rows }
        assertTrue(found.isNotEmpty() && found.all { it.title.contains("Canteen") })
    }

    @Test fun emptyLedgerIsEmpty() {
        assertEquals(TimelineUiState.Empty, TimelinePresenter(FakeRepository(empty = true), scope).also { it.refresh() }.state.value)
    }
}

class DetailPresenterTest {
    private fun id(r: FakeRepository, name: String, extra: (app.ledgerline.core.Transaction) -> Boolean = { true }) =
        r.transactions().first { (it.counterparty ?: "").contains(name, true) && extra(it) }.id

    @Test fun evidenceIsOrderedAndWordedForPeople() {
        val r = FakeRepository()
        val s = TxnDetailPresenter(r, scope, id(r, "Campus Canteen") { t -> t.evidenceIds.size >= 3 && r.evidenceOf(t.id).first().source == app.ledgerline.core.Source.ACCESSIBILITY }).also { it.refresh() }.state.value as TxnDetailUiState.Content
        assertTrue(s.evidence.size >= 3)
        assertEquals("Screen", s.evidence.first().source)
        assertNull(s.evidence.first().delta)
        assertTrue(s.facts.any { it.label == "UTR" })
    }

    @Test fun categoryEditTeachesAndToasts() {
        val r = FakeRepository()
        val p = TxnDetailPresenter(r, scope, id(r, "Stationery")).also { it.refresh() }
        p.pickCategory(app.ledgerline.core.category.Categories.EDUCATION)
        val s = p.state.value as TxnDetailUiState.Content
        assertEquals("Learning", s.facts.first { it.label == "Category" }.value)
        assertNotNull(s.toast)
    }

    @Test fun addToGoalContributes() {
        val r = FakeRepository()
        val before = r.goals().first { it.id == "goal_goa" }.savedPaise
        val t = r.transactions().first { (it.counterparty ?: "").contains("Campus Canteen") }
        TxnDetailPresenter(r, scope, t.id).also { it.refresh() }.addToGoal("goal_goa")
        assertEquals(before + t.amountPaise, r.goals().first { it.id == "goal_goa" }.savedPaise)
    }

    @Test fun declinedShowsNotCounted() {
        val r = FakeRepository()
        val s = TxnDetailPresenter(r, scope, id(r, "Flipkart") { it.status == app.ledgerline.core.TxnStatus.FAILED }).also { it.refresh() }.state.value as TxnDetailUiState.Content
        assertTrue(s.row.struck)
        assertEquals("Declined · not counted", s.statusCaps)
    }

    @Test fun unknownIdIsNotFound() {
        assertIs<TxnDetailUiState.NotFound>(TxnDetailPresenter(FakeRepository(), scope, "nope").also { it.refresh() }.state.value)
    }
}

class InsightsGoalsAccountsTest {
    @Test fun insightsMonthAndWeek() {
        val p = InsightsPresenter(FakeRepository(), scope).also { it.refresh() }
        val m = p.state.value as InsightsUiState.Content
        assertEquals(Period.Month, m.period)
        assertTrue(m.totalPaise > 0)
        assertEquals(2, m.bars.size)
        assertTrue(m.categories.first().paise >= m.categories.last().paise || m.categories.last().alert)
        assertIs<MacSection.Cards>(m.mac)
        p.setPeriod(Period.Week)
        assertEquals(7, (p.state.value as InsightsUiState.Content).bars.size)
    }

    @Test fun insightsWithoutMac() {
        val s = InsightsPresenter(FakeRepository(hub = HubStatus(HubState.NOT_SET_UP)), scope).also { it.refresh() }.state.value as InsightsUiState.Content
        assertEquals(MacSection.NotSetUp, s.mac)
    }

    @Test fun goalsLanesAndAfford() {
        val p = GoalsPresenter(FakeRepository(), scope).also { it.refresh() }
        val s = p.state.value as GoalsUiState.Content
        assertEquals(3, s.goals.size)
        assertEquals(5, s.laneCounts.values.sum())
        p.editAfford("Smart glasses", "44,300")
        p.checkAfford()
        val a = assertNotNull((p.state.value as GoalsUiState.Content).afford.answer)
        assertEquals(44_300_00, a.pricePaise)
        assertTrue(a.lane == Lane.PLAN || a.lane == Lane.SOMEDAY)
        assertEquals(44_300_00, GoalsPresenter.parseRupees("₹44,300"))
        assertEquals(1_200_50, GoalsPresenter.parseRupees("1,200.5"))
        assertNull(GoalsPresenter.parseRupees("abc"))
    }

    @Test fun accountsSpendableExcludesTheCard() {
        val r = FakeRepository()
        val s = AccountsPresenter(r, scope).also { it.refresh() }.state.value as AccountsUiState.Content
        assertEquals(r.today().spendableBalancePaise, s.spendablePaise)
        assertTrue(s.rows.any { !it.spendable })
        assertTrue(!s.cashTracked)
    }
}

class SharedCaptureSettingsTest {
    @Test fun sharedNetAndGroups() {
        val s = SharedPresenter(FakeRepository(), scope).also { it.refresh() }.state.value as SharedUiState.Content
        assertEquals(2, s.groups.size)
        assertEquals(s.groups.sumOf { it.netPaise }, s.netPaise)
    }

    @Test fun payWithUpiHandsOffTheRightLinkAndSeesThePayment() {
        val r = FakeRepository()
        var launched: UpiRequest? = null
        val p = GroupPresenter(r, scope, "group_goa", { launched = it; true }).also { it.refresh() }
        val tr = (p.state.value as GroupUiState.Content).transfers.first { it.mine }
        p.openSettle(tr)
        p.payWithUpi()
        val req = assertNotNull(launched)
        assertEquals("ravi.nair@okaxis", req.payeeVpa)
        assertTrue(req.deepLink().startsWith("upi://pay?pa=ravi.nair@okaxis&pn=Ravi%20Nair&am=${tr.amountPaise / 100}.00&cu=INR&tn=Goa%20trip"), req.deepLink())
        assertEquals(SettlePhase.Returned, (p.state.value as GroupUiState.Content).settle?.phase)
        // Capture sees the payment a few minutes later: the sheet marks it settled by itself.
        r.setNow(SampleData.NOW + 3 * 60_000)
        r.simulateIncoming(debit(3, tr.amountPaise / 100, "Ravi Nair", "ravi.nair@okaxis"))
        p.refresh()
        val s = p.state.value as GroupUiState.Content
        assertEquals(SettlePhase.Seen, s.settle?.phase)
        assertTrue(s.transfers.none { it.mine }, "you no longer owe Ravi")
    }

    @Test fun markSettledRecordsASettlement() {
        val r = FakeRepository()
        val p = GroupPresenter(r, scope, "group_flat").also { it.refresh() }
        val first = (p.state.value as GroupUiState.Content).transfers.first()
        p.openSettle(first)
        p.markSettled()
        assertTrue((p.state.value as GroupUiState.Content).transfers.none { it.from == first.from && it.to == first.to })
    }

    @Test fun reminderTextGoesToShare() {
        var shared = ""
        val p = GroupPresenter(FakeRepository(), scope, "group_flat", share = { shared = it }).also { it.refresh() }
        p.remind((p.state.value as GroupUiState.Content).transfers.first())
        assertTrue(shared.startsWith("Hey, ₹") && shared.contains("Flat 3B dinners"), shared)
    }

    @Test fun pauseAndResumeCapture() {
        val r = FakeRepository()
        val p = CapturePresenter(r, scope).also { it.refresh() }
        assertTrue((p.state.value as CaptureUiState.Content).capturing)
        p.choose(PauseChoice.Hour1); p.pause()
        val paused = p.state.value as CaptureUiState.Content
        assertTrue(!paused.capturing)
        assertEquals("Paused until 8:30 PM", paused.pausedUntil)
        p.resume()
        assertTrue((p.state.value as CaptureUiState.Content).capturing)
    }

    @Test fun turningMacAiOffShowsTheReceipt() {
        val r = FakeRepository()
        val p = SettingsPresenter(r, scope).also { it.refresh() }
        p.open("turnoff")
        assertEquals(SettingsSheet.TurnOffMac, p.state.value.sheet)
        p.confirmTurnOff()
        assertEquals(SettingsSheet.Receipt, p.state.value.sheet)
        assertEquals(HubState.OFF, r.hub().state)
        assertNotNull(p.state.value.receipt)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class NavigatorTest {
    @Test fun tabsResetAndBackPops() {
        val n = app.ledgerline.ui.nav.Navigator()
        n.push(app.ledgerline.ui.nav.Route.Txn("a"))
        assertEquals(2, n.stack.value.size)
        assertTrue(n.back())
        assertTrue(!n.back(), "back at a root lets the activity finish")
        n.push(app.ledgerline.ui.nav.Route.Settings)
        n.switchTab(app.ledgerline.ui.components.Tab.Goals)
        assertEquals(listOf<app.ledgerline.ui.nav.Route>(app.ledgerline.ui.nav.Route.Root(app.ledgerline.ui.components.Tab.Goals)), n.stack.value)
    }
}
