package com.example.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.util.LruCache
import android.util.Size
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.quickdrop.service.CompletedFileRef
import com.quickdrop.service.SelectedShareItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

data class ImagePreviewItem(
    val uri: Uri,
    val name: String,
    val mimeType: String,
)

/**
 * Shared strict image-file detection and downsampled thumbnail loader.
 * Used across Send screen, Share Sheet, in-app floating completed popup,
 * background overlay completed popup, and lock-screen popup.
 */
object ImagePreviewUtils {
    private val IMAGE_EXTENSIONS = setOf(
        "png", "jpg", "jpeg", "jpe", "jfif",
        "heic", "heif", "gif", "webp", "bmp",
        "avif", "dng", "tiff", "tif", "ico",
    )

    private const val MAX_CACHE_BYTES = 4 * 1024 * 1024 // 4 MB cap for 1 GB RAM devices
    private val thumbnailCache = object : LruCache<String, Bitmap>(MAX_CACHE_BYTES) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount.coerceAtLeast(1)
    }

    /** Frees cached thumbnail bitmaps when the system signals memory pressure or UI hides. */
    fun trimMemory(clearAll: Boolean) {
        if (clearAll) {
            thumbnailCache.evictAll()
        } else {
            thumbnailCache.trimToSize(MAX_CACHE_BYTES / 4)
        }
    }

    /**
     * Returns true ONLY for actual image files (by `image/` MIME prefix, excluding SVG vector markup,
     * or by known image extension when MIME is blank / generic `application/octet-stream`).
     * Non-image files (video, audio, pdf, apk, zip, text, docs, etc.) always return false.
     */
    fun isImageFile(mimeType: String?, fileName: String?): Boolean {
        val mime = mimeType?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (mime.startsWith("image/")) {
            return mime != "image/svg+xml"
        }
        val isGenericMime = mime.isEmpty() || mime == "application/octet-stream" || mime == "*/*"
        if (!isGenericMime) return false
        val ext = fileName?.substringAfterLast('.', missingDelimiterValue = "")
            ?.trim()
            ?.lowercase(Locale.ROOT)
            .orEmpty()
        return ext in IMAGE_EXTENSIONS
    }

    fun filterImageItems(items: List<SelectedShareItem>): List<ImagePreviewItem> =
        items.mapNotNull { item ->
            val uri = item.uri ?: return@mapNotNull null
            if (item.isTextOrUrl || uri == Uri.EMPTY) return@mapNotNull null
            if (!isImageFile(item.mimeType, item.displayName)) return@mapNotNull null
            ImagePreviewItem(uri = uri, name = item.displayName, mimeType = item.mimeType)
        }

    fun filterImageFiles(files: List<CompletedFileRef>): List<ImagePreviewItem> =
        files.mapNotNull { file ->
            if (file.uri == Uri.EMPTY) return@mapNotNull null
            if (!isImageFile(file.mimeType, file.name)) return@mapNotNull null
            ImagePreviewItem(uri = file.uri, name = file.name, mimeType = file.mimeType)
        }

    /**
     * Decodes a crisp, memory-safe thumbnail for [uri].
     * Must be called from a background thread.
     */
    fun loadThumbnail(
        context: Context,
        uri: Uri,
        targetWidthPx: Int,
        targetHeightPx: Int,
    ): Bitmap? {
        val w = targetWidthPx.coerceIn(64, 512)
        val h = targetHeightPx.coerceIn(64, 512)
        val cacheKey = "$uri|$w|$h"
        thumbnailCache.get(cacheKey)?.takeIf { !it.isRecycled }?.let { return it }

        val resolver = context.contentResolver

        // 1. Platform thumbnail API (fast, handles HEIC/JPEG/PNG/WEBP/GIF and EXIF rotation)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val thumb = runCatching {
                resolver.loadThumbnail(uri, Size(w, h), null)
            }.getOrNull()
            if (thumb != null) {
                thumbnailCache.put(cacheKey, thumb)
                return thumb
            }
        }

        // 2. ImageDecoder (API 28+, handles HEIC/HEIF/AVIF/GIF/WEBP/PNG/JPEG accurately)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val decoded = runCatching {
                val source = ImageDecoder.createSource(resolver, uri)
                ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    val srcW = info.size.width.coerceAtLeast(1)
                    val srcH = info.size.height.coerceAtLeast(1)
                    val scale = maxOf(w.toFloat() / srcW, h.toFloat() / srcH).coerceAtMost(1f)
                    val outW = (srcW * scale).toInt().coerceAtLeast(1)
                    val outH = (srcH * scale).toInt().coerceAtLeast(1)
                    decoder.setTargetSize(outW, outH)
                }
            }.getOrNull()
            if (decoded != null) {
                thumbnailCache.put(cacheKey, decoded)
                return decoded
            }
        }

        // 3. Fallback two-pass BitmapFactory (API 26-27 or unusual providers)
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, bounds)
            }
            val srcW = bounds.outWidth
            val srcH = bounds.outHeight
            if (srcW <= 0 || srcH <= 0) return@runCatching null

            var sampleSize = 1
            while ((srcW / sampleSize) > w * 2 && (srcH / sampleSize) > h * 2) {
                sampleSize *= 2
            }
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            resolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, opts)
            }
        }.getOrNull()?.also { bmp ->
            thumbnailCache.put(cacheKey, bmp)
        }
    }
}

