package me.zhanghai.android.files.nc.share

import me.zhanghai.android.files.nc.net.LocalNetwork
import me.zhanghai.android.files.nc.net.NotLocalNetworkException
import me.zhanghai.android.files.provider.common.newInputStream
import org.json.JSONObject
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.net.HttpURLConnection
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.net.URLEncoder
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocketFactory

sealed class PrepareResult {
    data class Accepted(val response: PrepareUploadResponse) : PrepareResult()
    object NoFilesAccepted : PrepareResult()
    object PinRequired : PrepareResult()
    object Rejected : PrepareResult()
    object Busy : PrepareResult()
    data class Error(val message: String, val cause: Throwable? = null) : PrepareResult()
}

object LocalSendClient {
    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val PROBE_TIMEOUT_MS = 5_000
    private const val PREPARE_READ_TIMEOUT_MS = 65_000
    private const val UPLOAD_READ_TIMEOUT_MS = 60_000
    private const val CANCEL_TIMEOUT_MS = 3_000
    private const val UPLOAD_BUFFER_SIZE = 128 * 1024
    private const val MAX_RESPONSE_BYTES = 2 * 1024 * 1024

    @Throws(IOException::class)
    fun probePeer(
        host: String,
        port: Int,
        selfInfo: LocalSendDeviceInfo,
        identity: LocalSendIdentity
    ): LocalSendPeer {
        val address = LocalNetwork.resolve(host)
        val sslContext = identity.createClientSslContext(null)
        return try {
            probeWithProtocol(address, port, "https", selfInfo, sslContext)
        } catch (sslError: SSLException) {
            // Fallback to plain HTTP only if peer does not speak TLS (still strictly LAN-only).
            probeWithProtocol(address, port, "http", selfInfo, null)
        }
    }

    @Throws(IOException::class)
    private fun probeWithProtocol(
        address: InetAddress,
        port: Int,
        protocol: String,
        selfInfo: LocalSendDeviceInfo,
        sslContext: SSLContext?
    ): LocalSendPeer {
        val registerResult = executeJsonRequest(
            address = address,
            port = port,
            protocol = protocol,
            pathAndQuery = "/api/localsend/v2/register",
            method = "POST",
            bodyBytes = selfInfo.toJson().toString().toByteArray(Charsets.UTF_8),
            sslContext = sslContext,
            connectTimeoutMs = PROBE_TIMEOUT_MS,
            readTimeoutMs = PROBE_TIMEOUT_MS
        )
        if (registerResult.code in 200..299) {
            val info = parseDeviceInfo(registerResult.body, port, protocol)
            if (info != null) {
                return LocalSendPeer(info = info, address = address)
            }
        }

        val infoResult = executeJsonRequest(
            address = address,
            port = port,
            protocol = protocol,
            pathAndQuery = "/api/localsend/v2/info",
            method = "GET",
            bodyBytes = null,
            sslContext = sslContext,
            connectTimeoutMs = PROBE_TIMEOUT_MS,
            readTimeoutMs = PROBE_TIMEOUT_MS
        )
        if (infoResult.code !in 200..299) {
            throw IOException("Peer probe failed with HTTP ${infoResult.code}")
        }
        val info = parseDeviceInfo(infoResult.body, port, protocol)
            ?: throw IOException("Invalid LocalSend device info response")
        return LocalSendPeer(info = info, address = address)
    }

    internal fun registerPeerBestEffort(
        peer: LocalSendPeer,
        selfInfo: LocalSendDeviceInfo
    ) {
        if (!LocalNetwork.isLocal(peer.address) || peer.info.port !in 1..65535) {
            return
        }
        try {
            val protocol = if (peer.info.protocol == "http") "http" else "https"
            val sslContext = if (protocol == "https") {
                LocalSendTls.createClientSslContext(peer.info.fingerprint)
            } else {
                null
            }
            executeJsonRequest(
                address = peer.address,
                port = peer.info.port,
                protocol = protocol,
                pathAndQuery = "/api/localsend/v2/register",
                method = "POST",
                bodyBytes = selfInfo.toJson().toString().toByteArray(Charsets.UTF_8),
                sslContext = sslContext,
                connectTimeoutMs = CANCEL_TIMEOUT_MS,
                readTimeoutMs = CANCEL_TIMEOUT_MS
            )
        } catch (_: Exception) {
            // Best-effort discovery registration; ignore errors.
        }
    }

