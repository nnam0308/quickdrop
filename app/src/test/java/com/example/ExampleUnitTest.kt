package com.example

import com.example.ui.ImagePreviewUtils
import org.junit.Assert.*
import org.junit.Test

/**
 * Example local unit test, which will execute on the development machine (host).
 *
 * See [testing documentation](http://d.android.com/tools/testing).
 */
class ExampleUnitTest {
  @Test
  fun addition_isCorrect() {
    assertEquals(4, 2 + 2)
  }

  @Test
  fun imagePreviewUtils_strictlyFiltersOnlyImages() {
    // True image formats
    assertTrue(ImagePreviewUtils.isImageFile("image/png", "photo.png"))
    assertTrue(ImagePreviewUtils.isImageFile("image/jpeg", "IMG_001.JPG"))
    assertTrue(ImagePreviewUtils.isImageFile("image/heic", "shot.heic"))
    assertTrue(ImagePreviewUtils.isImageFile("image/webp", "sticker.webp"))
    assertTrue(ImagePreviewUtils.isImageFile("image/gif", "anim.gif"))
    assertTrue(ImagePreviewUtils.isImageFile("image/avif", "pic.avif"))
    assertTrue(ImagePreviewUtils.isImageFile("application/octet-stream", "camera.heif"))
    assertTrue(ImagePreviewUtils.isImageFile("", "raw_scan.dng"))

    // Non-image files & SVG must NEVER show image previews
    assertFalse(ImagePreviewUtils.isImageFile("image/svg+xml", "icon.svg"))
    assertFalse(ImagePreviewUtils.isImageFile("video/mp4", "clip.mp4"))
    assertFalse(ImagePreviewUtils.isImageFile("audio/mpeg", "song.mp3"))
    assertFalse(ImagePreviewUtils.isImageFile("application/pdf", "doc.pdf"))
    assertFalse(ImagePreviewUtils.isImageFile("application/zip", "archive.zip"))
    assertFalse(ImagePreviewUtils.isImageFile("text/plain", "notes.txt"))
    assertFalse(ImagePreviewUtils.isImageFile("application/octet-stream", "report.pdf"))
    assertFalse(ImagePreviewUtils.isImageFile("application/pdf", "fake.png"))
  }
}
