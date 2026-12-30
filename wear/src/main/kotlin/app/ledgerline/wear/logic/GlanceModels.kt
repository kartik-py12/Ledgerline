package app.ledgerline.wear.logic

import app.ledgerline.sync.TodayDto

/** Complication content (design.md §4.8): "₹290" / "left", ranged 0..safe. */
data class ComplicationUi(
    val text: String,
    val title: String,
    /** RANGED_VALUE: value, min, max in rupees (floats, as the complication API takes). */
    val value: Float,
    val min: Float,
    val max: Float,
    val over: Boolean,
    val contentDescription: String,
)

object ComplicationModel {
    fun of(dto: TodayDto?, now: Long, pendingSpent: Long = 0, fmt: WatchFormat = WatchFormat.IST): ComplicationUi {
        if (dto == null || dto.asOf <= 0) return ComplicationUi("₹–", "left", 0f, 0f, 1f, false, "Ledgerline: waiting for your phone")
        val newDay = dto.date.isNotEmpty() && dto.date != fmt.date(now).toString()
        val safe = maxOf(0L, dto.safeToSpend)
        val left = dto.left - maxOf(0L, pendingSpent)
        val over = left < 0
        val max = maxOf(safe, 1L) / 100f
        val value = (left.coerceIn(0L, safe)) / 100f
        val text = fmt.compact(left)
        val title = when {
            newDay -> "old"
            over -> "over"
            else -> "left"
        }
        val cd = if (over) "Over today by ${fmt.spoken(-left)}" else "Safe to spend left today, ${fmt.spoken(left)}"
        return ComplicationUi(text, title, value, 0f, max, over, cd)
    }

    /** Preview shown in the watch face editor: the design's sample numbers. */
    val PREVIEW: ComplicationUi = ComplicationUi("₹290", "left", 290.59f, 0f, 484.59f, false, "Safe to spend left today, 290 rupees")
}

/** Tile content (design.md §4.7). */
data class TileUi(
    val leftFraction: Float,
    val overFraction: Float,
    val centre: String,
    val caption: String,
    val over: Boolean,
    val paused: Boolean,
    /** Bottom text when paused ("Paused · tap to resume") or the capture word otherwise. */
    val captureLine: String,
    val askVisible: Boolean,
    val stale: String?,
    val loading: Boolean,
    val contentDescription: String,
)

object TileModel {
    /** Clickable ids the tile sends back in its next request (state.lastClickableId). */
    const val CLICK_RESUME: String = "resume"
    const val CLICK_OPEN_CAPTURE: String = "capture"
    const val CLICK_ADD: String = "add"
    const val CLICK_ASK: String = "ask"
    const val CLICK_OPEN: String = "open"

    fun of(dto: TodayDto?, now: Long, phoneReachable: Boolean, pendingSpent: Long = 0, pendingCount: Int = 0, fmt: WatchFormat = WatchFormat.IST): TileUi {
        val t = TodayModel.of(dto, now, phoneReachable, pendingSpent, pendingCount, fmt)
        val loading = t.state == TodayUi.State.LOADING
        val over = t.state == TodayUi.State.OVER
        val centre = if (loading) "₹–" else (t.hero.sign + t.hero.rupees)
        val caption = when {
            loading -> "Open on phone"
            over -> "over today"
            else -> "left today"
        }
        val captureLine = when {
            t.capture.paused -> "Paused · tap to resume"
            else -> t.capture.word
        }
        return TileUi(t.leftFraction, t.overFraction, centre, caption, over, t.capture.paused, captureLine,
            t.mac.askVisible && !loading, t.staleLabel, loading, t.contentDescription)
    }
}
