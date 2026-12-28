package com.example.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.quickdrop.protocol.DeviceType
import com.quickdrop.protocol.TransferOffer
import com.quickdrop.protocol.VisibilityMode
import com.quickdrop.service.CompletedFileRef
import com.quickdrop.service.TransferDirection
import com.quickdrop.service.TransferUiState
import com.quickdrop.service.UserSettings

@Composable
fun ReceiveScreen(
    settings: UserSettings,
    onOpenSettings: () -> Unit,
    onEnableVisibility: () -> Unit,
    modifier: Modifier = Modifier,
    transferState: TransferUiState = TransferUiState.Idle,
    onAcceptIncoming: () -> Unit = {},
    onDeclineIncoming: () -> Unit = {},
    onCancelTransfer: () -> Unit = {},
    onOpenFile: (CompletedFileRef) -> Unit = {},
    onDismissTransfer: () -> Unit = {},
) {
    val isVisible = settings.isCurrentlyVisible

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

        // Device card matching Receive.jpg: circular device icon with overlapping group badge
        Surface(
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(28.dp))
                .clickable(onClick = onOpenSettings)
                .testTag("receive_device_card"),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 18.dp),
            ) {
                Box(modifier = Modifier.size(56.dp)) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(50.dp)
                            .align(Alignment.CenterStart)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primaryContainer),
                    ) {
                        SymbolIcon(
                            symbol = MaterialSymbols.SMARTPHONE,
                            contentDescription = stringResource(R.string.cd_device_avatar),
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            size = 26.dp,
                        )
                    }
                    // Overlapping visibility badge (bottom-right)
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(24.dp)
                            .align(Alignment.BottomEnd)
                            .offset(x = (-2).dp, y = (-2).dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.surfaceContainer)
                            .padding(2.dp)
                            .clip(CircleShape)
                            .background(
                                if (isVisible) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.outline
                            ),
                    ) {
                        SymbolIcon(
                            symbol = if (isVisible) MaterialSymbols.GROUP else MaterialSymbols.VISIBILITY_OFF,
                            contentDescription = stringResource(R.string.cd_visibility_badge),
                            tint = if (isVisible) MaterialTheme.colorScheme.onPrimary
                            else MaterialTheme.colorScheme.surface,
                            size = 13.dp,
                        )
                    }
                }

                Spacer(Modifier.width(12.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = settings.deviceName,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = visibilitySubtitle(settings.visibilityMode, isVisible, settings.signedInEmail),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        Spacer(Modifier.height(28.dp))

        Text(
            text = stringResource(R.string.section_shared_with_you),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(start = 4.dp, bottom = 10.dp),
        )

        // Large "Shared with you" card: handles idle pulsing state AND inline incoming request/outcomes
        Surface(
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 240.dp)
                .testTag("ready_receive_card"),
        ) {
            when {
                transferState is TransferUiState.IncomingRequest -> {
                    IncomingRequestCardContent(
                        offer = transferState.offer,
                        onDecline = onDeclineIncoming,
                        onAccept = onAcceptIncoming,
                    )
                }

                transferState is TransferUiState.IncomingDeclined -> {
                    IncomingOutcomeCardContent(
                        senderName = transferState.offer.senderName,
                        senderDeviceType = transferState.offer.senderDeviceType,
                        statusText = stringResource(
                            if (transferState.cancelledBySender) R.string.receive_cancelled_by_sender
                            else R.string.receive_declined
                        ),
                        offer = transferState.offer,
                        isError = true,
                        onDismiss = onDismissTransfer,
                    )
                }

                transferState is TransferUiState.Transferring &&
                    transferState.direction == TransferDirection.RECEIVING -> {
                    IncomingReceivingCardContent(
                        state = transferState,
                        onCancel = onCancelTransfer,
                    )
                }

                transferState is TransferUiState.Completed &&
                    transferState.direction == TransferDirection.RECEIVING -> {
                    IncomingCompletedCardContent(
                        state = transferState,
                        onOpenFile = onOpenFile,
                        onDismiss = onDismissTransfer,
                    )
                }

                transferState is TransferUiState.Error && transferState.offer != null -> {
                    val offer = transferState.offer!!
                    IncomingOutcomeCardContent(
                        senderName = offer.senderName,
                        senderDeviceType = offer.senderDeviceType,
                        statusText = transferState.reason.ifBlank { stringResource(R.string.transfer_error_title) },
                        offer = offer,
                        isError = true,
                        onDismiss = onDismissTransfer,
                    )
                }

                isVisible -> {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 24.dp, vertical = 40.dp),
                    ) {
                        PulsingReceiveBadge()
                        Spacer(Modifier.height(24.dp))
                        Text(
                            text = stringResource(R.string.ready_to_receive),
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            textAlign = TextAlign.Center,
                        )
                    }
                }

                else -> {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 24.dp, vertical = 40.dp),
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(84.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                        ) {
                            SymbolIcon(
                                symbol = MaterialSymbols.GROUP,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                size = 38.dp,
                            )
                        }
                        Spacer(Modifier.height(20.dp))
                        Text(
                            text = stringResource(R.string.receiving_hidden_title),
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            textAlign = TextAlign.Center,
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = stringResource(R.string.receiving_hidden_hint),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                        Spacer(Modifier.height(18.dp))
                        Button(
                            onClick = onEnableVisibility,
                            modifier = Modifier.testTag("enable_visibility_button"),
                        ) {
                            SymbolIcon(
                                symbol = MaterialSymbols.VISIBILITY,
                                contentDescription = null,
                                size = 18.dp,
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(text = stringResource(R.string.turn_on_visibility))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun IncomingRequestCardContent(
    offer: TransferOffer,
    onDecline: () -> Unit,
    onAccept: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(20.dp)
            .testTag("inline_incoming_request_card"),
    ) {
        IncomingSenderHeader(
            senderName = offer.senderName,
            deviceType = offer.senderDeviceType,
            subtitle = stringResource(R.string.receive_accept_prompt),
        )

        Spacer(Modifier.height(16.dp))

        Text(
            text = stringResource(R.string.send_status_pin, offer.pinCode),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )

        Spacer(Modifier.height(14.dp))

        OfferPreviewInnerCard(
            offer = offer,
            trailingBadge = null,
        )

        Spacer(Modifier.height(18.dp))

        Row(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            OutlinedButton(
                onClick = onDecline,
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("decline_transfer_button"),
            ) {
                Text(stringResource(R.string.action_decline))
            }
            Button(
                onClick = onAccept,
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("accept_transfer_button"),
            ) {
                Text(stringResource(R.string.action_accept))
            }
        }
    }
}

@Composable
private fun IncomingOutcomeCardContent(
    senderName: String,
    senderDeviceType: DeviceType,
    statusText: String,
    offer: TransferOffer?,
    isError: Boolean,
    onDismiss: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(20.dp)
            .testTag("inline_incoming_outcome_card"),
    ) {
        IncomingSenderHeader(
            senderName = senderName,
            deviceType = senderDeviceType,
            subtitle = statusText,
        )

        Spacer(Modifier.height(16.dp))

        if (offer != null) {
            OfferPreviewInnerCard(
                offer = offer,
                trailingBadge = {
                    if (isError) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(26.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.error),
                        ) {
                            SymbolIcon(
                                symbol = MaterialSymbols.PRIORITY_HIGH,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onError,
                                size = 16.dp,
                            )
                        }
                    }
                },
            )
            Spacer(Modifier.height(18.dp))
        }

        OutlinedButton(
            onClick = onDismiss,
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp)
                .testTag("dismiss_receive_outcome_button"),
        ) {
            Text(stringResource(R.string.action_remove_card))
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun IncomingReceivingCardContent(
    state: TransferUiState.Transferring,
    onCancel: () -> Unit,
) {
    val pct = (state.progress * 100f).toInt()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(20.dp)
            .testTag("inline_incoming_receiving_card"),
    ) {
        IncomingSenderHeader(
            senderName = state.peerName,
            deviceType = state.peerDeviceType,
            subtitle = stringResource(R.string.receive_receiving_pct, pct),
        )

        Spacer(Modifier.height(16.dp))

        state.offer?.let { offer ->
            OfferPreviewInnerCard(offer = offer, trailingBadge = null)
            Spacer(Modifier.height(14.dp))
        }

        LinearWavyProgressIndicator(
            progress = { state.progress },
            modifier = Modifier.fillMaxWidth(),
        )

        Spacer(Modifier.height(10.dp))

        Row(
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = "${FormatUtils.formatBytes(state.completedBytes)} / ${FormatUtils.formatBytes(state.totalBytes)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = stringResource(
                    R.string.transfer_speed_eta,
                    FormatUtils.formatBytes(state.bytesPerSecond),
                    FormatUtils.formatDuration(state.etaSeconds),
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Spacer(Modifier.height(16.dp))

        OutlinedButton(
            onClick = onCancel,
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp)
                .testTag("cancel_transfer_button"),
        ) {
            Text(stringResource(R.string.action_cancel))
        }
    }
}

@Composable
private fun IncomingCompletedCardContent(
    state: TransferUiState.Completed,
    onOpenFile: (CompletedFileRef) -> Unit,
    onDismiss: () -> Unit,
) {
    val firstFile = state.files.firstOrNull { it.uri.toString().isNotEmpty() }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(20.dp)
            .testTag("inline_incoming_completed_card"),
    ) {
        IncomingSenderHeader(
            senderName = state.peerName,
            deviceType = state.offer?.senderDeviceType ?: DeviceType.UNKNOWN,
            subtitle = stringResource(R.string.receive_completed),
        )

        if (state.files.any { it.sha256Hex.isNotEmpty() }) {
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                SymbolIcon(
                    symbol = MaterialSymbols.VERIFIED_USER,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    size = 16.dp,
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = stringResource(R.string.transfer_checksum_verified),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }

        Spacer(Modifier.height(14.dp))

        state.offer?.let { offer ->
            OfferPreviewInnerCard(
                offer = offer,
                trailingBadge = {
                    SymbolIcon(
                        symbol = MaterialSymbols.CHECK_CIRCLE,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        size = 26.dp,
                    )
                },
            )
            Spacer(Modifier.height(18.dp))
        }

        Row(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            OutlinedButton(
                onClick = onDismiss,
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("done_transfer_button"),
            ) {
                Text(stringResource(R.string.action_remove_card))
            }
            if (firstFile != null) {
                Button(
                    onClick = { onOpenFile(firstFile) },
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("open_received_file_button"),
                ) {
                    SymbolIcon(
                        symbol = MaterialSymbols.OPEN_IN_NEW,
                        contentDescription = null,
                        size = 18.dp,
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.action_open_file))
                }
            }
        }
    }
}

