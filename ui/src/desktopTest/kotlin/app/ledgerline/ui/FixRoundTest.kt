package app.ledgerline.ui

import app.ledgerline.core.Source
import app.ledgerline.core.goals.Lane
import app.ledgerline.core.sample.SampleData
import app.ledgerline.ui.components.DotStyle
import app.ledgerline.ui.data.AskOutcome
import app.ledgerline.ui.data.FakeRepository
import app.ledgerline.ui.data.HubState
import app.ledgerline.ui.data.HubStatus
import app.ledgerline.ui.data.InsightKind
import app.ledgerline.ui.data.Permission
import app.ledgerline.ui.data.PermissionStatus
import app.ledgerline.ui.screens.accounts.AccountsPresenter
import app.ledgerline.ui.screens.accounts.AccountsUiState
import app.ledgerline.ui.screens.ask.AskMessage
import app.ledgerline.ui.screens.ask.AskPresenter
import app.ledgerline.ui.screens.ask.LocalAsk
import app.ledgerline.ui.screens.capture.CapturePresenter
import app.ledgerline.ui.screens.capture.CaptureUiState
import app.ledgerline.ui.screens.detail.DetailSheet
import app.ledgerline.ui.screens.detail.TxnDetailPresenter
import app.ledgerline.ui.screens.detail.TxnDetailUiState
import app.ledgerline.ui.screens.forms.AccountDraft
import app.ledgerline.ui.screens.forms.BalanceDraft
import app.ledgerline.ui.screens.forms.BillDraft
import app.ledgerline.ui.screens.forms.FormHost
import app.ledgerline.ui.screens.forms.FormRules
import app.ledgerline.ui.screens.forms.FormState
import app.ledgerline.ui.screens.forms.GoalDraft
import app.ledgerline.ui.screens.forms.IncomeDraft
import app.ledgerline.ui.screens.forms.WishDraft
import app.ledgerline.ui.screens.goals.GoalsPresenter
import app.ledgerline.ui.screens.goals.GoalsUiState
import app.ledgerline.ui.screens.insights.InsightsPresenter
import app.ledgerline.ui.screens.insights.InsightsUiState
import app.ledgerline.ui.screens.onboarding.OnboardingPresenter
import app.ledgerline.ui.screens.onboarding.OnboardingStep
import app.ledgerline.ui.screens.timeline.TimelineFilter
import app.ledgerline.ui.screens.timeline.TimelineItem
import app.ledgerline.ui.screens.timeline.TimelinePresenter
import app.ledgerline.ui.screens.timeline.TimelineUiState
import app.ledgerline.ui.screens.today.TodayPresenter
import app.ledgerline.ui.screens.today.TodayUiState
import app.ledgerline.ui.state.Chips
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private val scope = CoroutineScope(Dispatchers.Unconfined)

private fun goals(r: FakeRepository) = GoalsPresenter(r, scope).also { it.refresh() }
private fun goalsState(p: GoalsPresenter) = p.state.value as GoalsUiState.Content

private fun askAnswer(r: FakeRepository, q: String = "Can I buy the smart glasses right now?"): AskOutcome.Answer = kotlinx.coroutines.runBlocking { r.ask(q) {} as AskOutcome.Answer }

/** Review finding 2: one dataset, one formatter, so the same fact reads the same on every screen. */
class FiguresAgreeTest {
    @Test fun smartGlassesPriceDailyAndDateAgreeAcrossGoalsAskAndInsights() {
        val r = FakeRepository()
        val g = goals(r).also { it.setLane(Lane.PLAN) }
        val glasses = goalsState(g).wishes.first { it.name == "Smart glasses" }
        val ask = askAnswer(r)
        val card = r.insights().first { it.kind == InsightKind.WISH }

        // One price: the Mac's price check is the wishlist price, the Ask price and the Insights card's.
        assertEquals(glasses.pricePaise, ask.wish!!.pricePaise)
        assertEquals(glasses.pricePaise, card.numbers.first { it.label == "New price" }.paise)
        // One plan: the Goals plan line quotes the daily figure and date the Ask answer turns on.
        val plan = r.wishPlans().first { it.wish.name == "Smart glasses" }.answer
        assertEquals(plan.dailySetAsidePaise, ask.keyFigure!!.paise)
        assertEquals(plan.readyBy.toString(), ask.wish!!.readyByIso)
        assertEquals("${Fmt.whole(plan.dailySetAsidePaise!!)} a day → yours by ${Fmt.shortDate(plan.readyBy!!)}", glasses.planLine)
        // Same words on both screens, and the room is stated against Today's hero number.
        assertEquals(glasses.reason, ask.display)
        val safe = r.today().safeToSpendTodayPaise
        assertTrue(glasses.reason.contains("instead of ${Fmt.money(safe)}"), glasses.reason)
        assertEquals("PLAN FOR IT", ask.verdict)
        assertEquals(" a day", ask.keyFigure!!.suffix)
    }

