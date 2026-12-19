/*
 * nc fork: install apps split into several APK files.
 */

package me.zhanghai.android.files.nc.install

import android.app.PendingIntent
import android.content.pm.PackageInstaller
import android.os.Build
import android.widget.Toast
import java8.nio.file.Path
import me.zhanghai.android.files.R
import me.zhanghai.android.files.compat.mainExecutorCompat
import me.zhanghai.android.files.file.asFileSize
import me.zhanghai.android.files.filejob.FileJob
import me.zhanghai.android.files.filejob.FileJobReceiver
import me.zhanghai.android.files.filejob.fileJobNotificationTemplate
import me.zhanghai.android.files.filejob.getString
import me.zhanghai.android.files.nc.jobs.JobProgress
import me.zhanghai.android.files.provider.common.newInputStream
import me.zhanghai.android.files.provider.common.size
import me.zhanghai.android.files.util.showToast
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException

/**
 * Streams the APKs of a bundle (local, SMB or inside an archive) into one [PackageInstaller]
 * session and commits it. Android then shows its own confirmation; the result comes back to
 * [ApkBundleInstallReceiver]. Nothing is extracted to a folder: the APKs go straight to the
 * installer.
 */
class InstallApkBundleJob(private val file: Path) : FileJob() {
    @Throws(IOException::class)
    override fun run() {
        val fileName = file.fileName?.toString() ?: file.toString()
        val total = try {
            file.size()
        } catch (e: IOException) {
            -1L
        }
        val plan = scanBundlePlan()
        val installer = service.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            params.setInstallReason(android.content.pm.PackageManager.INSTALL_REASON_USER)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED)
        }
        val sessionId = installer.createSession(params)
        var committed = false
        try {
            installer.openSession(sessionId).use { session ->
                var apkCount = 0
                var obbCount = 0
                val counting = CountingInputStream(file.newInputStream().buffered()) { read ->
                    postProgress(fileName, read, total)
                }
                val buffer = ByteArray(BUFFER_SIZE)
                ApkBundles.openZipInputStream(counting).use { zip ->
                    while (true) {
                        if (Thread.interrupted()) {
                            throw InterruptedIOException()
                        }
                        val entry = zip.nextEntry ?: break
                        if (entry.isDirectory) {
                            continue
                        }
                        if (ApkBundles.isObb(entry.name)) {
                            ++obbCount
                            continue
                        }
                        if (!ApkBundles.shouldInstall(entry.name, plan)) {
                            continue
                        }
                        // Use a safe fixed session entry name (unique, no path separators).
                        val name = "split_${apkCount}.apk"
                        session.openWrite(name, 0, entry.size.takeIf { it >= 0 } ?: -1).use { out ->
                            while (true) {
                                if (Thread.interrupted()) {
                                    throw InterruptedIOException()
                                }
                                val count = zip.read(buffer)
                                if (count < 0) {
                                    break
                                }
                                out.write(buffer, 0, count)
                            }
                            if (Thread.interrupted()) {
                                throw InterruptedIOException()
                            }
                            session.fsync(out)
                        }
                        ++apkCount
                    }
                }
                if (apkCount == 0) {
                    toast(getString(R.string.nc_install_bundle_no_apk_format, fileName))
                    return
                }
                if (obbCount > 0) {
                    toast(getString(R.string.nc_install_bundle_obb_skipped_format, fileName))
                }
                session.commit(ApkBundleInstallReceiver.createIntentSender(service, sessionId, fileName))
                committed = true
            }
        } finally {
            if (!committed) {
                try {
                    installer.abandonSession(sessionId)
                } catch (e: SecurityException) {
                    e.printStackTrace()
                }
            }
        }
    }

    @Throws(IOException::class)
    private fun scanBundlePlan(): ApkBundles.BundlePlan {
        val entryNames = mutableListOf<String>()
        ApkBundles.openZipInputStream(file.newInputStream().buffered()).use { zip ->
            while (true) {
                if (Thread.interrupted()) {
                    throw InterruptedIOException()
                }
                val entry = zip.nextEntry ?: break
                if (!entry.isDirectory) {
                    entryNames.add(entry.name)
                }
            }
        }
        return ApkBundles.buildPlan(entryNames)
    }

    private var lastNotificationMillis = 0L

    private fun postProgress(fileName: String, read: Long, total: Long) {
        val now = System.currentTimeMillis()
        if (now - lastNotificationMillis < NOTIFICATION_INTERVAL_MILLIS) {
            return
        }
        lastNotificationMillis = now
        val cancel = PendingIntent.getBroadcast(
            service, id + 1, FileJobReceiver.createIntent(id),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val title = getString(R.string.nc_install_bundle_notification_title_format, fileName)
        val progress = if (total > 0) {
            (read * PROGRESS_MAX / total).toInt().coerceIn(0, PROGRESS_MAX)
        } else {
            0
        }
        val notification = fileJobNotificationTemplate.createBuilder(service).apply {
            setContentTitle(title)
            if (total > 0) {
                setProgress(PROGRESS_MAX, progress, false)
            } else {
                setProgress(0, 0, true)
            }
            addAction(R.drawable.close_icon_white_24dp, getString(android.R.string.cancel), cancel)
        }.build()
        service.notificationManager.notify(id, notification)
        // The same progress inside the app (Android TV hides notifications).
        val sizes = read.asFileSize().formatHumanReadable(service) +
            if (total > 0) " / " + total.asFileSize().formatHumanReadable(service) else ""
        JobProgress.publish(this, title, sizes, PROGRESS_MAX, progress, total <= 0, true)
    }

    private fun toast(text: CharSequence) {
        service.mainExecutorCompat.execute { service.showToast(text, Toast.LENGTH_LONG) }
    }

    /** Counts the bytes read from the bundle file, for the progress notification. */
    private class CountingInputStream(
        input: InputStream,
        private val onRead: (Long) -> Unit
    ) : FilterInputStream(input) {
        private var count = 0L

        override fun read(): Int = super.read().also { if (it >= 0) onRead(++count) }

        override fun read(b: ByteArray, off: Int, len: Int): Int =
            super.read(b, off, len).also { if (it > 0) { count += it; onRead(count) } }

        override fun skip(n: Long): Long = super.skip(n).also { count += it; onRead(count) }
    }

    companion object {
        private const val BUFFER_SIZE = 64 * 1024
        private const val PROGRESS_MAX = 1000
        private const val NOTIFICATION_INTERVAL_MILLIS = 500L
    }
}
