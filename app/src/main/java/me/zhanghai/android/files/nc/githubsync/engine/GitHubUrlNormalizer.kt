/*
 * nc fork: GitHub Downloads. SPDX-License-Identifier: GPL-3.0-or-later
 *
 * Ported from Obtainium (https://github.com/ImranR98/Obtainium), Copyright Imran R. and
 * contributors, GPL-3.0. See docs/obtainium-sync/SYNC_PLAYBOOK.md.
 */

package me.zhanghai.android.files.nc.githubsync.engine

object GitHubUrlNormalizer {
    private val SHORT_REGEX = Regex("^([^/\\s:?#]+)/([^/\\s:?#]+)$")
    private val URL_REGEX = Regex(
        "^(?:https?://)?(?:www\\.)?github\\.com/([^/\\s?#]+)/([^/\\s?#]+)(?:[/?#].*)?$",
        RegexOption.IGNORE_CASE
    )
    private val OWNER_REGEX = Regex("[A-Za-z0-9][A-Za-z0-9_-]*")
    private val REPO_REGEX = Regex("[A-Za-z0-9._-]+")

    /**
     * Upstream Obtainium parity: lib/app_sources/github.dart -> sourceSpecificStandardizeURL().
     * Also accepts `owner/repo` and a `.git` suffix.
     *
     * @return `https://github.com/owner/repo`
     */
    @Throws(GitHubException.InvalidUrl::class)
    fun standardizeUrl(input: String): String {
        val trimmed = input.trim().trimEnd('/')
        val match = URL_REGEX.matchEntire(trimmed) ?: SHORT_REGEX.matchEntire(trimmed)
            ?: throw GitHubException.InvalidUrl(input)
        val owner = match.groupValues[1]
        val repo = match.groupValues[2].removeSuffix(".git")
        if (!OWNER_REGEX.matches(owner) || !REPO_REGEX.matches(repo) || repo == "." ||
            repo == "..") {
            throw GitHubException.InvalidUrl(input)
        }
        return "https://github.com/$owner/$repo"
    }

    fun fullName(standardUrl: String): String = standardUrl.removePrefix("https://github.com/")

    /** Upstream Obtainium parity: github.dart -> convertStandardUrlToAPIUrl(). */
    fun convertStandardUrlToApiUrl(standardUrl: String, apiHost: String = API_HOST): String =
        "$apiHost/repos/${fullName(standardUrl)}"

    const val API_HOST = "https://api.github.com"
}
