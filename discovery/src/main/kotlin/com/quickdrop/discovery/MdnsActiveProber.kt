package com.quickdrop.discovery

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.Log
import com.quickdrop.protocol.DiscoverySource
import com.quickdrop.protocol.EndpointInfoCodec
import com.quickdrop.protocol.MdnsWireCodec
import com.quickdrop.protocol.NearbyEndpoint
import java.net.DatagramPacket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.SocketException
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Active mDNS prober for `_FC9F5ED42C8A._tcp.local.` using an ephemeral UDP port with the
 * RFC 6762 §6.7 unicast-response bit (`QU=1`). Complements Android [android.net.nsd.NsdManager]
 * on devices/routers where passive multicast announcements or `mDNSResponder` backoff miss
 * Android Quick Share peers (e.g. Pixel / Galaxy phones on Wi-Fi power-save).
 */
class MdnsActiveProber(
    private val context: Context,
    private val onEndpointResolved: (canonicalKey: String, endpoint: NearbyEndpoint) -> Unit,
    private val onEndpointRemoved: (canonicalKey: String) -> Unit,
) {
    private val appContext = context.applicationContext
    private val running = AtomicBoolean(false)
    private val txId = AtomicInteger(1)
    private val sendExecutor = Executors.newSingleThreadScheduledExecutor()
    private val multicastAddr: InetAddress = InetAddress.getByName(MdnsWireCodec.MDNS_MULTICAST_HOST)

    @Volatile
    private var socket: MulticastSocket? = null
    private var readerThread: Thread? = null
    private var probeTask: ScheduledFuture<*>? = null
    private var probeAttempt = 0

    // Partial DNS record cache keyed by lowercase FQDN (without trailing dot)
    private val srvByInstance = ConcurrentHashMap<String, MdnsWireCodec.SrvRecord>()
    private val txtByInstance = ConcurrentHashMap<String, Map<String, ByteArray>>()
    private val addressesByHost = ConcurrentHashMap<String, MutableList<MdnsWireCodec.AddressRecord>>()
    private val knownInstances = ConcurrentHashMap.newKeySet<String>()
    private val instanceByHost = ConcurrentHashMap<String, MutableSet<String>>()

    @Volatile
    private var excludedIds: Set<String> = emptySet()

    fun start(excludedEndpointIds: Set<String>) {
        excludedIds = excludedEndpointIds
        if (!running.compareAndSet(false, true)) {
            sendBurstNow()
            return
        }
        clearCaches()
        probeAttempt = 0

        val sock = runCatching {
            MulticastSocket(0).apply {
                reuseAddress = true
                timeToLive = 255
                selectWifiNetworkInterface()?.let { iface ->
                    runCatching { networkInterface = iface }
                    Log.d(TAG, "Active mDNS prober bound to interface ${iface.name}")
                }
            }
        }.getOrElse { err ->
            Log.w(TAG, "Unable to open active mDNS probe socket", err)
            running.set(false)
            return
        }
        socket = sock

        readerThread = Thread({ receiveLoop(sock) }, "QuickDrop-MdnsProbeRx").apply {
            isDaemon = true
            start()
        }

        scheduleNextProbe(delayMs = 0L)
    }

    fun updateExcludedIds(excludedEndpointIds: Set<String>) {
        excludedIds = excludedEndpointIds
    }

    fun sendBurstNow() {
        if (!running.get()) return
        sendExecutor.execute {
            sendQueryPacket(MdnsWireCodec.encodePtrQuery(unicastResponse = true, transactionId = nextTxId()))
            // Re-query any partially resolved instances that are still missing SRV/TXT/A
            knownInstances.forEach { instance ->
                val srv = srvByInstance[instance]
                val txt = txtByInstance[instance]
                if (srv == null || txt == null) {
                    sendQueryPacket(
                        MdnsWireCodec.encodeServiceDetailQuery(instance, unicastResponse = true, transactionId = nextTxId())
                    )
                } else if (resolveBestHost(srv.target) == null) {
                    sendQueryPacket(
                        MdnsWireCodec.encodeHostAddressQuery(srv.target, unicastResponse = true, transactionId = nextTxId())
                    )
                }
            }
        }
    }

    fun stop() {
        if (!running.compareAndSet(true, false)) return
        probeTask?.cancel(false)
        probeTask = null
        val sock = socket
        socket = null
        runCatching { sock?.close() }
        readerThread?.interrupt()
        readerThread = null
        clearCaches()
    }

    private fun clearCaches() {
        srvByInstance.clear()
        txtByInstance.clear()
        addressesByHost.clear()
        knownInstances.clear()
        instanceByHost.clear()
    }

    private fun scheduleNextProbe(delayMs: Long) {
        if (!running.get()) return
        probeTask?.cancel(false)
        probeTask = runCatching {
            sendExecutor.schedule({
                if (!running.get()) return@schedule
                sendQueryPacket(MdnsWireCodec.encodePtrQuery(unicastResponse = true, transactionId = nextTxId()))
                val attempt = probeAttempt++
                val nextDelay = when (attempt) {
                    0 -> 1_000L
                    1 -> 2_000L
                    2 -> 3_000L
                    else -> 5_000L
                }
                scheduleNextProbe(nextDelay)
            }, delayMs, TimeUnit.MILLISECONDS)
        }.getOrNull()
    }

    private fun sendQueryPacket(payload: ByteArray) {
        val sock = socket ?: return
        if (sock.isClosed || !running.get()) return
        runCatching {
            val pkt = DatagramPacket(payload, payload.size, multicastAddr, MdnsWireCodec.MDNS_PORT)
            sock.send(pkt)
        }.onFailure { err ->
            if (running.get() && err !is SocketException) {
                Log.d(TAG, "Active mDNS query send error: ${err.message}")
            }
        }
    }

    private fun receiveLoop(sock: MulticastSocket) {
        val buf = ByteArray(4096)
        while (running.get() && !sock.isClosed) {
            val packet = DatagramPacket(buf, buf.size)
            try {
                sock.receive(packet)
            } catch (_: Exception) {
                if (!running.get() || sock.isClosed) break
                continue
            }
            val parsed = MdnsWireCodec.parseResponse(packet.data, packet.length) ?: continue
            handleResponse(parsed, packet.address)
        }
    }

    private fun handleResponse(response: MdnsWireCodec.MdnsResponse, senderAddress: InetAddress?) {
        val dirtyInstances = LinkedHashSet<String>()

        // 1. Address records (A / AAAA)
        for (addr in response.addressRecords) {
            val hostKey = normalizeFqdn(addr.name)
            if (addr.ttlSeconds == 0L) {
                addressesByHost[hostKey]?.removeAll { it.address == addr.address }
                continue
            }
            val list = addressesByHost.getOrPut(hostKey) { mutableListOf() }
            synchronized(list) {
                list.removeAll { it.address == addr.address }
                list.add(addr)
            }
            instanceByHost[hostKey]?.let { dirtyInstances.addAll(it) }
        }

        // 2. SRV records
        for (srv in response.srvRecords) {
            val instKey = normalizeFqdn(srv.name)
            if (!MdnsWireCodec.isQuickShareService(instKey)) continue
            if (srv.ttlSeconds == 0L) {
                srvByInstance.remove(instKey)
                knownInstances.remove(instKey)
                onEndpointRemoved(MdnsWireCodec.canonicalInstanceLabel(instKey))
                continue
            }
            knownInstances.add(instKey)
            srvByInstance[instKey] = srv
            val hostKey = normalizeFqdn(srv.target)
            instanceByHost.getOrPut(hostKey) { ConcurrentHashMap.newKeySet() }.add(instKey)
            dirtyInstances.add(instKey)
        }

        // 3. TXT records
        for (txt in response.txtRecords) {
            val instKey = normalizeFqdn(txt.name)
            if (!MdnsWireCodec.isQuickShareService(instKey)) continue
            if (txt.ttlSeconds == 0L) {
                txtByInstance.remove(instKey)
                continue
            }
            knownInstances.add(instKey)
            txtByInstance[instKey] = txt.attributes
            dirtyInstances.add(instKey)
        }

        // 4. PTR records
        for (ptr in response.ptrRecords) {
            if (!MdnsWireCodec.isQuickShareService(ptr.name)) continue
            val instKey = normalizeFqdn(ptr.target)
            if (ptr.ttlSeconds == 0L) {
                knownInstances.remove(instKey)
                srvByInstance.remove(instKey)
                txtByInstance.remove(instKey)
                onEndpointRemoved(MdnsWireCodec.canonicalInstanceLabel(instKey))
                continue
            }
            knownInstances.add(instKey)
            dirtyInstances.add(instKey)
        }

        // 5. Try to assemble complete NearbyEndpoints or request missing SRV/TXT/A records
        for (instKey in dirtyInstances) {
            val canonical = MdnsWireCodec.canonicalInstanceLabel(instKey)
            val endpointId = EndpointInfoCodec.decodeEndpointIdFromServiceName(instKey)
                ?: continue
            if (excludedIds.contains(endpointId)) continue

            val srv = srvByInstance[instKey]
            val txt = txtByInstance[instKey]
            if (srv == null || txt == null) {
                sendExecutor.execute {
                    sendQueryPacket(
                        MdnsWireCodec.encodeServiceDetailQuery(instKey, unicastResponse = true, transactionId = nextTxId())
                    )
                }
                continue
            }
            val rawN = txt.entries.firstOrNull { it.key.equals(EndpointInfoCodec.TXT_RECORD_NAME, ignoreCase = true) }?.value
            val decoded = rawN?.let { EndpointInfoCodec.decodeEndpointInfo(String(it, StandardCharsets.UTF_8)) }
            if (decoded == null || !decoded.isVisible) {
                Log.d(
                    TAG,
                    "Active probe skipped hidden/undecodable peer $instKey (hasN=${rawN != null}, visible=${decoded?.isVisible})"
                )
                onEndpointRemoved(canonical)
                continue
            }
            val bestHost = resolveBestHost(srv.target)
                ?: senderAddress?.takeIf { it is Inet4Address && !it.isLoopbackAddress }?.hostAddress
            if (bestHost == null) {
                sendExecutor.execute {
                    sendQueryPacket(
                        MdnsWireCodec.encodeHostAddressQuery(srv.target, unicastResponse = true, transactionId = nextTxId())
                    )
                }
                continue
            }
            if (srv.port <= 0) continue

            val endpoint = NearbyEndpoint(
                endpointId = endpointId,
                displayName = decoded.displayName,
                deviceType = decoded.deviceType,
                host = bestHost,
                port = srv.port,
                source = DiscoverySource.MDNS_LAN,
                lastSeenEpochMs = System.currentTimeMillis(),
            )
            Log.i(TAG, "Active mDNS probe resolved: ${endpoint.displayName} (${endpoint.deviceType}) at $bestHost:${srv.port}")
            onEndpointResolved(canonical, endpoint)
        }
    }

    private fun resolveBestHost(hostFqdn: String): String? {
        val list = addressesByHost[normalizeFqdn(hostFqdn)] ?: return null
        synchronized(list) {
            return list.firstOrNull { it.isIpv4 && !it.address.startsWith("169.254.") }?.address
                ?: list.firstOrNull { it.isIpv4 }?.address
                ?: list.firstOrNull { !it.address.startsWith("fe80:", ignoreCase = true) }?.address
                ?: list.firstOrNull()?.address
        }
    }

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

    private fun normalizeFqdn(name: String): String = name.trim().trimEnd('.').lowercase()

    private fun nextTxId(): Int = txId.getAndIncrement() and 0xFFFF

    companion object {
        private const val TAG = "MdnsActiveProber"
    }
}
