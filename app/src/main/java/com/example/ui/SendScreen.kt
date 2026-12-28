package com.example.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.quickdrop.protocol.DeviceType
import com.quickdrop.protocol.NearbyEndpoint
import com.quickdrop.service.SelectedShareItem
import com.quickdrop.service.SendHandshakeStage
import com.quickdrop.service.TransferDirection
import com.quickdrop.service.TransferUiState
import com.quickdrop.service.UserSettings

sealed interface DeviceTransferStatus {
    data object Idle : DeviceTransferStatus
    data object Connecting : DeviceTransferStatus
    data class WaitingForAccept(
        val pinCode: String,
        val stage: SendHandshakeStage = SendHandshakeStage.WAITING_ACCEPT,
    ) : DeviceTransferStatus
    data class Sending(
        val progress: Float,
        val bytesPerSecond: Long,
        val etaSeconds: Long,
    ) : DeviceTransferStatus
}

fun resolveDeviceTransferStatus(
    endpoint: NearbyEndpoint,
    transferState: TransferUiState,
): DeviceTransferStatus = when (transferState) {
    is TransferUiState.AwaitingAcceptance -> {
        if (matchesPeer(endpoint, transferState.peerEndpointId, transferState.peerHost, transferState.peerPort, transferState.peerName)) {
            if (transferState.pinCode.isBlank()) DeviceTransferStatus.Connecting
            else DeviceTransferStatus.WaitingForAccept(transferState.pinCode, transferState.stage)
        } else {
            DeviceTransferStatus.Idle
        }
    }
    is TransferUiState.Transferring -> {
        if (transferState.direction == TransferDirection.SENDING &&
            matchesPeer(endpoint, transferState.peerEndpointId, transferState.peerHost, transferState.peerPort, transferState.peerName)
        ) {
            DeviceTransferStatus.Sending(
                progress = transferState.progress,
                bytesPerSecond = transferState.bytesPerSecond,
                etaSeconds = transferState.etaSeconds,
            )
        } else {
            DeviceTransferStatus.Idle
        }
    }
    else -> DeviceTransferStatus.Idle
}

