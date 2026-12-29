package com.example.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.example.R

val MaterialSymbolsRoundedFontFamily = FontFamily(
    Font(R.font.material_symbols_rounded)
)

/**
 * Verified Unicode Private Use Area codepoints from the bundled
 * `app/src/main/res/font/material_symbols_rounded.ttf` font (Material Symbols Rounded).
 */
object MaterialSymbols {
    const val WIFI_TETHERING = "\uE1E2"
    const val DOWNLOAD = "\uE171"
    const val UPLOAD = "\uE2C6"
    const val SETTINGS = "\uE8B8"
    const val ARROW_BACK = "\uE5C4"
    const val HELP = "\uE887"
    const val ACCOUNT_CIRCLE = "\uE853"
    const val MANAGE_ACCOUNTS = "\uF02E"
    const val LOGOUT = "\uE9BA"
    const val PERSON = "\uE7FD"
    const val EDIT = "\uE150"
    const val FOLDER = "\uE2C7"
    const val LANGUAGE = "\uE894"
    const val ATTACH_FILE = "\uE226"
    const val CHECK = "\uE5CA"
    const val DELETE = "\uE872"
    const val DESCRIPTION = "\uE873"
    const val DRAFT = "\uE06F"
    const val DEVICES_OTHER = "\uE337"
    const val LAPTOP = "\uE30A"
    const val SMARTPHONE = "\uE0D4"
    const val TABLET_ANDROID = "\uE330"
    const val KEYBOARD_ARROW_DOWN = "\uE313"
    const val KEYBOARD_ARROW_UP = "\uE316"
    const val QR_CODE_2 = "\uE00A"
    const val REFRESH = "\uE5D5"
    const val CLOSE = "\uE14C"
    const val AUDIO_FILE = "\uEB82"
    const val GROUP = "\uE7EF"
    const val IMAGE = "\uE251"
    const val LINK = "\uE157"
    const val VIDEOCAM = "\uE04B"
    const val VISIBILITY_OFF = "\uE8F5"
    const val VISIBILITY = "\uE417"
    const val CHECK_CIRCLE = "\uE86C"
    const val OPEN_IN_NEW = "\uE895"
    const val PRIORITY_HIGH = "\uE645"
    const val SWAP_HORIZ = "\uE8D4"
    const val VERIFIED_USER = "\uE8E8"
    const val ERROR = "\uE000"
    const val DARK_MODE = "\uE51C"
    const val LIGHT_MODE = "\uE518"
    const val BRIGHTNESS_AUTO = "\uE1AB"
    const val PALETTE = "\uE40A"
    const val SEARCH = "\uE8B6"
    const val CHEVRON_RIGHT = "\uE5CC"
}

/**
 * Renders a glyph from the bundled Material Symbols Rounded icon font locked to [size] dp
 * so icon proportions remain crisp across all system font-scale settings.
 *
 * The font uses `upem = 960`, `ascent = 1056`, and `descent = -96` (total natural height
 * `1.2 * em`, centered symmetrically around `[0, 960]`). Measuring unbounded lets the glyph
 * keep its symmetric `[-0.1*em, +1.1*em]` box instead of being shifted upward by lineHeight
 * compression.
 */
@Composable
fun SymbolIcon(
    symbol: String,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    size: Dp = 24.dp,
    tint: Color = LocalContentColor.current,
    autoMirrorInRtl: Boolean = false,
) {
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val iconFontSize = with(density) { size.toSp() }
    val mirror = autoMirrorInRtl && layoutDirection == LayoutDirection.Rtl

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(size)
            .graphicsLayer { scaleX = if (mirror) -1f else 1f }
            .then(
                if (contentDescription != null) {
                    Modifier.semantics {
                        this.contentDescription = contentDescription
                        this.role = Role.Image
                    }
                } else {
                    Modifier
                }
            ),
    ) {
        Text(
            text = symbol,
            color = tint,
            fontSize = iconFontSize,
            fontFamily = MaterialSymbolsRoundedFontFamily,
            textAlign = TextAlign.Center,
            maxLines = 1,
            softWrap = false,
            style = TextStyle(
                platformStyle = PlatformTextStyle(includeFontPadding = false),
            ),
            modifier = Modifier.wrapContentSize(align = Alignment.Center, unbounded = true),
        )
    }
}
