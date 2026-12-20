/*
 * nc fork: LocalSend v2 LAN-only file upload job.
 */

package me.zhanghai.android.files.nc.share

import android.app.PendingIntent
import me.zhanghai.android.files.R
import me.zhanghai.android.files.file.asFileSize
import me.zhanghai.android.files.filejob.FileJob
import me.zhanghai.android.files.filejob.FileJobReceiver
import me.zhanghai.android.files.filejob.fileJobNotificationTemplate
import me.zhanghai.android.files.filejob.getString
import me.zhanghai.android.files.nc.jobs.JobProgress
import java.io.IOException
import java.io.InterruptedIOException

/**
 * Uploads accepted files of a LocalSend v2 session over the local network inside [FileJobService].
 * Progress is posted to both the foreground notification and [JobProgress] (for the in-app band).
 */
class LocalSendSendJob(
    private val peer: LocalSendPeer,
    private val selfInfo: LocalSendDeviceInfo,
    private val identity: LocalSendIdentity,
    private val items: List<SendSourceItem>,
    private val sessionId: String,
    private val tokens: Map<String, String>
) : FileJob() {
    private var lastNotificationMillis = 0L

    @Throws(IOException::class)
    override fun run() {
        val acceptedItems = items.filter { it.id in tokens }
        if (acceptedItems.isEmpty()) {
            return
        }
        val totalFiles = acceptedItems.size
        val totalBytes = acceptedItems.sumOf { it.size.coerceAtLeast(0L) }
        var bytesCompleted = 0L

        postProgress(
            currentFile = acceptedItems.first().relativeName,
            fileIndex = 1,
            totalFiles = totalFiles,
            bytesSent = 0L,
            totalBytes = totalBytes,
            force = true
        )

        try {
            for ((index, item) in acceptedItems.withIndex()) {
                if (Thread.interrupted() || isCancelled) {
                    throw InterruptedIOException()
                }
                val token = tokens[item.id] ?: continue
                LocalSendClient.uploadFile(
                    peer = peer,
                    identity = identity,
                    sessionId = sessionId,
                    item = item,
                    token = token
                ) { fileBytesSent ->
                    if (Thread.interrupted() || isCancelled) {
                        throw InterruptedIOException()
                    }
                    postProgress(
                        currentFile = item.relativeName,
                        fileIndex = index + 1,
                        totalFiles = totalFiles,
                        bytesSent = bytesCompleted + fileBytesSent,
                        totalBytes = totalBytes,
                        force = false
                    )
                }
                bytesCompleted += item.size.coerceAtLeast(0L)
                postProgress(
                    currentFile = item.relativeName,
                    fileIndex = index + 1,
                    totalFiles = totalFiles,
                    bytesSent = bytesCompleted,
                    totalBytes = totalBytes,
                    force = true
                )
            }
        } catch (t: Throwable) {
            if (JobProgress.isCancellation(t, isCancelled)) {
                // Clear interrupt flag briefly so the cancel request can reach the peer.
                Thread.interrupted()
                runCatching {
                    LocalSendClient.cancelSession(peer, identity, sessionId)
                }
                if (t is InterruptedIOException) {
                    throw t
                }
                throw InterruptedIOException().apply { initCause(t) }
            }
            throw t
        }
    }

    private fun postProgress(
        currentFile: String,
        fileIndex: Int,
        totalFiles: Int,
        bytesSent: Long,
        totalBytes: Long,
        force: Boolean
    ) {
        val now = System.currentTimeMillis()
        if (!force && now - lastNotificationMillis < NOTIFICATION_INTERVAL_MILLIS) {
            return
        }
        lastNotificationMillis = now

        val title = getString(R.string.nc_lan_sending_title_format, peer.info.alias)
        val sentText = bytesSent.asFileSize().formatHumanReadable(service)
        val totalText = totalBytes.asFileSize().formatHumanReadable(service)
        val text = getString(
            R.string.nc_lan_sending_progress_format,
            fileIndex,
            totalFiles,
            currentFile,
            sentText,
            totalText
        )
        val indeterminate = totalBytes <= 0L
        val progress = if (!indeterminate) {
            (bytesSent * PROGRESS_MAX / totalBytes).toInt().coerceIn(0, PROGRESS_MAX)
        } else {
            0
        }
        val cancelIntent = PendingIntent.getBroadcast(
            service,
            id + 1,
            FileJobReceiver.createIntent(id),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = fileJobNotificationTemplate.createBuilder(service).apply {
            setContentTitle(title)
            setContentText(text)
            if (indeterminate) {
                setProgress(0, 0, true)
            } else {
                setProgress(PROGRESS_MAX, progress, false)
            }
            addAction(
                R.drawable.close_icon_white_24dp,
                getString(android.R.string.cancel),
                cancelIntent
            )
        }.build()
        service.notificationManager.notify(id, notification)
        JobProgress.publish(this, title, text, PROGRESS_MAX, progress, indeterminate, true)
    }

    companion object {
        private const val PROGRESS_MAX = 1000
        private const val NOTIFICATION_INTERVAL_MILLIS = 500L
    }
}
