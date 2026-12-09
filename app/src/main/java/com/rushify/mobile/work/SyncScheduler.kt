package com.rushify.mobile.work

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import java.util.concurrent.TimeUnit

object SyncScheduler {
    private const val NAME = "rushify-periodic-refresh"

    private const val REFRESH_NAME = "rushify-session-refresh"
    const val REFRESH_INTERVAL_DAYS = 7L

    /** Weekly session refresh: keeps a user who opens the app about once a month signed in (refresh tokens roll for 30 days). */
    fun applyRefreshJob(context: Context, enabled: Boolean) {
        val wm = WorkManager.getInstance(context)
        if (!enabled) { wm.cancelUniqueWork(REFRESH_NAME); return }
        // First run a week from now (a just-signed-in session is fresh); without a delay WorkManager runs a periodic job straight away.
        val req = PeriodicWorkRequestBuilder<SessionRefreshWorker>(REFRESH_INTERVAL_DAYS, TimeUnit.DAYS)
            .setInitialDelay(REFRESH_INTERVAL_DAYS, TimeUnit.DAYS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        wm.enqueueUniquePeriodicWork(REFRESH_NAME, ExistingPeriodicWorkPolicy.KEEP, req)
    }

    /** Periodic (15 min minimum, Doze may delay). Not a promise of real-time updates. */
    fun schedule(context: Context) {
        val req = PeriodicWorkRequestBuilder<RushifySyncWorker>(15, TimeUnit.MINUTES)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.KEEP, req)
    }
}
