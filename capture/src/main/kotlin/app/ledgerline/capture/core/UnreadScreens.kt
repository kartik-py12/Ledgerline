package app.ledgerline.capture.core

import app.ledgerline.parse.common.TextNorm
import app.ledgerline.parse.reader.UnreadText
import app.ledgerline.parse.screen.IgnoreReason
import app.ledgerline.parse.screen.RuleEngine
import app.ledgerline.parse.screen.ScreenNode
import app.ledgerline.parse.screen.ScreenResult
import app.ledgerline.parse.screen.ScreenSnapshot

/**
 * Decides what happens to a payment app's screen no rule could read (hub-architecture.md §9.1):
 * whether to look at it at all, whether its text has to come from a picture, and when that text
 * has settled and is new enough to send to the reader. It judges facts only (a password field, a
 * number on the screen, the same content twice), never what the screen means. Android-free.
 */
class UnreadScreens(
    private val store: CaptureStore,
    private val sink: UnreadTextSink,
    /** Screens sent a day. The reader's own daily cap is shared with mails, so browsing an app must not use it up. */
    private val dailyCap: Int = 60,
) {
    enum class Source { NONE, TREE, PICTURE }

    /** What the caller does next: look at the same window again in [LOOK_AGAIN_MS], or leave it. */
    enum class Next { LOOK_AGAIN, DONE }

    private class Seen(val pkg: String, val numbers: List<String>, val words: Set<String>, val at: Long)

    private var last: Seen? = null
    private var looks = 0
    private val sent = ArrayList<Seen>()

    /**
     * Where the text of this screen can come from. NONE for a screen a rule already read, one with a
     * password field or a focused input (something is being typed), and the UPI PIN page.
     */
    fun source(res: ScreenResult?, tree: ScreenNode, typing: Boolean, activity: String?): Source {
        if (res == null || res is ScreenResult.Matched) return Source.NONE
        if (res is ScreenResult.Ignored && (res.reason == IgnoreReason.SENSITIVE_SCREEN || res.reason == IgnoreReason.EXCLUDED)) return Source.NONE
        if (typing || isPinPage(activity)) return Source.NONE
        val snap = ScreenSnapshot.of(tree)
        if (snap.hadPasswordNode) return Source.NONE
        if (UnreadTexts.hasAmount(snap.text)) return Source.TREE
        // Only what the nodes show counts. Descriptions don't: an app that hides its text can still label
        // every part of the screen for its own tests ("transactionStatusSuccessRoot").
        return if (shownChars(tree) < HIDDEN_TEXT_CHARS) Source.PICTURE else Source.NONE
    }

    private fun shownChars(n: ScreenNode): Int = (n.text?.trim()?.length ?: 0) + n.children.sumOf(::shownChars)

    fun treeText(tree: ScreenNode): String = ScreenSnapshot.of(tree).text

    /**
     * Takes one look's [text]. It is sent once two looks in a row agree (a result screen first shows
     * an animation), if the same content wasn't sent in the last ten minutes.
     */
    @Synchronized
    fun look(pkg: String, text: String, now: Long): Next {
        if (!store.state().allows(pkg, now) || RuleEngine.SENSITIVE.containsMatchIn(text)) { last = null; return Next.DONE }
        val seen = Seen(pkg, numbers(text), TextNorm.key(text).split(' ').filter { it.isNotEmpty() }.toSet(), now)
        val before = last
        if (before == null || before.pkg != pkg || now - before.at > SAME_VISIT_MS) looks = 0
        last = seen
        looks++
        if (before == null || !same(before, seen) || now - before.at > SAME_VISIT_MS) return if (looks < MAX_LOOKS) Next.LOOK_AGAIN else Next.DONE
        looks = 0
        if (seen.numbers.isEmpty()) return Next.DONE
        sent.removeAll { now - it.at > RESEND_MS }
        if (sent.any { same(it, seen) }) return Next.DONE
        val checking = (store.state().balanceCheckUntil ?: 0) > now
        if (!store.takeScreenRead(now, if (checking) dailyCap + CHECK_EXTRA else dailyCap)) return Next.DONE
        sent += seen
        UnreadText.screen(pkg, text, now)?.let(sink::submit)
        return Next.DONE
    }

    /** Same numbers and nearly the same words: text recognition can read a letter differently each time. */
    private fun same(a: Seen, b: Seen): Boolean {
        if (a.pkg != b.pkg || a.numbers != b.numbers) return false
        val all = a.words.union(b.words)
        return all.isEmpty() || a.words.intersect(b.words).size >= all.size * 0.8
    }

    companion object {
        const val LOOK_AGAIN_MS = 1_200L
        /** More screens a day while the owner runs the nightly balance check. */
        private const val CHECK_EXTRA = 20
        private const val MAX_LOOKS = 6
        private const val SAME_VISIT_MS = 10_000L
        private const val RESEND_MS = 10 * 60_000L
        private const val HIDDEN_TEXT_CHARS = 80
        /** Numbers that could be an amount: not a clock, a percentage, a date or part of a longer token. */
        private val NUMBER = Regex("""(?<![0-9A-Za-z:.,/\-])[^\s0-9A-Za-z]?[A-Za-z]{0,3}\.?\s?[0-9][0-9,]*(?:\.[0-9]{1,2})?(?![0-9A-Za-z:/%\-])""")

        internal fun numbers(text: String): List<String> =
            NUMBER.findAll(text).map { m -> m.value.filter { it.isDigit() || it == '.' }.trim('.') }.filter { it.isNotEmpty() }.toList()

        /** A window event's class that names an activity. A dialog or popup (android.*) on top of the PIN page doesn't change which page it is. */
        fun isActivity(className: String): Boolean = '.' in className && !className.startsWith("android.") && !className.startsWith("androidx.")

        /** The page where the owner types the UPI PIN comes from NPCI's library inside every UPI app; it may not flag its field as a password. */
        fun isPinPage(activity: String?): Boolean = activity != null && activity.startsWith("org.npci.")
    }
}

/** Counts one screen sent to the reader today; false when [cap] is used up. */
internal fun CaptureStore.takeScreenRead(now: Long, cap: Int): Boolean {
    var ok = false
    updateState { s ->
        val day = CaptureState.dayKey(now)
        val n = if (s.readDay == day) s.readCount else 0
        ok = n < cap
        if (ok) s.copy(readDay = day, readCount = n + 1) else s
    }
    return ok
}
