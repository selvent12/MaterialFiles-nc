/*
 * nc fork: GitHub Downloads. SPDX-License-Identifier: GPL-3.0-or-later
 *
 * Ported from Obtainium (https://github.com/ImranR98/Obtainium), Copyright Imran R. and
 * contributors, GPL-3.0. See docs/obtainium-sync/SYNC_PLAYBOOK.md.
 */

package me.zhanghai.android.files.nc.githubsync.engine

object GitHubAuthHeaders {
    const val AUTHORIZATION = "Authorization"
    const val ACCEPT = "Accept"
    const val API_VERSION = "X-GitHub-Api-Version"

    /**
     * Upstream Obtainium parity: lib/app_sources/github.dart -> getRequestHeaders().
     *
     * @param token null when there is none, or for a `skipAuth` request
     */
    fun getRequestHeaders(token: String?, forDownload: Boolean = false): Map<String, String> =
        buildMap {
            if (!token.isNullOrEmpty()) {
                put(AUTHORIZATION, "Bearer $token")
            }
            put(
                ACCEPT,
                if (forDownload) "application/octet-stream" else "application/vnd.github+json"
            )
            put(API_VERSION, "2022-11-28")
        }

    /** Whether [token] cannot break out of its header. */
    fun isValidToken(token: String): Boolean =
        token.isNotEmpty() && token.all { it.code in 0x21..0x7e }
}
