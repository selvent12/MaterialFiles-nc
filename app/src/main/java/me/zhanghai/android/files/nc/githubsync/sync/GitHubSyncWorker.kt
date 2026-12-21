/*
 * nc fork: GitHub Downloads.
 */

package me.zhanghai.android.files.nc.githubsync.sync

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import me.zhanghai.android.files.app.notificationManager
import me.zhanghai.android.files.nc.githubsync.engine.GitHubException
import me.zhanghai.android.files.nc.githubsync.engine.GitHubSyncMode
import me.zhanghai.android.files.nc.githubsync.engine.SyncResult
import java.io.IOException

class GitHubSyncWorker(context: Context, parameters: WorkerParameters) :
    CoroutineWorker(context, parameters) {
    private val notificationId = NOTIFICATION_ID_BASE + (id.hashCode() and 0xFFFF)

    override suspend fun doWork(): Result {
        val isAutomatic = inputData.getBoolean(KEY_AUTOMATIC, false)
        val repoId = inputData.getString(KEY_REPO_ID)
        val action = SyncAction.entries.find { it.name == inputData.getString(KEY_ACTION) }
            ?: SyncAction.SYNC
        val repoIds = if (repoId != null) {
            listOf(repoId)
        } else {
            GitHubSync.store.entries.value
                .filter { !isAutomatic || it.config.syncMode != GitHubSyncMode.DISABLED }
                .map { it.config.id }
        }
        val otherApks = inputData.getStringArray(KEY_OTHER_APKS).orEmpty().toSet()
        var resetAt: Long? = null
        var newRateLimitError: String? = null
        var hasNetworkError = false
        for (id in repoIds) {
            val oldError = GitHubSync.store.get(id)?.state?.lastError
            val result = syncWithNotification(id, action, otherApks)
            val entry = GitHubSync.store.get(id) ?: continue
            when (result) {
                is SyncResult.Downloaded ->
                    GitHubNotifications.notifyDownloaded(applicationContext, entry, result)
                is SyncResult.UpdateAvailable ->
                    if (isAutomatic && result.isNew) {
                        GitHubNotifications.notifyUpdate(applicationContext, entry, result)
                    }
                is SyncResult.RateLimited ->
                    resetAt = maxOf(resetAt ?: 0, result.resetAtEpochSeconds)
                is SyncResult.Failed ->
                    if (result.error is IOException && result.error !is GitHubException) {
                        hasNetworkError = true
                    }
                is SyncResult.UpToDate, SyncResult.Cancelled -> {}
            }
            val error = entry.state.lastError
            if (error == null) {
                GitHubNotifications.cancelError(id)
            } else if (error != oldError && (isAutomatic || action == SyncAction.DOWNLOAD)) {
                if (result is SyncResult.RateLimited) {
                    newRateLimitError = error
                } else {
                    GitHubNotifications.notifyError(applicationContext, entry, error)
                }
            }
        }
        // Once for all the repositories, which share the limit.
        if (newRateLimitError != null) {
            GitHubNotifications.notifyRateLimit(applicationContext, newRateLimitError)
        } else if (resetAt == null) {
            GitHubNotifications.cancelRateLimit()
        }
        if (isAutomatic) {
            resetAt?.let { GitHubSyncScheduler.scheduleAfterRateLimit(applicationContext, it) }
            if (hasNetworkError && runAttemptCount < MAX_RETRIES) {
                return Result.retry()
            }
        }
        return Result.success()
    }

    @SuppressLint("MissingPermission")
    private suspend fun syncWithNotification(
        repoId: String,
        action: SyncAction,
        otherApks: Set<String>
    ): SyncResult =
        coroutineScope {
            val notificationJob = launch {
                var isForeground = false
                GitHubSync.manager.progress.collect { all ->
                    val progress = all[repoId]
                    if (progress != null && progress.status != DownloadProgress.Status.CHECKING) {
                        val notification = GitHubNotifications.createProgress(
                            applicationContext, repoId, progress
                        )
                        if (!isForeground) {
                            isForeground = true
                            try {
                                setForeground(createForegroundInfo(notification))
                            } catch (e: IllegalStateException) {
                                // Android 12+ does not allow it from the background. The download
                                // then has the time of a normal job, and resumes in the next one.
                                e.printStackTrace()
                                notificationManager.notify(notificationId, notification)
                            }
                        } else {
                            notificationManager.notify(notificationId, notification)
                        }
                    }
                    delay(500)
                }
            }
            try {
                GitHubSync.manager.sync(repoId, action, otherApks)
            } finally {
                notificationJob.cancel()
                notificationManager.cancel(notificationId)
            }
        }

    private fun createForegroundInfo(notification: android.app.Notification): ForegroundInfo =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(
                notificationId, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            ForegroundInfo(notificationId, notification)
        }

    companion object {
        private const val KEY_AUTOMATIC = "automatic"
        private const val KEY_REPO_ID = "repo_id"
        private const val KEY_ACTION = "action"
        private const val KEY_OTHER_APKS = "other_apks"
        private const val NOTIFICATION_ID_BASE = 0x47480000
        private const val MAX_RETRIES = 3

        fun createAutomaticData(): Data = workDataOf(KEY_AUTOMATIC to true)

        fun createManualData(repoId: String?, action: SyncAction): Data =
            workDataOf(KEY_REPO_ID to repoId, KEY_ACTION to action.name)

        fun createOtherApksData(repoId: String, names: List<String>): Data =
            workDataOf(
                KEY_REPO_ID to repoId, KEY_ACTION to SyncAction.DOWNLOAD.name,
                KEY_OTHER_APKS to names.toTypedArray()
            )
    }
}
