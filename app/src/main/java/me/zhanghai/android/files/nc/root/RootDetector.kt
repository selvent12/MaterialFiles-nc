/*
 * nc fork: hide "Root" in the drawer when the device has no root.
 */

package me.zhanghai.android.files.nc.root

import me.zhanghai.android.files.storage.FileSystemRoot
import me.zhanghai.android.files.storage.Storage
import java.io.File

object RootDetector {
    // Where su is found on rooted devices (Magisk, KernelSU, SuperSU, LineageOS su add-on).
    // Only checked for existence: su is never run, so no root prompt appears.
    private val SU_PATHS = listOf(
        "/system/bin/su", "/system/xbin/su", "/sbin/su", "/su/bin/su", "/system/su",
        "/system/sbin/su", "/vendor/bin/su", "/debug_ramdisk/su", "/data/local/xbin/su",
        "/data/local/bin/su"
    )

    /** Computed once per process: root does not appear or go away while the app runs. */
    val isRooted: Boolean by lazy {
        val pathDirectories = System.getenv("PATH")?.split(':').orEmpty()
        (SU_PATHS + pathDirectories.map { "$it/su" }).distinct().any {
            try {
                File(it).exists()
            } catch (e: SecurityException) {
                false
            }
        }
    }

    /** Whether [storage] is shown in the drawer: the "Root" entry only on a rooted device. */
    fun showsStorage(storage: Storage): Boolean = storage !is FileSystemRoot || isRooted
}
