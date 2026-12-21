/*
 * nc fork: GitHub Downloads.
 */

package me.zhanghai.android.files.nc.githubsync.sync

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import me.zhanghai.android.files.nc.githubsync.engine.GitHubSyncMode
import java.util.concurrent.TimeUnit

object GitHubSyncScheduler {
    private const val WORK_PERIODIC = "nc_github_periodic"
    private const val WORK_AFTER_RATE_LIMIT = "nc_github_after_rate_limit"
    private const val WORK_ALL = "nc_github_all"
    private const val WORK_REPO_PREFIX = "nc_github_repo_"

    /**
     * Applies the settings. Without a repository to check automatically nothing is scheduled, so
     * NC makes no connection to the internet until the user adds one.
     */
    fun reschedule(context: Context) {
        val workManager = WorkManager.getInstance(context)
        val hours = GitHubSync.preferences.intervalHours
        val hasRepos = GitHubSync.store.entries.value.any {
            it.config.syncMode != GitHubSyncMode.DISABLED
        }
        if (hours == 0 || !hasRepos) {
            workManager.cancelUniqueWork(WORK_PERIODIC)
            workManager.cancelUniqueWork(WORK_AFTER_RATE_LIMIT)
            return
        }
        workManager.enqueueUniquePeriodicWork(
            WORK_PERIODIC, ExistingPeriodicWorkPolicy.UPDATE,
            PeriodicWorkRequestBuilder<GitHubSyncWorker>(hours.toLong(), TimeUnit.HOURS)
                // Else it would run at once, besides the check that follows saving a repository.
                .setInitialDelay(hours.toLong(), TimeUnit.HOURS)
                .setConstraints(createConstraints())
                .setInputData(GitHubSyncWorker.createAutomaticData())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 10, TimeUnit.MINUTES)
                .build()
        )
    }

    fun scheduleAfterRateLimit(context: Context, resetAtEpochSeconds: Long) {
        val delay = resetAtEpochSeconds - System.currentTimeMillis() / 1000 + 60
        WorkManager.getInstance(context).enqueueUniqueWork(
            WORK_AFTER_RATE_LIMIT, ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<GitHubSyncWorker>()
                .setInitialDelay(delay.coerceIn(60, 24 * 60 * 60), TimeUnit.SECONDS)
                .setConstraints(createConstraints())
                .setInputData(GitHubSyncWorker.createAutomaticData())
                .build()
        )
    }

    private fun createConstraints(): Constraints {
        val preferences = GitHubSync.preferences
        return Constraints.Builder()
            .setRequiredNetworkType(
                if (preferences.requiresUnmetered) NetworkType.UNMETERED else NetworkType.CONNECTED
            )
            .setRequiresCharging(preferences.requiresCharging)
            .setRequiresBatteryNotLow(preferences.requiresBatteryNotLow)
            .build()
    }

    /** Asked for by the user: starts at once, and without a network fails with a clear message. */
    fun runNow(context: Context, repoId: String, action: SyncAction) {
        WorkManager.getInstance(context).enqueueUniqueWork(
            // By action, else a download asked for during a check would be dropped. The manager
            // does one after the other.
            WORK_REPO_PREFIX + repoId + "_" + action.name, ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<GitHubSyncWorker>()
                .setInputData(GitHubSyncWorker.createManualData(repoId, action))
                .build()
        )
    }

    /** Another choice of APKs waits for the one before. */
    fun downloadOtherApks(context: Context, repoId: String, names: List<String>) {
        WorkManager.getInstance(context).enqueueUniqueWork(
            WORK_REPO_PREFIX + repoId + "_other_apks", ExistingWorkPolicy.APPEND_OR_REPLACE,
            OneTimeWorkRequestBuilder<GitHubSyncWorker>()
                .setInputData(GitHubSyncWorker.createOtherApksData(repoId, names))
                .build()
        )
    }

    fun runAllNow(context: Context) {
        WorkManager.getInstance(context).enqueueUniqueWork(
            WORK_ALL, ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<GitHubSyncWorker>()
                .setInputData(GitHubSyncWorker.createManualData(null, SyncAction.SYNC))
                .build()
        )
    }
}