    @Test fun goalPercentIsFlooredTheSameOnGoalsAndDetail() {
        val r = FakeRepository()
        val goa = r.goals().first { it.id == "goal_goa" }
        val expected = (goa.savedPaise * 100 / goa.targetPaise).toInt()
        val g = goals(r).also { it.openGoal("goal_goa") }
        val sheet = goalsState(g).sheetGoal!!
        assertEquals(expected, Fmt.percent(sheet.savedPaise, sheet.targetPaise))
        assertEquals(expected, Fmt.percentOf(sheet.fraction))
        val txn = r.transactions().first { (it.counterparty ?: "").contains("Campus Canteen", true) }
        val d = TxnDetailPresenter(r, scope, txn.id).also { it.refresh(); it.openSheet(DetailSheet.AddToGoal) }.state.value as TxnDetailUiState.Content
        assertEquals(expected, d.goals.first { it.id == "goal_goa" }.percent)
        // 8,039 of 15,000 is 53.59%: floor, never round.
        assertEquals(53, Fmt.percent(8_039_00, 15_000_00))
    }

    @Test fun hubChipTimeIsTheSameOnInsightsAndAsk() {
        val r = FakeRepository(hub = HubStatus(HubState.USAGE_LIMITED, resumeAt = SampleData.days.at(SampleData.TODAY, 21, 30)))
        val ins = InsightsPresenter(r, scope).also { it.refresh() }.state.value as InsightsUiState.Content
        val ask = AskPresenter(r, scope).also { it.refresh() }.state.value
        assertEquals(ins.macChip, ask.chip)
        assertTrue(ask.chip!!.text.contains("9:30 PM"), ask.chip!!.text)
    }

    @Test fun noEvidenceIsFromTheFuture() {
        val r = FakeRepository()
        r.transactions().flatMap { r.evidenceOf(it.id) }.forEach { assertTrue(it.seenAt <= r.now(), "${it.id} seen after now") }
    }
}

class TodayFixesTest {
    @Test fun metDayGivesTheNextWinNotTheStreakAgainAndPreviewsTheMilestone() {
        val r = FakeRepository()
        val s = TodayPresenter(r, scope).also { it.refresh() }.state.value as TodayUiState.Content
        assertTrue(s.saveMet)
        assertTrue(s.notes.none { it.contains("days in a row") }, "streak repeated: ${s.notes}")
        assertEquals(9, s.streakDays)
        assertEquals("Tomorrow makes 10", s.nextMilestone)
    }

    @Test fun overSpendSaysByHowMuchAndWhatTomorrowBecomes() {
        val r = FakeRepository()
        val p = TodayPresenter(r, scope).also { it.refresh() }
        r.setNow(SampleData.NOW + 60_000)
        r.simulateIncoming(app.ledgerline.ui.preview.chaiAt(1, 350, "Swiggy", "swiggy.sample@ybl"))
        p.refresh()
        val s = p.state.value as TodayUiState.Content
        assertTrue(s.overspent)
        val note = assertNotNull(s.overNote)
        assertEquals("${Fmt.money(-s.leftPaise)} over today. Tomorrow's room is ${Fmt.money(s.tomorrowRoomPaise!!)} instead of ${Fmt.money(s.safePaise)}.", note)
        // The arrival note is the same sentence.
        assertEquals(note, s.arrival?.note)
    }

    @Test fun howWeGotStartsAtTheStartOfTodayAndEndsAtTheHero() {
        val s = TodayPresenter(FakeRepository(), scope).also { it.refresh() }.state.value as TodayUiState.Content
        assertEquals("At start of today", s.howWeGot.first().label)
        assertTrue(s.howWeGot.none { it.label == "Spendable now" })
        assertEquals(s.safePaise, s.howWeGot.last().paise)
    }
}

class InsightsEmptyTest {
    @Test fun zeroPaymentsIsAnEmptyStateNotOnlyZeroPayments() {
        val s = InsightsPresenter(FakeRepository(empty = true), scope).also { it.refresh() }.state.value as InsightsUiState.Content
        assertEquals(0, s.count)
        assertNull(s.emptyNote, "no 'Only 0 payments' line")
    }
}

class CaptureWordsTest {
    @Test fun pausedNeverClaimsHealthySourcesAndDegradedIsPartly() {
        val paused = FakeRepository().also { it.pauseCapture(60 * 60_000L) }
        val p = CapturePresenter(paused, scope).also { it.refresh() }.state.value as CaptureUiState.Content
        assertFalse(p.summary.contains("healthy"), p.summary)
        assertTrue(p.summary.startsWith("Nothing is read until"), p.summary)

        val degraded = FakeRepository().also { it.setPermissions(Permission.entries.map { x -> PermissionStatus(x, x != Permission.NOTIFICATIONS) }) }
        val d = CapturePresenter(degraded, scope).also { it.refresh() }.state.value as CaptureUiState.Content
        assertEquals("Partly capturing", d.stateWord)
        assertTrue(d.partial)
        assertTrue(d.summary.contains("notifications off"), d.summary)
    }

