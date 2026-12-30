package app.ledgerline.sync

import app.ledgerline.core.Account
import app.ledgerline.core.CaptureMode
import app.ledgerline.core.CaptureState
import app.ledgerline.core.Category
import app.ledgerline.core.Direction
import app.ledgerline.core.Evidence
import app.ledgerline.core.Source
import app.ledgerline.core.Transaction
import app.ledgerline.core.TxnFields
import app.ledgerline.core.TxnStatus
import app.ledgerline.core.category.Categories
import app.ledgerline.core.goals.AffordAnswer
import app.ledgerline.core.goals.Goal
import app.ledgerline.core.goals.Goals
import app.ledgerline.core.goals.Lane
import app.ledgerline.core.goals.WishPlan
import app.ledgerline.core.money.MoneyModel
import app.ledgerline.core.money.TodayView
import kotlinx.datetime.LocalDate

/**
 * Maps core results (TodayView, Transaction, Planner answers) to watch DTOs, and watch quick adds
 * back to Evidence. Pure and deterministic: the phone calls it, the tests pin it.
 */
object WatchMapper {
    /** sourceRef prefix for watch quick adds; with Source.MANUAL it makes retries idempotent. */
    const val QUICK_ADD_REF_PREFIX: String = "watch:"
    const val QUICK_ADD_PARSER_VERSION: String = "watch-quick-add-1"
    const val QUICK_ADD_APP: String = "ledgerline-watch"

    /** Largest quick add the phone accepts (₹1,00,000): a typo guard, not a budget. */
    const val QUICK_ADD_MAX_PAISE: Long = 1_00_000_00

    /** [reflectedQuickAdds] lists watch quick adds seen this recently (well past the watch's 6 h confirmed TTL). */
    const val QUICK_ADD_ACK_WINDOW_MS: Long = 24 * 60 * 60 * 1000L
    /** ...and at most this many (the watch queue holds at most 50 items). */
    const val QUICK_ADD_ACK_MAX: Int = 50

    // ---- today -------------------------------------------------------------------------------

    fun capture(state: CaptureState, now: Long): CaptureDto = when (val m = state.effectiveMode(now)) {
        CaptureMode.On -> CaptureDto(WatchCaptureMode.ON)
        is CaptureMode.PausedUntil -> CaptureDto(WatchCaptureMode.PAUSED, m.untilMillis)
        CaptureMode.Off -> CaptureDto(WatchCaptureMode.OFF)
    }

    fun today(
        view: TodayView,
        captureState: CaptureState,
        now: Long,
        mac: MacDto = MacDto(HubState.NOT_SET_UP),
        needsReview: Int = 0,
        accounts: List<Account> = emptyList(),
        defaultAccountId: String? = null,
        /** [reflectedQuickAdds] of the ledger this [view] was computed from. Null only for an older caller. */
        reflectedQuickAdds: List<String>? = null,
    ): TodayDto = TodayDto(
        date = view.date.toString(),
        safeToSpend = view.safeToSpendTodayPaise,
        spent = view.spentTodayPaise,
        left = view.leftTodayPaise,
        saveToday = view.saveTodayPaise,
        savedToday = view.savedTodayPaise,
        streak = view.streakDays,
        smallWin = view.wins.firstOrNull()?.message,
        captureState = capture(captureState, now),
        macState = mac,
        daysLeft = view.daysLeft,
        nextIncome = view.nextIncome?.let { "${it.name} on ${MoneyModel.shortDate(it.date)}" },
        needsReview = needsReview,
        accounts = accountChoices(accounts, defaultAccountId),
        asOf = now,
        reflectedQuickAdds = reflectedQuickAdds,
    )

    /**
     * Client ids of the watch quick adds the ledger already holds, for [TodayDto.reflectedQuickAdds]:
     * watch evidence ([isWatchEvidence]) the phone saw within [QUICK_ADD_ACK_WINDOW_MS] of [now], newest
     * first, at most [QUICK_ADD_ACK_MAX]. Evidence is in the ledger the moment it is ingested, whether it
     * created a transaction or merged into one, so every id here is already counted in the totals.
     */
    fun reflectedQuickAdds(evidence: Iterable<Evidence>, now: Long): List<String> =
        evidence.asSequence()
            .filter { isWatchEvidence(it) && now - it.seenAt <= QUICK_ADD_ACK_WINDOW_MS }
            .sortedWith(compareByDescending<Evidence> { it.seenAt }.thenBy { it.sourceRef })
            .map { it.sourceRef.removePrefix(QUICK_ADD_REF_PREFIX) }
            .distinct()
            .take(QUICK_ADD_ACK_MAX)
            .toList()