private fun matchesPeer(
    endpoint: NearbyEndpoint,
    peerEndpointId: String,
    peerHost: String,
    peerPort: Int,
    peerName: String,
): Boolean = (peerEndpointId.isNotEmpty() && endpoint.endpointId == peerEndpointId) ||
    (peerPort > 0 && endpoint.host == peerHost && endpoint.port == peerPort) ||
    (peerName.isNotEmpty() && endpoint.displayName == peerName)

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SendScreen(
    settings: UserSettings,
    selectedItems: List<SelectedShareItem>,
    endpoints: List<NearbyEndpoint>,
    isDiscovering: Boolean,
    transferState: TransferUiState,
    onOpenSettings: () -> Unit,
    onOpenPicker: () -> Unit,
    onClearItems: () -> Unit,
    onOpenQr: () -> Unit,
    onRetryScan: () -> Unit,
    onEndpointClick: (NearbyEndpoint) -> Unit,
    onCancelTransfer: () -> Unit,
    modifier: Modifier = Modifier,
    nearbyPhoneSignalCount: Int = 0,
    nearbyBlePhoneNames: List<String> = emptyList(),
    isBluetoothEnabled: Boolean = true,
) {
    val hasFiles = selectedItems.isNotEmpty()
    val imageItems = remember(selectedItems) { ImagePreviewUtils.filterImageItems(selectedItems) }
    val totalBytes = selectedItems.sumOf { it.sizeBytes }
    val isBusySending = transferState is TransferUiState.AwaitingAcceptance ||
        (transferState is TransferUiState.Transferring && transferState.direction == TransferDirection.SENDING)
    var filesExpanded by remember(hasFiles) { mutableStateOf(false) }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
    ) {
        Text(
            text = stringResource(R.string.section_device_name),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(start = 4.dp, bottom = 10.dp),
        )

        // Device card matching Send.jpg: initial letter avatar + device name + visibility status (no email!)
        Surface(
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(28.dp))
                .clickable(onClick = onOpenSettings)
                .testTag("send_device_card"),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 18.dp),
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primaryContainer),
                ) {
                    Text(
                        text = FormatUtils.initialLetter(settings.deviceName),
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }

                Spacer(Modifier.width(16.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = settings.deviceName,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = visibilitySubtitle(
                            settings.visibilityMode,
                            settings.isCurrentlyVisible,
                            settings.signedInEmail,
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        Spacer(Modifier.height(14.dp))

        // File selector / Selected files card matching reference screenshots
        Surface(
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("select_files_card"),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 18.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .background(
                                if (hasFiles) MaterialTheme.colorScheme.surfaceContainerHighest
                                else MaterialTheme.colorScheme.primaryContainer
                            ),
                    ) {
                        SymbolIcon(
                            symbol = if (hasFiles) MaterialSymbols.CHECK else MaterialSymbols.ATTACH_FILE,
                            contentDescription = stringResource(R.string.cd_select_files),
                            tint = if (hasFiles) MaterialTheme.colorScheme.onSurface
                            else MaterialTheme.colorScheme.onPrimaryContainer,
                            size = 24.dp,
                        )
                    }

                    Spacer(Modifier.width(16.dp))

                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(
                                if (hasFiles) R.string.card_selected_files_title
                                else R.string.card_choose_files_title
                            ),
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = if (!hasFiles) {
                                stringResource(R.string.card_choose_files_empty)
                            } else if (filesExpanded) {
                                pluralStringResource(
                                    R.plurals.selected_items_summary,
                                    selectedItems.size,
                                    selectedItems.size,
                                    FormatUtils.formatBytes(totalBytes),
                                )
                            } else {
                                pluralStringResource(
                                    R.plurals.selected_items_count,
                                    selectedItems.size,
                                    selectedItems.size,
                                )
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    if (hasFiles) {
                        Spacer(Modifier.width(8.dp))
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.surfaceContainerHighest,
                        ) {
                            IconButton(
                                onClick = { filesExpanded = !filesExpanded },
                                modifier = Modifier.testTag("expand_selected_files_button"),
                            ) {
                                SymbolIcon(
                                    symbol = if (filesExpanded) MaterialSymbols.KEYBOARD_ARROW_UP else MaterialSymbols.KEYBOARD_ARROW_DOWN,
                                    contentDescription = stringResource(
                                        if (filesExpanded) R.string.cd_collapse_files else R.string.cd_expand_files
                                    ),
                                    tint = MaterialTheme.colorScheme.onSurface,
                                    size = 24.dp,
                                )
                            }
                        }
                    }
                }

                if (hasFiles && imageItems.isNotEmpty()) {
                    Spacer(Modifier.height(14.dp))
                    ImagePreviewStrip(
                        images = imageItems,
                        singleHeight = 152.dp,
                        multiSize = 84.dp,
                        cornerRadius = 18.dp,
                        testTagPrefix = "send_image_preview",
                    )
                }

                AnimatedVisibility(visible = hasFiles && filesExpanded) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 14.dp),
                    ) {
                        selectedItems.take(6).forEach { item ->
                            val isImage = item.uri != null && !item.isTextOrUrl &&
                                ImagePreviewUtils.isImageFile(item.mimeType, item.displayName)
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                            ) {
                                if (isImage && item.uri != null) {
                                    ImageThumbnailBox(
                                        uri = item.uri!!,
                                        contentDescription = item.displayName,
                                        size = 32.dp,
                                        cornerRadius = 8.dp,
                                    )
                                } else {
                                    SymbolIcon(
                                        symbol = MaterialSymbols.DESCRIPTION,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        size = 18.dp,
                                    )
                                }
                                Spacer(Modifier.width(10.dp))
                                Text(
                                    text = if (item.parentFolder.isNotEmpty()) "${item.parentFolder}/${item.displayName}" else item.displayName,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = FormatUtils.formatBytes(item.sizeBytes),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }

                Spacer(Modifier.height(18.dp))

                Row(
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    if (hasFiles) {
                        TextButton(
                            onClick = onClearItems,
                            enabled = !isBusySending,
                            modifier = Modifier.testTag("clear_files_button"),
                        ) {
                            SymbolIcon(
                                symbol = MaterialSymbols.DELETE,
                                contentDescription = null,
                                size = 18.dp,
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.action_clear_files))
                        }
                        if (!isBusySending) {
                            Spacer(Modifier.width(4.dp))
                            TextButton(
                                onClick = onOpenPicker,
                                modifier = Modifier.testTag("select_files_button"),
                            ) {
                                Text(stringResource(R.string.action_change))
                            }
                        }
                    } else {
                        Button(
                            onClick = onOpenPicker,
                            modifier = Modifier.testTag("select_files_button"),
                        ) {
                            Text(
                                text = stringResource(R.string.action_select),
                                modifier = Modifier.padding(horizontal = 8.dp),
                            )
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(28.dp))

        Text(
            text = stringResource(R.string.section_send_nearby),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(start = 4.dp, bottom = 10.dp),
        )

        // Nearby devices card matching Send.jpg & waiting/sending reference screenshots
        Surface(
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 216.dp)
                .alpha(if (hasFiles) 1f else 0.45f)
                .testTag("nearby_devices_card"),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
            ) {
                // Top row with scan status, refresh button, and QR tonal pill button
                Row(
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    if (isDiscovering && endpoints.isNotEmpty() && !isBusySending) {
                        LoadingIndicator(modifier = Modifier.size(28.dp))
                        Spacer(Modifier.width(4.dp))
                    }
                    if (!isBusySending) {
                        IconButton(
                            onClick = onRetryScan,
                            modifier = Modifier.testTag("refresh_scan_button"),
                        ) {
                            SymbolIcon(
                                symbol = MaterialSymbols.REFRESH,
                                contentDescription = stringResource(R.string.action_retry),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                size = 24.dp,
                            )
                        }
                        Spacer(Modifier.width(4.dp))
                    }
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.primaryContainer,
                        modifier = Modifier
                            .clip(CircleShape)
                            .clickable(enabled = true, onClick = onOpenQr)
                            .testTag("qr_code_button"),
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier.size(width = 64.dp, height = 48.dp),
                        ) {
                            SymbolIcon(
                                symbol = MaterialSymbols.QR_CODE_2,
                                contentDescription = stringResource(R.string.cd_qr_code),
                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                size = 22.dp,
                            )
                        }
                    }
                }

                Spacer(Modifier.height(10.dp))

                when {
                    endpoints.isNotEmpty() -> {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(20.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState(), enabled = hasFiles)
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                        ) {
                            endpoints.forEach { endpoint ->
                                val status = resolveDeviceTransferStatus(endpoint, transferState)
                                val isActiveItem = status != DeviceTransferStatus.Idle
                                val itemEnabled = hasFiles && (!isBusySending || isActiveItem)
                                NearbyDeviceItem(
                                    endpoint = endpoint,
                                    enabled = itemEnabled,
                                    status = status,
                                    dimmed = isBusySending && !isActiveItem,
                                    onClick = {
                                        if (isActiveItem) onCancelTransfer()
                                        else onEndpointClick(endpoint)
                                    },
                                )
                            }
                        }

                        // Compact live telemetry & cancel affordance while waiting or actively sending
                        AnimatedVisibility(visible = isBusySending) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 8.dp, end = 4.dp, top = 8.dp),
                            ) {
                                val footerText = when (transferState) {
                                    is TransferUiState.Transferring -> {
                                        val pct = (transferState.progress * 100f).toInt()
                                        if (transferState.bytesPerSecond > 0L) {
                                            stringResource(
                                                R.string.send_inline_progress,
                                                pct,
                                                FormatUtils.formatBytes(transferState.bytesPerSecond),
                                            )
                                        } else {
                                            stringResource(R.string.send_status_sending)
                                        }
                                    }
                                    else -> stringResource(R.string.send_tap_to_cancel)
                                }
                                Text(
                                    text = footerText,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                TextButton(
                                    onClick = onCancelTransfer,
                                    modifier = Modifier.testTag("inline_cancel_send_button"),
                                ) {
                                    SymbolIcon(
                                        symbol = MaterialSymbols.CLOSE,
                                        contentDescription = null,
                                        size = 16.dp,
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    Text(stringResource(R.string.action_cancel))
                                }
                            }
                        }
                    }
                    isDiscovering -> {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 24.dp),
                        ) {
                            LoadingIndicator(modifier = Modifier.size(48.dp))
                            Spacer(Modifier.height(12.dp))
                            Text(
                                text = stringResource(R.string.nearby_searching),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                    else -> {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 12.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.nearby_empty_title),
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                textAlign = TextAlign.Center,
                            )
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = stringResource(R.string.nearby_empty_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                            )
                            Spacer(Modifier.height(8.dp))
                            IconButton(
                                onClick = onRetryScan,
                                enabled = hasFiles,
                                modifier = Modifier.testTag("retry_scan_button"),
                            ) {
                                SymbolIcon(
                                    symbol = MaterialSymbols.REFRESH,
                                    contentDescription = stringResource(R.string.action_retry),
                                    tint = MaterialTheme.colorScheme.primary,
                                    size = 24.dp,
                                )
                            }
                        }
                    }
                }

                if (!isBusySending) {
                    val hintMessage = when {
                        nearbyBlePhoneNames.isNotEmpty() -> stringResource(
                            R.string.nearby_ble_named_hint,
                            nearbyBlePhoneNames.joinToString(", "),
                        )
                        nearbyPhoneSignalCount > 0 -> stringResource(
                            R.string.nearby_ble_detected_hint,
                            nearbyPhoneSignalCount,
                        )
                        !isBluetoothEnabled -> stringResource(R.string.nearby_bluetooth_off_hint)
                        else -> null
                    }
                    if (hintMessage != null) {
                        Spacer(Modifier.height(10.dp))
                        Text(
                            text = hintMessage,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 8.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun NearbyDeviceItem(
    endpoint: NearbyEndpoint,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    status: DeviceTransferStatus = DeviceTransferStatus.Idle,
    dimmed: Boolean = false,
) {
    val deviceSymbol = when (endpoint.deviceType) {
        DeviceType.PHONE -> MaterialSymbols.SMARTPHONE
        DeviceType.TABLET -> MaterialSymbols.TABLET_ANDROID
        DeviceType.LAPTOP -> MaterialSymbols.LAPTOP
        DeviceType.UNKNOWN -> MaterialSymbols.DEVICES_OTHER
    }
    val typeLabel = when (endpoint.deviceType) {
        DeviceType.PHONE -> stringResource(R.string.device_type_phone)
        DeviceType.TABLET -> stringResource(R.string.device_type_tablet)
        DeviceType.LAPTOP -> stringResource(R.string.device_type_laptop)
        DeviceType.UNKNOWN -> stringResource(R.string.device_type_unknown)
    }
    val isActive = status != DeviceTransferStatus.Idle

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier
            .width(104.dp)
            .alpha(if (dimmed) 0.45f else 1f)
            .clip(RoundedCornerShape(18.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(vertical = 4.dp, horizontal = 4.dp)
            .testTag("nearby_device_${endpoint.endpointId}"),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.size(80.dp),
        ) {
            when (status) {
                DeviceTransferStatus.Idle -> Unit
                DeviceTransferStatus.Connecting,
                is DeviceTransferStatus.WaitingForAccept,
                -> {
                    CircularProgressIndicator(
                        strokeWidth = 4.dp,
                        strokeCap = StrokeCap.Round,
                        trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(76.dp),
                    )
                }
                is DeviceTransferStatus.Sending -> {
                    val animatedProgress by animateFloatAsState(
                        targetValue = status.progress.coerceIn(0.06f, 1f),
                        animationSpec = spring(stiffness = 220f),
                        label = "send_ring_progress",
                    )
                    CircularProgressIndicator(
                        progress = { animatedProgress },
                        strokeWidth = 4.dp,
                        strokeCap = StrokeCap.Round,
                        trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(76.dp),
                    )
                }
            }

            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(if (isActive) 58.dp else 64.dp)
                    .clip(CircleShape)
                    .background(
                        if (isActive) MaterialTheme.colorScheme.primaryContainer
                        else MaterialTheme.colorScheme.surfaceContainerHighest
                    ),
            ) {
                SymbolIcon(
                    symbol = deviceSymbol,
                    contentDescription = typeLabel,
                    tint = if (isActive) MaterialTheme.colorScheme.onPrimaryContainer
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                    size = if (isActive) 28.dp else 30.dp,
                )
            }
        }

        Spacer(Modifier.height(6.dp))

        // Edge-fading scrolling device name matching reference screenshots
        Text(
            text = endpoint.displayName,
            style = MaterialTheme.typography.labelLarge.copy(
                fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Medium
            ),
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier
                .fillMaxWidth()
                .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
                .drawWithContent {
                    drawContent()
                    drawRect(
                        brush = Brush.horizontalGradient(
                            0f to if (isActive) Color.Transparent else Color.Black,
                            0.12f to Color.Black,
                            0.82f to Color.Black,
                            1f to Color.Transparent,
                        ),
                        blendMode = BlendMode.DstIn,
                    )
                }
                .then(if (isActive) Modifier.basicMarquee(iterations = Int.MAX_VALUE) else Modifier),
            textAlign = TextAlign.Center,
        )

        Spacer(Modifier.height(2.dp))

        when (status) {
            DeviceTransferStatus.Idle -> {
                Text(
                    text = typeLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
            DeviceTransferStatus.Connecting -> {
                Text(
                    text = stringResource(R.string.send_status_connecting),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    textAlign = TextAlign.Center,
                )
            }
            is DeviceTransferStatus.WaitingForAccept -> {
                Text(
                    text = stringResource(R.string.send_status_pin, status.pinCode),
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = stringResource(
                        if (status.stage == SendHandshakeStage.EXCHANGING_KEYS) R.string.send_status_exchanging_keys
                        else R.string.send_status_waiting
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    textAlign = TextAlign.Center,
                )
            }
            is DeviceTransferStatus.Sending -> {
                Text(
                    text = stringResource(R.string.send_status_sending),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}
