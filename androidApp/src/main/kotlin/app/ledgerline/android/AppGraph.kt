package app.ledgerline.android

import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import app.ledgerline.android.data.AppSettings
import app.ledgerline.android.data.KeystoreSealer
import app.ledgerline.android.data.PrefsHubCredentialStore
import app.ledgerline.android.data.PrefsOutboxStore
import app.ledgerline.android.data.PrefsReadQueueStore
import app.ledgerline.android.data.PrefsReplicaStateStore
import app.ledgerline.android.data.PrefsSharingTokenStore
import app.ledgerline.android.data.SecurePrefs
import app.ledgerline.android.logic.AppController
import app.ledgerline.android.logic.AppLedgerRepository
import app.ledgerline.android.logic.CaptureReader
import app.ledgerline.android.logic.HubBridge
import app.ledgerline.android.logic.LedgerWriter
import app.ledgerline.android.logic.MacAiSwitch
import app.ledgerline.android.logic.NightlyCheck
import app.ledgerline.android.logic.ReaderResults
import app.ledgerline.android.logic.ReplicaMapper
import app.ledgerline.android.logic.SharingBridge
import app.ledgerline.android.logic.WatchSender
import app.ledgerline.android.system.AndroidPhoneEnv
import app.ledgerline.android.system.CaptureGmail
import app.ledgerline.android.system.CaptureBridge
import app.ledgerline.android.system.DataLockNotifier
import app.ledgerline.android.system.HeldAnswerNotifier
import app.ledgerline.android.system.PaymentNotifier
import app.ledgerline.android.system.HomeNetwork
import app.ledgerline.android.system.NightlyCheckSystem
import app.ledgerline.android.system.NsdHubDiscovery
import app.ledgerline.android.watch.WatchMessageHandler
import app.ledgerline.capture.CaptureRuntime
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
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors

/** Implemented by the Application, so receivers and services reach the graph without naming the CI-only Application class. */
interface HasGraph {
    val graph: AppGraph
}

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
    /** Small icon for notifications and the tile prompt (an R id, which only the CI-built Application can name). */
    val notificationIcon: Int = android.R.drawable.stat_notify_more,
    /** The activity intent that opens one payment (notification taps, Split, Not mine). */
    openTxnIntent: (txnId: String, action: String) -> Intent = { _, _ -> Intent() },
    /** The activity intent that opens one of the app's own pages (BalanceCheckActivity.ACTION_*). */
    val openPageIntent: (action: String) -> Intent = { Intent() },
    /** Whether Gmail read-only capture is authorised (GmailAuth lives in a CI-only file). */
    gmailConnected: () -> Boolean = { false },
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

    val mapper = ReplicaMapper({ secure.secret("replica.idKey.v1", 32) })

    val homeNetwork = HomeNetwork(context, remembered = { settings.homeNetworkKey }, remember = { settings.homeNetworkKey = it })

    @Volatile private var controllerRef: AppController? = null

    val hub = LedgerlineHubClient(
        scope = scope,
        // The watch gives up after this plus transit; the phone must fail (and cancel on the Mac) first.
        askTimeoutMs = app.ledgerline.sync.WatchPaths.ASK_PHONE_DEADLINE_MS,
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

    // Tag = the watch's opaque id for the payment (the tag bridges to the watch; ledger ids derive from a UTR).
    val notifier: PaymentNotifier? = PaymentNotifier(context, notificationIcon, openTxnIntent, tagOf = mapper::opaqueTxnId)
    private val heldAnswers = HeldAnswerNotifier(context, notificationIcon, openTxnIntent)

    /** Payment texts no template understood, read by the Mac (hub-architecture.md §9.1). Its own encrypted file. */
    val reader = CaptureReader(
        scope, PrefsReadQueueStore(SecurePrefs(context, "ledgerline_reader", sealer)), System::currentTimeMillis,
        enabled = { !settings.macAiOff },
        ask = { u, r -> HubBridge.readReply(hub.readCapture(u.id, u.kind.wire, u.app, r.text, u.at)) },
        apply = { u, r, items -> ReaderResults(writer, countCapture = ::countCapture, onBalances = { taken, unclear -> scope.launch { nightly.balances(taken, unclear) } }).apply(u, r, items) },
        log = { Log.i(TAG, it) },
    )

    /** The nightly balance check: reminder, window and progress. */
    val nightly: NightlyCheck by lazy {
        NightlyCheck(scope, NightlyCheckSystem(context, settings, writer, { reader.status.value }, macReads = { hub.isPaired && !settings.macAiOff }, notificationIcon))
    }

    private fun countCapture() { CaptureRuntime.store(context).updateState { it.countedOne(System.currentTimeMillis()) } }

    val controller = AppController(
        scope, writer, hub, mapper, watchSender, capture, log = { Log.i(TAG, it) },
        onHeldAnswer = { held, ev -> heldAnswers.post(held.text, HubBridge.outcome(held.text, ev, System.currentTimeMillis(), held = false)) },
        onPayments = { batch -> notifier?.post(batch) },
        onInsights = { cards -> cards.forEach(heldAnswers::insight) },
    ).also { controllerRef = it }

    val watchHandler = WatchMessageHandler(writer, controller, now = System::currentTimeMillis, idOf = mapper::opaqueTxnId)

    val env = AndroidPhoneEnv(
        context, settings, gmailConnected,
        gmail = { CaptureRuntime.store(context).state().let { CaptureGmail(it.gmailEnabled, it.gmailAuthNeeded) } },
        macName = { hub.pairedMacName ?: "your Mac" },
        onBalanceCheck = { scope.launch { nightly.settingsChanged() } },
    )

    /** Null when no sharing server is configured (BuildConfig.SHARING_BASE_URL empty). */
    val sharing: SharingClient? = config.sharingBaseUrl.takeIf { it.isNotBlank() }?.let { url ->
        // The network security config allows cleartext for the LAN hub; the sharing server must use TLS.
        require(url.startsWith("https://")) { "SHARING_BASE_URL must be https" }
        SharingClient(url, Android.create(), PrefsSharingTokenStore(secure), now = System::currentTimeMillis)
    }

    val outbox: SharingOutbox? = sharing?.let { SharingOutbox(it, PrefsOutboxStore(secure), System::currentTimeMillis) { UUID.randomUUID().toString() } }

    val sharingBridge = SharingBridge(
        sharing, outbox, newId = { UUID.randomUUID().toString() },
        // Read on first share (a Keystore hiccup fails that share, not the app start).
        installSalt = { secure.secret("sharing.splitSalt.v1", 32).joinToString("") { "%02x".format(it.toInt() and 0xff) } },
        log = { Log.i(TAG, it) },
    )

    /** What the shared phone UI (:ui LedgerlineApp) reads and writes. */
    val repository = AppLedgerRepository(
        scope, writer, controller, capture, sharingBridge, env,
        macAi = MacAiSwitch { reader.clear(); hub.turnOffMacAi().also { hub.disconnect() } },
        forgetPending = { hub.forgetPending.value },
        readerNote = { CaptureReader.note(reader.status.value) },
        log = { Log.i(TAG, it) },
    )

    private val dataLock = DataLockNotifier(context, notificationIcon)

    fun start() {
        // Review finding 4: a ledger that won't open is shown (and retried on resume), never a crash loop.
        scope.launch { writer.state.collect { dataLock.show(it) } }
        homeNetwork.start()
        // Revokes and an owed forget are privacy duties: retry them on every network change, Mac AI on or off.
        homeNetwork.onChange { scope.launch { hub.retryPendingRevoke(); hub.flushPendingForget(); reader.drain() } }
        scope.launch { hub.forgetPending.collect { dataLock.forgetPending(it, hub.pairedMacName ?: "your Mac"); repository.invalidate() } }
        controller.start()
        repository.start()
        notifier?.ensureChannel()
        // Remember the home network after a direct (not relayed) connection worked.
        scope.launch { hub.connection.collect { if (it is ConnState.Connected && !it.viaRelay) homeNetwork.markHome() } }
        scope.launch { outbox?.flush() }
        // Texts kept while the Mac was away: now, and whenever it answers again.
        reader.kick()
        scope.launch { hub.status.map { it.state.canAsk && it.live }.distinctUntilChanged().collect { if (it) reader.drain() } }
        scope.launch { reader.status.collect { repository.invalidate(); nightly.changed() } }
        scope.launch { nightly.arm() }
        capture.onChange { scope.launch { nightly.changed() } }
        scope.launch { writer.version.collect { nightly.changed() } } // a balance typed in counts too
    }

    companion object {
        const val TAG = "Ledgerline"
    }
}