    fun prepareUpload(
        peer: LocalSendPeer,
        selfInfo: LocalSendDeviceInfo,
        identity: LocalSendIdentity,
        files: List<SendSourceItem>,
        pin: String? = null
    ): PrepareResult {
        if (!LocalNetwork.isLocal(peer.address)) {
            return PrepareResult.Error(
                "Only local network peers are allowed",
                NotLocalNetworkException(peer.hostAddress)
            )
        }
        val fileMap = LinkedHashMap<String, LocalSendFileMetadata>(files.size)
        for (item in files) {
            fileMap[item.id] = LocalSendFileMetadata(
                id = item.id,
                fileName = item.relativeName,
                size = item.size,
                fileType = item.mimeType
            )
        }
        val request = PrepareUploadRequest(info = selfInfo, files = fileMap)
        val pathAndQuery = buildString {
            append("/api/localsend/v2/prepare-upload")
            if (!pin.isNullOrEmpty()) {
                append("?pin=")
                append(urlEncode(pin))
            }
        }
        return try {
            val protocol = if (peer.info.protocol == "http") "http" else "https"
            val sslContext = if (protocol == "https") {
                identity.createClientSslContext(peer.info.fingerprint)
            } else {
                null
            }
            val result = executeJsonRequest(
                address = peer.address,
                port = peer.info.port,
                protocol = protocol,
                pathAndQuery = pathAndQuery,
                method = "POST",
                bodyBytes = request.toJson().toString().toByteArray(Charsets.UTF_8),
                sslContext = sslContext,
                connectTimeoutMs = CONNECT_TIMEOUT_MS,
                readTimeoutMs = PREPARE_READ_TIMEOUT_MS
            )
            when (result.code) {
                200 -> {
                    val parsed = try {
                        PrepareUploadResponse.fromJson(JSONObject(result.body))
                    } catch (e: Exception) {
                        return PrepareResult.Error("Invalid prepare-upload response", e)
                    }
                    if (parsed != null) {
                        PrepareResult.Accepted(parsed)
                    } else {
                        PrepareResult.Error("Incomplete prepare-upload response")
                    }
                }
                204 -> PrepareResult.NoFilesAccepted
                401 -> PrepareResult.PinRequired
                403 -> PrepareResult.Rejected
                409 -> PrepareResult.Busy
                else -> PrepareResult.Error("HTTP ${result.code}: ${result.body.take(200)}")
            }
        } catch (e: Exception) {
            PrepareResult.Error(e.message ?: "Prepare upload failed", e)
        }
    }

    @Throws(IOException::class)
    fun uploadFile(
        peer: LocalSendPeer,
        identity: LocalSendIdentity,
        sessionId: String,
        item: SendSourceItem,
        token: String,
        onBytesSent: (Long) -> Unit
    ) {
        if (!LocalNetwork.isLocal(peer.address)) {
            throw NotLocalNetworkException(peer.hostAddress)
        }
        val protocol = if (peer.info.protocol == "http") "http" else "https"
        val sslContext = if (protocol == "https") {
            identity.createClientSslContext(peer.info.fingerprint)
        } else {
            null
        }
        val pathAndQuery = "/api/localsend/v2/upload?sessionId=${urlEncode(sessionId)}" +
            "&fileId=${urlEncode(item.id)}&token=${urlEncode(token)}"
        val conn = openPinnedConnection(
            address = peer.address,
            port = peer.info.port,
            protocol = protocol,
            pathAndQuery = pathAndQuery,
            sslContext = sslContext,
            connectTimeoutMs = CONNECT_TIMEOUT_MS,
            readTimeoutMs = UPLOAD_READ_TIMEOUT_MS
        )
        try {
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.useCaches = false
            conn.setRequestProperty("Content-Type", "application/octet-stream")
            conn.setRequestProperty("Connection", "close")
            if (item.size >= 0L) {
                conn.setFixedLengthStreamingMode(item.size)
            } else {
                conn.setChunkedStreamingMode(64 * 1024)
            }

            item.path.newInputStream().use { input ->
                conn.outputStream.use { output ->
                    val buffer = ByteArray(UPLOAD_BUFFER_SIZE)
                    var fileBytesSent = 0L
                    while (true) {
                        if (Thread.interrupted()) {
                            throw InterruptedIOException("Upload cancelled")
                        }
                        val read = input.read(buffer)
                        if (read == -1) {
                            break
                        }
                        output.write(buffer, 0, read)
                        fileBytesSent += read.toLong()
                        onBytesSent(fileBytesSent)
                    }
                    output.flush()
                }
            }

            val code = conn.responseCode
            if (code !in 200..299) {
                val errorBody = readBoundedString(conn.errorStream)
                throw IOException("Upload failed with HTTP $code: ${errorBody.take(200)}")
            }
            readBoundedString(conn.inputStream)
        } finally {
            conn.disconnect()
        }
    }

