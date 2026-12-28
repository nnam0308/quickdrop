package com.example.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.quickdrop.service.CompletedFileRef
import com.quickdrop.service.TransferDirection
import com.quickdrop.service.TransferUiState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SharePickerBottomSheet(
    onDismiss: () -> Unit,
    onPickFiles: () -> Unit,
    onPickFolder: () -> Unit,
    onPickTextOrLink: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
        ) {
            Text(
                text = stringResource(R.string.picker_title),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(bottom = 16.dp),
            )
            PickerRow(
                symbol = MaterialSymbols.DRAFT,
                title = stringResource(R.string.picker_files),
                subtitle = stringResource(R.string.picker_files_desc),
                onClick = { onDismiss(); onPickFiles() },
                testTag = "picker_files_option",
            )
            Spacer(Modifier.height(10.dp))
            PickerRow(
                symbol = MaterialSymbols.FOLDER,
                title = stringResource(R.string.picker_folder),
                subtitle = stringResource(R.string.picker_folder_desc),
                onClick = { onDismiss(); onPickFolder() },
                testTag = "picker_folder_option",
            )
            Spacer(Modifier.height(10.dp))
            PickerRow(
                symbol = MaterialSymbols.LINK,
                title = stringResource(R.string.picker_text_link),
                subtitle = stringResource(R.string.picker_text_link_desc),
                onClick = { onDismiss(); onPickTextOrLink() },
                testTag = "picker_text_option",
            )
        }
    }
}

