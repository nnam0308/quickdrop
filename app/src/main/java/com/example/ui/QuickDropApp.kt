package com.example.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.quickdrop.protocol.VisibilityMode

@Composable
fun QuickDropApp(
    viewModel: QuickDropViewModel,
    onExit: () -> Unit,
) {
    val context = LocalContext.current
    val tab by viewModel.selectedTab.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val selectedItems by viewModel.selectedItems.collectAsStateWithLifecycle()
    val endpoints by viewModel.nearbyEndpoints.collectAsStateWithLifecycle()
    val nearbyPhoneSignalCount by viewModel.nearbyPhoneSignalCount.collectAsStateWithLifecycle()
    val nearbyBlePhoneNames by viewModel.nearbyBlePhoneNames.collectAsStateWithLifecycle()
    val isBluetoothEnabled by viewModel.isBluetoothEnabled.collectAsStateWithLifecycle()
    val isDiscovering by viewModel.isDiscovering.collectAsStateWithLifecycle()
    val transferState by viewModel.transferState.collectAsStateWithLifecycle()
    val missingPerms by viewModel.missingPermissions.collectAsStateWithLifecycle()
    val qrState by viewModel.qrState.collectAsStateWithLifecycle()

    var showPickerSheet by remember { mutableStateOf(false) }
    var showTextDialog by remember { mutableStateOf(false) }
    var showHelpDialog by remember { mutableStateOf(false) }
    var showPermissionDialog by remember { mutableStateOf(false) }
    var showLanguageSheet by remember { mutableStateOf(false) }
    var canDrawOverlays by remember { mutableStateOf(Settings.canDrawOverlays(context)) }
    val lifecycleOwner = LocalLifecycleOwner.current
    val scrollState = rememberScrollState()
    var titleBottomPx by remember { mutableFloatStateOf(0f) }

    val showHeaderTitle by remember {
        derivedStateOf {
            titleBottomPx > 0f && scrollState.value >= (titleBottomPx - 8f).coerceAtLeast(1f)
        }
    }
    val headerBgColor by animateColorAsState(
        targetValue = if (scrollState.value > 4) {
            MaterialTheme.colorScheme.surfaceContainerLow
        } else {
            MaterialTheme.colorScheme.background
        },
        animationSpec = tween(180),
        label = "sticky_header_bg",
    )

    LaunchedEffect(tab) {
        scrollState.scrollTo(0)
    }

    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                canDrawOverlays = Settings.canDrawOverlays(context)
                viewModel.refreshPermissions()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    fun openOverlayPermissionSettings() {
        runCatching {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:${context.packageName}"),
            )
            context.startActivity(intent)
        }.onFailure {
            runCatching {
                context.startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                        data = Uri.fromParts("package", context.packageName, null)
                    }
                )
            }
        }
    }

    val filePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        viewModel.addSelectedFiles(uris)
        if (uris.isNotEmpty()) viewModel.startDiscovery()
    }

    val folderPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree(),
    ) { treeUri ->
        if (treeUri != null) {
            viewModel.addSelectedFolder(treeUri)
            viewModel.startDiscovery()
        }
    }

    val saveFolderPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree(),
    ) { treeUri ->
        if (treeUri != null) {
            viewModel.updateSaveDirectory(treeUri)
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        viewModel.refreshPermissions()
        viewModel.ensureServiceMatchesVisibility()
        if (tab == QuickDropTab.SEND) viewModel.startDiscovery()
    }

    val sharedTextTitle = stringResource(R.string.shared_text_title)
    val sharedLinkTitle = stringResource(R.string.shared_link_title)
    val noLanPortMsg = stringResource(R.string.no_lan_port_error)

    // Predictive back: return from Send or Settings tab to Receive tab, otherwise exit cleanly
    BackHandler(enabled = tab != QuickDropTab.RECEIVE) {
        viewModel.selectTab(QuickDropTab.RECEIVE)
    }

    LaunchedEffect(Unit) {
        viewModel.ensureServiceMatchesVisibility()
    }

    val layoutDirection = LocalLayoutDirection.current

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val isExpandedWidth = maxWidth >= 700.dp

        Scaffold(
            contentWindowInsets = WindowInsets.safeDrawing,
            containerColor = MaterialTheme.colorScheme.background,
            bottomBar = {
                if (!isExpandedWidth) {
                    FloatingPillNavBar(
                        selectedTab = tab,
                        onSelectTab = { viewModel.selectTab(it) },
                    )
                }
            },
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(
                        start = innerPadding.calculateStartPadding(layoutDirection),
                        top = innerPadding.calculateTopPadding(),
                        end = innerPadding.calculateEndPadding(layoutDirection),
                    ),
            ) {
                if (isExpandedWidth) {
                    NavigationRail(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier
                            .fillMaxHeight()
                            .padding(bottom = innerPadding.calculateBottomPadding())
                            .padding(vertical = 12.dp),
                    ) {
                        Spacer(Modifier.height(16.dp))
                        NavigationRailItem(
                            selected = tab == QuickDropTab.RECEIVE,
                            onClick = { viewModel.selectTab(QuickDropTab.RECEIVE) },
                            icon = {
                                SymbolIcon(
                                    symbol = MaterialSymbols.DOWNLOAD,
                                    contentDescription = stringResource(R.string.nav_receive),
                                    size = 24.dp,
                                )
                            },
                            label = { Text(stringResource(R.string.nav_receive)) },
                            modifier = Modifier.testTag("nav_receive_tab"),
                        )
                        Spacer(Modifier.height(12.dp))
                        NavigationRailItem(
                            selected = tab == QuickDropTab.SEND,
                            onClick = { viewModel.selectTab(QuickDropTab.SEND) },
                            icon = {
                                SymbolIcon(
                                    symbol = MaterialSymbols.UPLOAD,
                                    contentDescription = stringResource(R.string.nav_send),
                                    size = 24.dp,
                                )
                            },
                            label = { Text(stringResource(R.string.nav_send)) },
                            modifier = Modifier.testTag("nav_send_tab"),
                        )
                        Spacer(Modifier.height(12.dp))
                        NavigationRailItem(
                            selected = tab == QuickDropTab.SETTINGS,
                            onClick = { viewModel.selectTab(QuickDropTab.SETTINGS) },
                            icon = {
                                SymbolIcon(
                                    symbol = MaterialSymbols.SETTINGS,
                                    contentDescription = stringResource(R.string.nav_settings),
                                    size = 24.dp,
                                )
                            },
                            label = { Text(stringResource(R.string.nav_settings)) },
                            modifier = Modifier.testTag("nav_settings_tab"),
                        )
                    }
                }

                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                ) {
                    // Fixed (sticky) header bar — never scrolls away
                    Surface(
                        color = headerBgColor,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("sticky_top_header"),
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .widthIn(max = 600.dp)
                                    .padding(horizontal = 16.dp, vertical = 10.dp),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Surface(
                                        shape = CircleShape,
                                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                    ) {
                                        IconButton(
                                            onClick = {
                                                if (tab != QuickDropTab.RECEIVE) viewModel.selectTab(QuickDropTab.RECEIVE)
                                                else onExit()
                                            },
                                            modifier = Modifier.testTag("top_back_button"),
                                        ) {
                                            SymbolIcon(
                                                symbol = MaterialSymbols.ARROW_BACK,
                                                contentDescription = stringResource(R.string.cd_back),
                                                tint = MaterialTheme.colorScheme.onSurface,
                                                size = 24.dp,
                                                autoMirrorInRtl = true,
                                            )
                                        }
                                    }

                                    AnimatedVisibility(
                                        visible = showHeaderTitle,
                                        enter = fadeIn(tween(180)) + slideInHorizontally(tween(220)) { -it / 4 },
                                        exit = fadeOut(tween(140)) + slideOutHorizontally(tween(160)) { -it / 4 },
                                    ) {
                                        Text(
                                            text = stringResource(R.string.screen_title),
                                            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Medium),
                                            color = MaterialTheme.colorScheme.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier
                                                .padding(start = 14.dp, end = 8.dp)
                                                .testTag("sticky_header_title"),
                                        )
                                    }
                                }

                                IconButton(
                                    onClick = { showHelpDialog = true },
                                    modifier = Modifier.testTag("top_help_button"),
                                ) {
                                    SymbolIcon(
                                        symbol = MaterialSymbols.HELP,
                                        contentDescription = stringResource(R.string.cd_help),
                                        tint = MaterialTheme.colorScheme.onSurface,
                                        size = 26.dp,
                                    )
                                }
                            }
                        }
                    }

                    // Scrollable content below the fixed header
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .verticalScroll(scrollState)
                            .padding(bottom = innerPadding.calculateBottomPadding() + 16.dp),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .widthIn(max = 600.dp)
                                .padding(bottom = 12.dp),
                        ) {
                            // Large left-aligned app title — tracked so when it scrolls under the header,
                            // the title appears next to the Back button
                            Text(
                                text = stringResource(R.string.screen_title),
                                style = MaterialTheme.typography.displaySmall.copy(fontWeight = FontWeight.Medium),
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier
                                    .padding(horizontal = 20.dp, vertical = 12.dp)
                                    .onGloballyPositioned { coords ->
                                        titleBottomPx = coords.positionInParent().y + coords.size.height
                                    },
                            )

                            // Soft permission banner if permissions are missing
                            if (missingPerms.isNotEmpty()) {
                                Surface(
                                    shape = RoundedCornerShape(22.dp),
                                    color = MaterialTheme.colorScheme.secondaryContainer,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp)
                                        .padding(bottom = 14.dp)
                                        .testTag("permission_banner"),
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = stringResource(R.string.perm_banner_title),
                                                style = MaterialTheme.typography.labelLarge,
                                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                            )
                                            Text(
                                                text = stringResource(R.string.perm_banner_body),
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                            )
                                        }
                                        Spacer(Modifier.width(8.dp))
                                        TextButton(
                                            onClick = { showPermissionDialog = true },
                                            modifier = Modifier.testTag("permission_banner_allow"),
                                        ) {
                                            Text(stringResource(R.string.perm_grant_button))
                                        }
                                    }
                                }
                            }

                            // Soft overlay banner if floating popup permission is not granted yet
                            if (!canDrawOverlays) {
                                Surface(
                                    shape = RoundedCornerShape(22.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp)
                                        .padding(bottom = 14.dp)
                                        .testTag("overlay_permission_banner"),
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = stringResource(R.string.overlay_banner_title),
                                                style = MaterialTheme.typography.labelLarge,
                                                color = MaterialTheme.colorScheme.onSurface,
                                            )
                                            Text(
                                                text = stringResource(R.string.overlay_banner_body),
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                        Spacer(Modifier.width(8.dp))
                                        TextButton(
                                            onClick = { openOverlayPermissionSettings() },
                                            modifier = Modifier.testTag("overlay_permission_banner_allow"),
                                        ) {
                                            Text(stringResource(R.string.action_allow_overlay))
                                        }
                                    }
                                }
                            }

                            Spacer(Modifier.height(6.dp))

                            AnimatedContent(
                                targetState = tab,
                                transitionSpec = { fadeIn() togetherWith fadeOut() },
                                label = "tab_content",
                            ) { activeTab ->
                                when (activeTab) {
                                    QuickDropTab.RECEIVE -> ReceiveScreen(
                                        settings = settings,
                                        onOpenSettings = { viewModel.selectTab(QuickDropTab.SETTINGS) },
                                        onEnableVisibility = {
                                            if (missingPerms.isNotEmpty()) {
                                                showPermissionDialog = true
                                            } else {
                                                viewModel.updateVisibilityMode(VisibilityMode.EVERYONE_10_MIN)
                                            }
                                        },
                                        transferState = transferState,
                                        onAcceptIncoming = { viewModel.respondIncoming(true) },
                                        onDeclineIncoming = { viewModel.respondIncoming(false) },
                                        onCancelTransfer = { viewModel.cancelTransfer() },
                                        onOpenFile = { viewModel.openFile(it) },
                                        onDismissTransfer = { viewModel.dismissTransferResult() },
                                    )
                                    QuickDropTab.SEND -> SendScreen(
                                        settings = settings,
                                        selectedItems = selectedItems,
                                        endpoints = endpoints,
                                        isDiscovering = isDiscovering,
                                        transferState = transferState,
                                        onOpenSettings = { viewModel.selectTab(QuickDropTab.SETTINGS) },
                                        onOpenPicker = { showPickerSheet = true },
                                        onClearItems = { viewModel.clearSelectedItems() },
                                        onOpenQr = { viewModel.openQrSheet() },
                                        onRetryScan = {
                                            if (missingPerms.isNotEmpty()) showPermissionDialog = true
                                            else viewModel.startDiscovery()
                                        },
                                        onEndpointClick = { ep -> viewModel.sendToEndpoint(ep, noLanPortMsg) },
                                        onCancelTransfer = { viewModel.cancelTransfer() },
                                        nearbyPhoneSignalCount = nearbyPhoneSignalCount,
                                        nearbyBlePhoneNames = nearbyBlePhoneNames,
                                        isBluetoothEnabled = isBluetoothEnabled,
                                    )
                                    QuickDropTab.SETTINGS -> SettingsScreen(
                                        settings = settings,
                                        onSaveDeviceName = { viewModel.updateDeviceName(it) },
                                        onSelectThemeMode = { viewModel.updateThemeMode(it) },
                                        onSelectVisibility = { mode ->
                                            if (mode != VisibilityMode.HIDDEN && missingPerms.isNotEmpty()) {
                                                showPermissionDialog = true
                                            }
                                            viewModel.updateVisibilityMode(mode)
                                        },
                                        onPickSaveFolder = { saveFolderPicker.launch(null) },
                                        onResetSaveFolder = { viewModel.updateSaveDirectory(null) },
                                        onOpenLanguagePicker = { showLanguageSheet = true },
                                        canDrawOverlays = canDrawOverlays,
                                        onRequestOverlayPermission = { openOverlayPermissionSettings() },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showPickerSheet) {
        SharePickerBottomSheet(
            onDismiss = { showPickerSheet = false },
            onPickFiles = { filePicker.launch(arrayOf("*/*")) },
            onPickFolder = { folderPicker.launch(null) },
            onPickTextOrLink = { showTextDialog = true },
        )
    }

    if (showTextDialog) {
        TextInputDialog(
            onDismiss = { showTextDialog = false },
            onConfirm = { text ->
                viewModel.addSharedTextOrLink(text, sharedTextTitle, sharedLinkTitle)
                viewModel.startDiscovery()
            },
        )
    }

    if (showLanguageSheet) {
        LanguagePickerBottomSheet(
            selectedTag = settings.languageTag,
            onSelectLanguage = { tag ->
                viewModel.updateLanguage(tag) {
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                        context.findActivity()?.recreate()
                    }
                }
            },
            onDismiss = { showLanguageSheet = false },
        )
    }

    qrState?.let { state ->
        QrCodeBottomSheet(
            state = state,
            onDismiss = { viewModel.closeQrSheet() },
        )
    }

    if (showPermissionDialog) {
        PermissionRationaleDialog(
            onAllow = {
                if (missingPerms.isNotEmpty()) {
                    permissionLauncher.launch(missingPerms.toTypedArray())
                } else {
                    val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                        data = Uri.fromParts("package", context.packageName, null)
                    }
                    context.startActivity(intent)
                }
            },
            onDismiss = { showPermissionDialog = false },
        )
    }

    if (showHelpDialog) {
        HelpDialog(onDismiss = { showHelpDialog = false })
    }

    TransferStateOverlays(
        transferState = transferState,
        showInlineSendProgress = tab == QuickDropTab.SEND,
        showInlineReceiveInCard = tab == QuickDropTab.RECEIVE,
        onAcceptIncoming = { viewModel.respondIncoming(true) },
        onDeclineIncoming = { viewModel.respondIncoming(false) },
        onCancelTransfer = { viewModel.cancelTransfer() },
        onOpenFile = { viewModel.openFile(it) },
        onDismiss = { viewModel.dismissTransferResult() },
    )
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
