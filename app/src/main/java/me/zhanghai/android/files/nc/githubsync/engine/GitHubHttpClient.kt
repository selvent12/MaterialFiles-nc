/*
 * nc fork: GitHub Downloads. SPDX-License-Identifier: GPL-3.0-or-later
 *
 * Ported from Obtainium (https://github.com/ImranR98/Obtainium), Copyright Imran R. and
 * contributors, GPL-3.0. See docs/obtainium-sync/SYNC_PLAYBOOK.md.
 */

package me.zhanghai.android.files.nc.githubsync.engine

import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream

/** Implemented in `data/`. */
interface GitHubHttpClient {
    /**
     * Sends a GET and follows redirects. `Authorization` only ever reaches the host of [url],
     * never the target of a redirect to another host.
     *
     * @param onConnect gets, for each connection, what aborts it from another thread
     */
    @Throws(IOException::class)
    fun get(
        url: String,
        headers: Map<String, String>,
        onConnect: (abort: () -> Unit) -> Unit = {}
    ): GitHubHttpResponse
}

class GitHubHttpResponse(
    val statusCode: Int,
    headers: Map<String, String>,
    val body: InputStream,
    private val onClose: () -> Unit = {}
) : Closeable {
    private val headers = headers.mapKeys { it.key.lowercase() }

    fun header(name: String): String? = headers[name.lowercase()]

    @Throws(IOException::class)
    fun readText(): String {
        val bytes = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        while (true) {
            val count = body.read(buffer)
            if (count < 0) break
            bytes.write(buffer, 0, count)
            if (bytes.size() > MAX_TEXT_SIZE) throw IOException("Response too large")
        }
        return bytes.toString("UTF-8")
    }

    val rateLimit: RateLimitInfo?
        get() {
            val remaining = header("X-RateLimit-Remaining")?.toIntOrNull()
            val limit = header("X-RateLimit-Limit")?.toIntOrNull()
            if (remaining == null && limit == null) return null
            return RateLimitInfo(limit, remaining, header("X-RateLimit-Reset")?.toLongOrNull())
        }

    override fun close() {
        try {
            body.close()
        } catch (_: IOException) {
        } finally {
            onClose()
        }
    }

    companion object {
        private const val MAX_TEXT_SIZE = 32 * 1024 * 1024
    }
}
