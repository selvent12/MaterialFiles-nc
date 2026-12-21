/*
 * nc fork: GitHub Downloads.
 */

package me.zhanghai.android.files.nc.githubsync.data

import java.net.URL

/**
 * NC only talks to the local network (see `nc.net.LocalNetwork`); this module is the one
 * exception, and this class is its limit: HTTPS to GitHub's own hosts, redirects included.
 */
open class GitHubHostPolicy {
    open fun isAllowed(url: URL): Boolean {
        val host = url.host.lowercase()
        return url.protocol.equals("https", true) && url.userInfo == null &&
            (url.port == -1 || url.port == 443) &&
            (host in HOSTS || (host.endsWith(CONTENT_HOST_SUFFIX) &&
                host.length > CONTENT_HOST_SUFFIX.length))
    }

    /** The only host a token is ever sent to. */
    open fun mayReceiveToken(url: URL): Boolean = url.host.equals("api.github.com", true)

    companion object {
        private val HOSTS = setOf("api.github.com", "github.com", "codeload.github.com")

        // objects., release-assets. etc.
        private const val CONTENT_HOST_SUFFIX = ".githubusercontent.com"
    }
}
