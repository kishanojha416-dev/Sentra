package com.example.domain

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.SentraApplication
import java.util.concurrent.TimeUnit

/**
 * WorkManager background worker that synchronizes locally queued emergencies,
 * All-Clear resolutions, safety acknowledgements, and device registrations
 * with AWS API Gateway when internet connectivity returns.
 * Never resends physical SIM SMS during cloud sync.
 */
class SyncWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? SentraApplication ?: return Result.success()
        val syncedAll = app.container.repository.processPendingSyncQueue()
        return when {
            syncedAll -> Result.success()
            runAttemptCount < MAX_WORK_ATTEMPTS -> Result.retry()
            else -> Result.failure()
        }
    }

    companion object {
        private const val UNIQUE_SYNC_WORK = "sentra_aws_pending_sync"
        private const val MAX_WORK_ATTEMPTS = 5

        fun enqueue(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val request = OneTimeWorkRequestBuilder<SyncWorker>()
                .setConstraints(constraints)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                UNIQUE_SYNC_WORK,
                ExistingWorkPolicy.KEEP,
                request
            )
        }
    }
}
