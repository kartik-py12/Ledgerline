package app.ledgerline.capture.tile

import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import app.ledgerline.capture.CaptureRuntime

/**
 * Quick Settings tile. Tap: pause capture for 30 minutes, or resume if paused. Long-press: the
 * system opens [TilePreferencesActivity] (QS_TILE_PREFERENCES), which opens the app. The tile
 * shows whether capture is on and how many payments were noted today.
 */
class PauseTileService : TileService() {
    private val listener: () -> Unit = { refresh() }

    override fun onStartListening() {
        super.onStartListening()
        CaptureRuntime.store(this).addListener(listener)
        refresh()
    }

    override fun onStopListening() {
        CaptureRuntime.store(this).removeListener(listener)
        super.onStopListening()
    }

    override fun onClick() {
        super.onClick()
        val now = System.currentTimeMillis()
        if (CaptureRuntime.store(this).state().isPaused(now)) CaptureRuntime.resume(this) else CaptureRuntime.pause(this, now = now)
        refresh()
    }

    private fun refresh() {
        val tile = qsTile ?: return
        val now = System.currentTimeMillis()
        val st = CaptureRuntime.store(this).state()
        val view = TileText.of(st.isPaused(now), st.pausedUntil, st.countToday(now))
        tile.state = if (view.active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = view.label
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) tile.subtitle = view.subtitle
        tile.contentDescription = view.label + ", " + view.subtitle
        tile.updateTile()
    }
}
