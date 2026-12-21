/*
 * nc fork: GitHub Downloads. SPDX-License-Identifier: GPL-3.0-or-later
 *
 * Ported from Obtainium (https://github.com/ImranR98/Obtainium), Copyright Imran R. and
 * contributors, GPL-3.0. See docs/obtainium-sync/SYNC_PLAYBOOK.md.
 */

package me.zhanghai.android.files.nc.githubsync.engine

import org.json.JSONObject

/**
 * Upstream Obtainium parity: lib/app_sources/github.dart ->
 * additionalSourceAppSpecificSettingFormItems. The JSON keys are Obtainium's own, except where
 * noted.
 */
data class GitHubSourceOptions(
    val includePrereleases: Boolean = false,
    val includeDrafts: Boolean = false,
    val fallbackToOlderReleases: Boolean = true,
    val verifyLatestTag: Boolean = false,
    val trackOnly: Boolean = false,
    val filterReleaseTitlesByRegEx: String? = null,
    val invertReleaseTitlesFilter: Boolean = false,
    val filterReleaseNotesByRegEx: String? = null,
    val invertReleaseNotesFilter: Boolean = false,
    val sortMethodChoice: String = SORT_SMARTNAME_DATE_FALLBACK,
    val useLatestAssetDateAsReleaseDate: Boolean = false,
    /** Obtainium: apkFilterRegEx. Here it applies to any asset; null accepts all. */
    val assetFilterRegEx: String? = null,
    /** Obtainium: invertAPKFilter. */
    val invertAssetFilter: Boolean = false,
    val downloadAllMatchingAssets: Boolean = false,
    /** Obtainium: autoApkFilterByArch. */
    val filterApkByDeviceAbi: Boolean = true,
    val includeZips: Boolean = false,
    val includeTarballs: Boolean = false
) {
    fun toJson(): JSONObject = JSONObject()
        .put("includePrereleases", includePrereleases)
        .put("includeDrafts", includeDrafts)
        .put("fallbackToOlderReleases", fallbackToOlderReleases)
        .put("verifyLatestTag", verifyLatestTag)
        .put("trackOnly", trackOnly)
        .put("filterReleaseTitlesByRegEx", filterReleaseTitlesByRegEx ?: JSONObject.NULL)
        .put("invertReleaseTitlesFilter", invertReleaseTitlesFilter)
        .put("filterReleaseNotesByRegEx", filterReleaseNotesByRegEx ?: JSONObject.NULL)
        .put("invertReleaseNotesFilter", invertReleaseNotesFilter)
        .put("sortMethodChoice", sortMethodChoice)
        .put("useLatestAssetDateAsReleaseDate", useLatestAssetDateAsReleaseDate)
        .put("assetFilterRegEx", assetFilterRegEx ?: JSONObject.NULL)
        .put("invertAssetFilter", invertAssetFilter)
        .put("downloadAllMatchingAssets", downloadAllMatchingAssets)
        .put("filterApkByDeviceAbi", filterApkByDeviceAbi)
        .put("includeZips", includeZips)
        .put("includeTarballs", includeTarballs)

    companion object {
        const val SORT_SMARTNAME_DATE_FALLBACK = "smartname-datefallback"
        const val SORT_SMARTNAME = "smartname"
        const val SORT_DATE = "date"
        const val SORT_NAME = "name"
        const val SORT_NONE = "none"

        val SORT_METHODS = listOf(
            SORT_SMARTNAME_DATE_FALLBACK, SORT_SMARTNAME, SORT_DATE, SORT_NAME, SORT_NONE
        )

        const val APK_FILTER_PRESET = "\\.apk$"

        fun fromJson(json: JSONObject): GitHubSourceOptions {
            fun regex(key: String) = json.stringOrNull(key)?.takeIf { it.isNotEmpty() }
            return GitHubSourceOptions(
                includePrereleases = json.optBoolean("includePrereleases"),
                includeDrafts = json.optBoolean("includeDrafts"),
                fallbackToOlderReleases = json.optBoolean("fallbackToOlderReleases", true),
                verifyLatestTag = json.optBoolean("verifyLatestTag"),
                trackOnly = json.optBoolean("trackOnly"),
                filterReleaseTitlesByRegEx = regex("filterReleaseTitlesByRegEx"),
                invertReleaseTitlesFilter = json.optBoolean("invertReleaseTitlesFilter"),
                filterReleaseNotesByRegEx = regex("filterReleaseNotesByRegEx"),
                invertReleaseNotesFilter = json.optBoolean("invertReleaseNotesFilter"),
                sortMethodChoice = json.stringOrNull("sortMethodChoice")
                    ?.takeIf { it in SORT_METHODS } ?: SORT_SMARTNAME_DATE_FALLBACK,
                useLatestAssetDateAsReleaseDate =
                    json.optBoolean("useLatestAssetDateAsReleaseDate"),
                assetFilterRegEx = regex("assetFilterRegEx"),
                invertAssetFilter = json.optBoolean("invertAssetFilter"),
                downloadAllMatchingAssets = json.optBoolean("downloadAllMatchingAssets"),
                filterApkByDeviceAbi = json.optBoolean("filterApkByDeviceAbi", true),
                includeZips = json.optBoolean("includeZips"),
                includeTarballs = json.optBoolean("includeTarballs")
            )
        }
    }
}