@Composable
private fun IncomingSenderHeader(
    senderName: String,
    deviceType: DeviceType,
    subtitle: String,
) {
    val deviceSymbol = when (deviceType) {
        DeviceType.PHONE -> MaterialSymbols.SMARTPHONE
        DeviceType.TABLET -> MaterialSymbols.TABLET_ANDROID
        DeviceType.LAPTOP -> MaterialSymbols.LAPTOP
        DeviceType.UNKNOWN -> MaterialSymbols.DEVICES_OTHER
    }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(48.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primaryContainer),
        ) {
            SymbolIcon(
                symbol = deviceSymbol,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                size = 24.dp,
            )
        }
        Spacer(Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = senderName,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun OfferPreviewInnerCard(
    offer: TransferOffer,
    trailingBadge: (@Composable () -> Unit)?,
) {
    val (previewIcon, summaryText) = offerVisualAndSummary(offer)
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(width = 92.dp, height = 60.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(MaterialTheme.colorScheme.primaryContainer),
            ) {
                SymbolIcon(
                    symbol = previewIcon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    size = 28.dp,
                )
            }
            Spacer(Modifier.width(14.dp))
            Text(
                text = summaryText,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (trailingBadge != null) {
                Spacer(Modifier.width(10.dp))
                trailingBadge()
            }
        }
    }
}