@Composable
fun rememberImageThumbnail(
    uri: Uri,
    targetWidthPx: Int = 360,
    targetHeightPx: Int = 360,
): Bitmap? {
    val context = LocalContext.current
    val bitmap by produceState<Bitmap?>(initialValue = null, uri, targetWidthPx, targetHeightPx) {
        value = withContext(Dispatchers.IO) {
            ImagePreviewUtils.loadThumbnail(context, uri, targetWidthPx, targetHeightPx)
        }
    }
    return bitmap
}

/**
 * Displays rounded previews ONLY for image files.
 * - Single image: wide rounded thumbnail card.
 * - Multiple images: horizontally scrollable strip with a `+N` badge beyond 6 items.
 * - Empty list: renders nothing.
 */
@Composable
fun ImagePreviewStrip(
    images: List<ImagePreviewItem>,
    modifier: Modifier = Modifier,
    singleHeight: Dp = 156.dp,
    multiSize: Dp = 88.dp,
    cornerRadius: Dp = 18.dp,
    testTagPrefix: String = "image_preview",
) {
    if (images.isEmpty()) return
    val density = LocalDensity.current

    if (images.size == 1) {
        val item = images.first()
        val targetW = with(density) { 360.dp.roundToPx() }
        val targetH = with(density) { singleHeight.roundToPx() }
        val bmp = rememberImageThumbnail(item.uri, targetW, targetH)
        Box(
            contentAlignment = Alignment.Center,
            modifier = modifier
                .fillMaxWidth()
                .height(singleHeight)
                .clip(RoundedCornerShape(cornerRadius))
                .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                .testTag("${testTagPrefix}_single"),
        ) {
            if (bmp != null) {
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = item.name,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                SymbolIcon(
                    symbol = MaterialSymbols.IMAGE,
                    contentDescription = item.name,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    size = 32.dp,
                )
            }
        }
    } else {
        val maxShown = 6
        val shown = images.take(maxShown)
        val remaining = (images.size - maxShown).coerceAtLeast(0)
        val targetPx = with(density) { multiSize.roundToPx().coerceAtLeast(160) }

        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .testTag("${testTagPrefix}_strip"),
        ) {
            shown.forEachIndexed { index, item ->
                val bmp = rememberImageThumbnail(item.uri, targetPx, targetPx)
                val showMoreOverlay = remaining > 0 && index == shown.lastIndex
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(multiSize)
                        .clip(RoundedCornerShape(14.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                ) {
                    if (bmp != null) {
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = item.name,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        SymbolIcon(
                            symbol = MaterialSymbols.IMAGE,
                            contentDescription = item.name,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            size = 24.dp,
                        )
                    }
                    if (showMoreOverlay) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .fillMaxSize()
                                .background(Color.Black.copy(alpha = 0.52f)),
                        ) {
                            Text(
                                text = "+$remaining",
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = Color.White,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun ImageThumbnailBox(
    uri: Uri,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    size: Dp = 36.dp,
    cornerRadius: Dp = 10.dp,
) {
    val density = LocalDensity.current
    val px = with(density) { (size * 2).roundToPx().coerceAtLeast(96) }
    val bmp = rememberImageThumbnail(uri, px, px)
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(cornerRadius))
            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
    ) {
        if (bmp != null) {
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = contentDescription,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            SymbolIcon(
                symbol = MaterialSymbols.IMAGE,
                contentDescription = contentDescription,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                size = size * 0.5f,
            )
        }
    }
}
