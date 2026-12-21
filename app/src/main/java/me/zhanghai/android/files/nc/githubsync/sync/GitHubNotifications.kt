/*
 * nc fork: GitHub Downloads.
 */

package me.zhanghai.android.files.nc.githubsync.sync

import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import java8.nio.file.Path
import java8.nio.file.Paths
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.notificationManager
import me.zhanghai.android.files.file.asFileSize
import me.zhanghai.android.files.file.fileProviderUri
import me.zhanghai.android.files.nc.dualpane.DualPaneActivity
import me.zhanghai.android.files.nc.githubsync.data.RepoEntry
import me.zhanghai.android.files.nc.githubsync.engine.SyncResult
import me.zhanghai.android.files.nc.githubsync.ui.GitHubReposActivity
import me.zhanghai.android.files.util.NotificationChannelTemplate
import me.zhanghai.android.files.util.NotificationTemplate
import me.zhanghai.android.files.util.createInstallPackageIntent
import me.zhanghai.android.files.util.createIntent
import java.net.URI

object GitHubNotifications {
    private const val TAG_UPDATE = "nc_github_update:"
    private const val TAG_ERROR = "nc_github_error:"
    private const val TAG_RATE_LIMIT = "nc_github_rate_limit"

    private val progressTemplate = NotificationTemplate(
        NotificationChannelTemplate(
            "github_sync_progress", R.string.nc_github_channel_progress,
            NotificationManagerCompat.IMPORTANCE_LOW, showBadge = false
        ),
        colorRes = R.color.color_primary,
        smallIcon = R.drawable.notification_icon,
        ongoing = true,
        onlyAlertOnce = true,
        category = NotificationCompat.CATEGORY_PROGRESS,
        priority = NotificationCompat.PRIORITY_LOW
    )

    private val updateTemplate = NotificationTemplate(
        NotificationChannelTemplate(
            "github_sync_updates", R.string.nc_github_channel_updates,
            NotificationManagerCompat.IMPORTANCE_DEFAULT
        ),
        colorRes = R.color.color_primary,
        smallIcon = R.drawable.notification_icon,
        autoCancel = true
    )

    private val errorTemplate = NotificationTemplate(
        NotificationChannelTemplate(
            "github_sync_errors", R.string.nc_github_channel_errors,
            NotificationManagerCompat.IMPORTANCE_DEFAULT
        ),
        colorRes = R.color.color_primary,
        smallIcon = R.drawable.notification_icon,
        autoCancel = true,
        category = NotificationCompat.CATEGORY_ERROR
    )

