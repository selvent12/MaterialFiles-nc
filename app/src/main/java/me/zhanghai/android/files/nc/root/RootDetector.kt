/*
 * nc fork: hide "Root" in the drawer when the device has no root.
 */

package me.zhanghai.android.files.nc.root

import me.zhanghai.android.files.storage.FileSystemRoot
import me.zhanghai.android.files.storage.Storage
import rikka.shizuku.Shizuku
import java.io.File

object RootDetector {
    // Where su is found on rooted devices (Magisk, KernelSU, SuperSU, LineageOS su add-on).
    // Only checked for existence: su is never run, so no root prompt appears.
    private val SU_PATHS = listOf(
        "/system/bin/su", "/system/xbin/su", "/sbin/su", "/su/bin/su", "/system/su",
        "/system/sbin/su", "/vendor/bin/su", "/debug_ramdisk/su", "/data/local/xbin/su",
        "/data/local/bin/su"
    )

    private val hasSuBinary: Boolean by lazy {
        val pathDirectories = System.getenv("PATH")
            ?.split(':')
            ?.filter { it.isNotEmpty() }
            .orEmpty()
        (SU_PATHS + pathDirectories.map { "$it/su" }).distinct().any {
            try {
                File(it).isFile
            } catch (_: SecurityException) {
                false
            }
        }
    }

    /** True when su is present or Shizuku is running. */
    val isRooted: Boolean
        get() = hasSuBinary || runCatching { Shizuku.pingBinder() }.getOrDefault(false)

    /** Whether [storage] is shown in the drawer: the "Root" entry only on a rooted/Shizuku device. */
    fun showsStorage(storage: Storage): Boolean = storage !is FileSystemRoot || isRooted
}
