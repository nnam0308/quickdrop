package com.example.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Outline
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.view.WindowInsets
import android.view.WindowManager
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.res.ResourcesCompat
import androidx.core.view.doOnPreDraw
import com.example.R
import com.quickdrop.protocol.DeviceType
import com.quickdrop.protocol.ThemeMode
import com.quickdrop.protocol.TransferOffer
import com.quickdrop.service.CompletedFileRef
import com.quickdrop.service.FileStorageManager
import com.quickdrop.service.QuickDropTransferController
import com.quickdrop.service.TransferUiState
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Displays a Material 3 Expressive rounded floating popup directly below the Android status bar
 * with a slide-down animation when QuickDrop is in the background or closed from recents.
 *
 * Uses bundled **Google Sans Flex** (`ROND = 100`) and **Material Symbols Rounded** icons,
 * and transitions in-place from confirmation -> live receiving progress -> completed / outcome.
 */
object IncomingOfferOverlayManager {
    private const val TAG = "QuickDropOverlay"
    private val mainHandler = Handler(Looper.getMainLooper())
    private val previewExecutor = Executors.newFixedThreadPool(2) { runnable ->
        Thread(runnable, "quickdrop-preview").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY + 1
        }
    }
    private val renderGeneration = AtomicInteger(0)

    private var currentRoot: FrameLayout? = null
    private var currentCard: LinearLayout? = null
    private var currentMode: OverlayMode = OverlayMode.NONE
    private var currentLanguageTag: String = ""
    private var currentThemeMode: ThemeMode = ThemeMode.SYSTEM
    private var isDismissing: Boolean = false

    // Live handles for in-place Receiving progress updates without rebuilding views
    private var progressSubtitleView: TextView? = null
    private var progressWavyView: WavyProgressView? = null
    private var progressBytesView: TextView? = null
    private var progressSpeedView: TextView? = null

    private val emphasizedDecelerate = PathInterpolator(0.05f, 0.7f, 0.1f, 1.0f)
    private val emphasizedAccelerate = PathInterpolator(0.3f, 0.0f, 0.8f, 0.15f)

    private enum class OverlayMode {
        NONE,
        CONFIRM,
        RECEIVING,
        COMPLETED,
        OUTCOME,
    }

    fun setLanguage(languageTag: String) {
        currentLanguageTag = languageTag.trim()
    }

    fun setThemeMode(themeMode: ThemeMode) {
        currentThemeMode = themeMode
    }

    fun show(appContext: Context, offer: TransferOffer) {
        mainHandler.post {
            if (!Settings.canDrawOverlays(appContext)) {
                Log.w(TAG, "SYSTEM_ALERT_WINDOW not granted; cannot display floating popup")
                return@post
            }
            val res = ensureOverlayAttached(appContext) ?: return@post
            currentMode = OverlayMode.CONFIRM
            clearProgressHandles()
            renderConfirmContent(appContext, res, offer)
            playSlideDownIfNeeded(res.card, res.statusBarTop, res.windowTopMarginPx)
        }
    }

    fun updateState(appContext: Context, state: TransferUiState) {
        mainHandler.post {
            if (com.example.IncomingOfferLockActivity.isActive) return@post
            if (!Settings.canDrawOverlays(appContext)) return@post
            when (state) {
                is TransferUiState.Transferring -> {
                    val res = ensureOverlayAttached(appContext) ?: return@post
                    if (currentMode == OverlayMode.RECEIVING && progressWavyView != null) {
                        updateReceivingViews(res.localizedCtx, state)
                    } else {
                        val wasHidden = res.card.alpha == 0f
                        currentMode = OverlayMode.RECEIVING
                        renderReceivingContent(appContext, res, state)
                        if (wasHidden) {
                            playSlideDownIfNeeded(res.card, res.statusBarTop, res.windowTopMarginPx)
                        }
                    }
                }
                is TransferUiState.Completed -> {
                    if (currentRoot == null) return@post
                    val res = ensureOverlayAttached(appContext) ?: return@post
                    currentMode = OverlayMode.COMPLETED
                    clearProgressHandles()
                    renderCompletedContent(appContext, res, state)
                }
                is TransferUiState.IncomingDeclined -> {
                    if (currentRoot == null) return@post
                    if (!state.cancelledBySender) {
                        dismiss(appContext)
                        return@post
                    }
                    val res = ensureOverlayAttached(appContext) ?: return@post
                    currentMode = OverlayMode.OUTCOME
                    clearProgressHandles()
                    renderOutcomeContent(
                        appContext = appContext,
                        res = res,
                        senderName = state.offer.senderName,
                        deviceType = state.offer.senderDeviceType,
                        statusText = res.localizedCtx.getString(R.string.receive_cancelled_by_sender),
                        offer = state.offer,
                    )
                }
                is TransferUiState.Error -> {
                    if (currentRoot == null) return@post
                    val res = ensureOverlayAttached(appContext) ?: return@post
                    currentMode = OverlayMode.OUTCOME
                    clearProgressHandles()
                    renderOutcomeContent(
                        appContext = appContext,
                        res = res,
                        senderName = state.peerName.ifBlank { state.offer?.senderName.orEmpty() }
                            .ifBlank { res.localizedCtx.getString(R.string.transfer_error_title) },
                        deviceType = state.offer?.senderDeviceType ?: DeviceType.UNKNOWN,
                        statusText = state.reason.ifBlank {
                            res.localizedCtx.getString(R.string.transfer_error_title)
                        },
                        offer = state.offer,
                    )
                }
                else -> Unit
            }
        }
    }

    fun dismiss(appContext: Context) {
        mainHandler.post {
            val root = currentRoot ?: return@post
            val card = currentCard
            if (isDismissing) return@post
            isDismissing = true
            clearProgressHandles()
            if (card == null) {
                removeImmediate(appContext)
                return@post
            }
            val endY = -(card.height + (48f * appContext.resources.displayMetrics.density)).coerceAtLeast(260f)
            card.animate().cancel()
            card.animate()
                .translationY(endY)
                .alpha(0f)
                .setDuration(240L)
                .setInterpolator(emphasizedAccelerate)
                .setListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        if (currentRoot === root) removeImmediate(appContext)
                    }

                    override fun onAnimationCancel(animation: Animator) {
                        if (currentRoot === root) removeImmediate(appContext)
                    }
                })
                .start()
        }
    }

    private fun clearProgressHandles() {
        progressSubtitleView = null
        progressWavyView = null
        progressBytesView = null
        progressSpeedView = null
    }

    private data class OverlayResources(
        val localizedCtx: Context,
        val card: LinearLayout,
        val palette: OverlayPalette,
        val googleSans: Typeface,
        val symbolFont: Typeface,
        val density: Float,
        val statusBarTop: Int,
        val windowTopMarginPx: Int,
    ) {
        fun dp(value: Float): Int = (value * density).toInt()
        fun dpF(value: Float): Float = value * density
    }

    private fun ensureOverlayAttached(appContext: Context): OverlayResources? {
        val localizedCtx = createLocalizedContext(appContext)
        val wm = appContext.getSystemService(WindowManager::class.java) ?: return null
        val isDark = isNightMode(appContext)
        val palette = if (isDark) darkPalette() else lightPalette()
        val googleSans = runCatching {
            ResourcesCompat.getFont(appContext, R.font.google_sans_flex)
        }.getOrNull() ?: Typeface.DEFAULT
        val symbolFont = runCatching {
            ResourcesCompat.getFont(appContext, R.font.material_symbols_rounded)
        }.getOrNull() ?: Typeface.DEFAULT
        val density = appContext.resources.displayMetrics.density
        val statusBarTop = resolveStatusBarTopPx(appContext, wm)
        val windowTopMarginPx = (8f * density).toInt()

        val existingCard = currentCard
        if (currentRoot != null && existingCard != null && !isDismissing) {
            existingCard.background = createCardDrawable(palette, density)
            return OverlayResources(
                localizedCtx = localizedCtx,
                card = existingCard,
                palette = palette,
                googleSans = googleSans,
                symbolFont = symbolFont,
                density = density,
                statusBarTop = statusBarTop,
                windowTopMarginPx = windowTopMarginPx,
            )
        }

        removeImmediate(appContext)
        isDismissing = false

        val root = FrameLayout(localizedCtx).apply {
            clipToPadding = false
            clipChildren = false
            setPadding((16f * density).toInt(), 0, (16f * density).toInt(), (18f * density).toInt())
        }
        val card = LinearLayout(localizedCtx).apply {
            orientation = LinearLayout.VERTICAL
            background = createCardDrawable(palette, density)
            elevation = 10f * density
            val pad = (20f * density).toInt()
            setPadding(pad, pad, pad, pad)
            alpha = 0f
            isClickable = true
            isFocusable = false
        }
        val maxCardWidth = (520f * density).toInt()
        val screenWidth = appContext.resources.displayMetrics.widthPixels - (32f * density).toInt()
        root.addView(
            card,
            FrameLayout.LayoutParams(
                minOf(screenWidth, maxCardWidth),
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER_HORIZONTAL or Gravity.TOP,
            ),
        )

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = statusBarTop + windowTopMarginPx
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        return runCatching {
            wm.addView(root, params)
            currentRoot = root
            currentCard = card
            OverlayResources(
                localizedCtx = localizedCtx,
                card = card,
                palette = palette,
                googleSans = googleSans,
                symbolFont = symbolFont,
                density = density,
                statusBarTop = statusBarTop,
                windowTopMarginPx = windowTopMarginPx,
            )
        }.onFailure { err ->
            Log.w(TAG, "Failed to attach floating overlay", err)
            currentRoot = null
            currentCard = null
        }.getOrNull()
    }

    private fun playSlideDownIfNeeded(card: LinearLayout, statusBarTop: Int, topMarginPx: Int) {
        card.doOnPreDraw {
            val startY = -(card.height + topMarginPx + statusBarTop)
                .toFloat()
                .coerceAtLeast(260f * card.resources.displayMetrics.density)
            card.translationY = startY
            card.alpha = 0f
            card.animate()
                .translationY(0f)
                .alpha(1f)
                .setDuration(320L)
                .setInterpolator(emphasizedDecelerate)
                .setListener(null)
                .start()
        }
    }

    private fun renderConfirmContent(appContext: Context, res: OverlayResources, offer: TransferOffer) {
        val ctx = res.localizedCtx
        val p = res.palette
        val card = res.card
        card.removeAllViews()

        card.addView(
            buildHeaderRow(
                res = res,
                senderName = offer.senderName,
                deviceType = offer.senderDeviceType,
                subtitle = ctx.getString(R.string.receive_accept_prompt),
            ).first
        )

        card.addView(
            createRoundedTextView(res, weight = 500, sizeSp = 14f, color = p.onSurface).apply {
                text = ctx.getString(R.string.send_status_pin, offer.pinCode)
                setPadding(0, res.dp(16f), 0, res.dp(14f))
            }
        )

        card.addView(buildPreviewInnerCard(res, offer, trailingBadgeSymbol = null, trailingBadgeColor = 0, trailingError = false))

        val buttonRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = res.dp(18f) }
        }
        buttonRow.addView(
            buildOutlinedPillButton(res, ctx.getString(R.string.action_decline)) {
                QuickDropTransferController.respondToIncoming(false)
                dismiss(appContext)
            },
            LinearLayout.LayoutParams(0, res.dp(48f), 1f).apply { marginEnd = res.dp(6f) },
        )
        buttonRow.addView(
            buildFilledPillButton(res, ctx.getString(R.string.action_accept)) {
                QuickDropTransferController.respondToIncoming(true)
            },
            LinearLayout.LayoutParams(0, res.dp(48f), 1f).apply { marginStart = res.dp(6f) },
        )
        card.addView(buttonRow)
    }

    private fun renderReceivingContent(
        appContext: Context,
        res: OverlayResources,
        state: TransferUiState.Transferring,
    ) {
        val ctx = res.localizedCtx
        val p = res.palette
        val card = res.card
        card.removeAllViews()

        val pct = (state.progress * 100f).toInt()
        val (headerRow, subtitleView) = buildHeaderRow(
            res = res,
            senderName = state.peerName,
            deviceType = state.peerDeviceType,
            subtitle = ctx.getString(R.string.receive_receiving_pct, pct),
        )
        progressSubtitleView = subtitleView
        card.addView(headerRow)

        state.offer?.let { offer ->
            val preview = buildPreviewInnerCard(res, offer, trailingBadgeSymbol = null, trailingBadgeColor = 0, trailingError = false)
            card.addView(
                preview,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = res.dp(16f) },
            )
        }

        val wavy = WavyProgressView(ctx).apply {
            setColors(activeColor = p.acceptBackground, trackColor = p.progressTrack)
            setProgress(state.progress)
        }
        progressWavyView = wavy
        card.addView(
            wavy,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                res.dp(20f),
            ).apply { topMargin = res.dp(16f) },
        )

        val statsRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = res.dp(8f) }
        }
        val bytesText = createRoundedTextView(res, weight = 400, sizeSp = 12f, color = p.onSurfaceVariant).apply {
            text = "${FormatUtils.formatBytes(state.completedBytes)} / ${FormatUtils.formatBytes(state.totalBytes)}"
            maxLines = 1
        }
        val speedText = createRoundedTextView(res, weight = 400, sizeSp = 12f, color = p.onSurfaceVariant).apply {
            text = ctx.getString(
                R.string.transfer_speed_eta,
                FormatUtils.formatBytes(state.bytesPerSecond),
                FormatUtils.formatDuration(state.etaSeconds),
            )
            maxLines = 1
            gravity = Gravity.END
        }
        progressBytesView = bytesText
        progressSpeedView = speedText
        statsRow.addView(bytesText, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        statsRow.addView(speedText, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        card.addView(statsRow)

        card.addView(
            buildOutlinedPillButton(res, ctx.getString(R.string.action_cancel)) {
                QuickDropTransferController.requestCancel()
                dismiss(appContext)
            },
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                res.dp(48f),
            ).apply { topMargin = res.dp(18f) },
        )
    }

    private fun updateReceivingViews(ctx: Context, state: TransferUiState.Transferring) {
        val pct = (state.progress * 100f).toInt()
        progressSubtitleView?.text = ctx.getString(R.string.receive_receiving_pct, pct)
        progressWavyView?.setProgress(state.progress)
        progressBytesView?.text = "${FormatUtils.formatBytes(state.completedBytes)} / ${FormatUtils.formatBytes(state.totalBytes)}"
        progressSpeedView?.text = ctx.getString(
            R.string.transfer_speed_eta,
            FormatUtils.formatBytes(state.bytesPerSecond),
            FormatUtils.formatDuration(state.etaSeconds),
        )
    }

    private fun renderCompletedContent(
        appContext: Context,
        res: OverlayResources,
        state: TransferUiState.Completed,
    ) {
        val ctx = res.localizedCtx
        val p = res.palette
        val card = res.card
        card.removeAllViews()

        card.addView(
            buildHeaderRow(
                res = res,
                senderName = state.peerName,
                deviceType = state.offer?.senderDeviceType ?: DeviceType.UNKNOWN,
                subtitle = ctx.getString(R.string.receive_completed),
            ).first
        )

        val generation = renderGeneration.incrementAndGet()
        val imageItems = ImagePreviewUtils.filterImageFiles(state.files)
        if (imageItems.isNotEmpty()) {
            card.addView(
                buildOverlayImagePreviewStrip(appContext, res, imageItems, generation),
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = res.dp(14f) },
            )
        }

        state.offer?.let { offer ->
            card.addView(
                buildPreviewInnerCard(
                    res = res,
                    offer = offer,
                    trailingBadgeSymbol = MaterialSymbols.CHECK_CIRCLE,
                    trailingBadgeColor = p.acceptBackground,
                    trailingError = false,
                ),
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = res.dp(12f) },
            )
        }

        val firstFile: CompletedFileRef? = state.files.firstOrNull { it.uri.toString().isNotEmpty() }
        val buttonRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = res.dp(18f) }
        }
        buttonRow.addView(
            buildOutlinedPillButton(res, ctx.getString(R.string.action_remove_card)) {
                QuickDropTransferController.dismissResult()
                dismiss(appContext)
            },
            LinearLayout.LayoutParams(0, res.dp(48f), 1f).apply {
                if (firstFile != null) marginEnd = res.dp(6f)
            },
        )
        if (firstFile != null) {
            buttonRow.addView(
                buildFilledPillButton(res, ctx.getString(R.string.action_open_file)) {
                    runCatching {
                        val intent = FileStorageManager(appContext).createOpenFileIntent(firstFile)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        appContext.startActivity(intent)
                    }
                    QuickDropTransferController.dismissResult()
                    dismiss(appContext)
                },
                LinearLayout.LayoutParams(0, res.dp(48f), 1f).apply { marginStart = res.dp(6f) },
            )
        }
        card.addView(buttonRow)
    }

    private fun renderOutcomeContent(
        appContext: Context,
        res: OverlayResources,
        senderName: String,
        deviceType: DeviceType,
        statusText: String,
        offer: TransferOffer?,
    ) {
        val ctx = res.localizedCtx
        val card = res.card
        card.removeAllViews()

        card.addView(
            buildHeaderRow(
                res = res,
                senderName = senderName,
                deviceType = deviceType,
                subtitle = statusText,
            ).first
        )

        if (offer != null) {
            card.addView(
                buildPreviewInnerCard(
                    res = res,
                    offer = offer,
                    trailingBadgeSymbol = MaterialSymbols.PRIORITY_HIGH,
                    trailingBadgeColor = res.palette.errorContainer,
                    trailingError = true,
                ),
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = res.dp(16f) },
            )
        }

        card.addView(
            buildOutlinedPillButton(res, ctx.getString(R.string.action_remove_card)) {
                QuickDropTransferController.dismissResult()
                dismiss(appContext)
            },
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                res.dp(48f),
            ).apply { topMargin = res.dp(18f) },
        )
    }

    private fun buildHeaderRow(
        res: OverlayResources,
        senderName: String,
        deviceType: DeviceType,
        subtitle: String,
    ): Pair<LinearLayout, TextView> {
        val ctx = res.localizedCtx
        val p = res.palette
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val circle = FrameLayout(ctx).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(p.accentContainer)
            }
        }
        val symbol = when (deviceType) {
            DeviceType.PHONE -> MaterialSymbols.SMARTPHONE
            DeviceType.TABLET -> MaterialSymbols.TABLET_ANDROID
            DeviceType.LAPTOP -> MaterialSymbols.LAPTOP
            DeviceType.UNKNOWN -> MaterialSymbols.DEVICES_OTHER
        }
        circle.addView(
            createSymbolTextView(res, symbol, 24f, p.onAccentContainer),
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
                Gravity.CENTER,
            ),
        )
        row.addView(circle, LinearLayout.LayoutParams(res.dp(48f), res.dp(48f)))

        val titleCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = res.dp(14f)
            }
        }
        titleCol.addView(
            createRoundedTextView(res, weight = 700, sizeSp = 17f, color = p.onSurface).apply {
                text = senderName
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
        )
        val subtitleView = createRoundedTextView(res, weight = 400, sizeSp = 14f, color = p.onSurfaceVariant).apply {
            text = subtitle
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, res.dp(2f), 0, 0)
        }
        titleCol.addView(subtitleView)
        row.addView(titleCol)
        return row to subtitleView
    }

    private fun buildPreviewInnerCard(
        res: OverlayResources,
        offer: TransferOffer,
        trailingBadgeSymbol: String?,
        trailingBadgeColor: Int,
        trailingError: Boolean,
    ): LinearLayout {
        val ctx = res.localizedCtx
        val p = res.palette
        val (previewSymbol, previewSummary) = resolveOfferVisualAndSummary(ctx, offer)
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = res.dpF(20f)
                setColor(p.previewBackground)
            }
            setPadding(res.dp(12f), res.dp(12f), res.dp(14f), res.dp(12f))

            val badge = FrameLayout(ctx).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = res.dpF(14f)
                    setColor(p.accentContainer)
                }
                addView(
                    createSymbolTextView(res, previewSymbol, 28f, p.onAccentContainer),
                    FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        Gravity.CENTER,
                    ),
                )
            }
            addView(badge, LinearLayout.LayoutParams(res.dp(92f), res.dp(60f)))

            addView(
                createRoundedTextView(res, weight = 400, sizeSp = 15f, color = p.onSurface).apply {
                    text = previewSummary
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                },
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = res.dp(14f)
                },
            )

            if (trailingBadgeSymbol != null) {
                if (trailingError) {
                    val errCircle = FrameLayout(ctx).apply {
                        background = GradientDrawable().apply {
                            shape = GradientDrawable.OVAL
                            setColor(trailingBadgeColor)
                        }
                        addView(
                            createSymbolTextView(res, trailingBadgeSymbol, 16f, p.onErrorContainer),
                            FrameLayout.LayoutParams(
                                FrameLayout.LayoutParams.MATCH_PARENT,
                                FrameLayout.LayoutParams.MATCH_PARENT,
                                Gravity.CENTER,
                            ),
                        )
                    }
                    addView(errCircle, LinearLayout.LayoutParams(res.dp(26f), res.dp(26f)).apply { marginStart = res.dp(10f) })
                } else {
                    addView(
                        createSymbolTextView(res, trailingBadgeSymbol, 26f, trailingBadgeColor),
                        LinearLayout.LayoutParams(res.dp(26f), res.dp(26f)).apply { marginStart = res.dp(10f) },
                    )
                }
            }
        }
    }

    private fun buildOutlinedPillButton(res: OverlayResources, label: String, onClick: () -> Unit): TextView {
        val p = res.palette
        val bg = RippleDrawable(
            ColorStateList.valueOf(p.ripple),
            GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = res.dpF(24f)
                setColor(Color.TRANSPARENT)
                setStroke(res.dp(1f).coerceAtLeast(1), p.outline)
            },
            null,
        )
        return createRoundedTextView(res, weight = 600, sizeSp = 14f, color = p.onSurface).apply {
            text = label
            gravity = Gravity.CENTER
            minHeight = res.dp(48f)
            background = bg
            isClickable = true
            isFocusable = false
            setOnClickListener { onClick() }
        }
    }

    private fun buildFilledPillButton(res: OverlayResources, label: String, onClick: () -> Unit): TextView {
        val p = res.palette
        val bg = RippleDrawable(
            ColorStateList.valueOf(p.ripple),
            GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = res.dpF(24f)
                setColor(p.acceptBackground)
            },
            null,
        )
        return createRoundedTextView(res, weight = 600, sizeSp = 14f, color = p.onAcceptBackground).apply {
            text = label
            gravity = Gravity.CENTER
            minHeight = res.dp(48f)
            background = bg
            isClickable = true
            isFocusable = false
            setOnClickListener { onClick() }
        }
    }

    /**
     * Creates a TextView locked to bundled Google Sans Flex with `ROND = 100` and explicit weight axis.
     */
    private fun createRoundedTextView(
        res: OverlayResources,
        weight: Int,
        sizeSp: Float,
        color: Int,
    ): TextView = TextView(res.localizedCtx).apply {
        typeface = res.googleSans
        fontVariationSettings = "'wght' $weight, 'ROND' 100"
        fontFeatureSettings = "ROND 100"
        setTextColor(color)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
    }

    /**
     * Creates a TextView rendering a Material Symbols Rounded glyph locked to dp dimensions.
     */
    private fun createSymbolTextView(
        res: OverlayResources,
        symbol: String,
        sizeDp: Float,
        color: Int,
    ): TextView = TextView(res.localizedCtx).apply {
        text = symbol
        typeface = res.symbolFont
        setTextColor(color)
        setTextSize(TypedValue.COMPLEX_UNIT_DIP, sizeDp)
        gravity = Gravity.CENTER
        includeFontPadding = false
    }

    private fun createCardDrawable(palette: OverlayPalette, density: Float) = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = 28f * density
        setColor(palette.cardBackground)
        setStroke((1f * density).toInt().coerceAtLeast(1), palette.cardBorder)
    }

    private fun buildOverlayImagePreviewStrip(
        appContext: Context,
        res: OverlayResources,
        images: List<ImagePreviewItem>,
        generation: Int,
    ): View {
        val ctx = res.localizedCtx
        val p = res.palette

        fun roundedClipView(radiusDp: Float): FrameLayout = FrameLayout(ctx).apply {
            val radiusPx = res.dpF(radiusDp)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = radiusPx
                setColor(p.previewBackground)
            }
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, radiusPx)
                }
            }
            clipToOutline = true
        }

        fun addAsyncImage(container: FrameLayout, item: ImagePreviewItem, targetW: Int, targetH: Int) {
            val placeholder = createSymbolTextView(res, MaterialSymbols.IMAGE, 28f, p.onSurfaceVariant)
            container.addView(
                placeholder,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    Gravity.CENTER,
                ),
            )
            val imageView = ImageView(ctx).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                visibility = View.GONE
            }
            container.addView(
                imageView,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT,
                ),
            )
            previewExecutor.execute {
                val bmp = ImagePreviewUtils.loadThumbnail(appContext, item.uri, targetW, targetH)
                if (bmp != null) {
                    mainHandler.post {
                        if (renderGeneration.get() == generation && currentRoot != null) {
                            imageView.setImageBitmap(bmp)
                            imageView.visibility = View.VISIBLE
                            placeholder.visibility = View.GONE
                        }
                    }
                }
            }
        }

        return if (images.size == 1) {
            roundedClipView(16f).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    res.dp(156f),
                )
                addAsyncImage(this, images.first(), res.dp(360f), res.dp(156f))
            }
        } else {
            val maxShown = 6
            val shown = images.take(maxShown)
            val remaining = (images.size - maxShown).coerceAtLeast(0)
            val cellSize = res.dp(84f)
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            shown.forEachIndexed { idx, item ->
                val cell = roundedClipView(14f)
                addAsyncImage(cell, item, cellSize * 2, cellSize * 2)
                if (remaining > 0 && idx == shown.lastIndex) {
                    val overlay = createRoundedTextView(res, weight = 600, sizeSp = 16f, color = Color.WHITE).apply {
                        text = "+$remaining"
                        gravity = Gravity.CENTER
                        setBackgroundColor(Color.parseColor("#85000000"))
                    }
                    cell.addView(
                        overlay,
                        FrameLayout.LayoutParams(
                            FrameLayout.LayoutParams.MATCH_PARENT,
                            FrameLayout.LayoutParams.MATCH_PARENT,
                        ),
                    )
                }
                row.addView(
                    cell,
                    LinearLayout.LayoutParams(cellSize, cellSize).apply {
                        if (idx > 0) marginStart = res.dp(8f)
                    },
                )
            }
            HorizontalScrollView(ctx).apply {
                isHorizontalScrollBarEnabled = false
                addView(row)
            }
        }
    }

    private fun removeImmediate(appContext: Context) {
        renderGeneration.incrementAndGet()
        val root = currentRoot ?: return
        currentCard?.animate()?.cancel()
        currentRoot = null
        currentCard = null
        currentMode = OverlayMode.NONE
        isDismissing = false
        clearProgressHandles()
        val wm = appContext.getSystemService(WindowManager::class.java)
        runCatching { wm?.removeViewImmediate(root) }
    }

    private fun resolveStatusBarTopPx(context: Context, wm: WindowManager): Int {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val insets = wm.currentWindowMetrics.windowInsets.getInsetsIgnoringVisibility(
                WindowInsets.Type.statusBars() or WindowInsets.Type.displayCutout()
            )
            if (insets.top > 0) return insets.top
        }
        val resId = context.resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (resId > 0) context.resources.getDimensionPixelSize(resId)
        else (28f * context.resources.displayMetrics.density).toInt()
    }

    private fun isNightMode(context: Context): Boolean = when (currentThemeMode) {
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
        ThemeMode.SYSTEM -> {
            val mask = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
            mask == Configuration.UI_MODE_NIGHT_YES
        }
    }

    private fun createLocalizedContext(base: Context): Context {
        val tag = currentLanguageTag.trim()
        if (tag.isEmpty()) return base
        val locale = Locale.forLanguageTag(tag)
        val config = Configuration(base.resources.configuration)
        config.setLocale(locale)
        config.setLayoutDirection(locale)
        return base.createConfigurationContext(config)
    }

    private fun resolveOfferVisualAndSummary(context: Context, offer: TransferOffer): Pair<String, String> {
        val res = context.resources
        val files = offer.files
        val texts = offer.texts
        if (files.isNotEmpty()) {
            val totalSize = FormatUtils.formatBytes(files.sumOf { it.sizeBytes })
            val allImages = files.all { it.mimeType.startsWith("image/", ignoreCase = true) }
            val allVideos = files.all { it.mimeType.startsWith("video/", ignoreCase = true) }
            val allAudio = files.all { it.mimeType.startsWith("audio/", ignoreCase = true) }
            return when {
                allImages -> MaterialSymbols.IMAGE to res.getQuantityString(R.plurals.offer_item_image, files.size, files.size, totalSize)
                allVideos -> MaterialSymbols.VIDEOCAM to res.getQuantityString(R.plurals.offer_item_video, files.size, files.size, totalSize)
                allAudio -> MaterialSymbols.AUDIO_FILE to res.getQuantityString(R.plurals.offer_item_audio, files.size, files.size, totalSize)
                else -> MaterialSymbols.DESCRIPTION to res.getQuantityString(R.plurals.offer_item_generic, files.size, files.size, totalSize)
            }
        }
        if (texts.isNotEmpty()) {
            val allLinks = texts.all { it.isUrl }
            return if (allLinks) {
                MaterialSymbols.LINK to res.getQuantityString(R.plurals.offer_item_link, texts.size, texts.size)
            } else {
                MaterialSymbols.DESCRIPTION to res.getQuantityString(R.plurals.offer_item_text, texts.size, texts.size)
            }
        }
        return MaterialSymbols.DESCRIPTION to res.getQuantityString(R.plurals.offer_item_generic, 1, 1, FormatUtils.formatBytes(offer.totalBytes))
    }

    private data class OverlayPalette(
        val cardBackground: Int,
        val cardBorder: Int,
        val previewBackground: Int,
        val accentContainer: Int,
        val onAccentContainer: Int,
        val onSurface: Int,
        val onSurfaceVariant: Int,
        val outline: Int,
        val acceptBackground: Int,
        val onAcceptBackground: Int,
        val progressTrack: Int,
        val errorContainer: Int,
        val onErrorContainer: Int,
        val ripple: Int,
    )

    private fun darkPalette() = OverlayPalette(
        cardBackground = Color.parseColor("#1D2026"),
        cardBorder = Color.parseColor("#2AFFFFFF"),
        previewBackground = Color.parseColor("#252931"),
        accentContainer = Color.parseColor("#263F75"),
        onAccentContainer = Color.parseColor("#DCE6FF"),
        onSurface = Color.parseColor("#E6E8EE"),
        onSurfaceVariant = Color.parseColor("#C2C6CF"),
        outline = Color.parseColor("#474C57"),
        acceptBackground = Color.parseColor("#B0C6FF"),
        onAcceptBackground = Color.parseColor("#0B2A66"),
        progressTrack = Color.parseColor("#424857"),
        errorContainer = Color.parseColor("#F25F5C"),
        onErrorContainer = Color.parseColor("#1A1C22"),
        ripple = Color.parseColor("#33FFFFFF"),
    )

    private fun lightPalette() = OverlayPalette(
        cardBackground = Color.parseColor("#F4F6FB"),
        cardBorder = Color.parseColor("#1F000000"),
        previewBackground = Color.parseColor("#E7ECF6"),
        accentContainer = Color.parseColor("#D8E3FF"),
        onAccentContainer = Color.parseColor("#123980"),
        onSurface = Color.parseColor("#1A1C22"),
        onSurfaceVariant = Color.parseColor("#4B515E"),
        outline = Color.parseColor("#747A86"),
        acceptBackground = Color.parseColor("#276BFD"),
        onAcceptBackground = Color.parseColor("#FFFFFF"),
        progressTrack = Color.parseColor("#CFD6E6"),
        errorContainer = Color.parseColor("#D93025"),
        onErrorContainer = Color.parseColor("#FFFFFF"),
        ripple = Color.parseColor("#22000000"),
    )
}
