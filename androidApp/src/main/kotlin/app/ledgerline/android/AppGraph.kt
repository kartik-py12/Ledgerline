package app.ledgerline.android

import android.content.Context
import android.os.Build
import android.util.Log
import app.ledgerline.android.data.AppSettings
import app.ledgerline.android.data.KeystoreSealer
import app.ledgerline.android.data.PrefsHubCredentialStore
import app.ledgerline.android.data.PrefsOutboxStore
import app.ledgerline.android.data.PrefsReplicaStateStore
import app.ledgerline.android.data.PrefsSharingTokenStore
import app.ledgerline.android.data.SecurePrefs
import app.ledgerline.android.logic.AppController
import app.ledgerline.android.logic.LedgerWriter
import app.ledgerline.android.logic.ReplicaMapper
import app.ledgerline.android.logic.WatchSender
import app.ledgerline.android.system.CaptureBridge
import app.ledgerline.android.system.HomeNetwork
import app.ledgerline.android.system.NsdHubDiscovery
import app.ledgerline.android.watch.WatchMessageHandler
import app.ledgerline.capture.core.GmailTokenProvider
import app.ledgerline.core.store.LedgerBook
import app.ledgerline.core.store.LedgerStore
import app.ledgerline.hub.HubSettings
import app.ledgerline.hub.LedgerlineHubClient
import app.ledgerline.hub.WhatIfResponder
import app.ledgerline.hub.protocol.ConnState
import app.ledgerline.net.SharingClient
import app.ledgerline.net.SharingOutbox
import io.ktor.client.engine.android.Android
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors

/**
 * The app's object graph, built once by [LedgerlineApp] (no DI library). Framework-only on purpose,
 * so it is compile-checked locally by :appCheck; the pieces that need Google Maven libraries (the
 * SQLCipher store, Gmail authorisation, the Data Layer sender) come in through the constructor.
 */
class AppGraph(
    val context: Context,
    openStore: (SecurePrefs) -> LedgerStore,
    val gmail: GmailTokenProvider?,
    watchSender: WatchSender,
    val config: Config,
) {
    /** Build-time switches (BuildConfig); empty strings turn a feature off. */
    data class Config(val versionName: String, val sharingBaseUrl: String, val googleServerClientId: String)

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val sealer = KeystoreSealer()
    val secure = SecurePrefs(context, "ledgerline_secure", sealer)
    val settings = AppSettings(context)
    val capture = CaptureBridge(context)

    private val writerThread = Executors.newSingleThreadExecutor { r -> Thread(r, "ledger-writer").apply { isDaemon = true } }
    val writer = LedgerWriter({ LedgerBook(openStore(secure)) }, scope, writerThread.asCoroutineDispatcher(), onError = { m, e -> Log.e(TAG, m, e) })

    val mapper = ReplicaMapper(secure.secret("replica.idKey.v1", 32))

    val homeNetwork = HomeNetwork(context, remembered = { settings.homeNetworkKey }, remember = { settings.homeNetworkKey = it })

    @Volatile private var controllerRef: AppController? = null

    val hub = LedgerlineHubClient(
        scope = scope,
        credentials = PrefsHubCredentialStore(secure),
        replicaState = PrefsReplicaStateStore(secure),
        settings = { HubSettings(relayAllowed = settings.relayAllowed, aiOff = settings.macAiOff, onHomeNetwork = homeNetwork.onHome()) },
        discovery = NsdHubDiscovery(context),
        whatIf = WhatIfResponder { amount, byDate -> controllerRef?.whatIf(amount, byDate) },
        deviceName = Build.MODEL ?: "Android phone",
        clientVersion = config.versionName,
        httpClientFor = { homeNetwork.clientFor(it) },
        log = { Log.i(TAG, it) },
        untilLabel = { at -> DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH).withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(at)) },
    )

    val controller = AppController(scope, writer, hub, mapper, watchSender, capture, log = { Log.i(TAG, it) }).also { controllerRef = it }

    val watchHandler = WatchMessageHandler(writer, controller, now = System::currentTimeMillis)

    /** Null when no sharing server is configured (BuildConfig.SHARING_BASE_URL empty). */
    val sharing: SharingClient? = config.sharingBaseUrl.takeIf { it.isNotBlank() }?.let { url ->
        // The network security config allows cleartext for the LAN hub; the sharing server must use TLS.
        require(url.startsWith("https://")) { "SHARING_BASE_URL must be https" }
        SharingClient(url, Android.create(), PrefsSharingTokenStore(secure), now = System::currentTimeMillis)
    }

    val outbox: SharingOutbox? = sharing?.let { SharingOutbox(it, PrefsOutboxStore(secure), System::currentTimeMillis) { UUID.randomUUID().toString() } }

    fun start() {
        homeNetwork.start()
        homeNetwork.onChange { if (settings.macAiOff.not()) scope.launch { hub.retryPendingRevoke() } }
        controller.start()
        // Remember the home network after a direct (not relayed) connection worked.
        scope.launch { hub.connection.collect { if (it is ConnState.Connected && !it.viaRelay) homeNetwork.markHome() } }
        scope.launch { outbox?.flush() }
    }

    companion object {
        const val TAG = "Ledgerline"
    }
}
