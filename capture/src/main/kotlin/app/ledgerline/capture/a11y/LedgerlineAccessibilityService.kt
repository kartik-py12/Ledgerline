package app.ledgerline.capture.a11y

import android.accessibilityservice.AccessibilityService
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import app.ledgerline.capture.CaptureRuntime
import app.ledgerline.capture.core.CaptureProcessor
import app.ledgerline.capture.core.NodeFlattener
import app.ledgerline.capture.core.NodeSource
import app.ledgerline.capture.core.UnreadScreens
import app.ledgerline.capture.core.hasPassword

/**
 * Reads the payment result screen of allowlisted UPI apps. What it does:
 * - listens only to window-state / window-content events from packages in
 *   res/xml/accessibility_service_config.xml (and re-checks the package here);
 * - honours the pause and the owner's quiet list before touching the window;
 * - waits [DEBOUNCE_MS] after the last event (screens render in bursts), then flattens the active
 *   window on a background thread, skipping password nodes without reading them;
 * - hands the tree to the rule engine and any Evidence to the app's sink;
 * - for a screen no rule read, takes its text from the tree or, when the app puts none there, from
 *   a picture of that window ([ScreenPicture]), and passes it on for the reader ([UnreadScreens]).
 * It never performs actions, gestures or global actions, and keeps no screen text or picture itself.
 */
class LedgerlineAccessibilityService : AccessibilityService() {
    private lateinit var thread: HandlerThread
    private lateinit var worker: Handler
    @Volatile private var processor: CaptureProcessor? = null
    private val pendingPackage = java.util.concurrent.atomic.AtomicReference<String?>(null)
    private val captureRunnable = Runnable { captureNow() }
    /** The activity each package last opened, to recognise the UPI PIN page. */
    private val activities = java.util.concurrent.ConcurrentHashMap<String, String>()
    private var picture: ScreenPicture? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        thread = HandlerThread("ledgerline-a11y").also { it.start() }
        worker = Handler(thread.looper)
        // Rules (JSON) load on the worker thread, not the main thread (review finding 18).
        val main = Handler(mainLooper)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) picture = ScreenPicture(this) { worker.post(it) }
        worker.post {
            BankMode.started(this)
            val p = CaptureRuntime.processor(this)
            processor = p
            // Narrow the event stream to the packages the rules know. The XML lists the bundled set;
            // a rule override in filesDir/capture-rules can add a package, and only this app writes there.
            main.post { serviceInfo = serviceInfo?.apply { packageNames = p.screenPackages.toTypedArray() } }
        }
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean { BankMode.stopped(this); return super.onUnbind(intent) }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val e = event ?: return
        if (e.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && e.eventType != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) return
        val pkg = e.packageName?.toString() ?: return
        val p = processor ?: return
        if (!p.wantsScreen(pkg, System.currentTimeMillis())) return
        if (e.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) e.className?.toString()?.takeIf(UnreadScreens::isActivity)?.let { activities[pkg] = it }
        pendingPackage.set(pkg)
        worker.removeCallbacks(captureRunnable)
        worker.postDelayed(captureRunnable, DEBOUNCE_MS)
    }

    private fun captureNow() {
        val p = processor ?: return
        val pkg = pendingPackage.get() ?: return
        val now = System.currentTimeMillis()
        // Evaluated this package moments ago: read the latest window a little later instead (never dropped).
        val wait = p.screenDelay(pkg, now)
        if (wait > 0) { worker.removeCallbacks(captureRunnable); worker.postDelayed(captureRunnable, wait); return }
        pendingPackage.compareAndSet(pkg, null)
        val root = rootInActiveWindow ?: return
        if (root.packageName?.toString() != pkg) return
        if (!p.wantsScreen(pkg, now)) return
        val tree = NodeFlattener.flatten(root, AndroidNodes)
        val res = p.onScreen(pkg, tree, now)
        val screens = p.unreadScreens
        when (screens.source(res, tree, typing(root), activities[pkg])) {
            UnreadScreens.Source.NONE -> Unit
            UnreadScreens.Source.TREE -> afterLook(pkg, screens.look(pkg, screens.treeText(tree), now))
            UnreadScreens.Source.PICTURE -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val window = root.windowId
                picture?.read(window, stillAllowed = { mayRead(p, pkg, window) }) { text ->
                    if (text != null) afterLook(pkg, screens.look(pkg, text, System.currentTimeMillis()))
                }
            }
        }
    }

    /** The owner is typing: an amount being entered, a search, or a code. */
    private fun typing(root: AccessibilityNodeInfo): Boolean = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.isEditable == true

    /** Checked again once the picture is taken: same window, still wanted, and no secret on it. */
    private fun mayRead(p: CaptureProcessor, pkg: String, window: Int): Boolean {
        val root = rootInActiveWindow ?: return false
        if (root.windowId != window || root.packageName?.toString() != pkg || !p.wantsScreen(pkg, System.currentTimeMillis())) return false
        if (UnreadScreens.isPinPage(activities[pkg]) || typing(root)) return false
        return !NodeFlattener.flatten(root, AndroidNodes).hasPassword()
    }

    /** The screen was still changing: look at it once more even if no event comes. */
    private fun afterLook(pkg: String, next: UnreadScreens.Next) {
        if (next != UnreadScreens.Next.LOOK_AGAIN) return
        pendingPackage.compareAndSet(null, pkg)
        worker.removeCallbacks(captureRunnable)
        worker.postDelayed(captureRunnable, UnreadScreens.LOOK_AGAIN_MS)
    }

    override fun onInterrupt() {
        if (::worker.isInitialized) worker.removeCallbacks(captureRunnable)
    }

    override fun onDestroy() {
        processor?.flushHealth()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) picture?.close()
        if (::thread.isInitialized) thread.quitSafely()
        super.onDestroy()
    }

    /** Adapter from the framework node to the flattener. isPassword is asked first by the flattener. */
    private object AndroidNodes : NodeSource<AccessibilityNodeInfo> {
        override fun isPassword(n: AccessibilityNodeInfo) = n.isPassword
        override fun text(n: AccessibilityNodeInfo): CharSequence? = n.text
        override fun viewId(n: AccessibilityNodeInfo): String? = n.viewIdResourceName
        override fun contentDescription(n: AccessibilityNodeInfo): CharSequence? = n.contentDescription
        override fun className(n: AccessibilityNodeInfo): CharSequence? = n.className
        override fun childCount(n: AccessibilityNodeInfo) = n.childCount
        override fun child(n: AccessibilityNodeInfo, i: Int): AccessibilityNodeInfo? = n.getChild(i)
    }

    companion object {
        const val DEBOUNCE_MS = 450L
    }
}
