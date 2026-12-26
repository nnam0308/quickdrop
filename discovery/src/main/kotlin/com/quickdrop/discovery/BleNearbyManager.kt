package com.quickdrop.discovery

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.ParcelUuid
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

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

    private var advertiseCallback: AdvertiseCallback? = null
    private var scanCallback: ScanCallback? = null
    private val seenAddresses = mutableSetOf<String>()

    @SuppressLint("MissingPermission")
    fun startWakeupAdvertising(endpointId: String) {
        if (!PermissionHelper.hasBluetoothAdvertisePermission(context)) return
        val adapter = bluetoothAdapter ?: return
        if (!adapter.isEnabled) return
        val advertiser = adapter.bluetoothLeAdvertiser ?: return
        stopWakeupAdvertising()

        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_POWER)
            .setConnectable(true)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM)
            .build()

        val serviceData = byteArrayOf(0xFC.toByte(), 0x9F.toByte(), 0x5E.toByte()) +
            endpointId.take(4).toByteArray(Charsets.US_ASCII)

        val data = AdvertiseData.Builder()
            .addServiceUuid(NEARBY_SERVICE_UUID)
            .addServiceData(NEARBY_SERVICE_UUID, serviceData)
            .build()

        val cb = object : AdvertiseCallback() {
            override fun onStartSuccess(settingsInEffect: AdvertiseSettings?) {
                _isWakeupAdvertising.value = true
            }

            override fun onStartFailure(errorCode: Int) {
                Log.w(TAG, "BLE advertise failed: $errorCode")
                _isWakeupAdvertising.value = false
            }
        }
        advertiseCallback = cb
        runCatching { advertiser.startAdvertising(settings, data, cb) }
    }

    @SuppressLint("MissingPermission")
    fun stopWakeupAdvertising() {
        val cb = advertiseCallback ?: return
        advertiseCallback = null
        if (PermissionHelper.hasBluetoothAdvertisePermission(context)) {
            runCatching { bluetoothAdapter?.bluetoothLeAdvertiser?.stopAdvertising(cb) }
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
        _nearbyWakeupCount.value = 0

        val filter = ScanFilter.Builder()
            .setServiceUuid(NEARBY_SERVICE_UUID)
            .build()
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_BALANCED)
            .build()

        val cb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                if (seenAddresses.add(result.device.address)) {
                    _nearbyWakeupCount.value = seenAddresses.size
                }
            }

            override fun onScanFailed(errorCode: Int) {
                Log.w(TAG, "BLE scan failed: $errorCode")
            }
        }
        scanCallback = cb
        runCatching { scanner.startScan(listOf(filter), settings, cb) }
    }

    @SuppressLint("MissingPermission")
    fun stopWakeupScanning() {
        val cb = scanCallback ?: return
        scanCallback = null
        if (PermissionHelper.hasBluetoothScanPermission(context)) {
            runCatching { bluetoothAdapter?.bluetoothLeScanner?.stopScan(cb) }
        }
    }

    companion object {
        private const val TAG = "BleNearbyManager"
        val NEARBY_SERVICE_UUID: ParcelUuid =
            ParcelUuid(UUID.fromString("0000fef3-0000-1000-8000-00805f9b34fb"))
    }
}
