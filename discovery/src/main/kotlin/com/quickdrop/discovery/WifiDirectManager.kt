package com.quickdrop.discovery

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.wifi.p2p.WifiP2pDevice
import android.net.wifi.p2p.WifiP2pManager
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import com.quickdrop.protocol.DeviceType
import com.quickdrop.protocol.DiscoverySource
import com.quickdrop.protocol.NearbyEndpoint
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Wi-Fi Direct peer discovery & group creation manager used when sender and receiver
 * are not on the same Wi-Fi LAN.
 */
class WifiDirectManager(private val context: Context) {
    private val appContext = context.applicationContext
    private val manager: WifiP2pManager? = appContext.getSystemService(WifiP2pManager::class.java)
    private var channel: WifiP2pManager.Channel? = null
    private var peerReceiver: BroadcastReceiver? = null

    private val _peers = MutableStateFlow<List<NearbyEndpoint>>(emptyList())
    val peers: StateFlow<List<NearbyEndpoint>> = _peers.asStateFlow()

    private fun ensureChannel(): WifiP2pManager.Channel? {
        val m = manager ?: return null
        return channel ?: m.initialize(appContext, Looper.getMainLooper(), null).also { channel = it }
    }

    @SuppressLint("MissingPermission")
    fun startPeerDiscovery() {
        if (!PermissionHelper.hasWifiDirectPermission(appContext)) return
        val m = manager ?: return
        val ch = ensureChannel() ?: return
        registerPeerReceiverIfNeeded()
        runCatching {
            m.discoverPeers(
                ch,
                object : WifiP2pManager.ActionListener {
                    override fun onSuccess() {
                        requestPeers()
                    }

                    override fun onFailure(reason: Int) {
                        Log.w(TAG, "Wi-Fi Direct discoverPeers failed: $reason")
                    }
                },
            )
        }
    }

    @SuppressLint("MissingPermission")
    fun requestPeers() {
        if (!PermissionHelper.hasWifiDirectPermission(appContext)) return
        val m = manager ?: return
        val ch = ensureChannel() ?: return
        runCatching {
            m.requestPeers(ch) { deviceList ->
                _peers.value = deviceList.deviceList.map { it.toEndpoint() }
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun stopPeerDiscovery() {
        unregisterPeerReceiver()
        if (!PermissionHelper.hasWifiDirectPermission(appContext)) return
        val m = manager ?: return
        val ch = channel ?: return
        runCatching { m.stopPeerDiscovery(ch, null) }
    }

    private fun registerPeerReceiverIfNeeded() {
        if (peerReceiver != null) return
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                when (intent.action) {
                    WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION -> requestPeers()
                    WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION -> {
                        val state = intent.getIntExtra(
                            WifiP2pManager.EXTRA_WIFI_STATE,
                            WifiP2pManager.WIFI_P2P_STATE_DISABLED,
                        )
                        if (state != WifiP2pManager.WIFI_P2P_STATE_ENABLED) {
                            _peers.value = emptyList()
                        }
                    }
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION)
            addAction(WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION)
        }
        runCatching {
            ContextCompat.registerReceiver(appContext, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
            peerReceiver = receiver
        }.onFailure {
            Log.w(TAG, "Unable to register Wi-Fi Direct receiver", it)
        }
    }

    private fun unregisterPeerReceiver() {
        val receiver = peerReceiver ?: return
        peerReceiver = null
        runCatching { appContext.unregisterReceiver(receiver) }
    }

    private fun WifiP2pDevice.toEndpoint(): NearbyEndpoint = NearbyEndpoint(
        endpointId = deviceAddress.replace(":", "").takeLast(4).uppercase(),
        displayName = deviceName.ifBlank { "Wi-Fi Direct" },
        deviceType = if (primaryDeviceType?.startsWith("1-") == true) DeviceType.LAPTOP else DeviceType.PHONE,
        host = deviceAddress,
        port = 0,
        source = DiscoverySource.WIFI_DIRECT,
    )

    companion object {
        private const val TAG = "WifiDirectManager"
    }
}
