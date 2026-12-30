package app.ledgerline.wear.logic

import app.ledgerline.sync.TodayDto

/** Everything the Today ring screen draws, computed from the cached DTO (design.md §4.1). */
data class TodayUi(
    val state: State,
    /** Share of today's safe-to-spend still left, 0..1 (the ring drains as you spend). */
    val leftFraction: Float,
    /** When over: overspend as a share of safe-to-spend, 0..1, drawn in tangerine from 12 o'clock. */
    val overFraction: Float,
    val hero: WatchFormat.HeroParts,
    /** Line under the hero: "left of ₹484.59" or "over today". */
    val heroCaption: String,
    /** "Saved ₹421.57 · 9 days", or null. */
    val savedLine: String?,
    val streakDays: Int,
    val capture: CaptureStatus,
    val mac: MacStatus,
    /** "as of 7:30 PM" when the numbers may be old, else null. */
    val staleLabel: String?,
    /** "₹30 waiting for phone" while quick adds are queued. */
    val pendingNote: String?,
    val smallWin: String?,
    val contentDescription: String,
) {
    enum class State { LOADING, NORMAL, OVER }
    val stale: Boolean get() = staleLabel != null
}

object TodayModel {
    /** Data older than this, with the phone out of reach, is shown as stale. */
    const val STALE_AFTER_MS: Long = 30 * 60 * 1000L

    /**
     * @param pendingSpent paise of watch quick adds the phone hasn't reflected yet; they drain the ring
     *   at once, so the owner sees the effect of Add immediately (optimistic, reconciled on the next DTO).
     */
    fun of(
        dto: TodayDto?,
        now: Long,
        phoneReachable: Boolean,
        pendingSpent: Long = 0,
        pendingCount: Int = 0,
        fmt: WatchFormat = WatchFormat.IST,
    ): TodayUi {
        val capture = CaptureStatusModel.of(dto?.captureState, now, fmt)
        val mac = MacStatusModel.of(dto?.macState, now, fmt)
        val pendingNote = if (pendingCount > 0) "${fmt.amount(pendingSpent)} waiting for phone" else null
        if (dto == null || dto.asOf <= 0) {
            return TodayUi(TodayUi.State.LOADING, 0f, 0f, fmt.hero(0), "Open Ledgerline on your phone", null, 0,
                capture, mac, null, pendingNote, null, "Waiting for your phone")
        }
        val safe = maxOf(0L, dto.safeToSpend)
        val left = dto.left - maxOf(0L, pendingSpent)
        val over = left < 0
        val leftFraction = when {
            over -> 0f
            safe == 0L -> 0f
            else -> (left.toDouble() / safe).coerceIn(0.0, 1.0).toFloat()
        }
        val overFraction = when {
            !over -> 0f
            safe == 0L -> 1f
            else -> (-left.toDouble() / safe).coerceIn(0.0, 1.0).toFloat()
        }
        val hero = fmt.hero(left)
        val caption = if (over) "over today" else "left of ${fmt.amount(safe)}"
        val saved = when {
            dto.saveToday > 0 || dto.savedToday > 0 ->
                "Saved ${fmt.amount(dto.savedToday)}" + if (dto.streak > 0) " · ${days(dto.streak)}" else ""
            dto.streak > 0 -> "Saving streak · ${days(dto.streak)}"
            else -> null
        }
        val newDay = dto.date.isNotEmpty() && dto.date != fmt.date(now).toString()
        val oldAndUnreachable = !phoneReachable && now - dto.asOf > STALE_AFTER_MS
        val staleLabel = if (newDay || oldAndUnreachable) fmt.asOf(dto.asOf, now) else null
        val cd = buildString {
            append(if (over) "Over today by ${fmt.spoken(-left)}" else "Safe to spend today, ${fmt.spoken(left)} left of ${fmt.spoken(safe)}")
            saved?.let { append(". ").append(it) }
            staleLabel?.let { append(". ").append(it) }
            append(". ").append(capture.word)
        }
        return TodayUi(
            state = if (over) TodayUi.State.OVER else TodayUi.State.NORMAL,
            leftFraction = leftFraction,
            overFraction = overFraction,
            hero = hero,
            heroCaption = caption,
            savedLine = saved,
            streakDays = dto.streak,
            capture = capture,
            mac = mac,
            staleLabel = staleLabel,
            pendingNote = pendingNote,
            smallWin = dto.smallWin,
            contentDescription = cd,
        )
    }

    private fun days(n: Int) = if (n == 1) "1 day" else "$n days"
}