    fun cancelSession(
        peer: LocalSendPeer,
        identity: LocalSendIdentity,
        sessionId: String
    ) {
        if (!LocalNetwork.isLocal(peer.address)) {
            return
        }
        try {
            val protocol = if (peer.info.protocol == "http") "http" else "https"
            val sslContext = if (protocol == "https") {
                identity.createClientSslContext(peer.info.fingerprint)
            } else {
                null
            }
            executeJsonRequest(
                address = peer.address,
                port = peer.info.port,
                protocol = protocol,
                pathAndQuery = "/api/localsend/v2/cancel?sessionId=${urlEncode(sessionId)}",
                method = "POST",
                bodyBytes = ByteArray(0),
                sslContext = sslContext,
                connectTimeoutMs = CANCEL_TIMEOUT_MS,
                readTimeoutMs = CANCEL_TIMEOUT_MS
            )
        } catch (_: Exception) {
            // Best-effort cancellation; ignore errors.
        }
    }

    private data class HttpResponse(val code: Int, val body: String)

    @Throws(IOException::class)
    private fun executeJsonRequest(
        address: InetAddress,
        port: Int,
        protocol: String,
        pathAndQuery: String,
        method: String,
        bodyBytes: ByteArray?,
        sslContext: SSLContext?,
        connectTimeoutMs: Int,
        readTimeoutMs: Int
    ): HttpResponse {
        if (!LocalNetwork.isLocal(address)) {
            throw NotLocalNetworkException(address.hostAddress ?: "")
        }
        val conn = openPinnedConnection(
            address = address,
            port = port,
            protocol = protocol,
            pathAndQuery = pathAndQuery,
            sslContext = sslContext,
            connectTimeoutMs = connectTimeoutMs,
            readTimeoutMs = readTimeoutMs
        )
        try {
            conn.requestMethod = method
            conn.useCaches = false
            conn.setRequestProperty("Accept", "application/json")
            conn.setRequestProperty("Connection", "close")
            if (bodyBytes != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                conn.setFixedLengthStreamingMode(bodyBytes.size)
                conn.outputStream.use { out ->
                    if (bodyBytes.isNotEmpty()) {
                        out.write(bodyBytes)
                    }
                    out.flush()
                }
            }
            val code = conn.responseCode
            val stream = if (code in 200..399) conn.inputStream else conn.errorStream
            val body = readBoundedString(stream)
            return HttpResponse(code, body)
        } finally {
            conn.disconnect()
        }
    }

    @Throws(IOException::class)
    private fun openPinnedConnection(
        address: InetAddress,
        port: Int,
        protocol: String,
        pathAndQuery: String,
        sslContext: SSLContext?,
        connectTimeoutMs: Int,
        readTimeoutMs: Int
    ): HttpURLConnection {
        if (!LocalNetwork.isLocal(address)) {
            throw NotLocalNetworkException(address.hostAddress ?: "")
        }
        val authorityHost = formatHostForUrl(address)
        val url = URL("$protocol://$authorityHost:$port$pathAndQuery")
        val conn = url.openConnection() as HttpURLConnection
        conn.connectTimeout = connectTimeoutMs
        conn.readTimeout = readTimeoutMs
        conn.instanceFollowRedirects = false
        if (conn is HttpsURLConnection) {
            val factory = (sslContext ?: LocalSendTls.createClientSslContext(null)).socketFactory
            conn.sslSocketFactory = PinnedSSLSocketFactory(factory, address, port, connectTimeoutMs)
            // Peer identity is verified via SHA-256 certificate fingerprint in X509TrustManager.
            conn.hostnameVerifier = HostnameVerifier { _, _ -> true }
        }
        return conn
    }

