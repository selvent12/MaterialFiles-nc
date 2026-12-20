package me.zhanghai.android.files.nc.share

import android.content.Context
import android.net.wifi.WifiManager
import me.zhanghai.android.files.nc.net.LocalNetwork
import org.json.JSONObject
import java.io.IOException
import java.net.DatagramPacket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.SocketTimeoutException
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class LocalSendDiscovery(
    private val context: Context,
    private val selfInfoProvider: () -> LocalSendDeviceInfo,
    private val onPeersChanged: (List<LocalSendPeer>) -> Unit
) {
    private val running = AtomicBoolean(false)
    private val peers = ConcurrentHashMap<String, LocalSendPeer>()
    private val lock = Any()

    @Volatile
    private var socket: MulticastSocket? = null

    @Volatile
    private var multicastGroup: InetAddress? = null

    @Volatile
    private var multicastLock: WifiManager.MulticastLock? = null

    @Volatile
    private var receiveThread: Thread? = null

    @Volatile
    private var scheduler: ScheduledExecutorService? = null

    @Volatile
    private var lastPublishedSnapshot: List<LocalSendPeer> = emptyList()

    fun start() {
        if (!running.compareAndSet(false, true)) {
            return
        }
        peers.clear()
        lastPublishedSnapshot = emptyList()

        val group = try {
            InetAddress.getByName(LOCALSEND_MULTICAST_GROUP)
        } catch (_: Exception) {
            running.set(false)
            return
        }
        multicastGroup = group

        runCatching {
            val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            multicastLock = wifiManager?.createMulticastLock("LocalSendDiscovery")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        }

        val sock = openMulticastSocket(group)
        if (sock == null) {
            releaseMulticastLock()
            running.set(false)
            return
        }
        socket = sock

        val exec = Executors.newSingleThreadScheduledExecutor { runnable ->
            Thread(runnable, "LocalSendDiscovery-Tx").apply { isDaemon = true }
        }
        scheduler = exec

        val rxThread = Thread({ receiveLoop(sock) }, "LocalSendDiscovery-Rx").apply {
            isDaemon = true
        }
        receiveThread = rxThread
        rxThread.start()

        // Initial burst announcements + periodic refresh so active peers stay fresh.
        exec.execute { sendAnnouncement(announce = true) }
        exec.schedule({ sendAnnouncement(announce = true) }, 500L, TimeUnit.MILLISECONDS)
        exec.schedule({ sendAnnouncement(announce = true) }, 2_000L, TimeUnit.MILLISECONDS)
        exec.scheduleWithFixedDelay(
            { sendAnnouncement(announce = true) },
            REANNOUNCE_INTERVAL_MS,
            REANNOUNCE_INTERVAL_MS,
            TimeUnit.MILLISECONDS
        )
    }

    fun announceNow() {
        if (!running.get()) {
            return
        }
        val exec = scheduler ?: return
        runCatching {
            exec.execute { sendAnnouncement(announce = true) }
        }
    }

    fun stop() {
        if (!running.compareAndSet(true, false)) {
            return
        }
        val group = multicastGroup
        val sock = socket
        socket = null
        if (sock != null) {
            if (group != null) {
                @Suppress("DEPRECATION")
                runCatching { sock.leaveGroup(group) }
            }
            runCatching { sock.close() }
        }
        receiveThread?.interrupt()
        receiveThread = null
        scheduler?.shutdownNow()
        scheduler = null
        releaseMulticastLock()
        peers.clear()
        lastPublishedSnapshot = emptyList()
    }

    private fun openMulticastSocket(group: InetAddress): MulticastSocket? {
        val boundSocket = try {
            MulticastSocket(null).apply {
                reuseAddress = true
                bind(InetSocketAddress(LOCALSEND_DEFAULT_PORT))
                timeToLive = MULTICAST_TTL
                soTimeout = SOCKET_TIMEOUT_MS
            }
        } catch (_: IOException) {
            // Port 53317 may already be held by another LocalSend app on the same device;
            // fall back gracefully to an ephemeral port.
            try {
                MulticastSocket().apply {
                    reuseAddress = true
                    timeToLive = MULTICAST_TTL
                    soTimeout = SOCKET_TIMEOUT_MS
                }
            } catch (_: IOException) {
                return null
            }
        }
        @Suppress("DEPRECATION")
        runCatching { boundSocket.joinGroup(group) }
        return boundSocket
    }

    private fun receiveLoop(sock: MulticastSocket) {
        val buffer = ByteArray(MAX_UDP_PACKET_BYTES)
        while (running.get() && !sock.isClosed) {
            try {
                val packet = DatagramPacket(buffer, buffer.size)
                sock.receive(packet)
                handlePacket(packet)
            } catch (_: SocketTimeoutException) {
                // Periodic wakeup to expire stale peers.
            } catch (_: IOException) {
                if (!running.get() || sock.isClosed) {
                    break
                }
            } catch (_: Exception) {
                // Ignore malformed packets or transient errors.
            }
            expireStalePeers()
        }
    }

    private fun handlePacket(packet: DatagramPacket) {
        val senderAddress = packet.address ?: return
        if (!LocalNetwork.isLocal(senderAddress)) {
            return
        }
        val length = packet.length
        if (length <= 0 || length > MAX_UDP_PACKET_BYTES) {
            return
        }
        val payload = String(packet.data, packet.offset, length, Charsets.UTF_8)
        val json = try {
            JSONObject(payload)
        } catch (_: Exception) {
            return
        }
        val info = LocalSendDeviceInfo.fromJson(json) ?: return
        val selfInfo = selfInfoProvider()
        if (info.fingerprint == selfInfo.fingerprint) {
            return
        }

        val now = System.currentTimeMillis()
        val peer = LocalSendPeer(
            info = info,
            address = senderAddress,
            lastSeenMillis = now
        )
        val previous = peers.put(peer.key, peer)
        if (previous == null || previous.info != peer.info) {
            notifyPeersIfChanged()
        }

        if (LocalSendDeviceInfo.isAnnouncement(json)) {
            val exec = scheduler
            if (exec != null && running.get()) {
                runCatching {
                    exec.execute {
                        sendAnnouncement(announce = false)
                        if (info.port in 1..65535) {
                            LocalSendClient.registerPeerBestEffort(peer, selfInfoProvider())
                        }
                    }
                }
            }
        }
    }

    private fun sendAnnouncement(announce: Boolean) {
        if (!running.get()) {
            return
        }
        val sock = socket ?: return
        val group = multicastGroup ?: return
        if (sock.isClosed) {
            return
        }
        try {
            val bytes = selfInfoProvider().toAnnouncementJson(announce).toString().toByteArray(Charsets.UTF_8)
            val packet = DatagramPacket(bytes, bytes.size, group, LOCALSEND_DEFAULT_PORT)
            sock.send(packet)
        } catch (_: Exception) {
            // Ignore transient network errors (e.g. Wi-Fi toggling).
        }
    }

    private fun expireStalePeers() {
        val now = System.currentTimeMillis()
        var removed = false
        val iterator = peers.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (now - entry.value.lastSeenMillis > PEER_STALE_TIMEOUT_MS) {
                iterator.remove()
                removed = true
            }
        }
        if (removed) {
            notifyPeersIfChanged()
        }
    }

    private fun notifyPeersIfChanged() {
        val snapshot = synchronized(lock) {
            val current = peers.values
                .sortedWith(compareBy<LocalSendPeer>({ it.info.alias.lowercase(Locale.ROOT) }, { it.hostAddress }, { it.info.port }))
            val changed = current.size != lastPublishedSnapshot.size ||
                current.zip(lastPublishedSnapshot).any { (a, b) -> a.key != b.key || a.info != b.info }
            if (!changed) {
                return
            }
            lastPublishedSnapshot = current
            current
        }
        runCatching { onPeersChanged(snapshot) }
    }

    private fun releaseMulticastLock() {
        val ml = multicastLock
        multicastLock = null
        if (ml != null) {
            runCatching {
                if (ml.isHeld) {
                    ml.release()
                }
            }
        }
    }

    companion object {
        private const val MULTICAST_TTL = 1
        private const val SOCKET_TIMEOUT_MS = 1_000
        private const val MAX_UDP_PACKET_BYTES = 64 * 1024
        private const val PEER_STALE_TIMEOUT_MS = 30_000L
        private const val REANNOUNCE_INTERVAL_MS = 10_000L
    }
}