@Composable
private fun PickerRow(
    symbol: String,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    testTag: String,
) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .clickable(onClick = onClick)
            .testTag(testTag),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(16.dp),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primaryContainer),
            ) {
                SymbolIcon(symbol, contentDescription = null, tint = MaterialTheme.colorScheme.onPrimaryContainer, size = 24.dp)
            }
            Spacer(Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
fun TextInputDialog(
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var text by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.text_dialog_title)) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                placeholder = { Text(stringResource(R.string.text_dialog_hint)) },
                maxLines = 5,
                modifier = Modifier.fillMaxWidth().testTag("share_text_input"),
            )
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(text); onDismiss() },
                enabled = text.isNotBlank(),
                modifier = Modifier.testTag("add_text_confirm_button"),
            ) { Text(stringResource(R.string.action_add)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun TransferStateOverlays(
    transferState: TransferUiState,
    onAcceptIncoming: () -> Unit,
    onDeclineIncoming: () -> Unit,
    onCancelTransfer: () -> Unit,
    onOpenFile: (CompletedFileRef) -> Unit,
    onDismiss: () -> Unit,
    showInlineSendProgress: Boolean = false,
    showInlineReceiveInCard: Boolean = false,
) {
    when (transferState) {
        TransferUiState.Idle -> Unit

        is TransferUiState.IncomingDeclined -> {
            if (!showInlineReceiveInCard) {
                AlertDialog(
                    onDismissRequest = onDismiss,
                    icon = { SymbolIcon(MaterialSymbols.ERROR, contentDescription = null, size = 24.dp) },
                    title = { Text(transferState.offer.senderName) },
                    text = {
                        Text(
                            stringResource(
                                if (transferState.cancelledBySender) R.string.receive_cancelled_by_sender
                                else R.string.receive_declined
                            )
                        )
                    },
                    confirmButton = {
                        Button(onClick = onDismiss) { Text(stringResource(R.string.action_remove_card)) }
                    },
                )
            }
        }

        is TransferUiState.IncomingRequest -> {
            if (showInlineReceiveInCard) return
            ModalBottomSheet(onDismissRequest = onDeclineIncoming) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp)
                        .padding(bottom = 28.dp),
                ) {
                    Text(stringResource(R.string.incoming_title), style = MaterialTheme.typography.titleLarge)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        stringResource(R.string.incoming_from, transferState.offer.senderName),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(16.dp))

                    // 4-digit PIN confirmation block
                    Surface(
                        shape = RoundedCornerShape(20.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.padding(16.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.pin_label),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.height(8.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                transferState.offer.pinCode.forEach { digit ->
                                    Box(
                                        contentAlignment = Alignment.Center,
                                        modifier = Modifier
                                            .size(46.dp)
                                            .clip(RoundedCornerShape(14.dp))
                                            .background(MaterialTheme.colorScheme.primaryContainer),
                                    ) {
                                        Text(
                                            text = digit.toString(),
                                            style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    Spacer(Modifier.height(14.dp))

                    transferState.offer.files.take(5).forEach { file ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(vertical = 4.dp),
                        ) {
                            SymbolIcon(MaterialSymbols.DESCRIPTION, contentDescription = null, size = 18.dp)
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = if (file.parentFolder.isNotEmpty()) "${file.parentFolder}/${file.name}" else file.name,
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = FormatUtils.formatBytes(file.sizeBytes),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    Spacer(Modifier.height(20.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        OutlinedButton(
                            onClick = onDeclineIncoming,
                            modifier = Modifier.weight(1f).testTag("decline_transfer_button"),
                        ) { Text(stringResource(R.string.action_decline)) }
                        Button(
                            onClick = onAcceptIncoming,
                            modifier = Modifier.weight(1f).testTag("accept_transfer_button"),
                        ) { Text(stringResource(R.string.action_accept)) }
                    }
                }
            }
        }

        is TransferUiState.AwaitingAcceptance -> {
            if (!showInlineSendProgress) {
                ModalBottomSheet(onDismissRequest = onCancelTransfer) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 24.dp)
                            .padding(bottom = 28.dp),
                    ) {
                        Text(
                            text = transferState.peerName,
                            style = MaterialTheme.typography.titleLarge,
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = if (transferState.pinCode.isBlank()) {
                                stringResource(R.string.send_status_connecting)
                            } else {
                                stringResource(R.string.send_status_waiting)
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (transferState.pinCode.isNotBlank()) {
                            Spacer(Modifier.height(14.dp))
                            Surface(
                                shape = RoundedCornerShape(18.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            ) {
                                Text(
                                    text = stringResource(R.string.send_status_pin, transferState.pinCode),
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                                )
                            }
                        }
                        Spacer(Modifier.height(20.dp))
                        OutlinedButton(
                            onClick = onCancelTransfer,
                            modifier = Modifier.fillMaxWidth().testTag("cancel_waiting_button"),
                        ) {
                            Text(stringResource(R.string.action_cancel))
                        }
                    }
                }
            }
        }

        is TransferUiState.Transferring -> {
            if (showInlineSendProgress && transferState.direction == TransferDirection.SENDING) {
                return
            }
            if (showInlineReceiveInCard && transferState.direction == TransferDirection.RECEIVING) {
                return
            }
            ModalBottomSheet(onDismissRequest = {}) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp)
                        .padding(bottom = 28.dp),
                ) {
                    val title = if (transferState.direction == TransferDirection.SENDING) {
                        stringResource(R.string.transfer_sending, transferState.peerName)
                    } else {
                        stringResource(R.string.transfer_receiving, transferState.peerName)
                    }
                    Text(title, style = MaterialTheme.typography.titleLarge)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        transferState.currentFileName,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(20.dp))
                    // M3 Expressive wavy progress indicator
                    LinearWavyProgressIndicator(
                        progress = { transferState.progress },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(12.dp))
                    Row(
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            "${FormatUtils.formatBytes(transferState.completedBytes)} / ${FormatUtils.formatBytes(transferState.totalBytes)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            stringResource(
                                R.string.transfer_speed_eta,
                                FormatUtils.formatBytes(transferState.bytesPerSecond),
                                FormatUtils.formatDuration(transferState.etaSeconds),
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.height(20.dp))
                    OutlinedButton(
                        onClick = onCancelTransfer,
                        modifier = Modifier.fillMaxWidth().testTag("cancel_transfer_button"),
                    ) {
                        SymbolIcon(MaterialSymbols.CLOSE, contentDescription = null, size = 18.dp)
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.action_cancel))
                    }
                }
            }
        }

        is TransferUiState.Completed -> {
            if (showInlineReceiveInCard && transferState.direction == TransferDirection.RECEIVING) {
                return
            }
            ModalBottomSheet(onDismissRequest = onDismiss) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp)
                        .padding(bottom = 28.dp),
                ) {
                    SymbolIcon(
                        symbol = MaterialSymbols.CHECK_CIRCLE,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        size = 52.dp,
                    )
                    Spacer(Modifier.height(12.dp))
                    Text(stringResource(R.string.transfer_complete_title), style = MaterialTheme.typography.titleLarge)
                    Text(
                        text = if (transferState.direction == TransferDirection.SENDING) {
                            stringResource(R.string.transfer_complete_sent, transferState.peerName)
                        } else {
                            stringResource(R.string.transfer_complete_received, transferState.peerName)
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (transferState.files.any { it.sha256Hex.isNotEmpty() }) {
                        Spacer(Modifier.height(8.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            SymbolIcon(MaterialSymbols.VERIFIED_USER, contentDescription = null, size = 16.dp, tint = MaterialTheme.colorScheme.primary)
                            Spacer(Modifier.width(4.dp))
                            Text(
                                stringResource(R.string.transfer_checksum_verified),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                    Spacer(Modifier.height(20.dp))
                    val firstFile = transferState.files.firstOrNull { it.uri.toString().isNotEmpty() }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        if (firstFile != null) {
                            Button(
                                onClick = { onOpenFile(firstFile) },
                                modifier = Modifier.weight(1f).testTag("open_received_file_button"),
                            ) {
                                SymbolIcon(MaterialSymbols.OPEN_IN_NEW, contentDescription = null, size = 18.dp)
                                Spacer(Modifier.width(8.dp))
                                Text(stringResource(R.string.action_open_file))
                            }
                        }
                        OutlinedButton(
                            onClick = onDismiss,
                            modifier = Modifier.weight(1f).testTag("done_transfer_button"),
                        ) { Text(stringResource(R.string.action_done)) }
                    }
                }
            }
        }

        is TransferUiState.Error -> {
            if (showInlineReceiveInCard && transferState.offer != null) {
                return
            }
            AlertDialog(
                onDismissRequest = onDismiss,
                icon = { SymbolIcon(MaterialSymbols.ERROR, contentDescription = null, size = 24.dp) },
                title = { Text(stringResource(R.string.transfer_error_title)) },
                text = { Text(transferState.reason) },
                confirmButton = {
                    Button(onClick = onDismiss) { Text(stringResource(R.string.action_dismiss)) }
                },
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QrCodeBottomSheet(
    state: QrDialogState,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .padding(bottom = 32.dp),
        ) {
            Text(stringResource(R.string.qr_title), style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(6.dp))
            Text(
                stringResource(R.string.qr_subtitle),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(20.dp))
            if (state.bitmap != null && state.host != null) {
                Surface(
                    shape = RoundedCornerShape(24.dp),
                    color = Color.White,
                    tonalElevation = 2.dp,
                ) {
                    Image(
                        bitmap = state.bitmap.asImageBitmap(),
                        contentDescription = stringResource(R.string.cd_qr_code),
                        modifier = Modifier.size(220.dp).padding(16.dp),
                    )
                }
                Spacer(Modifier.height(12.dp))
                Text(
                    stringResource(R.string.qr_endpoint_label, state.deviceName, state.host, state.port),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Text(
                    stringResource(R.string.qr_no_wifi),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

@Composable
fun PermissionRationaleDialog(
    onAllow: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.perm_dialog_title)) },
        text = { Text(stringResource(R.string.perm_dialog_body)) },
        confirmButton = {
            Button(
                onClick = { onDismiss(); onAllow() },
                modifier = Modifier.testTag("permission_allow_button"),
            ) { Text(stringResource(R.string.perm_grant_button)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}

@Composable
fun HelpDialog(onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.help_title)) },
        text = {
            Text(
                text = stringResource(R.string.help_body),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.verticalScroll(rememberScrollState()),
            )
        },
        confirmButton = {
            Button(onClick = onDismiss) { Text(stringResource(R.string.action_close)) }
        },
    )
}

@Composable
fun MicroGMissingDialog(
    onDownload: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.microg_missing_title)) },
        text = { Text(stringResource(R.string.microg_missing_body)) },
        confirmButton = {
            Button(
                onClick = onDownload,
                modifier = Modifier.testTag("microg_download_button"),
            ) {
                Text(stringResource(R.string.action_download))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("microg_cancel_button"),
            ) {
                Text(stringResource(R.string.action_cancel))
            }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun MicroGReleasesBottomSheet(
    state: MicroGReleaseUiState,
    onDownloadAsset: (MicroGApkAsset) -> Unit,
    onOpenGitHub: (String) -> Unit,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp)
                .padding(bottom = 28.dp),
        ) {
            Text(
                text = stringResource(R.string.microg_releases_title),
                style = MaterialTheme.typography.titleLarge,
            )
            Spacer(Modifier.height(12.dp))

            when (state) {
                MicroGReleaseUiState.Loading -> {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 28.dp),
                    ) {
                        LoadingIndicator(modifier = Modifier.size(44.dp))
                        Spacer(Modifier.height(12.dp))
                        Text(
                            text = stringResource(R.string.microg_releases_loading),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                is MicroGReleaseUiState.Error -> {
                    Text(
                        text = stringResource(R.string.microg_releases_error),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                    Spacer(Modifier.height(16.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        OutlinedButton(
                            onClick = { onOpenGitHub(MicroGAuthHelper.MICROG_RE_RELEASES_URL) },
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(stringResource(R.string.action_open_github))
                        }
                        Button(
                            onClick = onRetry,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(stringResource(R.string.action_retry))
                        }
                    }
                }

                is MicroGReleaseUiState.Success -> {
                    if (state.release.versionTag.isNotBlank()) {
                        Text(
                            text = stringResource(R.string.microg_releases_version, state.release.versionTag),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Spacer(Modifier.height(12.dp))
                    }

                    if (state.release.apkAssets.isEmpty()) {
                        Text(
                            text = stringResource(R.string.microg_releases_empty),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(12.dp))
                        OutlinedButton(
                            onClick = { onOpenGitHub(state.release.releasePageUrl) },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(stringResource(R.string.action_open_github))
                        }
                    } else {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            state.release.apkAssets.forEach { asset ->
                                Surface(
                                    shape = RoundedCornerShape(20.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 14.dp, vertical = 12.dp),
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = asset.name,
                                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Medium),
                                                color = MaterialTheme.colorScheme.onSurface,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            if (asset.sizeBytes > 0L) {
                                                Spacer(Modifier.height(2.dp))
                                                Text(
                                                    text = FormatUtils.formatBytes(asset.sizeBytes),
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                )
                                            }
                                        }
                                        Spacer(Modifier.width(10.dp))
                                        Button(
                                            onClick = { onDownloadAsset(asset) },
                                            modifier = Modifier
                                                .defaultMinSize(minHeight = 48.dp)
                                                .testTag("microg_apk_download_${asset.name}"),
                                        ) {
                                            SymbolIcon(
                                                symbol = MaterialSymbols.DOWNLOAD,
                                                contentDescription = null,
                                                size = 18.dp,
                                            )
                                            Spacer(Modifier.width(6.dp))
                                            Text(stringResource(R.string.action_download))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(16.dp))
            Row(
                horizontalArrangement = Arrangement.End,
                modifier = Modifier.fillMaxWidth(),
            ) {
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                ) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        }
    }
}

@Composable
fun AccountProfileDialog(
    signedInEmail: String?,
    onManageGoogleAccount: () -> Unit,
    onSignInOrSwitch: () -> Unit,
    onSignOut: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primaryContainer),
                ) {
                    if (!signedInEmail.isNullOrBlank()) {
                        Text(
                            text = FormatUtils.initialLetter(signedInEmail),
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                    } else {
                        SymbolIcon(
                            symbol = MaterialSymbols.ACCOUNT_CIRCLE,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            size = 26.dp,
                        )
                    }
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = signedInEmail ?: stringResource(R.string.account_not_signed_in),
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = stringResource(
                            if (!signedInEmail.isNullOrBlank()) R.string.account_signed_in_via_microg
                            else R.string.account_microg_subtitle
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                if (!signedInEmail.isNullOrBlank()) {
                    OutlinedButton(
                        onClick = { onDismiss(); onManageGoogleAccount() },
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("profile_dialog_manage_google_button"),
                    ) {
                        SymbolIcon(
                            symbol = MaterialSymbols.MANAGE_ACCOUNTS,
                            contentDescription = null,
                            size = 20.dp,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = stringResource(R.string.action_manage_google_account),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    OutlinedButton(
                        onClick = { onDismiss(); onSignInOrSwitch() },
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("profile_dialog_switch_button"),
                    ) {
                        SymbolIcon(
                            symbol = MaterialSymbols.PERSON,
                            contentDescription = null,
                            size = 20.dp,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.action_switch_account))
                    }
                    TextButton(
                        onClick = { onDismiss(); onSignOut() },
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("profile_dialog_sign_out_button"),
                    ) {
                        SymbolIcon(
                            symbol = MaterialSymbols.LOGOUT,
                            contentDescription = null,
                            size = 20.dp,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.action_sign_out))
                    }
                } else {
                    Button(
                        onClick = { onDismiss(); onSignInOrSwitch() },
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("profile_dialog_sign_in_button"),
                    ) {
                        SymbolIcon(
                            symbol = MaterialSymbols.ACCOUNT_CIRCLE,
                            contentDescription = null,
                            size = 20.dp,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.action_sign_in))
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_close))
            }
        },
    )
}
