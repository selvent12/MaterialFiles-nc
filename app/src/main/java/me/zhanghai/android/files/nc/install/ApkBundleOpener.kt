/*
 * nc fork: install apps split into several APK files.
 */

package me.zhanghai.android.files.nc.install

import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.R
import me.zhanghai.android.files.file.FileItem
import me.zhanghai.android.files.filejob.FileJobService

/**
 * Called when a file is opened in the file list (the only hook in upstream code:
 * `FileListFragment.openFile`).
 *
 * - `.apks`, `.xapk`, `.apkm`: asks to install.
 * - `.zip` whose first entry is an APK: asks "install" or "open as archive".
 * - anything else: not handled, the list opens the file as usual.
 */
object ApkBundleOpener {
    /**
     * @param openNormally what the list would do with the file otherwise (e.g. browse the archive)
     * @return true if the file is handled here
     */
    fun open(fragment: Fragment, file: FileItem, openNormally: () -> Unit): Boolean {
        if (file.attributes.isDirectory) {
            return false
        }
        val name = file.path.fileName?.toString() ?: return false
        when {
            ApkBundles.isBundleName(name) -> {
                ask(fragment, file, name, null)
                return true
            }
            ApkBundles.isZipName(name) -> {
                fragment.viewLifecycleOwner.lifecycleScope.launch {
                    val isApps = withContext(Dispatchers.IO) {
                        try {
                            ApkBundles.zipStartsWithApk(file.path)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            e.printStackTrace()
                            false
                        }
                    }
                    if (!fragment.isAdded) {
                        return@launch
                    }
                    if (isApps) ask(fragment, file, name, openNormally) else openNormally()
                }
                return true
            }
            else -> return false
        }
    }

    private fun ask(fragment: Fragment, file: FileItem, name: String, openNormally: (() -> Unit)?) {
        val context = fragment.requireContext()
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.nc_install_bundle_title)
            .setMessage(context.getString(R.string.nc_install_bundle_message_format, name))
            .setPositiveButton(R.string.nc_install_bundle_install) { _, _ ->
                FileJobService.start(InstallApkBundleJob(file.path), context)
            }
            .apply {
                if (openNormally != null) {
                    setNeutralButton(R.string.nc_install_bundle_open_archive) { _, _ -> openNormally() }
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
            .also { me.zhanghai.android.files.nc.tv.TvUi.focusMainButton(it) }
    }
}