@Composable
private fun offerVisualAndSummary(offer: TransferOffer): Pair<String, String> {
    val files = offer.files
    val texts = offer.texts
    if (files.isNotEmpty()) {
        val totalSize = FormatUtils.formatBytes(files.sumOf { it.sizeBytes })
        val allImages = files.all { it.mimeType.startsWith("image/", ignoreCase = true) }
        val allVideos = files.all { it.mimeType.startsWith("video/", ignoreCase = true) }
        val allAudio = files.all { it.mimeType.startsWith("audio/", ignoreCase = true) }
        return when {
            allImages -> MaterialSymbols.IMAGE to pluralStringResource(
                R.plurals.offer_item_image,
                files.size,
                files.size,
                totalSize,
            )
            allVideos -> MaterialSymbols.VIDEOCAM to pluralStringResource(
                R.plurals.offer_item_video,
                files.size,
                files.size,
                totalSize,
            )
            allAudio -> MaterialSymbols.AUDIO_FILE to pluralStringResource(
                R.plurals.offer_item_audio,
                files.size,
                files.size,
                totalSize,
            )
            else -> MaterialSymbols.DESCRIPTION to pluralStringResource(
                R.plurals.offer_item_generic,
                files.size,
                files.size,
                totalSize,
            )
        }
    }
    if (texts.isNotEmpty()) {
        val allLinks = texts.all { it.isUrl }
        return if (allLinks) {
            MaterialSymbols.LINK to pluralStringResource(R.plurals.offer_item_link, texts.size, texts.size)
        } else {
            MaterialSymbols.DESCRIPTION to pluralStringResource(R.plurals.offer_item_text, texts.size, texts.size)
        }
    }
    return MaterialSymbols.DESCRIPTION to pluralStringResource(
        R.plurals.offer_item_generic,
        1,
        1,
        FormatUtils.formatBytes(offer.totalBytes),
    )
}

