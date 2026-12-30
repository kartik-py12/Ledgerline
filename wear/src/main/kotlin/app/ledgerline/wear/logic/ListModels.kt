package app.ledgerline.wear.logic

import app.ledgerline.sync.AffordReply
import app.ledgerline.sync.GoalDto
import app.ledgerline.sync.GoalsDto
import app.ledgerline.sync.RecentDto
import app.ledgerline.sync.TxnDto
import app.ledgerline.sync.WatchDirection
import app.ledgerline.sync.WatchLane
import app.ledgerline.sync.WatchTxnStatus
import app.ledgerline.sync.WishDto

/** One line of the Recent list (design.md §4.2). */
sealed interface RecentLine {
    data class Header(val text: String) : RecentLine
    data class Row(
        val id: String,
        val payee: String,
        /** Two-letter monogram for the stamp ("CC" for Campus Canteen); emoji are never rendered. */
        val monogram: String,
        val time: String,
        val amount: String,
        val credit: Boolean,
        /** Failed or reversed: drawn struck through, with [tag]. */
        val struck: Boolean,
        val tag: String?,
        /** True for a quick add the phone hasn't confirmed yet. */
        val waiting: Boolean,
        val needsReview: Boolean,
        /** Time, category, account: one per line on the detail screen, so nothing wraps on a dangling "·". */
        val detailParts: List<String>,
    ) : RecentLine {
        /** The same items on one line (TalkBack). */
        val detail: String get() = detailParts.joinToString(" · ")
    }
    data class Empty(val text: String) : RecentLine
}

object RecentModel {
    /** A quick add the phone hasn't got yet (short enough for one row line; the row also shows a hollow dot). */
    const val WAITING_TAG: String = "Not synced yet"

    /**
     * Header per day ("Today · ₹194"), rows newest first. [pending] quick adds go on top of today,
     * marked waiting. Day totals count confirmed and pending debits only.
     */
    fun lines(
        dto: RecentDto?,
        pending: List<QuickAddQueue.PendingAdd>,
        now: Long,
        fmt: WatchFormat = WatchFormat.IST,
        categoryNames: Map<String, String> = emptyMap(),
        /** The phone's day-to-day spend today (TodayDto.spent: bills and transfers excluded), plus queued adds. */
        todaySpent: Long? = null,
    ): List<RecentLine> {
        val known = dto?.items.orEmpty()
        val knownIds = known.map { it.id }.toSet()
        // Rejected items are shown elsewhere; a confirmed one disappears once the phone's list has its row.
        val local = pending.filter { p ->
            when (p.stage) {
                QuickAddQueue.Stage.REJECTED -> false
                QuickAddQueue.Stage.CONFIRMED -> p.txnId == null || p.txnId !in knownIds
                else -> true
            }
        }.map { p ->
            TxnDto(
                id = "pending_" + p.clientId, direction = p.request.direction, amount = p.request.amount,
                counterparty = p.request.note ?: categoryNames[p.request.category] ?: "Quick add",
                category = p.request.category, categoryName = categoryNames[p.request.category], time = p.request.createdAt,
                status = WatchTxnStatus.PENDING, fromWatch = true,
            ) to (p.stage != QuickAddQueue.Stage.CONFIRMED)
        }
        val all = (local + known.map { it to false })
            .sortedWith(compareByDescending<Pair<TxnDto, Boolean>> { it.first.time }.thenBy { it.first.id })
        val todayHeader = "Today · " + fmt.amount(todaySpent ?: 0)
        if (all.isEmpty()) return listOf(RecentLine.Header(todayHeader), RecentLine.Empty("No payments today."))

        val out = ArrayList<RecentLine>()
        val today = fmt.date(now)
        val byDay = all.groupBy { fmt.date(it.first.time) }
        if (today !in byDay) {
            out.add(RecentLine.Header(todayHeader))
            out.add(RecentLine.Empty("No payments today."))
        }
        for ((day, rows) in byDay) {
            val listed = rows.map { it.first }.filter { it.direction == WatchDirection.DEBIT && counts(it.status) }.sumOf { it.amount }
            val spent = if (day == today && todaySpent != null) todaySpent else listed
            val label = fmt.dayLabel(rows.first().first.time, now)
            out.add(RecentLine.Header(if (spent > 0) "$label · ${fmt.amount(spent)}" else "$label · no spend"))
            rows.forEach { (t, waiting) -> out.add(row(t, waiting, now, fmt, sameDay = day == today)) }
        }
        return out
    }

