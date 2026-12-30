package app.ledgerline.capture.gmail

import android.content.Context
import android.os.Build
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequest
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.ledgerline.capture.CaptureRuntime
import app.ledgerline.capture.core.GmailSwitch
import java.util.concurrent.TimeUnit

/**
 * Every 15 minutes (WorkManager's minimum) and at once when Gmail shows a new mail ([now]), on any network: one [GmailSyncRunner] pass with the
 * read-only Gmail REST API. The token comes from the app's GmailTokenProvider; this module holds
 * no client id or secret. Without a provider or with Gmail turned off, the run is a no-op.
 */
class GmailSyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val host = CaptureRuntime.host(applicationContext)
        val tokens = host?.gmailTokenProvider ?: return Result.success()
        val runner = GmailSyncRunner(HttpGmailApi(), tokens, CaptureRuntime.store(applicationContext), CaptureRuntime.sink(applicationContext), unread = CaptureRuntime.unread(applicationContext))
        val outcome = runner.run(System.currentTimeMillis())
        Log.i("LedgerlineMail", outcome.toString()) // counts and reasons only
        return when (outcome) {
            is SyncOutcome.Done, is SyncOutcome.Skipped, SyncOutcome.AuthNeeded -> Result.success()
            is SyncOutcome.Retry -> Result.retry()
        }
    }

    companion object {
        const val UNIQUE_NAME = "ledgerline-gmail-sync"
        private const val NOW_NAME = "ledgerline-gmail-now"

        /** One pass as soon as there is network: a mail just arrived, or the app was opened. Nothing when Gmail is off. */
        fun now(context: Context) {
            if (!GmailSwitch.isOn(CaptureRuntime.store(context))) return
            val request = OneTimeWorkRequest.Builder(GmailSyncWorker::class.java)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .apply { if (Build.VERSION.SDK_INT >= 31) setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST) }
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(NOW_NAME, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
        }

        fun schedule(context: Context) {
            val request = PeriodicWorkRequest.Builder(GmailSyncWorker::class.java, 15, TimeUnit.MINUTES)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.MINUTES)
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(UNIQUE_NAME, ExistingPeriodicWorkPolicy.UPDATE, request)
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(UNIQUE_NAME)
        }
    }
}
