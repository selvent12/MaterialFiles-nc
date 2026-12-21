/*
 * nc fork: GitHub Downloads. SPDX-License-Identifier: GPL-3.0-or-later
 *
 * Ported from Obtainium (https://github.com/ImranR98/Obtainium), Copyright Imran R. and
 * contributors, GPL-3.0. See docs/obtainium-sync/SYNC_PLAYBOOK.md.
 */

package me.zhanghai.android.files.nc.githubsync.engine

import java.io.IOException

/** Failures that are explained to the user. Messages never contain a token. */
sealed class GitHubException(message: String) : IOException(message) {
    class InvalidUrl(val url: String) : GitHubException("Not a GitHub repository: $url")

    /** The token chosen for the repository is missing or can no longer be decrypted. */
    class MissingToken : GitHubException("Token missing")

    class BadCredentials : GitHubException("401 Bad credentials")

    class Forbidden(val detail: String?, val ssoRequired: Boolean) :
        GitHubException("403 " + (detail ?: "Insufficient permissions"))

    /** GitHub also answers 404 when the token has no access to a private repository. */
    class NotFound : GitHubException("404 Not Found or token lacks repository access")

    class RateLimited(val resetAtEpochSeconds: Long) : GitHubException("Rate limit exceeded")

    class Http(val statusCode: Int) : GitHubException("HTTP $statusCode")

    /** No release passes the filters. Obtainium: NoReleasesError. */
    class NoReleases : GitHubException("No suitable release")

    class InvalidRegex(val pattern: String) : GitHubException("Invalid regex: $pattern")

    class UnsafeFileName : GitHubException("Unsafe file name")

    class IntegrityCheckFailed(detail: String) : GitHubException(detail)

    /** A redirect or URL that leaves GitHub. */
    class HostNotAllowed(val host: String) : GitHubException("Host not allowed: $host")
}
