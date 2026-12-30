package app.ledgerline.capture.core

import app.ledgerline.parse.ParsedEvidence
import app.ledgerline.parse.reader.UnreadText

/**
 * Where capture sources hand their Evidence. The app's implementation writes it to the evidence
 * table and runs the matcher; it must return quickly and do its own threading. Capture never
 * keeps Evidence itself.
 */
fun interface EvidenceSink {
    fun submit(parsed: ParsedEvidence)
}

/**
 * Where a payment text goes that no template understood: the app keeps it encrypted and asks the
 * reader on the Mac (hub-architecture.md §9.1). Same rules as [EvidenceSink]: returns quickly.
 */
fun interface UnreadTextSink {
    fun submit(text: UnreadText)

    companion object { val NONE = UnreadTextSink { } }
}

/** Read-only Gmail access token for the owner's account; null when not signed in. No secrets live in this module. */
interface GmailTokenProvider {
    suspend fun accessToken(): String?

    /** Called after Gmail answered 401 so the provider can drop a stale token. */
    suspend fun invalidate(token: String) {}
}

/**
 * Implemented by the app's Application class so system-started services (accessibility,
 * notification listener, tile, worker) can reach the app's sink and stores without a DI library.
 */
interface CaptureHost {
    val evidenceSink: EvidenceSink
    val captureStore: CaptureStore
    val unreadTextSink: UnreadTextSink get() = UnreadTextSink.NONE
    /** Reads windows that hide their text; null where that isn't possible (before Android 14). */
    fun windowTextReader(service: android.accessibilityservice.AccessibilityService, executor: java.util.concurrent.Executor): app.ledgerline.capture.a11y.WindowTextReader? = null
    val gmailTokenProvider: GmailTokenProvider? get() = null
}
