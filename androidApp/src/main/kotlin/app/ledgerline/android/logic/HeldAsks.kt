package app.ledgerline.android.logic

import app.ledgerline.hub.AskFrom

/**
 * Questions kept on the phone while the Mac can't answer ("Ask when my Mac is back",
 * hub-architecture.md section 10): at most [max], each for [ttlMs] (6 h). Sent in order once the
 * hub can take asks; the answer then arrives as a notification. In memory on purpose: a question
 * is personal text, and losing a held ask on a process restart is acceptable.
 */
class HeldAsks(private val now: () -> Long, private val max: Int = 5, private val ttlMs: Long = 6 * 3_600_000L) {
    data class Held(val text: String, val from: AskFrom, val lang: String?, val at: Long)

    private val items = ArrayDeque<Held>()

    @Synchronized fun add(text: String, from: AskFrom, lang: String?): Boolean {
        prune()
        val q = text.trim()
        if (q.isEmpty()) return false
        if (items.any { it.text.equals(q, ignoreCase = true) }) return true
        if (items.size >= max) return false
        items.addLast(Held(q.take(500), from, lang, now()))
        return true
    }

    @Synchronized fun next(): Held? { prune(); return items.removeFirstOrNull() }

    /** Back to the front (the Mac went away again mid-drain). */
    @Synchronized fun putBack(h: Held) { if (now() - h.at < ttlMs) items.addFirst(h) }

    @Synchronized fun size(): Int { prune(); return items.size }

    private fun prune() { items.removeAll { now() - it.at >= ttlMs } }
}
