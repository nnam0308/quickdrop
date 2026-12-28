package com.quickdrop.discovery

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.Log
import com.quickdrop.protocol.EndpointInfoCodec
import com.quickdrop.protocol.MdnsWireCodec
import java.net.DatagramPacket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.SocketException
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Lightweight RFC 6762 mDNS responder for `_FC9F5ED42C8A._tcp.local.` running alongside
 * Android's [android.net.nsd.NsdManager] registration.
 *
 * On some OEM Android skins (such as Vivo/FuntouchOS, Xiaomi, and OPPO), `NsdManager.registerService`
 * can drop unsolicited announcements or fail to answer `QU=1` unicast PTR probes from stock
 * Google Quick Share / Windows Quick Share. This responder sends periodic gratuitous announcements
 * and replies directly to both multicast and unicast queries.
 */
class MdnsResponder(private val context: Context) {
    private val appContext = context.applicationContext
    private val running = AtomicBoolean(false)
    private val txExecutor = Executors.newSingleThreadScheduledExecutor()
    private val multicastAddr: InetAddress = InetAddress.getByName(MdnsWireCodec.MDNS_MULTICAST_HOST)

    @Volatile
    private var socket: MulticastSocket? = null
    private var joinedInterface: NetworkInterface? = null
    private var readerThread: Thread? = null
    private var announceTask: ScheduledFuture<*>? = null
    private var announceAttempt = 0

    @Volatile
    private var serviceName: String = ""

    @Volatile
    private var hostLabel: String = ""

    @Volatile
    private var port: Int = 0

    @Volatile
    private var txtPayload: String = ""

    fun start(
        endpointId: String,
        serviceName: String,
        port: Int,
        txtPayload: String,
    ) {
        this.serviceName = serviceName
        this.hostLabel = "quickdrop-${endpointId.lowercase()}"
        this.port = port
        this.txtPayload = txtPayload

        if (!running.compareAndSet(false, true)) {
            announceAttempt = 0
            scheduleAnnounce(0L)
            return
        }

        val wifiIface = selectWifiNetworkInterface()
        val sock = runCatching {
            MulticastSocket(null).apply {
                reuseAddress = true
                timeToLive = 255
                bind(InetSocketAddress(MdnsWireCodec.MDNS_PORT))
                if (wifiIface != null) {
                    runCatching { networkInterface = wifiIface }
                    runCatching {
                        joinGroup(InetSocketAddress(multicastAddr, MdnsWireCodec.MDNS_PORT), wifiIface)
                        joinedInterface = wifiIface
                    }.onFailure {
                        runCatching { joinGroup(multicastAddr) }
                    }
                } else {
                    runCatching { joinGroup(multicastAddr) }
                }
            }
        }.getOrElse { err ->
            Log.d(TAG, "Direct mDNS responder bind skipped (relying on NsdManager): ${err.message}")
            running.set(false)
            return
        }

        socket = sock
        announceAttempt = 0
        readerThread = Thread({ receiveLoop(sock) }, "QuickDrop-MdnsRespRx").apply {
            isDaemon = true
            start()
        }
        Log.i(TAG, "Direct mDNS responder active for $serviceName on port $port (iface=${wifiIface?.name})")
        scheduleAnnounce(0L)
    }

