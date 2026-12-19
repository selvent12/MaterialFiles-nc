/*
 * nc fork: installed apps shown as files (apps:// provider).
 */

package me.zhanghai.android.files.nc.apps

import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.os.SystemClock
import androidx.core.content.pm.PackageInfoCompat
import java8.nio.channels.SeekableByteChannel
import me.zhanghai.android.files.app.application
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream

/** One installed app, seen as one file. */
internal class InstalledApp(
    val packageName: String,
    val label: String,
    val versionName: String?,
    val versionCode: Long,
    /** base.apk first, then the split APKs. */
    val apkFiles: List<File>,
    val firstInstallTime: Long,
    val lastUpdateTime: Long,
    val isSystem: Boolean
) {
    /** Set by [InstalledApps] once the whole list is known (duplicate names get the package). */
    lateinit var fileName: String
        internal set

    val isSplit: Boolean
        get() = apkFiles.size > 1

    private val zipEntries: List<SplitApkZip.Entry>
        get() = apkFiles.map { SplitApkZip.Entry(it.name, it) }

    /** Exact size of what [open] returns. */
    val size: Long
        get() = if (isSplit) SplitApkZip.size(zipEntries) else apkFiles[0].length()

    /** A single APK as it is, or a ZIP with all the APKs (format of SAI and other installers). */
    @Throws(IOException::class)
    fun open(): InputStream =
        if (isSplit) SplitApkZip.open(zipEntries) else FileInputStream(apkFiles[0])

    /** Read-only random-access channel for single APKs and split-app ZIPs. */
    @Throws(IOException::class)
    fun openChannel(): SeekableByteChannel =
        if (isSplit) SplitApkZip.openChannel(zipEntries) else ApkFileChannel(apkFiles[0])

    internal fun baseFileName(): String {
        val version = versionName?.takeIf { it.isNotBlank() } ?: versionCode.toString()
        return "${sanitize(label).ifEmpty { packageName }}_${sanitize(version)}"
    }

    internal val extension: String
        get() = if (isSplit) ".zip" else ".apk"

    companion object {
        private val ILLEGAL_CHARS = Regex("[\\\\/:*?\"<>|\\p{Cntrl}]")
        private val WHITESPACE = Regex("\\s+")

        private fun sanitize(text: String): String {
            val cleaned = text.replace(ILLEGAL_CHARS, "_")
                .trim()
                .replace(WHITESPACE, "_")
                .trimStart('.')
            val result = StringBuilder(minOf(cleaned.length, 80))
            var i = 0
            while (i < cleaned.length && result.length < 80) {
                val ch = cleaned[i]
                if (ch.isHighSurrogate()) {
                    if (i + 1 < cleaned.length && cleaned[i + 1].isLowSurrogate()) {
                        if (result.length + 2 <= 80) {
                            result.append(ch)
                            result.append(cleaned[i + 1])
                        } else {
                            break
                        }
                        i += 2
                        continue
                    } else {
                        ++i
                        continue
                    }
                } else if (ch.isLowSurrogate()) {
                    ++i
                    continue
                }
                result.append(ch)
                ++i
            }
            return result.toString()
        }
    }
}

/**
 * The list of installed apps, split in user apps (the root of apps://) and system apps (its
 * "System" directory). Listings are kept for a few seconds because the file list asks for the
 * attributes of every file right after listing the directory.
 */
internal object InstalledApps {
    const val SYSTEM_DIRECTORY_NAME = "System"

    private const val CACHE_MILLIS = 5_000L

    private class Listing(val time: Long, val apps: Map<String, InstalledApp>)

    private val listings = arrayOfNulls<Listing>(2)

    private fun indexOf(system: Boolean) = if (system) 1 else 0

    /** Always reads the list again (used when the directory itself is listed). */
    @Synchronized
    fun list(system: Boolean): Collection<InstalledApp> = load(system).apps.values

    @Synchronized
    fun find(system: Boolean, fileName: String): InstalledApp? {
        val index = indexOf(system)
        val cached = listings[index]
        val fromCache = cached != null &&
            SystemClock.elapsedRealtime() - cached.time < CACHE_MILLIS
        val listing = if (fromCache) cached else load(system)
        val app = listing.apps[fileName] ?: return null
        if (app.apkFiles.all { it.isFile }) {
            return app
        }
        if (fromCache) {
            listings[index] = null
            val refreshed = load(system).apps[fileName]
            if (refreshed != null && refreshed.apkFiles.all { it.isFile }) {
                return refreshed
            }
        }
        return null
    }

    @Synchronized
    fun invalidate() {
        listings.fill(null)
    }

    private fun load(system: Boolean): Listing {
        val packageManager = application.packageManager
        @Suppress("DEPRECATION")
        val packages: List<PackageInfo> = packageManager.getInstalledPackages(0)
        val apps = packages.mapNotNull { packageInfo ->
            val applicationInfo = packageInfo.applicationInfo ?: return@mapNotNull null
            val isSystem = applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM != 0
            if (isSystem != system) {
                return@mapNotNull null
            }
            val sourceDir = applicationInfo.sourceDir ?: return@mapNotNull null
            val apkFiles = listOf(File(sourceDir)) +
                (applicationInfo.splitSourceDirs?.map { File(it) } ?: emptyList())
            InstalledApp(
                packageInfo.packageName, applicationInfo.loadLabel(packageManager).toString(),
                packageInfo.versionName, PackageInfoCompat.getLongVersionCode(packageInfo),
                apkFiles, packageInfo.firstInstallTime, packageInfo.lastUpdateTime, isSystem
            )
        }.sortedBy { it.packageName }
        // Two apps with the same name and version keep apart by their package name.
        val nameCounts = apps.groupingBy { it.baseFileName() + it.extension }.eachCount()
        val byName = LinkedHashMap<String, InstalledApp>()
        for (app in apps) {
            val base = app.baseFileName()
            val ext = app.extension
            val initial = base + ext
            var candidate = if (nameCounts.getValue(initial) > 1) {
                "${base}_${app.packageName}$ext"
            } else {
                initial
            }
            var counter = 2
            while (candidate in byName) {
                candidate = "${base}_${app.packageName}_$counter$ext"
                ++counter
            }
            app.fileName = candidate
            byName[candidate] = app
        }
        return Listing(SystemClock.elapsedRealtime(), byName).also {
            listings[indexOf(system)] = it
        }
    }
}
