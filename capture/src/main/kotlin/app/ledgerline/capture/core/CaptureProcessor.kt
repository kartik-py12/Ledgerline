package app.ledgerline.capture.core

import app.ledgerline.core.Source
import app.ledgerline.core.TxnStatus
import app.ledgerline.parse.notification.NotificationParser
import app.ledgerline.parse.notification.NotificationText
import app.ledgerline.parse.screen.RuleEngine
import app.ledgerline.parse.screen.ScreenNode
import app.ledgerline.parse.screen.ScreenResult
import app.ledgerline.parse.health.HealthState
import app.ledgerline.parse.reader.UnreadText
import app.ledgerline.parse.text.TextResult

/**
 * The Android-free heart of the two live capture sources. Services call it with an already
 * flattened screen or an extracted notification; it applies pause/quiet, runs the parsers,
 * updates health and the day counter, and hands Evidence to the sink.
 */
class CaptureProcessor(
    private val store: CaptureStore,
    private val sink: EvidenceSink,
    val engine: RuleEngine = RuleEngine.withOverrides(store.screenRuleOverrides()),
    val notifications: NotificationParser = NotificationParser(),
    private val deduper: ScreenDeduper = ScreenDeduper(),
    /** Health counters are kept in memory and written at most this often (review finding 18). */
    private val healthFlushMs: Long = 30_000,
    /** At most one screen evaluation per package this often; later ones are delayed, never dropped. */
    private val screenGapMs: Long = 1_500,
    /** Texts of allowed payment apps that no template understood. */
    private val unread: UnreadTextSink = UnreadTextSink.NONE,
) {
    private val health = HealthBuffer(store, healthFlushMs)
    private val lastScreen = HashMap<String, Long>()
    /** Screens no rule read: what to do with them, and their way to the reader. */
    val unreadScreens = UnreadScreens(store, unread)

    /**
     * How long to wait before evaluating [packageName]'s window again (0 = now). Screens with
     * timers or carousels fire content events every half second; each evaluation flattens up to 600
     * nodes and runs every rule, so the service waits this long and then reads the latest window,
     * which keeps the final (result) screen.
     */
    @Synchronized
    fun screenDelay(packageName: String, now: Long): Long {
        val last = lastScreen[packageName] ?: return 0
        return (last + screenGapMs - now).coerceAtLeast(0)
    }

    /** Writes buffered health counters now (the services call it when they stop). */
    fun flushHealth() = health.flush()
    /** Packages the accessibility service listens to. */
    val screenPackages: Set<String> = engine.packages + GENERIC_SCREEN_PACKAGES

    fun wantsScreen(packageName: String, now: Long): Boolean =
        packageName in screenPackages && store.state().allows(packageName, now)

    /** The owner is running the balance check right now. */
    fun checkingBalances(now: Long): Boolean = (store.state().balanceCheckUntil ?: 0) > now

    /** Whether the page in front during the balance check could be opened at all; the check tells the owner. */
    fun balancePage(hidden: Boolean, now: Long) {
        val h = hidden && checkingBalances(now)
        if (store.state().balancePageHidden != h) store.updateState { it.copy(balancePageHidden = h) }
    }

    fun wantsNotification(packageName: String, now: Long): Boolean =
        packageName in notifications.packages && store.state().allows(packageName, now)

    fun onScreen(packageName: String, root: ScreenNode, now: Long): ScreenResult? {
        if (!wantsScreen(packageName, now)) return null
        synchronized(this) { lastScreen[packageName] = now }
        val res = engine.evaluate(packageName, root, now)
        val fresh = res is ScreenResult.Matched && deduper.shouldEmit(res.dedupeKey, now)
        // A re-render of a result screen already read is the same sighting: counting it again skewed
        // the match rate and could raise a false "layout changed" (review finding 18).
        if (res !is ScreenResult.Matched || fresh) health.record(now, urgent = fresh) { it.recordScreen(res, now) }
        if (fresh) {
            res as ScreenResult.Matched
            sink.submit(res.parsed)
            if (res.parsed.evidence.status != TxnStatus.FAILED) store.updateState { it.countedOne(now) }
        }
        return res
    }

    fun onNotification(n: NotificationText, now: Long): TextResult? {
        if (!wantsNotification(n.packageName, now)) return null
        val res = notifications.parse(n)
        health.record(now, urgent = res is TextResult.Matched) { it.recordText(Source.NOTIFICATION, res, now) }
        if (res is TextResult.Matched) {
            res.items.forEach(sink::submit)
            if (res.items.any { it.evidence.status != TxnStatus.FAILED }) store.updateState { it.countedOne(now) }
        } else if (n.packageName !in notifications.engine.smsPackagesView && UnreadTexts.worthReading(res, listOfNotNull(n.title, n.bigText, n.text).joinToString(" "))) {
            // Payment apps only: an SMS app also shows personal messages, which never leave the phone.
            UnreadText.of(n)?.let(unread::submit)
        }
        return res
    }

    companion object {
        /**
         * UPI apps without their own rule that the generic fallback reads (must also be listed in
         * res/xml/accessibility_service_config.xml). Package names to confirm on the phone.
         */
        val GENERIC_SCREEN_PACKAGES: Set<String> = setOf("com.dreamplug.androidapp", "com.mobikwik_new")
    }
}

/**
 * Health counter updates kept in memory and applied to the store in one write, at most every
 * [flushMs] (or at once for a capture, so "last seen" is current when it matters). Updates are kept
 * as functions, not a copy of the state, so a flush merges with what others wrote meanwhile (the
 * Gmail worker records its own source).
 */
class HealthBuffer(private val store: CaptureStore, private val flushMs: Long, private val maxPending: Int = 200) {
    private val pending = ArrayList<(HealthState) -> HealthState>()
    private var lastFlush = Long.MIN_VALUE
    /** Store writes so far (for tests). */
    @Volatile var writes = 0
        private set

    @Synchronized
    fun record(now: Long, urgent: Boolean = false, f: (HealthState) -> HealthState) {
        pending += f
        if (lastFlush == Long.MIN_VALUE) lastFlush = now
        if (urgent || pending.size >= maxPending || now - lastFlush >= flushMs) { flushLocked(); lastFlush = now }
    }

    @Synchronized
    fun flush() = flushLocked()

    private fun flushLocked() {
        if (pending.isEmpty()) return
        val batch = pending.toList()
        pending.clear()
        store.updateHealth { h -> batch.fold(h) { acc, f -> f(acc) } }
        writes++
    }
}