    fun stop() {
        if (!running.compareAndSet(true, false)) return
        announceTask?.cancel(false)
        announceTask = null

        val sock = socket
        val savedName = serviceName
        val savedHost = hostLabel
        val savedPort = port
        val savedTxt = txtPayload
        if (sock != null && !sock.isClosed && savedName.isNotEmpty() && savedPort > 0) {
            runCatching {
                val ipv4 = resolveLocalWifiIpv4()
                val goodbye = MdnsWireCodec.encodeServiceAnnouncement(
                    serviceInstanceName = savedName,
                    hostLabel = savedHost,
                    port = savedPort,
                    txtAttributes = mapOf(EndpointInfoCodec.TXT_RECORD_NAME to savedTxt),
                    ipv4Address = ipv4,
                    ttlSeconds = 0L,
                )
                txExecutor.execute {
                    runCatching {
                        sock.send(DatagramPacket(goodbye, goodbye.size, multicastAddr, MdnsWireCodec.MDNS_PORT))
                    }
                    closeSocket(sock)
                }
            }.onFailure {
                closeSocket(sock)
            }
        } else if (sock != null) {
            closeSocket(sock)
        }
        socket = null
        readerThread?.interrupt()
        readerThread = null
    }

    private fun closeSocket(sock: MulticastSocket) {
        val iface = joinedInterface
        joinedInterface = null
        if (iface != null) {
            runCatching { sock.leaveGroup(InetSocketAddress(multicastAddr, MdnsWireCodec.MDNS_PORT), iface) }
        }
        runCatching { sock.close() }
    }

    private fun scheduleAnnounce(delayMs: Long) {
        if (!running.get()) return
        announceTask?.cancel(false)
        announceTask = runCatching {
            txExecutor.schedule({
                if (!running.get()) return@schedule
                sendAnnouncementMulticast()
                val attempt = announceAttempt++
                val nextDelay = when (attempt) {
                    0 -> 1_000L
                    1 -> 2_500L
                    2 -> 5_000L
                    else -> 10_000L
                }
                scheduleAnnounce(nextDelay)
            }, delayMs, TimeUnit.MILLISECONDS)
        }.getOrNull()
    }

    private fun sendAnnouncementMulticast() {
        val sock = socket ?: return
        if (!running.get() || sock.isClosed) return
        val ipv4 = resolveLocalWifiIpv4() ?: return
        val packet = MdnsWireCodec.encodeServiceAnnouncement(
            serviceInstanceName = serviceName,
            hostLabel = hostLabel,
            port = port,
            txtAttributes = mapOf(EndpointInfoCodec.TXT_RECORD_NAME to txtPayload),
            ipv4Address = ipv4,
            ttlSeconds = 120L,
            transactionId = 0,
            answerPtr = true,
            answerSrv = true,
            answerTxt = true,
            answerAddress = true,
        )
        runCatching {
            sock.send(DatagramPacket(packet, packet.size, multicastAddr, MdnsWireCodec.MDNS_PORT))
        }.onFailure { err ->
            if (running.get() && err !is SocketException) {
                Log.d(TAG, "mDNS announcement error: ${err.message}")
            }
        }
    }

