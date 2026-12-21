/*
 * nc fork: GitHub Downloads tests.
 */

package me.zhanghai.android.files.nc.githubsync

import me.zhanghai.android.files.nc.githubsync.data.GitHubHostPolicy
import me.zhanghai.android.files.nc.githubsync.data.RateLimitStorage
import me.zhanghai.android.files.nc.githubsync.data.SecretStorage
import me.zhanghai.android.files.nc.githubsync.data.TargetDirectory
import me.zhanghai.android.files.nc.githubsync.engine.GitHubAsset
import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URL
import java.util.Collections
import kotlin.concurrent.thread

class Request(val host: String, val path: String, val headers: Map<String, String>) {
    fun header(name: String): String? = headers[name.lowercase()]
}

class Response(
    val status: Int,
    val body: ByteArray = ByteArray(0),
    val headers: Map<String, String> = emptyMap(),
    /** Less than the body to simulate a dropped connection. */
    val bytesSent: Int = body.size
) {
    constructor(status: Int, body: String, headers: Map<String, String> = emptyMap()) :
        this(status, body.toByteArray(), headers)
}

/** A small HTTP server; reached as `localhost` (the API) and `127.0.0.1` (the CDN). */
class TestServer(private val handler: (Request) -> Response) : Closeable {
    private val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    val requests: MutableList<Request> = Collections.synchronizedList(mutableListOf())
    val api = "http://localhost:${socket.localPort}"
    val cdn = "http://127.0.0.1:${socket.localPort}"

    init {
        thread(isDaemon = true) {
            while (true) {
                val client = try {
                    socket.accept()
                } catch (_: Exception) {
                    break
                }
                thread(isDaemon = true) {
                    client.use {
                        val reader = it.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                        val path = (reader.readLine() ?: return@use).split(' ')[1]
                        val headers = generateSequence { reader.readLine()?.ifEmpty { null } }
                            .associate { line ->
                                line.substringBefore(':').lowercase() to
                                    line.substringAfter(':').trim()
                            }
                        val request =
                            Request(headers["host"].orEmpty().substringBefore(':'), path, headers)
                        requests += request
                        val response = handler(request)
                        val output = it.getOutputStream()
                        val head = buildString {
                            append("HTTP/1.1 ${response.status} Test\r\n")
                            append("Content-Length: ${response.body.size}\r\n")
                            append("Connection: close\r\n")
                            response.headers.forEach { (name, value) ->
                                append("$name: $value\r\n")
                            }
                            append("\r\n")
                        }
                        output.write(head.toByteArray())
                        output.write(response.body, 0, response.bytesSent)
                        output.flush()
                    }
                }
            }
        }
    }

    override fun close() = socket.close()
}

object TestHostPolicy : GitHubHostPolicy() {
    override fun isAllowed(url: URL): Boolean = url.host == "localhost" || url.host == "127.0.0.1"

    override fun mayReceiveToken(url: URL): Boolean = url.host == "localhost"
}

/** Fixtures in the format of the GitHub REST API, version 2022-11-28. */
object Fixtures {
    fun asset(
        id: Long,
        name: String,
        server: TestServer? = null,
        content: ByteArray? = null,
        digest: String? = null,
        updatedAt: String = "2026-01-01T00:00:00Z"
    ): JSONObject = JSONObject()
        .put("id", id)
        .put("name", name)
        .put("state", "uploaded")
        .put("size", content?.size ?: 10)
        .put("digest", digest ?: JSONObject.NULL)
        .put("created_at", updatedAt)
        .put("updated_at", updatedAt)
        .put("url", "${server?.api}/repos/o/r/releases/assets/$id")
        .put("browser_download_url", "${server?.cdn}/o/r/releases/download/$name")

    fun release(
        id: Long,
        tag: String,
        vararg assets: JSONObject,
        name: String? = tag,
        body: String? = "",
        prerelease: Boolean = false,
        draft: Boolean = false,
        publishedAt: String? = "2026-01-01T00:00:00Z"
    ): JSONObject = JSONObject()
        .put("id", id)
        .put("tag_name", tag)
        .put("name", name ?: JSONObject.NULL)
        .put("body", body ?: JSONObject.NULL)
        .put("prerelease", prerelease)
        .put("draft", draft)
        .put("published_at", publishedAt ?: JSONObject.NULL)
        .put("zipball_url", "https://api.github.com/repos/o/r/zipball/$tag")
        .put("tarball_url", "https://api.github.com/repos/o/r/tarball/$tag")
        .put("assets", JSONArray(assets.toList()))

    fun list(vararg releases: JSONObject): String = JSONArray(releases.toList()).toString()
}

class FileTargetDirectory(private val directory: File) : TargetDirectory {
    override fun subdirectory(name: String) = FileTargetDirectory(File(directory, name))

    override fun exists(name: String): Boolean = File(directory, name).exists()

    override fun hasContentOf(
        name: String,
        asset: GitHubAsset,
        checkCancelled: () -> Unit
    ): Boolean = File(directory, name).length() == asset.size

    override fun write(
        name: String,
        source: File,
        replace: Boolean,
        checkCancelled: () -> Unit
    ): String {
        checkCancelled()
        source.copyTo(File(directory, name), replace)
        return uriOf(name)
    }

    override fun uriOf(name: String): String = File(directory, name).toURI().toString()
}

class MemoryStorage : SecretStorage, RateLimitStorage {
    val secrets = mutableMapOf<String, String>()
    private val limits = mutableMapOf<String, Long>()

    override fun get(name: String): String? = secrets[name]

    override fun set(name: String, value: String?) {
        if (value == null) secrets.remove(name) else secrets[name] = value
    }

    override fun getRateLimitedUntil(scope: String): Long = limits[scope] ?: 0

    override fun setRateLimitedUntil(scope: String, epochSeconds: Long) {
        limits[scope] = epochSeconds
    }
}
