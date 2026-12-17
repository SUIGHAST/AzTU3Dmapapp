package com.aztu.campusmap.wifi

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import com.aztu.campusmap.model.PeerDevice
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Eyni Wi-Fi şəbəkəsində olan digər AZTU Xəritə cihazlarını tapır,
 * mövqelərini mübadilə edir və siyahını canlı yeniləyir.
 *
 * İki paralel kanal işlədir:
 * 1) UDP Broadcast + Unicast (45454 portu)
 * 2) Android NSD / mDNS (_aztumap._tcp.) + TCP fallback
 */
class WifiPeerManager(
    context: Context,
    private val prefs: DevicePrefs,
    private val onPeersChanged: (List<PeerDevice>) -> Unit,
    private val onStatusChanged: (WifiRadarStatus) -> Unit,
    private val onPingReceived: (PingEvent) -> Unit
) {
    data class WifiRadarStatus(
        val enabled: Boolean,
        val wifiConnected: Boolean,
        val localIp: String?,
        val peerCount: Int
    )

    data class PingEvent(
        val sender: PeerDevice,
        val message: String,
        val receivedAtMs: Long
    )

    companion object {
        private const val UDP_PORT = 45454
        private const val SERVICE_TYPE = "_aztumap._tcp."
        private const val PEER_TIMEOUT_MS = 30_000L
        private const val BROADCAST_INTERVAL_MS = 2_500L
    }

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val nsdManager = appContext.getSystemService(Context.NSD_SERVICE) as NsdManager
    private val wifiManager = appContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
    private val connectivityManager =
        appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    private val myDeviceId = prefs.getDeviceId()
    private val peers = ConcurrentHashMap<String, PeerDevice>()
    private val knownTargets = ConcurrentHashMap<String, Int>() // IP -> TCP port (0 = UDP only)
    private val recentPingTimestamps = ConcurrentHashMap<String, Long>()
    private val resolveQueue = ConcurrentLinkedQueue<NsdServiceInfo>()
    private val isResolving = AtomicBoolean(false)
    private val running = AtomicBoolean(false)

    @Volatile private var myLat: Double? = null
    @Volatile private var myLng: Double? = null
    @Volatile private var myBuildingId: Int? = null
    @Volatile private var myBuildingName: String? = null

    private var multicastLock: WifiManager.MulticastLock? = null
    private var udpSocket: DatagramSocket? = null
    private var tcpServerSocket: ServerSocket? = null
    private var scheduler: ScheduledExecutorService? = null
    private var udpListenThread: Thread? = null
    private var tcpListenThread: Thread? = null

    private var registrationListener: NsdManager.RegistrationListener? = null
    private var discoveryListener: NsdManager.DiscoveryListener? = null
    private var registeredServiceName: String? = null

    fun start() {
        if (running.getAndSet(true)) return

        acquireMulticastLock()
        startUdpListener()
        startTcpServerAndNsd()

        scheduler = Executors.newSingleThreadScheduledExecutor().apply {
            scheduleAtFixedRate({
                if (running.get()) {
                    broadcastPresence()
                    pruneStalePeers()
                    notifyStatus()
                }
            }, 400L, BROADCAST_INTERVAL_MS, TimeUnit.MILLISECONDS)
        }
        notifyStatus()
    }

    fun stop() {
        if (!running.getAndSet(false)) return

        scheduler?.shutdownNow()
        scheduler = null

        stopNsd()
        try { udpSocket?.close() } catch (_: Exception) {}
        udpSocket = null
        try { tcpServerSocket?.close() } catch (_: Exception) {}
        tcpServerSocket = null

        udpListenThread?.interrupt()
        udpListenThread = null
        tcpListenThread?.interrupt()
        tcpListenThread = null

        releaseMulticastLock()
        peers.clear()
        knownTargets.clear()
        resolveQueue.clear()
        isResolving.set(false)

        notifyPeers()
        notifyStatus()
    }

    fun updateSelfLocation(lat: Double, lng: Double, buildingId: Int?, buildingName: String?) {
        val buildingChanged = (myBuildingId != buildingId)
        myLat = lat
        myLng = lng
        myBuildingId = buildingId
        myBuildingName = buildingName

        if (running.get() && buildingChanged) {
            scheduler?.execute { broadcastPresence() }
        }
    }

    fun refreshAliases() {
        var changed = false
        for ((id, peer) in peers) {
            val newAlias = prefs.getAlias(id)
            if (peer.customAlias != newAlias) {
                peers[id] = peer.copy(customAlias = newAlias)
                changed = true
            }
        }
        if (changed) notifyPeers()
    }

    fun getCurrentPeers(): List<PeerDevice> {
        return peers.values.sortedBy { it.displayName.lowercase() }
    }

    fun getLocalIpAddress(): String? {
        return try {
            val ifaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            for (iface in ifaces) {
                if (!iface.isUp || iface.isLoopback) continue
                for (addr in iface.inetAddresses.toList()) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        return addr.hostAddress
                    }
                }
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    fun addManualPeerIp(ip: String) {
        val clean = ip.trim()
        if (clean.isEmpty()) return
        knownTargets.putIfAbsent(clean, 0)
        if (running.get()) {
            scheduler?.execute { broadcastPresence() }
        }
    }

    /**
     * Seçilmiş cihaza (və ya targetDeviceId == null olduqda hamıya)
     * "Mən burdayam!" bildirişi və cari GPS mövqeyi göndərir.
     */
    fun sendHerePing(targetDeviceId: String? = null, message: String = "Mən burdayam!"): Boolean {
        if (!running.get() || !isWifiConnected()) return false
        val lat = myLat ?: return false
        val lng = myLng ?: return false

        val payload = buildJsonPayload(
            type = "ping",
            lat = lat,
            lng = lng,
            targetId = targetDeviceId ?: "ALL",
            message = message
        )
        val specificIp = if (targetDeviceId != null) peers[targetDeviceId]?.ipAddress else null

        Thread({
            sendPayload(payload, onlyIp = specificIp)
        }, "AzTU-Ping-Sender").start()
        return true
    }

    // ── Wi-Fi vəziyyəti ──────────────────────────────────────────────

    private fun isWifiConnected(): Boolean {
        val network = connectivityManager.activeNetwork ?: return false
        val caps = connectivityManager.getNetworkCapabilities(network) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
    }

    private fun acquireMulticastLock() {
        try {
            if (multicastLock == null) {
                multicastLock = wifiManager.createMulticastLock("aztu_map_multicast").apply {
                    setReferenceCounted(false)
                }
            }
            if (multicastLock?.isHeld == false) {
                multicastLock?.acquire()
            }
        } catch (_: Exception) {}
    }

    private fun releaseMulticastLock() {
        try {
            if (multicastLock?.isHeld == true) {
                multicastLock?.release()
            }
        } catch (_: Exception) {}
    }

    // ── UDP Dinləmə və Yayım ─────────────────────────────────────────

    private fun startUdpListener() {
        udpListenThread = Thread({
            try {
                val socket = DatagramSocket(null).apply {
                    reuseAddress = true
                    broadcast = true
                    bind(InetSocketAddress(UDP_PORT))
                }
                udpSocket = socket
                val buf = ByteArray(2048)
                while (running.get() && !socket.isClosed) {
                    val packet = DatagramPacket(buf, buf.size)
                    socket.receive(packet)
                    val msg = String(packet.data, 0, packet.length, Charsets.UTF_8)
                    val senderIp = packet.address?.hostAddress ?: ""
                    handleIncomingPayload(msg, senderIp)
                }
            } catch (_: Exception) {
                // Dayandırıldıqda normaldır
            }
        }, "AzTU-UDP-Listener").apply { isDaemon = true; start() }
    }

    private fun startTcpServerAndNsd() {
        try {
            val server = ServerSocket(0)
            tcpServerSocket = server
            val tcpPort = server.localPort

            tcpListenThread = Thread({
                while (running.get() && !server.isClosed) {
                    try {
                        val client = server.accept()
                        client.soTimeout = 2000
                        val senderIp = client.inetAddress?.hostAddress ?: ""
                        BufferedReader(InputStreamReader(client.getInputStream())).use { reader ->
                            val line = reader.readLine()
                            if (!line.isNullOrBlank()) {
                                handleIncomingPayload(line, senderIp)
                            }
                        }
                        client.close()
                    } catch (_: Exception) {}
                }
            }, "AzTU-TCP-Listener").apply { isDaemon = true; start() }

            registerNsdService(tcpPort)
            startNsdDiscovery()
        } catch (_: Exception) {}
    }

    private fun broadcastPresence() {
        if (!isWifiConnected()) return
        val lat = myLat ?: return
        val lng = myLng ?: return
        val payload = buildJsonPayload(type = "presence", lat = lat, lng = lng)
        sendPayload(payload, onlyIp = null)
    }

    private fun buildJsonPayload(
        type: String,
        lat: Double,
        lng: Double,
        targetId: String? = null,
        message: String? = null
    ): String {
        val tcpPort = tcpServerSocket?.localPort ?: 0
        return JSONObject().apply {
            put("type", type)
            put("id", myDeviceId)
            put("name", prefs.getMyName())
            put("lat", lat)
            put("lng", lng)
            if (myBuildingId != null) put("bid", myBuildingId)
            if (myBuildingName != null) put("bname", myBuildingName)
            put("tport", tcpPort)
            if (targetId != null) put("targetId", targetId)
            if (message != null) put("msg", message)
        }.toString()
    }

    private fun sendPayload(payload: String, onlyIp: String?) {
        val bytes = payload.toByteArray(Charsets.UTF_8)
        val socket = udpSocket ?: return
        val myIp = getLocalIpAddress()

        if (onlyIp != null && onlyIp.isNotBlank()) {
            val port = knownTargets[onlyIp] ?: 0
            sendDirectToIp(socket, bytes, payload, onlyIp, port)
            return
        }

        // 1) Broadcast ünvanları (subnet + global)
        val broadcastTargets = LinkedHashSet<InetAddress>()
        try {
            val ifaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            for (iface in ifaces) {
                if (!iface.isUp || iface.isLoopback) continue
                for (ia in iface.interfaceAddresses) {
                    ia.broadcast?.let { broadcastTargets.add(it) }
                }
            }
            broadcastTargets.add(InetAddress.getByName("255.255.255.255"))
        } catch (_: Exception) {}

        for (addr in broadcastTargets) {
            try {
                socket.send(DatagramPacket(bytes, bytes.size, addr, UDP_PORT))
            } catch (_: Exception) {}
        }

        // 2) Bilinən (NSD / əl ilə əlavə edilmiş) cihazlara birbaşa unicast
        for ((ip, peerTcpPort) in knownTargets) {
            if (ip == myIp) continue
            sendDirectToIp(socket, bytes, payload, ip, peerTcpPort)
        }
    }

    private fun sendDirectToIp(
        socket: DatagramSocket,
        bytes: ByteArray,
        payload: String,
        ip: String,
        peerTcpPort: Int
    ) {
        try {
            val addr = InetAddress.getByName(ip)
            socket.send(DatagramPacket(bytes, bytes.size, addr, UDP_PORT))
        } catch (_: Exception) {}

        if (peerTcpPort > 0) {
            try {
                Socket().use { s ->
                    s.connect(InetSocketAddress(ip, peerTcpPort), 800)
                    s.getOutputStream().write((payload + "\n").toByteArray(Charsets.UTF_8))
                    s.getOutputStream().flush()
                }
            } catch (_: Exception) {}
        }
    }

    private fun handleIncomingPayload(raw: String, senderIp: String) {
        try {
            val json = JSONObject(raw)
            val id = json.optString("id", "")
            if (id.isBlank() || id == myDeviceId) return

            val type = json.optString("type", "presence")
            val name = json.optString("name", "Cihaz").ifBlank { "Cihaz" }
            if (!json.has("lat") || !json.has("lng")) return
            val lat = json.getDouble("lat")
            val lng = json.getDouble("lng")
            val bid = if (json.has("bid")) json.optInt("bid") else null
            val bname = json.optString("bname", "").ifBlank { null }
            val tport = json.optInt("tport", 0)

            if (senderIp.isNotBlank()) {
                knownTargets[senderIp] = tport
            }

            val now = System.currentTimeMillis()
            val peer = PeerDevice(
                deviceId = id,
                broadcastName = name,
                customAlias = prefs.getAlias(id),
                lat = lat,
                lng = lng,
                buildingId = bid,
                buildingName = bname,
                ipAddress = senderIp,
                lastSeenMs = now
            )
            peers[id] = peer
            notifyPeers()
            notifyStatus()

            if (type == "ping") {
                val targetId = json.optString("targetId", "ALL")
                if (targetId == "ALL" || targetId == myDeviceId) {
                    val lastPing = recentPingTimestamps[id] ?: 0L
                    if (now - lastPing > 2_000L) {
                        recentPingTimestamps[id] = now
                        val msg = json.optString("msg", "Mən burdayam!").ifBlank { "Mən burdayam!" }
                        val event = PingEvent(peer, msg, now)
                        mainHandler.post { onPingReceived(event) }
                    }
                }
            }
        } catch (_: Exception) {}
    }

    private fun pruneStalePeers() {
        val now = System.currentTimeMillis()
        var removed = false
        val iter = peers.entries.iterator()
        while (iter.hasNext()) {
            val entry = iter.next()
            if (now - entry.value.lastSeenMs > PEER_TIMEOUT_MS) {
                iter.remove()
                removed = true
            }
        }
        if (removed) notifyPeers()
    }

    // ── NSD / mDNS ───────────────────────────────────────────────────

    private fun registerNsdService(port: Int) {
        val serviceName = "AZTUMap-$myDeviceId"
        registeredServiceName = serviceName
        val info = NsdServiceInfo().apply {
            this.serviceName = serviceName
            this.serviceType = SERVICE_TYPE
            this.port = port
        }

        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(serviceInfo: NsdServiceInfo) {
                registeredServiceName = serviceInfo.serviceName
            }
            override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
            override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) {}
            override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
        }
        registrationListener = listener
        try {
            nsdManager.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
        } catch (_: Exception) {}
    }

    private fun startNsdDiscovery() {
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) {}
            override fun onServiceFound(service: NsdServiceInfo) {
                if (!service.serviceType.contains("_aztumap")) return
                if (service.serviceName == registeredServiceName) return
                resolveQueue.add(service)
                processNextResolve()
            }
            override fun onServiceLost(service: NsdServiceInfo) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
        }
        discoveryListener = listener
        try {
            nsdManager.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
        } catch (_: Exception) {}
    }

    private fun processNextResolve() {
        if (!running.get()) return
        if (!isResolving.compareAndSet(false, true)) return

        val next = resolveQueue.poll()
        if (next == null) {
            isResolving.set(false)
            return
        }

        try {
            @Suppress("DEPRECATION")
            nsdManager.resolveService(next, object : NsdManager.ResolveListener {
                override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                    isResolving.set(false)
                    processNextResolve()
                }

                override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                    @Suppress("DEPRECATION")
                    val hostIp = serviceInfo.host?.hostAddress
                    if (!hostIp.isNullOrBlank()) {
                        knownTargets[hostIp] = serviceInfo.port
                        scheduler?.execute { broadcastPresence() }
                    }
                    isResolving.set(false)
                    processNextResolve()
                }
            })
        } catch (_: Exception) {
            isResolving.set(false)
        }
    }

    private fun stopNsd() {
        discoveryListener?.let {
            try { nsdManager.stopServiceDiscovery(it) } catch (_: Exception) {}
        }
        discoveryListener = null

        registrationListener?.let {
            try { nsdManager.unregisterService(it) } catch (_: Exception) {}
        }
        registrationListener = null
    }

    // ── Bildirişlər ──────────────────────────────────────────────────

    private fun notifyPeers() {
        val list = getCurrentPeers()
        mainHandler.post { onPeersChanged(list) }
    }

    private fun notifyStatus() {
        val status = WifiRadarStatus(
            enabled = running.get(),
            wifiConnected = isWifiConnected(),
            localIp = getLocalIpAddress(),
            peerCount = peers.size
        )
        mainHandler.post { onStatusChanged(status) }
    }
}
