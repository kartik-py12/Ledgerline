package app.ledgerline.capture.a11y

import android.accessibilityservice.AccessibilityService
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import app.ledgerline.capture.CaptureRuntime
import app.ledgerline.capture.core.CaptureProcessor
import app.ledgerline.capture.core.NodeFlattener
import app.ledgerline.capture.core.NodeSource
import app.ledgerline.capture.core.Settle
import app.ledgerline.capture.core.UnreadScreens
import app.ledgerline.capture.core.hasPassword

/**
 * Reads the payment result screen of allowlisted UPI apps. What it does:
 * - listens only to window-state / window-content events from packages in
 *   res/xml/accessibility_service_config.xml (and re-checks the package here);
 * - honours the pause and the owner's quiet list before touching the window;
 * - waits [DEBOUNCE_MS] after the last event (screens render in bursts), at most [MAX_WAIT_MS] in
 *   all because some result pages never stop animating, then flattens the active
 *   window on a background thread, skipping password nodes without reading them;
 * - hands the tree to the rule engine and any Evidence to the app's sink;
 * - for a screen no rule read, takes its text from the tree or, when the app puts none there, from
 *   a picture of that window ([WindowTextReader]), and passes it on for the reader ([UnreadScreens]).
 * It never performs actions, gestures or global actions, and keeps no screen text or picture itself.
 */
class LedgerlineAccessibilityService : AccessibilityService() {
    private lateinit var thread: HandlerThread
    private lateinit var worker: Handler
    @Volatile private var processor: CaptureProcessor? = null
    private val pendingPackage = java.util.concurrent.atomic.AtomicReference<String?>(null)
    /** The window each app's last event came from. */
    private val windowOf = java.util.concurrent.ConcurrentHashMap<String, Int>()
    @Volatile private var windowTries = 0
    private val settle = Settle(DEBOUNCE_MS, MAX_WAIT_MS)
    private val captureRunnable = Runnable { synchronized(settle) { settle.looked() }; captureNow() }
    /**
     * A page that is already open and doesn't change sends no event. So the page in front is looked at once when the
     * service starts, and every [LOOK_MS] while the owner runs the balance check.
     */
    @Volatile private var looking = false
    private val lookRunnable: Runnable = object : Runnable {
        override fun run() {
            val p = processor ?: return
            val now = System.currentTimeMillis()
            val pkg = frontPackage(p)
            if (pkg != null && p.wantsScreen(pkg, now) && pendingPackage.compareAndSet(null, pkg)) captureNow()
            looking = p.checkingBalances(now)
            if (looking) worker.postDelayed(this, LOOK_MS)
        }
    }
    /** The activity each package last opened, to recognise the UPI PIN page. */
    private val activities = java.util.concurrent.ConcurrentHashMap<String, String>()
    private var picture: WindowTextReader? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        thread = HandlerThread("ledgerline-a11y").also { it.start() }
        worker = Handler(thread.looper)
        // Rules (JSON) load on the worker thread, not the main thread (review finding 18).
        val main = Handler(mainLooper)
        picture = CaptureRuntime.host(this)?.windowTextReader(this) { worker.post(it) }
        worker.post {
            BankMode.started(this)
            val p = CaptureRuntime.processor(this)
            processor = p
            worker.post(lookRunnable)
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
        if (e.windowId >= 0) windowOf[pkg] = e.windowId
        windowTries = 0
        if (!looking && p.checkingBalances(System.currentTimeMillis())) { looking = true; worker.postDelayed(lookRunnable, LOOK_MS) }
        pendingPackage.set(pkg)
        val delay = synchronized(settle) { settle.changed(android.os.SystemClock.uptimeMillis()) }
        worker.removeCallbacks(captureRunnable)
        worker.postDelayed(captureRunnable, delay)
    }

