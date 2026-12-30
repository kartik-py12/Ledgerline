package app.ledgerline.wear.data

import android.content.Context
import android.util.Log
import app.ledgerline.sync.WatchPaths
import app.ledgerline.wear.logic.PhoneLink
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.Node
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull

/**
 * [PhoneLink] over the Wearable Data Layer. Requests go to the reachable node that declares the
 * phone capability [WatchPaths.CAPABILITY_PHONE] (the phone app's res/values/wear.xml), nearest first.
 * If no node declares it (older phone app), any connected node is tried.
 */
class DataLayerPhoneLink(context: Context) : PhoneLink {
    private val app = context.applicationContext
    private val capabilities = Wearable.getCapabilityClient(app)
    private val nodes = Wearable.getNodeClient(app)
    private val messages = Wearable.getMessageClient(app)

    private suspend fun phoneNode(): Node? = withTimeoutOrNull(TIMEOUT_MS) {
        val capable = runCatching {
            capabilities.getCapability(WatchPaths.CAPABILITY_PHONE, CapabilityClient.FILTER_REACHABLE).await().nodes
        }.getOrDefault(emptySet())
        val pool = capable.ifEmpty { runCatching { nodes.connectedNodes.await().toSet() }.getOrDefault(emptySet()) }
        pool.sortedByDescending { it.isNearby }.firstOrNull()
    }

    override suspend fun send(path: String, bytes: ByteArray): Boolean {
        val node = phoneNode() ?: return false
        return withTimeoutOrNull(TIMEOUT_MS) {
            runCatching { messages.sendMessage(node.id, path, bytes).await(); true }
                .onFailure { Log.w(TAG, "send $path failed: ${it.message}") }
                .getOrDefault(false)
        } ?: false
    }

    override suspend fun reachable(): Boolean = phoneNode() != null

    companion object {
        private const val TAG = "LedgerlineLink"
        private const val TIMEOUT_MS = 8_000L
    }
}
