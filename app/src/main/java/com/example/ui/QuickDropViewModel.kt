package com.example.ui

import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.util.Patterns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.QuickDropApplication
import com.quickdrop.discovery.PermissionHelper
import com.quickdrop.discovery.QrCodeGenerator
import com.quickdrop.protocol.AppLanguage
import com.quickdrop.protocol.DeviceType
import com.quickdrop.protocol.EndpointInfoCodec
import com.quickdrop.protocol.NearbyEndpoint
import com.quickdrop.protocol.QrSharePayload
import com.quickdrop.protocol.QuickShareFrames
import com.quickdrop.protocol.VisibilityMode
import com.quickdrop.service.CompletedFileRef
import com.quickdrop.service.QuickDropForegroundService
import com.quickdrop.service.QuickDropPreferences
import com.quickdrop.service.QuickDropTransferController
import com.quickdrop.service.SelectedShareItem
import com.quickdrop.service.TransferDirection
import com.quickdrop.service.TransferUiState
import com.quickdrop.service.UserSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class QuickDropTab {
    RECEIVE,
    SEND,
    SETTINGS,
}

data class QrDialogState(
    val bitmap: Bitmap? = null,
    val uri: String = "",
    val host: String? = null,
    val port: Int = 0,
    val deviceName: String = "",
)

sealed interface MicroGReleaseUiState {
    data object Loading : MicroGReleaseUiState
    data class Success(val release: MicroGReleaseInfo) : MicroGReleaseUiState
    data class Error(val message: String) : MicroGReleaseUiState
}

class QuickDropViewModel(application: Application) : AndroidViewModel(application) {
    private val container = (application as QuickDropApplication).container
    private val app = application

    private val _selectedTab = MutableStateFlow(QuickDropTab.RECEIVE)
    val selectedTab: StateFlow<QuickDropTab> = _selectedTab.asStateFlow()

