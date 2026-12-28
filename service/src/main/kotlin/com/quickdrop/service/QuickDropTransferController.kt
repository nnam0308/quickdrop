package com.quickdrop.service

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Shared singleton controller synchronizing transfer UI state and notification actions
 * across the foreground service, main activity, and share sheet.
 */
object QuickDropTransferController {
    private val _state = MutableStateFlow<TransferUiState>(TransferUiState.Idle)
    val state: StateFlow<TransferUiState> = _state.asStateFlow()

    @Volatile
    private var pendingDecision: CompletableDeferred<Boolean>? = null

    val cancelFlag = AtomicBoolean(false)

    fun postState(newState: TransferUiState) {
        _state.value = newState
    }

    fun awaitIncomingDecision(): CompletableDeferred<Boolean> {
        pendingDecision?.cancel()
        val deferred = CompletableDeferred<Boolean>()
        pendingDecision = deferred
        return deferred
    }

    fun respondToIncoming(accepted: Boolean) {
        pendingDecision?.complete(accepted)
        pendingDecision = null
        if (!accepted) {
            val current = _state.value
            if (current is TransferUiState.IncomingRequest) {
                _state.value = TransferUiState.IncomingDeclined(current.offer, cancelledBySender = false)
            } else {
                _state.value = TransferUiState.Idle
            }
        }
    }

    fun requestCancel() {
        cancelFlag.set(true)
        pendingDecision?.complete(false)
        pendingDecision = null
    }

    fun resetCancel() {
        cancelFlag.set(false)
    }

    fun dismissResult() {
        _state.value = TransferUiState.Idle
    }
}
