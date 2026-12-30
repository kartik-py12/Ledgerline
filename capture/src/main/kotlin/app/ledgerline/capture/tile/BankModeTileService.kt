package app.ledgerline.capture.tile

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import app.ledgerline.capture.a11y.BankMode

/** Quick Settings tile for [BankMode]: tap before opening the bank app, tap again after. */
class BankModeTileService : TileService() {
    override fun onStartListening() { super.onStartListening(); refresh() }

    override fun onClick() {
        super.onClick()
        val r = if (BankMode.readingOn(this)) BankMode.turnOn(this) else BankMode.turnOff(this)
        if (r == BankMode.Result.NEEDS_SETTINGS) unlockAndRun { openSettings() }
        refresh()
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    private fun openSettings() {
        val i = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= 34) startActivityAndCollapse(PendingIntent.getActivity(this, 0, i, PendingIntent.FLAG_IMMUTABLE))
        else @Suppress("DEPRECATION") startActivityAndCollapse(i)
    }

    private fun refresh() {
        val tile = qsTile ?: return
        val view = TileText.bank(BankMode.readingOn(this), BankMode.canSwitch(this))
        tile.state = if (view.active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = view.label
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) tile.subtitle = view.subtitle
        tile.contentDescription = view.label + ", " + view.subtitle
        tile.updateTile()
    }
}
