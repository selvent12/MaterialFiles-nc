/*
 * nc fork: install apps split into several APK files (.apks, .xapk, .apkm, or a .zip of APKs).
 * Kept in its own package so that upstream merges do not touch it.
 */

package me.zhanghai.android.files.nc.install

import android.os.Build
import java8.nio.file.Path
import me.zhanghai.android.files.provider.common.newInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.zip.ZipInputStream

/** What an APK bundle is, and which of its entries are installed on this device. */
object ApkBundles {
    /** Extensions that are always APK bundles (SAI / APKPure / APKMirror formats). */
    private val BUNDLE_EXTENSIONS = setOf("apks", "xapk", "apkm")

    /** Canonical ABI names (using '_' as separator), ordered longest-first for suffix matching. */
    private val ABI_NAMES_BY_LENGTH = listOf(
        "armeabi_v7a", "arm64_v8a", "armeabi", "riscv64", "x86_64", "mips64", "mips", "x86"
    )

    private val ABI_NAMES = ABI_NAMES_BY_LENGTH.toSet()

    /** `split_config.arm64_v8a.apk`, `config.armeabi-v7a.apk`… the part after "config.". */
    private val CONFIG_SPLIT = Regex("""(?:^|[._-])config\.([a-z0-9_-]+)\.apk$""")

    /** Result of a lightweight first pass over a bundle's entry names. */
    class BundlePlan(
        val hasSplits: Boolean,
        val selectedAbi: String?
    )

    private fun extensionOf(name: String): String =
        name.substringAfterLast('.', "").lowercase(Locale.ROOT)

    private fun normalizeEntryName(entryName: String): String =
        entryName.replace('\\', '/').lowercase(Locale.ROOT)

    private fun isSplitsEntry(normalized: String): Boolean =
        normalized.endsWith(".apk") &&
            (normalized.startsWith("splits/") || normalized.contains("/splits/"))

    private fun isStandalonesEntry(normalized: String): Boolean =
        normalized.startsWith("standalones/") || normalized.contains("/standalones/")

    fun isBundleName(name: String): Boolean = extensionOf(name) in BUNDLE_EXTENSIONS

    fun isZipName(name: String): Boolean = extensionOf(name) == "zip"

    internal fun openZipInputStream(input: InputStream): ZipInputStream =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            ZipInputStream(input, StandardCharsets.ISO_8859_1)
        } else {
            ZipInputStream(input)
        }

    /**
     * A .zip whose first entry is an APK is probably an app exported by this fork (or by SAI). Only
     * the first local header is read, so this is cheap even over SMB. The user still chooses
     * between "install" and "open as archive", so a wrong guess does no harm.
     */
    @Throws(IOException::class)
    fun zipStartsWithApk(path: Path): Boolean =
        openZipInputStream(path.newInputStream().buffered()).use { zip ->
            val first = zip.nextEntry ?: return false
            !first.isDirectory && normalizeEntryName(first.name).endsWith(".apk")
        }

    /**
     * Extracts the canonical ABI name (with `_`, e.g. `arm64_v8a`) if [normalized] is an ABI split,
     * supporting both `config.<abi>.apk` (with `_` or `-`) and bundletool `<module>-<abi>.apk`.
     */
    internal fun extractAbi(normalized: String): String? {
        val fileName = normalized.substringAfterLast('/')
        if (!fileName.endsWith(".apk")) {
            return null
        }
        val config = CONFIG_SPLIT.find(fileName)?.groupValues?.get(1)?.replace('-', '_')
        if (config != null) {
            return config.takeIf { it in ABI_NAMES }
        }
        val stem = fileName.removeSuffix(".apk")
        for (abi in ABI_NAMES_BY_LENGTH) {
            val hyphenAbi = abi.replace('_', '-')
            if ((stem.length > abi.length + 1 && stem.endsWith("-$abi")) ||
                (hyphenAbi != abi && stem.length > hyphenAbi.length + 1 &&
                    stem.endsWith("-$hyphenAbi"))) {
                return abi
            }
        }
        return null
    }

    /**
     * Builds a [BundlePlan] from all non-directory entry names in a bundle: detects whether
     * `splits/` entries are present (so `standalones/` are ignored) and chooses the single
     * highest-priority ABI from [Build.SUPPORTED_ABIS] that appears in the bundle's ABI splits.
     */
    fun buildPlan(entryNames: Collection<String>): BundlePlan {
        val normalizedNames = entryNames.map { normalizeEntryName(it) }
        val hasSplits = normalizedNames.any { isSplitsEntry(it) }
        val presentAbis = HashSet<String>()
        for (normalized in normalizedNames) {
            if (!normalized.endsWith(".apk")) {
                continue
            }
            if (hasSplits && isStandalonesEntry(normalized)) {
                continue
            }
            extractAbi(normalized)?.let { presentAbis.add(it) }
        }
        val supportedAbis = Build.SUPPORTED_ABIS.map { it.replace('-', '_').lowercase(Locale.ROOT) }
        val selectedAbi = supportedAbis.firstOrNull { it in presentAbis }
        return BundlePlan(hasSplits, selectedAbi)
    }

    /**
     * Whether an entry of the bundle is installed according to [plan]: every non-ABI APK (excluding
     * `standalones/` when `splits/` exists) plus ABI splits matching the single chosen ABI.
     */
    fun shouldInstall(entryName: String, plan: BundlePlan): Boolean {
        val normalized = normalizeEntryName(entryName)
        if (!normalized.endsWith(".apk")) {
            return false
        }
        if (plan.hasSplits && isStandalonesEntry(normalized)) {
            return false
        }
        val abi = extractAbi(normalized) ?: return true
        return abi == plan.selectedAbi
    }

    /**
     * Whether an entry of the bundle is installed when no [BundlePlan] was pre-scanned.
     */
    fun shouldInstall(entryName: String): Boolean {
        val normalized = normalizeEntryName(entryName)
        if (!normalized.endsWith(".apk")) {
            return false
        }
        val abi = extractAbi(normalized) ?: return true
        val supported = Build.SUPPORTED_ABIS.map { it.replace('-', '_').lowercase(Locale.ROOT) }
        return abi in supported
    }

    /** OBB game data inside an .xapk; it is not copied (Android/obb is not writable for apps). */
    fun isObb(entryName: String): Boolean =
        normalizeEntryName(entryName).endsWith(".obb")
}
