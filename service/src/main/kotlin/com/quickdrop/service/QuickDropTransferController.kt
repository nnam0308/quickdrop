package com.quickdrop.service

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Bridge registered by `QuickDropApplication` so `:service` can show/dismiss the floating
 * confirmation popup over other apps when QuickDrop is in the background or closed from recents.
 */
object IncomingOfferOverlayBridge {
    @Volatile
    var isAppInForeground: Boolean = false

    @Volatile
    var onShowIncomingOffer: ((com.quickdrop.protocol.TransferOffer) -> Unit)? = null

    @Volatile
    var onUpdateTransferState: ((TransferUiState) -> Unit)? = null

    @Volatile
    var onDismissIncomingOffer: (() -> Unit)? = null
}

/**
 * Shared singleton controller synchronizing transfer UI state and transfer actions
 * across the foreground service, floating overlay popup, main activity, and share sheet.
 */
object QuickDropTransferController {
    private val _state = MutableStateFlow<TransferUiState>(TransferUiState.Idle)
    val state: StateFlow<TransferUiState> = _state.asStateFlow()

    @Volatile
    private var pendingDecision: CompletableDeferred<Boolean>? = null

    val cancelFlag = AtomicBoolean(false)

    fun postState(newState: TransferUiState) {
        _state.value = newState
        if (!IncomingOfferOverlayBridge.isAppInForeground) {
            when (newState) {
                is TransferUiState.Transferring -> {
                    if (newState.direction == TransferDirection.RECEIVING) {
                        IncomingOfferOverlayBridge.onUpdateTransferState?.invoke(newState)
                    }
                }
                is TransferUiState.Completed -> {
                    if (newState.direction == TransferDirection.RECEIVING) {
                        IncomingOfferOverlayBridge.onUpdateTransferState?.invoke(newState)
                    }
                }
                is TransferUiState.IncomingDeclined,
                is TransferUiState.Error -> {
                    IncomingOfferOverlayBridge.onUpdateTransferState?.invoke(newState)
                }
                else -> Unit
            }
        }
    }

    fun awaitIncomingDecision(): CompletableDeferred<Boolean> {
        pendingDecision?.cancel()
        val deferred = CompletableDeferred<Boolean>()
        pendingDecision = deferred
        return deferred
    }

    fun respondToIncoming(accepted: Boolean) {
        val current = _state.value
        pendingDecision?.complete(accepted)
        pendingDecision = null
        if (!accepted) {
            IncomingOfferOverlayBridge.onDismissIncomingOffer?.invoke()
            if (current is TransferUiState.IncomingRequest) {
                _state.value = TransferUiState.IncomingDeclined(current.offer, cancelledBySender = false)
            } else {
                _state.value = TransferUiState.Idle
            }
        } else if (current is TransferUiState.IncomingRequest && !IncomingOfferOverlayBridge.isAppInForeground) {
            val offer = current.offer
            val initialReceiving = TransferUiState.Transferring(
                direction = TransferDirection.RECEIVING,
                peerName = offer.senderName,
                peerDeviceType = offer.senderDeviceType,
                currentFileName = offer.files.firstOrNull()?.name ?: "",
                completedBytes = 0L,
                totalBytes = offer.totalBytes.coerceAtLeast(1L),
                bytesPerSecond = 0L,
                etaSeconds = 0L,
                filesCompleted = 0,
                totalFiles = offer.itemCount.coerceAtLeast(1),
                offer = offer,
            )
            IncomingOfferOverlayBridge.onUpdateTransferState?.invoke(initialReceiving)
        }
    }

    fun requestCancel() {
        IncomingOfferOverlayBridge.onDismissIncomingOffer?.invoke()
        cancelFlag.set(true)
        pendingDecision?.complete(false)
        pendingDecision = null
    }

    fun resetCancel() {
        cancelFlag.set(false)
    }

    fun dismissResult() {
        IncomingOfferOverlayBridge.onDismissIncomingOffer?.invoke()
        _state.value = TransferUiState.Idle
    }
}
