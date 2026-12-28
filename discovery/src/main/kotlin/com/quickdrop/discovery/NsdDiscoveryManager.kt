package com.quickdrop.discovery

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.util.Log
import com.quickdrop.protocol.DeviceType
import com.quickdrop.protocol.DiscoverySource
import com.quickdrop.protocol.EndpointInfoCodec
import com.quickdrop.protocol.MdnsWireCodec
import com.quickdrop.protocol.NearbyEndpoint
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.net.Inet4Address
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * mDNS discovery and advertisement for Quick Share service `_FC9F5ED42C8A._tcp.` using
 * platform [NsdManager] (zero GMS dependencies).
 */
class NsdDiscoveryManager(private val context: Context) {
    private val appContext = context.applicationContext
    private val nsdManager: NsdManager? = appContext.getSystemService(NsdManager::class.java)
    private val wifiManager: WifiManager? = appContext.getSystemService(WifiManager::class.java)
    private val resolveExecutor = Executors.newSingleThreadScheduledExecutor()

    private val multicastLock: WifiManager.MulticastLock? by lazy {
        runCatching {
            wifiManager?.createMulticastLock("quickdrop_mdns")?.apply {
                setReferenceCounted(false)
            }
        }.getOrNull()
    }
    private val lockSync = Any()
    private var discoveryWantsMulticast = false
    private var advertisingWantsMulticast = false

    private val _discoveredEndpoints = MutableStateFlow<List<NearbyEndpoint>>(emptyList())
    val discoveredEndpoints: StateFlow<List<NearbyEndpoint>> = _discoveredEndpoints.asStateFlow()

    private val _isDiscovering = MutableStateFlow(false)
    val isDiscovering: StateFlow<Boolean> = _isDiscovering.asStateFlow()

    private val _isAdvertising = MutableStateFlow(false)
    val isAdvertising: StateFlow<Boolean> = _isAdvertising.asStateFlow()

    private val excludedEndpointIds = ConcurrentHashMap.newKeySet<String>()
    private var registrationListener: NsdManager.RegistrationListener? = null

    private val discoverySync = Any()
    private var discoveryListener: NsdManager.DiscoveryListener? = null
    private var isStoppingDiscovery = false
    private var pendingStartAfterStop = false

    private val serviceCallbacks = ConcurrentHashMap<String, NsdManager.ServiceInfoCallback>()
    private val endpointsByKey = ConcurrentHashMap<String, NearbyEndpoint>()

    private val mdnsResponder = MdnsResponder(appContext)

    private val activeProber = MdnsActiveProber(
        context = appContext,
        onEndpointResolved = { canonicalKey, endpoint ->
            if (!excludedEndpointIds.contains(endpoint.endpointId)) {
                endpointsByKey[canonicalKey] = endpoint
                publishEndpoints()
            }
        },
        onEndpointRemoved = { canonicalKey ->
            if (endpointsByKey.remove(canonicalKey) != null) {
                publishEndpoints()
            }
        },
    )

    // Serialized resolve queue for Android 13 and below (API < 34) to prevent FAILURE_ALREADY_ACTIVE
    private data class PendingResolve(val service: NsdServiceInfo, val attempts: Int = 0)
    private val resolveQueueLock = Any()
    private val pendingResolves = ArrayDeque<PendingResolve>()
    private val queuedServiceNames = HashSet<String>()
    private var isResolving = false
    private var discoverySessionId = 0L

