/*
 * nc fork: GitHub Downloads. SPDX-License-Identifier: GPL-3.0-or-later
 *
 * Ported from Obtainium (https://github.com/ImranR98/Obtainium), Copyright Imran R. and
 * contributors, GPL-3.0. See docs/obtainium-sync/SYNC_PLAYBOOK.md.
 */

package me.zhanghai.android.files.nc.githubsync.engine

import java.time.Instant
import java.time.format.DateTimeParseException

object ReleaseSorter {
    /**
     * Upstream Obtainium parity: github.dart -> _sortGitHubReleases(), _positionLatestRelease()
     * and the reversals around them in _fetchReleaseDetails().
     *
     * @return the releases, best first
     */
    fun sort(
        releases: List<GitHubRelease>,
        sortMethod: String,
        useLatestAssetDateAsReleaseDate: Boolean,
        latestRelease: GitHubRelease? = null
    ): List<GitHubRelease> {
        val sorted = if (sortMethod == GitHubSourceOptions.SORT_NONE) {
            releases.reversed().toMutableList()
        } else {
            sortAscending(releases, sortMethod, useLatestAssetDateAsReleaseDate)
        }
        if (latestRelease != null) {
            val index = sorted.indexOfFirst { it.tagOrName == latestRelease.tagOrName }
            if (index >= 0) {
                sorted.add(sorted.removeAt(index))
            }
        }
        return sorted.reversed()
    }

    private fun sortAscending(
        releases: List<GitHubRelease>,
        sortMethod: String,
        useAssetDate: Boolean
    ): MutableList<GitHubRelease> {
        val items = releases.mapIndexed { index, it ->
            Item(
                it, index, getReleaseDate(it, useAssetDate),
                VersionComparator.findStandardFormatsForVersion(it.tagOrName)
            )
        }
        // The smart comparison is not transitive for mixed tag styles, for which the platform's
        // sort may throw; an insertion sort always ends, and there are at most 101 releases.
        val sorted = ArrayList<Item>(items.size)
        for (item in items) {
            var index = sorted.size
            while (index > 0 && compare(sorted[index - 1], item, sortMethod) > 0) {
                --index
            }
            sorted.add(index, item)
        }
        return sorted.mapTo(mutableListOf()) { it.release }
    }

    private class Item(
        val release: GitHubRelease,
        val index: Int,
        val date: Long,
        val formats: Set<String>
    )

    /**
     * Not in Obtainium: tags such as `v0.7.5` and `v0.7.5.v7` have the same standard version, and
     * the oldest of them would win. The newest is the last published, else the first that GitHub
     * lists.
     */
    private fun compare(a: Item, b: Item, sortMethod: String): Int {
        val result = compareByMethod(a, b, sortMethod)
        if (result != 0) return result
        val dateResult = a.date.compareTo(b.date)
        return if (dateResult != 0) dateResult else b.index.compareTo(a.index)
    }

    private fun compareByMethod(a: Item, b: Item, sortMethod: String): Int {
        if (sortMethod == GitHubSourceOptions.SORT_DATE) {
            return a.date.compareTo(b.date)
        }
        val nameA = a.release.tagOrName
        val nameB = b.release.tagOrName
        if (sortMethod != GitHubSourceOptions.SORT_NAME) {
            val format = a.formats.intersect(b.formats).maxByOrNull { it.length }
            if (format != null) {
                val regex = VersionComparator.patternRegex(format)
                val matchA = regex.find(nameA)
                val matchB = regex.find(nameB)
                if (matchA != null && matchB != null) {
                    return VersionComparator.compareAlphaNumeric(matchA.value, matchB.value)
                }
            } else if (sortMethod == GitHubSourceOptions.SORT_SMARTNAME_DATE_FALLBACK) {
                return a.date.compareTo(b.date)
            }
        }
        return VersionComparator.compareAlphaNumeric(nameA, nameB)
    }

    /** Upstream Obtainium parity: github.dart -> _getReleaseDateFromRelease(). */
    private fun getReleaseDate(release: GitHubRelease, useAssetDate: Boolean): Long =
        if (useAssetDate) {
            release.assets.maxOfOrNull { parseDate(it.updatedAt) } ?: Long.MIN_VALUE
        } else {
            parseDate(release.publishedAt)
        }

    private fun parseDate(date: String?): Long =
        try {
            date?.let { Instant.parse(it).toEpochMilli() } ?: Long.MIN_VALUE
        } catch (_: DateTimeParseException) {
            Long.MIN_VALUE
        }
}