@Composable
private fun PulsingReceiveBadge() {
    val infinite = rememberInfiniteTransition(label = "receive_pulse")
    val outerScale by infinite.animateFloat(
        initialValue = 0.88f,
        targetValue = 1.28f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1900, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "pulse_scale",
    )
    val outerAlpha by infinite.animateFloat(
        initialValue = 0.38f,
        targetValue = 0.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1900, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "pulse_alpha",
    )
    val innerScale by infinite.animateFloat(
        initialValue = 0.96f,
        targetValue = 1.05f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1200, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "inner_scale",
    )

    val cd = stringResource(R.string.cd_ready_to_receive)
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(116.dp)
            .semantics { contentDescription = cd },
    ) {
        Box(
            modifier = Modifier
                .size(92.dp)
                .scale(outerScale)
                .alpha(outerAlpha)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primaryContainer),
        )
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(84.dp)
                .scale(innerScale)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.secondaryContainer),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(56.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primaryContainer),
            ) {
                SymbolIcon(
                    symbol = MaterialSymbols.SWAP_HORIZ,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    size = 30.dp,
                )
            }
        }
    }
}

@Composable
fun visibilitySubtitle(
    mode: VisibilityMode,
    isCurrentlyVisible: Boolean,
    signedInEmail: String? = null,
): String = when {
    !isCurrentlyVisible || mode == VisibilityMode.HIDDEN -> stringResource(R.string.visibility_hidden)
    mode == VisibilityMode.YOUR_DEVICES && !signedInEmail.isNullOrBlank() ->
        stringResource(R.string.visibility_your_devices_summary, signedInEmail)
    mode == VisibilityMode.EVERYONE_10_MIN -> stringResource(R.string.visibility_temp_everyone)
    else -> stringResource(R.string.visibility_always)
}
