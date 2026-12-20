package me.zhanghai.android.files.nc.share

import android.util.Log
import java8.nio.file.Path
import java8.nio.file.StandardOpenOption
import me.zhanghai.android.files.file.isInAppPrivateDir
import me.zhanghai.android.files.nc.net.LocalNetwork
import me.zhanghai.android.files.provider.common.createDirectories
import me.zhanghai.android.files.provider.common.deleteIfExists
import me.zhanghai.android.files.provider.common.exists
import me.zhanghai.android.files.provider.common.moveTo
import me.zhanghai.android.files.provider.common.newInputStream
import me.zhanghai.android.files.provider.common.newOutputStream
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.BindException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Collections
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

sealed class IncomingDecision {
    data class Accept(val targetDirectory: Path) : IncomingDecision()
    object Reject : IncomingDecision()
    object PinRequired : IncomingDecision()
}

data class ReceivedFileEvent(
    val relativeName: String,
    val savedPath: Path,
    val size: Long
)

interface LocalSendReceiveListener {
    fun onIncomingOffer(
        senderAddress: InetAddress,
        request: PrepareUploadRequest,
        pin: String?,
        respond: (IncomingDecision) -> Unit
    )
    fun onReceiveProgress(currentFile: String, bytesReceived: Long, totalBytes: Long, filesDone: Int, totalFiles: Int)
    fun onFileReceived(event: ReceivedFileEvent)
    fun onSessionFinished(cancelled: Boolean, error: Throwable?)
}