    @Test fun statementsComeFromTheSameSourceListAsAccounts() {
        val r = FakeRepository()
        val cap = CapturePresenter(r, scope).also { it.refresh() }.state.value as CaptureUiState.Content
        val statements = cap.sources.single { it.name == "Bank statements" }
        val acc = AccountsPresenter(r, scope).also { it.refresh() }.state.value as AccountsUiState.Content
        val anyB = acc.rows.any { 'B' in it.coverage }
        assertEquals(anyB, statements.status == "On", "Capture says ${statements.detail}, Accounts grid B=$anyB")
        assertEquals(1, cap.sources.count { it.name == "Bank statements" }, "no second, hard-coded statements row")
    }

    @Test fun aFreshInstallIsNotDegradedJustBecauseGmailAndStatementsAreNotConnected() {
        val r = FakeRepository(empty = true)
        r.setPermissions(Permission.entries.map { PermissionStatus(it, it != Permission.GMAIL) })
        assertNull(Chips.degraded(r.capture()))
        assertTrue(Chips.capture(r.capture(), r.now()).text.startsWith("Capturing"))
    }

    @Test fun transitionalHubStatesUseANeutralPulsingDot() {
        for (st in listOf(HubState.BUSY, HubState.SYNCING, HubState.AGENT_STARTING)) {
            val chip = Chips.hub(HubStatus(st))!!
            assertEquals(DotStyle.Ink2, chip.dot, "$st")
            assertTrue(chip.pulse, "$st")
        }
    }
}

class UndoTest {
    @Test fun samePaymentWaitsForItsToastAndUndoBringsTheCardBack() {
        val r = FakeRepository()
        val p = TimelinePresenter(r, scope).also { it.refresh() }
        val review = (p.state.value as TimelineUiState.Content).review!!
        p.samePayment(review.txnId)
        val s = p.state.value as TimelineUiState.Content
        assertNull(s.review)
        assertTrue(s.toastUndo)
        assertTrue(r.transaction(review.txnId)!!.needsReview, "not written yet")
        p.undo()
        assertNotNull((p.state.value as TimelineUiState.Content).review)
        // Without undo the decision is written when the toast ends.
        p.samePayment(review.txnId)
        p.clearToast()
        assertFalse(r.transaction(review.txnId)!!.needsReview)
    }

    @Test fun undoAfterTwoPaymentsPutsTheEvidenceBack() {
        val r = FakeRepository()
        val p = TimelinePresenter(r, scope).also { it.refresh() }
        val before = r.transactions().size
        val review = (p.state.value as TimelineUiState.Content).review!!
        p.twoPayments(review.lines.last().evidenceId)
        assertEquals(before + 1, r.transactions().size)
        p.undo()
        assertEquals(before, r.transactions().size)
    }

    @Test fun quickAddCanBeUndone() = runTest {
        val r = FakeRepository()
        val before = r.transactions().size
        val p = AskPresenter(r, CoroutineScope(StandardTestDispatcher(testScheduler)))
        p.send("250 chai from Slice")
        advanceUntilIdle()
        val idx = p.state.value.messages.indexOfLast { it is AskMessage.Added }
        assertTrue((p.state.value.messages[idx] as AskMessage.Added).canUndo)
        assertEquals(before + 1, r.transactions().size)
        p.undoQuickAdd(idx)
        advanceUntilIdle()
        assertEquals(before, r.transactions().size)
        assertTrue((p.state.value.messages[idx] as AskMessage.Added).undone)
    }
}

class OwnTransferTest {
    @Test fun aTopUpFromYourOwnBankIsNotMoneyIn() {
        val r = FakeRepository()
        val p = TimelinePresenter(r, scope).also { it.refresh(); it.setFilter(TimelineFilter.In) }
        val rows = (p.state.value as TimelineUiState.Content).items.filterIsInstance<TimelineItem.Day>().flatMap { it.group.rows }
        assertTrue(rows.none { it.title.contains("Top-up", true) }, rows.map { it.title }.toString())
        val all = TimelinePresenter(r, scope).also { it.refresh() }.state.value as TimelineUiState.Content
        val topUp = all.items.filterIsInstance<TimelineItem.Day>().flatMap { it.group.rows }.first { it.title.contains("Top-up", true) }
        assertTrue(topUp.ownTransfer)
    }
}

class AskFixesTest {
    @Test fun blockedStatesLeadWithTheStateAndOfferLocalAnswers() {
        val r = FakeRepository(hub = HubStatus(HubState.USAGE_LIMITED))
        val p = AskPresenter(r, scope).also { it.refresh() }
        assertNotNull(p.state.value.block)
        p.localAnswer(LocalAsk.Room)
        val a = assertIs<AskMessage.Answer>(p.state.value.messages.last()).outcome
        assertFalse(a.fromMac)
        assertTrue(a.display.contains(Fmt.money(r.today().safeToSpendTodayPaise)))
    }