    /** Live accounts for Quick add, the default first, at most 4 (one tap cycles through them). */
    fun accountChoices(accounts: List<Account>, defaultAccountId: String? = null): List<AccountChoiceDto> =
        accounts.filterNot { it.archived }
            .sortedWith(compareBy<Account> { it.id != defaultAccountId }.thenBy { it.name })
            .take(4)
            .map { AccountChoiceDto(it.id, shortName(it)) }

    /** "SBI Savings" -> "SBI"; names of one word stay as they are; at most 10 characters. */
    fun shortName(a: Account): String {
        val first = a.name.trim().split(Regex("\\s+")).firstOrNull().orEmpty()
        return (if (first.length >= 2) first else a.name.trim()).take(10)
    }

    // ---- recent ------------------------------------------------------------------------------

    fun direction(d: Direction): WatchDirection = when (d) {
        Direction.DEBIT -> WatchDirection.DEBIT
        Direction.CREDIT -> WatchDirection.CREDIT
    }

    fun status(s: TxnStatus): WatchTxnStatus = when (s) {
        TxnStatus.PENDING -> WatchTxnStatus.PENDING
        TxnStatus.CONFIRMED -> WatchTxnStatus.CONFIRMED
        TxnStatus.FAILED -> WatchTxnStatus.FAILED
        TxnStatus.REVERSED -> WatchTxnStatus.REVERSED
    }

    /**
     * One Recent row. The payee goes through [PayeeScrub] (no UPI ids, account or reference numbers on
     * the watch or in its cache). [idOf] maps the ledger id to the id the watch sees: the phone passes
     * an opaque (HMAC) id, since ledger ids are derived from source references, and must map the
     * `QuickAddReply.txnId` with the same function.
     */
    fun txn(
        t: Transaction,
        categories: List<Category> = Categories.defaults,
        accounts: List<Account> = emptyList(),
        idOf: (String) -> String = { it },
    ): TxnDto {
        val cat = categories.firstOrNull { it.id == t.categoryId }
        return TxnDto(
            id = idOf(t.id),
            direction = direction(t.direction),
            amount = t.amountPaise,
            counterparty = PayeeScrub.payee(t.counterparty),
            category = t.categoryId,
            categoryName = cat?.name,
            emoji = cat?.emoji,
            account = accounts.firstOrNull { it.id == t.accountId }?.name,
            time = t.occurredAt,
            status = status(t.status),
            needsReview = t.needsReview,
            fromWatch = false,
        )
    }

    /** The newest [limit] transactions, newest first (ties by id for a stable order). */
    fun recent(
        transactions: List<Transaction>,
        now: Long,
        categories: List<Category> = Categories.defaults,
        accounts: List<Account> = emptyList(),
        watchTxnIds: Set<String> = emptySet(),
        limit: Int = WatchPaths.RECENT_MAX_ITEMS,
        idOf: (String) -> String = { it },
        /** Ledger.transferPeer: a move between own accounts takes one row, "Slice to SBI". */
        transferPeer: (String) -> String? = { null },
    ): RecentDto {
        val byId = transactions.associateBy { it.id }
        fun name(t: Transaction) = accounts.firstOrNull { it.id == t.accountId }?.name
        val rows = transactions
            .filterNot { t -> t.direction == Direction.CREDIT && !t.needsReview && transferPeer(t.id)?.let(byId::get)?.needsReview == false }
            .sortedWith(compareByDescending<Transaction> { it.occurredAt }.thenBy { it.id })
            .take(limit)
            .map { t ->
                val dto = txn(t, categories, accounts, idOf)
                val to = if (t.direction == Direction.DEBIT) transferPeer(t.id)?.let(byId::get)?.takeIf { !it.needsReview && !t.needsReview }?.let(::name) else null
                val from = name(t)
                if (to != null && from != null) dto.copy(counterparty = "$from to $to") else dto
            }
            .map { if (it.id in watchTxnIds) it.copy(fromWatch = true) else it }
        return RecentDto(items = rows, asOf = now)
    }

    // ---- goals and wishes --------------------------------------------------------------------

    fun lane(l: Lane): WatchLane = when (l) {
        Lane.BUY_NOW -> WatchLane.BUY_NOW
        Lane.PLAN -> WatchLane.PLAN
        Lane.SOMEDAY -> WatchLane.SOMEDAY
    }

    private fun laneRank(l: Lane): Int = when (l) {
        Lane.BUY_NOW -> 0
        Lane.PLAN -> 1
        Lane.SOMEDAY -> 2
    }

    fun goal(g: Goal, today: LocalDate): GoalDto = GoalDto(
        id = g.id,
        name = g.name,
        emoji = g.emoji,
        target = g.targetPaise,
        saved = g.savedPaise,
        percent = g.percent,
        targetDate = g.targetDate?.toString(),
        dailyNeed = Goals.dailyNeed(g, g.savedPaise, today),
        reason = g.reason?.take(80),
    )

