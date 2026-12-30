package app.ledgerline.capture

import android.content.ComponentName
import android.content.Context
import android.service.quicksettings.TileService
import android.util.Log
import app.ledgerline.capture.core.CaptureHost
import app.ledgerline.capture.core.CaptureProcessor
import app.ledgerline.capture.core.CaptureState
import app.ledgerline.capture.core.CaptureStore
import app.ledgerline.capture.core.EvidenceSink
import app.ledgerline.capture.core.UnreadTextSink
import app.ledgerline.capture.tile.BankModeTileService
import app.ledgerline.capture.tile.PauseTileService

/**
 * Process-wide wiring for the capture services. The Application implements [CaptureHost];
 * without it (e.g. a test app) capture still runs but drops Evidence with a log line.
 */
object CaptureRuntime {
    private const val TAG = "LedgerlineCapture"

    @Volatile private var processor: CaptureProcessor? = null

    fun host(context: Context): CaptureHost? = context.applicationContext as? CaptureHost

    fun store(context: Context): CaptureStore = host(context)?.captureStore ?: CaptureStateStore.get(context)

    fun sink(context: Context): EvidenceSink = host(context)?.evidenceSink
        ?: EvidenceSink { Log.w(TAG, "No CaptureHost: dropped evidence from ${it.parserId}") }

    fun unread(context: Context): UnreadTextSink = host(context)?.unreadTextSink ?: UnreadTextSink.NONE

    fun processor(context: Context): CaptureProcessor =
        processor ?: synchronized(this) {
            processor ?: CaptureProcessor(store(context), sink(context), unread = unread(context)).also { processor = it }
        }

    /** Rebuild after rule overrides change (new files in filesDir/capture-rules). */
    fun reloadRules() { processor = null }

    /** Pause capture (tile tap, watch message, app button). */
    fun pause(context: Context, minutes: Int = CaptureState.DEFAULT_PAUSE_MINUTES, now: Long = System.currentTimeMillis()) {
        store(context).updateState { it.pausedFor(now, minutes) }
        refreshTile(context)
    }

    fun resume(context: Context) {
        store(context).updateState { it.resumed() }
        refreshTile(context)
    }

    fun setQuiet(context: Context, packageName: String, quiet: Boolean) {
        store(context).updateState { it.withQuiet(packageName, quiet) }
    }

    fun refreshTile(context: Context) {
        for (tile in listOf(PauseTileService::class.java, BankModeTileService::class.java)) {
            runCatching { TileService.requestListeningState(context, ComponentName(context, tile)) }
        }
    }
}