    @Test fun startSettingAsideMakesAGoalLinkedToTheWish() {
        val r = FakeRepository()
        val p = AskPresenter(r, scope)
        val a = askAnswer(r)
        val before = r.goals().size
        p.startSettingAside(a)
        assertEquals(before + 1, r.goals().size)
        val goal = r.goals().first { it.name == "Smart glasses" }
        assertEquals(a.wish!!.readyByIso, goal.targetDate.toString())
        assertEquals(goal.id, r.wishes().first { it.name == "Smart glasses" }.goalId)
    }

    @Test fun versionMismatchSpeaksPlainly() {
        val p = AskPresenter(FakeRepository(hub = HubStatus(HubState.VERSION_MISMATCH)), scope).also { it.refresh() }
        val b = p.state.value.block as app.ledgerline.ui.screens.ask.AskBlock.Command
        assertFalse(b.lead.contains("worker"))
    }
}

class DetailFixesTest {
    @Test fun flaggedPaymentSaysItNeedsALookAndDeltasAreTight() {
        val r = FakeRepository()
        val t = r.transactions().first { it.needsReview }
        val s = TxnDetailPresenter(r, scope, t.id).also { it.refresh() }.state.value as TxnDetailUiState.Content
        assertTrue(s.facts.first { it.label == "Confidence" }.value.contains("needs a look"))
        s.evidence.mapNotNull { it.delta }.forEach { assertFalse(it.contains(' '), it) }
    }
}

/** The new money-facts forms: parsing, field errors, and every save going through the repository. */
class FormsTest {
    private val today = SampleData.TODAY

    @Test fun amountsParseTheWayPeopleTypeThem() {
        assertEquals(25_000_00, FormRules.parseAmount("25,000"))
        assertEquals(1_200_50, FormRules.parseAmount("₹1,200.50"))
        assertEquals(-500_00, FormRules.parseAmount("-500", allowNegative = true))
        assertNull(FormRules.parseAmount("-500"))
        assertNull(FormRules.parseAmount("2,50o"))
        assertEquals(25_000_00, FormRules.parseAmount("25k"))
        assertEquals(1_50_000_00, FormRules.parseAmount("1.5 lakh"))
        assertNull(FormRules.parseAmount("1.234"))
        assertNull(FormRules.parseAmount(""))
    }

    @Test fun datesParseWithAndWithoutAYear() {
        assertEquals(LocalDate(2027, 1, 1), FormRules.parseDate("1 Jan", today))
        assertEquals(LocalDate(2026, 12, 28), FormRules.parseDate("28 dec", today))
        assertEquals(LocalDate(2027, 5, 18), FormRules.parseDate("2027-05-18", today))
        assertEquals(LocalDate(2027, 5, 18), FormRules.parseDate("18/5/2027", today))
        assertEquals(LocalDate(2027, 2, 14), FormRules.parseDate("Feb 14", today))
        assertNull(FormRules.parseDate("31 Feb", today))
        assertNull(FormRules.parseDate("soon", today))
    }

    @Test fun fieldErrorsNameTheFieldAndSayHowToFixIt() {
        val e = FormRules.check(AccountDraft(name = "", opening = "2,50o", last4 = "12"))
        assertEquals(setOf("name", "opening", "last4"), e.keys)
        assertTrue(FormRules.check(IncomeDraft("", "monthly", "31 Feb"), today).keys.containsAll(setOf("amount", "nextDate")))
        assertTrue("nextDate" in FormRules.check(BillDraft(name = "Gym", amount = "100", nextDate = "1 Dec 2026"), today))
        assertTrue("date" in FormRules.check(GoalDraft(name = "Bike", target = "1", date = "1 Jan 2020"), today))
        assertTrue("link" in FormRules.check(WishDraft(name = "Lamp", price = "100", link = "shop.example")))
    }

    @Test fun aSetAsideAccountIsNotSpendableAndStaysSoWhenEdited() {
        val r = FakeRepository()
        val p = AccountsPresenter(r, scope).also { it.refresh() }
        val content = { p.state.value as AccountsUiState.Content }
        val before = content().spendablePaise
        p.addAccount()
        p.editForm(FormState.Account(AccountDraft(name = "Test Pot", opening = "500", setAside = true)))
        p.saveForm()
        val pot = r.accounts().first { it.name == "Test Pot" }
        assertFalse(pot.spendable)
        assertEquals(before, content().spendablePaise)
        val row = content().rows.first { it.id == pot.id }
        assertEquals("Set aside · not counted as spendable", row.note)
        assertFalse(row.due)
        assertEquals("Card dues · not counted as spendable", content().rows.first { it.id == SampleData.CARD }.note)

        // Another edit keeps it set aside; switching it off makes it spendable.
        p.editAccount(pot.id)
        val f = content().form as FormState.Account
        assertTrue(f.d.setAside)
        p.editForm(f.copy(d = f.d.copy(name = "Test Savings Pot")))
        p.saveForm()
        assertFalse(r.accounts().first { it.id == pot.id }.spendable)
        p.editAccount(pot.id)
        p.editForm((content().form as FormState.Account).let { it.copy(d = it.d.copy(setAside = false)) })
        p.saveForm()
        assertEquals(before + 500_00, content().spendablePaise)
    }