    private fun counts(s: WatchTxnStatus) = s == WatchTxnStatus.CONFIRMED || s == WatchTxnStatus.PENDING

    fun row(t: TxnDto, waiting: Boolean, now: Long, fmt: WatchFormat, sameDay: Boolean = true): RecentLine.Row {
        val payee = t.counterparty?.takeIf { it.isNotBlank() }?.let(::titleCase) ?: t.categoryName ?: "Payment"
        val struck = t.status == WatchTxnStatus.FAILED || t.status == WatchTxnStatus.REVERSED
        val tag = when {
            t.status == WatchTxnStatus.FAILED -> "DECLINED"
            t.status == WatchTxnStatus.REVERSED -> "REVERSED"
            waiting -> WAITING_TAG
            t.needsReview -> "needs review"
            else -> null
        }
        val credit = t.direction == WatchDirection.CREDIT
        val amount = (if (credit) "+" else "") + fmt.amount(t.amount)
        val time = if (sameDay) fmt.timeShort(t.time) else fmt.dayLabel(t.time, now)
        val detail = listOfNotNull(fmt.time12(t.time), t.categoryName ?: "Needs a category", t.account)
        return RecentLine.Row(t.id, payee, monogram(payee), time, amount, credit, struck, tag, waiting, t.needsReview, detail)
    }

    /** "CAMPUS CANTEEN" -> "Campus Canteen"; keeps short all-caps brands like "SBI". */
    fun titleCase(s: String): String = s.trim().split(Regex("\\s+")).joinToString(" ") { w ->
        if (w.length <= 3 && w.all { it.isUpperCase() || it.isDigit() }) w
        else w.lowercase().replaceFirstChar { it.uppercase() }
    }

    fun monogram(name: String): String {
        val words = name.split(Regex("[^A-Za-z0-9]+")).filter { it.isNotEmpty() }
        return when {
            words.isEmpty() -> "•"
            words.size == 1 -> words[0].take(2).uppercase()
            else -> (words[0].take(1) + words[1].take(1)).uppercase()
        }
    }
}

/** Goals and wishlist lines (design.md §4.4). */
object GoalsModel {
    /**
     * [detail]: "₹33,655 of ₹90,000" in whole rupees (saved rounded down, so progress never reads more
     * than it is); [dateLine]: "by 1 May" on its own line; [percentText] goes inside the mini arc.
     */
    data class GoalLine(val id: String, val name: String, val monogram: String, val percent: Int, val fraction: Float, val savedText: String, val targetText: String, val dateLine: String?) {
        val percentText: String get() = "$percent%"
        val detail: String get() = "$savedText of $targetText"
        /** [detail] that, when it has to wrap, breaks only before "of" ("₹33,655" / "of ₹90,000"). */
        val detailWrapping: String get() = "$savedText of\u00A0$targetText"
    }
    /** [stamp]: the lane word set as a stamp ("BUY NOW"), lime for Buy now. */
    data class WishLine(val id: String, val name: String, val price: Long, val priceText: String, val lane: WatchLane, val laneText: String, val note: String) {
        val stamp: String get() = laneText.uppercase()
    }

    fun goals(dto: GoalsDto?, fmt: WatchFormat = WatchFormat.IST): List<GoalLine> = dto?.goals.orEmpty().map { g -> goal(g, fmt) }

