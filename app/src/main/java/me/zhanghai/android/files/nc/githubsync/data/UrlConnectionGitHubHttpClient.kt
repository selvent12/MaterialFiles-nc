/*
 * nc fork: GitHub Downloads.
 */

package me.zhanghai.android.files.nc.githubsync.data

import me.zhanghai.android.files.nc.githubsync.engine.GitHubAuthHeaders
import me.zhanghai.android.files.nc.githubsync.engine.GitHubException
import me.zhanghai.android.files.nc.githubsync.engine.GitHubHttpClient
import me.zhanghai.android.files.nc.githubsync.engine.GitHubHttpResponse
import java.io.ByteArrayInputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Follows redirects itself, so that `Authorization` is never sent to another host: GitHub answers
 * an asset request with a redirect to a pre-signed URL on its CDN.
 */
class UrlConnectionGitHubHttpClient(
    private val userAgent: String,
    private val hostPolicy: GitHubHostPolicy = GitHubHostPolicy()
) : GitHubHttpClient {
    @Throws(IOException::class)
    override fun get(
        url: String,
        headers: Map<String, String>,
        onConnect: (abort: () -> Unit) -> Unit
    ): GitHubHttpResponse {
        var currentUrl = URL(url)
        var currentHeaders = headers
        for (redirects in 0..MAX_REDIRECTS) {
            if (!hostPolicy.isAllowed(currentUrl)) {
                throw GitHubException.HostNotAllowed(currentUrl.host)
            }
            if (!hostPolicy.mayReceiveToken(currentUrl)) {
                currentHeaders = withoutAuthorization(currentHeaders)
            }
            val connection = currentUrl.openConnection() as HttpURLConnection
            var isReturned = false
            try {
                connection.instanceFollowRedirects = false
                connection.useCaches = false
                connection.connectTimeout = TIMEOUT_MILLIS
                connection.readTimeout = TIMEOUT_MILLIS
                connection.setRequestProperty("User-Agent", userAgent)
                // Keeps Content-Length and Range meaningful.
                connection.setRequestProperty("Accept-Encoding", "identity")
                currentHeaders.forEach { (name, value) ->
                    connection.setRequestProperty(name, value)
                }
                onConnect(connection::disconnect)
                val statusCode = connection.responseCode
                val location = connection.getHeaderField("Location")
                if (statusCode in REDIRECT_STATUS_CODES && location != null) {
                    val nextUrl = URL(currentUrl, location)
                    if (!nextUrl.host.equals(currentUrl.host, true)) {
                        currentHeaders = withoutAuthorization(currentHeaders) -
                            GitHubAuthHeaders.API_VERSION + (GitHubAuthHeaders.ACCEPT to "*/*")
                    }
                    currentUrl = nextUrl
                    continue
                }
                val responseHeaders = connection.headerFields
                    .filterKeys { it != null }
                    .mapValues { it.value.lastOrNull().orEmpty() }
                val body = (if (statusCode >= 400) connection.errorStream
                    else connection.inputStream) ?: ByteArrayInputStream(ByteArray(0))
                isReturned = true
                return GitHubHttpResponse(statusCode, responseHeaders, body) {
                    connection.disconnect()
                }
            } finally {
                if (!isReturned) {
                    connection.disconnect()
                }
            }
        }
        throw IOException("Too many redirects")
    }

    private fun withoutAuthorization(headers: Map<String, String>): Map<String, String> =
        headers.filterKeys { !it.equals(GitHubAuthHeaders.AUTHORIZATION, true) }

    companion object {
        private const val MAX_REDIRECTS = 5
        private const val TIMEOUT_MILLIS = 30_000
        private val REDIRECT_STATUS_CODES = setOf(301, 302, 303, 307, 308)
    }
}
