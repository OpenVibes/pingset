package com.openvibes.pingset.service

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.openvibes.pingset.PingsetApp
import com.openvibes.pingset.data.ApiException
import com.openvibes.pingset.data.Phase
import java.util.concurrent.TimeUnit

/** The background check: reads the feed every 15 minutes when there's a network. */
class FeedWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as PingsetApp
        if (app.store.phase.value != Phase.SignedIn) return Result.success()
        // Chats are switched off: only look whether they are back, which also starts everything again.
        if (!app.store.mayChat) {
            app.store.checkRights()
            return Result.success()
        }
        return try {
            val n = app.feedSync.run()
            if (inputData.getBoolean(KEY_MANUAL, false)) app.store.toast("Feed checked: $n new")
            Result.success()
        } catch (e: ApiException) {
            // Status 0 is a network failure: try again later. Anything else (401, 5xx) waits for the next period.
            if (e.status == 0 && !inputData.getBoolean(KEY_MANUAL, false)) Result.retry() else Result.success()
        }
    }

    companion object {
        private const val PERIODIC = "feed-check"
        private const val KEY_MANUAL = "manual"
        private val network = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

        fun schedule(ctx: Context) {
            val req = PeriodicWorkRequestBuilder<FeedWorker>(15, TimeUnit.MINUTES).setConstraints(network).build()
            WorkManager.getInstance(ctx).enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.KEEP, req)
        }

        fun cancel(ctx: Context) {
            WorkManager.getInstance(ctx).cancelUniqueWork(PERIODIC)
        }

        /** Debug hook `--es test_feed 1`: one check right away, through the same worker. */
        fun runOnce(ctx: Context) {
            val req = OneTimeWorkRequestBuilder<FeedWorker>().setConstraints(network).setInputData(workDataOf(KEY_MANUAL to true)).build()
            WorkManager.getInstance(ctx).enqueue(req)
        }
    }
}
