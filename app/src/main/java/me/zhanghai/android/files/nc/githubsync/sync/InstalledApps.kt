/*
 * nc fork: GitHub Downloads.
 */

package me.zhanghai.android.files.nc.githubsync.sync

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import java8.nio.file.Path
import java8.nio.file.Paths
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import me.zhanghai.android.files.compat.getPackageArchiveInfoCompat
import me.zhanghai.android.files.compat.longVersionCodeCompat
import me.zhanghai.android.files.nc.githubsync.data.GitHubRepoStore
import me.zhanghai.android.files.nc.githubsync.data.RepoEntry
import me.zhanghai.android.files.provider.linux.isLinuxPath
import java.io.File
import java.net.URI
import java.util.concurrent.ConcurrentHashMap

/** What a repository provides, compared with what is installed on this device. */
data class AppStatus(
    /** Null when not installed. */
    val installedVersion: String?,
    /** The downloaded APK, when it is not installed or newer than what is. */
    val apkToInstall: Path?
)

object InstalledApps {
    private class CachedInfo(val lastModified: Long, val info: PackageInfo?)

    private val archiveInfos = ConcurrentHashMap<String, CachedInfo>()

    /** Null when what the repository provides is not known to be an app. */
    fun getStatus(context: Context, store: GitHubRepoStore, entry: RepoEntry): AppStatus? {
        val apk = findApk(entry)
        val apkInfo = apk?.let { getArchiveInfo(context, it.toFile()) }
        // Also learnt from an APK that was kept instead of downloaded; and still known after the
        // file is deleted.
        val packageName = entry.state.packageName ?: apkInfo?.packageName ?: return null
        if (entry.state.packageName == null) {
            store.updateState(entry.config.id) { it.copy(packageName = packageName) }
        }
        val installedInfo = try {
            context.packageManager.getPackageInfo(packageName, 0)
        } catch (_: PackageManager.NameNotFoundException) {
            null
        }
        val canInstall = apkInfo?.packageName == packageName && (
            installedInfo == null || isUpdate(
                installedInfo.longVersionCodeCompat, installedInfo.versionName,
                apkInfo.longVersionCodeCompat, apkInfo.versionName
            )
        )
        return AppStatus(
            installedInfo?.let { it.versionName ?: "?" }, apk.takeIf { canInstall }
        )
    }

    /** Some projects build each version with the same code; Android refuses only a lower one. */
    fun isUpdate(
        installedCode: Long,
        installedName: String?,
        apkCode: Long,
        apkName: String?
    ): Boolean =
        apkCode > installedCode || (apkCode == installedCode && apkName != installedName)

    /** Among several APKs NC cannot know which one to install. */
    private fun findApk(entry: RepoEntry): Path? =
        entry.state.downloadedFileUris.mapNotNull { uri ->
            try {
                Paths.get(URI.create(uri))
            } catch (_: RuntimeException) {
                null
            }
        }.singleOrNull { it.fileName.toString().endsWith(".apk", true) }
            ?.takeIf { it.isLinuxPath && it.toFile().canRead() }

    private fun getArchiveInfo(context: Context, apk: File): PackageInfo? {
        val lastModified = apk.lastModified()
        archiveInfos[apk.path]?.takeIf { it.lastModified == lastModified }?.let { return it.info }
        val info = readArchiveInfo(context, apk)
        archiveInfos[apk.path] = CachedInfo(lastModified, info)
        return info
    }

    private fun readArchiveInfo(context: Context, apk: File): PackageInfo? =
        try {
            context.packageManager.getPackageArchiveInfoCompat(apk.path, 0)
        } catch (e: RuntimeException) {
            e.printStackTrace()
            null
        }

    fun readPackageName(context: Context, apk: File): String? =
        readArchiveInfo(context, apk)?.packageName

    /** Emits at once, and each time an app is installed, updated or removed. */
    fun changes(context: Context): Flow<Unit> = callbackFlow {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                trySend(Unit)
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addDataScheme("package")
        }
        ContextCompat.registerReceiver(
            context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED
        )
        send(Unit)
        awaitClose { context.unregisterReceiver(receiver) }
    }.conflate()
}