    @Test fun settingAsideTheDefaultAccountMovesTheDefault() {
        val r = FakeRepository()
        val p = AccountsPresenter(r, scope).also { it.refresh() }
        p.addAccount() // the first one added becomes the default
        p.editForm(FormState.Account(AccountDraft(name = "Test Bank", opening = "100")))
        p.saveForm()
        val old = r.inputs().settings.defaultAccountId!!
        p.editAccount(old)
        p.editForm(((p.state.value as AccountsUiState.Content).form as FormState.Account).let { it.copy(d = it.d.copy(setAside = true)) })
        p.saveForm()
        val now = r.inputs().settings.defaultAccountId
        assertTrue(now != old && r.accounts().first { it.id == now }.spendable)
    }

    @Test fun accountFormAddsEditsFixesAndRemoves() {
        val r = FakeRepository()
        val p = AccountsPresenter(r, scope).also { it.refresh() }
        p.addAccount()
        p.editForm(FormState.Account(AccountDraft(name = "", opening = "x")))
        p.saveForm()
        val err = (p.state.value as AccountsUiState.Content).form!!
        assertTrue("name" in err.errors && "opening" in err.errors)
        p.editForm(FormState.Account(AccountDraft(name = "HDFC Millennia", kind = "card", opening = "3,240", last4 = "4321")))
        p.saveForm()
        val card = r.accounts().first { it.name == "HDFC Millennia" }
        assertFalse(card.spendable)
        assertEquals(-3_240_00, card.openingBalancePaise)
        assertNull((p.state.value as AccountsUiState.Content).form)
        assertEquals("Added HDFC Millennia", (p.state.value as AccountsUiState.Content).toast)

        p.editAccount(SampleData.SBI)
        val f = (p.state.value as AccountsUiState.Content).form as FormState.Account
        assertEquals("5678", f.d.last4)
        p.editForm(f.copy(d = f.d.copy(name = "SBI Salary")))
        p.saveForm()
        assertEquals("SBI Salary", r.accounts().first { it.id == SampleData.SBI }.name)

        p.fixBalance()
        val b = (p.state.value as AccountsUiState.Content).form as FormState.Balance
        p.editForm(b.copy(d = BalanceDraft(SampleData.SBI, "10,194")))
        p.saveForm()
        assertEquals(10_194_00, r.balances()[SampleData.SBI])

        p.editAccount(card.id)
        p.deleteForm()
        // Nothing names the new card yet, so it is deleted outright (one payments name would be archived).
        assertTrue(r.accounts().none { it.id == card.id && !it.archived })
        assertTrue((p.state.value as AccountsUiState.Content).rows.none { it.id == card.id })
    }

    @Test fun incomeBillsGoalsAndWishesSaveThroughTheRepository() {
        val r = FakeRepository()
        var toast = ""
        val h = FormHost(r, scope, {}) { toast = it }
        h.openIncome()
        h.editForm(FormState.Income(IncomeDraft("30,000", "monthly", "1 Jan"), today = today))
        h.saveForm()
        assertEquals(30_000_00, r.inputs().incomes.single().amountPaise)
        assertEquals(LocalDate(2027, 1, 1), r.today().nextIncome!!.date)

        h.openBill()
        h.editForm(FormState.Bill(BillDraft(name = "Jio recharge", amount = "299", schedule = "monthly", nextDate = "28 Dec"), today = today))
        h.saveForm()
        val bill = r.inputs().bills.first { it.name == "Jio recharge" }
        h.openBill(bill.id)
        h.editForm((h.state as FormState.Bill).let { it.copy(d = it.d.copy(amount = "349")) })
        h.saveForm()
        assertEquals(349_00, r.inputs().bills.first { it.id == bill.id }.amountPaise)
        h.openBill(bill.id); h.deleteForm()
        assertTrue(r.inputs().bills.none { it.id == bill.id })

        h.openGoal()
        h.editForm(FormState.Goal(GoalDraft(name = "New phone", target = "35,000", date = "15 Aug 2027"), today = today))
        h.saveForm()
        val goal = r.goals().first { it.name == "New phone" }
        assertEquals(LocalDate(2027, 8, 15), goal.targetDate)
        h.openGoal(goal.id)
        h.editForm((h.state as FormState.Goal).let { it.copy(d = it.d.copy(target = "40,000")) })
        h.saveForm()
        assertEquals(40_000_00, r.goals().first { it.id == goal.id }.targetPaise)

        h.openWish()
        h.editForm(FormState.Wish(WishDraft(name = "Desk lamp", price = "1,299", want = 2)))
        h.saveForm()
        val wish = r.wishPlans().first { it.wish.name == "Desk lamp" }.wish
        h.openWish(wish.id)
        h.markFormWishBought()
        assertTrue(r.wishPlans().none { it.wish.id == wish.id })
        assertEquals("Marked Desk lamp bought", toast)
    }
}

