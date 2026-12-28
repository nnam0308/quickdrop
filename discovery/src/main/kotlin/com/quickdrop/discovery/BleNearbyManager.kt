package com.quickdrop.discovery

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.AdvertisingSet
import android.bluetooth.le.AdvertisingSetCallback
import android.bluetooth.le.AdvertisingSetParameters
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import android.os.ParcelUuid
import android.util.Log
import com.quickdrop.protocol.DeviceType
import com.quickdrop.protocol.EndpointInfoCodec
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * BLE wake-up and proximity signaling for Quick Share / Nearby Sharing using service UUID
 * `0000fef3-0000-1000-8000-00805f9b34fb`.
 * Fails safely when Bluetooth hardware is absent, disabled, or permission is denied.
 */
class BleNearbyManager(private val context: Context) {
    private val bluetoothAdapter = context.getSystemService(BluetoothManager::class.java)?.adapter

    private val _isWakeupAdvertising = MutableStateFlow(false)
    val isWakeupAdvertising: StateFlow<Boolean> = _isWakeupAdvertising.asStateFlow()

    private val _nearbyWakeupCount = MutableStateFlow(0)
    val nearbyWakeupCount: StateFlow<Int> = _nearbyWakeupCount.asStateFlow()

    private val _nearbyFastAds = MutableStateFlow<List<EndpointInfoCodec.BleFastAdvertisement>>(emptyList())
    val nearbyFastAds: StateFlow<List<EndpointInfoCodec.BleFastAdvertisement>> = _nearbyFastAds.asStateFlow()

    private var advertiseCallback: AdvertiseCallback? = null
    private var extendedAdvertiseCallback: AdvertisingSetCallback? = null
    private val scanCallbacks = mutableListOf<ScanCallback>()
    private val seenAddresses = ConcurrentHashMap.newKeySet<String>()
    private val decodedByAddress = ConcurrentHashMap<String, EndpointInfoCodec.BleFastAdvertisement>()

    @Volatile
    var onNewNearbyBeaconDetected: ((EndpointInfoCodec.BleFastAdvertisement?) -> Unit)? = null

    fun isBluetoothEnabled(): Boolean = runCatching { bluetoothAdapter?.isEnabled == true }.getOrDefault(false)

    @SuppressLint("MissingPermission")
    fun startWakeupAdvertising(
        endpointId: String,
        displayName: String = "",
        deviceType: DeviceType = DeviceType.PHONE,
        visible: Boolean = true,
    ) {
        if (!PermissionHelper.hasBluetoothAdvertisePermission(context)) return
        val adapter = bluetoothAdapter ?: return
        if (!adapter.isEnabled) return
        val advertiser = adapter.bluetoothLeAdvertiser ?: return
        stopWakeupAdvertising()

        val fastAdvPayload = if (displayName.isNotBlank()) {
            EndpointInfoCodec.encodeBleFastAdvertisement(
                endpointId = endpointId,
                displayName = displayName,
                deviceType = deviceType,
                visible = visible,
            )
        } else {
            null
        }

        // Prefer BLE 5.0 Extended Advertising so the full Quick Share 0xFEF3 Fast Advertisement
        // (header + 4-char endpointId + full EndpointInfo with display name) fits cleanly.
        if (fastAdvPayload != null &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            adapter.isLeExtendedAdvertisingSupported
        ) {
            val extParams = AdvertisingSetParameters.Builder()
                .setLegacyMode(false)
                .setConnectable(true)
                .setScannable(false)
                .setInterval(AdvertisingSetParameters.INTERVAL_LOW)
                .setTxPowerLevel(AdvertisingSetParameters.TX_POWER_HIGH)
                .build()
            val extData = AdvertiseData.Builder()
                .addServiceData(NEARBY_SERVICE_UUID, fastAdvPayload)
                .build()
            val extCb = object : AdvertisingSetCallback() {
                override fun onAdvertisingSetStarted(
                    advertisingSet: AdvertisingSet?,
                    txPower: Int,
                    status: Int,
                ) {
                    if (status == ADVERTISE_SUCCESS) {
                        _isWakeupAdvertising.value = true
                        Log.i(TAG, "Extended 0xFEF3 fast ad started ($displayName, ${fastAdvPayload.size}B)")
                    } else {
                        Log.w(TAG, "Extended 0xFEF3 fast ad failed: $status")
                    }
                }
            }
            extendedAdvertiseCallback = extCb
            runCatching { advertiser.startAdvertisingSet(extParams, extData, null, null, null, extCb) }
                .onFailure { extendedAdvertiseCallback = null }
        }

        // Legacy 1M wake-up beacon on 0xFEF3 so scanners without extended adv still wake up fast.
        val legacySettings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
            .setConnectable(true)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
            .build()

        val legacyData = AdvertiseData.Builder()
            .addServiceData(
                NEARBY_SERVICE_UUID,
                byteArrayOf(0x4A.toByte()) + endpointId.padEnd(4, '0').take(4).toByteArray(Charsets.US_ASCII) +
                    byteArrayOf(0xFC.toByte(), 0x9F.toByte(), 0x5E.toByte()),
            )
            .build()

        val cb = object : AdvertiseCallback() {
            override fun onStartSuccess(settingsInEffect: AdvertiseSettings?) {
                _isWakeupAdvertising.value = true
            }

            override fun onStartFailure(errorCode: Int) {
                Log.w(TAG, "BLE legacy advertise failed: $errorCode")
                if (extendedAdvertiseCallback == null) {
                    _isWakeupAdvertising.value = false
                }
            }
        }
        advertiseCallback = cb
        runCatching { advertiser.startAdvertising(legacySettings, legacyData, cb) }
    }