class LocalSendHttpServer(
    private val identity: LocalSendIdentity,
    private val selfInfoProvider: () -> LocalSendDeviceInfo,
    private val listener: LocalSendReceiveListener
) {
    private val running = AtomicBoolean(false)
    private val secureRandom = SecureRandom()
    private val sessionLock = Any()

    @Volatile
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var boundPort: Int = 0

    @Volatile
    private var acceptThread: Thread? = null

    @Volatile
    private var workerPool: ExecutorService? = null

    @Volatile
    private var offerPending: Boolean = false

    @Volatile
    private var activeSession: ActiveSession? = null

    val port: Int
        get() = boundPort

    @Throws(IOException::class)
    fun start(preferredPort: Int = LOCALSEND_DEFAULT_PORT): Int {
        if (!running.compareAndSet(false, true)) {
            return boundPort
        }
        val factory = identity.serverSslContext.serverSocketFactory
        val ss = try {
            factory.createServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress("0.0.0.0", preferredPort))
            }
        } catch (_: BindException) {
            factory.createServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress("0.0.0.0", 0))
            }
        } catch (e: IOException) {
            running.set(false)
            throw e
        }

        serverSocket = ss
        boundPort = ss.localPort

        val pool = Executors.newCachedThreadPool { runnable ->
            Thread(runnable, "LocalSendHttpServer-Worker").apply { isDaemon = true }
        }
        workerPool = pool

        val thread = Thread({ acceptLoop(ss, pool) }, "LocalSendHttpServer-Accept").apply {
            isDaemon = true
        }
        acceptThread = thread
        thread.start()

        return boundPort
    }

    fun cancelActiveSession() {
        val session = synchronized(sessionLock) {
            val current = activeSession
            activeSession = null
            offerPending = false
            current
        } ?: return
        session.cancelAndCleanup()
        notifySessionFinishedOnce(session, cancelled = true, error = null)
    }

    fun stop() {
        if (!running.compareAndSet(true, false)) {
            return
        }
        cancelActiveSession()
        val ss = serverSocket
        serverSocket = null
        boundPort = 0
        runCatching { ss?.close() }
        acceptThread?.interrupt()
        acceptThread = null
        workerPool?.shutdownNow()
        workerPool = null
    }

    private fun acceptLoop(ss: ServerSocket, pool: ExecutorService) {
        while (running.get() && !ss.isClosed) {
            val client = try {
                ss.accept()
            } catch (_: IOException) {
                if (!running.get() || ss.isClosed) {
                    break
                }
                continue
            }
            val remoteAddress = client.inetAddress
            if (remoteAddress == null || !LocalNetwork.isLocal(remoteAddress)) {
                runCatching { client.close() }
                continue
            }
            try {
                client.soTimeout = SOCKET_TIMEOUT_MS
            } catch (_: IOException) {
                runCatching { client.close() }
                continue
            }
            runCatching {
                pool.execute { handleClient(client, remoteAddress) }
            }.onFailure {
                runCatching { client.close() }
            }
        }
    }

    private fun handleClient(socket: Socket, remoteAddress: InetAddress) {
        try {
            socket.use { sock ->
                val input = BufferedInputStream(sock.getInputStream(), 16 * 1024)
                val output = sock.getOutputStream()
                val request = parseHttpRequest(input) ?: run {
                    sendTextResponse(output, 400, "Bad Request", "Malformed HTTP request")
                    return
                }
                routeRequest(sock, remoteAddress, request, output)
            }
        } catch (e: Exception) {
            if (running.get()) {
                Log.w(TAG, "Client connection error", e)
            }
        }
    }

    private fun routeRequest(
        socket: Socket,
        remoteAddress: InetAddress,
        request: ParsedRequest,
        output: OutputStream
    ) {
        val method = request.method
        val path = request.path
        when {
            method == "GET" && (path == "/api/localsend/v2/info" || path == "/api/localsend/v1/info") -> {
                sendJsonResponse(output, 200, "OK", selfInfoProvider().toJson())
            }
            method == "POST" && path == "/api/localsend/v2/register" -> {
                // Consume optional JSON body with strict size cap.
                try {
                    readBoundedBody(request.bodyStream, MAX_CONTROL_BODY_BYTES)
                } catch (_: BodyTooLargeException) {
                    sendTextResponse(output, 413, "Payload Too Large", "Body too large")
                    return
                }
                sendJsonResponse(output, 200, "OK", selfInfoProvider().toJson())
            }
            method == "POST" && path == "/api/localsend/v2/prepare-upload" -> {
                handlePrepareUpload(remoteAddress, request, output)
            }
            method == "POST" && path == "/api/localsend/v2/upload" -> {
                handleUpload(socket, remoteAddress, request, output)
            }
            method == "POST" && path == "/api/localsend/v2/cancel" -> {
                handleCancel(remoteAddress, request, output)
            }
            else -> {
                sendTextResponse(output, 404, "Not Found", "Unknown endpoint")
            }
        }
    }

    private fun handlePrepareUpload(
        remoteAddress: InetAddress,
        request: ParsedRequest,
        output: OutputStream
    ) {
        val bodyBytes = try {
            readBoundedBody(request.bodyStream, MAX_CONTROL_BODY_BYTES)
        } catch (_: BodyTooLargeException) {
            sendTextResponse(output, 413, "Payload Too Large", "Request too large")
            return
        }
        val prepareRequest = try {
            PrepareUploadRequest.fromJson(JSONObject(String(bodyBytes, Charsets.UTF_8)))
        } catch (_: Exception) {
            null
        }
        if (prepareRequest == null) {
            sendTextResponse(output, 400, "Bad Request", "Invalid prepare-upload payload")
            return
        }

        // Validate every relative path before prompting the user.
        val validatedSegments = LinkedHashMap<String, List<String>>(prepareRequest.files.size)
        for ((fileId, meta) in prepareRequest.files) {
            val segments = LocalSendPaths.validateRelativePath(meta.fileName)
            if (segments == null) {
                sendTextResponse(output, 400, "Bad Request", "Invalid file path")
                return
            }
            validatedSegments[fileId] = segments
        }

        // Enforce single active session (or pending offer).
        val acquired = synchronized(sessionLock) {
            if (offerPending || activeSession != null) {
                false
            } else {
                offerPending = true
                true
            }
        }
        if (!acquired) {
            sendTextResponse(output, 409, "Conflict", "Another transfer session is already active")
            return
        }

        val pin = request.queryParams["pin"]
        val latch = CountDownLatch(1)
        val decisionRef = AtomicReference<IncomingDecision?>()
        val responded = AtomicBoolean(false)

        try {
            listener.onIncomingOffer(remoteAddress, prepareRequest, pin) { decision ->
                if (responded.compareAndSet(false, true)) {
                    decisionRef.set(decision)
                    latch.countDown()
                }
            }
        } catch (_: Exception) {
            synchronized(sessionLock) { offerPending = false }
            sendTextResponse(output, 500, "Internal Server Error", "Offer handler error")
            return
        }

        val completed = try {
            latch.await(OFFER_DECISION_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }

        val decision = if (completed) decisionRef.get() else null
        when (decision) {
            is IncomingDecision.Accept -> {
                val targetDir = decision.targetDirectory
                if (targetDir.isInAppPrivateDir()) {
                    synchronized(sessionLock) { offerPending = false }
                    sendTextResponse(output, 403, "Forbidden", "Target directory not allowed")
                    return
                }
                if (prepareRequest.files.isEmpty()) {
                    synchronized(sessionLock) { offerPending = false }
                    sendEmptyResponse(output, 204, "No Content")
                    return
                }
                val sessionId = randomHex(16)
                val fileEntries = LinkedHashMap<String, SessionFileEntry>(prepareRequest.files.size)
                val tokens = LinkedHashMap<String, String>(prepareRequest.files.size)
                var totalBytes = 0L
                for ((fileId, meta) in prepareRequest.files) {
                    val token = randomHex(32)
                    tokens[fileId] = token
                    fileEntries[fileId] = SessionFileEntry(
                        meta = meta,
                        segments = validatedSegments.getValue(fileId),
                        token = token
                    )
                    totalBytes += meta.size.coerceAtLeast(0L)
                }
                val session = ActiveSession(
                    sessionId = sessionId,
                    senderAddress = remoteAddress,
                    targetDirectory = targetDir,
                    files = fileEntries,
                    totalBytes = totalBytes
                )
                val installed = synchronized(sessionLock) {
                    offerPending = false
                    if (!running.get()) {
                        false
                    } else {
                        activeSession = session
                        true
                    }
                }
                if (!installed) {
                    sendTextResponse(output, 503, "Service Unavailable", "Server stopping")
                    return
                }
                val response = PrepareUploadResponse(sessionId = sessionId, files = tokens)
                sendJsonResponse(output, 200, "OK", response.toJson())
            }
            is IncomingDecision.PinRequired -> {
                synchronized(sessionLock) { offerPending = false }
                sendTextResponse(output, 401, "Unauthorized", "PIN required")
            }
            is IncomingDecision.Reject, null -> {
                synchronized(sessionLock) { offerPending = false }
                sendTextResponse(output, 403, "Forbidden", "Transfer rejected")
            }
        }
    }

    private fun handleUpload(
        socket: Socket,
        remoteAddress: InetAddress,
        request: ParsedRequest,
        output: OutputStream
    ) {
        val sessionId = request.queryParams["sessionId"]
        val fileId = request.queryParams["fileId"]
        val token = request.queryParams["token"]
        if (sessionId.isNullOrEmpty() || fileId.isNullOrEmpty() || token.isNullOrEmpty()) {
            sendTextResponse(output, 400, "Bad Request", "Missing upload query parameters")
            return
        }

        val session = activeSession
        if (session == null || session.sessionId != sessionId) {
            sendTextResponse(output, 404, "Not Found", "Unknown session")
            return
        }
        if (session.cancelled.get()) {
            sendTextResponse(output, 409, "Conflict", "Session cancelled")
            return
        }
        if (session.senderAddress != remoteAddress) {
            sendTextResponse(output, 403, "Forbidden", "Sender address mismatch")
            return
        }
        val entry = session.files[fileId]
        if (entry == null) {
            sendTextResponse(output, 404, "Not Found", "Unknown fileId")
            return
        }
        val tokenMatches = MessageDigest.isEqual(
            token.toByteArray(Charsets.US_ASCII),
            entry.token.toByteArray(Charsets.US_ASCII)
        )
        if (!tokenMatches) {
            sendTextResponse(output, 403, "Forbidden", "Invalid token")
            return
        }
        if (!entry.started.compareAndSet(false, true)) {
            sendTextResponse(output, 409, "Conflict", "File already uploaded or in progress")
            return
        }

        var tempPath: Path? = null
        var moved = false
        session.activeSockets.add(socket)
        try {
            val parentDir = ensureParentDirectory(session.targetDirectory, entry.segments)
            val partPath = parentDir.resolve(".nc-part-${randomHex(8)}")
            if (partPath.isInAppPrivateDir()) {
                throw IOException("Refusing to write to app private directory")
            }
            tempPath = partPath
            session.activeTempPaths.add(partPath)

            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(UPLOAD_BUFFER_SIZE)
            var fileWritten = 0L
            var lastProgressNotifyMs = 0L

            notifyProgress(session, entry.meta.fileName)

            if (request.headers["expect"]?.equals("100-continue", ignoreCase = true) == true) {
                output.write("HTTP/1.1 100 Continue\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
                output.flush()
            }

            partPath.newOutputStream(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE).use { fileOut ->
                val body = request.bodyStream
                while (true) {
                    if (session.cancelled.get() || !running.get()) {
                        throw IOException("Session cancelled")
                    }
                    val read = body.read(buffer)
                    if (read == -1) {
                        break
                    }
                    fileOut.write(buffer, 0, read)
                    digest.update(buffer, 0, read)
                    fileWritten += read.toLong()
                    session.bytesReceived.addAndGet(read.toLong())

                    val now = System.currentTimeMillis()
                    if (now - lastProgressNotifyMs >= PROGRESS_THROTTLE_MS) {
                        lastProgressNotifyMs = now
                        notifyProgress(session, entry.meta.fileName)
                    }
                }
                fileOut.flush()
            }

            if (session.cancelled.get() || !running.get()) {
                throw IOException("Session cancelled")
            }

            val expectedSha256 = entry.meta.sha256
            if (!expectedSha256.isNullOrEmpty()) {
                val actualHex = toLowerHex(digest.digest())
                val hashMatches = MessageDigest.isEqual(
                    actualHex.toByteArray(Charsets.US_ASCII),
                    expectedSha256.lowercase(Locale.ROOT).toByteArray(Charsets.US_ASCII)
                )
                if (!hashMatches) {
                    runCatching { partPath.deleteIfExists() }
                    sendTextResponse(output, 400, "Bad Request", "SHA-256 checksum mismatch")
                    return
                }
            }

            val finalPath = LocalSendPaths.resolveUniqueTarget(session.targetDirectory, entry.segments)
            moveOrCopyDelete(partPath, finalPath)
            moved = true
            session.activeTempPaths.remove(partPath)

            val doneCount = session.filesDone.incrementAndGet()
            notifyProgress(session, entry.meta.fileName)
            runCatching {
                listener.onFileReceived(
                    ReceivedFileEvent(
                        relativeName = entry.meta.fileName,
                        savedPath = finalPath,
                        size = fileWritten
                    )
                )
            }

            sendEmptyResponse(output, 200, "OK")

            if (doneCount >= session.files.size) {
                val cleared = synchronized(sessionLock) {
                    if (activeSession === session) {
                        activeSession = null
                        true
                    } else {
                        false
                    }
                }
                if (cleared) {
                    notifySessionFinishedOnce(session, cancelled = false, error = null)
                }
            }
        } catch (e: Exception) {
            if (!session.cancelled.get() && running.get()) {
                Log.w(TAG, "Upload failed", e)
            }
            if (!moved && tempPath != null) {
                runCatching { tempPath.deleteIfExists() }
            }
            if (session.cancelled.get()) {
                runCatching { sendTextResponse(output, 409, "Conflict", "Session cancelled") }
            } else {
                runCatching { sendTextResponse(output, 500, "Internal Server Error", e.message ?: "Upload failed") }
                val cleared = synchronized(sessionLock) {
                    if (activeSession === session) {
                        activeSession = null
                        true
                    } else {
                        false
                    }
                }
                if (cleared) {
                    session.cancelAndCleanup()
                    notifySessionFinishedOnce(session, cancelled = false, error = e)
                }
            }
        } finally {
            session.activeSockets.remove(socket)
            if (!moved && tempPath != null) {
                session.activeTempPaths.remove(tempPath)
                runCatching { tempPath.deleteIfExists() }
            }
        }
    }

    private fun handleCancel(
        remoteAddress: InetAddress,
        request: ParsedRequest,
        output: OutputStream
    ) {
        val sessionId = request.queryParams["sessionId"]
        val sessionToCancel = synchronized(sessionLock) {
            val current = activeSession
            if (current != null &&
                current.sessionId == sessionId &&
                current.senderAddress == remoteAddress
            ) {
                activeSession = null
                current
            } else {
                null
            }
        }
        if (sessionToCancel != null) {
            sessionToCancel.cancelAndCleanup()
            notifySessionFinishedOnce(sessionToCancel, cancelled = true, error = null)
        }
        sendEmptyResponse(output, 200, "OK")
    }

    @Throws(IOException::class)
    private fun ensureParentDirectory(baseDir: Path, segments: List<String>): Path {
        if (baseDir.isInAppPrivateDir()) {
            throw IOException("Refusing to write to app private directory")
        }
        var current = baseDir
        for (i in 0 until segments.size - 1) {
            current = current.resolve(segments[i])
            if (current.isInAppPrivateDir()) {
                throw IOException("Refusing to write to app private directory")
            }
        }
        if (!current.exists()) {
            current.createDirectories()
        }
        return current
    }

    @Throws(IOException::class)
    private fun moveOrCopyDelete(tempPath: Path, finalPath: Path) {
        try {
            tempPath.moveTo(finalPath)
            return
        } catch (_: Exception) {
            // Fallback for providers (e.g. SAF DocumentPath) where atomic/native move may fail.
        }
        val buffer = ByteArray(UPLOAD_BUFFER_SIZE)
        tempPath.newInputStream().use { input ->
            finalPath.newOutputStream(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE).use { out ->
                while (true) {
                    val read = input.read(buffer)
                    if (read == -1) {
                        break
                    }
                    out.write(buffer, 0, read)
                }
                out.flush()
            }
        }
        runCatching { tempPath.deleteIfExists() }
    }

    private fun notifyProgress(session: ActiveSession, currentFile: String) {
        runCatching {
            listener.onReceiveProgress(
                currentFile = currentFile,
                bytesReceived = session.bytesReceived.get(),
                totalBytes = session.totalBytes,
                filesDone = session.filesDone.get(),
                totalFiles = session.files.size
            )
        }
    }

    private fun notifySessionFinishedOnce(session: ActiveSession, cancelled: Boolean, error: Throwable?) {
        if (session.finishedNotified.compareAndSet(false, true)) {
            runCatching { listener.onSessionFinished(cancelled = cancelled, error = error) }
        }
    }

    private fun randomHex(numBytes: Int): String {
        val bytes = ByteArray(numBytes)
        secureRandom.nextBytes(bytes)
        return toLowerHex(bytes)
    }

    private fun toLowerHex(bytes: ByteArray): String {
        val chars = CharArray(bytes.size * 2)
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xFF
            chars[i * 2] = HEX_CHARS[v ushr 4]
            chars[i * 2 + 1] = HEX_CHARS[v and 0x0F]
        }
        return String(chars)
    }

    // --- Minimal HTTP/1.1 parser & response helpers ---

    private data class ParsedRequest(
        val method: String,
        val path: String,
        val queryParams: Map<String, String>,
        val headers: Map<String, String>,
        val bodyStream: InputStream
    )

    private fun parseHttpRequest(input: InputStream): ParsedRequest? {
        val requestLine = readAsciiLine(input, MAX_REQUEST_LINE_BYTES) ?: return null
        if (requestLine.isEmpty()) {
            return null
        }
        val parts = requestLine.split(' ')
        if (parts.size < 2) {
            return null
        }
        val method = parts[0].uppercase(Locale.ROOT)
        val rawTarget = parts[1]
        val questionIndex = rawTarget.indexOf('?')
        val path = if (questionIndex >= 0) rawTarget.substring(0, questionIndex) else rawTarget
        val queryString = if (questionIndex >= 0) rawTarget.substring(questionIndex + 1) else ""
        val queryParams = parseQueryParams(queryString)

        val headers = LinkedHashMap<String, String>()
        var headerCount = 0
        var totalHeaderBytes = 0
        while (true) {
            val line = readAsciiLine(input, MAX_HEADER_LINE_BYTES) ?: return null
            if (line.isEmpty()) {
                break
            }
            headerCount++
            totalHeaderBytes += line.length
            if (headerCount > MAX_HEADER_COUNT || totalHeaderBytes > MAX_TOTAL_HEADER_BYTES) {
                return null
            }
            val colon = line.indexOf(':')
            if (colon <= 0) {
                return null
            }
            val name = line.substring(0, colon).trim().lowercase(Locale.ROOT)
            val value = line.substring(colon + 1).trim()
            headers[name] = value
        }

        val transferEncoding = headers["transfer-encoding"]?.lowercase(Locale.ROOT)
        val bodyStream: InputStream = if (transferEncoding != null && transferEncoding.contains("chunked")) {
            ChunkedInputStream(input)
        } else {
            val contentLengthStr = headers["content-length"]
            val contentLength = if (contentLengthStr != null) {
                contentLengthStr.toLongOrNull()?.takeIf { it >= 0L } ?: return null
            } else {
                0L
            }
            FixedLengthInputStream(input, contentLength)
        }

        return ParsedRequest(
            method = method,
            path = path,
            queryParams = queryParams,
            headers = headers,
            bodyStream = bodyStream
        )
    }

    private fun parseQueryParams(query: String): Map<String, String> {
        if (query.isEmpty()) {
            return emptyMap()
        }
        val map = LinkedHashMap<String, String>()
        for (pair in query.split('&')) {
            if (pair.isEmpty()) {
                continue
            }
            val eq = pair.indexOf('=')
            val rawKey = if (eq >= 0) pair.substring(0, eq) else pair
            val rawVal = if (eq >= 0) pair.substring(eq + 1) else ""
            val key = runCatching { URLDecoder.decode(rawKey, "UTF-8") }.getOrDefault(rawKey)
            val value = runCatching { URLDecoder.decode(rawVal, "UTF-8") }.getOrDefault(rawVal)
            map[key] = value
        }
        return map
    }

    @Throws(IOException::class)
    private fun readAsciiLine(input: InputStream, maxLength: Int): String? {
        val out = ByteArrayOutputStream(128)
        var count = 0
        while (true) {
            val b = input.read()
            if (b == -1) {
                return if (count == 0) null else out.toString("ISO-8859-1")
            }
            if (b == '\n'.code) {
                break
            }
            if (b != '\r'.code) {
                count++
                if (count > maxLength) {
                    throw IOException("HTTP line too long")
                }
                out.write(b)
            }
        }
        return out.toString("ISO-8859-1")
    }

    private class BodyTooLargeException : IOException("Request body exceeds limit")

    @Throws(IOException::class)
    private fun readBoundedBody(input: InputStream, maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var total = 0
        while (true) {
            val read = input.read(buffer)
            if (read == -1) {
                break
            }
            total += read
            if (total > maxBytes) {
                throw BodyTooLargeException()
            }
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

    @Throws(IOException::class)
    private fun sendJsonResponse(output: OutputStream, status: Int, reason: String, json: JSONObject) {
        val body = json.toString().toByteArray(Charsets.UTF_8)
        val header = "HTTP/1.1 $status $reason\r\n" +
            "Content-Type: application/json; charset=utf-8\r\n" +
            "Content-Length: ${body.size}\r\n" +
            "Connection: close\r\n\r\n"
        output.write(header.toByteArray(Charsets.ISO_8859_1))
        output.write(body)
        output.flush()
    }

    @Throws(IOException::class)
    private fun sendTextResponse(output: OutputStream, status: Int, reason: String, message: String) {
        val body = message.toByteArray(Charsets.UTF_8)
        val header = "HTTP/1.1 $status $reason\r\n" +
            "Content-Type: text/plain; charset=utf-8\r\n" +
            "Content-Length: ${body.size}\r\n" +
            "Connection: close\r\n\r\n"
        output.write(header.toByteArray(Charsets.ISO_8859_1))
        output.write(body)
        output.flush()
    }

    @Throws(IOException::class)
    private fun sendEmptyResponse(output: OutputStream, status: Int, reason: String) {
        val header = "HTTP/1.1 $status $reason\r\n" +
            "Content-Length: 0\r\n" +
            "Connection: close\r\n\r\n"
        output.write(header.toByteArray(Charsets.ISO_8859_1))
        output.flush()
    }

    private class FixedLengthInputStream(
        private val delegate: InputStream,
        private var remaining: Long
    ) : InputStream() {
        override fun read(): Int {
            if (remaining <= 0L) {
                return -1
            }
            val b = delegate.read()
            if (b == -1) {
                throw EOFException("Unexpected EOF before Content-Length satisfied")
            }
            remaining--
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (remaining <= 0L) {
                return -1
            }
            val toRead = minOf(len.toLong(), remaining).toInt()
            val n = delegate.read(b, off, toRead)
            if (n == -1) {
                throw EOFException("Unexpected EOF before Content-Length satisfied")
            }
            remaining -= n.toLong()
            return n
        }
    }

    private class ChunkedInputStream(
        private val delegate: InputStream
    ) : InputStream() {
        private var chunkRemaining = 0L
        private var eof = false

        override fun read(): Int {
            val single = ByteArray(1)
            val n = read(single, 0, 1)
            return if (n == -1) -1 else (single[0].toInt() and 0xFF)
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (eof) {
                return -1
            }
            if (len == 0) {
                return 0
            }
            if (chunkRemaining == 0L) {
                if (!readNextChunkHeader()) {
                    eof = true
                    return -1
                }
            }
            val toRead = minOf(len.toLong(), chunkRemaining).toInt()
            val n = delegate.read(b, off, toRead)
            if (n == -1) {
                throw EOFException("Unexpected EOF inside HTTP chunk")
            }
            chunkRemaining -= n.toLong()
            if (chunkRemaining == 0L) {
                consumeCrlf()
            }
            return n
        }

        private fun readNextChunkHeader(): Boolean {
            val line = readLine() ?: throw EOFException("Unexpected EOF reading chunk size")
            val sizeToken = line.substringBefore(';').trim()
            val size = sizeToken.toLongOrNull(16) ?: throw IOException("Invalid chunk size: $sizeToken")
            if (size < 0L) {
                throw IOException("Negative chunk size")
            }
            if (size == 0L) {
                // Consume trailing headers until blank line.
                while (true) {
                    val trailer = readLine() ?: break
                    if (trailer.isEmpty()) {
                        break
                    }
                }
                return false
            }
            chunkRemaining = size
            return true
        }

        private fun consumeCrlf() {
            val first = delegate.read()
            if (first == '\r'.code) {
                val second = delegate.read()
                if (second != '\n'.code) {
                    throw IOException("Expected LF after CR in chunked encoding")
                }
            } else if (first != '\n'.code) {
                throw IOException("Expected CRLF after chunk payload")
            }
        }

        private fun readLine(): String? {
            val out = ByteArrayOutputStream(32)
            var count = 0
            while (true) {
                val b = delegate.read()
                if (b == -1) {
                    return if (count == 0) null else out.toString("ISO-8859-1")
                }
                if (b == '\n'.code) {
                    break
                }
                if (b != '\r'.code) {
                    count++
                    if (count > 256) {
                        throw IOException("Chunk header line too long")
                    }
                    out.write(b)
                }
            }
            return out.toString("ISO-8859-1")
        }
    }

    private class SessionFileEntry(
        val meta: LocalSendFileMetadata,
        val segments: List<String>,
        val token: String
    ) {
        val started = AtomicBoolean(false)
    }

    private class ActiveSession(
        val sessionId: String,
        val senderAddress: InetAddress,
        val targetDirectory: Path,
        val files: Map<String, SessionFileEntry>,
        val totalBytes: Long
    ) {
        val bytesReceived = AtomicLong(0L)
        val filesDone = AtomicInteger(0)
        val cancelled = AtomicBoolean(false)
        val finishedNotified = AtomicBoolean(false)
        val activeSockets: MutableSet<Socket> = Collections.newSetFromMap(ConcurrentHashMap())
        val activeTempPaths: MutableSet<Path> = Collections.newSetFromMap(ConcurrentHashMap())

        fun cancelAndCleanup() {
            cancelled.set(true)
            for (sock in activeSockets) {
                runCatching { sock.close() }
            }
            activeSockets.clear()
            for (temp in activeTempPaths) {
                runCatching { temp.deleteIfExists() }
            }
            activeTempPaths.clear()
        }
    }

    companion object {
        private const val TAG = "LocalSendHttpServer"
        private const val SOCKET_TIMEOUT_MS = 30_000
        private const val OFFER_DECISION_TIMEOUT_SECONDS = 60L
        private const val MAX_CONTROL_BODY_BYTES = 2 * 1024 * 1024
        private const val UPLOAD_BUFFER_SIZE = 128 * 1024
        private const val PROGRESS_THROTTLE_MS = 64L
        private const val MAX_REQUEST_LINE_BYTES = 8 * 1024
        private const val MAX_HEADER_LINE_BYTES = 8 * 1024
        private const val MAX_HEADER_COUNT = 64
        private const val MAX_TOTAL_HEADER_BYTES = 64 * 1024
        private val HEX_CHARS = "0123456789abcdef".toCharArray()
    }
}
