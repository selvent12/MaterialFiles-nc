/*
 * nc fork: GitHub Downloads. SPDX-License-Identifier: GPL-3.0-or-later
 *
 * Ported from Obtainium (https://github.com/ImranR98/Obtainium), Copyright Imran R. and
 * contributors, GPL-3.0. See docs/obtainium-sync/SYNC_PLAYBOOK.md.
 */

package me.zhanghai.android.files.nc.githubsync.engine

import java.util.regex.PatternSyntaxException

object AssetFilter {
    @Throws(GitHubException.InvalidRegex::class)
    fun compile(pattern: String?): Regex? {
        if (pattern.isNullOrEmpty()) return null
        return try {
            Regex(pattern)
        } catch (_: PatternSyntaxException) {
            throw GitHubException.InvalidRegex(pattern)
        }
    }

    /** Upstream Obtainium parity: utils/string_utils.dart -> passesRegExFilter(). */
    fun passesRegExFilter(regex: Regex?, value: String, invert: Boolean): Boolean =
        regex == null || regex.containsMatchIn(value) != invert

    /** Upstream Obtainium parity: services/apk_filter_service.dart -> filterApks(). */
    fun filterAssets(
        assets: List<GitHubAsset>,
        regex: Regex?,
        invert: Boolean
    ): List<GitHubAsset> = assets.filter { passesRegExFilter(regex, it.name, invert) }

    /** Chooses what to download among the assets that passed the filter. */
    fun selectAssets(
        assets: List<GitHubAsset>,
        options: GitHubSourceOptions,
        deviceAbis: List<String>
    ): List<GitHubAsset> {
        val apks = assets.filter { it.name.endsWith(".apk", true) }
        val filterByAbi = options.filterApkByDeviceAbi && apks.size > 1
        val apksForDevice = if (filterByAbi) filterApksByArch(apks, deviceAbis) else apks
        return when {
            options.downloadAllMatchingAssets ->
                assets.filter { it !in apks || it in apksForDevice }
            // The match for the ABI comes last, after universal APKs.
            apksForDevice.size < apks.size -> listOf(apksForDevice.last())
            filterByAbi && assets.first() in apks ->
                listOf(apks.firstOrNull { isUniversal(it.name) } ?: apks.first())
            else -> assets.take(1)
        }
    }

    private val ABI_NAME_ALIASES = mapOf(
        "arm64-v8a" to listOf("aarch64", "arm64"),
        "armeabi-v7a" to listOf("armv7", "armeabi"),
        "x86_64" to listOf("x64")
    )

    private val KNOWN_ABIS = listOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86")

    private fun matchesAbi(name: String, abi: String): Boolean =
        (listOf(abi) + ABI_NAME_ALIASES[abi].orEmpty()).any { name.contains(it, true) }

    private fun isUniversal(name: String): Boolean =
        name.contains("universal", true) && KNOWN_ABIS.none { matchesAbi(name, it) }

    /** Upstream Obtainium parity: services/apk_filter_service.dart -> filterApksByArch(). */
    private fun filterApksByArch(
        apks: List<GitHubAsset>,
        abis: List<String>
    ): List<GitHubAsset> {
        for (abi in abis) {
            val matches = apks.filter { matchesAbi(it.name, abi) }
            if (matches.isNotEmpty() && matches.size < apks.size) {
                return apks.filter { isUniversal(it.name) && it !in matches } + matches
            }
        }
        return apks
    }
}
