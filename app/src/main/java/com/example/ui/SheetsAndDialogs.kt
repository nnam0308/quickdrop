package com.example.ui

import android.graphics.Color as AndroidColor
import android.os.Build
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import com.example.R
import com.quickdrop.protocol.SupportedLanguages
import com.quickdrop.service.CompletedFileRef
import com.quickdrop.service.TransferDirection
import com.quickdrop.service.TransferUiState
import java.util.Locale
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class FloatingDismiss internal constructor(
    private val action: (afterClose: () -> Unit) -> Unit,
) {
    operator fun invoke(afterClose: () -> Unit = {}) = action(afterClose)
}

/**
 * Shared floating rounded popup container used across all dialogs and sheets in QuickDrop.
 * Renders a bottom-anchored floating Material 3 Expressive card with slide-up/fade animation,
 * transparent system navigation bar insets, and keyboard (IME) awareness.
 */
@Composable
fun FloatingPopupContainer(
    onDismiss: () -> Unit,
    dismissOnClickOutside: Boolean = true,
    dismissOnBackPress: Boolean = true,
    animationKey: Any = Unit,
    cardTestTag: String? = null,
    content: @Composable ColumnScope.(dismissAnimated: FloatingDismiss) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val currentOnDismiss by rememberUpdatedState(onDismiss)
    var visible by remember(animationKey) { mutableStateOf(false) }
    var isClosing by remember(animationKey) { mutableStateOf(false) }
    val emphasizedDecelerate = remember { CubicBezierEasing(0.05f, 0.7f, 0.1f, 1.0f) }
    val emphasizedAccelerate = remember { CubicBezierEasing(0.3f, 0.0f, 0.8f, 0.15f) }

    fun dismissAnimated(afterClose: () -> Unit = {}) {
        if (isClosing) return
        isClosing = true
        visible = false
        scope.launch {
            delay(210L)
            afterClose()
            currentOnDismiss()
        }
    }

    LaunchedEffect(animationKey) {
        visible = true
    }

    Dialog(
        onDismissRequest = {
            if (dismissOnBackPress) dismissAnimated()
        },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
            dismissOnBackPress = dismissOnBackPress,
            dismissOnClickOutside = false,
        ),
    ) {
        val view = LocalView.current
        SideEffect {
            val dialogWindow = (view.parent as? DialogWindowProvider)?.window
            if (dialogWindow != null) {
                @Suppress("DEPRECATION")
                dialogWindow.navigationBarColor = AndroidColor.TRANSPARENT
                @Suppress("DEPRECATION")
                dialogWindow.statusBarColor = AndroidColor.TRANSPARENT
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    dialogWindow.isNavigationBarContrastEnforced = false
                    dialogWindow.isStatusBarContrastEnforced = false
                }
            }
        }

        Box(modifier = Modifier.fillMaxSize()) {
            AnimatedVisibility(
                visible = visible,
                enter = fadeIn(animationSpec = tween(220, easing = emphasizedDecelerate)),
                exit = fadeOut(animationSpec = tween(180, easing = emphasizedAccelerate)),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.42f))
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = {
                                if (dismissOnClickOutside) dismissAnimated()
                            },
                        ),
                )
            }

            AnimatedVisibility(
                visible = visible,
                enter = slideInVertically(
                    initialOffsetY = { fullHeight -> fullHeight + 96 },
                    animationSpec = tween(320, easing = emphasizedDecelerate),
                ) + fadeIn(animationSpec = tween(220, easing = emphasizedDecelerate)),
                exit = slideOutVertically(
                    targetOffsetY = { fullHeight -> fullHeight + 96 },
                    animationSpec = tween(200, easing = emphasizedAccelerate),
                ) + fadeOut(animationSpec = tween(160, easing = emphasizedAccelerate)),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .windowInsetsPadding(WindowInsets.statusBars)
                    .windowInsetsPadding(WindowInsets.navigationBars)
                    .imePadding()
                    .padding(horizontal = 16.dp, vertical = 16.dp),
            ) {
                val baseModifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 520.dp)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    )
                Surface(
                    shape = RoundedCornerShape(28.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    tonalElevation = 6.dp,
                    shadowElevation = 10.dp,
                    border = BorderStroke(
                        width = 1.dp,
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.28f),
                    ),
                    modifier = if (cardTestTag != null) baseModifier.testTag(cardTestTag) else baseModifier,
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 20.dp),
                    ) {
                        content(remember(animationKey) { FloatingDismiss(::dismissAnimated) })
                    }
                }
            }
        }
    }
}

