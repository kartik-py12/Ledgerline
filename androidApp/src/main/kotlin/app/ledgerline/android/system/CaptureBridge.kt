package app.ledgerline.android.system

import android.content.Context
import app.ledgerline.android.logic.CaptureControl
import app.ledgerline.android.logic.CaptureMapping
import app.ledgerline.capture.CaptureRuntime
import app.ledgerline.capture.CaptureStateStore
import app.ledgerline.capture.a11y.BankMode
import app.ledgerline.core.CaptureState
import app.ledgerline.parse.health.HealthState

/** The capture switch through the capture module, so the tile, the watch and the app agree. */
class CaptureBridge(private val context: Context) : CaptureControl {
    private val store get() = CaptureStateStore.get(context)

    override fun state(now: Long): CaptureState = CaptureMapping.toCore(store.state(), now)
    override fun health(): HealthState = store.health()
    override fun pause(minutes: Int) = CaptureRuntime.pause(context, minutes)
    override fun resume() = CaptureRuntime.resume(context)
    override fun setQuiet(app: String, quiet: Boolean) = CaptureRuntime.setQuiet(context, app, quiet)
    override fun onChange(listener: () -> Unit) = store.addListener(listener)
    override fun bankMode(): Boolean = store.state().bankMode && !BankMode.readingOn(context)
    override fun refreshTile() = CaptureRuntime.refreshTile(context)
}
