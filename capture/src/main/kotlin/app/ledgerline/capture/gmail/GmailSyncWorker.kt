package app.ledgerline.capture.gmail

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequest
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.ledgerline.capture.CaptureRuntime
import java.util.concurrent.TimeUnit

/**
 * Every 15 minutes (WorkManager's minimum), on any network: one [GmailSyncRunner] pass with the
 * read-only Gmail REST API. The token comes from the app's GmailTokenProvider; this module holds
 * no client id or secret. Without a provider or with Gmail turned off, the run is a no-op.
 */
class GmailSyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val host = CaptureRuntime.host(applicationContext)
        val tokens = host?.gmailTokenProvider ?: return Result.success()
        val runner = GmailSyncRunner(HttpGmailApi(), tokens, CaptureRuntime.store(applicationContext), CaptureRuntime.sink(applicationContext), unread = CaptureRuntime.unread(applicationContext))
        return when (runner.run(System.currentTimeMillis())) {
            is SyncOutcome.Done, is SyncOutcome.Skipped, SyncOutcome.AuthNeeded -> Result.success()
            is SyncOutcome.Retry -> Result.retry()
        }
    }

    companion object {
        const val UNIQUE_NAME = "ledgerline-gmail-sync"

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
