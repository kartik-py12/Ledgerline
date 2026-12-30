package app.ledgerline.android

import android.app.Application
import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.ledgerline.android.data.AppSettings
import app.ledgerline.android.data.EncryptedLedgerDb
import app.ledgerline.android.system.GmailAuth
import app.ledgerline.android.watch.DataLayerWatchSender
import app.ledgerline.capture.CaptureStateStore
import app.ledgerline.capture.core.CaptureHost
import app.ledgerline.capture.core.CaptureStore
import app.ledgerline.capture.core.EvidenceSink
import app.ledgerline.capture.core.GmailSwitch
import app.ledgerline.capture.core.GmailTokenProvider
import app.ledgerline.capture.core.UnreadTextSink
import app.ledgerline.capture.gmail.GmailSyncWorker
import app.ledgerline.core.store.SqlLedgerStore
import app.ledgerline.db.LedgerDb
import app.ledgerline.hub.replica.SyncOutcome
import java.util.concurrent.TimeUnit

/**
 * Process entry point. Builds the [AppGraph] before any service starts (Application.onCreate runs
 * first), so the accessibility service, notification listener, tile and Gmail worker reach the
 * ledger through [CaptureHost] without a DI library. CI-only file (WorkManager, SQLCipher).
 */
class LedgerlineApp : Application(), CaptureHost, HasGraph {
    private lateinit var graphRef: AppGraph
    override val graph: AppGraph get() = graphRef
    lateinit var gmailAuth: GmailAuth
        private set

    override fun onCreate() {
        super.onCreate()
        val config = AppGraph.Config(
            versionName = BuildConfig.VERSION_NAME,
            sharingBaseUrl = BuildConfig.SHARING_BASE_URL,
            googleServerClientId = BuildConfig.GOOGLE_SERVER_CLIENT_ID,
        )
        // Built before the graph so the graph can hand it to capture; reads the owner's switch when asked.
        val settings = AppSettings(this)
        // Gmail's one switch lives in the capture module (GmailSwitch); move an owner's old app-side flag over once.
        val captureState = CaptureStateStore.get(this)
        GmailSwitch.migrateLegacy(captureState, settings.takeLegacyGmailEnabled())
        gmailAuth = GmailAuth(this, configured = config.googleServerClientId.isNotBlank(), enabled = { GmailSwitch.isOn(captureState) })
        val g = AppGraph(
            context = this,
            // Runs on the ledger writer thread, which may start before this constructor returns: use only its argument.
            openStore = { secure -> SqlLedgerStore(LedgerDb(EncryptedLedgerDb.driver(this, secure))) },
            gmail = gmailAuth,
            watchSender = DataLayerWatchSender(this),
            config = config,
            notificationIcon = R.drawable.ic_stat_ledgerline,
            openTxnIntent = { txnId, action -> MainActivity.openTxn(this, txnId, action) },
            openPageIntent = { action -> MainActivity.openPage(this, action) },
            gmailConnected = { config.googleServerClientId.isNotBlank() && !gmailAuth.needsConsent },
        )
        graphRef = g
        g.start()
        if (GmailSwitch.isOn(captureState)) GmailSyncWorker.schedule(this)
        HubSyncWorker.schedule(this)
    }

    override val evidenceSink: EvidenceSink = EvidenceSink { parsed -> graphRef.writer.submit(parsed) }
    override val unreadTextSink: UnreadTextSink = UnreadTextSink { graphRef.reader.submit(it) }
    override fun windowTextReader(service: android.accessibilityservice.AccessibilityService, executor: java.util.concurrent.Executor): app.ledgerline.capture.a11y.WindowTextReader? =
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.UPSIDE_DOWN_CAKE) app.ledgerline.capture.a11y.ScreenPicture(service, executor) else null
    override val captureStore: CaptureStore get() = CaptureStateStore.get(this)
    override val gmailTokenProvider: GmailTokenProvider? get() = if (::gmailAuth.isInitialized) gmailAuth else null
}

/** Section 5: sync the Mac replica every 2 hours on an unmetered network (and the app syncs on open). */
class HubSyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as? LedgerlineApp ?: return Result.success()
        if (!app.graph.hub.isPaired) return Result.success()
        // Mac AI off: only deliver a forget that is still owed (review finding 6), never a sync.
        if (app.graph.settings.macAiOff) { app.graph.hub.flushPendingForget(); return Result.success() }
        app.graph.reader.drain()
        return when (app.graph.controller.syncNow()) {
            is SyncOutcome.Done, is SyncOutcome.SchemaUnsupported -> Result.success()
            is SyncOutcome.Failed -> Result.retry()
        }
    }

    companion object {
        private const val NAME = "ledgerline-hub-sync"

        fun schedule(context: Context) {
            val req = PeriodicWorkRequestBuilder<HubSyncWorker>(2, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).build())
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.KEEP, req)
        }
    }
}