@Composable
fun SharePickerBottomSheet(
    onDismiss: () -> Unit,
    onPickFiles: () -> Unit,
    onPickFolder: () -> Unit,
    onPickTextOrLink: () -> Unit,
) {
    FloatingPopupContainer(
        onDismiss = onDismiss,
        cardTestTag = "picker_floating_popup",
    ) { dismissAnimated ->
        Text(
            text = stringResource(R.string.picker_title),
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.padding(bottom = 16.dp),
        )
        PickerRow(
            symbol = MaterialSymbols.DRAFT,
            title = stringResource(R.string.picker_files),
            subtitle = stringResource(R.string.picker_files_desc),
            onClick = { dismissAnimated { onPickFiles() } },
            testTag = "picker_files_option",
        )
        Spacer(Modifier.height(10.dp))
        PickerRow(
            symbol = MaterialSymbols.FOLDER,
            title = stringResource(R.string.picker_folder),
            subtitle = stringResource(R.string.picker_folder_desc),
            onClick = { dismissAnimated { onPickFolder() } },
            testTag = "picker_folder_option",
        )
        Spacer(Modifier.height(10.dp))
        PickerRow(
            symbol = MaterialSymbols.LINK,
            title = stringResource(R.string.picker_text_link),
            subtitle = stringResource(R.string.picker_text_link_desc),
            onClick = { dismissAnimated { onPickTextOrLink() } },
            testTag = "picker_text_option",
        )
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
    FloatingPopupContainer(
        onDismiss = onDismiss,
        cardTestTag = "text_input_floating_popup",
    ) { dismissAnimated ->
        Text(
            text = stringResource(R.string.text_dialog_title),
            style = MaterialTheme.typography.titleLarge,
        )
        Spacer(Modifier.height(14.dp))
        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            placeholder = { Text(stringResource(R.string.text_dialog_hint)) },
            shape = RoundedCornerShape(16.dp),
            maxLines = 5,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("share_text_input"),
        )
        Spacer(Modifier.height(18.dp))
        Row(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            OutlinedButton(
                onClick = { dismissAnimated() },
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 48.dp),
            ) {
                Text(stringResource(R.string.action_cancel))
            }
            Button(
                onClick = {
                    val value = text
                    dismissAnimated { onConfirm(value) }
                },
                enabled = text.isNotBlank(),
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("add_text_confirm_button"),
            ) {
                Text(stringResource(R.string.action_add))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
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
                FloatingPopupContainer(
                    onDismiss = onDismiss,
                    animationKey = transferState,
                    cardTestTag = "declined_floating_popup",
                ) { dismissAnimated ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(48.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.errorContainer),
                        ) {
                            SymbolIcon(
                                symbol = MaterialSymbols.ERROR,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onErrorContainer,
                                size = 24.dp,
                            )
                        }
                        Spacer(Modifier.width(14.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = transferState.offer.senderName,
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                            )
                            Text(
                                text = stringResource(
                                    if (transferState.cancelledBySender) R.string.receive_cancelled_by_sender
                                    else R.string.receive_declined
                                ),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    Spacer(Modifier.height(18.dp))
                    Button(
                        onClick = { dismissAnimated() },
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp),
                    ) {
                        Text(stringResource(R.string.action_remove_card))
                    }
                }
            }
        }

        is TransferUiState.IncomingRequest -> {
            if (showInlineReceiveInCard) return
            FloatingPopupContainer(
                onDismiss = onDeclineIncoming,
                animationKey = transferState,
                cardTestTag = "incoming_floating_popup",
            ) { dismissAnimated ->
                Text(stringResource(R.string.incoming_title), style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.height(4.dp))
                Text(
                    stringResource(R.string.incoming_from, transferState.offer.senderName),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(16.dp))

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
                        onClick = { dismissAnimated() },
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("decline_transfer_button"),
                    ) {
                        Text(stringResource(R.string.action_decline))
                    }
                    Button(
                        onClick = { onAcceptIncoming() },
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

        is TransferUiState.AwaitingAcceptance -> {
            if (!showInlineSendProgress) {
                FloatingPopupContainer(
                    onDismiss = onCancelTransfer,
                    animationKey = transferState.peerEndpointId,
                    cardTestTag = "awaiting_floating_popup",
                ) { dismissAnimated ->
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.fillMaxWidth(),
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
                            onClick = { dismissAnimated() },
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("cancel_waiting_button"),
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
            FloatingPopupContainer(
                onDismiss = {},
                dismissOnClickOutside = false,
                dismissOnBackPress = false,
                animationKey = "${transferState.peerName}_${transferState.direction}",
                cardTestTag = "transferring_floating_popup",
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
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("cancel_transfer_button"),
                ) {
                    SymbolIcon(MaterialSymbols.CLOSE, contentDescription = null, size = 18.dp)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.action_cancel))
                }
            }
        }

        is TransferUiState.Completed -> {
            FloatingCompletedPopup(
                state = transferState,
                onOpenFile = onOpenFile,
                onDismiss = onDismiss,
            )
        }

        is TransferUiState.Error -> {
            if (showInlineReceiveInCard && transferState.offer != null) {
                return
            }
            FloatingPopupContainer(
                onDismiss = onDismiss,
                animationKey = transferState,
                cardTestTag = "error_floating_popup",
            ) { dismissAnimated ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.errorContainer),
                    ) {
                        SymbolIcon(
                            symbol = MaterialSymbols.ERROR,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onErrorContainer,
                            size = 24.dp,
                        )
                    }
                    Spacer(Modifier.width(14.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.transfer_error_title),
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        )
                        Text(
                            text = transferState.reason,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Spacer(Modifier.height(18.dp))
                Button(
                    onClick = { dismissAnimated() },
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp),
                ) {
                    Text(stringResource(R.string.action_dismiss))
                }
            }
        }
    }
}

