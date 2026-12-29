package com.example

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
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
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ui.DeviceTransferStatus
import com.example.ui.FormatUtils
import com.example.ui.ImagePreviewStrip
import com.example.ui.ImagePreviewUtils
import com.example.ui.NearbyDeviceItem
import com.example.ui.QuickDropViewModel
import com.example.ui.TransferStateOverlays
import com.example.ui.resolveDeviceTransferStatus
import com.example.ui.theme.QuickDropTheme
import com.quickdrop.protocol.ThemeMode
import com.quickdrop.service.TransferDirection
import com.quickdrop.service.TransferUiState
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Translucent Share Sheet entry point registered for ACTION_SEND and ACTION_SEND_MULTIPLE.
 * Displays a floating rounded card anchored at the bottom with a slide-up animation
 * matching the style of the incoming transfer confirmation popup.
 */
class ShareSheetActivity : ComponentActivity() {
    private val viewModel: QuickDropViewModel by viewModels()

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(QuickDropApplication.wrapContextWithLanguage(newBase))
    }

    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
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
        ingestShareIntent(intent)
        viewModel.startDiscovery()

        setContent {
            val settings by viewModel.settings.collectAsStateWithLifecycle()
            val systemDark = isSystemInDarkTheme()
            val darkTheme = when (settings.themeMode) {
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
                val items by viewModel.selectedItems.collectAsStateWithLifecycle()
                val endpoints by viewModel.nearbyEndpoints.collectAsStateWithLifecycle()
                val isDiscovering by viewModel.isDiscovering.collectAsStateWithLifecycle()
                val transferState by viewModel.transferState.collectAsStateWithLifecycle()
                val noLanPortMsg = stringResource(R.string.no_lan_port_error)

                val scope = rememberCoroutineScope()
                var visible by remember { mutableStateOf(false) }
                var isClosing by remember { mutableStateOf(false) }

                val emphasizedDecelerate = remember { CubicBezierEasing(0.05f, 0.7f, 0.1f, 1.0f) }
                val emphasizedAccelerate = remember { CubicBezierEasing(0.3f, 0.0f, 0.8f, 0.15f) }

                fun dismissWithAnimation(afterClose: () -> Unit = {}) {
                    if (isClosing) return
                    isClosing = true
                    visible = false
                    scope.launch {
                        delay(230L)
                        afterClose()
                        finish()
                        @Suppress("DEPRECATION")
                        overridePendingTransition(0, 0)
                    }
                }

                LaunchedEffect(Unit) {
                    visible = true
                }

                BackHandler {
                    dismissWithAnimation()
                }

                Box(modifier = Modifier.fillMaxSize()) {
                    AnimatedVisibility(
                        visible = visible,
                        enter = fadeIn(animationSpec = tween(220, easing = emphasizedDecelerate)),
                        exit = fadeOut(animationSpec = tween(200, easing = emphasizedAccelerate)),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(Color.Black.copy(alpha = 0.42f))
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                    onClick = { dismissWithAnimation() },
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
                            animationSpec = tween(220, easing = emphasizedAccelerate),
                        ) + fadeOut(animationSpec = tween(180, easing = emphasizedAccelerate)),
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .windowInsetsPadding(WindowInsets.navigationBars)
                            .padding(horizontal = 16.dp, vertical = 16.dp),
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
                                .testTag("share_sheet_floating_card")
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                    onClick = {},
                                ),
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 20.dp, vertical = 20.dp),
                            ) {
                                Text(
                                    text = stringResource(R.string.share_sheet_title),
                                    style = MaterialTheme.typography.titleLarge,
                                )
                                Spacer(Modifier.height(4.dp))
                                val total = items.sumOf { it.sizeBytes }
                                Text(
                                    text = if (items.isNotEmpty()) {
                                        pluralStringResource(
                                            R.plurals.selected_items_summary,
                                            items.size,
                                            items.size,
                                            FormatUtils.formatBytes(total),
                                        )
                                    } else {
                                        stringResource(R.string.share_sheet_subtitle)
                                    },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                val imageItems = remember(items) { ImagePreviewUtils.filterImageItems(items) }
                                if (imageItems.isNotEmpty()) {
                                    Spacer(Modifier.height(14.dp))
                                    ImagePreviewStrip(
                                        images = imageItems,
                                        singleHeight = 148.dp,
                                        multiSize = 84.dp,
                                        cornerRadius = 18.dp,
                                        testTagPrefix = "share_sheet_image_preview",
                                    )
                                }
                                Spacer(Modifier.height(20.dp))

                                if (endpoints.isEmpty()) {
                                    Column(
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 20.dp),
                                    ) {
                                        if (isDiscovering) {
                                            LoadingIndicator(modifier = Modifier.size(44.dp))
                                            Spacer(Modifier.height(10.dp))
                                            Text(
                                                stringResource(R.string.nearby_searching),
                                                style = MaterialTheme.typography.bodyMedium,
                                            )
                                        } else {
                                            Text(
                                                stringResource(R.string.nearby_empty_title),
                                                style = MaterialTheme.typography.bodyMedium,
                                            )
                                        }
                                    }
                                } else {
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(18.dp),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .horizontalScroll(rememberScrollState()),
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
                                Row(
                                    horizontalArrangement = Arrangement.End,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    TextButton(
                                        onClick = {
                                            dismissWithAnimation {
                                                startActivity(Intent(this@ShareSheetActivity, MainActivity::class.java))
                                            }
                                        },
                                        modifier = Modifier.testTag("share_sheet_open_app_button"),
                                    ) {
                                        Text(stringResource(R.string.share_sheet_open_app))
                                    }
                                }
                            }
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
                        dismissWithAnimation()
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
