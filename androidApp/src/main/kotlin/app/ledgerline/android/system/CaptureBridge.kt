package app.ledgerline.android.system

import android.content.Context
import app.ledgerline.android.logic.CaptureControl
import app.ledgerline.android.watch.CaptureView
import app.ledgerline.capture.CaptureRuntime
import app.ledgerline.capture.CaptureStateStore

/** The capture switch through the capture module, so the tile, the watch and the app agree. */
class CaptureBridge(private val context: Context) : CaptureControl {
    private val store get() = CaptureStateStore.get(context)

    override fun view(now: Long): CaptureView {
        val s = store.state()
        val paused = s.isPaused(now)
        return CaptureView(paused = paused, pausedUntil = if (paused) s.pausedUntil else null)
    }

    override fun pause(minutes: Int) = CaptureRuntime.pause(context, minutes)
    override fun resume() = CaptureRuntime.resume(context)
    override fun onChange(listener: () -> Unit) = store.addListener(listener)
}
