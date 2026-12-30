package app.ledgerline.wear.data

import android.content.ComponentName
import android.content.Context
import android.util.Log
import androidx.wear.tiles.TileService
import androidx.wear.watchface.complications.datasource.ComplicationDataSourceUpdateRequester
import app.ledgerline.sync.WatchPaths
import app.ledgerline.wear.complication.LeftTodayComplicationService
import app.ledgerline.wear.logic.GlanceRefresher
import app.ledgerline.wear.logic.WatchStore
import app.ledgerline.wear.platform.AtomicFileBytesStore
import app.ledgerline.wear.tile.LedgerTileService
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await

/** Process-wide wiring: one [WatchStore] shared by the app, the listener service, the tile and the complication. */
object WatchGraph {
    @Volatile private var instance: WatchStore? = null
    val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    fun store(context: Context): WatchStore = instance ?: synchronized(this) {
        instance ?: create(context.applicationContext).also { instance = it; primeFromDataLayer(context.applicationContext, it) }
    }

    private fun create(app: Context): WatchStore = WatchStore(
        store = AtomicFileBytesStore(app),
        link = DataLayerPhoneLink(app),
        glance = GlanceRefresher { refreshGlances(app) },
        scope = scope,
        clock = System::currentTimeMillis,
    )

    /** Tile and complications redraw from the store (they read it on their next request). */
    fun refreshGlances(app: Context) {
        runCatching { TileService.getUpdater(app).requestUpdate(LedgerTileService::class.java) }
        runCatching {
            ComplicationDataSourceUpdateRequester.create(app, ComponentName(app, LeftTodayComplicationService::class.java)).requestUpdateAll()
        }
    }

    /**
     * Reads the DataItems already on the watch once per process start. The listener only hears
     * changes, so after a reinstall or a missed event this is how the cache catches up.
     */
    private fun primeFromDataLayer(app: Context, store: WatchStore) {
        scope.launch {
            runCatching {
                val buffer = Wearable.getDataClient(app).dataItems.await()
                try {
                    for (item in buffer) {
                        val path = item.uri.path ?: continue
                        val data = item.data ?: continue
                        if (path in WatchPaths.DATA_PATHS) store.onDataItem(path, data)
                    }
                } finally {
                    buffer.release()
                }
            }.onFailure { Log.w("LedgerlineGraph", "prime failed: ${it.message}") }
            store.checkReachable()
            store.flush()
        }
    }
}