    fun goal(g: GoalDto, fmt: WatchFormat): GoalLine {
        val pct = g.percent.coerceIn(0, 100)
        return GoalLine(g.id, g.name, RecentModel.monogram(g.name), pct, pct / 100f, fmt.floorRupees(g.saved), fmt.whole(g.target), fmt.shortDateIso(g.targetDate)?.let { "by $it" })
    }

    fun wishes(dto: GoalsDto?, fmt: WatchFormat = WatchFormat.IST): List<WishLine> = orderedWishes(dto?.wishes.orEmpty()).map { w -> wish(w, fmt) }

    /** Buy now first, then Plan, Someday, unknown, as the phone's lanes read; the phone's order (most wanted first) within a lane. */
    fun orderedWishes(wishes: List<WishDto>): List<WishDto> = wishes.sortedBy { laneRank(it.lane) }

    private fun laneRank(l: WatchLane): Int = when (l) {
        WatchLane.BUY_NOW -> 0
        WatchLane.PLAN -> 1
        WatchLane.SOMEDAY -> 2
        WatchLane.UNKNOWN -> 3
    }

    fun laneText(l: WatchLane): String = when (l) {
        WatchLane.BUY_NOW -> "Buy now"
        WatchLane.PLAN -> "Plan"
        WatchLane.SOMEDAY -> "Someday"
        WatchLane.UNKNOWN -> "Ask"
    }

    fun wish(w: WishDto, fmt: WatchFormat): WishLine {
        val note = when (w.lane) {
            WatchLane.PLAN -> planLine(w.dailySetAside, w.readyBy, fmt)
            WatchLane.BUY_NOW -> "Fits today's room"
            WatchLane.SOMEDAY -> "Years away at today's pace".takeIf { yearsAway(w.reason) } ?: "Someday"
            WatchLane.UNKNOWN -> ""
        }
        return WishLine(w.id, w.name, w.price, fmt.whole(w.price), w.lane, laneText(w.lane), note)
    }

    /** "₹260 a day → yours by 18 May", the phone planner's figures in its rounding. */
    fun planLine(dailySetAside: Long?, readyBy: String?, fmt: WatchFormat): String =
        listOfNotNull(dailySetAside?.let { "${fmt.whole(it)} a day" }, fmt.shortDateIso(readyBy)?.let { "yours by $it" }).joinToString(" → ")

    /** design.md §7: Someday reasons over 60 months read "Years away at today's pace". */
    fun yearsAway(reason: String): Boolean {
        val m = Regex("about (\\d+) months").find(reason) ?: return false
        return (m.groupValues[1].toIntOrNull() ?: 0) > 60
    }

    /**
     * The answer screen for a "Can I buy it?" reply: the stamp, the headline and the room, every figure in
     * whole rupees as the phone writes them. [reason] only where it adds a why (Someday, unknown); for Buy
     * now and Plan it repeats the same figures in another format, so it is left out.
     */
    data class AffordUi(val title: String, val lane: WatchLane, val laneText: String, val headline: String, val roomLine: String, val reason: String?, val canStartSaving: Boolean)

    fun afford(r: AffordReply, fmt: WatchFormat = WatchFormat.IST): AffordUi {
        val headline = when (r.lane) {
            WatchLane.BUY_NOW -> "Yes. It fits."
            WatchLane.PLAN -> planLine(r.dailySetAside, r.readyBy, fmt)
            WatchLane.SOMEDAY -> if (r.shortfall > 0) "${fmt.whole(r.shortfall)} short" else "Not yet"
            WatchLane.UNKNOWN -> r.reason
        }
        val room = "Today's room → ${fmt.whole(r.safeAfter)}"
        val reason = when (r.lane) {
            WatchLane.BUY_NOW, WatchLane.PLAN -> null
            WatchLane.SOMEDAY -> r.reason.takeIf { it.isNotBlank() }
            WatchLane.UNKNOWN -> null // already the headline
        }
        return AffordUi("${r.item} · ${fmt.whole(r.price)}", r.lane, laneText(r.lane), headline, room, reason, canStartSaving = r.lane == WatchLane.PLAN)
    }
}