    fun startAdvertising(
        endpointId: String,
        displayName: String,
        port: Int,
        deviceType: DeviceType = DeviceType.PHONE,
        visible: Boolean = true,
    ) {
        val manager = nsdManager ?: return
        stopAdvertising()
        excludedEndpointIds.add(endpointId)
        updateMulticastLock(advertising = true)

        val serviceName = EndpointInfoCodec.encodeServiceName(endpointId)
        val txtPayload = EndpointInfoCodec.encodeEndpointInfo(displayName, deviceType, visible)
        mdnsResponder.start(
            endpointId = endpointId,
            serviceName = serviceName,
            port = port,
            txtPayload = txtPayload,
        )
        val info = NsdServiceInfo().apply {
            this.serviceName = serviceName
            this.serviceType = EndpointInfoCodec.MDNS_SERVICE_TYPE_NO_TRAILING_DOT
            this.port = port
            setAttribute(EndpointInfoCodec.TXT_RECORD_NAME, txtPayload)
        }

        val listener = object : NsdManager.RegistrationListener {
            override fun onRegistrationFailed(serviceInfo: NsdServiceInfo?, errorCode: Int) {
                Log.w(TAG, "mDNS registration failed: $errorCode")
                _isAdvertising.value = false
                updateMulticastLock(advertising = false)
            }

            override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo?, errorCode: Int) {
                Log.w(TAG, "mDNS unregistration failed: $errorCode")
            }

            override fun onServiceRegistered(serviceInfo: NsdServiceInfo?) {
                Log.i(TAG, "mDNS registered: ${serviceInfo?.serviceName}")
                _isAdvertising.value = true
            }

            override fun onServiceUnregistered(serviceInfo: NsdServiceInfo?) {
                _isAdvertising.value = false
                updateMulticastLock(advertising = false)
            }
        }
        registrationListener = listener
        runCatching {
            manager.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
        }.onFailure {
            Log.w(TAG, "registerService error", it)
            _isAdvertising.value = false
            updateMulticastLock(advertising = false)
        }
    }

    fun stopAdvertising() {
        mdnsResponder.stop()
        val listener = registrationListener
        registrationListener = null
        if (listener != null) {
            runCatching { nsdManager?.unregisterService(listener) }
        }
        _isAdvertising.value = false
        updateMulticastLock(advertising = false)
    }

    fun startDiscovery(
        excludeEndpointId: String? = null,
        additionalExcludedIds: Set<String> = emptySet(),
    ) {
        val manager = nsdManager ?: return
        if (excludeEndpointId != null) excludedEndpointIds.add(excludeEndpointId)
        additionalExcludedIds.filter { it.isNotBlank() }.forEach { excludedEndpointIds.add(it) }
        activeProber.updateExcludedIds(excludedEndpointIds)

        synchronized(discoverySync) {
            if (discoveryListener != null || isStoppingDiscovery) {
                pendingStartAfterStop = true
                if (!isStoppingDiscovery) {
                    stopDiscoveryInternal(manager, clearPendingStart = false)
                }
                return
            }
            beginDiscoveryInternal(manager)
        }
    }

    /**
     * Re-triggers an mDNS scan without clearing already-discovered endpoints so new Android peers
     * that turned on Quick Share or woke up via BLE are resolved cleanly.
     */
    fun restartDiscovery(
        excludeEndpointId: String? = null,
        additionalExcludedIds: Set<String> = emptySet(),
    ) {
        startDiscovery(excludeEndpointId, additionalExcludedIds)
    }

    /**
     * Fires an immediate RFC 6762 §6.7 unicast-reply mDNS probe burst without tearing down
     * the OS NsdManager session (ideal when a BLE `0xFEF3` beacon arrives).
     */
    fun sendActiveProbe() {
        activeProber.updateExcludedIds(excludedEndpointIds)
        activeProber.sendBurstNow()
    }

    fun stopDiscovery() {
        val manager = nsdManager ?: return
        synchronized(discoverySync) {
            stopDiscoveryInternal(manager, clearPendingStart = true)
        }
    }

    private fun stopDiscoveryInternal(manager: NsdManager, clearPendingStart: Boolean) {
        if (clearPendingStart) {
            pendingStartAfterStop = false
        }
        val listener = discoveryListener
        discoveryListener = null
        discoverySessionId++
        clearResolveQueue()
        unregisterAllServiceCallbacks(manager)

        if (listener != null) {
            isStoppingDiscovery = true
            val stopped = runCatching { manager.stopServiceDiscovery(listener) }.isSuccess
            if (!stopped) {
                isStoppingDiscovery = false
                if (!clearPendingStart && pendingStartAfterStop) {
                    pendingStartAfterStop = false
                    beginDiscoveryInternal(manager)
                    return
                }
            } else {
                // Safety fallback if a vendor ROM fails to invoke onDiscoveryStopped/onStopDiscoveryFailed
                val expectedSession = discoverySessionId
                resolveExecutor.schedule({
                    synchronized(discoverySync) {
                        if (isStoppingDiscovery && discoverySessionId == expectedSession) {
                            isStoppingDiscovery = false
                            if (pendingStartAfterStop) {
                                pendingStartAfterStop = false
                                beginDiscoveryInternal(manager)
                            }
                        }
                    }
                }, 600L, TimeUnit.MILLISECONDS)
            }
        } else {
            isStoppingDiscovery = false
        }
        if (clearPendingStart) {
            activeProber.stop()
            _isDiscovering.value = false
            updateMulticastLock(discovery = false)
        }
    }

    private fun beginDiscoveryInternal(manager: NsdManager) {
        val sessionId = ++discoverySessionId
        updateMulticastLock(discovery = true)
        activeProber.start(excludedEndpointIds)

        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String?) {
                _isDiscovering.value = true
            }

            override fun onServiceFound(service: NsdServiceInfo) {
                val id = EndpointInfoCodec.decodeEndpointIdFromServiceName(service.serviceName)
                if (id != null && excludedEndpointIds.contains(id)) return
                Log.d(TAG, "mDNS service found: ${service.serviceName}")
                resolveService(manager, service, sessionId)
            }

            override fun onServiceLost(service: NsdServiceInfo) {
                endpointsByKey.remove(MdnsWireCodec.canonicalInstanceLabel(service.serviceName))
                unregisterCallbackIfPresent(manager, service.serviceName)
                publishEndpoints()
            }

            override fun onDiscoveryStopped(serviceType: String?) {
                onDiscoveryTerminated(manager, this)
            }

            override fun onStartDiscoveryFailed(serviceType: String?, errorCode: Int) {
                Log.w(TAG, "mDNS startDiscovery failed: $errorCode")
                synchronized(discoverySync) {
                    if (discoveryListener === this) {
                        discoveryListener = null
                    }
                    isStoppingDiscovery = false
                    pendingStartAfterStop = false
                }
                _isDiscovering.value = false
                updateMulticastLock(discovery = false)
            }

            override fun onStopDiscoveryFailed(serviceType: String?, errorCode: Int) {
                Log.w(TAG, "mDNS stopDiscovery failed: $errorCode")
                onDiscoveryTerminated(manager, this)
            }
        }
        discoveryListener = listener
        runCatching {
            manager.discoverServices(
                EndpointInfoCodec.MDNS_SERVICE_TYPE_NO_TRAILING_DOT,
                NsdManager.PROTOCOL_DNS_SD,
                listener,
            )
        }.onFailure {
            Log.w(TAG, "discoverServices error", it)
            synchronized(discoverySync) {
                if (discoveryListener === listener) {
                    discoveryListener = null
                }
                pendingStartAfterStop = false
            }
            _isDiscovering.value = false
            updateMulticastLock(discovery = false)
        }
    }

    private fun onDiscoveryTerminated(manager: NsdManager, listener: NsdManager.DiscoveryListener) {
        synchronized(discoverySync) {
            if (discoveryListener === listener) {
                discoveryListener = null
            }
            isStoppingDiscovery = false
            if (pendingStartAfterStop) {
                pendingStartAfterStop = false
                beginDiscoveryInternal(manager)
                return
            }
        }
        _isDiscovering.value = false
        updateMulticastLock(discovery = false)
    }

    fun clearDiscovered() {
        endpointsByKey.clear()
        _discoveredEndpoints.value = emptyList()
    }

    private fun resolveService(manager: NsdManager, service: NsdServiceInfo, sessionId: Long) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            if (serviceCallbacks.containsKey(service.serviceName)) return
            val callback = object : NsdManager.ServiceInfoCallback {
                override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) {
                    Log.w(TAG, "ServiceInfoCallback registration failed (${service.serviceName}): $errorCode")
                    serviceCallbacks.remove(service.serviceName)
                }

                override fun onServiceUpdated(serviceInfo: NsdServiceInfo) {
                    handleResolved(serviceInfo)
                }

                override fun onServiceLost() {
                    endpointsByKey.remove(MdnsWireCodec.canonicalInstanceLabel(service.serviceName))
                    publishEndpoints()
                }

                override fun onServiceInfoCallbackUnregistered() {
                    serviceCallbacks.remove(service.serviceName)
                }
            }
            serviceCallbacks[service.serviceName] = callback
            runCatching {
                manager.registerServiceInfoCallback(service, resolveExecutor, callback)
            }.onFailure {
                serviceCallbacks.remove(service.serviceName)
            }
        } else {
            enqueueLegacyResolve(manager, PendingResolve(service, attempts = 0), sessionId)
        }
    }

    private fun enqueueLegacyResolve(manager: NsdManager, item: PendingResolve, sessionId: Long) {
        synchronized(resolveQueueLock) {
            if (sessionId != discoverySessionId) return
            if (!queuedServiceNames.add(item.service.serviceName)) return
            pendingResolves.addLast(item)
            if (!isResolving) {
                pumpLegacyResolveLocked(manager, sessionId)
            }
        }
    }

    private fun clearResolveQueue() {
        synchronized(resolveQueueLock) {
            pendingResolves.clear()
            queuedServiceNames.clear()
            isResolving = false
        }
    }

    @Suppress("DEPRECATION")
    private fun pumpLegacyResolveLocked(manager: NsdManager, sessionId: Long) {
        if (sessionId != discoverySessionId) {
            isResolving = false
            return
        }
        val next = pendingResolves.removeFirstOrNull()
        if (next == null) {
            isResolving = false
            return
        }
        queuedServiceNames.remove(next.service.serviceName)
        isResolving = true
        resolveExecutor.execute {
            if (sessionId != discoverySessionId) {
                synchronized(resolveQueueLock) { isResolving = false }
                return@execute
            }
            val started = runCatching {
                manager.resolveService(
                    next.service,
                    object : NsdManager.ResolveListener {
                        override fun onResolveFailed(serviceInfo: NsdServiceInfo?, errorCode: Int) {
                            Log.d(TAG, "Legacy resolve failed (${next.service.serviceName}): $errorCode")
                            val shouldRetry = errorCode == NsdManager.FAILURE_ALREADY_ACTIVE && next.attempts < 3
                            if (shouldRetry) {
                                resolveExecutor.schedule({
                                    synchronized(resolveQueueLock) {
                                        if (sessionId == discoverySessionId &&
                                            queuedServiceNames.add(next.service.serviceName)
                                        ) {
                                            pendingResolves.addLast(next.copy(attempts = next.attempts + 1))
                                        }
                                        if (!isResolving) {
                                            pumpLegacyResolveLocked(manager, sessionId)
                                        }
                                    }
                                }, 250L, TimeUnit.MILLISECONDS)
                            }
                            synchronized(resolveQueueLock) {
                                pumpLegacyResolveLocked(manager, sessionId)
                            }
                        }

                        override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                            handleResolved(serviceInfo)
                            synchronized(resolveQueueLock) {
                                pumpLegacyResolveLocked(manager, sessionId)
                            }
                        }
                    },
                )
            }.isSuccess
            if (!started) {
                synchronized(resolveQueueLock) {
                    pumpLegacyResolveLocked(manager, sessionId)
                }
            }
        }
    }

    private fun handleResolved(info: NsdServiceInfo) {
        val hostAddress = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val candidates = info.hostAddresses.filter { !it.isLoopbackAddress }
            candidates.firstOrNull { it is Inet4Address && !it.isLinkLocalAddress }?.hostAddress
                ?: candidates.firstOrNull { it is Inet4Address }?.hostAddress
                ?: candidates.firstOrNull { !it.isLinkLocalAddress }?.hostAddress
                ?: candidates.firstOrNull()?.hostAddress
        } else {
            @Suppress("DEPRECATION")
            info.host?.hostAddress
        } ?: return
        val port = info.port
        if (port <= 0) return

        val endpointId = EndpointInfoCodec.decodeEndpointIdFromServiceName(info.serviceName)
            ?: info.serviceName.take(4)
        if (excludedEndpointIds.contains(endpointId)) return

        val rawN = info.attributes.entries
            .firstOrNull { it.key.equals(EndpointInfoCodec.TXT_RECORD_NAME, ignoreCase = true) }
            ?.value
        val decoded = rawN?.let { EndpointInfoCodec.decodeEndpointInfo(String(it, StandardCharsets.UTF_8)) }
        val key = MdnsWireCodec.canonicalInstanceLabel(info.serviceName)
        if (decoded == null || !decoded.isVisible) {
            Log.d(
                TAG,
                "Skipping hidden/undecodable mDNS service: ${info.serviceName} " +
                    "(hasN=${rawN != null}, len=${rawN?.size ?: 0}, visible=${decoded?.isVisible})"
            )
            if (endpointsByKey.remove(key) != null) {
                publishEndpoints()
            }
            return
        }

        val endpoint = NearbyEndpoint(
            endpointId = endpointId,
            displayName = decoded.displayName,
            deviceType = decoded.deviceType,
            host = hostAddress,
            port = port,
            source = DiscoverySource.MDNS_LAN,
            lastSeenEpochMs = System.currentTimeMillis(),
        )
        Log.i(TAG, "Resolved Quick Share peer: ${endpoint.displayName} (${endpoint.deviceType}) at $hostAddress:$port")
        endpointsByKey[key] = endpoint
        publishEndpoints()
    }

    private fun unregisterCallbackIfPresent(manager: NsdManager, serviceName: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            serviceCallbacks.remove(serviceName)?.let { cb ->
                runCatching { manager.unregisterServiceInfoCallback(cb) }
            }
        }
    }

    private fun unregisterAllServiceCallbacks(manager: NsdManager) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            serviceCallbacks.values.forEach { cb ->
                runCatching { manager.unregisterServiceInfoCallback(cb) }
            }
        }
        serviceCallbacks.clear()
    }

    private fun updateMulticastLock(
        discovery: Boolean? = null,
        advertising: Boolean? = null,
    ) {
        synchronized(lockSync) {
            if (discovery != null) discoveryWantsMulticast = discovery
            if (advertising != null) advertisingWantsMulticast = advertising
            val shouldHold = discoveryWantsMulticast || advertisingWantsMulticast
            val lock = multicastLock ?: return
            runCatching {
                if (shouldHold && !lock.isHeld) {
                    lock.acquire()
                    Log.d(TAG, "MulticastLock acquired")
                } else if (!shouldHold && lock.isHeld) {
                    lock.release()
                    Log.d(TAG, "MulticastLock released")
                }
            }
        }
    }

    private fun publishEndpoints() {
        val deduped = endpointsByKey.values
            .groupBy { it.endpointId }
            .values
            .map { group ->
                group.maxWithOrNull(
                    compareBy<NearbyEndpoint>({ !it.host.contains(':') }, { it.lastSeenEpochMs })
                )!!
            }
            .sortedBy { it.displayName.lowercase() }
        _discoveredEndpoints.update { deduped }
    }

    companion object {
        private const val TAG = "NsdDiscoveryManager"
    }
}