    private fun receiveLoop(sock: MulticastSocket) {
        val buf = ByteArray(2048)
        val serviceTypeClean = MdnsWireCodec.QUICK_SHARE_FQDN.trimEnd('.').lowercase()
        while (running.get() && !sock.isClosed) {
            val packet = DatagramPacket(buf, buf.size)
            try {
                sock.receive(packet)
            } catch (_: Exception) {
                if (!running.get() || sock.isClosed) break
                continue
            }
            val query = MdnsWireCodec.parseQuery(packet.data, packet.length) ?: continue
            val currentName = serviceName
            val currentHost = hostLabel
            val currentPort = port
            val currentTxt = txtPayload
            if (currentName.isEmpty() || currentPort <= 0) continue

            val instanceFqdn = "$currentName.$serviceTypeClean".lowercase()
            val hostFqdn = "$currentHost.local".lowercase()

            var wantPtr = false
            var wantSrv = false
            var wantTxt = false
            var wantAddr = false
            var replyUnicast = packet.port != MdnsWireCodec.MDNS_PORT

            for (q in query.questions) {
                val qName = q.name.trim().trimEnd('.').lowercase()
                when {
                    qName == serviceTypeClean && (q.qType == MdnsWireCodec.TYPE_PTR || q.qType == MdnsWireCodec.TYPE_ANY) -> {
                        wantPtr = true
                        if (q.unicastResponse) replyUnicast = true
                    }
                    qName == instanceFqdn -> {
                        when (q.qType) {
                            MdnsWireCodec.TYPE_SRV -> {
                                wantSrv = true
                                if (q.unicastResponse) replyUnicast = true
                            }
                            MdnsWireCodec.TYPE_TXT -> {
                                wantTxt = true
                                if (q.unicastResponse) replyUnicast = true
                            }
                            MdnsWireCodec.TYPE_ANY -> {
                                wantSrv = true
                                wantTxt = true
                                wantAddr = true
                                if (q.unicastResponse) replyUnicast = true
                            }
                        }
                    }
                    qName == hostFqdn && (
                        q.qType == MdnsWireCodec.TYPE_A ||
                            q.qType == MdnsWireCodec.TYPE_AAAA ||
                            q.qType == MdnsWireCodec.TYPE_ANY
                        ) -> {
                        wantAddr = true
                        if (q.unicastResponse) replyUnicast = true
                    }
                }
            }

            if (!wantPtr && !wantSrv && !wantTxt && !wantAddr) continue
            val ipv4 = resolveLocalWifiIpv4() ?: continue
            val response = MdnsWireCodec.encodeServiceAnnouncement(
                serviceInstanceName = currentName,
                hostLabel = currentHost,
                port = currentPort,
                txtAttributes = mapOf(EndpointInfoCodec.TXT_RECORD_NAME to currentTxt),
                ipv4Address = ipv4,
                ttlSeconds = 120L,
                transactionId = if (replyUnicast) query.transactionId else 0,
                answerPtr = wantPtr,
                answerSrv = wantSrv,
                answerTxt = wantTxt,
                answerAddress = wantAddr,
            )

            val targetAddr = if (replyUnicast) packet.address else multicastAddr
            val targetPort = if (replyUnicast) packet.port else MdnsWireCodec.MDNS_PORT
            txExecutor.execute {
                runCatching {
                    sock.send(DatagramPacket(response, response.size, targetAddr, targetPort))
                }
            }
        }
    }

    private fun resolveLocalWifiIpv4(): ByteArray? = runCatching {
        val iface = selectWifiNetworkInterface()
        if (iface != null) {
            val addr = iface.inetAddresses.toList()
                .firstOrNull { it is Inet4Address && !it.isLoopbackAddress && !it.isLinkLocalAddress }
                ?: iface.inetAddresses.toList().firstOrNull { it is Inet4Address && !it.isLoopbackAddress }
            if (addr != null) return@runCatching addr.address
        }
        NetworkInterface.getNetworkInterfaces()?.toList()
            ?.filter { it.isUp && !it.isLoopback }
            ?.flatMap { it.inetAddresses.toList() }
            ?.firstOrNull { it is Inet4Address && !it.isLoopbackAddress && !it.isLinkLocalAddress }
            ?.address
    }.getOrNull()

    private fun selectWifiNetworkInterface(): NetworkInterface? = runCatching {
        val cm = appContext.getSystemService(ConnectivityManager::class.java)
        val wifiNetwork = cm?.allNetworks?.firstOrNull { net ->
            val caps = cm.getNetworkCapabilities(net)
            caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
        }
        val ifaceName = wifiNetwork?.let { cm.getLinkProperties(it)?.interfaceName }
        if (ifaceName != null) {
            NetworkInterface.getByName(ifaceName)?.takeIf { it.isUp }
        } else {
            NetworkInterface.getNetworkInterfaces()?.toList()?.firstOrNull { iface ->
                iface.isUp && !iface.isLoopback && iface.supportsMulticast() &&
                    iface.inetAddresses.toList().any { it is Inet4Address && !it.isLoopbackAddress }
            }
        }
    }.getOrNull()

    companion object {
        private const val TAG = "MdnsResponder"
    }
}
