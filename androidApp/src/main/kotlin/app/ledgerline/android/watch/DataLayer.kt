package app.ledgerline.android.watch

import android.util.Log
import app.ledgerline.android.LedgerlineApp
import app.ledgerline.android.logic.WatchSender
import app.ledgerline.sync.WatchPaths
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.PutDataRequest
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await

/**
 * Phone -> watch: each payload is one Data Layer item whose data is the JSON bytes (no DataMap key
 * to agree on), sent urgent so the tile and complication update promptly. Both APKs are signed with
 * the same key (keystore/README.md), which the Data Layer requires. CI-only file.
 */
class DataLayerWatchSender(context: android.content.Context) : WatchSender {
    private val data = Wearable.getDataClient(context.applicationContext)

    override suspend fun put(path: String, bytes: ByteArray) {
        data.putDataItem(PutDataRequest.create(path).setData(bytes).setUrgent()).await()
    }
}

/**
 * Watch -> phone messages (quick-add, pause/resume, afford, ask, ask cancel, refresh), paths and
 * payloads from app.ledgerline.sync (wear/CONTRACT.md). Replies go to the sending node on
 * WatchPaths.replyPathFor(path). The work runs in the app's scope, so a slow ask outlives this
 * callback. CI-only file.
 */
class WatchListenerService : WearableListenerService() {
    override fun onMessageReceived(event: MessageEvent) {
        val path = event.path ?: return
        if (!path.startsWith(WatchPaths.PREFIX + "/")) return
        val app = application as? LedgerlineApp ?: return
        val graph = app.graph
        val node = event.sourceNodeId
        val payload = event.data ?: ByteArray(0)
        val messages = Wearable.getMessageClient(applicationContext)
        graph.scope.launch {
            try {
                graph.watchHandler.handle(path, payload) { replyPath, bytes -> messages.sendMessage(node, replyPath, bytes).await() }
            } catch (e: Exception) {
                Log.w("Ledgerline", "watch message $path failed: ${e.message}")
            }
        }
    }
}

/** Whether a watch with Ledgerline installed (capability `ledgerline_watch`) is reachable now. CI-only file. */
object WatchPresence {
    suspend fun reachable(context: android.content.Context): Boolean = try {
        Wearable.getCapabilityClient(context.applicationContext)
            .getCapability(WatchPaths.CAPABILITY_WATCH, CapabilityClient.FILTER_REACHABLE)
            .await()
            .nodes
            .isNotEmpty()
    } catch (e: Exception) {
        false // no Play services / no paired watch
    }
}
