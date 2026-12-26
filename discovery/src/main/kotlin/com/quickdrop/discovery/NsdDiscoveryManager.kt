package com.quickdrop.discovery

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.util.Log
import com.quickdrop.protocol.DeviceType
import com.quickdrop.protocol.DiscoverySource
import com.quickdrop.protocol.EndpointInfoCodec
import com.quickdrop.protocol.NearbyEndpoint
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * mDNS discovery and advertisement for Quick Share service `_FC9F5ED42C8A._tcp.` using
 * platform [NsdManager] (zero GMS dependencies).
 */
class NsdDiscoveryManager(private val context: Context) {
    private val nsdManager: NsdManager? = context.getSystemService(NsdManager::class.java)
    private val resolveExecutor = Executors.newSingleThreadExecutor()

    private val _discoveredEndpoints = MutableStateFlow<List<NearbyEndpoint>>(emptyList())
    val discoveredEndpoints: StateFlow<List<NearbyEndpoint>> = _discoveredEndpoints.asStateFlow()

    private val _isDiscovering = MutableStateFlow(false)
    val isDiscovering: StateFlow<Boolean> = _isDiscovering.asStateFlow()

    private val _isAdvertising = MutableStateFlow(false)
    val isAdvertising: StateFlow<Boolean> = _isAdvertising.asStateFlow()

    private var ownEndpointId: String? = null
    private var registrationListener: NsdManager.RegistrationListener? = null
    private var discoveryListener: NsdManager.DiscoveryListener? = null
    private val serviceCallbacks = ConcurrentHashMap<String, NsdManager.ServiceInfoCallback>()
    private val endpointsByName = ConcurrentHashMap<String, NearbyEndpoint>()

    fun startAdvertising(
        endpointId: String,
        displayName: String,
        port: Int,
        deviceType: DeviceType = DeviceType.PHONE,
        visible: Boolean = true,
    ) {
        val manager = nsdManager ?: return
        stopAdvertising()
        ownEndpointId = endpointId

        val serviceName = EndpointInfoCodec.encodeServiceName(endpointId)
        val txtPayload = EndpointInfoCodec.encodeEndpointInfo(displayName, deviceType, visible)
        val info = NsdServiceInfo().apply {
            this.serviceName = serviceName
            this.serviceType = EndpointInfoCodec.MDNS_SERVICE_TYPE
            this.port = port
            setAttribute(EndpointInfoCodec.TXT_RECORD_NAME, txtPayload)
        }

        val listener = object : NsdManager.RegistrationListener {
            override fun onRegistrationFailed(serviceInfo: NsdServiceInfo?, errorCode: Int) {
                Log.w(TAG, "mDNS registration failed: $errorCode")
                _isAdvertising.value = false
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
            }
        }
        registrationListener = listener
        runCatching {
            manager.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
        }.onFailure {
            Log.w(TAG, "registerService error", it)
            _isAdvertising.value = false
        }
    }

    fun stopAdvertising() {
        val listener = registrationListener ?: return
        registrationListener = null
        runCatching { nsdManager?.unregisterService(listener) }
        _isAdvertising.value = false
    }

    fun startDiscovery(excludeEndpointId: String? = null) {
        val manager = nsdManager ?: return
        if (excludeEndpointId != null) ownEndpointId = excludeEndpointId
        stopDiscovery()

        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String?) {
                _isDiscovering.value = true
            }

            override fun onServiceFound(service: NsdServiceInfo) {
                val id = EndpointInfoCodec.decodeEndpointIdFromServiceName(service.serviceName)
                if (id != null && id == ownEndpointId) return
                resolveService(manager, service)
            }

            override fun onServiceLost(service: NsdServiceInfo) {
                endpointsByName.remove(service.serviceName)
                unregisterCallbackIfPresent(manager, service.serviceName)
                publishEndpoints()
            }

            override fun onDiscoveryStopped(serviceType: String?) {
                _isDiscovering.value = false
            }

            override fun onStartDiscoveryFailed(serviceType: String?, errorCode: Int) {
                Log.w(TAG, "mDNS startDiscovery failed: $errorCode")
                _isDiscovering.value = false
            }

            override fun onStopDiscoveryFailed(serviceType: String?, errorCode: Int) {
                Log.w(TAG, "mDNS stopDiscovery failed: $errorCode")
                _isDiscovering.value = false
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
            _isDiscovering.value = false
        }
    }

    fun stopDiscovery() {
        val manager = nsdManager
        val listener = discoveryListener
        discoveryListener = null
        if (manager != null && listener != null) {
            runCatching { manager.stopServiceDiscovery(listener) }
        }
        if (manager != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            serviceCallbacks.values.forEach { cb ->
                runCatching { manager.unregisterServiceInfoCallback(cb) }
            }
        }
        serviceCallbacks.clear()
        _isDiscovering.value = false
    }

    fun clearDiscovered() {
        endpointsByName.clear()
        _discoveredEndpoints.value = emptyList()
    }

    private fun resolveService(manager: NsdManager, service: NsdServiceInfo) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            if (serviceCallbacks.containsKey(service.serviceName)) return
            val callback = object : NsdManager.ServiceInfoCallback {
                override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) {
                    serviceCallbacks.remove(service.serviceName)
                }

                override fun onServiceUpdated(serviceInfo: NsdServiceInfo) {
                    handleResolved(serviceInfo)
                }

                override fun onServiceLost() {
                    endpointsByName.remove(service.serviceName)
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
            @Suppress("DEPRECATION")
            runCatching {
                manager.resolveService(
                    service,
                    object : NsdManager.ResolveListener {
                        override fun onResolveFailed(serviceInfo: NsdServiceInfo?, errorCode: Int) = Unit
                        override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                            handleResolved(serviceInfo)
                        }
                    },
                )
            }
        }
    }

    private fun handleResolved(info: NsdServiceInfo) {
        val hostAddress = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            info.hostAddresses.firstOrNull { !it.isLoopbackAddress }?.hostAddress
        } else {
            @Suppress("DEPRECATION")
            info.host?.hostAddress
        } ?: return
        val port = info.port
        if (port <= 0) return

        val endpointId = EndpointInfoCodec.decodeEndpointIdFromServiceName(info.serviceName)
            ?: info.serviceName.take(4)
        if (endpointId == ownEndpointId) return

        val rawN = info.attributes.entries
            .firstOrNull { it.key.equals(EndpointInfoCodec.TXT_RECORD_NAME, ignoreCase = true) }
            ?.value
        val decoded = rawN?.let { EndpointInfoCodec.decodeEndpointInfo(String(it, StandardCharsets.UTF_8)) }
        if (decoded == null || !decoded.isVisible) {
            Log.d(TAG, "Skipping hidden/undecodable mDNS service: ${info.serviceName} (hasN=${rawN != null}, visible=${decoded?.isVisible})")
            if (endpointsByName.remove(info.serviceName) != null) {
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
        endpointsByName[info.serviceName] = endpoint
        publishEndpoints()
    }

    private fun unregisterCallbackIfPresent(manager: NsdManager, serviceName: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            serviceCallbacks.remove(serviceName)?.let { cb ->
                runCatching { manager.unregisterServiceInfoCallback(cb) }
            }
        }
    }

    private fun publishEndpoints() {
        _discoveredEndpoints.update { endpointsByName.values.sortedBy { it.displayName.lowercase() } }
    }

    companion object {
        private const val TAG = "NsdDiscoveryManager"
    }
}
