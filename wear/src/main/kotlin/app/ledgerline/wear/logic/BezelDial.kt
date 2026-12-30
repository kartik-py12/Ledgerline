package app.ledgerline.wear.logic

import kotlin.math.abs

/**
 * Turns rotary bezel / crown scroll pixels into amount steps for Quick add (design.md §4.3):
 * ₹1 steps below ₹100, ₹5 up to ₹500, ₹10 above. Each detent is one haptic tick; a fast spin
 * (several detents in quick succession) moves 5 steps per detent.
 *
 * Pure and immutable: [rotate] returns the next state plus what happened, so the UI can tick.
 * The amount is whole rupees on the dial; the request carries paise.
 */
object BezelDial {
    /** Scroll pixels per detent. A Galaxy Watch bezel click is one event; tune on the device (CI can't). */
    const val DEFAULT_PX_PER_DETENT: Float = 48f
    const val MAX_RUPEES: Long = 1_00_000
    const val FAST_WINDOW_MS: Long = 110
    const val FAST_AFTER: Int = 4
    const val FAST_MULTIPLIER: Int = 5

    data class State(
        val rupees: Long = 0,
        val residualPx: Float = 0f,
        val lastDetentAt: Long = 0,
        /** Detents in a row that came within [FAST_WINDOW_MS] of each other. */
        val run: Int = 0,
    ) {
        val paise: Long get() = rupees * 100
    }

    data class Result(val state: State, val detents: Int, val changed: Boolean, val hitLimit: Boolean)

    fun stepAt(rupees: Long): Long = when {
        rupees < 100 -> 1
        rupees < 500 -> 5
        else -> 10
    }

    /** One step up, snapping to the step grid (₹103 -> ₹105). */
    fun up(r: Long): Long {
        val s = stepAt(r)
        return minOf(MAX_RUPEES, (r / s + 1) * s)
    }

    /** One step down, snapping to the grid of the band below (₹100 -> ₹99, ₹103 -> ₹100, ₹500 -> ₹495). */
    fun down(r: Long): Long {
        if (r <= 0) return 0
        val s = stepAt(r - 1)
        return maxOf(0, ((r - 1) / s) * s)
    }

    /** Positive [deltaPx] (clockwise / scroll down) increases the amount. */
    fun rotate(state: State, deltaPx: Float, now: Long, pxPerDetent: Float = DEFAULT_PX_PER_DETENT): Result {
        require(pxPerDetent > 0f)
        val total = state.residualPx + deltaPx
        val detents = (total / pxPerDetent).toInt() // truncates toward zero
        val residual = total - detents * pxPerDetent
        if (detents == 0) return Result(state.copy(residualPx = residual), 0, changed = false, hitLimit = false)

        val fast = state.lastDetentAt > 0 && now - state.lastDetentAt <= FAST_WINDOW_MS
        val run = if (fast) state.run + abs(detents) else abs(detents)
        val perDetent = if (run > FAST_AFTER) FAST_MULTIPLIER else 1
        var r = state.rupees
        var hitLimit = false
        repeat(abs(detents) * perDetent) {
            val next = if (detents > 0) up(r) else down(r)
            if (next == r) hitLimit = true
            r = next
        }
        // At a limit the leftover pixels would only fight the next turn the other way.
        val keptResidual = if (hitLimit) 0f else residual
        return Result(State(r, keptResidual, now, run), detents, changed = r != state.rupees, hitLimit = hitLimit)
    }

    /** Touch buttons (+ / −) use the same grid. */
    fun nudge(state: State, increase: Boolean): State =
        state.copy(rupees = if (increase) up(state.rupees) else down(state.rupees), residualPx = 0f)

    fun set(state: State, rupees: Long): State = state.copy(rupees = rupees.coerceIn(0, MAX_RUPEES), residualPx = 0f)
}