class GoalsDeadButtonsTest {
    @Test fun markBoughtStartPlanAndAddToWishlistDoSomething() {
        val r = FakeRepository()
        val g = goals(r)
        val buyNow = goalsState(g).wishes.first { it.lane == Lane.BUY_NOW }
        g.markBought(buyNow.id)
        assertTrue(r.wishPlans().none { it.wish.id == buyNow.id })

        g.setLane(Lane.PLAN)
        val plan = goalsState(g).wishes.first()
        g.startPlan(plan.id)
        val goal = r.goals().first { it.name == plan.name }
        assertEquals(goal.id, r.wishes().first { it.id == plan.id }.goalId)

        g.editAfford("Smart watch strap", "1,499")
        g.checkAfford()
        g.addAffordToWishlist()
        val f = goalsState(g).form as FormState.Wish
        assertEquals("Smart watch strap", f.d.name)
        assertEquals("1,499", f.d.price)
    }

    @Test fun somedayNeverShowsRawMonthsAndSaysWhatUnlocksIt() {
        val g = goals(FakeRepository()).also { it.setLane(Lane.SOMEDAY) }
        goalsState(g).wishes.forEach { w ->
            assertFalse(Regex("\\d+ months").containsMatchIn(w.reason), w.reason)
        }
        assertTrue(goalsState(g).wishes.any { it.reason.startsWith("After the smart glasses") }, goalsState(g).wishes.map { it.reason }.toString())
    }
}

class OnboardingSetupTest {
    @Test fun incomeAndAccountsStepsWriteTheMoneyFacts() {
        val r = FakeRepository(empty = true)
        val p = OnboardingPresenter(OnboardingStep.Income, repo = r)
        val f = assertNotNull(p.state.value.income)
        p.editIncome(f.copy(d = IncomeDraft("lots", "monthly", "")))
        p.next()
        assertEquals(OnboardingStep.Income, p.state.value.step, "a field error keeps the step")
        assertTrue(p.state.value.income!!.errors.keys.containsAll(setOf("amount", "nextDate")))
        p.editIncome(p.state.value.income!!.copy(d = IncomeDraft("25,000", "monthly", "1 Jan")))
        p.next()
        assertEquals(OnboardingStep.Accounts, p.state.value.step)
        assertEquals(25_000_00, r.inputs().incomes.single().amountPaise)

        p.addAccount()
        p.editForm(FormState.Account(AccountDraft(name = "Slice", opening = "2,036", last4 = "1234")))
        p.saveForm()
        assertEquals(listOf("Slice"), p.state.value.accounts.map { it.name })
        assertEquals(2_036_00, r.balances()[r.accounts().single().id])
        // Today now has a number instead of the "add income" empty state.
        assertIs<TodayUiState.Content>(TodayPresenter(r, scope).also { it.refresh() }.state.value)
    }
}


/** What the ledger itself refuses comes back to the form, under the field it is about. */
class LedgerRefusalsTest {
    private val today = SampleData.TODAY

    @Test fun aDuplicateAccountNameIsRefusedUnderTheName() {
        val r = FakeRepository()
        val h = FormHost(r, scope, {})
        h.openAccount()
        h.editForm(FormState.Account(AccountDraft(name = "sbi savings", opening = "100")))
        h.saveForm()
        val f = h.state as FormState.Account
        assertTrue(f.errors["name"]!!.contains("already have"), f.errors.toString())
        assertEquals(1, r.accounts().count { it.name.equals("SBI Savings", true) }, "nothing written")
    }

    @Test fun aCardBillSaysItIsKeptAsideAutomatically() {
        val r = FakeRepository()
        val h = FormHost(r, scope, {})
        h.openBill()
        h.editForm(FormState.Bill(BillDraft(name = "SBI Card", amount = "3,240", schedule = "monthly", nextDate = "5 Jan"), today = today))
        h.saveForm()
        val f = h.state as FormState.Bill
        assertTrue(f.errors["name"]!!.contains("kept aside"), f.errors.toString())
        assertTrue(r.inputs().bills.none { it.name == "SBI Card" })
    }

    @Test fun aWalletCantBeFixedBelowZero() {
        val r = FakeRepository()
        val p = AccountsPresenter(r, scope).also { it.refresh() }
        p.addAccount()
        p.editForm(FormState.Account(AccountDraft(name = "Paytm Wallet", kind = "wallet", opening = "200")))
        p.saveForm()
        val wallet = r.accounts().first { it.name == "Paytm Wallet" }
        p.fixBalance()
        val b = (p.state.value as AccountsUiState.Content).form as FormState.Balance
        p.editForm(b.copy(d = BalanceDraft(wallet.id, "-50")))
        p.saveForm()
        val f = (p.state.value as AccountsUiState.Content).form as FormState.Balance
        assertTrue("says" in f.errors, f.errors.toString())
        assertEquals(200_00, r.balances()[wallet.id])
    }