    /**
     * Goals (not archived, by priority) plus the top wishes from the planner's wishlist plan: Buy now
     * first, then Plan, then Someday (the phone's lane order), most wanted first within a lane as the
     * planner gives them. The lane order is applied before the cut to [maxWishes], so a wish that can
     * be bought now always reaches the watch.
     */
    fun goals(
        goals: List<Goal>,
        plans: List<WishPlan>,
        today: LocalDate,
        now: Long,
        maxWishes: Int = WatchPaths.GOALS_MAX_WISHES,
    ): GoalsDto = GoalsDto(
        goals = goals.filterNot { it.archived }.sortedWith(compareBy<Goal>({ it.priority }, { it.id })).map { goal(it, today) },
        wishes = plans.sortedBy { laneRank(it.answer.lane) }.take(maxWishes).map { p ->
            WishDto(
                id = p.wish.id,
                name = p.wish.name,
                price = p.wish.pricePaise,
                wantLevel = p.wish.wantLevel,
                lane = lane(p.answer.lane),
                reason = p.answer.reason,
                dailySetAside = p.answer.dailySetAsidePaise,
                readyBy = p.answer.readyBy?.toString(),
                goalId = p.wish.goalId,
            )
        },
        asOf = now,
    )

    fun afford(answer: AffordAnswer, requestId: String, now: Long): AffordReply = AffordReply(
        requestId = requestId,
        ok = true,
        item = answer.itemName,
        price = answer.pricePaise,
        lane = lane(answer.lane),
        reason = answer.reason,
        dailySetAside = answer.dailySetAsidePaise,
        readyBy = answer.readyBy?.toString(),
        safeBefore = answer.safeToSpendBeforePaise,
        safeAfter = answer.safeToSpendAfterPaise,
        shortfall = answer.shortfallPaise,
        asOf = now,
    )

    // ---- quick add ---------------------------------------------------------------------------

    /** Why a quick add can't be saved, or null when it is fine. */
    fun validate(req: QuickAddRequest, knownAccounts: Set<String>? = null, knownCategories: Set<String>? = null): String? = when {
        req.clientId.isBlank() -> "Missing client id"
        req.clientId.length > 64 -> "Client id too long"
        req.amount <= 0 -> "Amount must be more than zero"
        req.amount > QUICK_ADD_MAX_PAISE -> "Amount looks too large for a quick add"
        req.direction == WatchDirection.UNKNOWN -> "Unknown direction"
        req.createdAt <= 0 -> "Missing time"
        knownAccounts != null && req.account != null && req.account !in knownAccounts -> "Unknown account"
        knownCategories != null && req.category != null && req.category !in knownCategories -> "Unknown category"
        (req.note?.length ?: 0) > 140 -> "Note too long"
        else -> null
    }

    /**
     * Evidence for a quick add. `(MANUAL, "watch:<clientId>")` is unique, so the matcher drops a
     * retried send as a duplicate; a real payment captured later from a notification attaches to it
     * by the usual fuzzy match (same amount and direction within the time window).
     */
    fun quickAddEvidence(req: QuickAddRequest, now: Long, accountHint: String? = req.account): Evidence {
        require(validate(req) == null) { "invalid quick add: ${validate(req)}" }
        return Evidence(
            id = "ev_watch_${req.clientId}",
            source = Source.MANUAL,
            sourceRef = QUICK_ADD_REF_PREFIX + req.clientId,
            direction = if (req.direction == WatchDirection.CREDIT) Direction.CREDIT else Direction.DEBIT,
            amountPaise = req.amount,
            accountHint = accountHint,
            counterpartyRaw = req.note?.trim()?.takeIf { it.isNotEmpty() },
            vpa = null,
            utr = null,
            occurredAt = req.createdAt,
            seenAt = now,
            status = TxnStatus.CONFIRMED,
            app = QUICK_ADD_APP,
            rawExcerpt = null,
            parserVersion = QUICK_ADD_PARSER_VERSION,
        )
    }

    /** Edits the phone applies to the resulting transaction (category, account) via LedgerBook.edit. */
    fun quickAddEdits(req: QuickAddRequest): Map<String, String?> = buildMap {
        req.category?.let { put(TxnFields.CATEGORY, it) }
        req.account?.let { put(TxnFields.ACCOUNT, it) }
    }

    /** True when an Evidence came from a watch quick add. */
    fun isWatchEvidence(e: Evidence): Boolean = e.source == Source.MANUAL && e.sourceRef.startsWith(QUICK_ADD_REF_PREFIX)
}
