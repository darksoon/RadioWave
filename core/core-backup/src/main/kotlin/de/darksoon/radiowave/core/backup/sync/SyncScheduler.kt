// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.backup.sync

import android.content.Context
import android.os.SystemClock
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import java.util.concurrent.TimeUnit

/**
 * When to sync: as the app opens, as it is left (that covers what was changed meanwhile), after
 * listening to a podcast and twice a day in the background. WorkManager waits for a connection and outlives the process. Nothing is
 * planned while the sync is off.
 */
object SyncScheduler {
    private const val PERIODIC = "sync_periodic"
    private const val ONCE = "sync_once"

    /** Opening the app again right away asks the server no second time. */
    private const val MIN_GAP_MS = 60_000L
    private var openedAt: Long? = null

    private val online = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    /** At the app start and after switching on or off. */
    fun update(context: Context) {
        val work = WorkManager.getInstance(context)
        if (SyncModule.isOn(context)) {
            val request = PeriodicWorkRequestBuilder<SyncWorker>(12, TimeUnit.HOURS).setConstraints(online).build()
            work.enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.KEEP, request)
        } else {
            work.cancelUniqueWork(PERIODIC)
            work.cancelUniqueWork(ONCE)
        }
    }

    fun onAppOpened(context: Context) {
        val now = SystemClock.elapsedRealtime()
        if (openedAt?.let { now - it < MIN_GAP_MS } == true) return
        openedAt = now
        syncSoon(context)
    }

    fun onAppLeft(context: Context) = syncSoon(context)

    fun onListened(context: Context) = syncSoon(context)

    private fun syncSoon(context: Context) {
        if (!SyncModule.isOn(context)) return
        WorkManager.getInstance(context).enqueueUniqueWork(
            ONCE,
            // One that runs may have read the data already. It can be stopped at any point: see SyncManager.
            ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<SyncWorker>().setConstraints(online).build(),
        )
    }
}

class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface SyncEntryPoint {
        fun syncManager(): SyncManager
    }

    override suspend fun doWork(): Result {
        if (!SyncModule.isOn(applicationContext)) return Result.success()
        val result = EntryPointAccessors.fromApplication(applicationContext, SyncEntryPoint::class.java).syncManager().sync()
        if (result == SyncResult.ENDED || result == SyncResult.OFF) SyncScheduler.update(applicationContext)
        // Everything else only gets better with the next regular sync.
        return if (result == SyncResult.FAILED && runAttemptCount < 3) Result.retry() else Result.success()
    }
}
