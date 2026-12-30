package app.ledgerline.capture.core

/**
 * When to look at a screen that keeps changing: [quietMs] after its last change, but never later than
 * [maxWaitMs] after the first one. Without the limit a page that animates for as long as it is open
 * (Slice's payment result) is never looked at. Android-free; call from one thread.
 */
class Settle(private val quietMs: Long, private val maxWaitMs: Long) {
    private var since: Long? = null

    /** A change at [now]: how long to wait from now before looking. */
    fun changed(now: Long): Long {
        // A first change long ago belongs to a look that never happened.
        val first = since?.takeIf { now - it in 0..maxWaitMs * 4 } ?: now.also { since = it }
        return minOf(quietMs, (first + maxWaitMs - now).coerceAtLeast(0))
    }

    /** The screen was looked at. */
    fun looked() { since = null }
}
