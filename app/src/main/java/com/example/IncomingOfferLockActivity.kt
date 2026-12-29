package com.example

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.SideEffect
import androidx.core.view.WindowCompat
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ui.FormatUtils
import com.example.ui.ImagePreviewStrip
import com.example.ui.ImagePreviewUtils
import com.example.ui.IncomingOfferOverlayManager
import com.example.ui.MaterialSymbols
import com.example.ui.SymbolIcon
import com.example.ui.theme.QuickDropTheme
import com.quickdrop.protocol.DeviceType
import com.quickdrop.protocol.ThemeMode
import com.quickdrop.protocol.TransferOffer
import com.quickdrop.service.CompletedFileRef
import com.quickdrop.service.FileStorageManager
import com.quickdrop.service.QuickDropTransferController
import com.quickdrop.service.TransferUiState
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.lang.ref.WeakReference

/**
 * Translucent lock-screen activity that wakes the display and shows the floating
 * incoming confirmation popup directly below the status bar when the device is locked
 * or the screen is off. Transitions in-place through receiving progress and completion
 * (with image-only thumbnail previews).
 */
class IncomingOfferLockActivity : ComponentActivity() {
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(QuickDropApplication.wrapContextWithLanguage(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applyLockScreenWindowFlags()
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
            window.isStatusBarContrastEnforced = false
        }
        @Suppress("DEPRECATION")
        window.navigationBarColor = android.graphics.Color.TRANSPARENT
        IncomingOfferOverlayManager.dismiss(applicationContext)
        activeInstance = WeakReference(this)
        isActive = true

        val settingsFlow = (application as QuickDropApplication).container.preferences.settingsFlow

        setContent {
            val settings by settingsFlow.collectAsStateWithLifecycle(initialValue = null)
            val systemDark = isSystemInDarkTheme()
            val darkTheme = when (settings?.themeMode ?: ThemeMode.SYSTEM) {
                ThemeMode.LIGHT -> false
                ThemeMode.DARK -> true
                ThemeMode.SYSTEM -> systemDark
            }
            SideEffect {
                val controller = WindowCompat.getInsetsController(window, window.decorView)
                controller.isAppearanceLightStatusBars = !darkTheme
                controller.isAppearanceLightNavigationBars = !darkTheme
            }
            QuickDropTheme(darkTheme = darkTheme) {
                val transferState by QuickDropTransferController.state.collectAsStateWithLifecycle()
                val scope = rememberCoroutineScope()
                var visible by remember { mutableStateOf(false) }
                var isClosing by remember { mutableStateOf(false) }
                var hasSeenNonIdle by remember { mutableStateOf(transferState !is TransferUiState.Idle) }

                val emphasizedDecelerate = remember { CubicBezierEasing(0.05f, 0.7f, 0.1f, 1.0f) }
                val emphasizedAccelerate = remember { CubicBezierEasing(0.3f, 0.0f, 0.8f, 0.15f) }

                fun dismissWithAnimation(afterClose: () -> Unit = {}) {
                    if (isClosing) return
                    isClosing = true
                    visible = false
                    scope.launch {
                        delay(220L)
                        afterClose()
                        finishWithoutTransition()
                    }
                }

                LaunchedEffect(Unit) {
                    visible = true
                }

                LaunchedEffect(transferState) {
                    when (transferState) {
                        is TransferUiState.Idle -> {
                            if (hasSeenNonIdle) {
                                dismissWithAnimation()
                            } else {
                                delay(400L)
                                if (QuickDropTransferController.state.value is TransferUiState.Idle) {
                                    dismissWithAnimation()
                                }
                            }
                        }
                        is TransferUiState.IncomingDeclined -> {
                            hasSeenNonIdle = true
                            if (!(transferState as TransferUiState.IncomingDeclined).cancelledBySender) {
                                dismissWithAnimation()
                            }
                        }
                        else -> {
                            hasSeenNonIdle = true
                        }
                    }
                }

                BackHandler {
                    when (transferState) {
                        is TransferUiState.IncomingRequest -> {
                            QuickDropTransferController.respondToIncoming(false)
                            dismissWithAnimation()
                        }
                        is TransferUiState.Transferring -> {
                            QuickDropTransferController.requestCancel()
                            dismissWithAnimation()
                        }
                        else -> {
                            QuickDropTransferController.dismissResult()
                            dismissWithAnimation()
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
                                .background(Color.Black.copy(alpha = 0.28f))
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                    onClick = {
                                        if (transferState is TransferUiState.Completed ||
                                            transferState is TransferUiState.Error ||
                                            transferState is TransferUiState.IncomingDeclined
                                        ) {
                                            QuickDropTransferController.dismissResult()
                                            dismissWithAnimation()
                                        }
                                    },
                                ),
                        )
                    }

                    AnimatedVisibility(
                        visible = visible && transferState !is TransferUiState.Idle,
                        enter = slideInVertically(
                            initialOffsetY = { fullHeight -> -fullHeight - 96 },
                            animationSpec = tween(320, easing = emphasizedDecelerate),
                        ) + fadeIn(animationSpec = tween(220, easing = emphasizedDecelerate)),
                        exit = slideOutVertically(
                            targetOffsetY = { fullHeight -> -fullHeight - 96 },
                            animationSpec = tween(220, easing = emphasizedAccelerate),
                        ) + fadeOut(animationSpec = tween(180, easing = emphasizedAccelerate)),
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .windowInsetsPadding(WindowInsets.statusBars.union(WindowInsets.displayCutout))
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                    ) {
                        Surface(
                            shape = RoundedCornerShape(28.dp),
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            tonalElevation = 6.dp,
                            shadowElevation = 10.dp,
                            border = BorderStroke(
                                width = 1.dp,
                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.28f),
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .widthIn(max = 520.dp)
                                .testTag("lock_screen_offer_card")
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                    onClick = {},
                                ),
                        ) {
                            when (val state = transferState) {
                                is TransferUiState.IncomingRequest -> {
                                    LockConfirmContent(
                                        offer = state.offer,
                                        onDecline = {
                                            QuickDropTransferController.respondToIncoming(false)
                                            dismissWithAnimation()
                                        },
                                        onAccept = {
                                            QuickDropTransferController.respondToIncoming(true)
                                        },
                                    )
                                }
                                is TransferUiState.Transferring -> {
                                    LockReceivingContent(
                                        state = state,
                                        onCancel = {
                                            QuickDropTransferController.requestCancel()
                                            dismissWithAnimation()
                                        },
                                    )
                                }
                                is TransferUiState.Completed -> {
                                    LockCompletedContent(
                                        state = state,
                                        onRemove = {
                                            QuickDropTransferController.dismissResult()
                                            dismissWithAnimation()
                                        },
                                        onOpenFile = { file ->
                                            openFileAfterUnlock(file)
                                        },
                                    )
                                }
                                is TransferUiState.IncomingDeclined -> {
                                    LockOutcomeContent(
                                        senderName = state.offer.senderName,
                                        deviceType = state.offer.senderDeviceType,
                                        statusText = stringResource(R.string.receive_cancelled_by_sender),
                                        offer = state.offer,
                                        onRemove = {
                                            QuickDropTransferController.dismissResult()
                                            dismissWithAnimation()
                                        },
                                    )
                                }
                                is TransferUiState.Error -> {
                                    LockOutcomeContent(
                                        senderName = state.peerName.ifBlank { state.offer?.senderName.orEmpty() }
                                            .ifBlank { stringResource(R.string.transfer_error_title) },
                                        deviceType = state.offer?.senderDeviceType ?: DeviceType.UNKNOWN,
                                        statusText = state.reason.ifBlank {
                                            stringResource(R.string.transfer_error_title)
                                        },
                                        offer = state.offer,
                                        onRemove = {
                                            QuickDropTransferController.dismissResult()
                                            dismissWithAnimation()
                                        },
                                    )
                                }
                                else -> Unit
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        applyLockScreenWindowFlags()
        IncomingOfferOverlayManager.dismiss(applicationContext)
    }

    override fun onStart() {
        super.onStart()
        isActive = true
        activeInstance = WeakReference(this)
    }

    override fun onStop() {
        super.onStop()
        if (isFinishing) {
            isActive = false
        }
    }

    override fun onDestroy() {
        if (activeInstance?.get() === this) {
            activeInstance = null
            isActive = false
        }
        super.onDestroy()
    }

    private fun applyLockScreenWindowFlags() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
            )
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun openFileAfterUnlock(file: CompletedFileRef) {
        val launchIntent = {
            runCatching {
                val intent = FileStorageManager(applicationContext).createOpenFileIntent(file)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivity(intent)
            }
            QuickDropTransferController.dismissResult()
            finishWithoutTransition()
        }

        val km = getSystemService(KeyguardManager::class.java)
        if (km != null && km.isKeyguardLocked) {
            km.requestDismissKeyguard(
                this,
                object : KeyguardManager.KeyguardDismissCallback() {
                    override fun onDismissSucceeded() {
                        launchIntent()
                    }

                    override fun onDismissCancelled() = Unit

                    override fun onDismissError() {
                        launchIntent()
                    }
                },
            )
        } else {
            launchIntent()
        }
    }

    private fun finishWithoutTransition() {
        if (isFinishing) return
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }

    companion object {
        @Volatile
        var isActive: Boolean = false
            private set

        @Volatile
        private var activeInstance: WeakReference<IncomingOfferLockActivity>? = null

        fun dismissIfActive() {
            val activity = activeInstance?.get() ?: return
            activity.runOnUiThread {
                if (!activity.isFinishing && !activity.isDestroyed) {
                    activity.finishWithoutTransition()
                }
            }
        }
    }
}

@Composable
private fun LockConfirmContent(
    offer: TransferOffer,
    onDecline: () -> Unit,
    onAccept: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(20.dp),
    ) {
        LockSenderHeader(
            senderName = offer.senderName,
            deviceType = offer.senderDeviceType,
            subtitle = stringResource(R.string.receive_accept_prompt),
        )
        Text(
            text = stringResource(R.string.send_status_pin, offer.pinCode),
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(top = 16.dp, bottom = 14.dp),
        )
        LockOfferPreviewCard(
            offer = offer,
            trailingSymbol = null,
            trailingError = false,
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
                    .testTag("lock_decline_button"),
            ) {
                Text(stringResource(R.string.action_decline))
            }
            Button(
                onClick = onAccept,
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("lock_accept_button"),
            ) {
                Text(stringResource(R.string.action_accept))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun LockReceivingContent(
    state: TransferUiState.Transferring,
    onCancel: () -> Unit,
) {
    val pct = (state.progress * 100f).toInt()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(20.dp),
    ) {
        LockSenderHeader(
            senderName = state.peerName,
            deviceType = state.peerDeviceType,
            subtitle = stringResource(R.string.receive_receiving_pct, pct),
        )
        state.offer?.let { offer ->
            Spacer(Modifier.height(16.dp))
            LockOfferPreviewCard(
                offer = offer,
                trailingSymbol = null,
                trailingError = false,
            )
        }
        Spacer(Modifier.height(16.dp))
        LinearWavyProgressIndicator(
            progress = { state.progress },
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(8.dp))
        Row(
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = "${FormatUtils.formatBytes(state.completedBytes)} / ${FormatUtils.formatBytes(state.totalBytes)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
            Text(
                text = stringResource(
                    R.string.transfer_speed_eta,
                    FormatUtils.formatBytes(state.bytesPerSecond),
                    FormatUtils.formatDuration(state.etaSeconds),
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
        Spacer(Modifier.height(18.dp))
        OutlinedButton(
            onClick = onCancel,
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp)
                .testTag("lock_cancel_button"),
        ) {
            Text(stringResource(R.string.action_cancel))
        }
    }
}

@Composable
private fun LockCompletedContent(
    state: TransferUiState.Completed,
    onRemove: () -> Unit,
    onOpenFile: (CompletedFileRef) -> Unit,
) {
    val imageItems = remember(state.files) { ImagePreviewUtils.filterImageFiles(state.files) }
    val firstFile = state.files.firstOrNull { it.uri.toString().isNotEmpty() }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(20.dp),
    ) {
        LockSenderHeader(
            senderName = state.peerName,
            deviceType = state.offer?.senderDeviceType ?: DeviceType.UNKNOWN,
            subtitle = stringResource(R.string.receive_completed),
        )
        if (imageItems.isNotEmpty()) {
            Spacer(Modifier.height(14.dp))
            ImagePreviewStrip(
                images = imageItems,
                singleHeight = 156.dp,
                multiSize = 84.dp,
                cornerRadius = 16.dp,
                testTagPrefix = "lock_completed_image_preview",
            )
        }
        state.offer?.let { offer ->
            Spacer(Modifier.height(12.dp))
            LockOfferPreviewCard(
                offer = offer,
                trailingSymbol = MaterialSymbols.CHECK_CIRCLE,
                trailingError = false,
            )
        }
        Spacer(Modifier.height(18.dp))
        Row(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            OutlinedButton(
                onClick = onRemove,
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("lock_remove_card_button"),
            ) {
                Text(stringResource(R.string.action_remove_card))
            }
            if (firstFile != null) {
                Button(
                    onClick = { onOpenFile(firstFile) },
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("lock_open_file_button"),
                ) {
                    Text(stringResource(R.string.action_open_file))
                }
            }
        }
    }
}

@Composable
private fun LockOutcomeContent(
    senderName: String,
    deviceType: DeviceType,
    statusText: String,
    offer: TransferOffer?,
    onRemove: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(20.dp),
    ) {
        LockSenderHeader(
            senderName = senderName,
            deviceType = deviceType,
            subtitle = statusText,
        )
        if (offer != null) {
            Spacer(Modifier.height(16.dp))
            LockOfferPreviewCard(
                offer = offer,
                trailingSymbol = MaterialSymbols.PRIORITY_HIGH,
                trailingError = true,
            )
        }
        Spacer(Modifier.height(18.dp))
        OutlinedButton(
            onClick = onRemove,
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp)
                .testTag("lock_outcome_remove_button"),
        ) {
            Text(stringResource(R.string.action_remove_card))
        }
    }
}

@Composable
private fun LockSenderHeader(
    senderName: String,
    deviceType: DeviceType,
    subtitle: String,
) {
    val symbol = when (deviceType) {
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
                symbol = symbol,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                size = 24.dp,
            )
        }
        Spacer(Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = senderName,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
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
private fun LockOfferPreviewCard(
    offer: TransferOffer,
    trailingSymbol: String?,
    trailingError: Boolean,
) {
    val (symbol, summary) = resolveLockOfferSummary(offer)
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .width(92.dp)
                    .height(60.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(MaterialTheme.colorScheme.primaryContainer),
            ) {
                SymbolIcon(
                    symbol = symbol,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    size = 28.dp,
                )
            }
            Spacer(Modifier.width(14.dp))
            Text(
                text = summary,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (trailingSymbol != null) {
                Spacer(Modifier.width(10.dp))
                if (trailingError) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(26.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.errorContainer),
                    ) {
                        SymbolIcon(
                            symbol = trailingSymbol,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onErrorContainer,
                            size = 16.dp,
                        )
                    }
                } else {
                    SymbolIcon(
                        symbol = trailingSymbol,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        size = 26.dp,
                    )
                }
            }
        }
    }
}

@Composable
private fun resolveLockOfferSummary(offer: TransferOffer): Pair<String, String> {
    val files = offer.files
    val texts = offer.texts
    if (files.isNotEmpty()) {
        val totalSize = FormatUtils.formatBytes(files.sumOf { it.sizeBytes })
        val allImages = files.all { it.mimeType.startsWith("image/", ignoreCase = true) }
        val allVideos = files.all { it.mimeType.startsWith("video/", ignoreCase = true) }
        val allAudio = files.all { it.mimeType.startsWith("audio/", ignoreCase = true) }
        return when {
            allImages -> MaterialSymbols.IMAGE to pluralStringResource(R.plurals.offer_item_image, files.size, files.size, totalSize)
            allVideos -> MaterialSymbols.VIDEOCAM to pluralStringResource(R.plurals.offer_item_video, files.size, files.size, totalSize)
            allAudio -> MaterialSymbols.AUDIO_FILE to pluralStringResource(R.plurals.offer_item_audio, files.size, files.size, totalSize)
            else -> MaterialSymbols.DESCRIPTION to pluralStringResource(R.plurals.offer_item_generic, files.size, files.size, totalSize)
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
