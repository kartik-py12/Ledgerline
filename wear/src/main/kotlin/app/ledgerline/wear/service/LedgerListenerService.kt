package app.ledgerline.wear.service

import app.ledgerline.sync.WatchPaths
import app.ledgerline.wear.data.WatchGraph
import com.google.android.gms.wearable.CapabilityInfo
import com.google.android.gms.wearable.DataEvent
import com.google.android.gms.wearable.DataEventBuffer
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.WearableListenerService

/**
 * Receives the phone's DataItems (/ledgerline/today, /recent, /goals, /insights) and reply messages
 * even when the app is closed, and hands them to the shared [app.ledgerline.wear.logic.WatchStore],
 * which caches them and refreshes the tile and complications.
 *
 * The phone must write each DataItem as raw bytes: `PutDataRequest.create(path).setData(json).setUrgent()`
 * (urgent so the watch sees new payments within seconds), not a DataMap.
 */
class LedgerListenerService : WearableListenerService() {
    private val store by lazy { WatchGraph.store(this) }

    override fun onDataChanged(dataEvents: DataEventBuffer) {
        // Copy out while the buffer is valid (it is released when this returns).
        val changes = dataEvents.mapNotNull { e ->
            if (e.type != DataEvent.TYPE_CHANGED) return@mapNotNull null
            val path = e.dataItem.uri.path ?: return@mapNotNull null
            val data = e.dataItem.data ?: return@mapNotNull null
            if (path in WatchPaths.DATA_PATHS) path to data else null
        }
        changes.forEach { (path, data) -> store.onDataItem(path, data) }
    }

    override fun onMessageReceived(messageEvent: MessageEvent) {
        store.onMessage(messageEvent.path, messageEvent.data ?: ByteArray(0))
    }

    override fun onCapabilityChanged(capabilityInfo: CapabilityInfo) {
        if (capabilityInfo.name != WatchPaths.CAPABILITY_PHONE) return
        // Flushes the offline quick-add queue when the phone comes back.
        store.onPhoneReachability(capabilityInfo.nodes.isNotEmpty())
    }
}
