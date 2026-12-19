/*
 * nc fork: installed apps shown as files (apps:// provider) - drawer entry, icons, details.
 */

package me.zhanghai.android.files.nc.apps

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.provider.Settings
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import coil.ImageLoader
import coil.fetch.FetchResult
import coil.request.Options
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java8.nio.file.NoSuchFileException
import java8.nio.file.Path
import java8.nio.file.attribute.BasicFileAttributes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.application
import me.zhanghai.android.files.coil.AppIconFetcher
import me.zhanghai.android.files.file.FileItem
import me.zhanghai.android.files.file.asFileSize
import me.zhanghai.android.files.navigation.NavigationItem
import me.zhanghai.android.files.navigation.NavigationRoot
import me.zhanghai.android.files.util.getDimensionPixelSize
import me.zhanghai.android.files.util.showToast
import java.io.Closeable
import java.io.IOException
import java.text.DateFormat
import java.util.Date

/** "Apps" in the navigation drawer (hook: `navigationItems`). */
class AppsNavigationItem : NavigationItem(), NavigationRoot {
    override val path: Path
        get() = AppsFileSystemProvider.rootPath

    override val id: Long = R.string.nc_apps_title.toLong()

    override val iconRes: Int = R.drawable.nc_apps_icon_white_24dp

    override fun getTitle(context: Context): String = context.getString(R.string.nc_apps_title)

    override fun getName(context: Context): String = getTitle(context)

    override fun isChecked(listener: Listener): Boolean = listener.currentPath == path

    override fun onClick(listener: Listener) {
        listener.navigateToRoot(path)
        listener.closeNavigationDrawer()
    }
}

/** App icons for the files of apps:// (hooks: `PathAttributesFetcher`, `supportsThumbnail`). */
object AppsIcons {
    fun supportsThumbnail(path: Path, attributes: BasicFileAttributes): Boolean =
        path is AppsPath && attributes.isRegularFile

    private val fetcherFactory by lazy {
        object : AppIconFetcher.Factory<AppsPath>(
            application.getDimensionPixelSize(R.dimen.large_icon_size), application
        ) {
            override fun getApplicationInfo(data: AppsPath): Pair<ApplicationInfo, Closeable?> {
                val app = (AppsNode.of(data) as? AppsNode.App)?.app
                    ?: throw IOException("Not an app: $data")
                return application.packageManager.getApplicationInfo(app.packageName, 0) to null
            }
        }
    }

    /** @return null if [path] is not a file of apps:// */
    suspend fun fetch(path: Path, options: Options, imageLoader: ImageLoader): FetchResult? {
        if (path !is AppsPath) {
            return null
        }
        return fetcherFactory.create(path, options, imageLoader).fetch()
    }
}

/** Tapping an app in apps:// shows its details (hook: `FileListFragment.openFile`). */
object AppDetailsDialog {
    /** @return true if [file] is an app of apps:// and is handled here */
    fun open(fragment: Fragment, file: FileItem): Boolean {
        val path = file.path as? AppsPath ?: return false
        if (file.attributes.isDirectory) {
            return false
        }
        fragment.viewLifecycleOwner.lifecycleScope.launch {
            val app = withContext(Dispatchers.IO) {
                try {
                    (AppsNode.of(path) as? AppsNode.App)?.app
                } catch (e: NoSuchFileException) {
                    null
                }
            }
            if (!fragment.isAdded) {
                return@launch
            }
            if (app == null) {
                fragment.requireContext().showToast(R.string.nc_apps_not_installed)
                return@launch
            }
            show(fragment, app)
        }
        return true
    }

    private fun show(fragment: Fragment, app: InstalledApp) {
        val context = fragment.requireContext()
        val packageManager = context.packageManager
        val dateFormat = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
        val message = context.getString(
            R.string.nc_apps_details_format, app.packageName,
            app.versionName ?: "", app.versionCode,
            app.size.asFileSize().formatHumanReadable(context), app.apkFiles.size,
            dateFormat.format(Date(app.firstInstallTime)),
            dateFormat.format(Date(app.lastUpdateTime))
        )
        val launchIntent = packageManager.getLaunchIntentForPackage(app.packageName)
            ?: packageManager.getLeanbackLaunchIntentForPackage(app.packageName)
        val icon = try {
            packageManager.getApplicationIcon(app.packageName)
        } catch (e: Exception) {
            null
        }
        MaterialAlertDialogBuilder(context)
            .setTitle(app.label)
            .setIcon(icon)
            .setMessage(message)
            .apply {
                if (launchIntent != null) {
                    setPositiveButton(R.string.nc_apps_open) { _, _ ->
                        start(context, launchIntent)
                    }
                }
                if (!app.isSystem) {
                    setNegativeButton(R.string.nc_apps_uninstall) { _, _ ->
                        start(
                            context,
                            Intent(Intent.ACTION_DELETE, Uri.parse("package:${app.packageName}"))
                        )
                    }
                }
            }
            .setNeutralButton(R.string.nc_apps_system_info) { _, _ ->
                start(
                    context, Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", app.packageName, null)
                    )
                )
            }
            .show()
            .also { me.zhanghai.android.files.nc.tv.TvUi.focusMainButton(it) }
    }

    private fun start(context: Context, intent: Intent) {
        try {
            context.startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            e.printStackTrace()
            context.showToast(R.string.nc_apps_cannot_open)
        } catch (e: SecurityException) {
            e.printStackTrace()
            context.showToast(R.string.nc_apps_cannot_open)
        }
    }
}
