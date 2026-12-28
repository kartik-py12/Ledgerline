package app.ledgerline.capture.core

import app.ledgerline.core.Source
import app.ledgerline.core.TxnStatus
import app.ledgerline.parse.notification.NotificationParser
import app.ledgerline.parse.notification.NotificationText
import app.ledgerline.parse.screen.RuleEngine
import app.ledgerline.parse.screen.ScreenNode
import app.ledgerline.parse.screen.ScreenResult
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
) {
    /** Packages the accessibility service listens to. */
    val screenPackages: Set<String> = engine.packages + GENERIC_SCREEN_PACKAGES

    fun wantsScreen(packageName: String, now: Long): Boolean =
        packageName in screenPackages && store.state().allows(packageName, now)

    fun wantsNotification(packageName: String, now: Long): Boolean =
        packageName in notifications.packages && store.state().allows(packageName, now)

    fun onScreen(packageName: String, root: ScreenNode, now: Long): ScreenResult? {
        if (!wantsScreen(packageName, now)) return null
        val res = engine.evaluate(packageName, root, now)
        store.updateHealth { it.recordScreen(res, now) }
        if (res is ScreenResult.Matched && deduper.shouldEmit(res.dedupeKey, now)) {
            sink.submit(res.parsed)
            if (res.parsed.evidence.status != TxnStatus.FAILED) store.updateState { it.countedOne(now) }
        }
        return res
    }

    fun onNotification(n: NotificationText, now: Long): TextResult? {
        if (!wantsNotification(n.packageName, now)) return null
        val res = notifications.parse(n)
        store.updateHealth { it.recordText(Source.NOTIFICATION, res, now) }
        if (res is TextResult.Matched) {
            res.items.forEach(sink::submit)
            if (res.items.any { it.evidence.status != TxnStatus.FAILED }) store.updateState { it.countedOne(now) }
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