    private fun formatHostForUrl(address: InetAddress): String {
        val raw = address.hostAddress ?: throw IOException("Missing host address")
        return if (address is Inet6Address) {
            val withoutScope = raw.substringBefore('%')
            "[$withoutScope]"
        } else {
            raw
        }
    }

    private fun parseDeviceInfo(body: String, fallbackPort: Int, fallbackProtocol: String): LocalSendDeviceInfo? {
        if (body.isBlank()) {
            return null
        }
        return try {
            val json = JSONObject(body)
            if (!json.has("port")) {
                json.put("port", fallbackPort)
            }
            if (!json.has("protocol")) {
                json.put("protocol", fallbackProtocol)
            }
            LocalSendDeviceInfo.fromJson(json)
        } catch (_: Exception) {
            null
        }
    }

    private fun readBoundedString(stream: InputStream?): String {
        if (stream == null) {
            return ""
        }
        return stream.use { input ->
            val buffer = ByteArray(8192)
            val out = java.io.ByteArrayOutputStream()
            var total = 0
            while (true) {
                val read = input.read(buffer)
                if (read == -1) {
                    break
                }
                val toWrite = minOf(read, MAX_RESPONSE_BYTES - total)
                if (toWrite > 0) {
                    out.write(buffer, 0, toWrite)
                    total += toWrite
                }
                if (total >= MAX_RESPONSE_BYTES) {
                    break
                }
            }
            out.toString("UTF-8")
        }
    }

    private fun urlEncode(value: String): String = URLEncoder.encode(value, "UTF-8")

    /**
     * Pins every outbound TLS socket directly to [pinnedAddress]:[pinnedPort] so that
     * DNS re-resolution (TOCTOU) cannot redirect traffic outside the validated LAN address.
     */
    private class PinnedSSLSocketFactory(
        private val delegate: SSLSocketFactory,
        private val pinnedAddress: InetAddress,
        private val pinnedPort: Int,
        private val connectTimeoutMs: Int
    ) : SSLSocketFactory() {
        override fun getDefaultCipherSuites(): Array<String> = delegate.defaultCipherSuites
        override fun getSupportedCipherSuites(): Array<String> = delegate.supportedCipherSuites

        override fun createSocket(s: Socket, host: String, port: Int, autoClose: Boolean): Socket {
            val remote = s.inetAddress
            if (remote != null && !LocalNetwork.isLocal(remote)) {
                runCatching { s.close() }
                throw NotLocalNetworkException(remote.hostAddress ?: host)
            }
            return delegate.createSocket(s, pinnedAddress.hostAddress ?: host, pinnedPort, autoClose)
        }

        override fun createSocket(): Socket = delegate.createSocket()

        override fun createSocket(host: String, port: Int): Socket = createPinnedConnectedSocket()

        override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int): Socket =
            createPinnedConnectedSocket(localHost, localPort)

        override fun createSocket(host: InetAddress, port: Int): Socket = createPinnedConnectedSocket()

        override fun createSocket(
            address: InetAddress,
            port: Int,
            localAddress: InetAddress,
            localPort: Int
        ): Socket = createPinnedConnectedSocket(localAddress, localPort)

        private fun createPinnedConnectedSocket(
            localAddress: InetAddress? = null,
            localPort: Int = 0
        ): Socket {
            val raw = Socket()
            if (localAddress != null) {
                raw.bind(InetSocketAddress(localAddress, localPort))
            }
            raw.connect(InetSocketAddress(pinnedAddress, pinnedPort), connectTimeoutMs)
            return delegate.createSocket(raw, pinnedAddress.hostAddress ?: "", pinnedPort, true)
        }
    }
}