    private fun captureNow() {
        val p = processor ?: return
        val pkg = pendingPackage.get() ?: return
        val now = System.currentTimeMillis()
        // Evaluated this package moments ago: read the latest window a little later instead (never dropped).
        val wait = p.screenDelay(pkg, now)
        if (wait > 0) { worker.removeCallbacks(captureRunnable); worker.postDelayed(captureRunnable, wait); return }
        pendingPackage.compareAndSet(pkg, null)
        val root = rootOf(pkg)
        if (root == null) {
            // Android often can't hand over a window that has just opened. The page may never change again, so no
            // event will bring us back: ask again ourselves.
            val again = ++windowTries <= MAX_WINDOW_TRIES
            why(pkg, "no window yet, try $windowTries" + (if (windowTries == 1) "; " + windowFacts(pkg) else ""))
            if (windowTries == HIDDEN_AFTER) p.balancePage(hidden = true, now)
            if (again) { pendingPackage.compareAndSet(null, pkg); worker.removeCallbacks(captureRunnable); worker.postDelayed(captureRunnable, WINDOW_RETRY_MS) }
            return
        }
        windowTries = 0
        p.balancePage(hidden = false, now)
        if (!p.wantsScreen(pkg, now)) return
        val tree = NodeFlattener.flatten(root, AndroidNodes)
        val res = p.onScreen(pkg, tree, now)
        val screens = p.unreadScreens
        val source = screens.source(res, tree, typing(root), activities[pkg])
        why(pkg, "${res?.javaClass?.simpleName} -> $source" + (if (typing(root)) ", typing" else "") + (if (UnreadScreens.isPinPage(activities[pkg])) ", PIN page" else ""))
        when (source) {
            UnreadScreens.Source.NONE -> Unit
            UnreadScreens.Source.TREE -> afterLook(pkg, screens.look(pkg, screens.treeText(tree), now))
            UnreadScreens.Source.PICTURE -> {
                val window = root.windowId
                picture?.read(window, stillAllowed = { mayRead(p, pkg, window) }) { text ->
                    if (text == null) why(pkg, "no text from the picture")
                    else {
                        val next = screens.look(pkg, text, System.currentTimeMillis())
                        why(pkg, "picture read, ${text.length} characters, $next")
                        afterLook(pkg, next)
                    }
                }
            }
        }
    }

    /** The app's window in front: the active one, or else the window its last event came from. */
    private fun rootOf(pkg: String): AccessibilityNodeInfo? {
        rootInActiveWindow?.takeIf { it.packageName?.toString() == pkg }?.let { return it }
        val all = try { windows.orEmpty() } catch (e: RuntimeException) { emptyList() }
        return (all.filter { it.id == windowOf[pkg] } + all.filter { it.isFocused || it.isActive })
            .firstNotNullOfOrNull { w -> w.root?.takeIf { it.packageName?.toString() == pkg } }
    }

    /** The payment app in front, from the windows themselves or, when Android won't open them, from its last event. */
    private fun frontPackage(p: CaptureProcessor): String? {
        rootInActiveWindow?.packageName?.toString()?.let { return it.takeIf { x -> x in p.screenPackages } }
        val active = try { windows.orEmpty().firstOrNull { it.isActive } } catch (e: RuntimeException) { null } ?: return null
        return windowOf.entries.firstOrNull { it.value == active.id }?.key
    }

    /** Which windows Android lists and which it hands over: ids, kinds and packages only. */
    private fun windowFacts(pkg: String): String {
        val active = rootInActiveWindow
        val all = try { windows.orEmpty() } catch (e: RuntimeException) { return "windows failed: ${e.javaClass.simpleName}" }
        return "event window ${windowOf[pkg]}, active root ${active?.let { "${it.windowId} ${it.packageName}" } ?: "null"}, listed " +
            all.joinToString { w -> "${w.id}/type${w.type}${if (w.isActive) "/active" else ""}${if (w.isFocused) "/focused" else ""}/root=${w.root?.packageName ?: "null"}" }
    }

    /** One line on what was decided and why, for `adb logcat`. Never what the screen says. */
    private fun why(pkg: String, what: String) { Log.i("LedgerlineScreen", "$pkg: $what") }

    /** The owner is typing: an amount being entered, a search, or a code. */
    private fun typing(root: AccessibilityNodeInfo): Boolean = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.isEditable == true

    /** Checked again once the picture is taken: same window, still wanted, and no secret on it. */
    private fun mayRead(p: CaptureProcessor, pkg: String, window: Int): Boolean {
        val root = rootOf(pkg) ?: return false
        if (root.windowId != window || !p.wantsScreen(pkg, System.currentTimeMillis())) return false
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
        picture?.close()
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
        const val MAX_WAIT_MS = 1_000L
        const val LOOK_MS = 4_000L
        /** This many failed tries in a row and the page is taken to be hidden, not slow. */
        const val HIDDEN_AFTER = 5
        const val WINDOW_RETRY_MS = 700L
        const val MAX_WINDOW_TRIES = 15
    }
}
