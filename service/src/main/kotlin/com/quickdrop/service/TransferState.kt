package com.quickdrop.service

import android.net.Uri
import com.quickdrop.protocol.DeviceType
import com.quickdrop.protocol.TransferOffer

data class SelectedShareItem(
    val uri: Uri?,
    val displayName: String,
    val sizeBytes: Long,
    val mimeType: String,
    val parentFolder: String = "",
    val textContent: String? = null,
    val isUrl: Boolean = false,
) {
    val isTextOrUrl: Boolean get() = textContent != null
}

data class CompletedFileRef(
    val name: String,
    val uri: Uri,
    val mimeType: String,
    val sizeBytes: Long,
    val sha256Hex: String,
)

enum class TransferDirection {
    RECEIVING,
    SENDING,
}

enum class SendHandshakeStage {
    CONNECTING,
    EXCHANGING_KEYS,
    WAITING_ACCEPT,
}

sealed interface TransferUiState {
    data object Idle : TransferUiState

    data class IncomingRequest(
        val offer: TransferOffer,
    ) : TransferUiState

    data class IncomingDeclined(
        val offer: TransferOffer,
        val cancelledBySender: Boolean = false,
    ) : TransferUiState

    data class AwaitingAcceptance(
        val peerEndpointId: String,
        val peerHost: String,
        val peerPort: Int,
        val peerName: String,
        val peerDeviceType: DeviceType,
        val pinCode: String = "",
        val stage: SendHandshakeStage = SendHandshakeStage.CONNECTING,
    ) : TransferUiState

    data class Transferring(
        val direction: TransferDirection,
        val peerName: String,
        val peerDeviceType: DeviceType,
        val currentFileName: String,
        val completedBytes: Long,
        val totalBytes: Long,
        val bytesPerSecond: Long,
        val etaSeconds: Long,
        val filesCompleted: Int,
        val totalFiles: Int,
        val peerEndpointId: String = "",
        val peerHost: String = "",
        val peerPort: Int = 0,
        val offer: TransferOffer? = null,
    ) : TransferUiState {
        val progress: Float
            get() = if (totalBytes <= 0L) 0f else (completedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
    }

    data class Completed(
        val direction: TransferDirection,
        val peerName: String,
        val files: List<CompletedFileRef>,
        val totalBytes: Long,
        val offer: TransferOffer? = null,
    ) : TransferUiState

    data class Error(
        val reason: String,
        val peerName: String = "",
        val offer: TransferOffer? = null,
    ) : TransferUiState
}