    val settings: StateFlow<UserSettings> = container.preferences.settingsFlow
        .stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(5_000),
            UserSettings(
                deviceName = QuickDropPreferences.defaultDeviceName(),
                visibilityMode = VisibilityMode.EVERYONE_10_MIN,
                temporaryVisibleUntilEpochMs = 0L,
                saveTreeUri = null,
                saveFolderLabel = null,
                language = AppLanguage.SYSTEM,
            ),
        )

    private val _selectedItems = MutableStateFlow<List<SelectedShareItem>>(emptyList())
    val selectedItems: StateFlow<List<SelectedShareItem>> = _selectedItems.asStateFlow()

    val transferState: StateFlow<TransferUiState> = QuickDropTransferController.state

    val isDiscovering: StateFlow<Boolean> = container.nsdManager.isDiscovering

    val nearbyEndpoints: StateFlow<List<NearbyEndpoint>> = container.nsdManager.discoveredEndpoints

    val nearbyBlePhoneNames: StateFlow<List<String>> = combine(
        container.nsdManager.discoveredEndpoints,
        container.bleManager.nearbyFastAds,
    ) { mdns, fastAds ->
        val mdnsIds = mdns.mapTo(HashSet()) { it.endpointId }
        val mdnsNames = mdns.mapTo(HashSet()) { it.displayName.lowercase() }
        fastAds
            .filter { !mdnsIds.contains(it.endpointId) && !mdnsNames.contains(it.endpointInfo.displayName.lowercase()) }
            .map { it.endpointInfo.displayName }
            .distinct()
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val nearbyPhoneSignalCount: StateFlow<Int> = combine(
        container.nsdManager.discoveredEndpoints,
        container.bleManager.nearbyWakeupCount,
        container.wifiDirectManager.peers,
    ) { mdns, bleCount, p2p ->
        val mdnsPhones = mdns.count { it.deviceType == DeviceType.PHONE || it.deviceType == DeviceType.TABLET }
        if (mdnsPhones > 0) {
            0
        } else {
            val mdnsNames = mdns.mapTo(HashSet()) { it.displayName.lowercase() }
            val unmatchedP2pPhones = p2p.count {
                (it.deviceType == DeviceType.PHONE || it.deviceType == DeviceType.TABLET) &&
                    !mdnsNames.contains(it.displayName.lowercase())
            }
            maxOf(bleCount, unmatchedP2pPhones)
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    private val _isBluetoothEnabled = MutableStateFlow(container.bleManager.isBluetoothEnabled())
    val isBluetoothEnabled: StateFlow<Boolean> = _isBluetoothEnabled.asStateFlow()

    private val _missingPermissions = MutableStateFlow<List<String>>(emptyList())
    val missingPermissions: StateFlow<List<String>> = _missingPermissions.asStateFlow()

    private val _qrState = MutableStateFlow<QrDialogState?>(null)
    val qrState: StateFlow<QrDialogState?> = _qrState.asStateFlow()

    private val _microgReleaseState = MutableStateFlow<MicroGReleaseUiState?>(null)
    val microgReleaseState: StateFlow<MicroGReleaseUiState?> = _microgReleaseState.asStateFlow()

    private val ownEndpointId = EndpointInfoCodec.generateEndpointId()
    private var lastBleProbeEpochMs = 0L
    private var lastBleNudgeEpochMs = 0L

    init {
        refreshPermissions()
        container.bleManager.onNewNearbyBeaconDetected = {
            val now = System.currentTimeMillis()
            if (_selectedTab.value == QuickDropTab.SEND) {
                if (now - lastBleProbeEpochMs >= 3_000L) {
                    lastBleProbeEpochMs = now
                    container.nsdManager.sendActiveProbe()
                }
                val hasPhoneLanPeer = container.nsdManager.discoveredEndpoints.value.any {
                    it.deviceType == DeviceType.PHONE || it.deviceType == DeviceType.TABLET
                }
                if (!hasPhoneLanPeer && now - lastBleNudgeEpochMs >= 12_000L) {
                    lastBleNudgeEpochMs = now
                    container.nsdManager.restartDiscovery(
                        excludeEndpointId = ownEndpointId,
                        additionalExcludedIds = setOfNotNull(QuickDropForegroundService.activeEndpointId),
                    )
                }
            }
        }
    }

    fun selectTab(tab: QuickDropTab) {
        _selectedTab.value = tab
        when (tab) {
            QuickDropTab.SEND -> {
                ensureServiceMatchesVisibility()
                startDiscovery()
            }
            QuickDropTab.RECEIVE,
            QuickDropTab.SETTINGS -> {
                stopDiscovery()
                ensureServiceMatchesVisibility()
            }
        }
    }

    fun refreshPermissions() {
        val wasBtEnabled = _isBluetoothEnabled.value
        val nowBtEnabled = container.bleManager.isBluetoothEnabled()
        _missingPermissions.value = PermissionHelper.missingPermissions(app, PermissionHelper.allRequiredPermissions())
        _isBluetoothEnabled.value = nowBtEnabled
        if (!wasBtEnabled && nowBtEnabled && QuickDropForegroundService.activeEndpointId != null) {
            QuickDropForegroundService.refreshAdvertising(app)
        }
    }

    fun startDiscovery() {
        refreshPermissions()
        if (!PermissionHelper.hasLocalNetworkPermission(app) && !PermissionHelper.hasWifiDirectPermission(app)) {
            return
        }
        container.nsdManager.startDiscovery(
            excludeEndpointId = ownEndpointId,
            additionalExcludedIds = setOfNotNull(QuickDropForegroundService.activeEndpointId),
        )
        container.nsdManager.sendActiveProbe()
        container.bleManager.startWakeupScanning()
        container.wifiDirectManager.startPeerDiscovery()
    }

    fun stopDiscovery() {
        container.nsdManager.stopDiscovery()
        container.bleManager.stopWakeupScanning()
        container.wifiDirectManager.stopPeerDiscovery()
    }

    fun ensureServiceMatchesVisibility() {
        val current = settings.value
        if (current.isCurrentlyVisible && PermissionHelper.hasDiscoveryPermissions(app)) {
            QuickDropForegroundService.start(
                context = app,
                title = current.deviceName,
                status = "QuickDrop",
            )
        }
    }

    fun addSelectedFiles(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            val resolved = uris.map { container.storageManager.resolveDocumentUri(it) }
            _selectedItems.update { current -> (current + resolved).distinctBy { it.uri ?: it.displayName } }
        }
    }

    fun addSelectedFolder(treeUri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            val resolved = container.storageManager.resolveFolderTree(treeUri)
            if (resolved.isNotEmpty()) {
                _selectedItems.update { current -> current + resolved }
            }
        }
    }

    fun addSharedTextOrLink(rawText: String, defaultTitle: String, defaultLinkTitle: String) {
        val cleaned = rawText.trim()
        if (cleaned.isEmpty()) return
        val isUrl = Patterns.WEB_URL.matcher(cleaned).matches()
        val item = SelectedShareItem(
            uri = null,
            displayName = if (isUrl) defaultLinkTitle else defaultTitle,
            sizeBytes = cleaned.toByteArray(Charsets.UTF_8).size.toLong(),
            mimeType = "text/plain",
            textContent = cleaned,
            isUrl = isUrl,
        )
        _selectedItems.update { it + item }
    }

    fun clearSelectedItems() {
        _selectedItems.value = emptyList()
    }

    fun sendToEndpoint(endpoint: NearbyEndpoint, noLanPortMessage: String) {
        val items = _selectedItems.value
        if (items.isEmpty()) return
        if (endpoint.port <= 0) {
            QuickDropTransferController.postState(TransferUiState.Error(noLanPortMessage, endpoint.displayName))
            return
        }
        viewModelScope.launch {
            QuickDropTransferController.postState(
                TransferUiState.AwaitingAcceptance(
                    peerEndpointId = endpoint.endpointId,
                    peerHost = endpoint.host,
                    peerPort = endpoint.port,
                    peerName = endpoint.displayName,
                    peerDeviceType = endpoint.deviceType,
                    pinCode = "",
                )
            )
            val result = container.transferClient.send(
                target = endpoint,
                senderDeviceName = settings.value.deviceName,
                items = items,
                senderEmail = settings.value.signedInEmail,
                onAwaitingAcceptance = { pin, stage ->
                    QuickDropTransferController.postState(
                        TransferUiState.AwaitingAcceptance(
                            peerEndpointId = endpoint.endpointId,
                            peerHost = endpoint.host,
                            peerPort = endpoint.port,
                            peerName = endpoint.displayName,
                            peerDeviceType = endpoint.deviceType,
                            pinCode = pin,
                            stage = stage,
                        )
                    )
                },
                onProgress = { progress -> QuickDropTransferController.postState(progress) },
            )
            result.onSuccess { done ->
                QuickDropTransferController.postState(done)
            }.onFailure { err ->
                QuickDropTransferController.postState(
                    TransferUiState.Error(err.message ?: "Transfer failed", endpoint.displayName)
                )
            }
        }
    }

    fun respondIncoming(accepted: Boolean) {
        QuickDropTransferController.respondToIncoming(accepted)
    }

    fun cancelTransfer() {
        QuickDropTransferController.requestCancel()
        QuickDropTransferController.dismissResult()
    }

    fun dismissTransferResult() {
        QuickDropTransferController.dismissResult()
    }

    fun openFile(file: CompletedFileRef) {
        runCatching {
            val intent = container.storageManager.createOpenFileIntent(file)
            app.startActivity(intent)
        }
    }

    fun updateDeviceName(name: String) {
        viewModelScope.launch {
            container.preferences.setDeviceName(name)
            QuickDropForegroundService.refreshAdvertising(app)
        }
    }

    fun updateVisibilityMode(mode: VisibilityMode) {
        viewModelScope.launch {
            container.preferences.setVisibilityMode(mode)
            if (mode == VisibilityMode.HIDDEN) {
                QuickDropForegroundService.stop(app)
            } else if (PermissionHelper.hasDiscoveryPermissions(app)) {
                QuickDropForegroundService.start(app, settings.value.deviceName, "QuickDrop")
            }
        }
    }

    fun updateSaveDirectory(treeUri: Uri?) {
        viewModelScope.launch {
            if (treeUri == null) {
                container.preferences.setSaveDirectory(null, null)
            } else {
                runCatching {
                    app.contentResolver.takePersistableUriPermission(
                        treeUri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                    )
                }
                val label = treeUri.lastPathSegment?.substringAfter(':').orEmpty().ifBlank { treeUri.toString() }
                container.preferences.setSaveDirectory(treeUri.toString(), label)
            }
        }
    }

    fun updateLanguage(language: AppLanguage) {
        viewModelScope.launch {
            container.preferences.setLanguage(language)
            QuickDropApplication.applyAppLanguage(app, language)
        }
    }

    fun updateSignedInEmail(email: String?, enableYourDevices: Boolean = false) {
        viewModelScope.launch {
            container.preferences.setSignedInEmail(email)
            if (enableYourDevices && !email.isNullOrBlank()) {
                container.preferences.setVisibilityMode(VisibilityMode.YOUR_DEVICES)
                if (PermissionHelper.hasDiscoveryPermissions(app)) {
                    QuickDropForegroundService.start(app, settings.value.deviceName, "QuickDrop")
                }
            } else if (email.isNullOrBlank() && settings.value.visibilityMode == VisibilityMode.YOUR_DEVICES) {
                ensureServiceMatchesVisibility()
            }
        }
    }

    fun loadLatestMicroGRelease() {
        _microgReleaseState.value = MicroGReleaseUiState.Loading
        viewModelScope.launch {
            MicroGAuthHelper.fetchLatestMicroGRelease()
                .onSuccess { info ->
                    _microgReleaseState.value = MicroGReleaseUiState.Success(info)
                }
                .onFailure { err ->
                    _microgReleaseState.value = MicroGReleaseUiState.Error(err.message ?: "Failed to load")
                }
        }
    }

    fun clearMicroGReleaseState() {
        _microgReleaseState.value = null
    }

    fun openQrSheet() {
        viewModelScope.launch(Dispatchers.Default) {
            val ip = QrCodeGenerator.getLocalIpv4Address()
            val port = QuickDropForegroundService.lastListeningPort.takeIf { it > 0 } ?: 53317
            val name = settings.value.deviceName
            if (ip == null) {
                _qrState.value = QrDialogState(bitmap = null, host = null, port = port, deviceName = name)
                return@launch
            }
            val payload = QrSharePayload(
                endpointId = ownEndpointId,
                deviceName = name,
                host = ip,
                port = port,
                sessionToken = EndpointInfoCodec.generateEndpointId(),
            )
            val uri = QuickShareFrames.encodeQrPayload(payload)
            val bmp = QrCodeGenerator.generateBitmap(uri, 640)
            withContext(Dispatchers.Main) {
                _qrState.value = QrDialogState(
                    bitmap = bmp,
                    uri = uri,
                    host = ip,
                    port = port,
                    deviceName = name,
                )
            }
        }
    }

    fun closeQrSheet() {
        _qrState.value = null
    }

    override fun onCleared() {
        container.bleManager.onNewNearbyBeaconDetected = null
        stopDiscovery()
        super.onCleared()
    }
}
