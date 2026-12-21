/*
 * nc fork: GitHub Downloads. SPDX-License-Identifier: GPL-3.0-or-later
 *
 * Ported from Obtainium (https://github.com/ImranR98/Obtainium), Copyright Imran R. and
 * contributors, GPL-3.0. See docs/obtainium-sync/SYNC_PLAYBOOK.md.
 */

package me.zhanghai.android.files.nc.githubsync.engine

object VersionComparator {
    /**
     * Upstream Obtainium parity: services/version_service.dart ->
     * _generateStandardVersionPatterns().
     */
    private val standardVersionPatterns: Map<String, Regex> by lazy {
        val basics = listOf(
            "[0-9]+",
            "[0-9]+\\.[0-9]+",
            "[0-9]+\\.[0-9]+\\.[0-9]+",
            "[0-9]+\\.[0-9]+\\.[0-9]+\\.[0-9]+"
        )
        val preSuffixes = listOf("-", "\\+")
        val suffixes = listOf(
            "alpha", "beta", "rc", "pre", "dev", "snapshot", "nightly", "ose", "[0-9]+"
        )
        val finals = listOf("\\+[0-9]+", "[0-9]+")
        val results = LinkedHashSet<String>()
        for (basic in basics) {
            results += basic
            for (preSuffix in preSuffixes) {
                for (suffix in suffixes) {
                    results += "$basic$suffix"
                    results += "$basic$preSuffix$suffix"
                    for (final in finals) {
                        results += "$basic$suffix$final"
                        results += "$basic$preSuffix$suffix$final"
                    }
                }
            }
        }
        results.associateWith { Regex(it) }
    }

    fun patternRegex(pattern: String): Regex = standardVersionPatterns.getValue(pattern)

    /**
     * Upstream Obtainium parity: services/version_service.dart ->
     * findStandardFormatsForVersion() with `strict: false`.
     */
    fun findStandardFormatsForVersion(version: String): Set<String> =
        standardVersionPatterns.filterValues { it.containsMatchIn(version) }.keys

    /** Upstream Obtainium parity: utils/string_compare.dart -> compareAlphaNumeric(). */
    fun compareAlphaNumeric(a: String, b: String): Int {
        val aParts = splitAlphaNumeric(a)
        val bParts = splitAlphaNumeric(b)
        for (index in 0 until minOf(aParts.size, bParts.size)) {
            val aPart = aParts[index]
            val bPart = bParts[index]
            val aIsNumber = isDigit(aPart[0])
            val bIsNumber = isDigit(bPart[0])
            if (aIsNumber != bIsNumber) {
                return if (aIsNumber) 1 else -1
            }
            val aNumber = if (aIsNumber) aPart.toLongOrNull() else null
            val bNumber = if (bIsNumber) bPart.toLongOrNull() else null
            val result = if (aNumber != null && bNumber != null) {
                aNumber.compareTo(bNumber)
            } else {
                aPart.compareTo(bPart)
            }
            if (result != 0) return result
        }
        return aParts.size.compareTo(bParts.size)
    }

    private fun splitAlphaNumeric(string: String): List<String> {
        if (string.isEmpty()) return emptyList()
        val parts = mutableListOf<String>()
        var start = 0
        for (index in 1 until string.length) {
            if (isDigit(string[index]) != isDigit(string[index - 1])) {
                parts += string.substring(start, index)
                start = index
            }
        }
        parts += string.substring(start)
        return parts
    }

    private fun isDigit(char: Char): Boolean = char in '0'..'9'
}
