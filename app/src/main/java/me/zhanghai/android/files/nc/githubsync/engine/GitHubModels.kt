/*
 * nc fork: GitHub Downloads. SPDX-License-Identifier: GPL-3.0-or-later
 *
 * Ported from Obtainium (https://github.com/ImranR98/Obtainium), Copyright Imran R. and
 * contributors, GPL-3.0. See docs/obtainium-sync/SYNC_PLAYBOOK.md.
 */

package me.zhanghai.android.files.nc.githubsync.engine

import org.json.JSONObject

/** How requests for a repository are authenticated. */
enum class GitHubAuthMode { GLOBAL, CUSTOM, NONE }

enum class GitHubSyncMode { AUTO_DOWNLOAD, NOTIFY_ONLY, DISABLED }

enum class FileConflictPolicy { OVERWRITE, KEEP_BOTH, SUBFOLDER_BY_TAG, SKIP_IF_EXISTS }

/** A followed repository. Never holds a token, only which token to use. */
data class GitHubRepoConfig(
    val id: String,
    /** Always `https://github.com/owner/repo`, see [GitHubUrlNormalizer]. */
    val url: String,
    val isPrivate: Boolean = false,
    val authMode: GitHubAuthMode = GitHubAuthMode.GLOBAL,
    /** URI of the destination directory (`java8.nio.file.Path.toUri()`). */
    val destinationUri: String,
    val syncMode: GitHubSyncMode = GitHubSyncMode.AUTO_DOWNLOAD,
    val conflictPolicy: FileConflictPolicy = FileConflictPolicy.OVERWRITE,
    val options: GitHubSourceOptions = GitHubSourceOptions()
) {
    val fullName: String
        get() = GitHubUrlNormalizer.fullName(url)
}

data class GitHubAsset(
    /** 0 for source archives, which are not assets. */
    val id: Long,
    val name: String,
    /** API URL; the only one that works for private repositories. */
    val apiUrl: String?,
    val browserDownloadUrl: String?,
    val size: Long?,
    val updatedAt: String?,
    /** `sha256:<hex>`, if GitHub provides it. */
    val digest: String?,
    val isSourceArchive: Boolean = false
) {
    val sha256: String?
        get() = digest?.takeIf { it.startsWith(SHA256_PREFIX, true) }
            ?.substring(SHA256_PREFIX.length)?.lowercase()?.takeIf { SHA256_REGEX.matches(it) }

    companion object {
        private const val SHA256_PREFIX = "sha256:"
        private val SHA256_REGEX = Regex("[0-9a-f]{64}")
    }
}

/** A release, or a tag when there are no releases and `trackOnly` is set. */
data class GitHubRelease(
    val id: Long,
    val tagName: String?,
    val name: String?,
    val body: String?,
    val isPrerelease: Boolean,
    val isDraft: Boolean,
    val publishedAt: String?,
    val assets: List<GitHubAsset>,
    val zipballUrl: String?,
    val tarballUrl: String?
) {
    /** `tag_name ?? name`, as everywhere in Obtainium's github.dart. */
    val tagOrName: String
        get() = tagName ?: name ?: ""

    companion object {
        fun fromJson(json: JSONObject): GitHubRelease {
            val assetsJson = json.optJSONArray("assets")
            val assets = (0 until (assetsJson?.length() ?: 0)).mapNotNull { index ->
                val asset = assetsJson!!.optJSONObject(index) ?: return@mapNotNull null
                // Assets still being uploaded cannot be downloaded.
                if (asset.optString("state", "uploaded") != "uploaded") return@mapNotNull null
                GitHubAsset(
                    id = asset.optLong("id"),
                    name = asset.stringOrNull("name") ?: return@mapNotNull null,
                    apiUrl = asset.stringOrNull("url"),
                    browserDownloadUrl = asset.stringOrNull("browser_download_url"),
                    size = if (asset.isNull("size")) null else asset.optLong("size"),
                    updatedAt = asset.stringOrNull("updated_at")
                        ?: asset.stringOrNull("created_at"),
                    digest = asset.stringOrNull("digest")
                )
            }
            return GitHubRelease(
                id = json.optLong("id"),
                tagName = json.stringOrNull("tag_name"),
                name = json.stringOrNull("name"),
                body = json.stringOrNull("body"),
                isPrerelease = json.optBoolean("prerelease"),
                isDraft = json.optBoolean("draft"),
                publishedAt = json.stringOrNull("published_at"),
                assets = assets,
                zipballUrl = json.stringOrNull("zipball_url"),
                tarballUrl = json.stringOrNull("tarball_url")
            )
        }
    }
}

/** org.json turns a JSON null into the string "null" in optString(). */
internal fun JSONObject.stringOrNull(key: String): String? =
    if (isNull(key)) null else optString(key)

/** The release chosen by the options, with the assets to download (empty for a bare tag). */
data class ReleaseCandidate(
    val releaseId: Long,
    val version: String,
    val assets: List<GitHubAsset>,
    /** The other APKs of the release, whatever the filters: for devices with another ABI. */
    val otherApks: List<GitHubAsset> = emptyList()
) {
    /** Changes whenever there is something new to download. */
    val identity: String
        get() = "$releaseId|$version|" + assets.sortedBy { it.name }.joinToString("|") {
            "${it.id},${it.name},${it.updatedAt.orEmpty()},${it.digest.orEmpty()}"
        }
}

data class RateLimitInfo(val limit: Int?, val remaining: Int?, val resetAtEpochSeconds: Long?)

/** Result of asking GitHub for the current release. */
sealed class ReleaseCheck {
    abstract val rateLimit: RateLimitInfo?

    /** 304: the same answer as last time. */
    data class NotModified(override val rateLimit: RateLimitInfo?) : ReleaseCheck()

    data class Found(
        val candidate: ReleaseCandidate,
        /** Only set when a later 304 for it would be conclusive. */
        val etag: String?,
        override val rateLimit: RateLimitInfo?
    ) : ReleaseCheck()
}

/** What happened to one repository in a sync. */
sealed class SyncResult {
    data class UpToDate(val version: String?) : SyncResult()
    data class UpdateAvailable(
        val candidate: ReleaseCandidate,
        /** Not seen by an earlier check. */
        val isNew: Boolean
    ) : SyncResult()
    data class Downloaded(
        val version: String,
        val fileUris: List<String>,
        val isForThisDevice: Boolean = true
    ) : SyncResult()
    data class RateLimited(val resetAtEpochSeconds: Long) : SyncResult()
    data class Failed(val error: Exception) : SyncResult()
    object Cancelled : SyncResult()
}