    private fun createBuilder(
        context: Context,
        template: NotificationTemplate
    ): NotificationCompat.Builder {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            // Does nothing if it exists, except for the name in the current language.
            notificationManager.createNotificationChannel(template.channelTemplate.create(context))
        }
        return template.createBuilder(context)
    }

    fun createProgress(
        context: Context,
        repoId: String,
        progress: DownloadProgress
    ): Notification =
        createBuilder(context, progressTemplate)
            .setContentTitle(progress.fileName)
            .setContentText(formatProgress(context, progress))
            .setProgress(100, progress.percent ?: 0, progress.percent == null)
            .setContentIntent(createReposIntent(context))
            .addAction(
                0, context.getString(android.R.string.cancel),
                GitHubActionReceiver.createIntent(
                    context, GitHubActionReceiver.ACTION_CANCEL, repoId
                )
            )
            .build()

    fun formatProgress(context: Context, progress: DownloadProgress): String =
        when (progress.status) {
            DownloadProgress.Status.CHECKING ->
                context.getString(R.string.nc_github_status_checking)
            DownloadProgress.Status.SAVING -> context.getString(R.string.nc_github_status_saving)
            DownloadProgress.Status.DOWNLOADING -> {
                fun format(size: Long) = size.asFileSize().formatHumanReadable(context)
                context.getString(
                    R.string.nc_github_status_downloading_format,
                    progress.percent?.let { "$it%" } ?: "…", format(progress.bytes),
                    progress.total?.let { format(it) } ?: "?", format(progress.bytesPerSecond)
                )
            }
        }

    fun notifyDownloaded(context: Context, entry: RepoEntry, result: SyncResult.Downloaded) {
        val repoId = entry.config.id
        val paths = result.fileUris.mapNotNull {
            try {
                Paths.get(URI.create(it))
            } catch (e: RuntimeException) {
                e.printStackTrace()
                null
            }
        }
        val builder = createBuilder(context, updateTemplate)
            .setContentTitle(entry.config.fullName)
            .setContentText(
                context.getString(
                    R.string.nc_github_downloaded_format, result.version,
                    paths.joinToString { it.fileName.toString() }
                )
            )
        paths.firstOrNull()?.parent?.let { folder ->
            val openFolder = createOpenFolderIntent(context, repoId, folder)
            builder.setContentIntent(openFolder)
            builder.addAction(0, context.getString(R.string.nc_github_open_folder), openFolder)
        }
        val apk = paths.singleOrNull()?.takeIf { it.fileName.toString().endsWith(".apk", true) }
        // Before Android 7 the installer cannot read from NC.
        if (result.isForThisDevice && apk != null &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            // Android asks before it installs.
            builder.addAction(
                0, context.getString(R.string.nc_github_install),
                PendingIntent.getActivity(
                    context, requestCode(repoId, 1),
                    apk.fileProviderUri.createInstallPackageIntent()
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            )
        }
        notify(TAG_UPDATE + repoId, builder.build())
    }

    fun notifyUpdate(context: Context, entry: RepoEntry, result: SyncResult.UpdateAvailable) {
        val builder = createBuilder(context, updateTemplate)
            .setContentTitle(entry.config.fullName)
            .setContentText(
                context.getString(R.string.nc_github_available_format, result.candidate.version)
            )
            .setContentIntent(createReposIntent(context))
        if (result.candidate.assets.isNotEmpty()) {
            builder.addAction(
                0, context.getString(R.string.nc_github_download_now),
                GitHubActionReceiver.createIntent(
                    context, GitHubActionReceiver.ACTION_DOWNLOAD, entry.config.id
                )
            )
        }
        notify(TAG_UPDATE + entry.config.id, builder.build())
    }

    fun notifyError(context: Context, entry: RepoEntry, error: String) {
        notifyError(context, TAG_ERROR + entry.config.id, entry.config.fullName, error)
    }

    fun notifyRateLimit(context: Context, error: String) {
        notifyError(context, TAG_RATE_LIMIT, context.getString(R.string.nc_github_title), error)
    }

    fun cancelRateLimit() {
        notificationManager.cancel(TAG_RATE_LIMIT, 1)
    }

    private fun notifyError(context: Context, tag: String, title: String, error: String) {
        notify(
            tag,
            createBuilder(context, errorTemplate)
                .setContentTitle(title)
                .setContentText(error)
                .setStyle(NotificationCompat.BigTextStyle().bigText(error))
                .setContentIntent(createReposIntent(context))
                .build()
        )
    }

    fun cancelError(repoId: String) {
        notificationManager.cancel(TAG_ERROR + repoId, 1)
    }

    fun cancelAll(repoId: String) {
        cancelError(repoId)
        cancelUpdate(repoId)
    }

    fun cancelUpdate(repoId: String) {
        notificationManager.cancel(TAG_UPDATE + repoId, 1)
    }

    // Without the permission nothing is shown; the list has the same information.
    @SuppressLint("MissingPermission")
    private fun notify(tag: String, notification: Notification) {
        notificationManager.notify(tag, 1, notification)
    }

    private fun createReposIntent(context: Context): PendingIntent =
        PendingIntent.getActivity(
            context, 0,
            GitHubReposActivity::class.createIntent().addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

    private fun createOpenFolderIntent(
        context: Context,
        repoId: String,
        folder: Path
    ): PendingIntent =
        PendingIntent.getActivity(
            context, requestCode(repoId, 0), DualPaneActivity.createViewIntent(folder),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

    private fun requestCode(repoId: String, kind: Int): Int = repoId.hashCode() * 4 + kind
}

/** The "Cancel" and "Download" buttons of the notifications. */
class GitHubActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val repoId = intent.getStringExtra(EXTRA_REPO_ID) ?: return
        when (intent.action) {
            ACTION_CANCEL -> GitHubSync.manager.cancel(repoId)
            ACTION_DOWNLOAD -> {
                GitHubNotifications.cancelUpdate(repoId)
                GitHubSyncScheduler.runNow(context, repoId, SyncAction.DOWNLOAD)
            }
        }
    }

    companion object {
        const val ACTION_CANCEL = "me.zhanghai.android.files.nc.githubsync.CANCEL"
        const val ACTION_DOWNLOAD = "me.zhanghai.android.files.nc.githubsync.DOWNLOAD"
        private const val EXTRA_REPO_ID = "repo_id"

        fun createIntent(context: Context, action: String, repoId: String): PendingIntent =
            PendingIntent.getBroadcast(
                context, repoId.hashCode(),
                Intent(context, GitHubActionReceiver::class.java)
                    .setAction(action)
                    .putExtra(EXTRA_REPO_ID, repoId),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
    }
}
