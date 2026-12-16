/*
 * nc fork: install apps split into several APK files (.apks, .xapk, .apkm, or a .zip of APKs).
 * Kept in its own package so that upstream merges do not touch it.
 */

package me.zhanghai.android.files.nc.install

import android.os.Build
import java8.nio.file.Path
import me.zhanghai.android.files.provider.common.newInputStream
import java.io.IOException
import java.util.Locale
import java.util.zip.ZipInputStream

/** What an APK bundle is, and which of its entries are installed on this device. */
object ApkBundles {
    /** Extensions that are always APK bundles (SAI / APKPure / APKMirror formats). */
    private val BUNDLE_EXTENSIONS = setOf("apks", "xapk", "apkm")

    private val ABI_NAMES = setOf(
        "armeabi", "armeabi_v7a", "arm64_v8a", "x86", "x86_64", "mips", "mips64", "riscv64"
    )

    /** `split_config.arm64_v8a.apk`, `config.armeabi_v7a.apk`… the part after "config.". */
    private val CONFIG_SPLIT = Regex("""(?:^|[/._])config\.([A-Za-z0-9_]+)\.apk$""")

    private fun extensionOf(name: String): String =
        name.substringAfterLast('.', "").lowercase(Locale.ROOT)

    fun isBundleName(name: String): Boolean = extensionOf(name) in BUNDLE_EXTENSIONS

    fun isZipName(name: String): Boolean = extensionOf(name) == "zip"

    /**
     * A .zip whose first entry is an APK is probably an app exported by this fork (or by SAI). Only
     * the first local header is read, so this is cheap even over SMB. The user still chooses
     * between "install" and "open as archive", so a wrong guess does no harm.
     */
    @Throws(IOException::class)
    fun zipStartsWithApk(path: Path): Boolean =
        ZipInputStream(path.newInputStream().buffered()).use { zip ->
            val first = zip.nextEntry ?: return false
            !first.isDirectory && first.name.lowercase(Locale.ROOT).endsWith(".apk")
        }

    /**
     * Whether an entry of the bundle is installed: every APK, except native-code splits for a
     * processor this device does not have (a bundle exported on an arm64 phone also holds
     * `split_config.arm64_v8a.apk`, which a 32-bit TV box would refuse).
     */
    fun shouldInstall(entryName: String): Boolean {
        val name = entryName.substringAfterLast('/')
        if (!name.lowercase(Locale.ROOT).endsWith(".apk")) {
            return false
        }
        val config = CONFIG_SPLIT.find(name)?.groupValues?.get(1)?.lowercase(Locale.ROOT)
            ?: return true
        if (config !in ABI_NAMES) {
            // language and screen-density splits: extra ones are harmless
            return true
        }
        val supported = Build.SUPPORTED_ABIS.map { it.replace('-', '_').lowercase(Locale.ROOT) }
        return config in supported
    }

    /** OBB game data inside an .xapk; it is not copied (Android/obb is not writable for apps). */
    fun isObb(entryName: String): Boolean =
        entryName.lowercase(Locale.ROOT).endsWith(".obb")
}
