package app.ledgerline.capture.tile

import android.app.Activity
import android.os.Bundle

/** Long-press target for the tile: opens the app's launcher activity and goes away. No UI. */
class TilePreferencesActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        packageManager.getLaunchIntentForPackage(packageName)?.let { startActivity(it) }
        finish()
    }
}
