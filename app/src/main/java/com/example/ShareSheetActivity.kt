package com.example

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ui.DeviceTransferStatus
import com.example.ui.FormatUtils
import com.example.ui.NearbyDeviceItem
import com.example.ui.QuickDropViewModel
import com.example.ui.TransferStateOverlays
import com.example.ui.resolveDeviceTransferStatus
import com.example.ui.theme.QuickDropTheme
import com.quickdrop.service.TransferDirection
import com.quickdrop.service.TransferUiState

/**
 * Translucent Share Sheet entry point registered for ACTION_SEND and ACTION_SEND_MULTIPLE.
 * Opens a device-picker bottom sheet right over the originating app.
 */
class ShareSheetActivity : ComponentActivity() {
    private val viewModel: QuickDropViewModel by viewModels()

    @OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        ingestShareIntent(intent)
        viewModel.startDiscovery()

        setContent {
            QuickDropTheme {
                val items by viewModel.selectedItems.collectAsStateWithLifecycle()
                val endpoints by viewModel.nearbyEndpoints.collectAsStateWithLifecycle()
                val isDiscovering by viewModel.isDiscovering.collectAsStateWithLifecycle()
                val transferState by viewModel.transferState.collectAsStateWithLifecycle()
                val noLanPortMsg = stringResource(R.string.no_lan_port_error)

                ModalBottomSheet(onDismissRequest = { finish() }) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp)
                            .padding(bottom = 28.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.share_sheet_title),
                            style = MaterialTheme.typography.titleLarge,
                        )
                        Spacer(Modifier.height(4.dp))
                        val total = items.sumOf { it.sizeBytes }
                        Text(
                            text = if (items.isNotEmpty()) {
                                pluralStringResource(R.plurals.selected_items_summary, items.size, items.size, FormatUtils.formatBytes(total))
                            } else {
                                stringResource(R.string.share_sheet_subtitle)
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(20.dp))

                        if (endpoints.isEmpty()) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier.fillMaxWidth().padding(vertical = 20.dp),
                            ) {
                                if (isDiscovering) {
                                    LoadingIndicator(modifier = Modifier.size(44.dp))
                                    Spacer(Modifier.height(10.dp))
                                    Text(stringResource(R.string.nearby_searching), style = MaterialTheme.typography.bodyMedium)
                                } else {
                                    Text(stringResource(R.string.nearby_empty_title), style = MaterialTheme.typography.bodyMedium)
                                }
                            }
                        } else {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(18.dp),
                                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            ) {
                                val currentTransfer = transferState
                                val isBusySending = currentTransfer is TransferUiState.AwaitingAcceptance ||
                                    (currentTransfer is TransferUiState.Transferring && currentTransfer.direction == TransferDirection.SENDING)
                                endpoints.forEach { ep ->
                                    val status = resolveDeviceTransferStatus(ep, transferState)
                                    val isActiveItem = status != DeviceTransferStatus.Idle
                                    NearbyDeviceItem(
                                        endpoint = ep,
                                        enabled = items.isNotEmpty() && (!isBusySending || isActiveItem),
                                        status = status,
                                        dimmed = isBusySending && !isActiveItem,
                                        onClick = {
                                            if (isActiveItem) viewModel.cancelTransfer()
                                            else viewModel.sendToEndpoint(ep, noLanPortMsg)
                                        },
                                    )
                                }
                            }
                        }

                        Spacer(Modifier.height(12.dp))
                        Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                            TextButton(
                                onClick = {
                                    startActivity(Intent(this@ShareSheetActivity, MainActivity::class.java))
                                    finish()
                                },
                            ) { Text(stringResource(R.string.share_sheet_open_app)) }
                        }
                    }
                }

                TransferStateOverlays(
                    transferState = transferState,
                    showInlineSendProgress = true,
                    onAcceptIncoming = { viewModel.respondIncoming(true) },
                    onDeclineIncoming = { viewModel.respondIncoming(false) },
                    onCancelTransfer = { viewModel.cancelTransfer() },
                    onOpenFile = { viewModel.openFile(it) },
                    onDismiss = {
                        viewModel.dismissTransferResult()
                        finish()
                    },
                )
            }
        }
    }

    private fun ingestShareIntent(intent: Intent?) {
        intent ?: return
        when (intent.action) {
            Intent.ACTION_SEND -> {
                val streamUri = getParcelableUri(intent, Intent.EXTRA_STREAM)
                val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT)
                if (streamUri != null) {
                    viewModel.addSelectedFiles(listOf(streamUri))
                } else if (!sharedText.isNullOrBlank()) {
                    viewModel.addSharedTextOrLink(
                        sharedText,
                        getString(R.string.shared_text_title),
                        getString(R.string.shared_link_title),
                    )
                }
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                val uris = getParcelableUriList(intent, Intent.EXTRA_STREAM)
                if (uris.isNotEmpty()) {
                    viewModel.addSelectedFiles(uris)
                }
            }
        }
    }

    private fun getParcelableUri(intent: Intent, key: String): Uri? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(key, Uri::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(key)
        }

    private fun getParcelableUriList(intent: Intent, key: String): List<Uri> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableArrayListExtra(key, Uri::class.java).orEmpty()
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableArrayListExtra<Uri>(key).orEmpty()
        }
}
