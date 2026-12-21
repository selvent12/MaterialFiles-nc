/*
 * nc fork: GitHub Downloads. SPDX-License-Identifier: GPL-3.0-or-later
 *
 * Ported from Obtainium (https://github.com/ImranR98/Obtainium), Copyright Imran R. and
 * contributors, GPL-3.0. See docs/obtainium-sync/SYNC_PLAYBOOK.md.
 */

package me.zhanghai.android.files.nc.githubsync.engine

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException

/** Asks GitHub for the releases of a repository and chooses one. */
class GitHubReleaseSource(
    private val httpClient: GitHubHttpClient,
    private val deviceAbis: List<String>,
    private val apiHost: String = GitHubUrlNormalizer.API_HOST,
    private val nowEpochSeconds: () -> Long = { System.currentTimeMillis() / 1000 }
) {
    /** The same source, which tells [listener] how to abort each of its connections. */
    fun withConnectionListener(listener: (abort: () -> Unit) -> Unit): GitHubReleaseSource =
        GitHubReleaseSource(
            object : GitHubHttpClient {
                override fun get(
                    url: String,
                    headers: Map<String, String>,
                    onConnect: (abort: () -> Unit) -> Unit
                ): GitHubHttpResponse = httpClient.get(url, headers, listener)
            }, deviceAbis, apiHost, nowEpochSeconds
        )

    /**
     * Upstream Obtainium parity: lib/app_sources/github.dart -> getLatestAPKDetails() and
     * fetchReleaseDetailsWithTagFallback().
     */
    @Throws(IOException::class)
    fun getLatestRelease(
        config: GitHubRepoConfig,
        token: String?,
        etag: String? = null
    ): ReleaseCheck =
        try {
            fetchReleaseDetails(config, token, etag, "releases")
        } catch (e: GitHubException.NoReleases) {
            if (!config.options.trackOnly) throw e
            fetchReleaseDetails(config, token, null, "tags")
        }

    /** Upstream Obtainium parity: github.dart -> _fetchReleaseDetails(). */
    private fun fetchReleaseDetails(
        config: GitHubRepoConfig,
        token: String?,
        etag: String?,
        endpoint: String
    ): ReleaseCheck {
        val options = config.options
        val apiUrl = GitHubUrlNormalizer.convertStandardUrlToApiUrl(config.url, apiHost)
        // The list alone does not tell which release is marked as latest, nor about tags.
        val canUseEtag = endpoint == "releases" && !options.verifyLatestTag && !options.trackOnly

        val latestRelease = if (options.verifyLatestTag && endpoint == "releases") {
            try {
                request("$apiUrl/releases/latest", token, config.isPrivate) { response ->
                    GitHubRelease.fromJson(parse { JSONObject(response.readText()) })
                }
            } catch (_: GitHubException.NotFound) {
                // No latest release, e.g. only prereleases. If the repository itself is not
                // accessible, the next request says so.
                null
            }
        } else {
            null
        }

        return request(
            "$apiUrl/$endpoint?per_page=100", token, config.isPrivate, etag.takeIf { canUseEtag }
        ) { response ->
            if (response.statusCode == 304) {
                return@request ReleaseCheck.NotModified(response.rateLimit)
            }
            val array = parse { JSONArray(response.readText()) }
            var releases = (0 until array.length()).mapNotNull { index ->
                array.optJSONObject(index)?.let { GitHubRelease.fromJson(it) }
            }
            if (latestRelease != null &&
                releases.none { it.tagOrName == latestRelease.tagOrName }) {
                releases = listOf(latestRelease) + releases
            }
            releases = ReleaseSorter.sort(
                releases, options.sortMethodChoice, options.useLatestAssetDateAsReleaseDate,
                latestRelease
            )
            val candidate = selectTargetRelease(config, releases)
                ?: throw GitHubException.NoReleases()
            ReleaseCheck.Found(
                candidate, response.header("ETag").takeIf { canUseEtag }, response.rateLimit
            )
        }
    }

    /** Upstream Obtainium parity: github.dart -> _selectGitHubTargetRelease(). */
    private fun selectTargetRelease(
        config: GitHubRepoConfig,
        releases: List<GitHubRelease>
    ): ReleaseCandidate? {
        val options = config.options
        val titleRegex = AssetFilter.compile(options.filterReleaseTitlesByRegEx)
        val notesRegex = AssetFilter.compile(options.filterReleaseNotesByRegEx)
        val assetRegex = AssetFilter.compile(options.assetFilterRegEx)
        var releaseSkipped = 0
        for ((index, release) in releases.withIndex()) {
            if (!options.fallbackToOlderReleases && index > releaseSkipped) break
            if ((release.isPrerelease && !options.includePrereleases) ||
                (release.isDraft && !options.includeDrafts)) {
                ++releaseSkipped
                continue
            }
            val title = release.name?.trim()?.takeIf { it.isNotEmpty() } ?: release.tagOrName
            if (!AssetFilter.passesRegExFilter(
                    titleRegex, title, options.invertReleaseTitlesFilter
                )) continue
            if (!AssetFilter.passesRegExFilter(
                    notesRegex, release.body.orEmpty().trim(), options.invertReleaseNotesFilter
                )) continue
            val version = release.tagOrName
            if (version.isEmpty()) continue
            val assets = AssetFilter.filterAssets(
                release.assets + sourceArchives(config, release), assetRegex,
                options.invertAssetFilter
            )
            if (assets.isEmpty() && !options.trackOnly) continue
            val selectedAssets = AssetFilter.selectAssets(assets, options, deviceAbis)
            return ReleaseCandidate(
                release.id, version, selectedAssets,
                release.assets.filter { AssetFilter.isApk(it) && it !in selectedAssets }
            )
        }
        return null
    }

    private fun sourceArchives(
        config: GitHubRepoConfig,
        release: GitHubRelease
    ): List<GitHubAsset> {
        val baseName = SafeFileNames.fromTag(config.fullName.substringAfter('/')) + "-" +
            SafeFileNames.fromTag(release.tagOrName)
        fun archive(url: String?, extension: String) = url?.let {
            GitHubAsset(0, baseName + extension, it, null, null, null, null, true)
        }
        return listOfNotNull(
            archive(release.zipballUrl.takeIf { config.options.includeZips }, ".zip"),
            archive(release.tarballUrl.takeIf { config.options.includeTarballs }, ".tar.gz")
        )
    }

    @Throws(IOException::class)
    fun isRepositoryPrivate(config: GitHubRepoConfig, token: String?): Boolean =
        request(
            GitHubUrlNormalizer.convertStandardUrlToApiUrl(config.url, apiHost), token,
            config.isPrivate
        ) { response -> parse { JSONObject(response.readText()) }.optBoolean("private") }

    /** @return the login of the token's owner, and the quota left */
    @Throws(IOException::class)
    fun testToken(token: String): Pair<String, RateLimitInfo?> =
        request("$apiHost/user", token, true) { response ->
            parse { JSONObject(response.readText()) }.optString("login") to response.rateLimit
        }

    /**
     * Opens an asset. With a token, or for a private repository, only the API URL works;
     * `browser_download_url` answers 404 there. The caller closes the response, whose status is
     * 200, 206 or 416.
     */
    @Throws(IOException::class)
    fun openAsset(
        config: GitHubRepoConfig,
        asset: GitHubAsset,
        token: String?,
        rangeStart: Long = 0
    ): GitHubHttpResponse {
        val range = if (rangeStart > 0) mapOf("Range" to "bytes=$rangeStart-") else emptyMap()
        val browserUrl = asset.browserDownloadUrl
        if (token != null || config.isPrivate || browserUrl == null) {
            val url = asset.apiUrl ?: throw GitHubException.NotFound()
            // Source archives answer 415 to application/octet-stream.
            val forDownload = !asset.isSourceArchive
            try {
                return open(url, GitHubAuthHeaders.getRequestHeaders(token, forDownload) + range)
            } catch (e: GitHubException) {
                if (token == null || config.isPrivate || !isAuthRejection(e)) throw e
            }
            if (browserUrl == null) {
                return open(url, GitHubAuthHeaders.getRequestHeaders(null, forDownload) + range)
            }
        }
        return open(browserUrl, mapOf(GitHubAuthHeaders.ACCEPT to "*/*") + range)
    }

    /**
     * Upstream Obtainium parity: github.dart -> _sourceRequestWithAuthFallback() (#3211): a token
     * that is rejected must not block a public repository. Never done for a private one, where it
     * would hide the reason.
     */
    private fun <T> request(
        url: String,
        token: String?,
        isPrivate: Boolean,
        etag: String? = null,
        block: (GitHubHttpResponse) -> T
    ): T {
        fun headers(token: String?) = GitHubAuthHeaders.getRequestHeaders(token) +
            (etag?.let { mapOf("If-None-Match" to it) } ?: emptyMap())
        val response = try {
            open(url, headers(token))
        } catch (e: GitHubException) {
            if (token == null || isPrivate || !isAuthRejection(e)) throw e
            open(url, headers(null))
        }
        return response.use(block)
    }

    private fun isAuthRejection(e: GitHubException): Boolean =
        e is GitHubException.BadCredentials || e is GitHubException.Forbidden

    private fun open(url: String, headers: Map<String, String>): GitHubHttpResponse {
        val response = httpClient.get(url, headers)
        if (response.statusCode in OK_STATUS_CODES) {
            return response
        }
        throw response.use { createError(it) }
    }

    /** Upstream Obtainium parity: github.dart -> rateLimitErrorCheck(), githubErrorCheck(). */
    private fun createError(response: GitHubHttpResponse): GitHubException {
        val statusCode = response.statusCode
        if (statusCode == 403 || statusCode == 429) {
            val retryAfter = response.header("Retry-After")?.toLongOrNull()
            if (retryAfter != null) {
                return GitHubException.RateLimited(nowEpochSeconds() + retryAfter)
            }
            if (statusCode == 429 || response.rateLimit?.remaining == 0) {
                return GitHubException.RateLimited(
                    response.rateLimit?.resetAtEpochSeconds
                        ?: (nowEpochSeconds() + FALLBACK_RATE_LIMIT_SECONDS)
                )
            }
        }
        return when (statusCode) {
            401 -> GitHubException.BadCredentials()
            403 -> {
                val message = try {
                    JSONObject(response.readText()).stringOrNull("message")?.take(300)
                } catch (_: Exception) {
                    null
                }
                GitHubException.Forbidden(message, response.header("X-GitHub-SSO") != null)
            }
            404 -> GitHubException.NotFound()
            else -> GitHubException.Http(statusCode)
        }
    }

    private inline fun <T> parse(block: () -> T): T =
        try {
            block()
        } catch (e: JSONException) {
            throw IOException("Unexpected answer from GitHub", e)
        }

    companion object {
        private const val FALLBACK_RATE_LIMIT_SECONDS = 3600L
        private val OK_STATUS_CODES = setOf(200, 206, 304, 416)
    }
}