    @SuppressLint("MissingPermission")
    fun stopWakeupAdvertising() {
        val cb = advertiseCallback
        advertiseCallback = null
        val extCb = extendedAdvertiseCallback
        extendedAdvertiseCallback = null
        if (PermissionHelper.hasBluetoothAdvertisePermission(context)) {
            val advertiser = bluetoothAdapter?.bluetoothLeAdvertiser
            if (cb != null) runCatching { advertiser?.stopAdvertising(cb) }
            if (extCb != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                runCatching { advertiser?.stopAdvertisingSet(extCb) }
            }
        }
        _isWakeupAdvertising.value = false
    }

    @SuppressLint("MissingPermission")
    fun startWakeupScanning() {
        if (!PermissionHelper.hasBluetoothScanPermission(context)) return
        val adapter = bluetoothAdapter ?: return
        if (!adapter.isEnabled) return
        val scanner = adapter.bluetoothLeScanner ?: return
        stopWakeupScanning()
        seenAddresses.clear()
        decodedByAddress.clear()
        _nearbyWakeupCount.value = 0
        _nearbyFastAds.value = emptyList()

        // Nearby Connections / Quick Share on Pixel & Samsung often puts 0xFEF3 ONLY in AD type 0x16
        // (Service Data) without repeating it in the Service UUID list (AD type 0x03).
        val filters = listOf(
            ScanFilter.Builder().setServiceUuid(NEARBY_SERVICE_UUID).build(),
            ScanFilter.Builder().setServiceData(NEARBY_SERVICE_UUID, byteArrayOf()).build(),
        )

        fun createCallback(label: String) = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                handleScanResult(result)
            }

            override fun onBatchScanResults(results: MutableList<ScanResult>) {
                results.forEach { handleScanResult(it) }
            }

            override fun onScanFailed(errorCode: Int) {
                Log.w(TAG, "BLE $label scan failed: $errorCode")
            }
        }

        // Legacy 1M scan works reliably across all Android vendor chipsets (incl. MediaTek/Vivo)
        val legacySettings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        val legacyCb = createCallback("legacy")
        val legacyStarted = runCatching { scanner.startScan(filters, legacySettings, legacyCb) }.isSuccess
        if (legacyStarted) {
            synchronized(scanCallbacks) { scanCallbacks.add(legacyCb) }
        }

        // Also scan BLE 5.0 Extended Advertising when supported by hardware
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && adapter.isLeExtendedAdvertisingSupported) {
            val extSettings = ScanSettings.Builder()
                .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                .setLegacy(false)
                .setPhy(ScanSettings.PHY_LE_ALL_SUPPORTED)
                .build()
            val extCb = createCallback("extended")
            val extStarted = runCatching { scanner.startScan(filters, extSettings, extCb) }.isSuccess
            if (extStarted) {
                synchronized(scanCallbacks) { scanCallbacks.add(extCb) }
            }
        }
    }

    private fun handleScanResult(result: ScanResult) {
        val address = result.device?.address ?: return
        val serviceData = result.scanRecord?.getServiceData(NEARBY_SERVICE_UUID)
        val decoded = serviceData?.let { EndpointInfoCodec.decodeBleFastAdvertisement(it) }
        val prevDecoded = decodedByAddress[address]
        if (decoded != null && decoded != prevDecoded) {
            decodedByAddress[address] = decoded
            _nearbyFastAds.value = decodedByAddress.values.distinctBy { it.endpointId }
            Log.i(TAG, "Decoded 0xFEF3 fast ad from $address: ${decoded.endpointInfo.displayName} (${decoded.endpointInfo.deviceType})")
            onNewNearbyBeaconDetected?.invoke(decoded)
        }
        val isNew = seenAddresses.add(address)
        if (isNew) {
            _nearbyWakeupCount.value = seenAddresses.size
            Log.d(
                TAG,
                "Detected 0xFEF3 BLE beacon from $address (dataLen=${serviceData?.size ?: 0}, fastAd=${decoded?.endpointInfo?.displayName})"
            )
            onNewNearbyBeaconDetected?.invoke(decoded)
        }
    }

    @SuppressLint("MissingPermission")
    fun stopWakeupScanning() {
        val callbacksToStop = synchronized(scanCallbacks) {
            scanCallbacks.toList().also { scanCallbacks.clear() }
        }
        if (callbacksToStop.isEmpty()) return
        if (PermissionHelper.hasBluetoothScanPermission(context)) {
            val scanner = bluetoothAdapter?.bluetoothLeScanner
            callbacksToStop.forEach { cb ->
                runCatching { scanner?.stopScan(cb) }
            }
        }
    }

    companion object {
        private const val TAG = "BleNearbyManager"
        val NEARBY_SERVICE_UUID: ParcelUuid =
            ParcelUuid(UUID.fromString("0000fef3-0000-1000-8000-00805f9b34fb"))
    }
}