    @Test fun aFortnightlyIncomeIsAFortnightlySchedule() {
        val r = FakeRepository()
        val h = FormHost(r, scope, {})
        h.openIncome()
        h.editForm(FormState.Income(IncomeDraft("12,000", "biweekly", "8 Jan"), today = today))
        h.saveForm()
        val i = r.inputs().incomes.single()
        assertEquals(app.ledgerline.core.money.Schedule.Fortnightly(LocalDate(2027, 1, 8)), i.schedule)
        h.openIncome()
        assertEquals("biweekly", (h.state as FormState.Income).d.schedule, "reopening shows what was saved")
    }

    @Test fun editingAnAccountShowsTheBalanceNowAndKeepsItWhenUnchanged() {
        val r = FakeRepository()
        val h = FormHost(r, scope, {})
        val before = r.balances()[SampleData.SBI]!!
        h.openAccount(SampleData.SBI)
        val f = h.state as FormState.Account
        assertEquals(FormRules.amountText(before), f.d.opening, "the field says Balance now")
        h.editForm(f.copy(d = f.d.copy(name = "SBI Salary")))
        h.saveForm()
        assertEquals(before, r.balances()[SampleData.SBI], "a rename doesn't move the balance")
    }
}


/** Seams closed in the final round: pending payments, the Mac's delete and turning Mac AI back on. */
class FinalSeamsTest {
    private fun pending(r: FakeRepository): String {
        val at = SampleData.NOW - 30 * 3_600_000L
        r.simulateIncoming(app.ledgerline.core.Evidence("t-pending-$at", Source.NOTIFICATION, "notif:sbi:t-pending:$at", app.ledgerline.core.Direction.DEBIT, 186_00, "INR", "XX5678",
            "RAPIDO BIKE", "rapido.sample@ybl", null, at, at, app.ledgerline.core.TxnStatus.PENDING, "sbi", parserVersion = "test"))
        return r.transactions().first { it.status == app.ledgerline.core.TxnStatus.PENDING && it.amountPaise == 186_00L }.id
    }

    @Test fun anOldPendingPaymentIsAskedAboutOnTodayAndAnswered() {
        val r = FakeRepository()
        val id = pending(r)
        val p = TodayPresenter(r, scope).also { it.refresh() }
        val c = p.state.value as TodayUiState.Content
        assertEquals(id, c.pendingCheck?.txnId, "Today asks about it")
        assertTrue(c.pendingCheck!!.text.contains("Did it go through?"))
        p.answerPending(id, false)
        assertEquals(app.ledgerline.core.TxnStatus.FAILED, r.transaction(id)!!.status)
        assertEquals(null, (p.state.value as TodayUiState.Content).pendingCheck)
    }

    @Test fun theDetailAsksTooAndWentThroughConfirmsIt() {
        val r = FakeRepository()
        val id = pending(r)
        val p = TxnDetailPresenter(r, scope, id).also { it.refresh() }
        assertTrue((p.state.value as TxnDetailUiState.Content).pendingAsk!!.contains("Did this go through?"))
        p.answerPending(true)
        assertEquals(app.ledgerline.core.TxnStatus.CONFIRMED, r.transaction(id)!!.status)
        assertEquals(null, (p.state.value as TxnDetailUiState.Content).pendingAsk)
    }

    @Test fun macAiOffWaitingToDeleteThenTurnedBackOn() {
        val r = FakeRepository().also { it.setHubState(HubStatus(HubState.OFF, forgetPending = true)) }
        val p = app.ledgerline.ui.screens.settings.SettingsPresenter(r, scope).also { it.refresh() }
        val rows = p.state.value.groups.flatMap { it.rows }
        assertTrue(rows.first { it.key == "mac" }.value!!.contains("waiting to delete"), rows.toString())
        assertTrue(p.state.value.forgetPending)
        assertTrue(rows.any { it.key == "turnon" } && rows.none { it.key == "pair" })
        p.open("turnon")
        assertEquals(HubState.CONNECTED_LAN, r.hub().state)
        assertTrue(p.state.value.groups.flatMap { it.rows }.any { it.key == "turnoff" })
    }

    @Test fun quietAppsAreSetFromCapture() {
        val r = FakeRepository()
        val p = CapturePresenter(r, scope).also { it.refresh() }
        p.makeQuiet("com.phonepe.app")
        assertTrue("com.phonepe.app" in r.capture().state.quietApps)
        p.removeQuiet("com.phonepe.app")
        assertTrue("com.phonepe.app" !in r.capture().state.quietApps)
    }