/**
 * Floating rounded completed-transfer popup anchored near the bottom of the screen
 * with a slide-up entrance animation and image-only thumbnail preview strip.
 */
@Composable
private fun FloatingCompletedPopup(
    state: TransferUiState.Completed,
    onOpenFile: (CompletedFileRef) -> Unit,
    onDismiss: () -> Unit,
) {
    val imageItems = remember(state.files) { ImagePreviewUtils.filterImageFiles(state.files) }
    val firstFile = state.files.firstOrNull { it.uri.toString().isNotEmpty() }

    FloatingPopupContainer(
        onDismiss = onDismiss,
        animationKey = state,
        cardTestTag = "completed_floating_popup",
    ) { dismissAnimated ->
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
                    symbol = MaterialSymbols.CHECK_CIRCLE,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    size = 26.dp,
                )
            }
            Spacer(Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.transfer_complete_title),
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = if (state.direction == TransferDirection.SENDING) {
                        stringResource(R.string.transfer_complete_sent, state.peerName)
                    } else {
                        stringResource(R.string.transfer_complete_received, state.peerName)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        if (state.files.any { it.sha256Hex.isNotEmpty() }) {
            Spacer(Modifier.height(10.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                SymbolIcon(
                    symbol = MaterialSymbols.VERIFIED_USER,
                    contentDescription = null,
                    size = 16.dp,
                    tint = MaterialTheme.colorScheme.primary,
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = stringResource(R.string.transfer_checksum_verified),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }

        if (imageItems.isNotEmpty()) {
            Spacer(Modifier.height(14.dp))
            ImagePreviewStrip(
                images = imageItems,
                singleHeight = 164.dp,
                multiSize = 88.dp,
                cornerRadius = 18.dp,
                testTagPrefix = "completed_in_app_image_preview",
            )
        }

        Spacer(Modifier.height(18.dp))

        Row(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            OutlinedButton(
                onClick = { dismissAnimated() },
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("done_transfer_button"),
            ) {
                Text(stringResource(R.string.action_done))
            }
            if (firstFile != null) {
                Button(
                    onClick = { dismissAnimated { onOpenFile(firstFile) } },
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
fun QrCodeBottomSheet(
    state: QrDialogState,
    onDismiss: () -> Unit,
) {
    FloatingPopupContainer(
        onDismiss = onDismiss,
        cardTestTag = "qr_floating_popup",
    ) { dismissAnimated ->
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.fillMaxWidth(),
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
                        modifier = Modifier
                            .size(220.dp)
                            .padding(16.dp),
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
            Spacer(Modifier.height(18.dp))
            OutlinedButton(
                onClick = { dismissAnimated() },
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp),
            ) {
                Text(stringResource(R.string.action_close))
            }
        }
    }
}

@Composable
fun PermissionRationaleDialog(
    onAllow: () -> Unit,
    onDismiss: () -> Unit,
) {
    FloatingPopupContainer(
        onDismiss = onDismiss,
        cardTestTag = "permission_floating_popup",
    ) { dismissAnimated ->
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
                    symbol = MaterialSymbols.VERIFIED_USER,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    size = 24.dp,
                )
            }
            Spacer(Modifier.width(14.dp))
            Text(
                text = stringResource(R.string.perm_dialog_title),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.weight(1f),
            )
        }
        Spacer(Modifier.height(12.dp))
        Text(
            text = stringResource(R.string.perm_dialog_body),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(18.dp))
        Row(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            OutlinedButton(
                onClick = { dismissAnimated() },
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 48.dp),
            ) {
                Text(stringResource(R.string.action_cancel))
            }
            Button(
                onClick = { dismissAnimated { onAllow() } },
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("permission_allow_button"),
            ) {
                Text(stringResource(R.string.perm_grant_button))
            }
        }
    }
}

@Composable
fun HelpDialog(onDismiss: () -> Unit) {
    FloatingPopupContainer(
        onDismiss = onDismiss,
        cardTestTag = "help_floating_popup",
    ) { dismissAnimated ->
        Text(
            text = stringResource(R.string.help_title),
            style = MaterialTheme.typography.titleLarge,
        )
        Spacer(Modifier.height(12.dp))
        Text(
            text = stringResource(R.string.help_body),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .heightIn(max = 320.dp)
                .verticalScroll(rememberScrollState()),
        )
        Spacer(Modifier.height(18.dp))
        Button(
            onClick = { dismissAnimated() },
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp),
        ) {
            Text(stringResource(R.string.action_close))
        }
    }
}

