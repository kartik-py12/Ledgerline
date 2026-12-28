package app.ledgerline.capture.core

/**
 * A result screen re-renders many times (animations, content changes, the owner coming back to
 * it). The rule engine's dedupeKey has no time in it; this keeps one emission per key for [ttlMs].
 * The matcher would drop exact duplicates anyway; this keeps the evidence table and the counter honest.
 */
class ScreenDeduper(private val ttlMs: Long = 10 * 60_000L, private val maxKeys: Int = 200) {
    private val seen = LinkedHashMap<String, Long>()

    @Synchronized
    fun shouldEmit(key: String, now: Long): Boolean {
        seen.entries.removeAll { now - it.value > ttlMs }
        val last = seen[key]
        if (last != null && now - last <= ttlMs) return false
        seen[key] = now
        while (seen.size > maxKeys) seen.remove(seen.keys.first())
        return true
    }
}