    @Test fun aPaymentPutTowardAGoalCanBeTakenOffAgain() {
        val r = FakeRepository()
        val t = r.transactions().first { it.direction == app.ledgerline.core.Direction.DEBIT && it.goalId == null && it.countsInTotals }
        val goal = r.goals().first()
        val p = TxnDetailPresenter(r, scope, t.id).also { it.refresh() }
        p.addToGoal(goal.id)
        p.addToGoal(goal.id)
        assertEquals(goal.savedPaise + t.amountPaise, r.goals().first { it.id == goal.id }.savedPaise, "twice adds once")
        assertEquals(goal.name, (p.state.value as TxnDetailUiState.Content).onGoal)
        p.removeFromGoal()
        assertEquals(goal.savedPaise, r.goals().first { it.id == goal.id }.savedPaise)
        assertEquals(null, r.transaction(t.id)!!.goalId)
    }
}

/** A payment the reader wasn't sure of is a yes/no question, never "one payment or two". */
class UnsureReadingTest {
    private fun shaky(r: FakeRepository) = app.ledgerline.core.Evidence(
        "ev_shaky", Source.ACCESSIBILITY, "shaky", app.ledgerline.core.Direction.DEBIT, 72_500, "INR", null, "TEST KIRANA", null, null,
        r.now() - 1_000, r.now() - 1_000, app = "slice", parserVersion = "reader/slice@1?",
    )

    @Test fun theOwnerCanKeepItOrSayItIsNoPayment() {
        for (keep in listOf(true, false)) {
            val r = FakeRepository()
            r.simulateIncoming(shaky(r))
            val id = r.transactions().single { it.evidenceIds == listOf("ev_shaky") }.id
            val p = TimelinePresenter(r, scope).also { it.setFilter(TimelineFilter.NeedsReview) }
            while ((p.state.value as TimelineUiState.Content).review?.txnId != id) p.decideLater()
            assertTrue((p.state.value as TimelineUiState.Content).review!!.unsure)
            assertTrue((TxnDetailPresenter(r, scope, id).also { it.refresh() }.state.value as TxnDetailUiState.Content).reviewUnsure)
            if (keep) { p.rightAsRead(id); p.clearToast() } else p.notAPayment(id)
            val t = r.transaction(id)!!
            assertFalse(t.needsReview)
            assertEquals(keep, t.countsInTotals)
        }
    }
}

class BalanceGapTest {
    @Test fun aGapSaysWhichAccountAndIsGoneOnceTheOwnerFixesIt() {
        val r = FakeRepository()
        val have = r.balances()[SampleData.SBI]!!
        r.simulateBalance(app.ledgerline.parse.reader.BalanceReading(SampleData.SBI, have - 45_000, true, r.now(), "slice"))
        val p = AccountsPresenter(r, scope).also { it.refresh() }
        val s = p.state.value as AccountsUiState.Content
        assertEquals("Something may be missing. SBI Savings holds ₹450 less than the payments I saw add up to.", s.mismatch)
        assertTrue("balance read" in s.rows.first { it.id == SampleData.SBI }.line)
        p.fixBalance()
        val f = (p.state.value as AccountsUiState.Content).form as FormState.Balance
        assertEquals(SampleData.SBI, f.d.accountId)
        p.editForm(f.copy(d = f.d.copy(says = "2,000")))
        p.saveForm()
        assertNull((p.state.value as AccountsUiState.Content).mismatch)
    }
}

class BankModeUiTest {
    @Test fun offForABankIsTheOwnersChoiceNotAFault() {
        val base = FakeRepository()
        fun state(bank: Boolean, granted: Boolean): CaptureUiState.Content {
            val repo = object : app.ledgerline.ui.data.LedgerRepository by base {
                override fun capture() = base.capture().let { c -> c.copy(bankMode = bank, sources = c.sources.map { if (it.key == "ACCESSIBILITY") it.copy(permissionGranted = granted) else it }) }
            }
            return CapturePresenter(repo, scope).also { it.refresh() }.state.value as CaptureUiState.Content
        }
        assertEquals(false, state(bank = false, granted = true).bankMode)
        assertNull(state(bank = false, granted = false).bankMode)
        val on = state(bank = true, granted = false)
        assertEquals(true, on.bankMode)
        val row = on.sources.first { it.name.startsWith("Screen") }
        assertEquals("Off: bank mode is on", row.detail)
        assertNull(row.action)
    }
}

class NightlyCheckSettingsTest {
    @Test fun theOwnerSwitchesAndMovesTheReminder() {
        val r = FakeRepository()
        val p = app.ledgerline.ui.screens.settings.SettingsPresenter(r, scope).also { it.refresh() }
        fun row(key: String) = p.state.value.groups.flatMap { it.rows }.firstOrNull { it.key == key }
        assertEquals(true, row("check")!!.toggle)
        assertEquals("11:00 PM", row("checktime")!!.value!!.substringBefore(" ·"))
        p.setCheckTime(22 * 60 + 5)
        assertEquals("10:05 PM", row("checktime")!!.value!!.substringBefore(" ·"))
        p.toggle("check", false); p.refresh()
        assertNull(row("checktime"))
    }
}