data class LanguageDisplayEntry(
    val tag: String,
    val nativeName: String,
    val localizedName: String,
)

fun resolveLanguageDisplayName(tag: String, displayLocale: Locale, systemLabel: String): String {
    if (tag.isBlank()) return systemLabel
    val locale = Locale.forLanguageTag(tag)
    val native = locale.getDisplayName(locale)
        .replaceFirstChar { if (it.isLowerCase()) it.titlecase(locale) else it.toString() }
        .ifBlank { tag }
    val localized = locale.getDisplayName(displayLocale)
        .replaceFirstChar { if (it.isLowerCase()) it.titlecase(displayLocale) else it.toString() }
        .ifBlank { native }
    return if (native.equals(localized, ignoreCase = true)) native else "$native ($localized)"
}

@Composable
fun LanguagePickerBottomSheet(
    selectedTag: String,
    onSelectLanguage: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val systemLabel = stringResource(R.string.lang_system)
    val configuration = LocalConfiguration.current
    val displayLocale = remember(configuration) {
        configuration.locales.takeIf { !it.isEmpty }?.get(0) ?: Locale.getDefault()
    }
    val allEntries = remember(displayLocale, systemLabel) {
        val systemEntry = LanguageDisplayEntry(
            tag = SupportedLanguages.SYSTEM_TAG,
            nativeName = systemLabel,
            localizedName = "",
        )
        val others = SupportedLanguages.ALL_TAGS.map { tag ->
            val locale = Locale.forLanguageTag(tag)
            val native = locale.getDisplayName(locale)
                .replaceFirstChar { if (it.isLowerCase()) it.titlecase(locale) else it.toString() }
                .ifBlank { tag }
            val localized = locale.getDisplayName(displayLocale)
                .replaceFirstChar { if (it.isLowerCase()) it.titlecase(displayLocale) else it.toString() }
                .ifBlank { native }
            LanguageDisplayEntry(
                tag = tag,
                nativeName = native,
                localizedName = localized,
            )
        }.sortedBy { it.localizedName.lowercase(displayLocale) }
        listOf(systemEntry) + others
    }

    var query by remember { mutableStateOf("") }
    val filtered = remember(query, allEntries) {
        val q = query.trim().lowercase(Locale.ROOT)
        if (q.isEmpty()) allEntries
        else allEntries.filter { entry ->
            entry.tag.lowercase(Locale.ROOT).contains(q) ||
                entry.nativeName.lowercase(Locale.ROOT).contains(q) ||
                entry.localizedName.lowercase(Locale.ROOT).contains(q)
        }
    }

    FloatingPopupContainer(
        onDismiss = onDismiss,
        cardTestTag = "language_floating_popup",
    ) { dismissAnimated ->
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.settings_language),
                    style = MaterialTheme.typography.titleLarge,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = stringResource(R.string.settings_language_count, SupportedLanguages.ALL_TAGS.size),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            IconButton(
                onClick = { dismissAnimated() },
                modifier = Modifier.testTag("language_popup_close_button"),
            ) {
                SymbolIcon(
                    symbol = MaterialSymbols.CLOSE,
                    contentDescription = stringResource(R.string.action_close),
                    size = 22.dp,
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            singleLine = true,
            shape = RoundedCornerShape(16.dp),
            placeholder = { Text(stringResource(R.string.language_search_hint)) },
            leadingIcon = {
                SymbolIcon(
                    symbol = MaterialSymbols.SEARCH,
                    contentDescription = null,
                    size = 20.dp,
                )
            },
            trailingIcon = if (query.isNotEmpty()) {
                {
                    IconButton(onClick = { query = "" }) {
                        SymbolIcon(
                            symbol = MaterialSymbols.CLOSE,
                            contentDescription = stringResource(R.string.action_clear),
                            size = 18.dp,
                        )
                    }
                }
            } else null,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("language_search_input"),
        )
        Spacer(Modifier.height(12.dp))

        if (filtered.isEmpty()) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(160.dp),
            ) {
                Text(
                    text = stringResource(R.string.language_search_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 360.dp)
                    .testTag("language_picker_list"),
            ) {
                items(filtered, key = { it.tag.ifEmpty { "system" } }) { entry ->
                    val isSelected = selectedTag == entry.tag
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = if (isSelected) MaterialTheme.colorScheme.secondaryContainer
                        else Color.Transparent,
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 52.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .clickable {
                                dismissAnimated { onSelectLanguage(entry.tag) }
                            }
                            .testTag("language_item_${entry.tag.ifEmpty { "system" }}"),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = entry.nativeName,
                                    style = MaterialTheme.typography.bodyLarge.copy(
                                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                    ),
                                    color = if (isSelected) MaterialTheme.colorScheme.onSecondaryContainer
                                    else MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (entry.localizedName.isNotBlank() &&
                                    !entry.localizedName.equals(entry.nativeName, ignoreCase = true)
                                ) {
                                    Text(
                                        text = entry.localizedName,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (isSelected) MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.8f)
                                        else MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            if (isSelected) {
                                Spacer(Modifier.width(8.dp))
                                SymbolIcon(
                                    symbol = MaterialSymbols.CHECK,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                    size = 22.dp,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
