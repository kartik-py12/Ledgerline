package app.ledgerline.wear.logic

/** One arc of the Today ring, clockwise from 12 o'clock. */
data class RingArc(val role: Role, val sweepDeg: Float) {
    /** TRACK: the empty ring (night2). LEFT: what's left (lime). OVER: the overspend (tangerine). */
    enum class Role { TRACK, LEFT, OVER }
}

/**
 * What the Today ring draws (design.md §2.9), shared by the app's ring, the tile and the previews so
 * all three agree. Progress drains as money is spent; once over, the lime is gone entirely and a
 * tangerine arc shows the overspend (as a share of the day's safe-to-spend, at most one turn), so the
 * ring never reads "plenty left" on an over day (ui-review.md finding 4).
 */
object RingModel {
    fun arcs(leftFraction: Float, overFraction: Float): List<RingArc> = buildList {
        add(RingArc(RingArc.Role.TRACK, 360f))
        when {
            overFraction > 0f -> add(RingArc(RingArc.Role.OVER, 360f * overFraction.coerceAtMost(1f)))
            leftFraction > 0f -> add(RingArc(RingArc.Role.LEFT, 360f * leftFraction.coerceAtMost(1f)))
        }
    }
}
